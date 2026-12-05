import asyncio
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import httpx
from PIL import Image
from fastapi.testclient import TestClient
from backend import config, db, tools, business_ops as biz, creative_studio as ads, hybrid_router, llm_router, reports
from backend.main import app

class Workspace(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name)
        self.patches=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'DB_PATH',self.root/'assistant.db'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'private')]
        for p in self.patches:p.start()
        db.init();tools.stopped=False
    def tearDown(self):
        tools.stopped=False
        for p in reversed(self.patches):p.stop()
        self.tmp.cleanup()
    def test_crud_and_exact_gst(self):
        a=biz.save('orders',{'order_code':'A1','customer_name':'Riya','item_summary':'item','subtotal_inr':'999.99','gst_rate_pct':'18','advance_inr':'500'})
        self.assertEqual((a['cgst_inr'],a['sgst_inr'],a['total_inr'],a['balance_inr']),('90.00','90.00','1179.99','679.99'))
        updated=biz.payment('orders',a['id'],'79.99');self.assertEqual(updated['balance_inr'],'600.00')
        with self.assertRaises(ValueError):biz.payment('orders',a['id'],'600.01')
        a=biz.save('orders',{'subtotal_inr':'100.05','advance_inr':'0.00'},a['id']);self.assertEqual(a['cgst_inr'],'9.00')
        lead=biz.save('leads',{'customer_name':'A','budget_inr':'0.10'});self.assertEqual(lead['status'],'new')
        biz.save('leads',{'status':'converted'},lead['id'])
        stock=biz.save('inventory',{'item_name':'cotton','unit':'m','quantity':'1.000','reorder_level':'1','unit_cost_inr':'15.20'})
        due=biz.save('supplier-dues',{'supplier_name':'Vendor','total_inr':'150.00','paid_inr':'10'});due=biz.payment('supplier-dues',due['id'],'5.50')
        self.assertEqual((due['balance_inr'],due['status']),('134.50','partial'))
        summary=biz.summary();self.assertEqual(summary['active_orders'],1);self.assertEqual(len(summary['low_stock_items']),1);self.assertEqual(summary['supplier_dues_inr'],'134.50');self.assertEqual(summary['open_leads'],0)
        self.assertEqual(tools.local_tool('list_pending_orders',{})[0]['id'],a['id']);self.assertEqual(tools.local_tool('list_low_stock_items',{})[0]['id'],stock['id'])
        self.assertEqual(tools.local_tool('list_supplier_dues',{})[0]['id'],due['id']);self.assertEqual(tools.local_tool('get_business_summary',{})['active_orders'],1)
        biz.delete('inventory',stock['id']);self.assertEqual(biz.list_records('inventory'),[])
        with self.assertRaises(ValueError):biz.save('leads',{'customer_name':'x','budget_inr':'NaN'})
        tools.stopped=True
        with self.assertRaises(PermissionError):biz.save('leads',{'customer_name':'x'})
    def test_quote_backup_import(self):
        order=biz.save('orders',{'order_code':'<1>','customer_name':'<script>','item_summary':'chair','subtotal_inr':'200','gst_rate_pct':'5'})
        result=biz.quote(order['id'],'invoice');html=(self.root/result['path']).read_text();self.assertIn('&lt;script&gt;',html);self.assertNotIn('<script>',html)
        backup=biz.export_data();self.assertEqual(len(backup['records']['orders']),1)
        with self.assertRaises(Exception):biz.import_data(backup)
        self.assertEqual(len(biz.list_records('orders')),1)
        backup['records']['orders'][0]['order_code']='B2';biz.import_data(backup)
        self.assertEqual(len(biz.list_records('orders')),2)
    def test_post_and_paths(self):
        root=self.root/'chat_images';root.mkdir();Image.new('RGB',(600,300),'red').save(root/'product.jpg')
        for size,expected in [('square',(1080,1080)),('story',(1080,1920))]:
            p=ads.render_post('chat_images/product.jpg','Headline','₹100','Buy now',size)
            with Image.open(self.root/p) as img:self.assertEqual(img.size,expected)
        for path in ('../secret.jpg','chat_images/../../foo.jpg','outputs/marketing/../../x.png'):
            with self.assertRaises(ValueError):ads.image_path(path)
        with self.assertRaises(ValueError):ads.audio_path('../etc/passwd.wav')
        tools.stopped=True
        with self.assertRaises(PermissionError):ads.render_post('chat_images/product.jpg','','','','square')
    def test_daily_caps(self):
        self.assertTrue(db.claim_cloud_attempt('gemini',2));self.assertTrue(db.claim_cloud_attempt('openrouter',2));self.assertFalse(db.claim_cloud_attempt('gemini',2))
        with patch.object(config,'PRIVACY_MODE','local'),patch.dict(config.KEYS,{'gemini':'key'}):
            self.assertEqual(hybrid_router.plan([{'role':'user','content':'code'}],True)[0],['ollama'])
    def test_local_url(self):
        self.assertEqual(ads.local_url('http://localhost:8188'),'http://127.0.0.1:8188')
        for url in ('http://192.168.1.1:8188','https://localhost:8188','http://localhost.evil:8188','http://user@localhost:8188','http://localhost:8188/x','http://[::1]:8188','http://127.0.0.1:99999'):
            with self.subTest(url=url),self.assertRaises(ValueError):ads.local_url(url)
    def test_command_builder(self):
        argv=ads.reel_command('ffmpeg',[Path('/tmp/a.png'),Path('/tmp/b.png')],Path('/tmp/audio.wav'),3,Path('/tmp/out.mp4'))
        self.assertIn('zoompan', ' '.join(argv));self.assertIn('concat=n=2', ' '.join(argv));self.assertIn('libx264',argv);self.assertIn('aac',argv);self.assertEqual(argv.count('-t'),3)

