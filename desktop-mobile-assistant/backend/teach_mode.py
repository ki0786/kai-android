"""Opt-in demonstration recording. Input values are never captured."""
import asyncio,json,re,time,uuid
from . import browser_agent,db,tools,task_queue,routines,secret_vault
from playwright.async_api import async_playwright

sessions={}
RECORD_JS=r'''(() => {
 if (window.__assistantTeachInstalled) return; window.__assistantTeachInstalled=true;
 function selector(e) { if(e.id && /^[A-Za-z_][A-Za-z0-9_-]{0,70}$/.test(e.id)) return '#'+CSS.escape(e.id); let p=[]; while(e&&e.nodeType===1&&p.length<6){let n=1,t=e;while(t=t.previousElementSibling)if(t.tagName===e.tagName)n++;p.unshift(e.tagName.toLowerCase()+':nth-of-type('+n+')');e=e.parentElement}return p.join(' > '); }
 function label(e){ return (e.getAttribute('aria-label') || e.getAttribute('placeholder') || e.getAttribute('name') || (e.labels&&e.labels[0]&&e.labels[0].innerText) || (e.tagName==='BUTTON'?e.innerText:'') || '').slice(0,120); }
 function record(kind,e){ if(!e.isTrusted || !e.target || !e.target.tagName) return; let t=e.target;let button=t.closest('button,a,input,select,textarea,[role=button]')||t;let x={kind,selector:selector(button),label:label(button),role:(button.getAttribute('role')||button.tagName.toLowerCase()).slice(0,50),input_type:(button.type||'').slice(0,30)};window.__assistantTeachRecord(x).catch(()=>{}); }
 document.addEventListener('click',e=>record('click',e),true);
 document.addEventListener('change',e=>{if(e.target.matches('input,textarea,select')) record(e.target.tagName==='SELECT'?'select':'input',e)},true);
})()'''

def get(id):
    with db.connect() as c:r=c.execute('SELECT * FROM demo_recordings WHERE id=?',(id,)).fetchone()
    if not r:raise LookupError('Recording not found')
    d=dict(r);d['steps']=json.loads(d.pop('steps_json'));return d

def list_recordings():
    with db.connect() as c:ids=[r[0] for r in c.execute('SELECT id FROM demo_recordings ORDER BY created_at DESC LIMIT 100')]
    return [get(i) for i in ids]

def sanitize_event(event):
    if not isinstance(event,dict) or event.get('kind') not in ('navigate','click','input','select','note'):raise ValueError('Invalid recorded action')
    kind=event['kind'];out={'kind':kind}
    if kind=='navigate':
        url=browser_agent.public_url(event.get('url',''))
        if not browser_agent.safe_url(url):raise ValueError('Navigation host not permitted')
        out['url']=url
    elif kind=='note':out['text']=secret_vault.redact_vault_secrets(str(event.get('text',''))[:500])
    else:
        for k,limit in [('selector',300),('label',120),('role',50),('input_type',30)]:out[k]=secret_vault.redact_vault_secrets(str(event.get(k,''))[:limit])
        if not out['selector']:raise ValueError('Selector missing')
        out['requires_approval']=True
        if kind in ('input','select'):
            # Do not read, transport, or store any field values, even for apparently benign inputs.
            out['value']='vault://<choose_handle>';out['sensitive']=True
        if kind=='click':out['submit_like']=bool(re.search(r'\b(submit|send|delete|pay|confirm|purchase|place order)\b',out['label'],re.I) or out['input_type'].lower()=='submit')
    return out

def append(id,event):
    if tools.stopped:raise PermissionError('Emergency stop active')
    step=sanitize_event(event)
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE');r=c.execute('SELECT status,steps_json FROM demo_recordings WHERE id=?',(id,)).fetchone()
        if not r or r['status']!='recording':raise ValueError('Recording is not active')
        steps=json.loads(r['steps_json'])
        if len(steps)>=100:raise ValueError('Recording reached 100 steps')
        steps.append(step);c.execute('UPDATE demo_recordings SET steps_json=? WHERE id=?',(json.dumps(steps,ensure_ascii=False),id))
    return step

