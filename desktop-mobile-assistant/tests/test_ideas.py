import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from fastapi.testclient import TestClient
from backend import config
from backend.main import app

class IdeaMapTests(unittest.TestCase):
 def test_crud_stream_and_build(self):
  async def stream(model,messages,instruction):
   yield 'What is '; yield 'your audience?'
  async def invoke(provider,model,messages,instruction=None):
   if 'Extract an idea map' in (instruction or ''):
    return json.dumps({'topic':'Tea','audience':'Students','proof':'Natural ingredients','hook':'Morning boost','score':70,'feedback':'Add more proof.'})
   return '# Pack\n## Video\nScript\n## Captions\n1. Caption\n## Carousel\nFive slides'
  with tempfile.TemporaryDirectory() as d:
   root=Path(d); inbox=root/'inbox';output=root/'outputs';images=root/'chat_images'
   for x in [inbox,output,images]:x.mkdir()
   with patch.object(config,'TOKEN','x'*32),patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',output),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(config,'SHORTCUTS',root/'shortcuts.json'),patch('backend.llm_router.ollama_plain_stream',stream),patch('backend.llm_router.invoke',invoke):
    with TestClient(app,base_url='http://testserver') as c:
     h={'origin':'http://testserver'}
     self.assertEqual(c.get('/api/idea-maps').status_code,401)
     self.assertEqual(c.post('/api/login',headers=h,json={'token':'x'*32}).status_code,200)
     self.assertEqual(c.post('/api/idea-maps',headers={'origin':'http://evil'},json={}).status_code,403)
     with c.websocket_connect('/ws',headers=h) as ws:
      r=c.post('/api/idea-maps',headers=h,json={'title':'Test'});self.assertEqual(r.status_code,200);item=r.json();id=item['id'];self.assertEqual(ws.receive_json(),{'type':'idea_updated','id':id})
     self.assertEqual(c.get('/api/idea-maps').json()[0]['id'],id)
     update={'revision':0,'title':'Test','topic':'Tea','audience':'','proof':'','hook':'','score':0,'feedback':''}
     self.assertEqual(c.put('/api/idea-maps/'+id,headers=h,json=update).status_code,200)
     self.assertEqual(c.put('/api/idea-maps/'+id,headers=h,json=update).status_code,409)
     update['score']=101;self.assertEqual(c.put('/api/idea-maps/'+id,headers=h,json=update).status_code,422)
     turn=c.post('/api/idea-maps/'+id+'/turn',headers=h,json={'content':'I sell tea','model':'qwen3.5:4b'})
     events=[json.loads(x) for x in turn.text.splitlines()];self.assertEqual([x['type'] for x in events],['delta','delta','status','done'])
     item=c.get('/api/idea-maps/'+id).json();self.assertEqual(item['audience'],'Students');self.assertEqual(item['score'],70);self.assertEqual(len(item['conversation']),2)
     built=c.post('/api/idea-maps/'+id+'/build',headers=h,json={});self.assertEqual(built.status_code,200);self.assertTrue((output/built.json()['name']).is_file())
     self.assertEqual(c.get(built.json()['url']).status_code,200)
     activity=c.get('/api/activity').json()['items'];self.assertTrue(any(x['kind']=='idea' and x['state']=='completed' for x in activity));self.assertTrue(any(x['kind']=='content_pack' and x['state']=='completed' and x['output_path'].startswith('outputs/') for x in activity))
     self.assertEqual(c.delete('/api/idea-maps/'+id,headers=h).status_code,200);self.assertEqual(c.get('/api/idea-maps/'+id).status_code,404)
 def test_invalid_extraction(self):
  from backend.main import clean_extraction
  for s in ['bad','{}','{"topic":"x","score":101}']:
   with self.assertRaises(ValueError):clean_extraction(s)