class AsyncUpgrade(unittest.IsolatedAsyncioTestCase):
    async def test_comfy_full_mock(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);(root/'chat_images').mkdir();(root/'comfy_workflows').mkdir()
            Image.new('RGB',(20,20),'red').save(root/'chat_images/photo.jpg')
            workflow={'prompt':{'1':{'inputs':{'text':''}},'2':{'inputs':{'seed':0}},'3':{'inputs':{'image':''}}},'bindings':{'prompt':{'node':'1','input':'text'},'seed':{'node':'2','input':'seed'},'image':{'node':'3','input':'image'}}}
            (root/'comfy_workflows/test.json').write_text(json.dumps(workflow))
            out=io.BytesIO();Image.new('RGB',(30,40),'blue').save(out,'PNG');png=out.getvalue();calls=[]
            def handler(req):
                calls.append((req.method,req.url.path,req.content))
                if req.url.path=='/api/generate':return httpx.Response(200,json={'ok':True})
                if req.url.path=='/upload/image':return httpx.Response(200,json={'name':'uploaded.jpg'})
                if req.url.path=='/prompt':
                    graph=json.loads(req.content)['prompt'];self.assertEqual(graph['1']['inputs']['text'],'hello');self.assertEqual(graph['2']['inputs']['seed'],42);self.assertEqual(graph['3']['inputs']['image'],'uploaded.jpg')
                    return httpx.Response(200,json={'prompt_id':'abc-123'})
                if req.url.path=='/history/abc-123':return httpx.Response(200,json={'abc-123':{'outputs':{'3':{'images':[{'filename':'out.png','subfolder':'','type':'output'}]}}}})
                if req.url.path=='/view':return httpx.Response(200,content=png)
                return httpx.Response(404)
            real=httpx.AsyncClient
            def client(*a,**kw):return real(transport=httpx.MockTransport(handler),**kw)
            with patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(config,'COMFYUI_ENABLED',True),patch.object(config,'OLLAMA_UNLOAD_BEFORE_COMFY',True),patch.object(ads.httpx,'AsyncClient',client):
                result=await ads.comfy_run('test.json','hello',42,'chat_images/photo.jpg')
                self.assertEqual((root/result[0]).read_bytes(),png)
                self.assertEqual([p for _,p,_ in calls],['/api/generate','/upload/image','/prompt','/history/abc-123','/view'])
                self.assertEqual(json.loads(calls[0][2])['keep_alive'],0)
    async def test_missing_ffmpeg_and_stop(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);(root/'chat_images').mkdir();Image.new('RGB',(5,5)).save(root/'chat_images/a.jpg')
            with patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(ads.shutil,'which',return_value=None):
                with self.assertRaisesRegex(ValueError,'FFmpeg'):await ads.render_reel(['chat_images/a.jpg'],[],3,'')
                tools.stopped=True
                try:
                    with self.assertRaises(PermissionError):await ads.render_reel(['chat_images/a.jpg'],[],3,'')
                finally:tools.stopped=False
    async def test_report_collect(self):
        with tempfile.TemporaryDirectory() as d,patch.object(config,'DB_PATH',Path(d)/'a.db'):
            db.init();biz.save('leads',{'customer_name':'X'});x=await reports.collect({'sources':['business']});self.assertEqual(x['business']['open_leads'],1)