async def start(title,broadcast):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if sessions:raise ValueError('Only one Teach session at a time')
    if not isinstance(title,str) or not 1<=len(title.strip())<=100:raise ValueError('Invalid title')
    pw=await async_playwright().start()
    try:
        try:browser=await pw.chromium.connect_over_cdp(browser_agent.cdp_url())
        except Exception:raise ConnectionError('Supervised browser is not reachable; launch it and open an allowed tab') from None
        pages=[p for ctx in browser.contexts for p in ctx.pages if browser_agent.safe_url(p.url)]
        if not pages:raise ValueError('Open an allowed site in the supervised browser first')
        focused=[]
        for candidate in pages:
            try:
                if await candidate.evaluate('document.hasFocus()'):focused.append(candidate)
            except Exception:pass
        if not focused:raise ValueError('Focus the intended supervised browser tab before recording')
        page=focused[-1];start_url=browser_agent.public_url(page.url);id=uuid.uuid4().hex
        with db.connect() as c:c.execute('INSERT INTO demo_recordings VALUES(?,?,?,?,?,?,?,?,?)',(id,secret_vault.redact_vault_secrets(title),start_url,'[]','','','recording',time.time(),None))
        sessions[id]=(pw,page)
        async def binding(source,event):
            if tools.stopped or id not in sessions or source['frame']!=page.main_frame or not browser_agent.safe_url(page.url):return
            try:
                step=await asyncio.to_thread(append,id,event);await broadcast({'type':'teach_step','recording_id':id,'step':step})
            except (ValueError,PermissionError):pass
        await page.expose_binding('__assistantTeachRecord',binding)
        await page.add_init_script(RECORD_JS);await page.evaluate(RECORD_JS)
        def navigated(frame):
            if frame!=page.main_frame or id not in sessions or tools.stopped:return
            async def save():
                try:
                    step=await asyncio.to_thread(append,id,{'kind':'navigate','url':frame.url});await broadcast({'type':'teach_step','recording_id':id,'step':step})
                except (ValueError,PermissionError):pass
            asyncio.create_task(save())
        page.on('framenavigated',navigated)
        return get(id)
    except BaseException:
        if 'id' in locals() and id in sessions:
            sessions.pop(id,None)
            with db.connect() as c:c.execute("UPDATE demo_recordings SET status='stopped',finished_at=? WHERE id=?",(time.time(),id))
        await pw.stop();raise

def update_steps(id,steps):
    if tools.stopped:raise PermissionError('Emergency stop active')
    r=get(id)
    if r['status'] not in ('stopped','compiled'):raise ValueError('Stop recording before editing')
    if not isinstance(steps,list) or len(steps)>100:raise ValueError('Invalid steps')
    clean=[]
    for s in steps:
        value=s.get('value') if isinstance(s,dict) else None
        x=sanitize_event(s)
        if x['kind'] in ('input','select') and isinstance(value,str) and value.startswith('vault://'):
            if value!='vault://<choose_handle>' and not secret_vault.HANDLE.fullmatch(value[8:]):raise ValueError('Only opaque vault handles are allowed')
            x['value']=value
        clean.append(x)
    with db.connect() as c:c.execute('UPDATE demo_recordings SET steps_json=? WHERE id=?',(json.dumps(clean,ensure_ascii=False),id))
    return get(id)

async def stop(id):
    pair=sessions.pop(id,None)
    if pair:
        pw,page=pair
        try:await page.evaluate('window.__assistantTeachInstalled=false')
        except Exception:pass
        await pw.stop()
    r=get(id)
    if r['status']=='recording':
        with db.connect() as c:c.execute("UPDATE demo_recordings SET status='stopped',finished_at=? WHERE id=?",(time.time(),id))
    return get(id)

async def shutdown():
    for id in list(sessions):await stop(id)

