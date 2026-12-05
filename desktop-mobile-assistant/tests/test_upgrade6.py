import asyncio
import builtins
import io
import json
import tempfile
import unittest
import zipfile
from contextlib import asynccontextmanager
from pathlib import Path
from unittest.mock import patch
from backend import config,db,tools,business_ops,mcp_hub,exporter,system_ops,llm_router,routines

class Upgrade6(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
  self.ps=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'profile'),patch.object(config,'MCP_ENABLED',True),patch.object(config,'MCP_CONFIG_PATH','workspace/mcp_servers.json')]
  for p in self.ps:p.start()
  tools.stopped=False;mcp_hub.servers.clear();mcp_hub.discovered.clear();mcp_hub.server_state.clear();mcp_hub.server_state.clear();db.init()
 def tearDown(self):
  tools.stopped=False;mcp_hub.servers.clear();mcp_hub.discovered.clear();mcp_hub.server_state.clear()
  for p in reversed(self.ps):p.stop()
  self.tmp.cleanup()
 def server(self,**kw):
  return {'servers':{'demo':{'transport':'stdio','enabled':True,'command':'python','args':[],'env_allowlist':['EXAMPLE_KEY'],'read_only_tools':[],**kw}}}
 def test_validation_and_redaction(self):
  for cmd in ('/bin/python','bash','python;rm','../python','python.exe'):
   with self.assertRaises(ValueError):mcp_hub.validate(self.server(command=cmd))
  for url in ('http://192.168.1.2/mcp','http://169.254.169.254/','https://169.254.169.254/mcp','https://127.0.0.1/mcp','https://u:p@example.com/mcp','https://example.com/mcp?secret=yes'):
   with self.assertRaises(ValueError):mcp_hub.validate_url(url)
  self.assertEqual(mcp_hub.validate_url('http://localhost:8000/mcp'),'http://localhost:8000/mcp')
  self.assertEqual(mcp_hub.validate_url('https://example.com/mcp'),'https://example.com/mcp')
  with self.assertRaises(ValueError):mcp_hub.path() if False else tools.safe_path('../escape')
  data=self.server(args=['secret-argument'],env_allowlist=['SECRET_API_KEY']);mcp_hub.servers.update(mcp_hub.validate(data))
  public=json.dumps([mcp_hub.status(),mcp_hub.public_servers()]);self.assertNotIn('secret-argument',public);self.assertNotIn('SECRET_API_KEY',public)
 def test_path_containment(self):
  with patch.object(config,'MCP_CONFIG_PATH','workspace/../../outside.json'):
   with self.assertRaises(ValueError):mcp_hub.path()
 def test_workbook_exact_gst_and_injection(self):
  order=business_ops.save('orders',{'order_code':'A-1','customer_name':'=evil','item_summary':'desk','subtotal_inr':'100.00','gst_rate_pct':'18','advance_inr':'20'})
  r=exporter.business_xlsx();p=self.root/r['path'];self.assertTrue(p.is_file());self.assertTrue(str(p).startswith(str(self.root/'outputs/exports')))
  try:from openpyxl import load_workbook
  except ImportError:self.assertEqual(r['format'],'zip');return
  wb=load_workbook(p);self.assertEqual(wb.sheetnames,['Summary','Orders','Leads','Inventory','Supplier Dues']);ws=wb['Orders'];data=dict(zip([c.value for c in ws[1]],[c.value for c in ws[2]]))
  self.assertEqual(data['customer_name'],"'=evil");self.assertEqual(data['cgst_inr'],'9.00');self.assertEqual(data['sgst_inr'],'9.00');self.assertEqual(data['total_inr'],'118.00');self.assertEqual(data['balance_inr'],'98.00');wb.close()
  self.assertEqual(system_ops.audit_list('export_business')[0]['status'],'completed')
 def test_pdf_if_reportlab_available(self):
  try:import reportlab
  except ImportError:self.skipTest('reportlab not installed')
  from pypdf import PdfReader
  order=business_ops.save('orders',{'order_code':'X-42','customer_name':'Alice','item_summary':'Desk','subtotal_inr':'100','gst_rate_pct':'18'})
  out=exporter.document('invoice',order['id'],'pdf');self.assertEqual(out['format'],'pdf')
  text=' '.join(p.extract_text() for p in PdfReader(str(self.root/out['path'])).pages)
  self.assertIn('X-42',text);self.assertIn('9.00',text);self.assertIn('118.00',text)
 def test_missing_optional_fallback(self):
  real=builtins.__import__
  def missing(name,*args,**kw):
   if name.startswith(('openpyxl','reportlab')):raise ImportError('not installed')
   return real(name,*args,**kw)
  order=business_ops.save('orders',{'order_code':'X','customer_name':'Alice','item_summary':'Desk','subtotal_inr':'100','gst_rate_pct':'18'})
  with patch('builtins.__import__',side_effect=missing):
   r=exporter.business_xlsx();self.assertEqual(r['format'],'zip')
   with zipfile.ZipFile(self.root/r['path']) as z:self.assertIn('Orders.csv',z.namelist());self.assertIn(b'9.00',z.read('Orders.csv'))
   d=exporter.document('quote',order['id'],'pdf');self.assertEqual(d['format'],'html');self.assertEqual(d['requested_format'],'pdf');self.assertIn('print-ready',d['warning'])
  with self.assertRaises((ValueError,LookupError)):exporter.document('routine','../../private','md')
  with self.assertRaises(ValueError):exporter.document('chat','x','../../pdf')
  tools.stopped=True
  with self.assertRaises(PermissionError):exporter.business_xlsx()
 def fake(self):
  class Client:
   async def list_tools(self):return {'tools':[{'name':'read','input_schema':{'type':'object','properties':{}},'annotations':{'readOnlyHint':True}},{'name':'write','inputSchema':{'type':'object','properties':{}}}]}
   async def call_tool(self,name,args):return {'name':name,'arguments':args}
  @asynccontextmanager
  async def client(server):yield Client()
  return client
 async def test_discovery_read_write_approval_audit(self):
  mcp_hub.servers.update(mcp_hub.validate(self.server()));events=[]
  async def broadcast(v):
   events.append(v)
   if v['type']=='approval_request':tools.pending[v['id']].set_result(True)
  with patch.object(mcp_hub,'installed',return_value=True),patch.object(mcp_hub,'client_for',self.fake()):
   discovered=await mcp_hub.test_server('demo');self.assertTrue(discovered['tools'][0]['read_only']);self.assertFalse(discovered['tools'][1]['read_only'])
   result=await mcp_hub.invoke('demo','read',{'x':1},broadcast);self.assertEqual(result['name'],'read');self.assertFalse(events)
   result=await mcp_hub.invoke('demo','write',{'x':2},broadcast);self.assertEqual(result['name'],'write');self.assertEqual(events[0]['type'],'approval_request')
   self.assertEqual(len(system_ops.audit_list('mcp_call')),2)
   names=[x['function']['name'] for x in llm_router.make_request('ollama','qwen3.5:4b',[],None,True)[2]['tools']];self.assertIn('mcp__demo__read',names)
   result=await routines.step({'type':'mcp__demo__read','params':{'q':'{{prev_output}}'}},'hello','','run',broadcast);self.assertEqual(json.loads(result)['arguments']['q'],'hello')
   tools.stopped=True
   with self.assertRaises(PermissionError):await mcp_hub.invoke('demo','read',{},broadcast)
   self.assertEqual(system_ops.audit_list('mcp_call')[0]['status'],'blocked_or_rejected')
 async def test_llm_stream_routes_mcp_tool(self):
  import httpx
  from unittest.mock import AsyncMock
  mcp_hub.servers.update(mcp_hub.validate(self.server()))
  with patch.object(mcp_hub,'installed',return_value=True),patch.object(mcp_hub,'client_for',self.fake()):await mcp_hub.test_server('demo')
  count=0;payloads=[];real=httpx.AsyncClient
  def handler(req):
   nonlocal count
   count+=1;payloads.append(json.loads(req.content))
   if count==1: data={'message':{'tool_calls':[{'function':{'name':'mcp__demo__read','arguments':{'x':3}}}]},'done':True}
   else:data={'message':{'content':'done'},'done':True}
   return httpx.Response(200,text=json.dumps(data)+'\n')
  with patch.object(llm_router.httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(handler),**kw)),patch.object(mcp_hub,'invoke',new_callable=AsyncMock,return_value={'ok':True}) as invoke:
   events=[x async for x in llm_router.ollama_stream('qwen3.5:4b',[{'role':'user','content':'read'}],'system')]
  invoke.assert_awaited_once();self.assertIn('done',events);self.assertTrue(any(x.get('function',{}).get('name')=='mcp__demo__read' for x in payloads[0]['tools']))
 async def test_rejection_never_calls_write_tool(self):
  mcp_hub.servers.update(mcp_hub.validate(self.server()))
  events=[]
  async def broadcast(v):
   events.append(v)
   if v['type']=='approval_request':tools.pending[v['id']].set_result(False)
  called=[]
  class Client:
   async def list_tools(self):return {'tools':[{'name':'write','input_schema':{'type':'object'}}]}
   async def call_tool(self,*args):called.append(args);return {}
  @asynccontextmanager
  async def fake(server):yield Client()
  with patch.object(mcp_hub,'installed',return_value=True),patch.object(mcp_hub,'client_for',fake):
   await mcp_hub.test_server('demo')
   with self.assertRaises(PermissionError):await mcp_hub.invoke('demo','write',{'value':1},broadcast)
  self.assertFalse(called);self.assertEqual(system_ops.audit_list('mcp_call')[0]['status'],'blocked_or_rejected')
 async def test_approval_rejection_and_stop_cancels(self):
  mcp_hub.servers.update(mcp_hub.validate(self.server()));started=asyncio.Event()
  async def broadcast(v):
   if v['type']=='approval_request':started.set()
  with patch.object(mcp_hub,'installed',return_value=True),patch.object(mcp_hub,'client_for',self.fake()):
   await mcp_hub.test_server('demo')
   job=asyncio.create_task(mcp_hub.invoke('demo','write',{},broadcast));await asyncio.wait_for(started.wait(),2);tools.stop();await mcp_hub.cancel_all()
   self.assertTrue(job.done());self.assertFalse(tools.pending);self.assertEqual(system_ops.audit_list('mcp_call')[0]['status'],'cancelled')
 async def test_http_auth_and_redaction(self):
  import httpx
  from backend.main import app
  mcp_hub.servers.update(mcp_hub.validate(self.server(args=['my-secret'])))
  with patch.object(config,'TOKEN','a'*32):
   async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app),base_url='http://testserver') as c:
    self.assertEqual((await c.get('/api/mcp/status')).status_code,401)
    self.assertEqual((await c.post('/api/login',headers={'origin':'http://testserver'},json={'token':'a'*32})).status_code,200)
    r=await c.get('/api/mcp/servers');self.assertEqual(r.status_code,200);self.assertNotIn('my-secret',r.text)
    self.assertEqual((await c.post('/api/export/business-xlsx',headers={'origin':'http://evil.test'})).status_code,403)
    self.assertEqual((await c.get('/api/system/doctor')).json()['mcp']['state'], 'yellow')
