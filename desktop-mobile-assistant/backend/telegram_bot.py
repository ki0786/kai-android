"""Opt-in private owner Telegram long poller; token never exposed to the frontend."""
import asyncio
import json
import logging
import os
import re
import time
import shutil
import tempfile
from pathlib import Path
from urllib.parse import quote
import httpx
from . import config, db, tools, browser_agent, reports, llm_router, hybrid_voice, tts_engine

logging.getLogger('httpx').setLevel(logging.WARNING)
logging.getLogger('httpcore').setLevel(logging.WARNING)
state={'state':'disabled','last_update':None}
queue=None
poll_task=None
notify_task=None
workers=set()

class BotError(Exception): pass

def notifications_suppressed():
    """Block real Telegram during pytest/unittest and explicit suppress flag."""
    return bool(
        os.environ.get('PYTEST_CURRENT_TEST')
        or os.environ.get('KAI_SUPPRESS_TELEGRAM') == '1'
        or os.environ.get('ARENA_SUPPRESS_NOTIFICATIONS') == '1'
    )

def configured():
    # Do not fold suppress into configured() — unit tests patch token/enabled and still
    # expect configured() True; call()/send() no-op when suppressed.
    return bool(config.TELEGRAM_BOT_ENABLED and re.fullmatch(r'[0-9]+:[A-Za-z0-9_-]+',config.TELEGRAM_BOT_TOKEN) and config.TELEGRAM_CHAT_ID.isdigit() and (not config.TELEGRAM_ALLOWED_USER_ID or config.TELEGRAM_ALLOWED_USER_ID.isdigit()))
def authorized(message, sender=None):
    if not isinstance(message,dict):return False
    chat=message.get('chat') or {}; sender=sender if sender is not None else message.get('from') or {}
    if not isinstance(chat,dict) or not isinstance(sender,dict):return False
    owner=config.TELEGRAM_ALLOWED_USER_ID or config.TELEGRAM_CHAT_ID
    return bool(chat.get('type')=='private' and str(chat.get('id',''))==config.TELEGRAM_CHAT_ID and str(sender.get('id',''))==owner and owner.isdigit())

def api_url(method):
    if not re.fullmatch(r'[A-Za-z]+',method) or not re.fullmatch(r'[0-9]+:[A-Za-z0-9_-]+',config.TELEGRAM_BOT_TOKEN):raise BotError('Telegram configuration invalid')
    return 'https://api.telegram.org/bot'+config.TELEGRAM_BOT_TOKEN+'/'+method

async def call(method,payload=None,files=None,timeout=35):
    if notifications_suppressed():
        return {'ok': True, 'suppressed': True, 'method': method}
    try:
        async with httpx.AsyncClient(timeout=timeout,follow_redirects=False) as client:
            if files:
                form={k:(json.dumps(v,ensure_ascii=False) if isinstance(v,(dict,list)) else str(v)) for k,v in (payload or {}).items()}
                r=await client.post(api_url(method),data=form,files=files)
            else:r=await client.post(api_url(method),json=payload or {})
            if r.status_code<200 or r.status_code>=300:raise BotError('Telegram API returned HTTP '+str(r.status_code))
            data=r.json()
            if not data.get('ok'):raise BotError('Telegram API rejected the request')
            return data.get('result')
    except (httpx.HTTPError,ValueError,TypeError,AttributeError) as e:
        if isinstance(e,BotError):raise
        raise BotError('Telegram network or response error') from e

def split_text(text,limit=3500):
    # Plain text only; count UTF-16 code units conservatively below Telegram's limit.
    text=str(text);parts=[];buf=[];units=0
    for ch in text:
        count=2 if ord(ch)>0xffff else 1
        if units+count>limit:
            parts.append(''.join(buf));buf=[];units=0
        buf.append(ch);units+=count
    if buf:parts.append(''.join(buf))
    return parts or ['(empty response)']

async def send(text,markup=None):
    if notifications_suppressed():
        return
    for i,chunk in enumerate(split_text(text)):
        payload={'chat_id':config.TELEGRAM_CHAT_ID,'text':chunk,'disable_web_page_preview':True}
        if markup and i==0:payload['reply_markup']=markup
        await call('sendMessage',payload)

def buttons(rows):
    return {'inline_keyboard':[[{'text':label,'callback_data':data} for label,data in row] for row in rows]}

