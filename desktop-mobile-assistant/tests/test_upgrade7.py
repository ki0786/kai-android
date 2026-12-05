import asyncio
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch,AsyncMock
import httpx
from backend import config,db,tools,deep_research as research,data_analyst as analyst,goal_agent as agent,exporter,system_ops

class Upgrade7(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
  self.ps=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'profile'),patch.object(config,'BRAVE_SEARCH_API_KEY','')]
  for p in self.ps:p.start()
  tools.stopped=False;db.init()
 def tearDown(self):
  tools.stopped=False
  for p in reversed(self.ps):p.stop()
  self.tmp.cleanup()
 def test_url_reject(self):
  for url in ['http://localhost/','https://127.0.0.1/','http://10.0.0.2','http://192.168.1.1','http://169.254.169.254/','http://224.0.0.1/','http://[::1]/','file:///etc/passwd','http://user:pass@example.com/']:
   with self.subTest(url=url):
    with self.assertRaises(ValueError):research.url_check(url)
  self.assertEqual(research.url_check('https://example.com/a#x'),'https://example.com/a')
 async def test_dns_rebinding_block(self):
  loop=asyncio.get_running_loop()
  for ip in ['127.0.0.1','10.1.2.3','192.168.2.1','169.254.169.254','224.0.0.1']:
   with patch.object(loop,'getaddrinfo',new=AsyncMock(return_value=[(2,1,6,'',(ip,80))])):
    with self.assertRaises(ValueError):await research.public_addresses('evil.example',80)
  with patch.object(loop,'getaddrinfo',new=AsyncMock(return_value=[(2,1,6,'',('93.184.216.34',80))])):
   self.assertEqual(await research.public_addresses('example.com',80),['93.184.216.34'])
 async def test_guard_connects_only_to_validated_ip(self):
  from httpcore._backends.anyio import AnyIOBackend
  guard=research.Guard('example.com')
  with patch.object(research,'public_addresses',new=AsyncMock(return_value=['93.184.216.34'])),patch.object(AnyIOBackend,'connect_tcp',new=AsyncMock(return_value='stream')) as connect:
   self.assertEqual(await guard.connect_tcp('example.com',443),'stream');self.assertEqual(connect.await_args.args[0],'93.184.216.34')
   with self.assertRaises(ValueError):await guard.connect_tcp('other.example',443)
 def test_no_generated_code_execution(self):
  import ast
  tree=ast.parse(Path(analyst.__file__).read_text())
  self.assertFalse([n for n in ast.walk(tree) if isinstance(n,ast.Call) and isinstance(n.func,ast.Name) and n.func.id in ('eval','exec')])
 async def test_research_stop_cancels_job(self):
  started=asyncio.Event()
  async def broadcast(x):pass
  async def model(*a):started.set();await asyncio.sleep(30)
  with patch.object(research.agent_model,'json_value',model):
   rid=research.start('Topic','quick',['https://example.com'],False,broadcast)
   await asyncio.wait_for(started.wait(),3);tools.stop();await research.cancel_all()
   self.assertEqual(research.get(rid)['status'],'cancelled')
 async def test_redirect_to_private_and_body_cap(self):
  def handler(req):return httpx.Response(302,headers={'Location':'http://169.254.169.254/latest/meta-data'})
  with patch.object(research,'transport_for',return_value=httpx.MockTransport(handler)):
   with self.assertRaises(ValueError):await research.fetch('https://example.com/a')
  with patch.object(research,'transport_for',return_value=httpx.MockTransport(lambda req:httpx.Response(200,content=b'x'*(2*1024*1024+1),headers={'content-type':'text/plain'}))):
   with self.assertRaises(ValueError):await research.fetch('https://example.com/a')
 def test_html_fallback(self):
  with patch.dict('sys.modules',{'trafilatura':None}):
   result=research.extract('<html><nav>menu</nav><p>Article text</p><script>secret()</script><p>Second</p></html>')
  self.assertIn('Article text',result);self.assertNotIn('secret',result);self.assertNotIn('menu',result)
 async def test_dossier_job_and_export(self):
  events=[]
  async def broadcast(x):events.append(x)
  async def model(*a,**kw):
   if 'queries' in a[1].lower():return ['one','two','three'],None
   return {'summary':'Summary','findings':[{'text':'Price reported','sources':[1,99]}],'actions':['Check source']},None
  async def fetch(url):return (url,'<p>Document contains reliable information for this research topic and citation.</p>')
  rid=research.create('Test competitors','quick')
  with patch.object(research.agent_model,'json_value',model),patch.object(research,'fetch',fetch):job=await research.perform(rid,['https://example.com/article'],False,broadcast)
  self.assertEqual(job['status'],'completed');self.assertIn('Price reported [1]',job['report_md']);self.assertIn('https://example.com/article',job['report_md']);self.assertTrue((self.root/job['output_path']).exists())
  r=exporter.document('research',rid,'md');self.assertTrue((self.root/r['path']).is_file());x=exporter.document('research',rid,'xlsx');self.assertIn(x['format'],('xlsx','zip'))
 def test_data_profile_aggregation_chart_and_containment(self):
  d=analyst.save('a.csv',b'category,price\nA,0.10\nB,0.20\nA,0.20\n');source={'type':'dataset','id':d['id']}
  p=analyst.profile(source);self.assertEqual(p['rows'],3);stats=p['fields'][1]['stats'];self.assertEqual(stats['sum'],'0.50');self.assertEqual(stats['median'],'0.20');self.assertEqual(stats['mean_exact'],'1/6')
  result=analyst.execute(source,{'group_by':'category','metric_col':'price','agg':'sum','chart_type':'bar','top_n':5,'sort_desc':True,'filters':[]})
  self.assertEqual(result['rows'][0]['group'],'A');self.assertEqual(result['rows'][0]['value'],'0.30');self.assertTrue((self.root/result['chart_path']).is_file())
  with self.assertRaises(ValueError):analyst.dataset_path('../secret.csv')
  with self.assertRaises(ValueError):analyst.execute(source,{'agg':'sum','metric_col':'price','code':'__import__("os")'})
  self.assertEqual(system_ops.audit_list('dataset_analysis')[0]['status'],'completed')
 async def test_ask_validated_model(self):
  d=analyst.save('a.csv',b'group,n\na,1\na,2\nb,3\n');source={'type':'dataset','id':d['id']}
  async def model(*args):return {'filters':[],'group_by':'group','metric_col':'n','agg':'mean','top_n':5,'chart_type':'none','sort_desc':True},None
  with patch.object(analyst.agent_model,'json_value',model):r=await analyst.ask(source,'mean grouped')
  self.assertEqual(r['rows'][0]['value'],'3');self.assertEqual(r['rows'][1]['value_exact'],'3/2')
 async def test_mission_plan_edit_and_delivery(self):
  async def model(*args):return [{'title':'Check business','tool_name':'business_summary','args':{}}],None
  async def broadcast(v):pass
  with patch.object(agent.agent_model,'json_value',model):m=await agent.plan_goal('Check business')
  self.assertEqual(m['status'],'planned')
  rid=research.create('Sources','quick');research.update(rid,status='completed',report_md='# Report\nSource',sources_json='[]')
  plan=[{'title':'Check business','tool_name':'business_summary','args':{}},{'title':'Export','tool_name':'export_deliverable','args':{'kind':'research','id':rid,'format':'md'}}]
  agent.edit(m['id'],plan);agent.start(m['id'],broadcast);await asyncio.gather(agent.active[m['id']]);done=agent.get(m['id'])
  self.assertEqual(done['status'],'completed');self.assertEqual(len(done['deliverables']),1);self.assertTrue((self.root/done['deliverables'][0]).exists());self.assertEqual(len(system_ops.audit_list('mission_step')),2)
 async def test_approval_waiting_and_stop(self):
  events=[];signal=asyncio.Event()
  async def broadcast(v):
   events.append(v)
   if v.get('type')=='approval_request':signal.set()
  m=agent.create('Open app',[{'title':'Open','tool_name':'pc_action','requires_approval':False,'args':{'kind':'command','params':{'name':'system_info'}}}]);self.assertTrue(m['steps'][0]['requires_approval'])
  agent.start(m['id'],broadcast);await asyncio.wait_for(signal.wait(),3);self.assertEqual(agent.get(m['id'])['status'],'waiting_for_approval');tools.stop();await agent.cancel_all();self.assertEqual(agent.get(m['id'])['status'],'cancelled');self.assertFalse(tools.pending)
  with self.assertRaises(PermissionError):agent.start(m['id'],broadcast)
 async def test_transient_retry_only_safe(self):
  m=agent.create('Summary',[{'title':'Read','tool_name':'business_summary','args':{}}]);attempts=[]
  async def tool(*a):
   attempts.append(1)
   if len(attempts)==1:raise TimeoutError()
   return {'ok':True}
  async def broadcast(v):pass
  with patch.object(agent,'run_tool',tool):
   agent.start(m['id'],broadcast);await asyncio.gather(agent.active[m['id']])
  self.assertEqual(len(attempts),2);self.assertEqual(agent.get(m['id'])['status'],'completed')
 async def test_api_auth_csrf_and_chart(self):
  from backend.main import app
  with patch.object(config,'TOKEN','a'*32):
   async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app),base_url='http://testserver') as c:
    self.assertEqual((await c.get('/api/research/jobs')).status_code,401)
    self.assertEqual((await c.post('/api/login',headers={'Origin':'http://testserver'},json={'token':'a'*32})).status_code,200)
    self.assertEqual((await c.post('/api/analyst/profile',headers={'Origin':'http://evil'},json={'source':{'type':'business','name':'orders'}})).status_code,403)
    self.assertEqual((await c.post('/api/analyst/profile',headers={'Origin':'http://testserver'},json={'source':{'type':'business','name':'orders'}})).status_code,200)
    self.assertEqual((await c.post('/api/research/run',headers={'Origin':'http://testserver'},json={'topic':'x','urls':['http://127.0.0.1/']})).status_code,400)
