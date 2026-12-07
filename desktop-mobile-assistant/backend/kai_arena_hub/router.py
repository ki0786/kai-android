"""Arena Hub FastAPI router: jobs, previews, recovery, cancel-all."""
from __future__ import annotations

import asyncio
import base64
import json
import mimetypes
import os
import re
import secrets
import sqlite3
import time
import uuid
from contextlib import contextmanager
from pathlib import Path

from dotenv import load_dotenv
from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import FileResponse, HTMLResponse
from fastapi.staticfiles import StaticFiles

from . import arena_cdp, direct_fallback, executor, packager, researcher
from .arena_selectors import SELECTORS, URLS

load_dotenv()

STATIC_DIR = Path(__file__).resolve().parent / 'static'
arena_hub_router = APIRouter()
tasks: dict[str, asyncio.Task] = {}
resume_events: dict[str, asyncio.Event] = {}
_recover_started = False

# Android ArenaModality.App sends "app"; internal execution uses "agent".
_MODE_ALIASES = {
    'auto': 'auto',
    'agent': 'agent',
    'app': 'agent',
    'game': 'agent',
    'playable': 'agent',
    'website': 'agent',
    'web': 'agent',
    'video': 'video',
    'clip': 'video',
    'image': 'image',
    'img': 'image',
    'photo': 'image',
    'picture': 'image',
    'text': 'text',
    'copy': 'text',
}


def root() -> Path:
    override = os.getenv('ARENA_DATA_DIR', '').strip()
    if override:
        p = Path(override).resolve()
    else:
        try:
            from backend import config

            p = Path(config.WORKSPACE).resolve()
        except Exception:
            p = Path('workspace').resolve()
    (p / 'arena_jobs').mkdir(parents=True, exist_ok=True)
    return p


@contextmanager
def db():
    """Open jobs SQLite and always close (Windows tempdirs need the file unlocked)."""
    con = sqlite3.connect(root() / 'arena_jobs.db', timeout=30)
    try:
        con.execute('CREATE TABLE IF NOT EXISTS jobs (id TEXT PRIMARY KEY, data TEXT NOT NULL)')
        yield con
        con.commit()
    finally:
        con.close()


def normalize_mode(raw) -> str | None:
    key = str(raw or 'auto').strip().lower()
    return _MODE_ALIASES.get(key)


def folder(j: dict) -> Path:
    return root() / 'arena_jobs' / f"{j['id']}_{j['slug']}"


def store(j: dict) -> None:
    j['updated_at'] = time.time()
    with db() as c:
        c.execute('INSERT OR REPLACE INTO jobs VALUES (?,?)', (j['id'], json.dumps(j)))
    packager.save_manifest(folder(j), j)


def _public_base() -> str:
    """Absolute links for API clients / Telegram. Prefer PUBLIC_BASE_URL always."""
    base = (_preview_base() or '').rstrip('/')
    if base:
        return base
    return 'https://kaif.tail1a52c8.ts.net'