def url_buttons(rows):
    """Inline keyboard with https URL buttons (not callback_data)."""
    keyboard=[]
    for row in rows:
        keyboard.append([{'text':str(label),'url':str(url)} for label,url in row if str(url).startswith(('http://','https://'))])
    return {'inline_keyboard':[r for r in keyboard if r]}

def short(id):return id[:16]
def resolve(prefix,ids):
    if not re.fullmatch(r'[0-9a-f]{16}',prefix):return None
    matches=[id for id in ids if id.startswith(prefix)]
    return matches[0] if len(matches)==1 else None

async def notify(event):
    if not configured() or tools.stopped:return
    kind=event.get('type')
    if kind=='approval_request':
        id=event.get('id','')
        if not re.fullmatch(r'[0-9a-f]{32}',id):return
        # Full exact parameters and target, no untrusted formatting or markup.
        detail={k:event[k] for k in ('kind','params','exact_argv','target','profile','cdp') if k in event}
        text='Approval required (expires in 60 seconds):\n'+json.dumps(detail,ensure_ascii=False,indent=2)
        # Reject oversize requests rather than display a truncated action for approval.
        if len(text.encode('utf-16-le'))//2>3500:
            await send('Approval is too large to review safely in Telegram. Open the assistant to review it.');return
        await send(text,buttons([[('Approve','ap:'+short(id)),('Reject','rj:'+short(id))]]))
    elif kind=='driving_event':
        event=event.get('event') or {}
        if config.DRIVING_TELEGRAM_URGENT and event.get('urgency')=='urgent' and not tools.stopped:
            await send('Urgent driving alert from '+str(event.get('sender_name') or event.get('sender_number') or 'Unknown')[:200]+': '+str(event.get('spoken_summary',''))[:300]+'\nPull over safely before responding.')
    elif kind=='human_verification_needed':
        id=event.get('task_id','')
        if not re.fullmatch(r'[0-9a-f]{32}',id):return
        text='Browser verification required. Open the local app to inspect and complete verification.'
        markup=buttons([[('I completed verification — Resume','br:'+short(id)),('Cancel task','bc:'+short(id))]])
        await send(text,markup)


def enqueue(event):
    if queue is None or not configured() or event.get('type') not in ('approval_request','human_verification_needed','driving_event'):return
    if event.get('type')=='driving_event' and (not config.DRIVING_TELEGRAM_URGENT or tools.stopped or (event.get('event') or {}).get('urgency')!='urgent'):return
    try:queue.put_nowait(dict(event))
    except asyncio.QueueFull:pass

async def notification_worker():
    while True:
        event=await queue.get()
        try:await notify(event)
        except Exception:pass
        finally:queue.task_done()

async def callback(update,broadcast):
    cb=update.get('callback_query') or {}; cbid=cb.get('id',''); msg=cb.get('message') or {}
    if not authorized(msg,cb.get('from') or {}):
        if cbid:
            try:await call('answerCallbackQuery',{'callback_query_id':cbid,'text':'Not authorized'})
            except BotError:pass
        return
    try:await call('answerCallbackQuery',{'callback_query_id':cbid})
    except BotError:pass
    data=cb.get('data','');outcome='Expired or already handled.'
    try:
        prefix,ref=data.split(':',1)
        if prefix in ('ap','rj'):
            id=resolve(ref,list(tools.pending_details))
            item=tools.pending_details.get(id) if id else None; future=tools.pending.get(id) if id else None
            if tools.stopped and prefix=='ap': outcome='Emergency stop is active.'
            elif item and future and not future.done() and item['deadline']>time.time():
                future.set_result(prefix=='ap');outcome='Approved for execution.' if prefix=='ap' else 'Rejected.'
            else:outcome='Approval expired or already decided.'
        elif prefix in ('br','bc'):
            id=resolve(ref,list(browser_agent.active))
            item=db.browser_get(id) if id else None
            if prefix=='br':
                event=browser_agent.resumes.get(id) if id else None
                if tools.stopped:outcome='Emergency stop is active.'
                elif item and item['status']=='waiting_for_human' and event and not event.is_set():event.set();outcome='Resume requested; the page will be checked again.'
                else:outcome='Task is not waiting for verification.'
            elif id and browser_agent.cancel(id):outcome='Cancellation requested.'
            else:outcome='Task is no longer active.'
        elif prefix=='rp':
            id=resolve(ref,[j['id'] for j in db.report_list()]);job=db.report_get(id) if id else None
            if tools.stopped:outcome='Emergency stop is active.'
            elif not job:outcome='Report no longer exists.'
            elif reports.start(job,broadcast):outcome='Report run started. Delivery follows the report settings.'
            else:outcome='Report is already running.'
    except (ValueError,TypeError,AttributeError):outcome='Invalid button.'
    # Clearing buttons is best-effort; state is always checked again on every tap.
    try:
        if msg.get('message_id') is not None:
            await call('editMessageReplyMarkup',{'chat_id':config.TELEGRAM_CHAT_ID,'message_id':msg['message_id'],'reply_markup':{'inline_keyboard':[]}})
    except BotError:pass
    try:await send(outcome)
    except BotError:pass

