import asyncio,io,json,tempfile,time,unittest,zipfile
from datetime import date,timedelta
from pathlib import Path
from unittest.mock import patch,AsyncMock
from PIL import Image
from backend import config,db,tools,life_os as life,ambient_calendar as cal,vision_ops as vision,gen_ui,business_ops,exporter,hybrid_voice,agent_model,task_queue

class UltimateTests(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name);self.patches=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'browser'),patch.object(config,'CALENDAR_MAX_DELIVERIES_PER_DAY',1),patch.object(config,'CALENDAR_MAX_TOTAL_EVENTS_PER_DAY',3)]
  for p in self.patches:p.start()
  tools.stopped=False;db.init()
 def tearDown(self):
  tools.stopped=False
  for p in reversed(self.patches):p.stop()
  self.tmp.cleanup()
 def image(self,fmt='JPEG'):
  img=Image.new('RGB',(32,32),'blue');out=io.BytesIO();exif=Image.Exif();exif[270]='private metadata';img.save(out,format=fmt,exif=exif);return out.getvalue()
 def test_image_allowlist_bomb_and_metadata(self):
  for f in ('JPEG','PNG','WEBP'):
   clean=vision.sanitize(self.image(f));im=Image.open(io.BytesIO(clean));self.assertEqual(im.format,'JPEG');self.assertFalse(im.getexif())
  with self.assertRaises(ValueError):vision.sanitize(self.image('BMP'))
  with patch.object(Image,'MAX_IMAGE_PIXELS',10):
   with self.assertRaises(ValueError):vision.sanitize(self.image())
 async def test_snap_is_non_mutating_and_one_time_review(self):
  fields={'doc_type':'supplier_bill','party_name':'Wood Co','bill_ref':'B-42','items':['Timber'],'dimensions_sqft':'','subtotal_inr':'100','gst_inr':'18','total_inr':'118','due_date':'2026-12-20','confidence_notes':'Verify totals'}
  with patch.object(vision,'local_model',new=AsyncMock(return_value=fields)):
   r=await vision.snap(self.image());self.assertEqual(business_ops.list_records('supplier-dues'),[]);doc=r['surface'];gen_ui.validate({k:doc[k] for k in ('createSurface','updateComponents','updateDataModel')});model=doc['updateDataModel'];result=gen_ui.ops_apply(doc['surface_id'],model);self.assertEqual(result['target'],'supplier-dues');self.assertEqual(len(business_ops.list_records('supplier-dues')),1)
   with self.assertRaises(ValueError):gen_ui.ops_apply(doc['surface_id'],model)
 async def test_qa_and_stop(self):
  result={'match_score_pct':82,'verdict':'minor_fixes','matched_details':['shape'],'discrepancies':[{'area':'armrest','expected':'round','observed':'square','severity':'medium'}],'fix_checklist':['Inspect']}
  with patch.object(vision,'local_model',new=AsyncMock(return_value=result)):
   r=await vision.compare(self.image(),self.image(),'Chair');self.assertEqual(r['report'],result);self.assertTrue((self.root/r['actual_image_path']).is_file());out=exporter.document('visual_qa',r['id'],'md');self.assertTrue((self.root/out['path']).is_file());tools.stopped=True
   with self.assertRaises(PermissionError):await vision.compare(self.image(),self.image(),'Chair')
  with self.assertRaises(ValueError):vision.qa_result({**result,'match_score_pct':101})
 async def test_ambient_upload_no_silent_writes(self):
  fields={'customer_or_party':'Nita','phone':'123','items_and_specs':'sofa','dimensions':'6ft','quoted_amount_inr':'1000','promised_delivery_date':'2026-12-20','follow_up_date':'2026-12-10','action_items':['Call']}
  async def run(args,timeout=60,limit_output=0,monitor=None):
   if limit_output:return b'{"format":{"duration":"4"}}'
   Path(args[-1]).write_bytes(b'audio');return b''
  with patch('backend.reel_vault.ffmpeg_paths',return_value=('ffmpeg','ffprobe')),patch('backend.reel_vault.run_process',run),patch.object(hybrid_voice,'transcribe',new=AsyncMock(return_value={'text':'hello'})),patch.object(agent_model,'json_value',new=AsyncMock(return_value=(fields,None))):
   r=await cal.ambient_upload(b'fake','voice.webm','Meeting','customer_consultation');self.assertEqual(r['extracted']['customer_or_party'],'Nita');self.assertEqual(business_ops.list_records('leads'),[]);self.assertEqual(len(cal.recordings()),1)
   result=gen_ui.ops_apply(r['surface']['surface_id'],r['surface']['updateDataModel']);self.assertEqual(result['target'],'leads');self.assertEqual(len(business_ops.list_records('leads')),1)
 def test_calendar_aggregate_conflict_and_ics(self):
  ds=date.today().isoformat()
  for i in range(2):business_ops.save('orders',{'order_code':'O'+str(i),'customer_name':'N','item_summary':'Chair','delivery_date':ds})
  business_ops.save('leads',{'customer_name':'A','follow_up_date':ds})
  business_ops.save('supplier-dues',{'supplier_name':'C','total_inr':'100','due_date':(date.today()-timedelta(days=1)).isoformat()})
  rows=cal.feed();self.assertEqual({r['item_type'] for r in rows},{'delivery','lead_follow_up','supplier_due'});result=cal.check(ds,False);self.assertTrue(result['warnings']);self.assertTrue(result['nearest_open_delivery_date'])
  cal.create_item({'title':'Chair, café; work','event_date':ds,'item_type':'site_visit'});data=cal.ics();self.assertIn(b'BEGIN:VCALENDAR\r\n',data);self.assertIn(b'BEGIN:VEVENT\r\n',data);self.assertIn(b'Chair\\, caf',data);self.assertFalse(any(len(line)>75 for line in data.split(b'\r\n')))
 def test_workouts_plan_sets_streak_pr(self):
  id='a'*32;now=time.time();plan={'name':'Legs','days':[{'day':'one','exercises':[{'name':'Squat'}]}]}
  with db.connect() as c:c.execute('INSERT INTO workout_plans VALUES(?,?,?,?,?,?,?,?,?)',(id,'Legs','strength',3,'[]','plan',json.dumps(plan),now,now))
  s=life.start_workout(id);self.assertEqual(s['plan']['name'],'Legs');life.log_set(s['id'],'Squat',1,8,'20');life.log_set(s['id'],'Squat',2,6,'22.5');stats=life.workout_stats();self.assertEqual(stats['current_streak_days'],1);self.assertEqual(stats['weekly_volume_kg'],'295.00');self.assertEqual(stats['personal_records'][0]['weight_kg'],'22.50');life.complete_workout(s['id'],30)
 def test_csv_indian_preamble_dedupe_budget_and_radar(self):
  data=('My bank statement\nAccount information\nTxn Date,Narration,Withdrawal,Deposit,Closing Balance\n01/10/2026,UPI/DR/123456789012/Zomato/zomato@upi,"1,25,000.50",,500.00\n01/11/2026,UPI/DR/987654321012/Zomato/zomato@upi,"1,24,000.50",,500.00\n02/11/2026,NACH EMI HOME LOAN,800.00,,400.00\n03/11/2026,Salary,,100000.00,100400.00\n').encode()
  items,bad=life.parse_csv(data,'personal');self.assertEqual(len(items),4);self.assertEqual(bad,0);self.assertEqual(items[0]['amount_inr'],'125000.50');self.assertEqual(items[0]['merchant'],'zomato@upi');self.assertEqual(life.save_transactions(items)['added'],4);self.assertEqual(life.save_transactions(items)['duplicates'],4)
  life.budget('Food & Dining','100');s=life.summary('2026-11');self.assertEqual(s['inflow_inr'],'100000.00');self.assertTrue(s['budgets'][0]['alert']);self.assertEqual(len(life.recurrence()),2)
 def test_business_and_cloud_isolation(self):
  item=life.record({'txn_date':'2026-11-01','narration':'UPI PRIVATESECRET@upi','direction':'debit','amount_inr':'123'},'private');life.save_transactions([item])
  with patch('backend.llm_router.provider_stream',side_effect=AssertionError('Cloud or model called')),patch('backend.hybrid_voice.transcribe_telegram',side_effect=AssertionError('Cloud called')):
   life.summary('2026-11');life.recurrence();life.transaction_list()
  self.assertNotIn('PRIVATESECRET',json.dumps(business_ops.summary()));self.assertNotIn('PRIVATESECRET',json.dumps(business_ops.export_data()));self.assertNotIn('PRIVATESECRET',json.dumps(exporter.business_data()))
  with self.assertRaises(ValueError):tools.local_tool('read_workspace_file',{'path':'db.sqlite'})
 def test_wrong_csv_and_stop(self):
  with self.assertRaises(ValueError):life.parse_csv(b'hello,world\na,b')
  tools.stopped=True
  with self.assertRaises(PermissionError):life.start_workout()
  with self.assertRaises(PermissionError):cal.create_item({'title':'x','event_date':'2026-01-01'})

