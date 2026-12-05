import asyncio
from contextvars import ContextVar
import io
import json
import sys
from datetime import datetime
import os
import subprocess
import time
import uuid
import webbrowser
from pathlib import Path
from urllib.parse import urlparse
import psutil
from . import config, db

# Approval state is in-memory and scoped to this server process.
skill_allowed = ContextVar("skill_allowed", default=None)
web_search_allowed = ContextVar("web_search_allowed", default=False)
finance_context = ContextVar("finance_context", default=None)
pending = {}
pending_details = {}
control_enabled = False
stopped = False

def safe_path(path):
    root = config.WORKSPACE.resolve()
    # On Windows, both separators are path separators and must stay inside the workspace.
    text = str(path).replace('\\', '/') if os.name == 'nt' else str(path)
    result = (root / text).resolve()
    profile = config.BROWSER_PROFILE_DIR.resolve()
    if result == profile or profile in result.parents: raise ValueError('Browser profile is private')
    if result != root and root not in result.parents:
        raise ValueError('Path is outside workspace')
    return result

def relative_posix(path):
    """Workspace-relative artifact paths always use URL-safe forward slashes."""
    return path.resolve().relative_to(config.WORKSPACE.resolve()).as_posix()

def init_shortcuts():
    if not config.SHORTCUTS.exists():
        config.SHORTCUTS.write_text(json.dumps({'Example website':'https://example.com'}, indent=2), encoding='utf-8')

def validate_shortcut(target):
    if not isinstance(target,str) or not target or len(target)>2000 or any(c in target for c in ('\x00','\n','\r')):
        raise ValueError('Invalid shortcut target')
    if target.startswith('https://'):
        p=urlparse(target)
        if not p.hostname or p.username or p.password: raise ValueError('Invalid HTTPS URL')
        return target
    p=Path(target)
    suffix=p.suffix.lower()
    if suffix=='.py':
        resolved=safe_path(target)
        scripts=safe_path('scripts')
        if scripts not in resolved.parents or not resolved.is_file(): raise ValueError('Python scripts must exist inside workspace/scripts')
        return str(resolved)
    if suffix not in ('.exe','.lnk') or not p.is_absolute() or str(p).startswith(('\\\\','//')):
        raise ValueError('Shortcut must be an absolute exe/lnk, HTTPS URL, or workspace script')
    if not p.is_file(): raise ValueError('Shortcut target does not exist')
    return str(p.resolve())

def apps():
    result=dict(config.APPS)
    try:
        data=json.loads(config.SHORTCUTS.read_text(encoding='utf-8'))
        if not isinstance(data,dict): return result
        for name,target in list(data.items())[:100]:
            if not isinstance(name,str) or not name.strip() or len(name)>80 or name in result: continue
            try: result[name]=validate_shortcut(target)
            except (ValueError,OSError): continue
    except (OSError,ValueError): pass
    return result