class ApiTests(unittest.TestCase):
    def test_api_approval_and_stop(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);inbox=root/'inbox';out=root/'outputs';images=root/'chat_images'
            for x in (inbox,out,images):x.mkdir()
            with patch.object(config,'TOKEN','a'*32),patch.object(config,'NO_TERMINAL_QR',True),patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'a.db'),patch.object(config,'SHORTCUTS',root/'shortcuts'):
                async def approve(kind,params,broadcast,operation):return operation()
                with TestClient(app,base_url='http://testserver') as c:
                    h={'origin':'http://testserver'};self.assertEqual(c.get('/api/business/summary').status_code,401);c.post('/api/login',headers=h,json={'token':'a'*32})
                    self.assertEqual(c.post('/api/business/leads',headers={'origin':'http://evil'},json={'record':{'customer_name':'x'}}).status_code,403)
                    with patch.object(tools,'approve_mutation',approve):
                        x=c.post('/api/business/leads',headers=h,json={'record':{'customer_name':'A'}});self.assertEqual(x.status_code,200);self.assertEqual(c.get('/api/business/summary').json()['open_leads'],1)
                        self.assertEqual(c.get('/api/business/export-json').json()['format'],'business-ops-v1')
                        job={'name':'business','sources':['business'],'daily_time':'18:00','schedule_type':'daily','delivery':'in_app'}
                        self.assertEqual(c.post('/api/reports',headers=h,json=job).status_code,200)
                        c.post('/api/stop',headers=h)
                        self.assertEqual(c.post('/api/business/leads',headers=h,json={'record':{'customer_name':'B'}}).status_code,403)
                    tools.stopped=False

class ApprovalTests(unittest.IsolatedAsyncioTestCase):
    async def test_approval_and_reject_and_stop(self):
        events=[];executed=[]
        async def broadcast(e):
            events.append(e)
            if e['type']=='approval_request':tools.pending[e['id']].set_result(True)
        def op():executed.append(True);return {'ok':True}
        tools.stopped=False
        result=await tools.approve_mutation('business_create',{'record':{'x':1}},broadcast,op)
        self.assertEqual(result,{'ok':True});self.assertEqual(len(executed),1);self.assertFalse(tools.pending)
        async def reject(e):
            if e['type']=='approval_request':tools.pending[e['id']].set_result(False)
        with self.assertRaises(PermissionError):await tools.approve_mutation('business_create',{},reject,op)
        self.assertEqual(len(executed),1)
        tools.stopped=True
        try:
            with self.assertRaises(PermissionError):await tools.approve_mutation('business_create',{},broadcast,op)
        finally:tools.stopped=False
    async def test_campaign_without_tools_and_structured(self):
        async def fake(messages,instruction,allow_cloud,require_local=False,local_tools=True,stop_check=None):
            self.assertFalse(local_tools)
            yield {'type':'meta','provider':'ollama','model':'m','fallback':False}
            yield {'type':'delta','text':json.dumps({'hooks':['a','b','c'],'caption':'caption','reel_script':'shot','image_prompt':'prompt'})}
        with patch.object(hybrid_router,'stream',fake):
            result=await ads.campaign('chair','₹5','people','warm',False)
            self.assertEqual(len(result['assets']['hooks']),3)
    async def test_reel_exec_no_shell(self):
        class FakeProc:
            returncode=None
            async def wait(self):self.returncode=0;return 0
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);(root/'chat_images').mkdir();Image.new('RGB',(10,10)).save(root/'chat_images/a.jpg');calls=[]
            async def fake_exec(*argv,**kwargs):calls.append((argv,kwargs));return FakeProc()
            with patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(ads.shutil,'which',return_value='/bin/ffmpeg'),patch.object(asyncio,'create_subprocess_exec',fake_exec):
                await ads.render_reel(['chat_images/a.jpg'],['caption'],2,'')
            self.assertEqual(calls[0][0][0],'/bin/ffmpeg');self.assertNotIn('shell',calls[0][1]);self.assertIn('zoompan',' '.join(calls[0][0]))

