import asyncio
import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch
import httpx
from fastapi.testclient import TestClient
from backend import config, db, driving_mode as driving, telegram_bot, tools, llm_router
from backend.main import app

class DrivingSync(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
        self.patches=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'assistant.db')]
        for p in self.patches:p.start()
        db.init();tools.stopped=False
    def tearDown(self):
        tools.stopped=False
        for p in reversed(self.patches):p.stop()
        self.tmp.cleanup()
    def test_settings_and_repeat(self):
        st=driving.settings();self.assertFalse(st['enabled']);self.assertEqual(st['repeat_caller_window_sec'],180)
        st=driving.update_settings(True,'I am driving',['+91 123-456-7890'],180)
        self.assertEqual(st['vip_numbers'],['+911234567890'])
        first=driving.log_call('','+911234567890','phone',True,'declined')
        second=driving.log_call('','+911234567890','phone',False,'allowed')
        self.assertFalse(first['repeat_caller']);self.assertTrue(second['repeat_caller']);self.assertEqual(second['urgency'],'urgent')
        a=driving.log_call('','','phone',False,'unknown');b=driving.log_call('','','phone',False,'unknown');self.assertFalse(b['repeat_caller'])
        with db.connect() as c:c.execute('UPDATE driving_events SET created_at=? WHERE sender_number=?',(time.time()-181,'+911234567890'))
        self.assertFalse(driving.log_call('','+911234567890','phone',False,'allowed')['repeat_caller'])
        with self.assertRaises(ValueError):driving.update_settings(True,'text',['../bad'],180)
        tools.stopped=True
        with self.assertRaises(PermissionError):driving.update_settings(True,'text',[],180)
        self.assertFalse(driving.update_settings(False,'text',[],180)['enabled'])
    def test_fast_rules(self):
        self.assertEqual(driving.deterministic('+911234','ordinary',False,['+911234'])[0],'urgent')
        self.assertEqual(driving.deterministic('','There is a fire!',False,[])[0],'urgent')
        self.assertEqual(driving.deterministic('','Hi',True,[])[0],'urgent')
        self.assertEqual(driving.deterministic('','Your OTP is 12345',False,[])[0],'info')
        self.assertEqual(driving.deterministic('','Limited time offer, unsubscribe',False,[])[0],'spam')
        self.assertIsNone(driving.deterministic('','Good morning',False,[]))
        self.assertEqual(len(driving.summary(' '.join(str(x) for x in range(100))).split()),22)

class DrivingAsync(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.patch=patch.object(config,'DB_PATH',Path(self.tmp.name)/'db');self.patch.start();db.init();tools.stopped=False
    async def asyncTearDown(self):self.patch.stop();self.tmp.cleanup();tools.stopped=False
    async def test_model_and_fast_paths(self):
        requests=[]
        def handler(req):
            requests.append(json.loads(req.content))
            return httpx.Response(200,json={'message':{'content':json.dumps({'urgency':'urgent','spoken_summary':'please call','reason':'needs help'})}})
        real=httpx.AsyncClient
        with patch.object(driving.httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(handler),**kw)):
            result=await driving.triage('A','+919876543210','sms','Could you please call me?',False)
            self.assertEqual(result['urgency'],'urgent');self.assertEqual(requests[0]['model'],'qwen3.5:4b');self.assertIs(requests[0]['think'],False)
            self.assertEqual(requests[0]['format'],'json');self.assertEqual(len(requests),1)
            urgent=await driving.triage('B','','sms','hospital now',False);self.assertEqual(urgent['urgency'],'urgent');self.assertEqual(len(requests),1)
            code=await driving.triage('B','','sms','urgent OTP 12345',False);self.assertEqual(code['spoken_summary'],'Verification code received')
    async def test_model_timeout_fallback_and_invalid_output(self):
        async def timeout(*a):raise httpx.ReadTimeout('timeout')
        with patch.object(driving,'classify_model',timeout):
            result=await driving.triage('','','sms','hello there',False)
            self.assertEqual(result['urgency'],'normal');self.assertIn('fallback',result['reason'])
        def handler(req):return httpx.Response(200,json={'message':{'content':'not json'}})
        real=httpx.AsyncClient
        with patch.object(driving.httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(handler),**kw)):
            result=await driving.triage('','','sms','Hello again',False);self.assertEqual(result['urgency'],'normal')
    async def test_telegram_stop_suppression(self):
        sent=[]
        async def send(text,markup=None):sent.append(text)
        e={'type':'driving_event','event':{'urgency':'urgent','sender_name':'A','spoken_summary':'Help'}}
        with patch.object(config,'DRIVING_TELEGRAM_URGENT',True),patch.object(telegram_bot,'configured',return_value=True),patch.object(telegram_bot,'send',send):
            tools.stopped=True;await telegram_bot.notify(e);self.assertEqual(sent,[])
            tools.stopped=False;await telegram_bot.notify(e);self.assertEqual(len(sent),1)
            with patch.object(config,'DRIVING_TELEGRAM_URGENT',False):await telegram_bot.notify(e)
            self.assertEqual(len(sent),1)

