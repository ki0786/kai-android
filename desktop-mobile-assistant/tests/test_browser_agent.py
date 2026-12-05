import asyncio
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from backend import config, db, tools, browser_agent as agent

class BrowserSecurity(unittest.TestCase):
 def test_loopback_only(self):
  for url in ('http://0.0.0.0:9222','https://127.0.0.1:9222','http://127.0.0.1:1234','http://evil.com:9222','http://127.0.0.1:9222/x','http://u:p@localhost:9222'):
   with patch.object(config,'BROWSER_CDP_URL',url),self.assertRaises(ValueError):agent.cdp_url()
  with patch.object(config,'BROWSER_CDP_URL','http://localhost:9222'):self.assertEqual(agent.cdp_url(),'http://127.0.0.1:9222')
 def test_host_and_profile(self):
  with patch.object(config,'BROWSER_ALLOWED_HOSTS',['example.com','arena.ai']):
   self.assertTrue(agent.safe_url('https://www.example.com/x'))
   for url in ['https://example.com.evil.test','https://arena.ai/x','http://localhost/a','https://u:p@example.com','file:///x']:
    self.assertFalse(agent.safe_url(url))
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);profile=root/'browser_profile';profile.mkdir();(profile/'secret').write_text('x')
   with patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',profile):
    with self.assertRaises(ValueError):tools.safe_path('browser_profile/secret')
    self.assertEqual(agent.profile_dir(),profile)
 def test_public_url(self):self.assertEqual(agent.public_url('https://example.com/page?token=secret#x'),'https://example.com/page')

class FakeLocator:
 def __init__(self,visible=False,text=''):self.visible=visible;self.text=text
 async def count(self):return 1 if self.visible else 0
 def nth(self,i):return self
 async def is_visible(self):return self.visible
 async def inner_text(self,**kwargs):return self.text
class FakePage:
 def __init__(self,url,visible=False,text=''):self.url=url;self.visible=visible;self.text=text
 def locator(self,selector):return FakeLocator(self.visible,self.text)
 async def screenshot(self,**kw):raise RuntimeError('no display')

class BrowserAsync(unittest.IsolatedAsyncioTestCase):
 async def test_blockers(self):
  self.assertIn('Authentication',await agent.blocker(FakePage('https://accounts.google.com/x')))
  self.assertIn('verification',(await agent.blocker(FakePage('https://example.com',visible=True))).lower())
  self.assertIn('verification',(await agent.blocker(FakePage('https://example.com',text='Verify you are human'))).lower())
  self.assertEqual(await agent.blocker(FakePage('https://example.com',text='hello')),'')
 async def test_pause_resume_and_notification(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d)
   with patch.object(config,'DB_PATH',root/'test.db'):
    db.init();task=db.browser_create('test');id=task['id'];agent.resumes[id]=asyncio.Event();events=[];sent=[]
    async def send(job,text):sent.append((job,text))
    async def broadcast(data):events.append(data)
    with patch('backend.reports.deliver',send):
     paused=asyncio.create_task(agent.pause(id,FakePage('https://example.com/x?secret=y'),'CAPTCHA',broadcast))
     await asyncio.sleep(.02);self.assertEqual(db.browser_get(id)['status'],'waiting_for_human');self.assertFalse(paused.done())
     self.assertTrue(any(x['type']=='human_verification_needed' and '?' not in x['url'] for x in events));self.assertNotIn('secret',str(sent))
     agent.resumes[id].set();await paused;self.assertEqual(db.browser_get(id)['status'],'running')
    agent.resumes.pop(id,None)
 async def test_cancel_all(self):
  async def wait():await asyncio.Event().wait()
  task=asyncio.create_task(wait());agent.active['x']=task
  await agent.cancel_all();self.assertTrue(task.cancelled());agent.active.pop('x',None)

class BrowserEndpoints(unittest.TestCase):
 def test_auth_origin_start_and_stop(self):
  from fastapi.testclient import TestClient
  from unittest.mock import AsyncMock
  from backend.main import app
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);inbox=root/'inbox';out=root/'outputs';imgs=root/'chat_images';profile=root/'profile'
   for p in (inbox,out,imgs,profile):p.mkdir()
   with patch.object(config,'TOKEN','x'*32),patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',imgs),patch.object(config,'SHORTCUTS',root/'shortcuts.json'),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'BROWSER_PROFILE_DIR',profile),patch.object(config,'BROWSER_ALLOWED_HOSTS',['example.com']),patch.object(config,'BROWSER_CDP_URL','http://127.0.0.1:9222'):
    with TestClient(app,base_url='http://testserver') as c:
     self.assertEqual(c.get('/api/browser-tasks').status_code,401);h={'origin':'http://testserver'};c.post('/api/login',headers=h,json={'token':'x'*32})
     self.assertEqual(c.post('/api/browser-tasks',headers={'origin':'http://evil'},json={'goal':'hello'}).status_code,403)
     with patch.object(agent,'start') as start:
      r=c.post('/api/browser-tasks',headers=h,json={'goal':'visit example'});self.assertEqual(r.status_code,200);start.assert_called_once()
     self.assertEqual(c.get('/api/browser-tasks/'+r.json()['id']).status_code,200)
     with patch.object(agent,'cancel_all',new_callable=AsyncMock) as cancel:
      self.assertEqual(c.post('/api/stop',headers=h,json={}).status_code,200);cancel.assert_awaited_once()
     self.assertEqual(c.post('/api/browser-tasks',headers=h,json={'goal':'hello'}).status_code,403)
     tools.stopped=False

class MockCDP(unittest.IsolatedAsyncioTestCase):
 async def test_connect_existing_context_and_leave_browser_open(self):
  from unittest.mock import AsyncMock
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);calls=[]
   class Page:
    url='about:blank'
    def on(self,*args):calls.append('popup-handler')
    async def route(self,*args):calls.append('route')
   class Context:
    async def new_page(self):calls.append('new-page');return Page()
   class Browser:
    contexts=[Context()]
    async def close(self):calls.append('browser-close')
   class Chromium:
    async def connect_over_cdp(self,url):calls.append(url);return Browser()
   class PW:
    chromium=Chromium()
    async def stop(self):calls.append('playwright-stop')
   class Launcher:
    async def start(self):return PW()
   async def fake_invoke(*args):return '{"action":"extract_result","summary":"done"}'
   async def broadcast(e):pass
   with patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'test.db'),patch.object(config,'BROWSER_CDP_URL','http://127.0.0.1:9222'),patch.object(agent,'async_playwright',return_value=Launcher()),patch.object(agent.llm_router,'invoke',fake_invoke):
    db.init();task=db.browser_create('read something');await agent.run(task['id'],broadcast)
    self.assertEqual(db.browser_get(task['id'])['status'],'completed');self.assertIn('http://127.0.0.1:9222',calls);self.assertIn('playwright-stop',calls);self.assertNotIn('browser-close',calls)