def offset_key():return 'telegram_offset:'+config.TELEGRAM_BOT_TOKEN.split(':',1)[0]

def thread_key():return 'telegram_thread:'+config.TELEGRAM_BOT_TOKEN.split(':',1)[0]+':'+config.TELEGRAM_CHAT_ID+':'+(config.TELEGRAM_ALLOWED_USER_ID or config.TELEGRAM_CHAT_ID)

async def ensure_thread(new=False):
    thread_id=db.bot_get(thread_key())
    if new or not thread_id or not db.exists(thread_id):
        thread=db.create_thread('Telegram');thread_id=thread['id'];db.bot_set(thread_key(),thread_id)
    return thread_id

async def fetch_photo(photo):
    if not isinstance(photo,dict) or not isinstance(photo.get('file_id'),str):raise ValueError('Invalid photo')
    if photo.get('file_size',0)>10*1024*1024:raise ValueError('Photo exceeds 10 MiB')
    result=await call('getFile',{'file_id':photo['file_id']});path=result.get('file_path','') if isinstance(result,dict) else ''
    if not re.fullmatch(r'[A-Za-z0-9_./-]{1,500}',path) or '..' in path or path.startswith('/'):raise ValueError('Invalid Telegram file path')
    url='https://api.telegram.org/file/bot'+config.TELEGRAM_BOT_TOKEN+'/'+quote(path,safe='/')
    try:
        async with httpx.AsyncClient(timeout=30,follow_redirects=False) as client:
            async with client.stream('GET',url) as r:
                if r.status_code!=200:raise BotError('Telegram photo download failed')
                data=bytearray()
                async for chunk in r.aiter_bytes():
                    data.extend(chunk)
                    if len(data)>10*1024*1024:raise ValueError('Photo exceeds 10 MiB')
    except httpx.HTTPError as e:raise BotError('Telegram photo download failed') from e
    from .main import save_image
    return (await asyncio.to_thread(save_image,bytes(data)))['filename']

MAX_VOICE=15*1024*1024
async def fetch_voice(item):
    if not isinstance(item,dict) or not isinstance(item.get('file_id'),str) or len(item['file_id'])>500: raise ValueError('Invalid voice attachment')
    size=item.get('file_size',0)
    if not isinstance(size,int) or size<0 or size>MAX_VOICE:raise ValueError('Voice exceeds 15 MiB')
    result=await call('getFile',{'file_id':item['file_id']})
    path=result.get('file_path','') if isinstance(result,dict) else ''
    if not re.fullmatch(r'[A-Za-z0-9_./-]{1,500}',path) or '..' in path or path.startswith('/'):raise ValueError('Invalid Telegram file path')
    if isinstance(result.get('file_size'),int) and result['file_size']>MAX_VOICE:raise ValueError('Voice exceeds 15 MiB')
    url='https://api.telegram.org/file/bot'+config.TELEGRAM_BOT_TOKEN+'/'+quote(path,safe='/')
    try:
        async with httpx.AsyncClient(timeout=30,follow_redirects=False,trust_env=False) as client:
            async with client.stream('GET',url) as response:
                if response.status_code!=200:raise BotError('Telegram voice download failed')
                data=bytearray()
                async for chunk in response.aiter_bytes():
                    if tools.stopped:raise PermissionError('Emergency stop active')
                    data.extend(chunk)
                    if len(data)>MAX_VOICE:raise ValueError('Voice exceeds 15 MiB')
        if not data:raise ValueError('Empty audio')
        return bytes(data)
    except httpx.HTTPError as e:raise BotError('Telegram voice download failed') from e