def enrich_job(j: dict) -> dict:
    """Copy job + Android-friendly absolute artifact URLs (does not mutate SQLite).

    Keep `preview_url` path-absolute (`/arena-previews/...`) so local tests and
    same-origin clients work; expose `playable_url` as an https absolute URL for
    the phone (ArenaHubClient.firstUrl only accepts http/https).

    Never put Bearer-only md/json download links in download_url/zip_url — phone
    browsers open those without a token and get Authentication required.
    """
    out = dict(j)
    jid = out.get('id') or out.get('job_id') or ''
    base = _public_base().rstrip('/')
    mode = out.get('mode') or out.get('detected_mode') or 'auto'
    out['modality'] = 'app' if mode == 'agent' else mode
    out.setdefault('stage', out.get('status') or 'queued')
    files = list(out.get('files') or [])
    viewable = any(
        str(name).lower().endswith(('.md', '.png', '.jpg', '.jpeg', '.webp', '.mp4', '.zip', '.html'))
        for name in files
    )
    if out.get('status') == 'completed' and (out.get('preview_dir') or viewable):
        rel = f'/arena-previews/{jid}/'
        out['preview_url'] = rel
        out['playable_url'] = base + rel
    elif out.get('preview_url') and str(out['preview_url']).startswith('/'):
        out['playable_url'] = base + out['preview_url']
    out['zip_url'] = None
    out['video_url'] = None
    out['image_url'] = None
    out['image_urls'] = []
    out['text_url'] = None
    out['response_url'] = None
    out['download_url'] = None
    for name in files:
        lower = name.lower()
        url = f'{base}/api/arena-hub/jobs/{jid}/download/{name}'
        if lower.endswith('.zip'):
            out['zip_url'] = url
            out['download_url'] = url
            out['package_url'] = url
        elif lower.endswith('.mp4'):
            out['video_url'] = url
            out['mp4_url'] = url
        elif lower.endswith(('.png', '.jpg', '.jpeg', '.webp')):
            out['image_urls'].append(url)
            out['image_url'] = out['image_urls'][0]
        elif lower.endswith('.md'):
            out['text_url'] = out.get('text_url') or url
            out['response_url'] = out['text_url']
        # .json stays listed in files only — not a phone zip/download shortcut
    logs = out.get('logs') or []
    if logs:
        last = logs[-1]
        out.setdefault('message', last.get('message') or '')
        out.setdefault('status_text', last.get('message') or '')
    return out


def read(jid: str) -> dict:
    with db() as c:
        row = c.execute('SELECT data FROM jobs WHERE id=?', (jid,)).fetchone()
    if not row:
        raise HTTPException(404, 'Job not found')
    return json.loads(row[0])


def read_enriched(jid: str) -> dict:
    return enrich_job(read(jid))


def _decode_data_url_or_b64(raw: str) -> tuple[bytes, str]:
    text = (raw or '').strip()
    mime = 'image/png'
    if text.startswith('data:') and ',' in text:
        header, payload = text.split(',', 1)
        if ';base64' not in header:
            raise ValueError('Only base64 data URLs are accepted')
        mime = header[5:].split(';', 1)[0] or mime
        text = payload
    try:
        data = base64.b64decode(text, validate=False)
    except Exception as e:
        raise ValueError('Invalid base64 image') from e
    return data, mime


async def _save_json_refs(job: dict, refs) -> None:
    if not refs:
        return
    if not isinstance(refs, list):
        raise HTTPException(422, 'refs must be a list')
    if len(refs) > 8:
        raise HTTPException(422, 'At most eight images')
    d = folder(job)
    d.mkdir(parents=True, exist_ok=True)
    for n, item in enumerate(refs):
        if not isinstance(item, dict):
            raise HTTPException(422, 'Invalid reference image')
        b64 = item.get('data_base64') or item.get('content_base64') or item.get('data') or ''
        mime = str(item.get('mime') or item.get('content_type') or '').strip().lower()
        try:
            raw, guessed = _decode_data_url_or_b64(str(b64))
        except ValueError as e:
            raise HTTPException(422, str(e)) from e
        if not mime:
            mime = guessed
        if mime not in ('image/png', 'image/jpeg', 'image/jpg', 'image/webp'):
            raise HTTPException(422, 'Only PNG, JPEG and WebP uploads are accepted')
        if mime == 'image/jpg':
            mime = 'image/jpeg'
        if len(raw) > 10_000_000:
            raise HTTPException(413, 'Image too large')
        name = f'upload-{n}' + {'image/png': '.png', 'image/jpeg': '.jpg', 'image/webp': '.webp'}[mime]
        (d / name).write_bytes(raw)
        job['uploads'].append(name)


def _access_token() -> str:
    # Prefer KAI config token; fall back to env for standalone hub tests.
    try:
        from backend import config

        if config.TOKEN:
            return config.TOKEN
    except Exception:
        pass
    return os.getenv('ACCESS_TOKEN', '') or ''


