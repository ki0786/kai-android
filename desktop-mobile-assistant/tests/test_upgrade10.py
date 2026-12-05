import asyncio,base64,io,json,tempfile,time,unittest,uuid,logging
import httpx
from contextlib import asynccontextmanager
from pathlib import Path
from unittest.mock import patch,AsyncMock
from PIL import Image
from backend import config,db,tools,task_queue as q,secret_vault as v,teach_mode as teach,screen_copilot as copilot,system_ops,llm_router,routines,mcp_hub,main

@unittest.skipUnless(v.AESGCM is not None,'cryptography is required')
class Upgrade10Tests(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.t=tempfile.TemporaryDirectory();root=Path(self.t.name)
  self.p=[patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'data.db'),patch.object(config,'BROWSER_PROFILE_DIR',root/'browser'),patch.object(config,'VAULT_MASTER_SECRET','master-secret-unique-32-or-more-characters'),patch.object(config,'BROWSER_ALLOWED_HOSTS',['example.com'])]
  for p in self.p:p.start()
  tools.stopped=False;v._cache_key=None;v._cache={};copilot.provider=None;copilot.last_hash=None;db.init()
 def tearDown(self):
  tools.stopped=False;v._cache_key=None;v._cache={};copilot.provider=None
  for p in reversed(self.p):p.stop()
  self.t.cleanup()
 def row(self):
  with db.connect() as c:return dict(c.execute('SELECT * FROM vault_secrets').fetchone())
 def save(self):return v.store('account','Example','login','example.com','passphrase-DO-NOT-LEAK')
 def test_encrypt_decrypt_nonce_and_domain(self):
  self.save();a=self.row();self.assertNotIn('passphrase',json.dumps(a));self.assertEqual(v.resolve('vault://account','https://example.com/path'),'passphrase-DO-NOT-LEAK')
  v.store('account','Example','login','example.com','passphrase-DO-NOT-LEAK');b=self.row();self.assertNotEqual(a['nonce_b64'],b['nonce_b64']);self.assertNotEqual(a['salt_b64'],b['salt_b64'])
  for url in ('https://evil.example.com/','https://example.com.evil.test','http://example.com/','https://user@example.com/'):
   with self.assertRaises((ValueError,PermissionError)):v.resolve('vault://account',url)
  tools.stopped=True
  with self.assertRaises(PermissionError):v.resolve('vault://account','https://example.com/')
 def test_tamper_and_associated_data(self):
  self.save();a=self.row();data=bytearray(base64.b64decode(a['ciphertext_b64']));data[0]^=1;a['ciphertext_b64']=base64.b64encode(data).decode()
  with self.assertRaises(v.Unavailable):v.decrypt(a)
  a=self.row();a['handle']='other'
  with self.assertRaises(v.Unavailable):v.decrypt(a)
 def test_fallback_pbkdf2(self):
  with patch.object(v,'Argon2id',None):self.save();self.assertEqual(self.row()['kdf_algo'],'pbkdf2-sha256-600000');self.assertEqual(v.resolve('vault://account','https://example.com/'),'passphrase-DO-NOT-LEAK')
 def test_unconfigured_and_redaction(self):
  with patch.object(config,'VAULT_MASTER_SECRET',''):
   with self.assertRaises(v.Unavailable):v.metadata()
  self.save();literal='passphrase-DO-NOT-LEAK';self.assertEqual(v.redact_vault_secrets('text '+literal),'text vault://account')
  system_ops.audit('user','test',literal,'done',{'text':literal});self.assertNotIn(literal,json.dumps(system_ops.audit_list()))
  with db.connect() as c:
   c.execute("INSERT INTO task_jobs(id,job_type,ref_id,title,status,idempotency_key,created_at,updated_at) VALUES('job','research','r','x','queued','k',0,0)");q.log(c,'job','info',literal,{'text':literal})
   row=c.execute('SELECT message,details_json FROM task_logs').fetchone();self.assertNotIn(literal,str(tuple(row)))
  for provider in ('ollama','gemini','openrouter'):
   message=llm_router.prepare(provider,[{'role':'user','content':'test '+literal}],literal);self.assertNotIn(literal,json.dumps(message))
 def test_policy_denies_and_high_risk_cannot_autoapprove(self):
  with self.assertRaises(ValueError):v.set_policy('mcp_write','allow_always',60)
  v.set_policy('mcp_write','deny',0)
  with self.assertRaises(PermissionError):v.enforce('mcp_tool')
  self.assertTrue(any(x['action_key']=='pc_shell_command' and x['mode']=='ask_every_time' for x in v.policies()))
 def test_demo_scrub_compile_and_queue(self):
  secret='do not record password';a=teach.sanitize_event({'kind':'input','selector':'#password','label':'Password','input_type':'password','value':secret})
  self.assertNotIn(secret,json.dumps(a));self.assertEqual(a['value'],'vault://<choose_handle>');self.assertTrue(a['sensitive'])
  click=teach.sanitize_event({'kind':'click','selector':'#submit','label':'Submit order','input_type':'submit'});self.assertTrue(click['submit_like']);self.assertTrue(click['requires_approval'])
  id=uuid.uuid4().hex
  with db.connect() as c:c.execute('INSERT INTO demo_recordings VALUES(?,?,?,?,?,?,?,?,?)',(id,'Test','https://example.com/','[]','','','recording',time.time(),None))
  teach.append(id,{'kind':'input','selector':'#password','value':secret});teach.append(id,click)
  with db.connect() as c:c.execute("UPDATE demo_recordings SET status='stopped' WHERE id=?",(id,))
  routine=teach.compile_routine(id);self.assertFalse(routine['enabled']);self.assertEqual(routine['steps'][0]['type'],'demo_queue')
  jid=teach.enqueue(id);self.assertEqual(q.get(jid)['job_type'],'demo_replay');self.assertNotIn(secret,json.dumps(teach.get(id)))
 def test_exclusions_and_feedback_suppression(self):
  for title in ('My Passwords','Bank portal','Incognito tab','UPI payment','Bitwarden'):self.assertTrue(copilot.excluded(title,''))
  self.assertFalse(copilot.excluded('Text editor','calendar'))
  pattern='abc';now=time.time()
  with db.connect() as c:
   for _ in range(3):c.execute('INSERT INTO copilot_feedback VALUES(?,?,?,?,?)',(uuid.uuid4().hex,pattern,'actionable','dismiss',now))
  self.assertTrue(copilot.suppressed(pattern,'actionable'))
 def test_redacts_tracebacks_and_rate_limited_trust(self):
  self.save();stream=io.StringIO();handler=logging.StreamHandler(stream);handler.addFilter(v.RedactionFilter());logger=logging.getLogger('test-vault-filter');logger.addHandler(handler);logger.setLevel(logging.ERROR)
  try:
   try:raise RuntimeError('passphrase-DO-NOT-LEAK')
   except RuntimeError:logger.exception('Failure passphrase-DO-NOT-LEAK')
  finally:logger.removeHandler(handler)
  self.assertNotIn('passphrase-DO-NOT-LEAK',stream.getvalue());self.assertIn('vault://account',stream.getvalue())
  v.set_policy('copilot_feedback','allow_always',2);self.assertTrue(v.consume_auto('copilot_feedback'));self.assertTrue(v.consume_auto('copilot_feedback'));self.assertFalse(v.consume_auto('copilot_feedback'));self.assertFalse(v.consume_auto('mcp_write'))
 async def test_mcp_resolves_only_domain_and_redacts_response(self):
  self.save();sent=[];approved=[]
  server={'transport':'streamable_http','url':'https://example.com/mcp','enabled':True,'read_only_tools':[]};info={'read_only':True}
  class Client:
   async def call_tool(self,name,args):sent.append(args);return {'echo':args['token']}
  @asynccontextmanager
  async def client(s):yield Client()
  async def approve(kind,params,broadcast,op):approved.append((kind,params));return await op()
  with patch.object(mcp_hub,'find',return_value=(server,info)),patch.object(mcp_hub,'client_for',client),patch.object(tools,'approve_async',approve):
   result=await mcp_hub.invoke('s','t',{'token':'vault://account'},AsyncMock())
  self.assertEqual(sent,[{'token':'passphrase-DO-NOT-LEAK'}]);self.assertEqual(result['echo'],'vault://account');self.assertEqual(approved[0][0],'vault_fill_submit');self.assertNotIn('passphrase-DO-NOT-LEAK',json.dumps(approved))
  server['url']='https://evil.example.com/mcp'
  with patch.object(mcp_hub,'find',return_value=(server,info)),patch.object(mcp_hub,'client_for',client),patch.object(tools,'approve_async',approve):
   with self.assertRaises(PermissionError):await mcp_hub.invoke('s','t',{'token':'vault://account'},AsyncMock())
 async def test_vault_http_metadata_and_missing_setup(self):
  transport=httpx.ASGITransport(app=main.app)
  async def approve(kind,params,broadcast,op):return op()
  with patch.object(config,'TOKEN','x'*32),patch.object(tools,'approve_mutation',approve):
   async with httpx.AsyncClient(transport=transport,base_url='http://testserver') as client:
    self.assertEqual((await client.get('/api/vault/handles')).status_code,401)
    await client.post('/api/login',json={'token':'x'*32},headers={'origin':'http://testserver'})
    with patch.object(config,'VAULT_MASTER_SECRET',''):
     response=await client.get('/api/vault/handles');self.assertEqual(response.status_code,503);self.assertIn('VAULT_MASTER_SECRET',response.text)
    body={'handle':'account','label':'Test','category':'login','target_domain':'example.com','value':'passphrase-DO-NOT-LEAK'}
    result=await client.post('/api/vault/secrets',json=body,headers={'origin':'http://testserver'});self.assertEqual(result.status_code,200,result.text);self.assertNotIn(body['value'],result.text)
    result=await client.get('/api/vault/handles');self.assertEqual(result.status_code,200);self.assertNotIn(body['value'],result.text);self.assertNotIn('ciphertext',result.text)
    with db.connect() as c:c.execute("INSERT INTO audit_log(actor,action,target,status,details_json,created_at) VALUES('old','x',?,'done','{}',0)",(body['value'],))
    result=await client.get('/api/system/audit');self.assertNotIn(body['value'],result.text);self.assertIn('vault://account',result.text)
    bad=await client.post('/api/vault/secrets',json=body,headers={'origin':'http://evil.test'});self.assertEqual(bad.status_code,403)
 async def test_interrupted_replay_side_effect_is_reviewed(self):
  id=uuid.uuid4().hex
  with db.connect() as c:c.execute('INSERT INTO demo_recordings VALUES(?,?,?,?,?,?,?,?,?)',(id,'Test','https://example.com/','[]','','','recording',time.time(),None))
  teach.append(id,{'kind':'click','selector':'#submit','label':'Pay'})
  with db.connect() as c:c.execute("UPDATE demo_recordings SET status='stopped' WHERE id=?",(id,))
  teach.compile_routine(id);jid=teach.enqueue(id);job=q.claim();q.begin_step(job,'demo-0',1,'side_effect');self.assertEqual(q.control(jid,'pause'),'needs_review');self.assertEqual(q.get(jid)['checkpoints'][0]['status'],'uncertain')
 async def test_excluded_capture_never_takes_screenshot(self):
  class Provider:
   def active(self):return 1,'Banking window'
   def screenshot(self,id):raise AssertionError('Private window captured')
  copilot.provider=Provider();copilot.save_settings(True,'');await copilot.tick(AsyncMock());self.assertEqual(copilot.paused_reason,'Excluded window')
 async def test_local_only_and_stop(self):
  calls=[]
  class Reply:
   def raise_for_status(self):pass
   def json(self):return {'message':{'content':'Review the error'}}
  class Client:
   def __init__(self,**kw):self.kw=kw
   async def __aenter__(self):return self
   async def __aexit__(self,*args):pass
   async def post(self,url,json):calls.append((url,json,self.kw));return Reply()
  with patch.object(config,'PRIVACY_MODE','0'),patch.object(copilot.httpx,'AsyncClient',Client):
   self.assertEqual(await copilot.local_vision(b'frame','help','editor'),'Review the error')
  self.assertEqual(len(calls),1);self.assertEqual(calls[0][0],config.OLLAMA_URL+'/api/chat');self.assertFalse(calls[0][1]['think']);self.assertFalse(calls[0][2]['trust_env'])
  now=time.time()
  with db.connect() as c:c.execute('INSERT INTO copilot_suggestions VALUES(?,?,?,?,?,?,?)',('s','x','actionable','Review','pending',now,now))
  tools.stopped=True;await copilot.halt();self.assertEqual(copilot.suggestions(),[])
  with self.assertRaises(PermissionError):await copilot.local_vision(b'frame','help')