async def send_voice_reply(text):
    if tools.stopped or not config.TELEGRAM_VOICE_REPLIES or not tts_engine.status()['tts_ready']:return
    result=None
    try:
        result=await tts_engine.synthesize(text[:1200])
        wav=tools.safe_path(result['path'])
        if tools.stopped:return
        ff=shutil.which(config.FFMPEG_BIN)
        if ff:
            with tempfile.TemporaryDirectory(prefix='telegram-voice-') as temp:
                ogg=Path(temp)/'voice.ogg';proc=None
                try:
                    proc=await asyncio.create_subprocess_exec(ff,'-hide_banner','-loglevel','error','-y','-i',str(wav),'-c:a','libopus','-b:a','32k',str(ogg),stdout=asyncio.subprocess.DEVNULL,stderr=asyncio.subprocess.DEVNULL)
                    deadline=asyncio.get_running_loop().time()+30
                    while proc.returncode is None:
                        if tools.stopped:raise PermissionError('Emergency stop active')
                        if asyncio.get_running_loop().time()>deadline:raise TimeoutError('FFmpeg timeout')
                        try:await asyncio.wait_for(proc.wait(),.25)
                        except asyncio.TimeoutError:pass
                    if proc.returncode==0 and ogg.is_file() and ogg.stat().st_size>0 and not tools.stopped:
                        with ogg.open('rb') as f:await call('sendVoice',{'chat_id':config.TELEGRAM_CHAT_ID},files={'voice':('reply.ogg',f,'audio/ogg')},timeout=30)
                        return
                finally:
                    if proc and proc.returncode is None:
                        proc.kill();await proc.wait()
        if not tools.stopped:
            with wav.open('rb') as f:await call('sendAudio',{'chat_id':config.TELEGRAM_CHAT_ID},files={'audio':('reply.wav',f,'audio/wav')},timeout=30)
    except asyncio.CancelledError:raise
    except Exception:pass  # Text reply was already delivered; do not disclose secrets in failures.
    finally:
        if result:tools.safe_path(result['path']).unlink(missing_ok=True)

async def conversation(content,image,broadcast):
    from . import main
    tid=await ensure_thread()
    from . import life_os
    if await asyncio.to_thread(life_os.private_thread,tid):
        await send('This private-finance conversation is restricted to the local web UI.');return
    if tid in main.busy_threads:await send('The Telegram thread is busy; try again shortly.');return
    main.busy_threads.add(tid)
    try:
        db.add_message(tid,'user',content,image);await broadcast({'type':'chat_updated','thread_id':tid})
        history=main.context_messages(db.messages(tid));text='';draft_enabled=config.TELEGRAM_STREAM_DRAFTS;last_draft=0
        async for event in llm_router.provider_stream('ollama',config.MODELS['ollama'],history,main.system_prompt(content)):
            if tools.stopped: raise PermissionError('Emergency stop active')
            if isinstance(event,dict):
                if event.get('name')=='create_reminder' and event.get('status')=='done':await broadcast({'type':'meta_updated'})
                continue
            text+=event
            if draft_enabled and time.monotonic()-last_draft>=1 and text.strip():
                try:await call('sendMessageDraft',{'chat_id':config.TELEGRAM_CHAT_ID,'draft_id':1,'text':split_text(text)[0]});last_draft=time.monotonic()
                except BotError:draft_enabled=False
        if not text.strip():raise BotError('Ollama returned an empty reply')
        if tools.stopped: raise PermissionError('Emergency stop active')
        db.add_message(tid,'assistant',text,provider='ollama',model=config.MODELS['ollama']);await broadcast({'type':'chat_updated','thread_id':tid})
        await send(text)
        if not tools.stopped:await send_voice_reply(text)
    except asyncio.CancelledError:raise
    except Exception:
        try:await send('Unable to complete the reply. Your message may have been saved; check the assistant.')
        except BotError:pass
    finally:main.busy_threads.discard(tid)