def auth(request: Request):
    """Bearer ACCESS_TOKEN required whenever a token is configured (never bypass in prod)."""
    token = _access_token()
    # KAI requires ACCESS_TOKEN at startup; standalone tests set ACCESS_TOKEN in env.
    require = bool(token) or os.getenv('ARENA_REQUIRE_AUTH', '').strip() in ('1', 'true', 'yes')
    if not require:
        # Only the local mock test harness may run without a token.
        if os.getenv('ARENA_ALLOW_ANON', '').strip() in ('1', 'true', 'yes'):
            return
        raise HTTPException(401, 'Bearer token required', headers={'WWW-Authenticate': 'Bearer'})
    header = request.headers.get('authorization', '') or ''
    expected = 'Bearer ' + token
    # compare_digest requires equal-length strings; reject mismatches safely.
    if not token or len(header) != len(expected) or not secrets.compare_digest(header, expected):
        raise HTTPException(401, 'Bearer token required', headers={'WWW-Authenticate': 'Bearer'})


def _audit(action: str, job_id: str = '', detail: str = '') -> None:
    try:
        from backend import system_ops

        system_ops.audit('arena-hub', action, job_id or 'arena', detail[:500])
    except Exception:
        pass


def _preview_base() -> str:
    try:
        from backend import config

        return (config.PUBLIC_BASE_URL or '').rstrip('/')
    except Exception:
        return os.getenv('PUBLIC_BASE_URL', '').rstrip('/')


def _telegram_public_base() -> str:
    """Always prefer PUBLIC_BASE_URL (never request.base_url / localhost when set)."""
    base = (_preview_base() or '').rstrip('/')
    if base and '127.0.0.1' not in base and 'localhost' not in base.lower():
        return base
    # If PUBLIC_BASE_URL is missing or accidentally local, keep Tailscale default for phone links.
    configured = (os.getenv('PUBLIC_BASE_URL') or '').rstrip('/')
    if configured and '127.0.0.1' not in configured and 'localhost' not in configured.lower():
        return configured
    return 'https://kaif.tail1a52c8.ts.net'


async def _telegram_complete(j: dict) -> None:
    """Notify owner with full Tailscale preview URL, Open button, and media under 50MB."""
    try:
        from backend import config, telegram_bot, tools

        if telegram_bot.notifications_suppressed():
            return
        if not telegram_bot.configured() or tools.stopped:
            return
        if j.get('status') != 'completed':
            # Still notify failures with idea + error, no broken preview button.
            err = (j.get('error') or j.get('message') or '')[:300]
            await telegram_bot.send(
                f"Arena Hub {j.get('status')}: {j.get('idea', '')[:180]}\n"
                f"Job: {j.get('id')}\n{err}"
            )
            return

        base = _telegram_public_base()
        jid = str(j.get('id') or j.get('job_id') or '')
        # Always prefer public /arena-previews (HTML), never Bearer-only /api download as Open.
        preview = f'{base}/arena-previews/{jid}/' if (j.get('preview_dir') or j.get('files')) else ''
        mode = (j.get('mode') or '').lower()
        open_label = {
            'text': '▶ Open Text Preview',
            'image': '▶ Open Image Preview',
            'video': '▶ Open Video Preview',
            'agent': '▶ Open Live Preview',
        }.get(mode, '▶ Open Preview')
        # Optional authenticated artifact links for PC clients (phone uses public preview).
        file_links = []
        for name in j.get('files') or []:
            lower = str(name).lower()
            if lower.endswith(('.zip', '.mp4', '.png', '.jpg', '.jpeg', '.webp')):
                file_links.append(f'{base}/api/arena-hub/jobs/{jid}/download/{name}')

        lines = [
            f"Arena Hub completed: {j.get('idea', '')[:180]}",
            f"Mode: {j.get('mode')} · job: {jid}",
        ]
        if preview:
            lines.append('Preview (public, full URL):')
            lines.append(preview)
        if file_links:
            lines.append('Authenticated download (PC / app with token):')
            lines.extend(file_links[:4])

        markup = None
        if preview:
            markup = telegram_bot.url_buttons([[(open_label, preview)]])
        await telegram_bot.send('\n'.join(lines), markup)

        chat_id = config.TELEGRAM_CHAT_ID
        limit = 50 * 1024 * 1024
        for name in j.get('files') or []:
            path = folder(j) / name
            if not path.is_file():
                continue
            size = path.stat().st_size
            if size <= 0 or size > limit:
                continue
            lower = name.lower()
            with path.open('rb') as f:
                if lower.endswith(('.png', '.jpg', '.jpeg', '.webp')):
                    await telegram_bot.call(
                        'sendPhoto',
                        {'chat_id': chat_id, 'caption': f'Arena image · {jid}'},
                        files={'photo': (path.name, f, mimetypes.guess_type(name)[0] or 'image/png')},
                        timeout=60,
                    )
                elif lower.endswith('.mp4'):
                    await telegram_bot.call(
                        'sendVideo',
                        {'chat_id': chat_id, 'caption': f'Arena video · {jid}'},
                        files={'video': (path.name, f, 'video/mp4')},
                        timeout=120,
                    )
                elif lower.endswith('.zip') or j.get('mode') == 'agent':
                    await telegram_bot.call(
                        'sendDocument',
                        {'chat_id': chat_id, 'caption': f'Arena package · {jid}'},
                        files={'document': (path.name, f, 'application/zip')},
                        timeout=60,
                    )
                else:
                    await telegram_bot.call(
                        'sendDocument',
                        {'chat_id': chat_id, 'caption': f'Arena file · {jid}'},
                        files={'document': (path.name, f, mimetypes.guess_type(name)[0] or 'application/octet-stream')},
                        timeout=60,
                    )
            break
    except Exception:
        pass


