import asyncio
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from backend import config,db,tools,routines,memory_vault,system_ops
from backend.main import app,webhook_rates

class Upgrade5Tests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.root=Path(self.tmp.name);(self.root/'inbox').mkdir()
        self.ps=[patch.object(config,'WORKSPACE',self.root),patch.object(config,'INBOX',self.root/'inbox'),patch.object(config,'BROWSER_PROFILE_DIR',self.root/'profile'),patch.object(config,'DB_PATH',self.root/'assistant.db')]
        for p in self.ps:p.start()
        tools.stopped=False;db.init();webhook_rates.clear()
    def tearDown(self):
        tools.stopped=False
        for p in reversed(self.ps):p.stop()
        self.tmp.cleanup()
    def test_memory_approval_and_export(self):
        with patch.object(config,'MEMORY_AUTO_EXTRACT',True):
            m=memory_vault.suggest('Please remember that blue shirts are preferred')
            self.assertFalse(m['approved']);self.assertNotIn('blue',memory_vault.prompt('blue'))
            self.assertNotIn('blue',(self.root/'memory_vault.md').read_text())
            m=memory_vault.save({'approved':True,'pinned':True},m['id'])
            self.assertIn('blue',memory_vault.prompt('unrelated'));self.assertIn('blue',(self.root/'memory_vault.md').read_text())
            memory_vault.remove(m['id']);self.assertNotIn('blue',(self.root/'memory_vault.md').read_text())
        with patch.object(config,'MEMORY_AUTO_EXTRACT',False):self.assertIsNone(memory_vault.suggest('remember that secret'))
    def test_memory_no_pending_search_and_bounded(self):
        memory_vault.save({'content':'x'*1000,'pinned':True})
        memory_vault.save({'content':'secret pending','approved':False})
        self.assertLessEqual(len(memory_vault.prompt()),800)
        self.assertFalse(tools.local_tool('search_memory_vault',{'query':'secret'}))
        with self.assertRaises(ValueError):memory_vault.save({'content':'ok','unknown':1})
    def test_backup_includes_wal_and_retention(self):
        with patch.object(config,'BACKUP_KEEP_COUNT',2):
            writer=sqlite3.connect(config.DB_PATH);writer.execute('PRAGMA wal_autocheckpoint=0')
            writer.execute("INSERT INTO memory_vault VALUES ('wal-test','general','key','uncheckpointed data','test',0,1,1,1)");writer.commit()
            self.assertTrue((self.root/'assistant.db-wal').exists())
            out=system_ops.backup();writer.close();p=system_ops.backup_path(out['filename'])
            c=sqlite3.connect(p)
            try:
                self.assertEqual(c.execute('PRAGMA integrity_check').fetchone()[0],'ok')
                self.assertEqual(c.execute('SELECT content FROM memory_vault').fetchone()[0],'uncheckpointed data')
            finally:c.close()
            system_ops.backup();system_ops.backup();self.assertEqual(len(system_ops.list_backups()),2)
            with self.assertRaises(ValueError):system_ops.backup_path('../../assistant.db')
    def test_routine_validation_and_dedup(self):
        routines.starters();rows=routines.list_routines();self.assertEqual(len(rows),2);self.assertTrue(all(not r['enabled'] for r in rows))
        routines.starters();self.assertEqual(len(routines.list_routines()),2)
        with self.assertRaises(ValueError):routines.save({'name':'bad','steps':[{'type':'shell'}]})
        with self.assertRaises(ValueError):routines.save({'name':'bad','steps':[{'type':'pc_status'}]*11})
        routines.mark_seen('a','n1777777777777777777',5);self.assertTrue(routines.is_seen('a','n1777777777777777777',5));self.assertFalse(routines.is_seen('a','n1777777777777777778',5));self.assertFalse(routines.is_seen('a','n1777777777777777777',6))
    async def test_routine_run_and_cancel(self):
        async def broadcast(v):pass
        r=routines.save({'name':'quick','steps':[{'type':'save_output','params':{'text':'hello'}}]})
        run=routines.start(r['id'],broadcast);await asyncio.gather(routines.active[r['id']]);h=routines.history(r['id'])[0]
        self.assertEqual(h['status'],'completed');self.assertEqual((self.root/h['output_path']).read_text(),'hello')
        async def slow(*args):await asyncio.sleep(30)
        with patch.object(routines,'step',slow):
            run=routines.start(r['id'],broadcast);await asyncio.sleep(.02);tools.stop();await routines.cancel_all();self.assertEqual(routines.history(r['id'])[0]['status'],'cancelled')
            with self.assertRaises(PermissionError):routines.start(r['id'],broadcast)
    async def test_doctor(self):
        with patch.object(system_ops,'probe',return_value=False):
            report=await system_ops.doctor();self.assertEqual(report['sqlite']['state'],'green');self.assertEqual(report['ollama']['state'],'yellow');self.assertIn('disk',report);self.assertNotIn(config.TOKEN,json.dumps(report)) if config.TOKEN else None
    async def test_api_auth_and_webhook(self):
        # ASGITransport without lifespan so the temp DB remains isolated.
        import httpx
        import backend.main as main
        with patch.object(config,'TOKEN','x'*32),patch.object(config,'LEAD_WEBHOOK_SECRET','hook-secret'):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app),base_url='http://testserver') as client:
                self.assertEqual((await client.get('/api/routines')).status_code,401)
                self.assertEqual((await client.post('/api/webhooks/leads',json={'name':'A'})).status_code,401)
                r=await client.post('/api/webhooks/leads',headers={'X-Webhook-Secret':'hook-secret'},json={'name':'A','phone':'+91 99999 12345','item':'desk','source':'website','budget':'100'})
                self.assertEqual(r.status_code,200,r.text);self.assertEqual(len(await asyncio.to_thread(__import__('backend.business_ops',fromlist=['']).list_records,'leads')),1)
                self.assertEqual(len(system_ops.audit_list('webhook_lead')),1)
                self.assertEqual((await client.post('/api/webhooks/leads',headers={'X-Webhook-Secret':'hook-secret'},json={'name':'B','phone':'<script>'})).status_code,400)
                self.assertEqual((await client.post('/api/login',headers={'Origin':'http://evil.test'},json={'token':'x'*32})).status_code,403)
                self.assertEqual((await client.post('/api/login',headers={'Origin':'http://testserver'},json={'token':'x'*32})).status_code,200)
                self.assertEqual((await client.get('/api/routines')).status_code,200)
                self.assertEqual((await client.post('/api/memory-vault',headers={'Origin':'http://evil.test'},json={'content':'x'})).status_code,403)
                tools.stopped=True
                self.assertEqual((await client.post('/api/webhooks/leads',headers={'X-Webhook-Secret':'hook-secret'},json={'name':'B'})).status_code,403)
                with patch.object(config,'LEAD_WEBHOOK_SECRET',''):
                    self.assertEqual((await client.post('/api/webhooks/leads',json={})).status_code,503)
    async def test_watcher_settle_and_dedup(self):
        import time
        async def broadcast(v):pass
        routines.observed.clear()
        r=routines.save({'name':'watch','trigger_type':'inbox','enabled':True,'steps':[{'type':'save_output','params':{'text':'{{trigger_file}}'}}]})
        p=self.root/'inbox'/'a.txt';p.write_text('hello')
        st=p.stat();key=r['id']+':a.txt'
        routines.observed[key]=(st.st_mtime_ns,st.st_size,time.monotonic()-3)
        task=asyncio.create_task(routines.scheduler(broadcast))
        try:
            await asyncio.sleep(.3)
            if r['id'] in routines.active:await asyncio.gather(routines.active[r['id']])
            rows=routines.history(r['id']);self.assertEqual(len(rows),1);self.assertEqual(rows[0]['status'],'completed')
            self.assertEqual((self.root/rows[0]['output_path']).read_text(),'inbox/a.txt')
            routines.observed[key]=(st.st_mtime_ns,st.st_size,time.monotonic()-3)
            await asyncio.sleep(1.2);self.assertEqual(len(routines.history(r['id'])),1)
        finally:
            task.cancel();await asyncio.gather(task,return_exceptions=True);await routines.cancel_all();routines.observed.clear()
    async def test_action_needs_approval_and_audit(self):
        seen=[]
        async def broadcast(event):
            seen.append(event)
            if event['type']=='approval_request':tools.pending[event['id']].set_result(False)
        with self.assertRaises(PermissionError):
            await routines.step({'type':'request_approval_action','params':{'kind':'command','params':{'name':'system_info'}}},'','','run',broadcast)
        self.assertEqual(seen[0]['type'],'approval_request')
        self.assertEqual(system_ops.audit_list('approval')[0]['status'],'rejected')
    async def test_ollama_summarize_local_and_no_think(self):
        import httpx
        requests=[];real=httpx.AsyncClient
        def respond(req):
            requests.append(req);return httpx.Response(200,json={'message':{'content':'summary'}})
        with patch.object(routines.httpx,'AsyncClient',lambda *a,**kw:real(transport=httpx.MockTransport(respond),**kw)):
            self.assertEqual(await routines.step({'type':'llm_summarize'},'private local data','','run',None),'summary')
        data=json.loads(requests[0].content);self.assertEqual(data['model'],'qwen3.5:4b');self.assertFalse(data['think']);self.assertEqual(requests[0].url.host,'127.0.0.1')
    async def test_webhook_rate_limit(self):
        import httpx
        with patch.object(config,'LEAD_WEBHOOK_SECRET','key'):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app),base_url='http://testserver') as c:
                for _ in range(30):self.assertEqual((await c.post('/api/webhooks/leads')).status_code,401)
                self.assertEqual((await c.post('/api/webhooks/leads')).status_code,429)
