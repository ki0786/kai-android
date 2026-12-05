import asyncio
import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch
from fastapi.testclient import TestClient
from backend import config, db, reports, tools
from backend.main import app

class ReportsAPI(unittest.TestCase):
 def test_crud_auth_and_schedule_validation(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d); inbox=root/'inbox'; output=root/'outputs'; images=root/'chat_images'
   for x in (inbox,output,images):x.mkdir()
   with patch.object(config,'TOKEN','x'*32),patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',output),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'SHORTCUTS',root/'shortcuts.json'),patch.object(config,'REPORT_JSON_URL',''),patch.object(config,'TELEGRAM_BOT_TOKEN',''):
    with TestClient(app,base_url='http://testserver') as c:
     h={'origin':'http://testserver'};self.assertEqual(c.get('/api/reports').status_code,401)
     self.assertEqual(c.post('/api/login',headers=h,json={'token':'x'*32}).status_code,200)
     self.assertEqual(c.post('/api/reports',headers={'origin':'http://evil'},json={}).status_code,403)
     body={'name':'health','enabled':True,'schedule_type':'daily','daily_time':'09:00','interval_minutes':60,'sources':['health'],'delivery':'in_app'}
     with c.websocket_connect('/ws',headers=h) as ws:
      job=c.post('/api/reports',headers=h,json=body).json();self.assertEqual(ws.receive_json()['type'],'reports_updated')
     id=job['id']; self.assertTrue(job['next_run']>time.time());self.assertEqual(len(c.get('/api/reports').json()['jobs']),1)
     for change in [{'daily_time':'99:00'},{'sources':['shell']},{'sources':['endpoint']},{'delivery':'telegram'},{'sources':['workspace'],'workspace_path':'../escape'}]:
      self.assertEqual(c.put('/api/reports/'+id,headers=h,json={**body,**change}).status_code,400)
     update={**body,'enabled':False,'schedule_type':'interval','interval_minutes':3}
     self.assertEqual(c.put('/api/reports/'+id,headers=h,json=update).json()['enabled'],0)
     self.assertEqual(c.delete('/api/reports/'+id,headers=h).status_code,200);self.assertEqual(c.delete('/api/reports/'+id,headers=h).status_code,404)