async def update(jid, stage, message, status=None, extras=None):
    j = read(jid)
    if j['status'] == 'cancelled':
        raise asyncio.CancelledError()
    j['stage'] = stage
    if status:
        j['status'] = status
    if extras:
        j.update(extras)
    j['logs'].append({'stage': stage, 'message': message, 'time': time.time()})
    store(j)


async def run(jid: str):
    try:
        j = read(jid)
        await update(jid, 'researching', 'Researching and crafting prompt.', status='running')
        r = await asyncio.to_thread(researcher.research, j['idea'], j['requested_mode'])
        j = read(jid)
        j.update(r)
        j['mode'] = r['detected_mode']
        store(j)
        await update(jid, 'prompt_ready', 'Prompt ready.')
        j = read(jid)
        await update(jid, 'running_arena', 'Starting ' + j['execution_mode'] + '.')

        async def notify(stage, msg, status=None, extras=None):
            await update(jid, stage, msg, status, extras)

        async def wait_resume(seconds):
            event = resume_events.setdefault(jid, asyncio.Event())
            try:
                await asyncio.wait_for(event.wait(), seconds)
            except asyncio.TimeoutError:
                pass
            event.clear()

        try:
            files = await executor.execute(j, folder(j), notify, wait_resume)
        except arena_cdp.ArenaUnavailable as e:
            if not j['auto_fallback']:
                raise
            await update(jid, 'running_arena', f'Arena unavailable; direct fallback: {e}', status='running')
            files = await direct_fallback.execute(j, folder(j))
        await update(jid, 'packaging', 'Validating and packaging artifacts.', status='running')
        j = read(jid)
        j['files'] = files
        if j['mode'] == 'agent' and files:
            zip_name = next((f for f in files if str(f).lower().endswith('.zip')), files[0])
            packager.extract_zip(folder(j) / zip_name, folder(j) / 'preview')
            entry = packager.find_preview(folder(j) / 'preview')
            if entry:
                j['preview_dir'] = str(entry.relative_to(folder(j)))
                j['preview_url'] = f'/arena-previews/{jid}/'
        # Text / image / video (and agent without index): public HTML under /arena-previews/.
        preview_rel = packager.ensure_public_preview(folder(j), j)
        if preview_rel:
            j['preview_dir'] = preview_rel
            j['preview_url'] = f'/arena-previews/{jid}/'
        store(j)
        await update(jid, 'completed', 'Job completed.', status='completed')
        j = read(jid)
        await _telegram_complete(j)
        _audit('job_completed', jid, j.get('mode', ''))
    except asyncio.CancelledError:
        try:
            await update(jid, 'cancelled', 'Emergency stop requested.', status='cancelled')
        except (asyncio.CancelledError, HTTPException):
            pass
        raise
    except Exception as e:
        try:
            await update(jid, 'failed', str(e), status='failed', extras={'error': str(e)})
            j = read(jid)
            await _telegram_complete(j)
        except asyncio.CancelledError:
            pass
    finally:
        tasks.pop(jid, None)


