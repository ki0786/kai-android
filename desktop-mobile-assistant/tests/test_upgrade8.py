import asyncio,concurrent.futures,tempfile,time,unittest
from pathlib import Path
from unittest.mock import patch,AsyncMock
import httpx
from backend import config,db,tools,task_queue as q,goal_agent as agent,deep_research as research,main

class QueueTests(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
  self.ps=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'BRAVE_SEARCH_API_KEY','')]
  for p in self.ps:p.start()
  tools.stopped=False;q.active.clear();q.broadcast_fn=None;db.init()
 def tearDown(self):
  tools.stopped=False;q.broadcast_fn=None;q.active.clear()
  for p in reversed(self.ps):p.stop()
  self.tmp.cleanup()
 def new(self):return q.enqueue('mission','ref-'+str(time.time_ns()),'test')
 def test_claim_atomic_and_lease(self):
  id=self.new()
  with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:results=list(pool.map(lambda n:q.claim('w'+str(n)),range(12)))
  self.assertEqual(len([r for r in results if r]),1);self.assertEqual(q.get(id)['status'],'running')
  self.assertFalse(q.heartbeat(id,'not-owner'));self.assertEqual(q.recover(auto=True),[])
 def test_readonly_checkpoint_restart(self):
  id=self.new();job=q.claim();q.begin_step(job,'one',1,'read_only');q.finish_step(job,'one',{'v':17});q.begin_step(job,'two',2,'read_only')
  with db.connect() as c:c.execute('UPDATE task_jobs SET lease_expires_at=? WHERE id=?',(time.time()-1,id))
  self.assertEqual(q.recover(auto=True)[0][1],'queued');job=q.claim();done,value=q.begin_step(job,'one',1,'read_only');self.assertTrue(done);self.assertEqual(value,{'v':17});self.assertEqual(q.begin_step(job,'two',2,'read_only'),(False,None))
 def test_four_effect_types_never_replayed(self):
  for kind in ('pc_action','send_telegram','browser_task','mcp_write'):
   with self.subTest(kind=kind):
    id=self.new();job=q.claim();q.begin_step(job,kind,0,'side_effect')
    with db.connect() as c:c.execute('UPDATE task_jobs SET lease_expires_at=? WHERE id=?',(time.time()-1,id))
    q.recover(auto=True);self.assertEqual(q.get(id)['status'],'needs_review');self.assertIsNone(q.claim())
    with self.assertRaises(ValueError):q.control(id,'resume')
    q.resolve(id,'cancel')
 async def test_backoff_and_retry_classification(self):
  id=self.new();j=q.claim()
  async def fail():raise httpx.ConnectTimeout('lost')
  with self.assertRaises(q.RetryLater):await q.step(j,'fetch',0,'read_only',fail)
  row=q.get(id);self.assertEqual(row['status'],'queued');self.assertGreater(row['next_run_at'],time.time());self.assertEqual(row['checkpoints'][0]['attempts'],1)
  with db.connect() as c:c.execute('UPDATE task_jobs SET next_run_at=0 WHERE id=?',(id,))
  j=q.claim()
  with self.assertRaises(q.RetryLater):await q.step(j,'fetch',0,'read_only',fail)
  self.assertGreater(q.get(id)['next_run_at']-time.time(),1)
  with db.connect() as c:c.execute('UPDATE task_jobs SET next_run_at=0 WHERE id=?',(id,))
  j=q.claim()
  with self.assertRaises(q.RetryLater):await q.step(j,'fetch',0,'read_only',fail)
  self.assertEqual(q.get(id)['status'],'failed');self.assertEqual(q.control(id,'retry'),'queued')
 async def test_effect_failure_and_review_endpoint_confirmation(self):
  id=self.new();j=q.claim()
  async def fail():raise TimeoutError('unknown')
  with self.assertRaises(q.ReviewRequired):await q.step(j,'pc_action',0,'side_effect',fail)
  self.assertEqual(q.get(id)['status'],'needs_review')
  with self.assertRaises(main.HTTPException):await main.queue_review(id,main.QueueReviewInput(decision='replay_step'))
  self.assertEqual(q.get(id)['status'],'needs_review')
  with patch.object(tools,'approve_async',new=AsyncMock(side_effect=PermissionError('rejected'))):
   with self.assertRaises(main.HTTPException):await main.queue_review(id,main.QueueReviewInput(decision='replay_step',confirm_side_effect=True))
  self.assertEqual(q.get(id)['status'],'needs_review')
  async def approve(kind,params,broadcast,op):return await op()
  # generic test mission doesn't have a reference row; sync is a harmless update.
  with patch.object(tools,'approve_async',approve),patch.object(q,'announce',new=AsyncMock()):
   await main.queue_review(id,main.QueueReviewInput(decision='replay_step',confirm_side_effect=True))
  self.assertEqual(q.get(id)['status'],'queued');self.assertEqual(q.get(id)['checkpoints'][0]['status'],'pending')
 def test_stop_fences_and_audit(self):
  id=self.new();j=q.claim();q.begin_step(j,'telegram',0,'side_effect');q.stop_all();self.assertEqual(q.get(id)['status'],'needs_review')
  self.assertIsNone(q.claim())
  with self.assertRaises(PermissionError):q.resolve(id,'replay_step')
  with self.assertRaises(PermissionError):q.enqueue('mission','x','x')
  with self.assertRaises(q.LostLease):q.finish_step(j,'telegram',{'sent':True})
  q.reset_stop();q.resolve(id,'skip_as_completed');self.assertEqual(q.get(id)['status'],'queued')
  with db.connect() as c:self.assertTrue(c.execute("SELECT 1 FROM audit_log WHERE action='task_resolve_review'").fetchone())
 async def test_research_resumes_without_repeat(self):
  calls={'model':0,'fetch':0}
  async def model(*args):
   calls['model']+=1
   if 'queries' in args[1].lower():return ['a','b','c'],None
   return {'summary':'Summary','findings':[{'text':'Evidence','sources':[1]}],'actions':[]},None
  async def fetch(url):calls['fetch']+=1;return url,'<p>Long public evidence text for this example and additional valid content.</p>'
  rid,id=q.create_research('topic','quick',['https://example.com'],False);j=q.claim()
  with patch.object(research.agent_model,'json_value',model),patch.object(research,'fetch',fetch):
   # Persist first step as if a prior process had completed it.
   q.begin_step(j,'queries',0,'read_only');q.finish_step(j,'queries',['a','b','c'])
   q.control(id,'pause');q.control(id,'resume');j=q.claim();await q.run_job(j)
  self.assertEqual(q.get(id)['status'],'completed');self.assertEqual(calls,{'model':1,'fetch':1});self.assertIn('Evidence',research.get(rid)['report_md'])
 async def test_mission_resumes_checkpoint_and_context(self):
  plan=[{'title':'First','tool_name':'business_summary','args':{}},{'title':'Second','tool_name':'knowledge_query','args':{'query':'{{prev_output}}'}}]
  m=agent.create('test',plan);id=q.create_mission(m['id']);j=q.claim();q.begin_step(j,'mission:0',0,'read_only');q.finish_step(j,'mission:0',{'result':'kept'})
  q.control(id,'pause');q.control(id,'resume');j=q.claim();calls=[]
  async def run(name,args,broadcast):calls.append((name,args));return {'ok':True}
  with patch.object(agent,'run_tool',run):await q.run_job(j)
  self.assertEqual(q.get(id)['status'],'completed');self.assertEqual(len(calls),1);self.assertIn('kept',calls[0][1]['query']);self.assertEqual(agent.get(m['id'])['status'],'completed')
 async def test_pause_active_side_effect_quarantines(self):
  id=self.new();j=q.claim();q.begin_step(j,'browser',0,'side_effect');self.assertEqual(q.control(id,'pause'),'needs_review');self.assertEqual(q.get(id)['checkpoints'][0]['status'],'uncertain')
  with self.assertRaises(q.LostLease):q.finish_step(j,'browser',{})
 def test_new_lease_fences_old_worker_even_same_process(self):
  id=self.new();old=q.claim();q.begin_step(old,'read',1,'read_only')
  with db.connect() as c:c.execute('UPDATE task_jobs SET lease_expires_at=? WHERE id=?',(time.time()-1,id))
  q.recover(auto=True);new=q.claim();self.assertNotEqual(old['worker_id'],new['worker_id']);q.begin_step(new,'read',1,'read_only')
  with self.assertRaises(q.LostLease):q.finish_step(old,'read',{'stale':True})
  q.finish_step(new,'read',{'fresh':True});self.assertEqual(q.get(id)['checkpoints'][0]['state'],{'fresh':True})
 async def test_http_auth_origin_and_review(self):
  transport=httpx.ASGITransport(app=main.app)
  with patch.object(config,'TOKEN','x'*32):
   async with httpx.AsyncClient(transport=transport,base_url='http://testserver') as client:
    self.assertEqual((await client.get('/api/queue/jobs')).status_code,401)
    self.assertEqual((await client.post('/api/login',json={'token':'x'*32},headers={'origin':'http://testserver'})).status_code,200)
    self.assertEqual((await client.get('/api/queue/jobs')).status_code,200)
    id=self.new();job=q.claim();q.begin_step(job,'pc',0,'side_effect');q.control(id,'pause')
    self.assertEqual((await client.post('/api/queue/jobs/'+id+'/resolve-review',json={'decision':'skip_as_completed','confirm_side_effect':True},headers={'origin':'http://evil.example'})).status_code,403)
    self.assertEqual((await client.post('/api/queue/jobs/'+id+'/resolve-review',json={'decision':'skip_as_completed'},headers={'origin':'http://testserver'})).status_code,400)
    self.assertEqual((await client.post('/api/queue/jobs/'+id+'/resolve-review',json={'decision':'cancel','confirm_side_effect':True},headers={'origin':'http://testserver'})).status_code,200)
    self.assertEqual(q.get(id)['status'],'cancelled')

 async def test_cancel_active_effect_remains_under_review(self):
  id=self.new();j=q.claim();q.begin_step(j,'send',0,'side_effect')
  self.assertEqual(q.control(id,'cancel'),'needs_review');self.assertEqual(q.get(id)['checkpoints'][0]['status'],'uncertain')
  self.assertEqual(q.resolve(id,'cancel'),'cancelled')

 async def test_each_effect_failure_never_automatically_replays(self):
  for kind in ('pc_action','send_telegram','browser_task','mcp_write'):
   id=self.new();j=q.claim();called=[]
   async def failure():called.append(1);raise TimeoutError('outcome unknown')
   with self.assertRaises(q.ReviewRequired):await q.step(j,kind,0,'side_effect',failure)
   self.assertEqual(q.get(id)['status'],'needs_review');self.assertIsNone(q.claim());self.assertEqual(len(called),1)
   q.resolve(id,'cancel')
