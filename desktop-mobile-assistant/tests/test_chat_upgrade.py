import asyncio
import base64
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from PIL import Image
from fastapi.testclient import TestClient
from backend import config, db, llm_router
from backend.main import app

class Router(unittest.IsolatedAsyncioTestCase):
    async def test_formats_and_reasoning(self):
        messages=[{'role':'user','content':str(i),'image':'YWJj'} for i in range(3)]
        for p in ['ollama','gemini','openrouter']:
            formatted=llm_router.prepare(p,messages,None)
            self.assertNotIn('YWJj',str(formatted[0]))
            self.assertIn('YWJj',str(formatted[1]))
        with patch.dict(config.KEYS,{'gemini':'key','openrouter':'key'}):
            _,headers,payload=llm_router.make_request('ollama','qwen3.5:4b',messages,None,True)
            self.assertIs(payload['think'],False)
            self.assertEqual(payload['messages'][-1]['images'],['YWJj'])
            self.assertNotIn('think',llm_router.make_request('ollama','llama3.2',messages,None,True)[2])
            url,headers,p=llm_router.make_request('gemini','gemini-3.5-flash-lite',messages,None,True)
            self.assertEqual(headers['x-goog-api-key'],'key');self.assertNotIn('key',url)
            self.assertEqual(p['contents'][-1]['parts'][-1]['inlineData']['data'],'YWJj')
            p=llm_router.make_request('openrouter','org/model',messages,None,True)[2]
            self.assertTrue(p['messages'][-1]['content'][-1]['image_url']['url'].startswith('data:image/jpeg;base64,'))
    async def test_fallback_only_before_output(self):
        async def fake(p,m,messages,instruction):
            if p=='ollama': raise llm_router.ProviderFailure('rate limit',True)
            yield 'hello'
        with patch.object(config,'FALLBACK',['ollama','gemini']),patch.object(llm_router,'provider_stream',fake):
            events=[x async for x in llm_router.stream_chat('ollama','llama3.2',[{'role':'user','content':'x'}])]
            self.assertEqual(events[0]['provider'],'gemini');self.assertTrue(events[0]['fallback'])
        async def partial(p,m,messages,instruction):
            yield 'part'
            raise llm_router.ProviderFailure('disconnected',True)
        with patch.object(config,'FALLBACK',['ollama','gemini']),patch.object(llm_router,'provider_stream',partial):
            iterator=llm_router.stream_chat('ollama','llama3.2',[{'role':'user','content':'x'}])
            self.assertEqual((await anext(iterator))['type'],'meta');self.assertEqual((await anext(iterator))['text'],'part')
            with self.assertRaises(llm_router.ProviderFailure): await anext(iterator)

class ApiUpgrade(unittest.TestCase):
    def test_end_to_end(self):
        async def fake_stream(*args):
            yield {'type':'meta','provider':'ollama','model':'qwen3.5:4b','fallback':False}
            yield {'type':'delta','text':'hello '}
            yield {'type':'delta','text':'world'}
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory); inbox=root/'inbox';out=root/'outputs';images=root/'chat_images'
            for x in (inbox,out,images): x.mkdir()
            with patch.object(config,'TOKEN','a'*32), patch.object(config,'WORKSPACE',root),patch.object(config,'INBOX',inbox),patch.object(config,'OUTPUTS',out),patch.object(config,'CHAT_IMAGES',images),patch.object(config,'DB_PATH',root/'assistant.db'),patch.object(llm_router,'stream_chat',fake_stream):
                with TestClient(app,base_url='http://testserver') as c:
                    h={'origin':'http://testserver'}
                    self.assertEqual(c.post('/api/login',headers=h,json={'token':'a'*32}).status_code,200)
                    threads=c.get('/api/threads').json(); tid=threads[0]['id']
                    buffer=io.BytesIO();Image.new('RGB',(1600,800),'red').save(buffer,format='PNG')
                    res=c.post('/api/chat-image',headers=h,files={'file':('photo.png',buffer.getvalue(),'image/png')});self.assertEqual(res.status_code,200);img=res.json()['filename']
                    with Image.open(images/img) as picture: self.assertEqual(picture.size,(1280,640))
                    self.assertEqual(c.get('/api/chat-image/'+img).headers['content-type'],'image/jpeg')
                    stream=c.post('/api/chat/stream',headers=h,json={'thread_id':tid,'provider':'ollama','model':'qwen3.5:4b','content':'describe','image_filename':img})
                    self.assertEqual(stream.status_code,200);events=[json.loads(s) for s in stream.text.splitlines()]
                    self.assertEqual([x['type'] for x in events],['meta','delta','delta','done']);self.assertEqual(events[-1]['text'],'hello world')
                    self.assertTrue(any(x['kind']=='chat' and x['state']=='completed' for x in c.get('/api/activity').json()['items']))
                    messages=c.get(f'/api/threads/{tid}/messages').json();self.assertEqual([x['role'] for x in messages],['user','assistant']);self.assertEqual(messages[0]['image_path'],img)
                    self.assertEqual(c.delete(f'/api/threads/{tid}',headers=h).status_code,200);self.assertFalse((images/img).exists())
                    self.assertEqual(c.post('/api/chat-image',headers={'origin':'http://evil'},files={'file':('x.png',buffer.getvalue(),'image/png')}).status_code,403)
                    self.assertEqual(c.get('/api/chat-image/not-a-name.jpg').status_code,400)
if __name__=='__main__':unittest.main()
