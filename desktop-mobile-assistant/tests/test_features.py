import copy
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from fastapi.testclient import TestClient
from backend import config, db, llm_router, tools
from backend.main import app, system_prompt

class FeatureAPI(unittest.TestCase):
 def test_memory_presets_reminders_and_clipboard(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d); inbox=root/'inbox'; out=root/'outputs'; images=root/'chat_images'
   for x in (inbox,out,images): x.mkdir()
   with patch.object(config,'TOKEN','x'*32),patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'SHORTCUTS',root/'shortcuts.json'):
    with TestClient(app,base_url='http://testserver') as c:
     h={'origin':'http://testserver'}
     self.assertEqual(c.get('/api/memories').status_code,401)
     self.assertEqual(c.post('/api/login',headers=h,json={'token':'x'*32}).status_code,200)
     self.assertEqual(len(c.get('/api/presets').json()),4)
     with c.websocket_connect('/ws',headers=h) as ws:
      m=c.post('/api/memories',headers=h,json={'content':'likes mango'}).json()
      self.assertEqual(ws.receive_json()['type'],'meta_updated')
     self.assertIn('likes mango',system_prompt())
     self.assertEqual(c.patch('/api/memories/'+str(m['id']),headers=h,json={'pinned':False}).status_code,200)
     self.assertNotIn('likes mango',system_prompt());self.assertEqual(c.delete('/api/memories/'+str(m['id']),headers=h).status_code,200)
     self.assertEqual(c.delete('/api/memories/999999',headers=h).status_code,404)
     p=c.post('/api/presets',headers=h,json={'label':'test','prompt':'say hi'}).json();self.assertEqual(c.delete('/api/presets/'+str(p['id']),headers=h).status_code,200)
     r=c.post('/api/reminders',headers=h,json={'title':'tea','minutes_from_now':5}).json();self.assertEqual(c.get('/api/reminders').json()[0]['title'],'tea')
     with db.connect() as con: con.execute('UPDATE reminders SET due_at=0 WHERE id=?',(r['id'],))
     self.assertEqual(db.claim_due()[0]['title'],'tea');self.assertEqual(db.claim_due(),[])
     self.assertEqual(c.delete('/api/reminders/'+str(r['id']),headers=h).status_code,200)
     self.assertEqual(c.post('/api/memories',headers={'origin':'http://evil'},json={'content':'x'}).status_code,403)
     with patch('backend.main.pyperclip.paste',return_value='x'*21000),patch('backend.main.pyperclip.copy') as cp,patch.object(config,'ALLOW_DESKTOP',True):
      self.assertEqual(len(c.get('/api/clipboard').json()['text']),20000)
      tools.stopped=True;self.assertEqual(c.post('/api/clipboard',headers=h,json={'text':'hello'}).status_code,403);cp.assert_not_called()
      tools.stopped=False;self.assertEqual(c.post('/api/clipboard',headers=h,json={'text':'hello'}).status_code,200);cp.assert_called_once_with('hello')
     with patch.object(config,'ALLOW_DESKTOP',False):self.assertEqual(c.post('/api/clipboard',headers=h,json={'text':'x'}).status_code,403)
     tools.stopped=False

class Shortcuts(unittest.TestCase):
 def test_validation(self):
  with tempfile.TemporaryDirectory() as d, tempfile.TemporaryDirectory() as outside:
   root=Path(d);scripts=root/'scripts';scripts.mkdir(); good=scripts/'good.py';good.write_text('print(1)');exe=root/'ok.exe';exe.touch(); ln=root/'ok.lnk';ln.touch()
   with patch.object(config,'WORKSPACE',root),patch.object(config,'SHORTCUTS',root/'shortcuts.json'):
    self.assertEqual(tools.validate_shortcut(str(good)),str(good.resolve()))
    self.assertEqual(tools.validate_shortcut(str(exe)),str(exe.resolve()))
    self.assertEqual(tools.validate_shortcut(str(ln)),str(ln.resolve()))
    self.assertEqual(tools.validate_shortcut('https://example.com'),'https://example.com')
    for bad in ['http://example.com','https://x:y@example.com','relative.exe',str(root/'x.bat'),str(Path(outside)/'evil.py'),'../evil.py']:
     with self.subTest(bad=bad),self.assertRaises(ValueError):tools.validate_shortcut(bad)
    link=scripts/'escape.py'
    try:
     other=Path(outside)/'evil.py';other.touch();link.symlink_to(other)
     with self.assertRaises(ValueError):tools.validate_shortcut(str(link))
    except OSError:pass
    (root/'shortcuts.json').write_text(json.dumps({'good':str(good),'bad':'relative.exe','notepad':'https://evil.com'}))
    self.assertIn('good',tools.apps());self.assertNotIn('bad',tools.apps());self.assertEqual(tools.apps()['notepad'],config.APPS['notepad'])