def launch(jid: str) -> None:
    tasks[jid] = asyncio.create_task(run(jid))


def queue_job(
    idea: str,
    mode: str = 'auto',
    execution_mode: str = 'auto',
    auto_fallback: bool = True,
    uploads: list | None = None,
    simulate_captcha: bool = False,
) -> dict:
    """Create + launch a job without HTTP (kai_bridge NL / internal callers)."""
    idea = (idea or '').strip()
    if not idea or len(idea) > 10000:
        raise ValueError('Idea must be 1–10000 characters')
    mode = normalize_mode(mode)
    if mode is None:
        raise ValueError('Invalid mode')
    if execution_mode not in ('auto', 'arena_cdp', 'direct_api', 'mock'):
        raise ValueError('Invalid execution_mode')
    jid = uuid.uuid4().hex
    slug = re.sub(r'[^a-z0-9]+', '-', idea.lower()).strip('-')[:40].strip('-') or 'project'
    j = {
        'id': jid,
        'job_id': jid,
        'idea': idea,
        'slug': slug,
        'requested_mode': mode,
        'mode': mode,
        'modality': 'app' if mode == 'agent' else mode,
        'execution_mode': execution_mode,
        'auto_fallback': bool(auto_fallback),
        'status': 'queued',
        'stage': 'queued',
        'logs': [{'stage': 'queued', 'message': 'Job queued.', 'time': time.time()}],
        'files': [],
        'uploads': list(uploads or []),
        'preview_url': None,
        'error': None,
        'created_at': time.time(),
        'simulate_captcha': bool(simulate_captcha),
    }
    d = folder(j)
    d.mkdir(parents=True, exist_ok=True)
    store(j)
    launch(jid)
    _audit('job_queued', jid, mode)
    return enrich_job(j)


async def recover() -> None:
    """Restart interrupted jobs after process boot (call from app lifespan)."""
    global _recover_started
    if _recover_started:
        return
    _recover_started = True
    with db() as c:
        rows = c.execute('SELECT data FROM jobs').fetchall()
    for row in rows:
        j = json.loads(row[0])
        if j['status'] in ('queued', 'running', 'needs_captcha'):
            j['status'] = 'queued'
            j['stage'] = 'queued'
            j['logs'].append(
                {
                    'stage': 'queued',
                    'message': 'Recovered after restart; restarting job.',
                    'time': time.time(),
                }
            )
            store(j)
            launch(j['id'])


async def cancel_all() -> int:
    """Emergency Stop: cancel every active Arena Hub job."""
    cancelled = 0
    with db() as c:
        rows = c.execute('SELECT data FROM jobs').fetchall()
    for row in rows:
        j = json.loads(row[0])
        if j['status'] in ('completed', 'failed', 'cancelled'):
            continue
        j['status'] = 'cancelled'
        j['stage'] = 'cancelled'
        j['logs'].append(
            {'stage': 'cancelled', 'message': 'Emergency stop requested.', 'time': time.time()}
        )
        store(j)
        cancelled += 1
        task = tasks.get(j['id'])
        if task and not task.done():
            task.cancel()
    _audit('cancel_all', '', str(cancelled))
    return cancelled


