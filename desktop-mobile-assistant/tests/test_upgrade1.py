import asyncio
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from fastapi.testclient import TestClient
from backend import config, hybrid_router, hybrid_voice, dev_studio, llm_router, tools
from backend.main import app

class HybridRouterTests(unittest.IsolatedAsyncioTestCase):
    async def test_local_only_and_cloud_opt_in(self):
        calls=[]
        async def fake(p,m,messages,instruction):
            calls.append(p)
            if p=='ollama': raise llm_router.ProviderFailure('offline',True)
            yield 'ok'
        with patch.dict(config.KEYS,{'gemini':'key','openrouter':'key'}), patch.object(llm_router,'provider_stream',fake), patch('backend.db.claim_cloud_attempt',return_value=True):
            with self.assertRaises(llm_router.ProviderFailure):
                _=[e async for e in hybrid_router.stream([{'role':'user','content':'hello'}])]
            self.assertEqual(calls,['ollama']);calls.clear()
            events=[e async for e in hybrid_router.stream([{'role':'user','content':'hello'}],allow_cloud=True)]
            self.assertEqual(calls,['ollama','gemini']); self.assertTrue(events[0]['fallback'])
            calls.clear()
            events=[e async for e in hybrid_router.stream([{'role':'user','content':'debug code'}],allow_cloud=True)]
            self.assertEqual(calls,['gemini']); self.assertFalse(events[0]['fallback'])
            calls.clear()
            with self.assertRaises(llm_router.ProviderFailure):
                _=[e async for e in hybrid_router.stream([{'role':'user','content':'debug code'}],allow_cloud=True,require_local=True)]
            self.assertEqual(calls,['ollama'])
    async def test_no_fallback_after_output_or_side_effect(self):
        for event in ('partial',{'type':'tool','name':'create_reminder','status':'running'}):
            calls=[]
            async def fake(p,m,messages,instruction):
                calls.append(p);yield event;raise llm_router.ProviderFailure('offline',True)
            with patch.dict(config.KEYS,{'gemini':'key'}),patch.object(llm_router,'provider_stream',fake):
                with self.assertRaises(llm_router.ProviderFailure):
                    _=[e async for e in hybrid_router.stream([{'role':'user','content':'hello'}],allow_cloud=True)]
                self.assertEqual(calls,['ollama'])
    def test_image_in_history_and_no_key(self):
        with patch.dict(config.KEYS,{'gemini':'key','openrouter':''}):
            self.assertEqual(hybrid_router.plan([{'role':'user','content':'old','image':'data'},{'role':'user','content':'hi'}],True)[0][0],'gemini')
            self.assertEqual(hybrid_router.plan([{'role':'user','content':'hi'}],False)[0],['ollama'])

class StudioTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory(); self.root=Path(self.temp.name)
        self.patch=patch.object(config,'WORKSPACE',self.root);self.patch.start();tools.stopped=False
    def tearDown(self): self.patch.stop();self.temp.cleanup();tools.stopped=False
    def test_save_revision_and_conflict(self):
        f=dev_studio.load('project/main.py');self.assertFalse(f['exists'])
        r=dev_studio.save('project/main.py','hello',None)
        self.assertEqual(dev_studio.load('project/main.py')['content'],'hello')
        with self.assertRaises(FileExistsError): dev_studio.save('project/main.py','lost update',None)
        with self.assertRaises(FileExistsError): dev_studio.save('project/main.py','lost update','wrong')
        dev_studio.save('project/main.py','updated',r['revision'])
        tools.stopped=True
        with self.assertRaises(PermissionError): dev_studio.save('new.py','x',None)
    def test_containment(self):
        for p in ('../secret','/etc/passwd','foo/../../db','foo/.env','foo\\bar','C:/x',''):
            with self.subTest(p=p),self.assertRaises(ValueError): dev_studio.target(p)
        (self.root/'studio').mkdir(); (self.root/'studio'/'link').symlink_to(self.root,target_is_directory=True)
        with self.assertRaises(ValueError): dev_studio.target('link/file')
        (self.root/'studio'/'link').unlink();(self.root/'studio').rmdir();(self.root/'studio').symlink_to(self.root,target_is_directory=True)
        with self.assertRaises(ValueError): dev_studio.target('x')
    def test_size_utf8(self):
        with self.assertRaises(ValueError):dev_studio.save('a','é'*100001,None)
        (self.root/'studio').mkdir();(self.root/'studio'/'a').write_bytes(b'\xff')
        with self.assertRaises(ValueError):dev_studio.load('a')

