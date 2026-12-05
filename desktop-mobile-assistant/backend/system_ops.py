"""Backups, audit and capability checks. Never include credentials in results."""
import asyncio
import json
import os
import re
import shutil
import sqlite3
import threading
import time
import uuid
from datetime import date
from contextlib import closing
from pathlib import Path
import httpx
from . import config, db, tools, tts_engine, creative_studio, browser_agent, telegram_bot

backup_lock=threading.RLock()

def audit(actor,action,target,status,details=None):
    # Callers supply only non-secret, bounded metadata; never accept request bodies.
    from . import secret_vault
    actor,action,target,status=map(secret_vault.redact_vault_secrets,(str(actor),str(action),str(target),str(status)))
    data=json.dumps(secret_vault.scrub(details or {}),ensure_ascii=False)[:2000]
    with db.connect() as c:c.execute('INSERT INTO audit_log(actor,action,target,status,details_json,created_at) VALUES(?,?,?,?,?,?)',(str(actor)[:80],str(action)[:100],str(target)[:200],str(status)[:40],data,time.time()))

def audit_list(query='',limit=200):
    if len(query)>200:raise ValueError('Query too long')
    with db.connect() as c:return [dict(r) for r in c.execute("SELECT * FROM audit_log WHERE ?='' OR instr(lower(action || target || actor || status),lower(?))>0 ORDER BY id DESC LIMIT ?", (query,query,max(1,min(limit,1000))))]

def backup():
    if tools.stopped:raise PermissionError('Emergency stop active')
    with backup_lock:
        folder=tools.safe_path('backups');folder.mkdir(parents=True,exist_ok=True)
        name='assistant_'+time.strftime('%Y%m%d_%H%M%S')+'_'+uuid.uuid4().hex[:8]+'.db'
        dest=tools.safe_path('backups/'+name);temp=tools.safe_path('backups/.'+name+'.tmp')
        try:
            # sqlite online backup takes a consistent snapshot including committed WAL pages.
            with closing(sqlite3.connect(config.DB_PATH,timeout=10)) as src,closing(sqlite3.connect(temp)) as dst:
                src.backup(dst,pages=256,sleep=.05)
                check=dst.execute('PRAGMA integrity_check').fetchone()[0]
                if check!='ok':raise ValueError('Backup integrity check failed')
            if tools.stopped:raise PermissionError('Emergency stop active')
            os.replace(temp,dest)
            files=list_backups()
            for old in files[config.BACKUP_KEEP_COUNT:]:tools.safe_path('backups/'+old['filename']).unlink(missing_ok=True)
            audit('system','backup','database','completed',{'filename':name})
            return {'filename':name,'size':dest.stat().st_size,'integrity':'ok'}
        finally:temp.unlink(missing_ok=True)

def list_backups():
    folder=tools.safe_path('backups')
    if not folder.is_dir():return []
    result=[]
    for p in folder.iterdir():
        if re.fullmatch(r'assistant_\d{8}_\d{6}_[0-9a-f]{8}\.db',p.name) and not p.is_symlink() and p.is_file():result.append({'filename':p.name,'size':p.stat().st_size,'modified':p.stat().st_mtime})
    return sorted(result,key=lambda x:(x['modified'],x['filename']),reverse=True)

def backup_path(name):
    if not re.fullmatch(r'assistant_\d{8}_\d{6}_[0-9a-f]{8}\.db',name):raise ValueError('Invalid backup filename')
    p=tools.safe_path('backups/'+name)
    if p.parent!=tools.safe_path('backups') or not p.is_file():raise ValueError('Backup not found')
    return p

def db_check():
    with db.connect() as c:return c.execute('PRAGMA integrity_check').fetchone()[0]=='ok'

def quota():
    with db.connect() as c:return c.execute('SELECT COALESCE(SUM(attempts),0) FROM cloud_daily WHERE day=?',(date.today().isoformat(),)).fetchone()[0]

async def probe(url):
    try:
        async with httpx.AsyncClient(timeout=1.5,follow_redirects=False,trust_env=False) as c:
            r=await c.get(url);return r.status_code==200
    except (httpx.HTTPError,ValueError):return False

async def doctor():
    async def check_db():
        try:return await asyncio.to_thread(db_check)
        except Exception:return False
    async def comfy():
        try:return await creative_studio.capabilities()
        except Exception:return {'comfyui_reachable':False}
    async def cdp():
        try:return await probe(browser_agent.cdp_url()+'/json/version')
        except ValueError:return False
    ok,ollama,comfy_status,cdp_ok=await asyncio.gather(check_db(),probe(config.OLLAMA_URL+'/api/tags'),comfy(),cdp())
    try:free=await asyncio.to_thread(lambda:shutil.disk_usage(config.WORKSPACE).free)
    except OSError:free=0
    try:used=await asyncio.to_thread(quota)
    except Exception:used=0
    tts=tts_engine.status()
    def card(state,hint,**extra):return {'state':state,'hint':hint,**extra}
    from . import mcp_hub, task_queue
    mcp=await asyncio.to_thread(mcp_hub.status)
    queue=await asyncio.to_thread(task_queue.health)
    return {'queue':card('yellow' if queue['needs_review'] or queue['orphaned'] or queue['stop_latched'] else 'green','Queue health',**queue),'mcp':card('green' if mcp['enabled'] and mcp['sdk_available'] and any(v=='connected' for v in mcp_hub.server_state.values()) else 'yellow',mcp['hint'],server_count=mcp['server_count'],tool_count=mcp['tool_count']),'sqlite':card('green' if ok else 'red','Integrity check passed' if ok else 'Check database and restore a verified backup'),
            'ollama':card('green' if ollama else 'yellow','Local Ollama reachable' if ollama else 'Start Ollama on the configured loopback URL'),
            'kokoro':card('green' if tts['tts_ready'] else 'yellow',tts['hint']),
            'ffmpeg':card('green' if shutil.which(config.FFMPEG_BIN) else 'yellow','FFmpeg ready' if shutil.which(config.FFMPEG_BIN) else 'Install FFmpeg and set FFMPEG_BIN'),
            'comfyui':card('green' if comfy_status.get('comfyui_reachable') else 'yellow','Connected' if comfy_status.get('comfyui_reachable') else 'Optional ComfyUI disabled or offline'),
            'browser_cdp':card('green' if cdp_ok else 'yellow','Local browser CDP reachable' if cdp_ok else 'Launch the configured assistant browser'),
            'telegram':card('green' if telegram_bot.configured() else 'yellow','Configured' if telegram_bot.configured() else 'Optional Telegram bot not configured'),
            'router_quota':card('green' if used<config.AUTO_CLOUD_DAILY_CAP else 'yellow','Auto-router cloud attempts today',used=used,cap=config.AUTO_CLOUD_DAILY_CAP,privacy_mode=config.PRIVACY_MODE),
            'disk':card('green' if free>1024**3 else 'yellow','Free workspace storage',free_bytes=free)}

async def backup_scheduler():
    while True:
        try:
            day=date.today().isoformat()
            if config.AUTO_BACKUP_ENABLED and not tools.stopped and await asyncio.to_thread(db.bot_get,'last_auto_backup','')!=day:
                await asyncio.to_thread(backup);await asyncio.to_thread(db.bot_set,'last_auto_backup',day)
        except Exception:pass
        await asyncio.sleep(60)