async def handle_message(message,broadcast):
    if not authorized(message):return
    text=message.get('text') or message.get('caption') or ''
    if not isinstance(text,str) or len(text)>20000:return
    cmd=text.split()[0].split('@')[0].lower() if text.startswith('/') else ''
    from . import main
    if cmd=='/help':await send('/help — commands\n/status — PC status\n/new — new synced chat\n/screen — local-only notice\n/bill and /note — attach a photo for local review\n/meeting — attach audio for local review\n/reports — scheduled reports\n/routines — list routines\n/reel URL — save and analyze a video\n/stop — emergency stop\n/reset — reset stop\nSend text, a photo, or a voice note to chat.');return
    if cmd=='/status':
        status=await asyncio.to_thread(tools.local_tool,'get_pc_status',{})
        try:
            async with httpx.AsyncClient(timeout=1.5,follow_redirects=False) as client:r=await client.get(config.OLLAMA_URL+'/api/tags');ready=r.status_code==200
        except httpx.HTTPError:ready=False
        await send('PC status: '+json.dumps(status,ensure_ascii=False)+'\nOllama: '+('reachable' if ready else 'unreachable')+'\nEmergency stop: '+('ON' if tools.stopped else 'off')+f'\nBrowser tasks: {len(browser_agent.active)} · approvals: {len(tools.pending)}');return
    if cmd=='/stop':await main.stop();await send('Emergency stop activated. Completed actions cannot be undone.');return
    if cmd=='/reset':await main.reset();await send('Emergency stop reset; desktop control remains off.');return
    if cmd=='/new':
        existing=db.bot_get(thread_key())
        if existing in main.busy_threads:await send('Wait for the current Telegram chat to finish.');return
        tid=await ensure_thread(new=True);await broadcast({'type':'chat_updated','thread_id':tid});await send('Started a new synced Telegram chat.');return
    if cmd=='/screen':
        await send('Screenshots are local-only. Open the app on your trusted network to view the screen.')
        return
    if cmd=='/routines':
        from . import routines
        rows=await asyncio.to_thread(routines.list_routines)
        await send('Routines:\n'+'\n'.join(x['name']+' · '+('enabled' if x['enabled'] else 'disabled') for x in rows[:30]) if rows else 'No routines.')
        return
    if cmd=='/reports':
        jobs=db.report_list()
        if not jobs:await send('No scheduled reports.');return
        for job in jobs[:20]:
            await send(job['name']+' · '+('enabled' if job['enabled'] else 'paused')+' · '+job['delivery'],buttons([[('Run Now','rp:'+short(job['id']))]]))
        return
    if cmd in ('/bill','/note','/meeting'):
        if tools.stopped:await send('Emergency stop active; nothing processed.');return
        try:
            if cmd in ('/bill','/note'):
                photos=message.get('photo') or []
                if not photos:raise ValueError('Attach a photo with the command as its caption')
                filename=await fetch_photo(photos[-1]);path=main.image_path(filename)
                try:raw=await asyncio.to_thread(path.read_bytes)
                finally:path.unlink(missing_ok=True)
                from . import vision_ops
                result=await tools.approve_async('telegram_vision_extract',{'kind':cmd,'bytes':len(raw),'processing':'local Ollama'},broadcast,lambda:vision_ops.snap(raw))
                await broadcast({'type':'vision_updated'});await send('Photo extracted. Open Vision Ops to review and explicitly save the draft. Review ID '+result['surface']['surface_id'][:12])
            else:
                attachment=message.get('voice') or message.get('audio')
                if not attachment:raise ValueError('Attach a voice note or audio with /meeting as its caption')
                raw=await fetch_voice(attachment);ext='.ogg' if message.get('voice') else '.m4a'
                from . import ambient_calendar
                result=await tools.approve_async('telegram_ambient_extract',{'bytes':len(raw),'cloud_transcription':False},broadcast,lambda:ambient_calendar.ambient_upload(raw,'meeting'+ext,'Telegram consultation','customer_consultation',False))
                await broadcast({'type':'ambient_updated'});await send('Consultation extracted locally. Open Ambient & Calendar to review; no business record was saved. ID '+result['id'][:12])
        except Exception:await send('Could not process this attachment. Check approval, local model, FFmpeg and supported file format.')
        return
    link=re.search(r'https://(?:www\.|m\.)?instagram\.com/(?:reel|p)/[A-Za-z0-9_-]+/?(?:\?[^\s]*)?',text,re.I)
    if cmd=='/reel' or (not cmd and link):
        if tools.stopped:await send('Emergency stop active; video not saved.');return
        from . import reel_vault
        try:
            candidate=text.split(None,1)[1].strip() if cmd=='/reel' and len(text.split(None,1))>1 else (link.group(0) if link else '')
            url,code=reel_vault.url_check(candidate);id,_=await asyncio.to_thread(reel_vault.add_item,{'url':url})
            jid=await asyncio.to_thread(reel_vault.queue_reel,id,True)
            await asyncio.to_thread(system_ops_reel_audit,id)
            await broadcast({'type':'reels_updated','id':id,'status':'queued'})
            await send('Saved and queued. Review the separate approval request before the bot sends its summary. Job '+jid[:12])
        except (ValueError,LookupError,PermissionError) as e:await send('Could not queue video: '+str(e)[:300])
        return
    if cmd:await send('Unknown command. Use /help.');return
    if tools.stopped:await send('Emergency stop active. Use /reset before chatting.');return
    image=''
    attachment=message.get('voice') or message.get('audio')
    if attachment:
        try:
            data=await fetch_voice(attachment)
            if tools.stopped:raise PermissionError('Emergency stop active')
            transcribed=await hybrid_voice.transcribe_telegram(data,'voice.ogg' if message.get('voice') else 'audio.mp3')
            if tools.stopped:raise PermissionError('Emergency stop active')
            transcript=transcribed.get('text','').strip()
            if not transcript:raise ValueError('No speech recognized')
            text=(text+'\n'+transcript).strip()[:20000]
        except Exception:
            await send('Voice transcription unavailable or failed. Check local voice setup or send text.');return
    if message.get('photo'):
        photos=message['photo']
        if not isinstance(photos,list) or not photos:return
        try:image=await fetch_photo(photos[-1])
        except Exception:await send('Photo could not be downloaded or processed.');return
    if not text.strip() and not image:return
    from . import memory_vault
    await asyncio.to_thread(memory_vault.suggest,text)
    await conversation(text,image,broadcast)