def local_tool(name, args):
    if not isinstance(args,dict): raise ValueError('Tool arguments must be an object')
    if name=='get_personal_cashflow_summary':
        ctx=finance_context.get()
        from . import life_os
        if not ctx or not ctx.get('allow_finance') or not life_os.private_thread(ctx.get('thread_id')):raise PermissionError('Personal finance requires an explicitly enabled local-only conversation')
        if set(args)-{'month'}:raise ValueError('Invalid arguments')
        return life_os.summary(args.get('month') or None)
    if name=='get_calendar_conflicts':
        if set(args)-{'days_ahead'}:raise ValueError('Invalid arguments')
        from . import ambient_calendar
        return ambient_calendar.conflict_range(args.get('days_ahead',14))
    if name=='get_workout_streak':
        if args:raise ValueError('Unexpected arguments')
        from . import life_os
        return life_os.workout_stats()
    if name in ('search_saved_reels','get_reel_digest','list_saved_ai_tools','list_movie_watchlist','list_workout_plans'):
        from . import reel_vault
        if name=='search_saved_reels':
            if set(args)-{'query','category'} or not isinstance(args.get('query'),str):raise ValueError('Invalid search')
            return [{k:r[k] for k in ('id','url','title','category','status','summary','creator_handle','collection_name')} for r in reel_vault.search(args['query'],args.get('category') or '',limit=20)]
        if name=='get_reel_digest':
            if set(args)!={'reel_id'} or not isinstance(args['reel_id'],str):raise ValueError('Invalid reel ID')
            return reel_vault.get(args['reel_id'])
        if name=='list_saved_ai_tools':
            if set(args)-{'query'}:raise ValueError('Invalid query')
            return reel_vault.catalog(args.get('query') or '')[:25]
        if name=='list_movie_watchlist':
            if set(args)-{'status'}:raise ValueError('Invalid status')
            return [{k:r[k] for k in ('id','url','title','summary','watchlist_status','structured')} for r in reel_vault.watchlist(args.get('status') or 'to_watch')[:20]]
        if args:raise ValueError('Unexpected arguments')
        return [{k:r[k] for k in ('id','name','goal','days_per_week','source_reel_ids')} for r in reel_vault.plans()[:20]]
    if name=='list_routines':
        if args: raise ValueError('Unexpected arguments')
        from . import routines
        return routines.list_routines()
    if name=='search_memory_vault':
        if set(args)!={'query'} or not isinstance(args['query'],str): raise ValueError('Invalid query')
        from . import memory_vault
        return memory_vault.list_items(args['query'],25,True)
    if name in ('get_business_summary','list_pending_orders','list_low_stock_items','list_supplier_dues'):
        if args: raise ValueError('Unexpected arguments')
        from . import business_ops
        if name=='get_business_summary': return business_ops.summary()
        if name=='list_pending_orders': return [x for x in business_ops.list_records('orders') if x['status'] not in ('draft','delivered','cancelled')][:100]
        if name=='list_low_stock_items': return business_ops.summary()['low_stock_items'][:100]
        return [x for x in business_ops.list_records('supplier-dues') if x['status']!='paid'][:100]
    if name=='search_knowledge':
        if set(args)!={'query'}: raise ValueError('A query is required')
        from . import knowledge
        return knowledge.search(args['query'])
    if name=='web_search':
        if not web_search_allowed.get(): raise ValueError('Web search not authorized for this turn')
        if set(args)!={'query'}: raise ValueError('A query is required')
        from . import web_search
        return web_search.search(args['query'])
    if name=='get_current_time':
        if args: raise ValueError('Unexpected arguments')
        now=datetime.now().astimezone(); return {'datetime':now.isoformat(), 'timezone':str(now.tzinfo)}
    if name=='get_pc_status':
        if args: raise ValueError('Unexpected arguments')
        battery=psutil.sensors_battery(); disk=psutil.disk_usage(str(config.WORKSPACE))
        return {'cpu_percent':psutil.cpu_percent(interval=0.1),'ram_percent':psutil.virtual_memory().percent,'disk_free_bytes':disk.free,'battery_percent':battery.percent if battery else None,'battery_plugged':battery.power_plugged if battery else None}
    if name=='list_workspace_files':
        if set(args)-{'subdir'} or not isinstance(args.get('subdir',''),str): raise ValueError('Invalid directory')
        path=safe_path(args.get('subdir',''))
        if not path.is_dir(): raise ValueError('Not a directory')
        return [{'name':p.name,'directory':p.is_dir()} for p in sorted(path.iterdir()) if not p.is_symlink()][:200]
    if name=='read_workspace_file':
        if set(args)!={'path'} or not isinstance(args['path'],str): raise ValueError('Invalid path')
        path=safe_path(args['path'])
        private=safe_path('uploads/personal');backups=safe_path('backups')
        if path==config.DB_PATH.resolve() or (path.suffix.lower() in ('.db','.sqlite','.sqlite3') or path.name.lower().endswith(('.db-wal','.db-shm','.sqlite-wal','.sqlite-shm','.sqlite3-wal','.sqlite3-shm')))  or private in path.parents or backups in path.parents:raise ValueError('Private databases and personal uploads cannot be read by chat tools')
        if not path.is_file(): raise ValueError('Not a file')
        with path.open('rb') as f: data=f.read(8193)
        return {'text':data[:8192].decode('utf-8',errors='replace'),'truncated':len(data)>8192}
    if name=='search_memories':
        if set(args)-{'query'} or not isinstance(args.get('query',''),str) or len(args.get('query',''))>200: raise ValueError('Invalid query')
        return db.list_memories(args.get('query',''))[:25]
    if name=='create_reminder':
        title=args.get('title'); minutes=args.get('minutes_from_now')
        if set(args)!={'title','minutes_from_now'} or not isinstance(title,str) or not title.strip() or len(title)>200 or type(minutes) not in (int,float) or not 1<=minutes<=525600:
            raise ValueError('Invalid reminder title or minutes (1 to 525600)')
        return db.add_reminder(title.strip(),time.time()+minutes*60)
    raise ValueError('Unknown tool')