class MoreRouterTests(unittest.IsolatedAsyncioTestCase):
    async def test_cloud_cap_falls_back_to_local(self):
        calls=[]
        async def fake(p,m,messages,instruction):
            calls.append(p);yield 'hello'
        with tempfile.TemporaryDirectory() as d,patch.object(config,'DB_PATH',Path(d)/'db.sqlite'),patch.object(config,'PRIVACY_MODE','consent'),patch.object(config,'AUTO_CLOUD_DAILY_CAP',1),patch.dict(config.KEYS,{'gemini':'key','openrouter':''}),patch.object(llm_router,'provider_stream',fake):
            db.init()
            data=[{'role':'user','content':'debug code'}]
            x=[e async for e in hybrid_router.stream(data,allow_cloud=True)];self.assertEqual(x[0]['provider'],'gemini')
            x=[e async for e in hybrid_router.stream(data,allow_cloud=True)];self.assertEqual(x[0]['provider'],'ollama');self.assertEqual(calls,['gemini','ollama'])
    async def test_comfy_disabled_and_placeholder(self):
        with tempfile.TemporaryDirectory() as d,patch.object(config,'WORKSPACE',Path(d)),patch.object(config,'BROWSER_PROFILE_DIR',Path(d)/'private'):
            ads.install_templates()
            with self.assertRaisesRegex(ValueError,'placeholder'):ads.workflow('text_to_ad_sample.json')
            with patch.object(config,'COMFYUI_ENABLED',False):
                with self.assertRaisesRegex(ValueError,'disabled'):await ads.comfy_run('text_to_ad_sample.json','test',1)
    async def test_comfy_stop_during_poll(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);(root/'comfy_workflows').mkdir()
            graph={'prompt':{'1':{'inputs':{'text':''}},'2':{'inputs':{'seed':0}}},'bindings':{'prompt':{'node':'1','input':'text'},'seed':{'node':'2','input':'seed'}}}
            (root/'comfy_workflows/x.json').write_text(json.dumps(graph));calls=[]
            def handler(req):
                calls.append(req.url.path)
                if req.url.path=='/prompt':return httpx.Response(200,json={'prompt_id':'abc'})
                if req.url.path=='/history/abc':tools.stopped=True;return httpx.Response(200,json={})
                return httpx.Response(200,json={})
            real=httpx.AsyncClient
            with patch.object(config,'WORKSPACE',root),patch.object(config,'BROWSER_PROFILE_DIR',root/'private'),patch.object(config,'COMFYUI_ENABLED',True),patch.object(config,'OLLAMA_UNLOAD_BEFORE_COMFY',False),patch.object(ads.httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(handler),**kw)):
                try:
                    with self.assertRaises(PermissionError):await ads.comfy_run('x.json','hello',3)
                    self.assertEqual(calls,['/prompt','/history/abc'])
                finally:tools.stopped=False