class UpgradeApiTests(unittest.TestCase):
    def test_end_to_end(self):
        async def fake_stream(p,m,messages,instruction):
            yield 'answer'
        async def fake_propose(*args): return 'print("suggested")'
        async def fake_transcribe(data): return {'text':'hello voice','language':'en'}
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);inbox=root/'inbox';out=root/'outputs';images=root/'chat_images'
            for d in (inbox,out,images): d.mkdir()
            with patch.object(config,'TOKEN','a'*32),patch.object(config,'NO_TERMINAL_QR',True),patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(llm_router,'provider_stream',fake_stream),patch.object(dev_studio,'propose',fake_propose),patch.object(hybrid_voice,'transcribe',fake_transcribe),patch.dict(config.KEYS,{'gemini':'key','openrouter':''}):
                with TestClient(app,base_url='http://testserver') as c:
                    h={'origin':'http://testserver'}
                    self.assertEqual(c.get('/api/studio/file?path=x.py').status_code,401)
                    self.assertEqual(c.post('/api/login',headers=h,json={'token':'a'*32}).status_code,200)
                    self.assertEqual(c.post('/api/studio/file',headers={'origin':'http://evil'},json={'path':'a','content':'x'}).status_code,403)
                    self.assertEqual(c.get('/api/studio/file',params={'path':'../db'}).status_code,400)
                    loaded=c.get('/api/studio/file',params={'path':'a.py'}).json();self.assertIsNone(loaded['revision'])
                    saved=c.post('/api/studio/file',headers=h,json={'path':'a.py','content':'x','revision':None});self.assertEqual(saved.status_code,200)
                    self.assertEqual(c.post('/api/studio/file',headers=h,json={'path':'a.py','content':'y','revision':None}).status_code,409)
                    proposed=c.post('/api/studio/propose',headers=h,json={'path':'a.py','content':'x','instruction':'fix'});self.assertEqual(proposed.json()['content'],'print("suggested")')
                    self.assertEqual(c.get('/api/studio/file',params={'path':'a.py'}).json()['content'],'x')
                    v=c.post('/api/voice/transcribe',headers=h,files={'file':('v.webm',b'audio','audio/webm')});self.assertEqual(v.json()['text'],'hello voice')
                    self.assertEqual(c.post('/api/voice/transcribe',headers=h,files={'file':('v.webm',b'','audio/webm')}).status_code,400)
                    tid=c.get('/api/threads').json()[0]['id']
                    r=c.post('/api/chat/stream',headers=h,json={'provider':'ollama','thread_id':tid,'content':'debug code','smart_auto':True,'allow_auto_cloud':True})
                    events=[json.loads(x) for x in r.text.splitlines()];self.assertEqual(events[0]['provider'],'gemini');self.assertEqual(events[-1]['type'],'done')
                    r=c.post('/api/chat/stream',headers=h,json={'provider':'ollama','thread_id':tid,'content':'debug code','smart_auto':True})
                    events=[json.loads(x) for x in r.text.splitlines()];self.assertEqual(events[0]['provider'],'ollama')

class LocalVoiceTests(unittest.IsolatedAsyncioTestCase):
    async def test_single_active_transcription(self):
        import threading
        started=threading.Event();release=threading.Event()
        def slow(data):
            started.set();release.wait(3);return {'text':'ok'}
        with patch.object(hybrid_voice,'_transcribe',slow):
            task=asyncio.create_task(hybrid_voice.transcribe(b'audio'))
            await asyncio.to_thread(started.wait,2)
            try:
                with self.assertRaises(RuntimeError): await hybrid_voice.transcribe(b'audio')
            finally: release.set()
            self.assertEqual((await task)['text'],'ok')
    def test_local_model_and_temporary_audio_cleanup(self):
        import sys
        import types
        made=[];loaded=[]
        class FakeWhisper:
            def __init__(self,path,**kwargs): loaded.append((path,kwargs))
            def transcribe(self,path,**kwargs):
                made.append(path);self.assert_file=Path(path).read_bytes()
                return [types.SimpleNamespace(text='hello ')],types.SimpleNamespace(language='en')
        old_model,old_path=hybrid_voice.model,hybrid_voice.model_path
        hybrid_voice.model=None;hybrid_voice.model_path=None
        try:
            with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ,{'VOICE_WHISPER_MODEL_PATH':directory}),patch.dict(sys.modules,{'faster_whisper':types.SimpleNamespace(WhisperModel=FakeWhisper)}),patch.object(hybrid_voice,'status',return_value={'local_ready':True}):
                self.assertEqual(hybrid_voice._transcribe(b'audio')['text'],'hello')
                self.assertTrue(loaded[0][1]['local_files_only'])
                self.assertFalse(Path(made[0]).exists())
        finally: hybrid_voice.model,hybrid_voice.model_path=old_model,old_path