def status():
    battery = psutil.sensors_battery()
    title = None
    if os.name == 'nt':
        try:
            import ctypes
            hwnd = ctypes.windll.user32.GetForegroundWindow()
            buf = ctypes.create_unicode_buffer(512)
            ctypes.windll.user32.GetWindowTextW(hwnd, buf, 512)
            title = buf.value
        except Exception:
            pass
    return {'cpu_percent': psutil.cpu_percent(interval=0.1), 'memory_percent': psutil.virtual_memory().percent, 'battery_percent': battery.percent if battery else None, 'active_window': title}

def screenshot():
    import mss
    import mss.tools
    with mss.mss() as sct:
        img = sct.grab(sct.monitors[1])
        return mss.tools.to_png(img.rgb, img.size)

def validate_action(kind, params):
    if not isinstance(params, dict):
        raise ValueError('Parameters must be an object')
    if kind == 'command':
        if set(params) != {'name'} or params['name'] not in config.COMMANDS: raise ValueError('Command not whitelisted')
    elif kind == 'app':
        if set(params) != {'name'} or params['name'] not in apps(): raise ValueError('App not whitelisted')
    elif kind == 'launch_assistant_browser':
        if params: raise ValueError('Browser launch takes no parameters')
        from .browser_agent import validate_launch
        validate_launch()
    elif kind == 'url':
        if set(params) != {'url'}: raise ValueError('Invalid URL parameters')
        p = urlparse(params['url'])
        if p.scheme != 'https' or not p.hostname or p.username or p.password: raise ValueError('Only HTTPS URLs without credentials are allowed')
    elif kind == 'gui':
        if not config.ALLOW_DESKTOP or not control_enabled: raise ValueError('Desktop control disabled')
        op = params.get('op')
        if op == 'click':
            if set(params) != {'op','x','y'} or any(type(params[k]) is not int or not 0 <= params[k] <= 20000 for k in ('x','y')): raise ValueError('Invalid click')
        elif op == 'type':
            if set(params) != {'op','text'} or not isinstance(params['text'], str) or len(params['text']) > 500: raise ValueError('Invalid text')
        elif op == 'hotkey':
            if set(params) != {'op','keys'} or params['keys'] not in (['enter'], ['tab'], ['esc'], ['ctrl','c'], ['ctrl','v'], ['ctrl','a']): raise ValueError('Hotkey not allowed')
        elif op == 'move':
            if set(params) != {'op','x','y'} or any(type(params[k]) is not int or not 0 <= params[k] <= 20000 for k in ('x','y')): raise ValueError('Invalid move')
        else: raise ValueError('Unsupported GUI action')
    else: raise ValueError('Unknown action')

async def audit_approval(kind, action_id, future):
    # Record the decision, never the potentially sensitive action parameters.
    from . import system_ops
    status='cancelled'
    if future.done() and not future.cancelled():
        try: status='approved' if future.result() else 'rejected'
        except Exception: pass
    try: await asyncio.to_thread(system_ops.audit,'user','approval',kind,status,{'id':action_id})
    except Exception: pass

async def request_approval(kind, params, broadcast):
    global stopped
    if stopped: raise ValueError('Emergency stop active; reset it first')
    validate_action(kind, params)
    from . import secret_vault
    secret_vault.enforce(kind)
    action_id = uuid.uuid4().hex
    future = asyncio.get_running_loop().create_future()
    pending[action_id] = future
    if kind == 'gui' and params['op'] in ('click', 'move'):
        try:
            import pyautogui
            width, height = pyautogui.size()
            params = {**params, 'x': min(params['x'], width - 1), 'y': min(params['y'], height - 1)}
        except Exception as e:
            pending.pop(action_id, None)
            raise ValueError('Unable to determine primary screen bounds') from e
    detail = {'id': action_id, 'kind': kind, 'params': secret_vault.scrub(params), 'expires_in': 60}
    if kind == 'command': detail['exact_argv'] = config.COMMANDS[params['name']]
    target = apps()[params['name']] if kind == 'app' else None
    if kind == 'app': detail['target'] = target
    if kind == 'launch_assistant_browser':
        detail['target'] = config.BROWSER_EXE_PATH
        detail['profile'] = str(config.BROWSER_PROFILE_DIR)
        detail['cdp'] = config.BROWSER_CDP_URL
    detail['deadline'] = time.time() + 60
    pending_details[action_id] = detail
    try:
        await broadcast({'type': 'approval_request', **detail})
        try: approved = await asyncio.wait_for(future, 60)
        except asyncio.TimeoutError: approved = False
        if not approved or stopped: return {'ok': False, 'reason': 'Rejected, timed out, or stopped'}
        # Recheck after approval, including trust policy and desktop toggle.
        secret_vault.enforce(kind)
        validate_action(kind, params)
        if kind == 'app' and apps().get(params['name']) != target:
            return {'ok':False, 'reason':'Shortcut changed after approval; request it again'}
        try:
            result = await asyncio.to_thread(execute, kind, params, target) if kind == 'app' else await asyncio.to_thread(execute, kind, params)
        except subprocess.TimeoutExpired:
            return {'ok': False, 'reason': 'Command timed out after 20 seconds'}
        except Exception as e:
            return {'ok': False, 'reason': f'Action failed: {type(e).__name__}'}
        return {'ok': True, 'result': result}
    finally:
        pending.pop(action_id, None)
        pending_details.pop(action_id, None)
        try: await audit_approval(kind,action_id,future)
        finally: await broadcast({'type': 'approval_closed', 'id': action_id})