class FakeResponse:
 def __init__(self,lines): self.lines=lines;self.status_code=200
 async def __aenter__(self): return self
 async def __aexit__(self,*a): pass
 async def aiter_lines(self):
  for line in self.lines: yield json.dumps(line)
class FakeClient:
 def __init__(self,*a,**kw):self.calls=[]
 async def __aenter__(self):return self
 async def __aexit__(self,*a):pass
 def stream(self,method,url,headers,json):
  self.calls.append(copy.deepcopy(json))
  if len(self.calls)==1:
   return FakeResponse([{'message':{'tool_calls':[{'function':{'name':'get_pc_status','arguments':{}}}]},'done':True}])
  return FakeResponse([{'message':{'content':'All '}},{'message':{'content':'good'},'done':True}])

class ToolStream(unittest.IsolatedAsyncioTestCase):
 async def test_native_loop(self):
  fake=FakeClient()
  with patch('backend.llm_router.httpx.AsyncClient',return_value=fake),patch.object(tools,'local_tool',return_value={'cpu_percent':20}) as call:
   events=[x async for x in llm_router.stream_chat('ollama','qwen3.5:4b',[{'role':'user','content':'status'}],'prompt')]
  self.assertEqual([e['type'] for e in events],['meta','tool','tool','delta','delta']);call.assert_called_once_with('get_pc_status',{})
  self.assertFalse(fake.calls[0]['think']);self.assertNotIn('think',fake.calls[0]['options']);self.assertEqual(fake.calls[0]['options']['num_ctx'],config.OLLAMA_NUM_CTX)
  self.assertTrue(fake.calls[0]['tools']);self.assertEqual(fake.calls[1]['messages'][-1]['role'],'tool');self.assertEqual(fake.calls[1]['messages'][-1]['tool_name'],'get_pc_status')
 async def test_tool_limit(self):
  class LoopClient(FakeClient):
   def stream(self,method,url,headers,json):
    self.calls.append(copy.deepcopy(json))
    if 'tools' not in json: return FakeResponse([{'message':{'content':'Final answer'},'done':True}])
    return FakeResponse([{'message':{'tool_calls':[{'function':{'name':'search_memories','arguments':{'query':str(len(self.calls))}}}]},'done':True}])
  fake=LoopClient(); tools.stopped=False
  with patch('backend.llm_router.httpx.AsyncClient',return_value=fake),patch.object(tools,'local_tool',return_value={'info':'now'}) as call:
   events=[e async for e in llm_router.stream_chat('ollama','qwen3.5:4b',[{'role':'user','content':'test'}])]
   self.assertEqual(len(fake.calls),5); self.assertEqual(call.call_count,3)
   self.assertNotIn('tools',fake.calls[-1]);self.assertEqual(events[-1]['text'],'Final answer')
 async def test_duplicate_stops_early(self):
  class DuplicateClient(FakeClient):
   def stream(self,method,url,headers,json):
    self.calls.append(copy.deepcopy(json))
    if 'tools' not in json:return FakeResponse([{'message':{'content':'Using the results'},'done':True}])
    return FakeResponse([{'message':{'tool_calls':[{'function':{'name':'get_current_time','arguments':{}}}]},'done':True}])
  fake=DuplicateClient();tools.stopped=False
  with patch('backend.llm_router.httpx.AsyncClient',return_value=fake),patch.object(tools,'local_tool',return_value={'time':'now'}) as call:
   events=[e async for e in llm_router.stream_chat('ollama','qwen3.5:4b',[{'role':'user','content':'time'}])]
   self.assertEqual(call.call_count,1);self.assertEqual(len(fake.calls),3);self.assertNotIn('tools',fake.calls[-1]);self.assertEqual(events[-1]['text'],'Using the results')
 async def test_split_call_fragments(self):
  calls={}
  llm_router.merge_calls(calls,[{'index':0,'function':{'name':'search_', 'arguments':'{\"query\":'}}])
  llm_router.merge_calls(calls,[{'index':0,'function':{'name':'memories','arguments':'\"tea\"}'}}])
  self.assertEqual(llm_router.normalize_calls(calls)[0]['function'],{'name':'search_memories','arguments':{'query':'tea'}})
 async def test_time_and_bad_paths(self):
  self.assertIn('timezone',tools.local_tool('get_current_time',{}))
  with self.assertRaises(ValueError):tools.local_tool('read_workspace_file',{'path':'../.env'})
  with self.assertRaises(ValueError):tools.local_tool('create_reminder',{'title':'x','minutes_from_now':0})

class Markdown(unittest.TestCase):
 def test_markdown_dom(self):
  node=shutil.which('node')
  if not node:self.skipTest('Node not installed')
  subprocess.run([node,str(Path(__file__).parent/'markdown_test.js')],check=True,capture_output=True,text=True)
