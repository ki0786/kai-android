"""Optional on-PC speech recognition. Models must already exist on disk."""
import asyncio
import importlib.util
import os
import tempfile
from pathlib import Path
from . import config

lock=asyncio.Lock()
model=None
model_path=None

def status():
    path=os.getenv('VOICE_WHISPER_MODEL_PATH','').strip()
    package=importlib.util.find_spec('faster_whisper') is not None
    return {'local_ready':bool(path and Path(path).is_dir() and package), 'package_installed':package, 'model_configured':bool(path and Path(path).is_dir()), 'max_bytes':10*1024*1024}

def _transcribe(data):
    global model,model_path
    path=os.getenv('VOICE_WHISPER_MODEL_PATH','').strip()
    if not status()['local_ready']: raise ValueError('Install faster-whisper and set VOICE_WHISPER_MODEL_PATH to an existing local model directory')
    from faster_whisper import WhisperModel
    if model is None or model_path!=path:
        model=WhisperModel(path,device='cpu',compute_type='int8',local_files_only=True);model_path=path
    name=None
    try:
        with tempfile.NamedTemporaryFile(suffix='.audio',delete=False) as f:
            name=f.name;f.write(data)
        segments,info=model.transcribe(name,beam_size=1, vad_filter=True)
        text=' '.join(s.text.strip() for s in segments).strip()
        return {'text':text,'language':info.language}
    finally:
        if name: os.unlink(name)

async def transcribe(data):
    if lock.locked(): raise RuntimeError('A transcription is already running')
    async with lock:
        # Shield the worker so the lock covers its lifetime even if the request is cancelled.
        task=asyncio.create_task(asyncio.to_thread(_transcribe,data))
        try: return await asyncio.shield(task)
        except asyncio.CancelledError:
            await task
            raise

async def transcribe_telegram(data, filename='voice.ogg'):
    """Groq only with explicit operator opt-in and consent mode, else local."""
    import httpx
    from . import db, tools
    if tools.stopped: raise PermissionError('Emergency stop active')
    if config.GROQ_STT_ENABLED and config.GROQ_API_KEY and config.PRIVACY_MODE=='consent':
        # Shares the auto-router cloud attempt cap; this is one attempt, even on failure.
        if db.claim_cloud_attempt('groq_stt',config.AUTO_CLOUD_DAILY_CAP):
            try:
                async with httpx.AsyncClient(timeout=30,follow_redirects=False,trust_env=False) as client:
                    r=await client.post('https://api.groq.com/openai/v1/audio/transcriptions',
                        headers={'Authorization':'Bearer '+config.GROQ_API_KEY},
                        data={'model':'whisper-large-v3-turbo','response_format':'json'},
                        files={'file':(filename,data,'application/octet-stream')})
                    r.raise_for_status();text=r.json().get('text')
                    if not isinstance(text,str) or not text.strip() or len(text)>20000:raise ValueError('Invalid cloud transcription')
                    if tools.stopped:raise PermissionError('Emergency stop active')
                    return {'text':text.strip(),'backend':'groq'}
            except (httpx.HTTPError,ValueError,TypeError,AttributeError):pass
    if tools.stopped:raise PermissionError('Emergency stop active')
    result=await transcribe(data)
    if tools.stopped:raise PermissionError('Emergency stop active')
    return {**result,'backend':'local'}