def execute(kind, params, approved_target=None):
    if kind == 'command':
        result = subprocess.run(config.COMMANDS[params['name']], capture_output=True, text=True, timeout=20, shell=False, errors='replace')
        return {'returncode': result.returncode, 'stdout': result.stdout[:20000], 'stderr': result.stderr[:4000]}
    if kind == 'app':
        target = approved_target or apps()[params['name']]
        if target.startswith('https://'): webbrowser.open(target)
        elif target.lower().endswith('.py'): subprocess.Popen([sys.executable, target], shell=False, cwd=str(config.WORKSPACE))
        elif target.lower().endswith('.lnk'): subprocess.Popen(['explorer.exe', target], shell=False)
        else: subprocess.Popen([target], shell=False)
    elif kind == 'launch_assistant_browser':
        from .browser_agent import launch
        launch()
    elif kind == 'url': webbrowser.open(params['url'])
    elif kind == 'gui':
        import pyautogui
        pyautogui.FAILSAFE = True
        op = params['op']
        if op == 'click': pyautogui.click(params['x'], params['y'])
        elif op == 'move': pyautogui.moveTo(params['x'], params['y'])
        elif op == 'type': pyautogui.write(params['text'], interval=0.01)
        elif op == 'hotkey': pyautogui.hotkey(*params['keys'])
    return 'Action completed'

def stop():
    global stopped, control_enabled
    stopped = True
    control_enabled = False
    for f in list(pending.values()):
        if not f.done(): f.set_result(False)


async def approve_mutation(kind, params, broadcast, operation):
    """Single-use action approval bound to server-held parameters and callable."""
    if stopped: raise PermissionError('Emergency stop active')
    from . import secret_vault
    secret_vault.enforce(kind)
    if await asyncio.to_thread(secret_vault.consume_auto,kind):
        if stopped:raise PermissionError('Emergency stop active')
        secret_vault.enforce(kind)
        return await asyncio.to_thread(operation)
    action_id=uuid.uuid4().hex;future=asyncio.get_running_loop().create_future()
    pending[action_id]=future
    detail={'id':action_id,'kind':kind,'params':secret_vault.scrub(params),'expires_in':60,'deadline':time.time()+60}
    pending_details[action_id]=detail
    try:
        await broadcast({'type':'approval_request',**detail})
        try: approved=await asyncio.wait_for(future,60)
        except asyncio.TimeoutError: approved=False
        if not approved or stopped: raise PermissionError('Rejected, timed out, or emergency stop active')
        secret_vault.enforce(kind)
        return await asyncio.to_thread(operation)
    finally:
        pending.pop(action_id,None);pending_details.pop(action_id,None)
        try: await audit_approval(kind,action_id,future)
        finally: await broadcast({'type':'approval_closed','id':action_id})

async def approve_async(kind, params, broadcast, operation):
    if stopped: raise PermissionError('Emergency stop active')
    from . import secret_vault
    secret_vault.enforce(kind)
    action_id=uuid.uuid4().hex;future=asyncio.get_running_loop().create_future()
    pending[action_id]=future
    detail={'id':action_id,'kind':kind,'params':secret_vault.scrub(params),'expires_in':60,'deadline':time.time()+60}
    pending_details[action_id]=detail
    try:
        await broadcast({'type':'approval_request',**detail})
        try: approved=await asyncio.wait_for(future,60)
        except asyncio.TimeoutError: approved=False
        if not approved or stopped: raise PermissionError('Rejected, timed out, or emergency stop active')
        secret_vault.enforce(kind)
        return await operation()
    finally:
        pending.pop(action_id,None);pending_details.pop(action_id,None)
        try: await audit_approval(kind,action_id,future)
        finally: await broadcast({'type':'approval_closed','id':action_id})
