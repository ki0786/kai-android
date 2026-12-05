"""Optional Kokoro ONNX CPU synthesis; no network/model downloads."""
import asyncio
import importlib.util
import io
import math
import re
import time
import uuid
from pathlib import Path
from . import config, tools

MAX_TEXT=2500
COMMON_VOICES=['af_heart','af_bella','am_adam','am_michael','bf_emma','bm_george']
lock=asyncio.Lock()
engine=None
engine_key=None

class Unavailable(Exception): pass

def strip_markdown(text):
    text=re.sub(r'```[\s\S]*?(?:```|$)',' ',text)
    text=re.sub(r'~~~[\s\S]*?(?:~~~|$)',' ',text)
    text=re.sub(r'<[^>]+>',' ',text)
    text=re.sub(r'!?\[([^\]]+)\]\([^)]*\)',r'\1',text)
    text=re.sub(r'`[^`]*`',' ',text)
    text=re.sub(r'https?://\S+',' ',text)
    text=re.sub(r'^\s{0,3}(?:#{1,6}|>|[-*+]\s|\d+\.\s)\s*','',text,flags=re.M)
    text=re.sub(r'[*_~#]','',text)
    return ' '.join(text.split())[:MAX_TEXT].strip()

def speed_value(speed):
    try: n=float(speed)
    except (TypeError,ValueError):n=1.0
    if not math.isfinite(n):n=1.0
    return min(1.6,max(.6,n))

def model_path(value):
    # Settings may use workspace-relative or paths prefixed by workspace/.
    s=str(value).replace('\\','/')
    if s.startswith('workspace/'):s=s[len('workspace/'):]
    path=tools.safe_path(s)
    if path==config.WORKSPACE.resolve() or not path.is_file(): raise ValueError('Model or voices file missing inside workspace')
    return path

def status():
    hint='Set TTS_ENGINE=kokoro_onnx and install kokoro-onnx soundfile plus local model and voice files.'
    result={'engine':config.TTS_ENGINE,'tts_ready':False,'available':False,'voices':COMMON_VOICES,'default_voice':config.TTS_DEFAULT_VOICE,'default_speed':speed_value(config.TTS_DEFAULT_SPEED),'hint':hint}
    if config.TTS_ENGINE!='kokoro_onnx':return result
    try:
        if not importlib.util.find_spec('kokoro_onnx') or not importlib.util.find_spec('soundfile') or not importlib.util.find_spec('onnxruntime'):
            result['hint']='Install optional packages: pip install kokoro-onnx soundfile';return result
        model_path(config.KOKORO_MODEL_PATH);model_path(config.KOKORO_VOICES_PATH)
    except (ValueError,OSError,ImportError):
        result['hint']='Place Kokoro model and voices files under workspace and configure KOKORO_MODEL_PATH and KOKORO_VOICES_PATH.';return result
    result.update(tts_ready=True,available=True,hint='Configured; initial model load and synthesis may take time.')
    return result

def cleanup():
    folder=tools.safe_path('outputs/voice')
    if not folder.exists():return
    cutoff=time.time()-24*3600
    for p in folder.glob('tts-*.wav'):
        try:
            if not p.is_symlink() and p.stat().st_mtime<cutoff:p.unlink()
        except OSError:pass

def _engine():
    global engine,engine_key
    info=status()
    if not info['tts_ready']:raise Unavailable(info['hint'])
    model=model_path(config.KOKORO_MODEL_PATH);voices=model_path(config.KOKORO_VOICES_PATH)
    key=(str(model),model.stat().st_mtime_ns,str(voices),voices.stat().st_mtime_ns)
    if engine is None or key!=engine_key:
        import onnxruntime as ort
        from kokoro_onnx import Kokoro
        try:
            session=ort.InferenceSession(str(model),providers=['CPUExecutionProvider'])
            engine=Kokoro.from_session(session,str(voices));engine_key=key
        except Exception as e: raise Unavailable('Kokoro could not load the model or voices file; verify files and runtime dependencies.') from e
    return engine

def _create(chunks,voice,speed,folder):
    if tools.stopped:raise PermissionError('Emergency stop active')
    import soundfile as sf
    import numpy as np
    instance=_engine()
    if voice not in instance.get_voices():raise ValueError('Voice is not in the configured Kokoro voices file')
    pieces=[];lengths=[];sr=None
    lang='en-gb' if voice.startswith(('bf_','bm_')) else 'en-us'
    for text in chunks:
        if tools.stopped:raise PermissionError('Emergency stop active')
        try: samples,rate=instance.create(text,voice=voice,speed=speed,lang=lang)
        except Exception as e:raise Unavailable('Kokoro synthesis failed; check voice files and phonemizer installation.') from e
        samples=np.asarray(samples,dtype=np.float32).reshape(-1)
        if not len(samples) or rate<=0 or (sr is not None and sr!=rate): raise ValueError('Kokoro returned invalid audio')
        sr=rate;pieces.append(samples);lengths.append(len(samples)/rate)
    if tools.stopped:raise PermissionError('Emergency stop active')
    if folder not in ('outputs/voice','outputs/marketing'):raise ValueError('Invalid voice destination')
    destination=tools.safe_path(folder);destination.mkdir(parents=True,exist_ok=True)
    name='tts-'+uuid.uuid4().hex+'.wav';path=tools.safe_path(folder+'/'+name)
    if folder=='outputs/voice':cleanup()
    try:
        sf.write(str(path),np.concatenate(pieces),sr,format='WAV',subtype='PCM_16')
        if tools.stopped:raise PermissionError('Emergency stop active')
        return {'path':folder+'/'+name,'duration':sum(lengths),'segments':lengths,'speed':speed,'voice':voice}
    except BaseException:
        path.unlink(missing_ok=True);raise

async def synthesize(text,voice='',speed=None,marketing=False,chunks=None):
    if tools.stopped:raise PermissionError('Emergency stop active')
    clean=strip_markdown(text)
    if not clean:raise ValueError('No speakable text')
    if not status()['tts_ready']:raise Unavailable(status()['hint'])
    voice=voice or config.TTS_DEFAULT_VOICE
    if not re.fullmatch(r'[A-Za-z0-9_]{1,50}',voice):raise ValueError('Invalid voice')
    parts=chunks or [clean]
    if not parts or any(not isinstance(x,str) or not x.strip() for x in parts) or sum(map(len,parts))>MAX_TEXT:raise ValueError('Invalid synthesis segments')
    async with lock:
        if tools.stopped:raise PermissionError('Emergency stop active')
        task=asyncio.create_task(asyncio.to_thread(_create,parts,voice,speed_value(config.TTS_DEFAULT_SPEED if speed is None else speed),'outputs/marketing' if marketing else 'outputs/voice'))
        try:return await asyncio.shield(task)
        except asyncio.CancelledError:
            # Keep the model lock until CPU work actually stops; delete abandoned audio.
            try:
                result=await task;tools.safe_path(result['path']).unlink(missing_ok=True)
            except Exception:pass
            raise