@arena_hub_router.on_event('startup')
async def _startup_recover():
    # Kept for standalone app.py / pytest; KAI also calls recover() from lifespan.
    await recover()


@arena_hub_router.post('/api/arena-hub/jobs', dependencies=[Depends(auth)], status_code=202)
async def create(request: Request):
    content = request.headers.get('content-type', '')
    json_refs = []
    if 'multipart/form-data' in content:
        data = await request.form()
        uploads = data.getlist('images[]') + data.getlist('images')
    else:
        try:
            data = await request.json()
        except Exception as e:
            raise HTTPException(400, 'Invalid JSON') from e
        uploads = []
        json_refs = data.get('refs') or data.get('references') or data.get('images') or []
    idea = str(data.get('idea') or data.get('prompt') or data.get('query') or '').strip()
    mode = normalize_mode(data.get('mode') or data.get('modality') or 'auto')
    execution = str(data.get('execution_mode') or 'auto').strip().lower()
    if not idea or len(idea) > 10000:
        raise HTTPException(422, 'Idea must be 1–10000 characters')
    if mode is None or execution not in ('auto', 'arena_cdp', 'direct_api', 'mock'):
        raise HTTPException(422, 'Invalid mode')
    if len(uploads) > 8:
        raise HTTPException(422, 'At most eight images')
    jid = uuid.uuid4().hex
    slug = re.sub(r'[^a-z0-9]+', '-', idea.lower()).strip('-')[:40].strip('-') or 'project'
    fallback = data.get('auto_fallback', True)
    fallback = str(fallback).lower() not in ('false', '0', 'no')
    j = {
        'id': jid,
        'job_id': jid,
        'idea': idea,
        'slug': slug,
        'requested_mode': mode,
        'mode': mode,
        'modality': 'app' if mode == 'agent' else mode,
        'execution_mode': execution,
        'auto_fallback': fallback,
        'status': 'queued',
        'stage': 'queued',
        'logs': [{'stage': 'queued', 'message': 'Job queued.', 'time': time.time()}],
        'files': [],
        'uploads': [],
        'preview_url': None,
        'error': None,
        'created_at': time.time(),
        'simulate_captcha': str(data.get('simulate_captcha', 'false')).lower() == 'true',
    }
    d = folder(j)
    d.mkdir(parents=True, exist_ok=True)
    for n, u in enumerate(uploads):
        if not hasattr(u, 'read') or u.content_type not in ('image/png', 'image/jpeg', 'image/webp'):
            raise HTTPException(422, 'Only PNG, JPEG and WebP uploads are accepted')
        content_bytes = await u.read(10_000_001)
        if len(content_bytes) > 10_000_000:
            raise HTTPException(413, 'Image too large')
        name = f'upload-{n}' + {
            'image/png': '.png',
            'image/jpeg': '.jpg',
            'image/webp': '.webp',
        }[u.content_type]
        (d / name).write_bytes(content_bytes)
        j['uploads'].append(name)
    if json_refs:
        await _save_json_refs(j, json_refs)
    store(j)
    launch(jid)
    _audit('job_queued', jid, mode)
    return enrich_job(j)


@arena_hub_router.get('/api/arena-hub/jobs', dependencies=[Depends(auth)])
async def list_jobs():
    with db() as c:
        rows = c.execute('SELECT data FROM jobs').fetchall()
    return sorted([enrich_job(json.loads(x[0])) for x in rows], key=lambda x: x['created_at'], reverse=True)


@arena_hub_router.get('/api/arena-hub/jobs/{jid}', dependencies=[Depends(auth)])
async def get_job(jid: str):
    return read_enriched(jid)