class PrivateFinanceGuardTests(unittest.TestCase):
 setUp=UltimateTests.setUp
 tearDown=UltimateTests.tearDown
 def test_finance_tool_guard_and_provider_fallback(self):
  from backend import llm_router
  tid=db.create_thread()['id'];life.protect_thread(tid)
  with self.assertRaises(PermissionError):tools.local_tool('get_personal_cashflow_summary',{})
  tok=tools.finance_context.set({'thread_id':tid,'allow_finance':True})
  try:
   self.assertIn('inflow_inr',tools.local_tool('get_personal_cashflow_summary',{'month':'2026-11'}))
   with patch.dict(config.KEYS,{'gemini':'test'}):
    with self.assertRaises(llm_router.ProviderFailure):llm_router.make_request('gemini',config.MODELS['gemini'],[{'role':'user','content':'private'}],'',True)
   _,_,payload=llm_router.make_request('ollama',config.MODELS['ollama'],[{'role':'user','content':'x'}],'',True)
   names={x['function']['name'] for x in payload['tools']};self.assertIn('get_personal_cashflow_summary',names);self.assertNotIn('read_workspace_file',names);self.assertNotIn('web_search',names)
  finally:tools.finance_context.reset(tok)
 def test_private_wal_rejected(self):
  for name in ('assistant.db-wal','assistant.db-shm','file.sqlite3-wal'):
   (self.root/name).write_text('private')
   with self.assertRaises(ValueError):tools.local_tool('read_workspace_file',{'path':name})

