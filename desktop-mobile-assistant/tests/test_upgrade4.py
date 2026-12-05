import asyncio
import io
import json
import tempfile
import unittest
import wave
from pathlib import Path
from unittest.mock import patch,AsyncMock
import sys
import types
import httpx
from fastapi.testclient import TestClient
from PIL import Image
from backend import config,db,tools,tts_engine as tts,creative_studio as creative,hybrid_voice,telegram_bot as bot
from backend.main import app

OWNER={'chat':{'type':'private','id':123},'from':{'id':123}}
class FakeArray:
    def __init__(self,n):self.n=n
    def reshape(self,*args):return self
    def __len__(self):return self.n
class FakeEngine:
    def get_voices(self):return ['af_heart','bf_emma']
    def create(self,text,voice,speed,lang):return (FakeArray(2400),24000)
def write_fake_wav(path,samples,rate,**kw):
    with wave.open(str(path),'wb') as f:
        f.setparams((1,2,rate,0,'NONE','not compressed'));f.writeframes(b'\0\0'*samples.n)

class VoiceTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
        self.patches=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'profile'),patch.object(config,'DB_PATH',self.root/'db')]
        for x in self.patches:x.start()
        db.init();tools.stopped=False
    def tearDown(self):
        tools.stopped=False
        for x in reversed(self.patches):x.stop()
        self.tmp.cleanup()
    def test_strip_speed_and_safe_path(self):
        result=tts.strip_markdown('# Hi **friend**\n```python\nprint(1)\n```\n[click](https://example.com) `secret`')
        self.assertEqual(result,'Hi friend click');self.assertEqual(len(tts.strip_markdown('a'*3000)),2500)
        self.assertEqual(tts.speed_value(9),1.6);self.assertEqual(tts.speed_value(-5),.6);self.assertEqual(tts.speed_value(float('nan')),1)
        with self.assertRaises(ValueError):tts.model_path('../outside')
        model=self.root/'models'/'model.onnx';model.parent.mkdir();model.write_text('x')
        self.assertEqual(tts.model_path('workspace/models/model.onnx'),model)
    async def test_unavailable_and_emergency_stop(self):
        with patch.object(config,'TTS_ENGINE','kokoro_onnx'),patch.object(config,'KOKORO_MODEL_PATH','workspace/models/missing'):
            self.assertFalse(tts.status()['tts_ready'])
            with self.assertRaises(tts.Unavailable):await tts.synthesize('Hello')
        tools.stopped=True
        with self.assertRaises(PermissionError):await tts.synthesize('Hello')
    async def test_mocked_synthesis_and_srt(self):
        with patch.object(tts,'status',return_value={'tts_ready':True}),patch.object(tts,'_engine',return_value=FakeEngine()),patch.dict(sys.modules,{'numpy':types.SimpleNamespace(asarray=lambda samples,**kw:samples,concatenate=lambda pieces:FakeArray(sum(len(x) for x in pieces)),float32='float32'),'soundfile':types.SimpleNamespace(write=write_fake_wav)}):
            result=await tts.synthesize('Hello',voice='af_heart',speed=9)
            self.assertEqual(result['speed'],1.6)
            with wave.open(str(self.root/result['path'])) as f:self.assertEqual(f.getframerate(),24000)
            result=await creative.generate_voiceover('Hello there. This is a longer sentence, with another clause.','bf_emma',1)
            self.assertGreaterEqual(len(result['segments']),3)
            srt=(self.root/result['subtitle_path']).read_text();self.assertIn('00:00:00,000 --> 00:00:00,100',srt);self.assertIn('00:00:00,100 --> 00:00:00,200',srt)
            self.assertEqual(creative.validated_srt(result['subtitle_path']),self.root/result['subtitle_path'])
            with self.assertRaises(ValueError):creative.validated_srt('outputs/marketing/../../evil.srt')
            with self.assertRaises(ValueError):await tts.synthesize('hello','fake_voice')
    def test_reel_filter(self):
        argv=creative.reel_command('/bin/ffmpeg',[Path('/tmp/a')],None,3,Path('/tmp/out'),True)
        self.assertIn('subtitles=filename=captions.srt',' '.join(argv));self.assertIn('[sub]',argv)
        plain=creative.reel_command('/bin/ffmpeg',[Path('/tmp/a')],None,3,Path('/tmp/out'))
        self.assertNotIn('subtitles=', ' '.join(plain))
    async def test_groq_opt_in_privacy_and_fallback(self):
        calls=[]
        def handler(req):calls.append(req);return httpx.Response(200,json={'text':'spoken words'})
        real=httpx.AsyncClient
        async def local(data):return {'text':'local words'}
        with patch.object(config,'GROQ_STT_ENABLED',True),patch.object(config,'GROQ_API_KEY','key'),patch.object(config,'PRIVACY_MODE','consent'),patch.object(hybrid_voice,'transcribe',local),patch.object(hybrid_voice.httpx if hasattr(hybrid_voice,'httpx') else httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(handler),**kw)):
            result=await hybrid_voice.transcribe_telegram(b'audio');self.assertEqual(result['backend'],'groq');self.assertEqual(len(calls),1)
            with patch.object(config,'PRIVACY_MODE','local'):
                result=await hybrid_voice.transcribe_telegram(b'audio');self.assertEqual(result['backend'],'local');self.assertEqual(len(calls),1)

class TelegramVoiceTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
        self.patches=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'private'),patch.object(config,'TELEGRAM_CHAT_ID','123'),patch.object(config,'TELEGRAM_ALLOWED_USER_ID',''),patch.object(config,'TELEGRAM_BOT_TOKEN','123:token')]
        for x in self.patches:x.start()
        db.init();tools.stopped=False
    def tearDown(self):
        tools.stopped=False
        for x in reversed(self.patches):x.stop()
        self.tmp.cleanup()
    async def test_owner_gate_and_handoff(self):
        async def emit(x):pass
        with patch.object(bot,'fetch_voice',new_callable=AsyncMock,return_value=b'audio') as fetch,patch.object(hybrid_voice,'transcribe_telegram',new_callable=AsyncMock,return_value={'text':'Transcribed note'}) as stt,patch.object(bot,'conversation',new_callable=AsyncMock) as chat:
            await bot.handle_message({'chat':{'type':'private','id':999},'from':{'id':999},'voice':{'file_id':'123'}},emit)
            fetch.assert_not_awaited();stt.assert_not_awaited();chat.assert_not_awaited()
            await bot.handle_message({**OWNER,'voice':{'file_id':'123'}},emit)
            chat.assert_awaited_once_with('Transcribed note','',emit)
    async def test_download_size(self):
        with patch.object(bot,'call',new_callable=AsyncMock) as call:
            with self.assertRaises(ValueError):await bot.fetch_voice({'file_id':'ok','file_size':bot.MAX_VOICE+1})
            call.assert_not_awaited()
        class Resp:
            status_code=200
            async def __aenter__(self):return self
            async def __aexit__(self,*a):pass
            async def aiter_bytes(self):yield b'x'*(bot.MAX_VOICE+1)
        class Client:
            def __init__(self,*a,**kw):pass
            async def __aenter__(self):return self
            async def __aexit__(self,*a):pass
            def stream(self,*a,**kw):return Resp()
        with patch.object(bot,'call',new_callable=AsyncMock,return_value={'file_path':'voice/file.ogg'}),patch.object(bot.httpx,'AsyncClient',Client):
            with self.assertRaises(ValueError):await bot.fetch_voice({'file_id':'ok'})
    async def test_send_audio_fallback_and_stop(self):
        wav=self.root/'outputs'/'voice'/'v.wav';wav.parent.mkdir(parents=True);wav.write_bytes(b'RIFF')
        with patch.object(config,'TELEGRAM_VOICE_REPLIES',True),patch.object(tts,'status',return_value={'tts_ready':True}),patch.object(tts,'synthesize',new_callable=AsyncMock,return_value={'path':'outputs/voice/v.wav'}),patch.object(bot.shutil,'which',return_value=None),patch.object(bot,'call',new_callable=AsyncMock) as call:
            await bot.send_voice_reply('hello');self.assertEqual(call.await_args.args[0],'sendAudio');self.assertFalse(wav.exists())
            tools.stopped=True;await bot.send_voice_reply('hello');self.assertEqual(call.await_count,1)
    async def test_send_voice_opus(self):
        wav=self.root/'outputs'/'voice'/'v.wav';wav.parent.mkdir(parents=True);wav.write_bytes(b'RIFF')
        class Proc:
            returncode=None
            async def wait(self):self.returncode=0;return 0
        async def run(*argv,**kwargs):Path(argv[-1]).write_bytes(b'Ogg');return Proc()
        with patch.object(config,'TELEGRAM_VOICE_REPLIES',True),patch.object(tts,'status',return_value={'tts_ready':True}),patch.object(tts,'synthesize',new_callable=AsyncMock,return_value={'path':'outputs/voice/v.wav'}),patch.object(bot.shutil,'which',return_value='/bin/ffmpeg'),patch.object(asyncio,'create_subprocess_exec',run),patch.object(bot,'call',new_callable=AsyncMock) as call:
            await bot.send_voice_reply('hello');self.assertEqual(call.await_args.args[0],'sendVoice');self.assertFalse(wav.exists())

