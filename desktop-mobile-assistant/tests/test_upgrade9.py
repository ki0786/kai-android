import json,tempfile,time,unittest
from pathlib import Path
from unittest.mock import patch,AsyncMock
import httpx
from backend import config,db,tools,gen_ui as ui,skills_engine as skills,goal_agent,main,llm_router,agent_model

class Upgrade9(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
  self.patchers=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'profile')]
  for p in self.patchers:p.start()
  tools.stopped=False;db.init();skills.seed();self.thread=db.create_thread('test')['id'];self.mid=db.add_message(self.thread,'assistant','reply')
 def tearDown(self):
  tools.stopped=False
  for p in reversed(self.patchers):p.stop()
  self.temp.cleanup()
 def surface(self,kind='quote'):
  return ui.register(self.thread,self.mid,ui.template(kind))
 def test_catalog_rejects_xss_and_unknowns(self):
  for doc in [
   {'createSurface':{'title':'<img onerror=alert(1)>'},'updateComponents':[{'id':'x','type':'Text','label':'safe'}],'updateDataModel':{}},
   {'createSurface':{'title':'x'},'updateComponents':[{'id':'x','type':'RawHtml','label':'x'}],'updateDataModel':{}},
   {'createSurface':{'title':'x'},'updateComponents':[{'id':'x','type':'Button','label':'go','action_id':'x','handler':'eval'}],'updateDataModel':{}},
   {'createSurface':{'title':'x'},'updateComponents':[{'id':'x','type':'Text','label':'x','onclick':'alert(1)'}],'updateDataModel':{}},
   {'createSurface':{'title':'x'},'updateComponents':[{'id':'x','type':'Input','bind':[],'label':'x'}],'updateDataModel':{}},
   {'createSurface':{'title':'x'},'updateComponents':[{'id':'x','type':'Text','label':'x'}],'updateDataModel':{'value':'<script>alert(1)</script>'}},
  ]:
   with self.subTest(doc=doc):
    with self.assertRaises(ValueError):ui.validate(doc)
 def test_formula_decimal_and_business_rounding(self):
  m=ui.template('quote')['updateDataModel'];m.update({'qty1':'2.5','rate1':'100.10','qty2':'1','rate2':'19.75','gst_rate':'18'})
  self.assertEqual(ui.quote_totals(m),{'subtotal':'270.00','cgst':'24.30','sgst':'24.30','total':'318.60','gst_rate':'18.00'})
  self.assertEqual(ui.formula({'operation':'multiply','inputs':['qty1','rate1']},m),'250.25');m['gst']=False;self.assertEqual(ui.quote_totals(m)['total'],'270.00')
  with self.assertRaises(ValueError):ui.number('__import__("os")')
 def test_action_allowlist_and_emergency_stop(self):
  s=self.surface('lead');m=s['updateDataModel'];m.update(customer_name='A',budget_inr='0')
  with self.assertRaises(ValueError):ui.action_spec(s['surface_id'],'missing',m)
  bad=dict(m);bad['notes']='<img onerror=alert(1)>'
  with self.assertRaises(ValueError):ui.action_spec(s['surface_id'],'save_lead',bad)
  tools.stopped=True
  with self.assertRaises(PermissionError):ui.execute(s['surface_id'],'save_lead',m)
  self.assertFalse(business_rows())
 def test_skill_frontmatter_slug_and_secret_safety(self):
  for slug in ('../evil','UPPER','a/b','a;echo'):
   with self.assertRaises(ValueError):skills.skill_path(slug)
  s=skills.get('code-error-fixer');self.assertTrue(s['enabled']);self.assertEqual(s['version'],1)
  with self.assertRaises(ValueError):skills.parse(s['slug'],s['markdown'].replace('code-error-fixer','other'))
  with self.assertRaises(ValueError):skills.parse(s['slug'],s['markdown']+'\napi_key: abcdefghijklmnop')
  with self.assertRaises(ValueError):skills.parse(s['slug'],s['markdown'].replace('enabled: true','enabled: true\nenabled: false'))
 def test_inert_proposals_and_policy(self):
  s=skills.get('business-quote-advisor');text=s['markdown'].replace('version: 1','version: 2')+'\nReview currency formatting.\n'
  p=skills.proposal(s['slug'],text,{'manual':True});self.assertEqual(p['status'],'pending');self.assertEqual(skills.get(s['slug'])['version'],1);self.assertNotIn('Review currency',skills.prompt(skills.match('business quote')))
  m=goal_agent.create('business quote',[{'title':'Summary','tool_name':'business_summary','args':{}}]);self.assertIsNotNone(skills.mission_policy(m['id']))
  with self.assertRaises(PermissionError):skills.check_mission(m['id'],'send_telegram')
  token=tools.skill_allowed.set({'get_business_summary'})
  try:
   _,_,payload=llm_router.make_request('ollama',config.MODELS['ollama'],[{'role':'user','content':'hello'}],None,True)
   self.assertEqual([t['function']['name'] for t in payload['tools']],['get_business_summary'])
  finally:tools.skill_allowed.reset(token)
 async def test_reflection_approval_rollback_cycle(self):
  slug='research-dossier-writer';old=skills.get(slug);skills.feedback(self.thread,self.mid,'down','Please verify references')
  with db.connect() as c:c.execute('INSERT INTO task_logs(job_id,level,message,details_json,created_at) VALUES(?,?,?,?,?)',('not-a-job','error','fetch failed','{}',time.time())) if False else None
  proposal_text=old['markdown'].replace('version: 1','version: 2')+'\nVerify citations before answering.\n'
  with patch.object(agent_model,'json_value',new=AsyncMock(return_value=({'markdown':proposal_text},None))) as model:
   proposal=await skills.reflect(slug)
  self.assertEqual(model.await_args.args[2],False);self.assertEqual(skills.get(slug)['version'],1);self.assertEqual(proposal['status'],'pending');self.assertTrue(proposal['evidence']['feedback'])
  skills.review(proposal['id'],'approve');self.assertEqual(skills.get(slug)['version'],2);self.assertIn('Verify citations',skills.get(slug)['body'])
  restored=skills.rollback(slug,1);self.assertEqual(restored['version'],3);self.assertNotIn('Verify citations',restored['body']);self.assertEqual(skills.get_proposal(proposal['id'])['status'],'rolled_back')
 async def test_api_auth_and_approval_action(self):
  s=self.surface('lead');m=s['updateDataModel'];m.update(customer_name='Alice',budget_inr='0')
  async def approve(kind,params,broadcast,op):return op()
  tr=httpx.ASGITransport(app=main.app)
  with patch.object(config,'TOKEN','z'*32),patch.object(tools,'approve_mutation',approve):
   async with httpx.AsyncClient(transport=tr,base_url='http://testserver') as client:
    self.assertEqual((await client.post('/api/ui/action',json={'surface_id':s['surface_id'],'action_id':'save_lead','data_model':m},headers={'origin':'http://testserver'})).status_code,401)
    await client.post('/api/login',json={'token':'z'*32},headers={'origin':'http://testserver'})
    self.assertEqual((await client.post('/api/ui/action',json={'surface_id':s['surface_id'],'action_id':'save_lead','data_model':m},headers={'origin':'http://evil'})).status_code,403)
    tools.stopped=True;self.assertEqual((await client.post('/api/ui/action',json={'surface_id':s['surface_id'],'action_id':'save_lead','data_model':m},headers={'origin':'http://testserver'})).status_code,403)
    tools.stopped=False;r=await client.post('/api/ui/action',json={'surface_id':s['surface_id'],'action_id':'save_lead','data_model':m},headers={'origin':'http://testserver'});self.assertEqual(r.status_code,200,r.text);self.assertEqual(r.json()['updateDataModel']['status'],'Lead saved')
  self.assertEqual(len(business_rows()),1)
 def test_generated_surfaces_and_cleanup(self):
  good=ui.template('lead');bad={**good,'createSurface':{'title':'<script>x</script>'}}
  text='```a2ui\n'+json.dumps(good)+'\n```\n```a2ui\n'+json.dumps(bad)+'\n```'
  self.assertEqual(len(ui.generated_surfaces(self.thread,self.mid,text)),1);self.assertEqual(len(ui.surfaces(self.thread)),1)
  db.delete_or_clear(self.thread);self.assertEqual(len(ui.surfaces(self.thread)),0)

 def test_draft_order_and_export(self):
  s=self.surface('quote');m=s['updateDataModel'];m.update({'order_code':'Q-1','customer_name':'Alice','qty1':'2','rate1':'125'})
  out=ui.execute(s['surface_id'],'save_order',m)['updateDataModel'];self.assertEqual(out['totals']['total'],'295.00')
  from backend import business_ops
  self.assertEqual(business_ops.get('orders',out['record_id'])['status'],'draft');self.assertEqual(business_ops.summary()['active_orders'],0)
  c=self.surface('comparison');r=ui.execute(c['surface_id'],'export_xlsx',c['updateDataModel'])['updateDataModel'];self.assertIn(r['export']['format'],('xlsx','csv'));self.assertTrue((self.root/r['export']['path']).is_file())
  r=ui.execute(c['surface_id'],'export_pdf',c['updateDataModel'])['updateDataModel'];self.assertIn(r['export']['format'],('pdf','csv'));self.assertTrue((self.root/r['export']['path']).is_file())
 def test_skill_stale_proposals_and_reject(self):
  s=skills.get('code-error-fixer');a=skills.proposal(s['slug'],s['markdown'].replace('version: 1','version: 2')+'\nFix one thing.\n');b=skills.proposal(s['slug'],s['markdown'].replace('version: 1','version: 2')+'\nInspect logs.\n')
  skills.review(a['id'],'approve')
  with self.assertRaises(ValueError):skills.review(b['id'],'approve')
  skills.review(b['id'],'reject');self.assertEqual(skills.get_proposal(b['id'])['status'],'rejected')
 def test_mission_edit_cannot_expand_frozen_skill_tools(self):
  m=goal_agent.create('business quote',[{'title':'Summary','tool_name':'business_summary','args':{}}])
  with self.assertRaises(PermissionError):goal_agent.edit(m['id'],[{'title':'Send','tool_name':'send_telegram','args':{'text':'hello'}}])
 async def test_feedback_and_reflect_never_use_cloud(self):
  skills.feedback(self.thread,self.mid,'down','Correct the source')
  proposal_text=skills.get('code-error-fixer')['markdown'].replace('version: 1','version: 2')+'\nCheck tracebacks carefully.\n'
  with patch.object(agent_model,'json_value',new=AsyncMock(return_value=({'markdown':proposal_text},None))) as model:
   p=await skills.reflect('code-error-fixer')
  self.assertFalse(model.await_args.args[2]);self.assertIn('Correct the source',json.dumps(p['evidence']));self.assertNotIn('Check tracebacks carefully',skills.get('code-error-fixer')['body'])
 def test_generated_schema_validation_table_tamper(self):
  s=self.surface('comparison');m=s['updateDataModel'];m['rows'][0]['extra']='not allowed'
  with self.assertRaises(ValueError):ui.action_spec(s['surface_id'],'export_xlsx',m)

 def test_generated_buttons_obey_reply_skill_policy(self):
  mid=db.add_message(self.thread,'assistant','generated',skill_allowed={'search_knowledge'})
  surface=ui.register(self.thread,mid,ui.template('lead'))
  with self.assertRaises(PermissionError):ui.action_spec(surface['surface_id'],'save_lead',surface['updateDataModel'])
  with self.assertRaises(PermissionError):skills.check_chat_message(mid,'pc_action')
  skills.check_chat_message(mid,'search_knowledge')

def business_rows():
 from backend import business_ops
 return business_ops.list_records('leads')
