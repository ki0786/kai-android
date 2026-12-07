"""Deterministic local Arena simulator, not a representation of the real site's DOM."""
import io, zipfile, base64, tempfile, subprocess
from pathlib import Path
from fastapi import APIRouter, FastAPI, Form, UploadFile, File
from fastapi.responses import HTMLResponse, Response, JSONResponse
router=APIRouter(); submissions=[]
PNG=base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=')
def make_mp4():
 import imageio_ffmpeg
 with tempfile.TemporaryDirectory() as d:
  p=Path(d)/'sample.mp4'
  subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(),'-loglevel','error','-f','lavfi','-i','color=c=purple:s=160x90:d=1','-pix_fmt','yuv420p','-movflags','+faststart','-y',str(p)],check=True)
  return p.read_bytes()
MP4=None
@router.get('/mock/{mode}',response_class=HTMLResponse)
async def page(mode:str):
 if mode not in ('agent','video','image','text','captcha'): return HTMLResponse('Not found',status_code=404)
 captcha='<div data-captcha>Human verification required</div>' if mode=='captcha' else ''
 return f'''<!doctype html><html><body>{captcha}<form id="form"><input type="file" name="images" multiple><textarea name="prompt"></textarea><button type="submit">Send</button></form><div id="output"></div><script>
 const mode = new URLSearchParams(location.search).get('mode') || '{mode}';
 document.querySelector('form').onsubmit=async e=>{{ e.preventDefault(); let r=await fetch('/mock/submit/'+mode,{{method:'POST',body:new FormData(e.target)}}); let data=await r.json(); setTimeout(()=>{{document.querySelector('#output').innerHTML=mode==='text'?'<div data-response>Mock research report: '+data.prompt.replace(/[<>]/g,'')+'</div>':'<a data-artifact download href="/mock/artifact/'+mode+'">Download</a>'}},200); }};
 </script></body></html>'''
@router.post('/mock/submit/{mode}')
async def submit(mode:str,prompt:str=Form(...),images:list[UploadFile]=File(default=[])):
 submissions.append({'mode':mode,'prompt':prompt,'uploads':[x.filename for x in images]}); return {'prompt':prompt}
@router.get('/mock/artifact/{mode}')
async def artifact(mode:str):
 global MP4
 if mode=='agent':
  b=io.BytesIO()
  with zipfile.ZipFile(b,'w') as z: z.writestr('index.html','<!doctype html><meta name="viewport" content="width=device-width"><title>Color puzzle</title><h1>Color puzzle</h1><p id="score">Score: 0</p><button onclick="document.getElementById(\'score\').innerText=\'Score: 1\'">Solve puzzle</button>')
  return Response(b.getvalue(),media_type='application/zip',headers={'Content-Disposition':'attachment; filename="puzzle.zip"'})
 if mode=='video':
  if MP4 is None: MP4=make_mp4()
  return Response(MP4,media_type='video/mp4',headers={'Content-Disposition':'attachment; filename="sample.mp4"'})
 return Response(PNG,media_type='image/png',headers={'Content-Disposition':'attachment; filename="sample.png"'})
app=FastAPI(); app.include_router(router)
alerts=[]
@router.post('/mock/webhook')
async def webhook(payload:dict): alerts.append(payload); return {'ok':True}
@router.get('/mock-observations')
async def observations(): return {'submissions':submissions,'alerts':alerts}
