import asyncio
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from fastapi.testclient import TestClient
from backend import config, db, reports, tools
from backend.main import app

class ActivityAPI(unittest.TestCase):
 def test_auth_retry_and_recovery(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);inbox=root/'inbox';out=root/'outputs';imgs=root/'chat_images'
   for p in (inbox,out,imgs): p.mkdir()
   with patch.object(config,'TOKEN','x'*32),patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',imgs),patch.object(config,'SHORTCUTS',root/'shortcuts.json'):
    with TestClient(app,base_url='http://testserver') as c:
     self.assertEqual(c.get('/api/activity').status_code,401)
     h={'origin':'http://testserver'};c.post('/api/login',headers=h,json={'token':'x'*32})
     running=db.activity_create('chat','test'); db.activity_recover();self.assertEqual(db.activity_get(running)['state'],'interrupted')
     values={'name':'local','enabled':1,'schedule_type':'interval','daily_time':'09:00','interval_minutes':60,'sources':['health'],'workspace_path':'','delivery':'in_app','allow_fallback':0,'next_run':9999999999}
     job=db.report_create(values); a=db.activity_create('report','local',job['id'],'in_app_report');db.activity_update(a,'failed','failed')
     self.assertEqual(c.post('/api/activity/'+a+'/retry',headers={'origin':'http://evil'},json={}).status_code,403)
     with patch('backend.reports.start',return_value=True) as start:
      self.assertEqual(c.post('/api/activity/'+a+'/retry',headers=h,json={}).status_code,200);start.assert_called_once()
     values['delivery']='telegram';db.report_update(job['id'],values)
     with patch('backend.reports.start') as start:
      self.assertEqual(c.post('/api/activity/'+a+'/retry',headers=h,json={}).status_code,409);start.assert_not_called()
     external=db.activity_create('report','external',job['id'],'');db.activity_update(external,'failed','unknown delivery')
     self.assertEqual(c.post('/api/activity/'+external+'/retry',headers=h,json={}).status_code,403)
     self.assertEqual(c.post('/api/activity/'+running+'/retry',headers=h,json={}).status_code,403)
     self.assertGreaterEqual(len(c.get('/api/activity').json()['items']),3)

class ApprovalActivity(unittest.IsolatedAsyncioTestCase):
 async def test_pending_details_are_visible_and_removed(self):
  tools.stopped=False; events=[]
  async def broadcast(event):
   events.append(event)
   if event['type']=='approval_request':
    self.assertEqual(tools.pending_details[event['id']]['target'],'notepad.exe')
    tools.pending[event['id']].set_result(False)
  with patch.object(tools,'execute') as execute:
   result=await tools.request_approval('app',{'name':'notepad'},broadcast)
   self.assertFalse(result['ok']);execute.assert_not_called();self.assertEqual(tools.pending_details,{})
   self.assertEqual(events[-1]['type'],'approval_closed')