def compile_routine(id):
    if tools.stopped:raise PermissionError('Emergency stop active')
    r=get(id)
    if r['status'] not in ('stopped','compiled'):raise ValueError('Stop recording first')
    if not r['steps']:raise ValueError('Recording is empty')
    if r['compiled_routine_id']:return routines.get(r['compiled_routine_id'])
    routine=routines.save({'name':'Demo: '+r['title'][:90],'description':'Manual reviewed demo; browser steps use the durable task queue.','trigger_type':'manual','trigger_config':{},'steps':[{'type':'demo_queue','params':{'recording_id':id}}],'enabled':False})
    with db.connect() as c:c.execute("UPDATE demo_recordings SET status='compiled',compiled_routine_id=? WHERE id=?",(routine['id'],id))
    return routine

def enqueue(id):
    r=get(id)
    if r['status']!='compiled':raise ValueError('Compile the recording first')
    return task_queue.enqueue('demo_replay',id,'Demo: '+r['title'],payload={'recording':{'start_url':r['start_url'],'steps':r['steps']}},key='demo_replay:'+uuid.uuid4().hex)

async def replay(job):
    r=job['checkpoint'].get('recording')
    if not isinstance(r,dict) or not isinstance(r.get('steps'),list):raise ValueError('Replay snapshot missing')
    pw=await async_playwright().start();page=None
    try:
        browser=await pw.chromium.connect_over_cdp(browser_agent.cdp_url())
        if not browser.contexts:raise ValueError('Supervised browser unavailable')
        page=await browser.contexts[0].new_page()
        async def guard(route):
            # A replay cannot navigate to an unapproved host.
            if route.request.is_navigation_request() and not browser_agent.safe_url(route.request.url):await route.abort()
            else:await route.continue_()
        await page.route('**/*',guard)
        async def navigate(url):
            async def act():
                if tools.stopped or not browser_agent.safe_url(url):raise PermissionError('Navigation blocked')
                await page.goto(url,wait_until='domcontentloaded',timeout=20000);return {'ok':True}
            return await tools.approve_async('teach_navigate',{'url':browser_agent.public_url(url)},task_queue.broadcast_fn,act)
        previous=any(x.get('step_key')=='open' and x.get('status')=='completed' for x in job.get('checkpoints',[]))
        if previous:
            # Reconnecting a browser is itself a new effect and requires fresh approval.
            await task_queue.step(job,'reopen-'+uuid.uuid4().hex,1000,'side_effect',lambda:navigate(r['start_url']))
        else:await task_queue.step(job,'open',0,'side_effect',lambda:navigate(r['start_url']))
        for n,step in enumerate(r['steps']):
            if step['kind']=='note':continue
            async def action(step=step):
                if step['kind']=='navigate':return await navigate(step['url'])
                if not browser_agent.safe_url(page.url):raise PermissionError('Current browser host not authorized')
                if await browser_agent.blocker(page):raise PermissionError('Authentication or verification pages require manual handling')
                expected_url=page.url
                async def act():
                    if page.url!=expected_url or tools.stopped or not browser_agent.safe_url(page.url) or await browser_agent.blocker(page):raise PermissionError('Page changed or requires manual verification')
                    element=page.locator(step['selector'])
                    if await element.count()!=1:raise ValueError('Recorded selector is ambiguous')
                    if step['kind']=='click':await element.click(timeout=5000)
                    else:
                        reference=step['value']
                        if reference=='vault://<choose_handle>':raise ValueError('Choose a vault handle before replay')
                        value=await asyncio.to_thread(secret_vault.resolve,reference,page.url)
                        if step['kind']=='select':await element.select_option(value,timeout=5000)
                        else:await element.fill(value,timeout=5000)
                        del value
                    return {'ok':True}
                return await tools.approve_async('vault_fill_submit' if step['kind'] in ('input','select') else 'teach_click',{'url':browser_agent.public_url(page.url),'selector':step['selector'],'label':step['label'],'handle':step.get('value','')},task_queue.broadcast_fn,act)
            await task_queue.step(job,'demo-'+str(n),n+1,'side_effect',action)
    finally:
        if page:
            try:await page.close()
            except Exception:pass
        await pw.stop()
