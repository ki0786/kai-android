import asyncio
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from fastapi.testclient import TestClient
from backend import bridge, config, llm_router, tools
from backend.main import app

class Models(unittest.TestCase):
    def test_validation(self):
        for provider, model in [('gemini','a/b'),('ollama','x/y'),('gemini','../x'),('openrouter','x?y'),('openrouter','x y'),('gemini','x#y')]:
            with self.subTest(provider=provider, model=model), self.assertRaises(llm_router.ProviderFailure): llm_router.validate_model(provider,model)
        llm_router.validate_model('openrouter','org/model:free')
        llm_router.validate_model('gemini','gemini-3.5-flash-lite')
    def test_gemini_messages(self):
        for payload in [{'promptFeedback':{'blockReason':'SAFETY'}},{'candidates':[]},{'candidates':[{'finishReason':'SAFETY'}]},{'candidates':[{'content':{}}]}]:
            with self.subTest(payload=payload), self.assertRaises(llm_router.ProviderFailure) as e: llm_router.gemini_text(payload)
            self.assertNotIn('invalid response',str(e.exception))
        self.assertEqual(llm_router.gemini_text({'candidates':[{'content':{'parts':[{'text':'hello'}]}}]}),'hello')
    def test_paths(self):
        with self.assertRaises(ValueError): tools.safe_path('../escape')
        self.assertEqual(tools.safe_path('inside'),config.WORKSPACE.resolve()/'inside')
        with tempfile.TemporaryDirectory(dir=config.WORKSPACE) as d, tempfile.TemporaryDirectory() as outside:
            link=Path(d)/'link'
            try: link.symlink_to(outside, target_is_directory=True)
            except OSError: return
            with self.assertRaises(ValueError): tools.safe_path(str(link/'file'))

class Api(unittest.TestCase):
    def test_auth_and_model_validation(self):
        with patch.object(config,'TOKEN','a'*32):
            with TestClient(app, base_url='http://testserver') as c:
                self.assertEqual(c.get('/api/status').status_code,401)
                self.assertEqual(c.post('/api/login',json={'token':'a'*32}).status_code,403)
                r=c.post('/api/login',headers={'origin':'http://testserver'},json={'token':'a'*32})
                self.assertEqual(r.status_code,200)
                cookie=r.headers['set-cookie'].lower()
                self.assertIn('httponly',cookie); self.assertIn('samesite=strict',cookie)
                h={'origin':'http://testserver'}
                self.assertEqual(c.post('/api/chat',headers=h,json={'provider':'gemini','model':'../bad','messages':[{'role':'user','content':'x'}]}).status_code,400)
                self.assertEqual(c.post('/api/drafts',headers=h,json={'provider':'gemini','model':'bad/path','idea':'x'}).status_code,400)
                self.assertEqual(c.post('/api/desktop',headers={'origin':'http://evil.test'},json={'enabled':True}).status_code,403)

class AsyncCases(unittest.IsolatedAsyncioTestCase):
    async def test_approval(self):
        tools.stopped=False
        with patch.object(tools,'execute',return_value='done') as execute:
            async def broadcast(data):
                if data['type']=='approval_request': tools.pending[data['id']].set_result(False)
            result=await tools.request_approval('app',{'name':'notepad'},broadcast)
            self.assertFalse(result['ok']);execute.assert_not_called()
            async def approve(data):
                if data['type']=='approval_request': tools.pending[data['id']].set_result(True)
            result=await tools.request_approval('app',{'name':'notepad'},approve)
            self.assertTrue(result['ok']);execute.assert_called_once()
        with patch.object(config,'ALLOW_DESKTOP',False):
            with self.assertRaises(ValueError): tools.validate_action('gui',{'op':'click','x':1,'y':1})
    async def test_ingest_dedup(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); inbox=root/'inbox'; out=root/'outputs';inbox.mkdir();out.mkdir()
            with patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(bridge,'STATE',root/'.ingested.json'):
                bridge._lock=asyncio.Lock(); notifications=[]
                async def notify(x):notifications.append(x)
                f=inbox/'done.txt';f.write_text('test')
                await bridge.ingest(f,notify); await bridge.ingest(f,notify)
                self.assertEqual(len(list(out.iterdir())),1)
                tmp=inbox/'x.crdownload';tmp.write_text('partial');await bridge.ingest(tmp,notify)
                self.assertEqual(len(list(out.iterdir())),1)
                self.assertEqual(len(notifications),1)
if __name__=='__main__': unittest.main()