class Scheduler(unittest.IsolatedAsyncioTestCase):
 async def test_scheduler_claim_and_run(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);out=root/'outputs';out.mkdir();(root/'notes.txt').write_text('daily notes')
   values={'name':'daily','enabled':1,'schedule_type':'interval','daily_time':'09:00','interval_minutes':5,'sources':['workspace','health'],'workspace_path':'notes.txt','delivery':'in_app','allow_fallback':0,'next_run':time.time()-1}
   events=[]
   async def broadcast(e):events.append(e)
   async def fake_invoke(*args):return 'Summary from local model'
   with patch.object(config,'WORKSPACE',root),patch.object(config,'OUTPUTS',out),patch.object(config,'DB_PATH',root/'assistant.db'),patch('backend.llm_router.invoke',fake_invoke):
    db.init();job=db.report_create(values)
    task=asyncio.create_task(reports.scheduler(broadcast));await asyncio.sleep(.35);task.cancel();await asyncio.gather(task,return_exceptions=True)
    await asyncio.gather(*list(reports.tasks),return_exceptions=True)
    updated=db.report_get(job['id']);self.assertGreater(updated['next_run'],time.time());self.assertIn('saved in app',updated['last_status']);self.assertTrue((out/'reports'/updated['last_output']).is_file());self.assertTrue(any(e['type']=='report_ready' for e in events))
    self.assertFalse(db.report_claim(job['id'],time.time(),time.time()+300));activity=db.activity_list();self.assertTrue(any(x['kind']=='report' and x['state']=='completed' and x['output_path'].startswith('outputs/reports/') for x in activity))
 async def test_delivery_and_stop(self):
  class Resp: status_code=200
  class Client:
   def __init__(self,*a,**kw):self.calls=[]
   async def __aenter__(self):return self
   async def __aexit__(self,*a):pass
   async def post(self,*a,**kw):self.calls.append((a,kw));return Resp()
  client=Client()
  with patch.object(config,'TELEGRAM_BOT_TOKEN','123:secret_token'),patch.object(config,'TELEGRAM_CHAT_ID','123'),patch('backend.reports.httpx.AsyncClient',return_value=client):
   tools.stopped=True;self.assertIn('skipped',await reports.deliver({'delivery':'telegram','name':'x'},'hello'));self.assertEqual(len(client.calls),0)
   tools.stopped=False;self.assertIn('accepted',await reports.deliver({'delivery':'telegram','name':'x'},'hello'));self.assertEqual(len(client.calls),1)
   self.assertEqual(client.calls[0][1]['json']['chat_id'],'123')
  tools.stopped=False
 async def test_whatsapp_and_webhook(self):
  class Resp: status_code=202
  class Client:
   def __init__(self,*a,**kw):self.calls=[]
   async def __aenter__(self):return self
   async def __aexit__(self,*a):pass
   async def post(self,*a,**kw):self.calls.append((a,kw));return Resp()
  c=Client();tools.stopped=False
  with patch.object(config,'WHATSAPP_TOKEN','top-secret'),patch.object(config,'WHATSAPP_PHONE_ID','1234'),patch.object(config,'WHATSAPP_TO','919999999999'),patch.object(config,'REPORT_WEBHOOK_URL','https://example.com/hook'),patch('backend.reports.httpx.AsyncClient',return_value=c):
   self.assertIn('accepted',await reports.deliver({'delivery':'whatsapp','name':'x'},'hello'))
   self.assertEqual(c.calls[0][1]['headers']['Authorization'],'Bearer top-secret')
   self.assertEqual(c.calls[0][1]['json']['to'],'919999999999')
   self.assertIn('accepted',await reports.deliver({'delivery':'webhook','name':'Report'},'hello'))
   self.assertEqual(c.calls[1][1]['json'],{'title':'Report','text':'hello'})
   tools.stopped=True
   self.assertIn('skipped',await reports.deliver({'delivery':'webhook','name':'x'},'hello'));self.assertEqual(len(c.calls),2)
  tools.stopped=False
 async def test_delivery_failure_preserves_output(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);out=root/'outputs';out.mkdir();events=[]
   async def broadcast(x):events.append(x)
   async def invoke(*args):return 'ok report'
   async def delivery(*args):raise reports.httpx.ConnectError('secret-bearing-url')
   with patch.object(config,'WORKSPACE',root),patch.object(config,'OUTPUTS',out),patch.object(config,'DB_PATH',root/'assistant.db'),patch('backend.llm_router.invoke',invoke),patch('backend.reports.deliver',delivery):
    db.init();job=db.report_create({'name':'x','enabled':1,'schedule_type':'daily','daily_time':'09:00','interval_minutes':60,'sources':['health'],'workspace_path':'','delivery':'telegram','allow_fallback':0,'next_run':time.time()+60})
    await reports.execute(job,broadcast); updated=db.report_get(job['id'])
    self.assertIn('delivery failed',updated['last_status']);self.assertNotIn('secret',updated['last_status']);self.assertTrue((out/'reports'/updated['last_output']).exists())
 def test_source_containment(self):
  with tempfile.TemporaryDirectory() as d, tempfile.TemporaryDirectory() as outside:
   root=Path(d);(root/'a.txt').write_text('hello');(Path(outside)/'secret.txt').write_text('secret')
   with patch.object(config,'WORKSPACE',root):
    self.assertEqual(reports.workspace_data('a.txt')[0]['content'],'hello')
    with self.assertRaises(ValueError):reports.workspace_data('../secret.txt')
    try:
     (root/'link.txt').symlink_to(Path(outside)/'secret.txt')
     with self.assertRaises(ValueError):reports.workspace_data('link.txt')
    except OSError:pass
 def test_https_url(self):
  self.assertTrue(reports.https_url('https://example.com/data'))
  for url in ['http://example.com','https://user:pw@example.com','https://example.com:8443/x','https://example.com/#token']:
   self.assertFalse(reports.https_url(url))
