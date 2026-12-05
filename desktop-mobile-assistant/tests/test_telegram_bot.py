import asyncio
import io
import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch,AsyncMock
from PIL import Image
from backend import config,db,tools,browser_agent,reports,telegram_bot as bot

OWNER={'chat':{'type':'private','id':123},'from':{'id':123}}
def cb(code,sender=123,chat=123):return {'callback_query':{'id':'cbid','data':code,'from':{'id':sender},'message':{'message_id':7,'chat':{'type':'private','id':chat}}}}

class BotSync(unittest.TestCase):
 def test_auth_and_offset_persistence(self):
  with tempfile.TemporaryDirectory() as d,patch.object(config,'DB_PATH',Path(d)/'test.db'),patch.object(config,'TELEGRAM_CHAT_ID','123'),patch.object(config,'TELEGRAM_ALLOWED_USER_ID',''):
   db.init();self.assertTrue(bot.authorized(OWNER));self.assertFalse(bot.authorized({'chat':{'type':'group','id':123},'from':{'id':123}}));self.assertFalse(bot.authorized({'chat':{'type':'private','id':123},'from':{'id':124}}));self.assertTrue(db.bot_claim_update(41));self.assertFalse(db.bot_claim_update(41));self.assertEqual(db.bot_get('telegram_offset'),'42');self.assertTrue(db.bot_claim_update(42));self.assertEqual(db.bot_get('telegram_offset'),'43')
 def test_chunking_and_callback_lengths(self):
  text='😀'*8000+'hello';chunks=bot.split_text(text)
  self.assertEqual(''.join(chunks),text);self.assertTrue(all(len(x.encode('utf-16-le'))//2<=3500 for x in chunks))
  self.assertLessEqual(len(('ap:'+bot.short('f'*32)).encode()),64)

class BotAsync(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name);self.profile=self.root/'profile';self.profile.mkdir()
  self.patches=[patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'WORKSPACE',self.root),patch.object(config,'CHAT_IMAGES',self.root/'chat_images'),patch.object(config,'BROWSER_PROFILE_DIR',self.profile),patch.object(config,'TELEGRAM_CHAT_ID','123'),patch.object(config,'TELEGRAM_ALLOWED_USER_ID',''),patch.object(config,'TELEGRAM_BOT_TOKEN','123:token'),patch.object(config,'TELEGRAM_BOT_ENABLED',True)]
  for p in self.patches:p.start()
  config.CHAT_IMAGES.mkdir();db.init();tools.stopped=False
 def tearDown(self):
  tools.stopped=False;tools.pending.clear();tools.pending_details.clear();browser_agent.active.clear();browser_agent.resumes.clear()
  for p in reversed(self.patches):p.stop()
  self.tmp.cleanup()
 async def test_unauthorized_message_and_callback(self):
  events=[]
  async def emit(x):events.append(x)
  with patch.object(bot,'call',new_callable=AsyncMock) as call,patch.object(bot,'conversation',new_callable=AsyncMock) as conversation:
   await bot.process({'message':{'chat':{'type':'private','id':999},'from':{'id':999},'text':'hello'}},emit);conversation.assert_not_awaited();call.assert_not_awaited()
   await bot.process(cb('ap:'+'a'*16,sender=999),emit)
   call.assert_awaited_once_with('answerCallbackQuery',{'callback_query_id':'cbid','text':'Not authorized'})
 async def test_approval_buttons_expiry_stop_and_clear(self):
  async def broadcast(e):pass
  id='a'*32;future=asyncio.get_running_loop().create_future();tools.pending[id]=future;tools.pending_details[id]={'deadline':time.time()+60}
  with patch.object(bot,'call',new_callable=AsyncMock) as call,patch.object(bot,'send',new_callable=AsyncMock):
   await bot.process(cb('ap:'+id[:16]),broadcast);self.assertTrue(future.result());self.assertEqual(call.await_args_list[0].args[0],'answerCallbackQuery');self.assertEqual(call.await_args_list[1].args[0],'editMessageReplyMarkup')
   future=asyncio.get_running_loop().create_future();tools.pending[id]=future;tools.stopped=True
   await bot.process(cb('ap:'+id[:16]),broadcast);self.assertFalse(future.done());tools.stopped=False
   tools.pending_details[id]['deadline']=time.time()-1;await bot.process(cb('rj:'+id[:16]),broadcast);self.assertFalse(future.done())
   tools.pending_details[id]['deadline']=time.time()+5;await bot.process(cb('rj:'+id[:16]),broadcast);self.assertFalse(future.result())
 async def test_browser_resume_and_cancel(self):
  async def broadcast(e):pass
  item=db.browser_create('test');id=item['id'];db.browser_update(id,status='waiting_for_human');event=asyncio.Event();browser_agent.resumes[id]=event
  task=asyncio.create_task(asyncio.Event().wait());browser_agent.active[id]=task
  with patch.object(bot,'call',new_callable=AsyncMock) as call,patch.object(bot,'send',new_callable=AsyncMock):
   await bot.process(cb('br:'+id[:16]),broadcast);self.assertTrue(event.is_set());event.clear();tools.stopped=True
   await bot.process(cb('br:'+id[:16]),broadcast);self.assertFalse(event.is_set());tools.stopped=False
   await bot.process(cb('bc:'+id[:16]),broadcast);await asyncio.gather(task,return_exceptions=True);self.assertTrue(task.cancelled());self.assertEqual(sum(c.args[0]=='answerCallbackQuery' for c in call.await_args_list),3)
 async def test_status_new_stop_reset(self):
  async def broadcast(e):pass
  with patch.object(bot,'send',new_callable=AsyncMock) as send,patch.object(bot.tools,'local_tool',return_value={'cpu_percent':1}),patch('backend.main.browser_agent.cancel_all',new_callable=AsyncMock):
   class FakeClient:
    async def __aenter__(self):return self
    async def __aexit__(self,*a):pass
    async def get(self,*a,**kw):return type('R',(),{'status_code':200})()
   with patch.object(bot.httpx,'AsyncClient',return_value=FakeClient()):await bot.handle_message({**OWNER,'text':'/status'},broadcast)
   self.assertIn('Ollama: reachable',send.await_args.args[0]);await bot.handle_message({**OWNER,'text':'/new'},broadcast);self.assertTrue(db.exists(db.bot_get(bot.thread_key())))
   await bot.handle_message({**OWNER,'text':'/stop'},broadcast);self.assertTrue(tools.stopped)
   await bot.handle_message({**OWNER,'text':'/reset'},broadcast);self.assertFalse(tools.stopped)
 async def test_photo_download_and_vision_pipeline(self):
  from backend import main
  source=io.BytesIO();Image.new('RGB',(1600,800),'red').save(source,'JPEG');data=source.getvalue()
  class Response:
   status_code=200
   async def __aenter__(self):return self
   async def __aexit__(self,*a):pass
   async def aiter_bytes(self):yield data
  class Client:
   async def __aenter__(self):return self
   async def __aexit__(self,*a):pass
   def stream(self,*a,**kw):return Response()
  async def call(method,payload=None,**kw):return {'file_path':'photos/file.jpg'}
  seen=[]
  async def model(provider,model,messages,instruction):
   seen.extend(messages);yield 'A red image.'
  async def broadcast(e):pass
  with patch.object(bot,'call',call),patch.object(bot.httpx,'AsyncClient',return_value=Client()),patch.object(bot,'send',new_callable=AsyncMock),patch.object(bot.llm_router,'provider_stream',model):
   await bot.handle_message({**OWNER,'photo':[{'file_id':'f','file_size':len(data)}],'caption':'Describe'},broadcast)
  self.assertTrue(seen[-1].get('image'));tid=db.bot_get(bot.thread_key());rows=db.messages(tid);self.assertEqual(len(rows),2)
  with Image.open(config.CHAT_IMAGES/rows[0]['image_path']) as img:self.assertEqual(img.size,(1280,640))
 async def test_draft_fallback_and_no_cloud(self):
  async def model(provider,model,messages,instruction):self.assertEqual(provider,'ollama');yield 'Hello';yield ' world'
  async def broadcast(e):pass
  async def call(method,*args,**kwargs):
   if method=='sendMessageDraft':raise bot.BotError('not supported')
  with patch.object(config,'TELEGRAM_STREAM_DRAFTS',True),patch.object(bot.llm_router,'provider_stream',model),patch.object(bot,'call',call),patch.object(bot,'send',new_callable=AsyncMock) as send:
   await bot.conversation('hi','',broadcast);send.assert_awaited_with('Hello world')
 async def test_poll_uses_persisted_bot_offset(self):
  seen=[];dispatched=[]
  async def call(method,payload=None,**kwargs):
   seen.append(payload['offset'])
   if len(seen)==1:return [{'update_id':4,'message':{**OWNER,'text':'hello'}}]
   await asyncio.Event().wait()
  async def broadcast(e):pass
  db.bot_set(bot.offset_key(),'3')
  with patch.object(bot,'call',call),patch.object(bot,'dispatch',side_effect=lambda update,b:dispatched.append(update)):
   task=asyncio.create_task(bot.poll(broadcast));await asyncio.sleep(.02);task.cancel();await asyncio.gather(task,return_exceptions=True)
  self.assertEqual(seen[:2],[3,5]);self.assertEqual(db.bot_get(bot.offset_key()),'5');self.assertEqual(len(dispatched),1)
  self.assertFalse(db.bot_claim_update(4,bot.offset_key()))
 async def test_report_button_and_emergency(self):
  async def broadcast(e):pass
  values={'name':'report','enabled':1,'schedule_type':'interval','daily_time':'09:00','interval_minutes':60,'sources':['health'],'workspace_path':'','delivery':'in_app','allow_fallback':0,'next_run':time.time()+60}
  job=db.report_create(values)
  with patch.object(bot,'call',new_callable=AsyncMock) as call,patch.object(bot,'send',new_callable=AsyncMock),patch.object(reports,'start',return_value=True) as start:
   tools.stopped=True;await bot.process(cb('rp:'+job['id'][:16]),broadcast);start.assert_not_called()
   tools.stopped=False;await bot.process(cb('rp:'+job['id'][:16]),broadcast);start.assert_called_once();self.assertEqual(sum(c.args[0]=='answerCallbackQuery' for c in call.await_args_list),2)
 async def test_notify_action_and_screenshot(self):
  id='b'*32
  with patch.object(bot,'send',new_callable=AsyncMock) as send:
   await bot.notify({'type':'approval_request','id':id,'kind':'command','params':{'name':'system_info'},'exact_argv':['systeminfo']})
   args=send.await_args.args;self.assertIn('systeminfo',args[0]);self.assertEqual(args[1]['inline_keyboard'][0][0]['callback_data'],'ap:'+id[:16])
  from backend.main import save_image
  source=io.BytesIO();Image.new('RGB',(5,5)).save(source,'PNG');filename=save_image(source.getvalue())['filename']
  with patch.object(bot,'call',new_callable=AsyncMock) as call,patch.object(bot,'send',new_callable=AsyncMock) as send:
   await bot.notify({'type':'human_verification_needed','task_id':id,'reason':'CAPTCHA','url':'https://example.com/login','screenshot_url':'/api/chat-image/'+filename})
   call.assert_not_awaited();self.assertEqual(send.await_args.args[1]['inline_keyboard'][0][0]['callback_data'],'br:'+id[:16])
   self.assertNotIn('example.com',send.await_args.args[0])