class VoiceApiTests(unittest.TestCase):
    def test_scope_and_fallback(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);inbox=root/'inbox';out=root/'outputs';images=root/'chat_images'
            for x in (inbox,out,images):x.mkdir()
            with patch.object(config,'TOKEN','a'*32),patch.object(config,'NO_TERMINAL_QR',True),patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'db'),patch.object(config,'SHORTCUTS',root/'shortcuts'),patch.object(config,'TTS_ENGINE','browser'):
                with TestClient(app,base_url='http://testserver') as c:
                    b={'authorization':'Bearer '+'a'*32}
                    self.assertEqual(c.get('/api/voice/status').status_code,401)
                    st=c.get('/api/voice/status',headers=b);self.assertEqual(st.status_code,200);self.assertFalse(st.json()['tts_ready']);self.assertIn('local_ready',st.json())
                    r=c.post('/api/voice/synthesize',headers=b,json={'text':'hello'});self.assertEqual(r.status_code,503);self.assertFalse(r.json()['available'])
                    self.assertEqual(c.post('/api/voice/synthesize',headers={**b,'origin':'http://evil'},json={'text':'hi'}).status_code,403)
                    self.assertEqual(c.post('/api/voice/transcribe',headers=b).status_code,403)
                    self.assertEqual(c.post('/api/voice/synthesize',headers={'authorization':'Bearer wrong'},json={'text':'hi'}).status_code,401)