class DrivingApi(unittest.TestCase):
    def test_auth_settings_ws_and_chat_scope(self):
        async def chat_fake(*a,**kw):return {'text':'ok','provider':'ollama','model':'qwen','fallback':False}
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);inbox=root/'inbox';out=root/'outputs';images=root/'chat_images'
            for x in (inbox,out,images):x.mkdir()
            with patch.object(config,'TOKEN','a'*32),patch.object(config,'NO_TERMINAL_QR',True),patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'a.db'),patch.object(config,'SHORTCUTS',root/'shortcuts'),patch.object(llm_router,'chat',chat_fake):
                with TestClient(app,base_url='http://testserver') as c:
                    bearer={'authorization':'Bearer '+'a'*32};evil={'authorization':'Bearer '+'a'*32,'origin':'http://evil'}
                    self.assertEqual(c.get('/api/driving/status').status_code,401)
                    self.assertEqual(c.post('/api/driving/triage',json={}).status_code,401)
                    self.assertEqual(c.get('/api/driving/status',headers={'authorization':'Bearer wrong'}).status_code,401)
                    self.assertEqual(c.get('/api/driving/status',headers=bearer).status_code,200)
                    self.assertEqual(c.get('/api/status',headers=bearer).status_code,401)
                    self.assertEqual(c.post('/api/driving/triage',headers=evil,json={'message_text':'fire'}).status_code,403)
                    chat={'provider':'ollama','messages':[{'role':'user','content':'hi'}]}
                    self.assertEqual(c.post('/api/chat',headers=bearer,json=chat).json()['text'],'ok')
                    self.assertEqual(c.post('/api/chat/stream',headers=bearer,json={}).status_code,403)
                    h={'origin':'http://testserver'};self.assertEqual(c.post('/api/login',headers=h,json={'token':'a'*32}).status_code,200)
                    self.assertEqual(c.get('/api/driving/status').status_code,200)
                    self.assertEqual(c.put('/api/driving/settings',json={}).status_code,403)
                    self.assertEqual(c.get('/api/driving/status',headers={'authorization':'Bearer bad'}).status_code,401)
                    body={'enabled':True,'auto_reply_template':'driving','vip_numbers':['+9112345'],'repeat_caller_window_sec':180}
                    with c.websocket_connect('/ws',headers=h) as ws:
                        r=c.put('/api/driving/settings',headers=h,json=body);self.assertEqual(r.status_code,200);self.assertEqual(ws.receive_json()['type'],'driving_settings')
                        r=c.post('/api/driving/triage',headers=bearer,json={'sender_number':'+9112345','message_text':'Hi'});self.assertEqual(r.json()['urgency'],'urgent');self.assertEqual(ws.receive_json()['type'],'driving_event')
                    c.post('/api/stop',headers=h)
                    r=c.post('/api/driving/triage',headers=bearer,json={'message_text':'fire'});self.assertTrue(r.json()['emergency_stop'])
                    self.assertEqual(c.put('/api/driving/settings',headers=bearer,json=body).status_code,403)
                    self.assertEqual(len(c.get('/api/driving/events',headers=bearer).json()),2)
                    tools.stopped=False

class DeadlineTests(unittest.IsolatedAsyncioTestCase):
    async def test_real_four_second_deadline(self):
        async def handler(req):
            await asyncio.sleep(10)
            return httpx.Response(200,json={})
        real=httpx.AsyncClient;start=time.monotonic()
        with patch.object(driving.httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(handler),**kw)):
            with self.assertRaises(TimeoutError):await driving.classify_model('A','ordinary message')
        self.assertLess(time.monotonic()-start,5.5)