@arena_hub_router.post('/api/arena-hub/jobs/{jid}/cancel', dependencies=[Depends(auth)])
async def cancel(jid: str):
    j = read(jid)
    if j['status'] in ('completed', 'failed', 'cancelled'):
        raise HTTPException(409, 'Job already finished')
    j['status'] = 'cancelled'
    j['stage'] = 'cancelled'
    j['logs'].append({'stage': 'cancelled', 'message': 'Emergency stop requested.', 'time': time.time()})
    store(j)
    if jid in tasks:
        tasks[jid].cancel()
    _audit('job_cancel', jid, '')
    return enrich_job(j)


@arena_hub_router.post('/api/arena-hub/jobs/{jid}/resume', dependencies=[Depends(auth)])
async def resume(jid: str):
    j = read(jid)
    if j['status'] != 'needs_captcha':
        raise HTTPException(409, 'Job is not awaiting a challenge')
    resume_events.setdefault(jid, asyncio.Event()).set()
    out = enrich_job(j)
    out['status'] = 'checking'
    out['stage'] = 'needs_captcha'
    out['message'] = 'Rechecking challenge'
    return out


@arena_hub_router.get('/api/arena-hub/jobs/{jid}/download/{filename}', dependencies=[Depends(auth)])
async def download(jid: str, filename: str):
    j = read(jid)
    if filename not in j['files'] and filename != j.get('captcha_file'):
        raise HTTPException(404, 'Artifact not found')
    try:
        path = packager.safe_path(folder(j), filename)
    except ValueError as e:
        raise HTTPException(400, 'Unsafe path') from e
    if not path.is_file():
        raise HTTPException(404, 'Artifact not found')
    return FileResponse(
        path,
        filename=filename,
        media_type=mimetypes.guess_type(filename)[0] or 'application/octet-stream',
    )


def _preview_missing_html(title: str, message: str) -> HTMLResponse:
    """Phone browsers should never see bare JSON for missing preview links."""
    safe_title = title.replace('<', '').replace('>', '')
    safe_msg = message.replace('<', '').replace('>', '')
    body = (
        '<!doctype html><html><head><meta name="viewport" content="width=device-width">'
        f'<title>{safe_title}</title>'
        '<style>body{font:18px system-ui;background:#111827;color:#f9fafb;padding:2rem;'
        'max-width:36rem;margin:auto;line-height:1.45}code{background:#1f2937;padding:.15rem'
        ' .4rem;border-radius:6px}</style></head><body>'
        f'<h1>{safe_title}</h1><p>{safe_msg}</p>'
        '<p>Open the full link from KAI / Telegram. It looks like '
        '<code>/arena-previews/&lt;32-char-job-id&gt;/</code> '
        '(plural <code>previews</code>, trailing slash).</p>'
        '</body></html>'
    )
    return HTMLResponse(body, status_code=404)


# Playable previews are intentionally public (phone Brave / normal browsers).
# Job ids are unguessable (uuid4 hex). Keep /api/arena-hub/* Bearer-protected.
# Explicit HEAD so curl -I / phone probes get 200 HTML headers (not JSON 404).
@arena_hub_router.api_route('/arena-previews/{jid}/{path:path}', methods=['GET', 'HEAD'])
@arena_hub_router.api_route('/arena-previews/{jid}/', methods=['GET', 'HEAD'])
@arena_hub_router.api_route('/arena-previews/{jid}', methods=['GET', 'HEAD'])
async def preview(jid: str, path: str = ''):
    try:
        j = read(jid)
    except HTTPException as e:
        if e.status_code == 404:
            return _preview_missing_html(
                'Preview not found',
                'No Arena Hub job matches this id. The URL may be truncated — '
                'job ids are 32 hex characters.',
            )
        raise
    if j['status'] != 'completed':
        return _preview_missing_html(
            'Preview unavailable',
            'This job exists but does not have a playable package yet '
            f"(status: {j.get('status') or 'unknown'}).",
        )
    # Backfill text/image/video previews for jobs completed before public HTML existed.
    if not j.get('preview_dir') or not (folder(j) / j['preview_dir'] / 'index.html').is_file():
        preview_rel = packager.ensure_public_preview(folder(j), j)
        if preview_rel:
            j['preview_dir'] = preview_rel
            j['preview_url'] = f'/arena-previews/{jid}/'
            store(j)
    if not j.get('preview_dir'):
        return _preview_missing_html(
            'Preview unavailable',
            'This job exists but does not have a playable package yet '
            f"(status: {j.get('status') or 'unknown'}).",
        )
    base = folder(j) / j['preview_dir']
    try:
        p = packager.safe_path(base, path or 'index.html')
    except ValueError as e:
        raise HTTPException(400, 'Unsafe path') from e
    if p.is_dir():
        p = p / 'index.html'
    if not p.is_file():
        return _preview_missing_html(
            'Preview file missing',
            'The job preview folder has no index.html to serve.',
        )
    # Media wrappers need img-src/media-src self for copied artifacts.
    return FileResponse(
        p,
        headers={
            # Inline games need unsafe-inline; avoid sandbox without allow-same-origin
            # (that breaks localStorage and can blank the board on phones).
            'Content-Security-Policy': (
                "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; "
                "img-src 'self' data: blob:; media-src 'self' data: blob:; connect-src 'none'; "
                "object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
            ),
            'X-Content-Type-Options': 'nosniff',
        },
    )


