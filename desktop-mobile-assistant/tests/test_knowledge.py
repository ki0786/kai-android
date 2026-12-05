import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
try:
 from openpyxl import Workbook
except ImportError:
 Workbook=None
from fastapi.testclient import TestClient
from backend import config, db, knowledge, tools, llm_router, web_search, reports
from backend.main import app

class KnowledgeAPI(unittest.TestCase):
 def test_upload_search_delete_security_and_csv(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d); inbox=root/'inbox';out=root/'outputs';imgs=root/'chat_images'
   for x in (inbox,out,imgs):x.mkdir()
   with patch.object(config,'TOKEN','z'*32),patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',imgs),patch.object(config,'SHORTCUTS',root/'shortcuts.json'),patch.object(config,'KNOWLEDGE_EMBEDDINGS',False),patch.object(config,'BRAVE_SEARCH_API_KEY',''):
    with TestClient(app,base_url='http://testserver') as c:
     h={'origin':'http://testserver'}
     self.assertEqual(c.get('/api/knowledge').status_code,401)
     self.assertEqual(c.post('/api/login',headers=h,json={'token':'z'*32}).status_code,200)
     self.assertEqual(c.post('/api/knowledge',headers={'origin':'http://evil'},files={'file':('a.txt',b'secret','text/plain')}).status_code,403)
     with c.websocket_connect('/ws',headers=h) as ws:
      r=c.post('/api/knowledge',headers=h,files={'file':('price.csv',b'Item,Cost\nMango,42\n','text/csv')});self.assertEqual(r.status_code,200);self.assertEqual(ws.receive_json()['type'],'knowledge_updated')
     doc=r.json();self.assertFalse(doc['embedded']);rows=c.get('/api/knowledge/search',params={'q':'Mango'}).json();self.assertEqual(rows[0]['location'],'row 2');self.assertIn('42',rows[0]['excerpt']);self.assertIn('price.csv',rows[0]['citation'])
     self.assertEqual(c.post('/api/knowledge',headers=h,files={'file':('bad.exe',b'hello','text/plain')}).status_code,400)
     self.assertEqual(c.post('/api/knowledge',headers=h,files={'file':('bad.pdf',b'no','application/pdf')}).status_code,400)
     self.assertEqual(c.post('/api/chat/stream',headers=h,json={'provider':'ollama','thread_id':'x','content':'hi','allow_web_search':True}).status_code,404)
     report={'name':'catalog','enabled':True,'schedule_type':'daily','daily_time':'09:00','interval_minutes':60,'sources':['knowledge'],'knowledge_query':'Mango','delivery':'in_app'}
     saved=c.post('/api/reports',headers=h,json=report);self.assertEqual(saved.status_code,200);self.assertEqual(saved.json()['knowledge_query'],'Mango')
     self.assertEqual(c.post('/api/reports',headers=h,json={**report,'knowledge_query':''}).status_code,400)
     self.assertEqual(c.delete('/api/knowledge/'+doc['id'],headers=h).status_code,200);self.assertEqual(c.get('/api/knowledge/search',params={'q':'Mango'}).json(),[])
     self.assertIn(c.delete('/api/knowledge/../../oops',headers=h).status_code,(404,405))
 def test_pdf_page_citation(self):
  from pypdf import PdfWriter
  from pypdf.generic import DecodedStreamObject, NameObject, DictionaryObject
  writer=PdfWriter();page=writer.add_blank_page(width=300,height=300)
  font=DictionaryObject({NameObject('/Type'):NameObject('/Font'),NameObject('/Subtype'):NameObject('/Type1'),NameObject('/BaseFont'):NameObject('/Helvetica')})
  page[NameObject('/Resources')]=DictionaryObject({NameObject('/Font'):DictionaryObject({NameObject('/F1'):writer._add_object(font)})})
  stream=DecodedStreamObject();stream.set_data(b'BT /F1 12 Tf 20 100 Td (Unique mango invoice) Tj ET');page[NameObject('/Contents')]=writer._add_object(stream)
  f=io.BytesIO();writer.write(f)
  with tempfile.TemporaryDirectory() as d:
   root=Path(d)
   with patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'KNOWLEDGE_EMBEDDINGS',False):
    db.init();knowledge.index_bytes('invoice.pdf',f.getvalue());self.assertEqual(knowledge.search('mango')[0]['location'],'page 1')
 @unittest.skipIf(Workbook is None,'openpyxl not installed')
 def test_xlsx_and_vectors(self):
  with tempfile.TemporaryDirectory() as d:
   root=Path(d)
   with patch.object(config,'WORKSPACE',root),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'KNOWLEDGE_EMBEDDINGS',True),patch.object(config,'KNOWLEDGE_EMBED_MODEL','test-model'):
    db.init();wb=Workbook();ws=wb.active;ws.title='Catalog';ws.append(['SKU','Price']);ws.append(['ABC-123',50]);f=io.BytesIO();wb.save(f);wb.close()
    with patch('backend.knowledge.embeddings',side_effect=lambda texts:[[1.0,0.0] for _ in texts]):
     item=knowledge.index_bytes('catalog.xlsx',f.getvalue());self.assertTrue(item['embedded']);result=knowledge.search('ABC 123');self.assertIn('sheet Catalog, row 2',result[0]['location'])
    self.assertTrue(knowledge.delete(item['id']));self.assertEqual(len(list((root/'knowledge').iterdir())),0)

class ToolsTest(unittest.TestCase):
 def test_web_opt_in_and_schema(self):
  with patch.object(config,'BRAVE_SEARCH_API_KEY','secret'):
   names=lambda: [x['function']['name'] for x in llm_router.make_request('ollama','qwen3.5:4b',[{'role':'user','content':'x'}],None,True)[2]['tools']]
   self.assertNotIn('web_search',names());self.assertIn('search_knowledge',names())
   with self.assertRaisesRegex(ValueError,'not authorized'):tools.local_tool('web_search',{'query':'test'})
   token=tools.web_search_allowed.set(True)
   try:
    self.assertIn('web_search',names())
    with patch('backend.web_search.search',return_value=[{'url':'https://example.com'}]) as mock:
     self.assertEqual(tools.local_tool('web_search',{'query':'test'})[0]['url'],'https://example.com');mock.assert_called_once()
   finally:tools.web_search_allowed.reset(token)
 def test_search_client_and_sanitization(self):
  class Response:
   status_code=200
   def json(self):return {'web':{'results':[{'title':'Example','url':'https://example.com/a','description':'snippet'},{'url':'javascript:alert(1)'},{'url':'https://u:p@example.com'}]}}
  class Client:
   def __init__(self,*a,**kw):self.kw=kw
   def __enter__(self):return self
   def __exit__(self,*args):pass
   def get(self,url,headers,params):
    self.assert_url=url;self.headers=headers;return Response()
  c=Client()
  with patch.object(config,'BRAVE_SEARCH_API_KEY','very-secret'),patch('backend.web_search.httpx.Client',return_value=c):
   web_search._last=0;results=web_search.search('hello')
   self.assertEqual(len(results),1);self.assertEqual(c.headers['X-Subscription-Token'],'very-secret');self.assertNotIn('very-secret',c.assert_url)
   with self.assertRaisesRegex(ValueError,'rate limit'):web_search.search('again')