async def process(update,broadcast):
    if 'callback_query' in update:await callback(update,broadcast)
    elif 'message' in update:await handle_message(update['message'],broadcast)

def dispatch(update,broadcast):
    # Long inference never blocks polling /stop or button callbacks.
    async def run():
        try:await process(update,broadcast)
        except asyncio.CancelledError:raise
        except Exception:pass
    task=asyncio.create_task(run());workers.add(task);task.add_done_callback(workers.discard)

async def poll(broadcast):
    delay=1
    state['state']='polling'
    while True:
        try:
            offset=int(db.bot_get(offset_key(),'0'))
            updates=await call('getUpdates',{'offset':offset,'timeout':25,'allowed_updates':['message','callback_query']},timeout=35)
            if not isinstance(updates,list):raise BotError('Invalid updates response')
            state['state']='polling';delay=1
            for update in sorted(updates,key=lambda u:u.get('update_id',-1) if isinstance(u,dict) else -1):
                if not isinstance(update,dict) or type(update.get('update_id')) is not int or update['update_id']<0:continue
                if db.bot_claim_update(update['update_id'],offset_key()):
                    state['last_update']=time.time();db.bot_set('telegram_last_update:'+config.TELEGRAM_BOT_TOKEN.split(':',1)[0],state['last_update']);dispatch(update,broadcast)
        except asyncio.CancelledError:raise
        except Exception:
            state['state']='error';await asyncio.sleep(delay);delay=min(delay*2,60)

async def start(broadcast):
    global queue,poll_task,notify_task
    if not configured():state['state']='disabled';return
    saved=db.bot_get('telegram_last_update:'+config.TELEGRAM_BOT_TOKEN.split(':',1)[0])
    try:state['last_update']=float(saved) if saved else None
    except ValueError:state['last_update']=None
    queue=asyncio.Queue(maxsize=100)
    poll_task=asyncio.create_task(poll(broadcast));notify_task=asyncio.create_task(notification_worker())

async def shutdown():
    global queue,poll_task,notify_task
    tasks=[t for t in (poll_task,notify_task,*list(workers)) if t]
    for t in tasks:t.cancel()
    if tasks:await asyncio.gather(*tasks,return_exceptions=True)
    poll_task=None;notify_task=None;queue=None;workers.clear();state['state']='disabled'


def system_ops_reel_audit(id):
    from . import system_ops
    system_ops.audit('telegram_owner','reel_capture',id,'queued')