@arena_hub_router.api_route('/arena-previews/', methods=['GET', 'HEAD'])
@arena_hub_router.api_route('/arena-previews', methods=['GET', 'HEAD'])
@arena_hub_router.api_route('/arena-preview/', methods=['GET', 'HEAD'])
@arena_hub_router.api_route('/arena-preview', methods=['GET', 'HEAD'])
async def preview_index_hint():
    return _preview_missing_html(
        'Missing job id',
        'Arena playable previews need the full job URL, not just /arena-previews/.',
    )


@arena_hub_router.get('/api/arena-hub/health', dependencies=[Depends(auth)])
async def health():
    import importlib.util

    import httpx

    with db() as c:
        c.execute('SELECT 1').fetchone()
    reachable = False
    try:
        async with httpx.AsyncClient(timeout=1) as client:
            reachable = (
                await client.get(_cdp_health_url() + '/json/version')
            ).is_success
    except httpx.HTTPError:
        pass
    return {
        'status': 'ok',
        'sqlite': 'ok',
        'gemini_configured': bool(os.getenv('GEMINI_API_KEY') or _gemini_configured()),
        'playwright_available': bool(importlib.util.find_spec('playwright')),
        'chrome_cdp_reachable': reachable,
    }


def _cdp_health_url() -> str:
    return os.getenv('CHROME_CDP_URL') or os.getenv('BROWSER_CDP_URL') or 'http://127.0.0.1:9222'


def _gemini_configured() -> bool:
    try:
        from backend import config

        return bool(config.KEYS.get('gemini'))
    except Exception:
        return False


@arena_hub_router.get('/api/arena-hub/selectors', dependencies=[Depends(auth)])
async def selectors():
    return {'urls': URLS, 'selectors': SELECTORS}


@arena_hub_router.get('/arena-hub/', response_class=HTMLResponse)
@arena_hub_router.get('/arena-hub', response_class=HTMLResponse)
async def dashboard():
    index = STATIC_DIR / 'index.html'
    if not index.is_file():
        raise HTTPException(404, 'Arena Hub dashboard missing')
    # Rewrite static asset paths so the embedded dashboard works under /arena-hub/.
    html = index.read_text(encoding='utf-8')
    html = html.replace('href="/static/', 'href="/arena-hub/static/')
    html = html.replace("href='/static/", "href='/arena-hub/static/")
    html = html.replace('src="/static/', 'src="/arena-hub/static/')
    html = html.replace("src='/static/", "src='/arena-hub/static/")
    return HTMLResponse(html)


def mount_static(app) -> None:
    """Mount dashboard assets at /arena-hub/static (call once from main)."""
    if STATIC_DIR.is_dir():
        app.mount(
            '/arena-hub/static',
            StaticFiles(directory=str(STATIC_DIR)),
            name='arena-hub-static',
        )
