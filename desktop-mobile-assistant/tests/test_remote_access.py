import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch,AsyncMock
from fastapi.testclient import TestClient
from backend import config,tools
from backend.main import app
import windows_tray

class TrayHelpers(unittest.TestCase):
 def test_origin_validation_and_fallback(self):
  for url in ('http://example.com','https://u:p@example.com','https://example.com/path','https://example.com/?token=1','https://example.com/#secret'):
   self.assertFalse(windows_tray.valid_origin(url))
  self.assertTrue(windows_tray.valid_origin('https://pc.tailnet.ts.net'))
  with patch.object(config,'PUBLIC_BASE_URL',''),patch.object(config,'PORT',8765),patch.object(windows_tray,'tailscale_origin',return_value=''):
   self.assertEqual(windows_tray.dashboard_origin(),'http://127.0.0.1:8765')
  with patch.object(config,'PUBLIC_BASE_URL','http://evil'):
   with self.assertRaises(ValueError):windows_tray.dashboard_origin()
 def test_refuse_unknown_running_server(self):
  with patch.object(windows_tray,'process',None),patch.object(config,'TOKEN','x'*32),patch.object(windows_tray,'port_open',return_value=True):
   with self.assertRaisesRegex(RuntimeError,'already in use'):windows_tray.start_server()

class RemoteAuth(unittest.TestCase):
 def test_secure_cookie_and_local_emergency(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);inbox=root/'inbox';out=root/'outputs';imgs=root/'chat_images'
   for p in (inbox,out,imgs):p.mkdir()
   with patch.object(config,'TOKEN','x'*32),patch.object(config,'COOKIE_SECURE',True),patch.object(config,'NO_TERMINAL_QR',True),patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',imgs),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'SHORTCUTS',root/'shortcuts.json'):
    with TestClient(app,base_url='https://pc.test.ts.net',client=('127.0.0.1',1234)) as c:
     good={'origin':'https://pc.test.ts.net'}
     response=c.post('/api/login',headers=good,json={'token':'x'*32});self.assertEqual(response.status_code,200)
     cookie=response.headers['set-cookie'].lower();self.assertIn('secure',cookie);self.assertIn('httponly',cookie);self.assertIn('samesite=strict',cookie)
     self.assertEqual(c.post('/api/reset',headers={'origin':'https://evil.test'},json={}).status_code,403)
     self.assertEqual(c.post('/api/local-emergency-stop',headers=good,json={}).status_code,403)
     with patch('backend.main.browser_agent.cancel_all',new_callable=AsyncMock):
      self.assertEqual(c.post('/api/local-emergency-stop',headers={**good,'x-local-access-token':'x'*32},json={}).status_code,200)
     self.assertTrue(tools.stopped);tools.stopped=False
    with TestClient(app,base_url='https://pc.test.ts.net',client=('192.0.2.1',1234)) as c:
     response=c.post('/api/local-emergency-stop',headers={'origin':'https://pc.test.ts.net','x-local-access-token':'x'*32},json={});self.assertEqual(response.status_code,403)
 def test_worker_does_not_cache_api(self):
  text=Path('frontend/sw.js').read_text(encoding='utf-8')
  self.assertIn("if(!ASSETS.includes(url.pathname)||url.search)return",text)
  self.assertNotIn("'/api/",text)