class AdditionalIntegration(unittest.IsolatedAsyncioTestCase):
    async def test_voice_message_saved_in_synced_thread(self):
        from backend import llm_router
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);(root/'chat_images').mkdir()
            async def broadcast(x):pass
            async def stream(*a):yield 'Hello from Ollama'
            with patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'db'),patch.object(config,'CHAT_IMAGES',root/'chat_images'),patch.object(config,'TELEGRAM_CHAT_ID','123'),patch.object(config,'TELEGRAM_ALLOWED_USER_ID',''),patch.object(config,'TELEGRAM_BOT_TOKEN','123:token'),patch.object(bot,'fetch_voice',new_callable=AsyncMock,return_value=b'voice'),patch.object(hybrid_voice,'transcribe_telegram',new_callable=AsyncMock,return_value={'text':'My spoken request'}),patch.object(llm_router,'provider_stream',stream),patch.object(bot,'send',new_callable=AsyncMock) as send,patch.object(config,'TELEGRAM_VOICE_REPLIES',False):
                db.init();tools.stopped=False
                await bot.handle_message({**OWNER,'voice':{'file_id':'abc'}},broadcast)
                tid=db.bot_get(bot.thread_key());messages=db.messages(tid)
                self.assertEqual([m['content'] for m in messages],['My spoken request','Hello from Ollama'])
                send.assert_awaited_once_with('Hello from Ollama')
    async def test_filtered_subtitles_subprocess_is_shell_free(self):
        class Proc:
            returncode=None
            async def wait(self):self.returncode=0;return 0
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);(root/'chat_images').mkdir();(root/'outputs'/'marketing').mkdir(parents=True)
            Image.new('RGB',(5,5)).save(root/'chat_images/a.jpg');(root/'outputs/marketing/c.srt').write_text('1\n00:00:00,000 --> 00:00:01,000\nTest\n')
            calls=[]
            async def fake(*argv,**kwargs):
                self.assertTrue((Path(kwargs['cwd'])/'captions.srt').exists());calls.append((argv,kwargs));return Proc()
            with patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(creative.shutil,'which',return_value='/bin/ffmpeg'),patch.object(asyncio,'create_subprocess_exec',fake):
                await creative.render_reel(['chat_images/a.jpg'],[],2,'','outputs/marketing/c.srt')
            self.assertNotIn('shell',calls[0][1]);self.assertIn('subtitles=filename=captions.srt',' '.join(calls[0][0]))
            self.assertNotIn(str(root/'outputs/marketing/c.srt'),' '.join(calls[0][0]))

class VoiceApiSuccess(unittest.TestCase):
    def test_wav_and_generated_srt_endpoints(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);inbox=root/'inbox';out=root/'outputs';images=root/'chat_images'
            for x in (inbox,out,images):x.mkdir()
            async def fake_synth(text,voice='',speed=None,marketing=False,chunks=None):
                folder='outputs/marketing' if marketing else 'outputs/voice'
                path=root/folder/'tts-fixed.wav';path.parent.mkdir(parents=True,exist_ok=True)
                with wave.open(str(path),'wb') as f:f.setparams((1,2,8000,0,'NONE','not compressed'));f.writeframes(b'\0\0'*800)
                return {'path':folder+'/tts-fixed.wav','duration':.1*len(chunks or [text]),'segments':[.1]*len(chunks or [text]),'voice':voice,'speed':speed}
            with patch.object(config,'TOKEN','a'*32),patch.object(config,'NO_TERMINAL_QR',True),patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'db'),patch.object(config,'SHORTCUTS',root/'shortcuts'),patch.object(tts,'synthesize',fake_synth):
                with TestClient(app,base_url='http://testserver') as c:
                    headers={'authorization':'Bearer '+'a'*32}
                    result=c.post('/api/voice/synthesize',headers=headers,json={'text':'Hello','voice':'af_heart','speed':1.1})
                    self.assertEqual(result.status_code,200);self.assertEqual(result.headers['content-type'],'audio/wav');self.assertTrue(result.content.startswith(b'RIFF'));self.assertFalse((root/'outputs/voice/tts-fixed.wav').exists())
                    self.assertEqual(c.post('/api/login',headers={'origin':'http://testserver'},json={'token':'a'*32}).status_code,200)
                    result=c.post('/api/studio/generate-voiceover',headers={'origin':'http://testserver'},json={'script_text':'Hello there. Shop now!','voice':'af_heart','speed':1})
                    self.assertEqual(result.status_code,200);data=result.json();self.assertTrue((root/data['subtitle_path']).is_file());self.assertEqual(c.get('/api/studio/preview',params={'path':data['path']}).headers['content-type'],'audio/wav')
                    tools.stopped=True
                    self.assertEqual(c.post('/api/studio/generate-voiceover',headers={'origin':'http://testserver'},json={'script_text':'Hello'}).status_code,403)
                    tools.stopped=False