class CalendarClashTests(unittest.TestCase):
 setUp=UltimateTests.setUp
 tearDown=UltimateTests.tearDown
 def test_time_overlap_detected(self):
  ds=date.today().isoformat()
  cal.create_item({'title':'First','event_date':ds,'start_time':'10:00','end_time':'11:00'})
  cal.create_item({'title':'Second','event_date':ds,'start_time':'10:30','end_time':'11:30'})
  self.assertTrue(any('Time clash' in x for x in cal.conflict(ds)['warnings']))
 def test_strict_qa_strings(self):
  value={'match_score_pct':50,'verdict':'minor_fixes','matched_details':[1],'discrepancies':[],'fix_checklist':[]}
  with self.assertRaises(ValueError):vision.qa_result(value)
 def test_private_chat_cannot_export(self):
  tid=db.create_thread()['id'];life.protect_thread(tid)
  with self.assertRaises(PermissionError):exporter.document('chat',tid,'md')

class ScreenGuardTests(unittest.TestCase):
 setUp=UltimateTests.setUp
 tearDown=UltimateTests.tearDown
 image=UltimateTests.image
 def test_screen_marker_blocks_cloud(self):
  from backend import main,llm_router
  with patch.object(config,'CHAT_IMAGES',self.root/'chat_images'):
   config.CHAT_IMAGES.mkdir();image=main.save_image(self.image(),True);self.assertTrue(image['filename'].startswith('screen-'))
   rows=[{'role':'user','content':'Describe','image_path':image['filename']}];msg=main.context_messages(rows)
   self.assertTrue(msg[0]['_local_screen'])
   with patch.dict(config.KEYS,{'gemini':'key'}):
    with self.assertRaises(llm_router.ProviderFailure):llm_router.make_request('gemini',config.MODELS['gemini'],msg,'',True)
   llm_router.make_request('ollama',config.MODELS['ollama'],msg,'',True)

class ApprovalPathTests(unittest.IsolatedAsyncioTestCase):
 async def test_denial_and_stop_do_not_apply(self):
  calls=[]
  async def deny(event):
   if event['type']=='approval_request':tools.pending[event['id']].set_result(False)
  async def stop(event):
   if event['type']=='approval_request':tools.stopped=True;tools.pending[event['id']].set_result(True)
  with patch('backend.tools.audit_approval',new=AsyncMock()),patch('backend.secret_vault.enforce'),patch('backend.secret_vault.consume_auto',return_value=False):
   try:
    for broadcast in (deny,stop):
     tools.stopped=False
     with self.assertRaises(PermissionError):await tools.approve_mutation('ops_review_apply',{},broadcast,lambda:calls.append('mutated'))
    self.assertEqual(calls,[])
   finally:tools.stopped=False

class IntegratedApiTests(unittest.TestCase):
 def test_auth_native_and_private_route_guard(self):
  from fastapi.testclient import TestClient
  from backend import main,llm_router
  async def local_stream(*args):
   yield {'type':'meta','provider':'ollama','model':'qwen3.5:4b','fallback':False}
   yield {'type':'delta','text':'Local answer'}
  with tempfile.TemporaryDirectory() as d:
   root=Path(d);(root/'chat_images').mkdir()
   with patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'CHAT_IMAGES',root/'chat_images'),patch.object(config,'TOKEN','a'*32),patch.object(llm_router,'stream_chat',local_stream):
    db.init();tid=db.create_thread()['id'];client=TestClient(main.app,base_url='http://testserver');h={'origin':'http://testserver'}
    self.assertEqual(client.get('/api/life/finance/summary').status_code,401)
    self.assertEqual(client.get('/api/life/finance/summary',headers={'authorization':'Bearer '+'a'*32}).status_code,200)
    self.assertEqual(client.post('/api/login',headers=h,json={'token':'a'*32}).status_code,200)
    body={'thread_id':tid,'provider':'ollama','model':'qwen3.5:4b','content':'summary','allow_personal_finance':True}
    response=client.post('/api/chat/stream',headers=h,json=body);self.assertEqual(response.status_code,200);self.assertTrue(life.private_thread(tid));self.assertTrue(json.loads(response.text.splitlines()[0])['personal_local_only'])
    body.update(provider='gemini',allow_personal_finance=False)
    self.assertEqual(client.post('/api/chat/stream',headers=h,json=body).status_code,403)
    body.update(provider='ollama',allow_auto_cloud=True)
    self.assertEqual(client.post('/api/chat/stream',headers=h,json=body).status_code,403)
    self.assertEqual(client.post('/api/chat/stream',headers={'origin':'http://evil'},json=body).status_code,403)
    client.close()
