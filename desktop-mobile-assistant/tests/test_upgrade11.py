import asyncio,base64,io,json,socket,tempfile,time,unittest,zipfile,shutil,subprocess
from pathlib import Path
from unittest.mock import patch,AsyncMock
import httpx
from backend import config,db,tools,task_queue as q,reel_vault as reels,reel_proxy,knowledge,telegram_bot,exporter,main

class ReelTests(unittest.IsolatedAsyncioTestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
  self.ps=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'db.sqlite'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'browser'),patch.object(config,'KNOWLEDGE_EMBEDDINGS',False),patch.object(config,'REEL_DAILY_FETCH_CAP',2),patch.object(config,'REEL_FETCH_SLEEP_SEC',0),patch.object(config,'TELEGRAM_CHAT_ID','100'),patch.object(config,'TELEGRAM_ALLOWED_USER_ID','100')]
  for p in self.ps:p.start()
  tools.stopped=False;q.broadcast_fn=None;q.active.clear();db.init()
 def tearDown(self):
  tools.stopped=False;q.broadcast_fn=None;q.active.clear()
  for p in reversed(self.ps):p.stop()
  self.tmp.cleanup()
 def sample(self):
  return {'saved_saved_media':[{'title':'creator_name','string_map_data':{'Saved on':{'href':'https://www.instagram.com/p/AbCd_12/?foo=x','timestamp':1700000000}}}],'saved_saved_collections':[{'title':'CafÃ© Fitness','string_list_data':[{'href':'https://instagram.com/reel/AbCd_12/','timestamp':1700000000}]}]}
 def add(self):return reels.add_item({'url':'https://instagram.com/reel/AbCd_12/'})[0]
 def video(self):
  p=tools.safe_path('reels/tmp/test.upload');p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b'fake video');return reels.save_local('reels/tmp/test.upload','clip.mp4')['id']
 def test_meta_json_mojibake_dedup_and_no_network(self):
  with patch.object(socket.socket,'connect',side_effect=AssertionError('No network allowed')):
   r=reels.import_meta('saved_posts.json',json.dumps(self.sample()).encode())
  self.assertEqual(r['found'],2);self.assertEqual(r['added'],1);self.assertEqual(r['duplicates'],1)
  item=reels.search()[0];self.assertEqual(item['collection_name'],'Café Fitness');self.assertEqual(item['creator_handle'],'creator_name')
 def test_meta_zip_and_zip_slip(self):
  def zfile(name,data):
   b=io.BytesIO()
   with zipfile.ZipFile(b,'w') as z:z.writestr(name,data)
   return b.getvalue()
  raw=json.dumps(self.sample()).encode();self.assertEqual(len(reels.parse_import('export.zip',zfile('saved/saved_collections.json',raw))),2)
  for name in ('../evil.json','/tmp/saved.json','a/../../saved.json','C:/saved.json','x\\..\\saved.json'):
   with self.subTest(name=name):
    with self.assertRaises(ValueError):reels.parse_import('export.zip',zfile(name,raw))
 def test_real_collection_markers_and_new_label_values(self):
  old={'saved_saved_collections':[{'string_map_data':{'Name':{'value':'CafÃ©'}}},{'string_map_data':{'Name':{'href':'https://www.instagram.com/p/xyz123/','value':'creator'},'Added Time':{'timestamp':1700000000}}}]}
  result=reels.meta_items(old);self.assertEqual(result[0]['collection_name'],'Café');self.assertEqual(result[0]['creator_handle'],'creator');self.assertEqual(result[0]['saved_at'],1700000000)
  modern=[{'timestamp':1700000000,'label_values':[{'label':'URL','value':'https://instagram.com/reel/abc123/'},{'label':'Caption','value':'CafÃ© workout'},{'title':'Owner','dict':[{'dict':[{'label':'Username','value':'jane'}]}]}]}]
  item=reels.meta_items(modern)[0];self.assertEqual(item['caption'],'Café workout');self.assertEqual(item['creator_handle'],'jane');self.assertEqual(item['saved_at'],1700000000)
  modern[0]['timestamp']=1700000000000;self.assertEqual(reels.meta_items(modern)[0]['saved_at'],1700000000)
  collection=[{'label_values':[{'label':'Name','value':'CafÃ© Fitness'},{'title':'Media','dict':[{'title':'','dict':[{'label':'URL','value':'https://instagram.com/reel/abc123/','href':'https://instagram.com/reel/abc123/'},{'label':'Caption','value':'sample'},{'title':'Owner','dict':[]}]}]}]}]
  item=reels.meta_items(collection)[0];self.assertEqual(item['collection_name'],'Café Fitness');self.assertEqual(item['shortcode'],'abc123')
  self.assertEqual(reels.repair('Don’t skip 🍜'.encode('utf-8').decode('latin-1')),'Don’t skip 🍜');self.assertEqual(reels.repair('naïve café'),'naïve café')
 def test_url_validation_and_command_safety(self):
  for bad in ('http://instagram.com/reel/abc','https://instagram.com.evil.net/reel/abc','https://127.0.0.1/reel/abc','https://169.254.169.254/latest','https://user:pass@instagram.com/reel/abc','https://instagram.com:444/reel/abc','https://youtube.com/watch?v=bad','file:///etc/passwd'):
   with self.subTest(bad=bad):
    with self.assertRaises(ValueError):reels.url_check(bad)
  with patch.object(reels.shutil,'which',return_value='/usr/bin/yt-dlp'),patch.object(config,'YTDLP_COOKIES_BROWSER',''):
   argv=reels.command_ytdlp('https://instagram.com/reel/AbCd_12/',self.root/'output.mp4','http://localhost:1')
  self.assertIsInstance(argv,list);self.assertIn('--ignore-config',argv);self.assertIn('--no-plugin-dirs',argv);self.assertIn('--no-js-runtimes',argv);self.assertIn('--proxy',argv);self.assertIn('--',argv)
  with patch.object(reels.shutil,'which',return_value=None):
   with self.assertRaisesRegex(ValueError,'yt-dlp'):reels.command_ytdlp('https://instagram.com/reel/AbCd_12/',self.root/'x','http://localhost:1')
  with patch.object(reels.shutil,'which',return_value=None):
   with self.assertRaisesRegex(ValueError,'FFmpeg'):reels.ffmpeg_paths()
 def test_fetch_cap(self):
  self.assertEqual(reels.fetch_reserve(),0);self.assertEqual(reels.fetch_reserve(),0)
  with self.assertRaisesRegex(ValueError,'cap'):reels.fetch_reserve()
  self.assertEqual(reels.quota()['remaining'],0)
 async def test_proxy_blocks_loopback(self):
  async with reel_proxy.GuardProxy() as p:
   port=p.server.sockets[0].getsockname()[1];reader,writer=await asyncio.open_connection('127.0.0.1',port)
   credential=base64.b64encode((p.user+':'+p.password).encode()).decode()
   writer.write(('CONNECT 127.0.0.1:443 HTTP/1.1\r\nHost: 127.0.0.1:443\r\nProxy-Authorization: Basic '+credential+'\r\n\r\n').encode());await writer.drain();out=await reader.read();writer.close();await writer.wait_closed();self.assertIn(b'403',out)
 def result(self,category):
  if category=='fitness':d={'target_muscles':['legs'],'difficulty':'beginner','equipment':[],'exercises':[{'name':'squat','sets':'2','reps':'8','rest':'60s','form_cues':'upright'}],'single_reel_workout_md':'Squats'}
  elif category=='ai_tools':d={'tools':[{'name':'Tool X','category':'agent','pricing':'free','url_or_handle':'example.com','what_it_does':'helps','what_you_get':'output'}],'summary_bullets':['one'],'actionable_next_step':'verify pricing'}
  elif category=='movies':d={'movie_or_show_title':'Example','confidence':0.6,'genre':'drama','scene_summary':'scene','notable_quote':'','why_watch':'story'}
  return {'category':category,'title':'Sample '+category,'summary':'Summary evidence','details':d}
 async def test_mocked_pipeline_all_categories_and_knowledge(self):
  async def emit(x):pass
  q.broadcast_fn=emit
  for cat in ('fitness','ai_tools','movies'):
   id=self.video();jid=reels.queue_reel(id);job=q.claim()
   async def extract(id):return {'frames':['reels/derived/fake.jpg'],'audio':'','duration':5}
   async def transcript(path,offline):self.assertTrue(offline);return {'text':'sample transcript'}
   async def visual(frames):return 'sample visual'
   async def synthesis(*args):return self.result(cat)
   with patch.object(reels,'ffmpeg_paths',return_value=('ffmpeg','ffprobe')),patch.object(reels,'extract_media',extract),patch.object(reels,'transcribe_audio',transcript),patch.object(reels,'describe_frames',visual),patch.object(reels,'synthesize',synthesis):await q.run_job(job)
   r=reels.get(id);self.assertEqual(q.get(jid)['status'],'completed');self.assertEqual(r['status'],'analyzed');self.assertEqual(r['category'],cat)
   self.assertTrue(knowledge.search('sample transcript'))
   if cat=='ai_tools':self.assertEqual(reels.catalog()[0]['tool_name'],'Tool X')
   if cat=='movies':self.assertEqual(r['watchlist_status'],'to_watch')
 async def test_build_workout_and_export(self):
  id=self.video();reels.save_digest(id,self.result('fitness'),'transcript','visual',[]);reels.update(id,status='analyzed')
  response={'name':'Gentle plan','days':[{'day':'Day 1','exercises':[{'name':'squat','sets':'2','reps':'8','rest':'60s','form_cues':'upright','source_reel_id':id}]}]}
  with patch.object(reels.agent_model,'json_value',new=AsyncMock(return_value=(response,None))):p=await reels.build_plan([id],'legs',3)
  self.assertIn('not medical advice',p['plan_markdown']);out=exporter.document('workout_plan',p['id'],'md');self.assertTrue((self.root/out['path']).exists())
  response['days'][0]['exercises'][0]['name']='fabricated'
  with patch.object(reels.agent_model,'json_value',new=AsyncMock(return_value=(response,None))):
   with self.assertRaises(ValueError):await reels.build_plan([id],'legs',3)
 async def test_media_extract_uses_local_only_protocols(self):
  id=self.video();calls=[]
  async def run(args,timeout=60,limit_output=0,monitor=None):
   calls.append(args)
   if limit_output:return b'{"format":{"duration":"8.0"}}'
   Path(args[-1]).write_bytes(b'frame' if args[-1].endswith('.jpg') else b'audio')
   return b''
  with patch.object(reels,'ffmpeg_paths',return_value=('ffmpeg','ffprobe')),patch.object(reels,'run_process',run),patch.object(config,'REEL_MAX_KEYFRAMES',2):result=await reels.extract_media(id)
  self.assertEqual(len(result['frames']),2);self.assertTrue(result['audio']);self.assertTrue(all('file,pipe' in args for args in calls));self.assertTrue(all('-format_whitelist' in args for args in calls))
 @unittest.skipUnless(shutil.which('ffmpeg') and shutil.which('ffprobe'),'real FFmpeg/ffprobe unavailable')
 async def test_real_ffmpeg_generated_video(self):
  source=tools.safe_path('reels/tmp/generated.mp4');source.parent.mkdir(parents=True,exist_ok=True)
  subprocess.run([shutil.which('ffmpeg'),'-hide_banner','-loglevel','error','-y','-f','lavfi','-i','testsrc=size=320x240:rate=10','-f','lavfi','-i','sine=frequency=440:sample_rate=16000','-t','2','-c:v','mpeg4','-c:a','aac',str(source)],check=True,timeout=30)
  id=reels.save_local('reels/tmp/generated.mp4','generated.mp4')['id']
  with patch.object(config,'FFMPEG_BIN',shutil.which('ffmpeg')),patch.object(config,'REEL_MAX_KEYFRAMES',2):result=await reels.extract_media(id)
  self.assertEqual(len(result['frames']),2);self.assertTrue(result['audio']);self.assertGreater((self.root/result['audio']).stat().st_size,1000)
  self.assertTrue(all((self.root/f).read_bytes().startswith(b'\xff\xd8') for f in result['frames']))
 async def test_upload_transcription_never_uses_cloud(self):
  p=tools.safe_path('reels/derived/a/audio.wav');p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b'fake')
  with patch.object(reels.hybrid_voice,'transcribe',new=AsyncMock(return_value={'text':'offline'})) as local,patch.object(reels.hybrid_voice,'transcribe_telegram',new=AsyncMock()) as cloud:
   result=await reels.transcribe_audio('reels/derived/a/audio.wav',True)
  self.assertEqual(result['text'],'offline');local.assert_awaited_once();cloud.assert_not_awaited()
 async def test_missing_ffmpeg_marks_failed_cleanly(self):
  id=self.video();jid=reels.queue_reel(id);job=q.claim()
  with patch.object(reels,'ffmpeg_paths',side_effect=ValueError('FFmpeg is missing')):await q.run_job(job)
  self.assertEqual(q.get(jid)['status'],'failed');self.assertIn('FFmpeg',reels.get(id)['error'])
 def test_batch_is_atomic_and_respects_cap(self):
  one=self.add();two=reels.add_item({'url':'https://instagram.com/reel/xyz456/'})[0]
  with patch.object(config,'REEL_DAILY_FETCH_CAP',1):
   with self.assertRaises(ValueError):reels.queue_batch([one,two])
   self.assertEqual(q.jobs(kind='reel_analyze')['counts']['queued'],0)
   reels.queue_batch([one]);self.assertEqual(q.jobs(kind='reel_analyze')['counts']['queued'],1)
 async def test_subprocess_uses_exec_and_no_shell(self):
  class Process:
   returncode=0
   async def wait(self):return 0
  with patch.object(asyncio,'create_subprocess_exec',new=AsyncMock(return_value=Process())) as start:
   await reels.run_process(['/trusted/ffmpeg','-i','/tmp/input'],1)
  self.assertEqual(start.await_args.args,('/trusted/ffmpeg','-i','/tmp/input'));self.assertNotIn('shell',start.await_args.kwargs)
 async def test_interrupted_local_extraction_is_reviewable(self):
  id=self.video();jid=reels.queue_reel(id);job=q.claim();q.begin_step(job,'extract',1,'side_effect')
  self.assertEqual(q.control(jid,'pause'),'needs_review');self.assertEqual(q.get(jid)['checkpoints'][0]['status'],'uncertain')
  with self.assertRaises(ValueError):q.control(jid,'resume')
 async def test_telegram_owner_only_and_stop(self):
  async def broadcast(x):pass
  send=AsyncMock();msg={'chat':{'type':'private','id':100},'from':{'id':999},'text':'/reel https://instagram.com/reel/AbCd_12/'}
  with patch.object(telegram_bot,'send',send):
   await telegram_bot.handle_message(msg,broadcast);self.assertEqual(reels.search(),[]);send.assert_not_awaited()
   msg['from']['id']=100;tools.stopped=True;await telegram_bot.handle_message(msg,broadcast);self.assertEqual(reels.search(),[])
   tools.stopped=False;await telegram_bot.handle_message(msg,broadcast);self.assertEqual(len(reels.search()),1);self.assertEqual(q.jobs(kind='reel_analyze')['counts']['queued'],1)
 def test_chat_read_tools_and_stop(self):
  id=self.add();self.assertEqual(tools.local_tool('get_reel_digest',{'reel_id':id})['id'],id);self.assertTrue(tools.local_tool('search_saved_reels',{'query':'AbCd'}))
  self.assertEqual(tools.local_tool('list_movie_watchlist',{}),[]);self.assertEqual(tools.local_tool('list_workout_plans',{}),[])
  tools.stopped=True
  with self.assertRaises(PermissionError):reels.queue_reel(id)
 async def test_api_auth_and_import_approval(self):
  transport=httpx.ASGITransport(app=main.app)
  async def approve(kind,params,broadcast,operation):return operation()
  with patch.object(config,'TOKEN','z'*32),patch.object(tools,'approve_mutation',approve):
   async with httpx.AsyncClient(transport=transport,base_url='http://testserver') as client:
    self.assertEqual((await client.get('/api/reels')).status_code,401)
    await client.post('/api/login',json={'token':'z'*32},headers={'origin':'http://testserver'})
    r=await client.post('/api/reels/import-meta',files={'file':('saved_posts.json',json.dumps(self.sample()).encode(),'application/json')},headers={'origin':'http://testserver'})
    self.assertEqual(r.status_code,200,r.text);self.assertEqual(r.json()['added'],1)
