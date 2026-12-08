import json
import os
import socket
import subprocess
import sys
import time
import zipfile
from pathlib import Path

import httpx
import pytest

from backend.kai_arena_hub.packager import (
    ensure_public_preview,
    extract_zip,
    find_text_markdown,
    safe_path,
)
from backend.kai_arena_hub.researcher import detect_mode, research
from tests.mock_arena_server import PNG

ROOT = Path(__file__).resolve().parent.parent


@pytest.fixture(scope='session')
def server(tmp_path_factory):
    sock = socket.socket()
    sock.bind(('127.0.0.1', 0))
    port = sock.getsockname()[1]
    sock.close()
    base = f'http://127.0.0.1:{port}'
    env = os.environ.copy()
    env.update(
        ARENA_DATA_DIR=str(tmp_path_factory.mktemp('data')),
        MOCK_ARENA_BASE=base,
        CAPTCHA_WAIT_SECONDS='0.4',
        NOTIFICATION_WEBHOOK=base + '/mock/webhook',
        ACCESS_TOKEN='test-secret',
        PUBLIC_BASE_URL='http://127.0.0.1:' + str(port),
        PYTHONPATH=str(ROOT) + os.pathsep + env.get('PYTHONPATH', ''),
        # Never spam the real Telegram bot from ephemeral pytest ports.
        KAI_SUPPRESS_TELEGRAM='1',
        ARENA_SUPPRESS_NOTIFICATIONS='1',
        TELEGRAM_BOT_ENABLED='0',
    )
    # Empty (not absent): load_dotenv must not re-inject the machine .env key.
    env['GEMINI_API_KEY'] = ''
    proc = subprocess.Popen(
        [sys.executable, '-m', 'uvicorn', 'tests.arena_hub_app:app', '--host', '127.0.0.1', '--port', str(port)],
        env=env,
        cwd=str(ROOT),
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    for _ in range(100):
        try:
            if httpx.get(base + '/', timeout=0.2).status_code == 200:
                break
        except httpx.HTTPError:
            time.sleep(0.1)
    else:
        proc.terminate()
        pytest.fail('Server failed to start')
    yield base
    proc.terminate()
    proc.wait(timeout=10)


@pytest.fixture
def client(server):
    with httpx.Client(base_url=server, headers={'Authorization': 'Bearer test-secret'}, timeout=15) as c:
        yield c


def wait(c, jid, seconds=30):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        j = c.get('/api/arena-hub/jobs/' + jid).json()
        if j['status'] in ('completed', 'failed', 'cancelled'):
            return j
        time.sleep(0.1)
    pytest.fail('Job timed out')


@pytest.mark.parametrize(
    'idea,mode',
    [
        ('build a puzzle game', 'agent'),
        ('cinematic video', 'video'),
        ('studio photo', 'image'),
        ('explain gravity', 'text'),
    ],
)
def test_route_and_prompt(idea, mode, monkeypatch):
    monkeypatch.delenv('GEMINI_API_KEY', raising=False)
    r = research(idea)
    assert detect_mode(idea) == mode == r['detected_mode']
    assert idea in r['arena_prompt']
    assert r['research_summary']
    assert r['project_slug']
    assert r['expected_artifact_type']


@pytest.mark.parametrize(
    'mode,extension',
    [('agent', '.zip'), ('video', '.mp4'), ('image', '.png'), ('text', '.md')],
)
def test_mock_e2e(client, mode, extension):
    r = client.post(
        '/api/arena-hub/jobs',
        data={'idea': 'Test ' + mode, 'mode': mode, 'execution_mode': 'mock', 'auto_fallback': 'false'},
        files={'images[]': ('reference.png', PNG, 'image/png')},
    )
    assert r.status_code == 202, r.text
    j = wait(client, r.json()['job_id'])
    assert j['status'] == 'completed', j
    assert j['arena_prompt'] and j['research_summary']
    assert any(f.endswith(extension) for f in j['files'])
    artifact = next(f for f in j['files'] if f.endswith(extension))
    d = client.get(f"/api/arena-hub/jobs/{j['id']}/download/{artifact}")
    assert d.status_code == 200 and len(d.content) > 10
    observations = client.get('/mock-observations').json()['submissions']
    assert any(x['mode'] == mode and 'Test ' + mode in x['prompt'] and x['uploads'] for x in observations)
    if mode == 'agent':
        p = client.get(j['preview_url'])
        assert p.status_code == 200 and 'Color puzzle' in p.text
        csp = p.headers['content-security-policy']
        # Inline playable games need unsafe-inline; sandbox-without-same-origin blanks boards.
        assert "script-src 'unsafe-inline'" in csp
        assert 'sandbox' not in csp
    if mode == 'video':
        assert b'ftyp' in d.content[:16]
        assert j.get('preview_url')
        assert client.get(j['preview_url']).status_code == 200
    if mode == 'image':
        assert d.content.startswith(b'\x89PNG')
        assert j.get('preview_url')
        assert client.get(j['preview_url']).status_code == 200
    if mode == 'text':
        assert client.get(f"/api/arena-hub/jobs/{j['id']}/download/response.json").status_code == 200
        # Public HTML preview — phone browsers must not need Bearer.
        assert j.get('preview_url') and j.get('playable_url')
        assert j.get('zip_url') is None
        assert j.get('download_url') is None
        assert j.get('text_url')
        p = client.get(j['preview_url'])
        assert p.status_code == 200
        assert 'text/html' in p.headers.get('content-type', '')
        assert b'Bearer token required' not in p.content
        assert b'Authentication required' not in p.content


def test_captcha_webhook_fallback(client):
    r = client.post(
        '/api/arena-hub/jobs',
        json={'idea': 'Build a game', 'mode': 'agent', 'execution_mode': 'mock', 'simulate_captcha': True},
    )
    j = wait(client, r.json()['job_id'])
    assert j['status'] == 'completed', j
    assert any(x['stage'] == 'needs_captcha' for x in j['logs'])
    assert any('fallback' in x['message'] for x in j['logs'])
    assert client.get(j['preview_url']).status_code == 200
    assert any(x['job_id'] == j['id'] for x in client.get('/mock-observations').json()['alerts'])
    assert client.get(f"/api/arena-hub/jobs/{j['id']}/download/captcha.png").status_code == 200


def test_zip_slip(tmp_path):
    z = tmp_path / 'bad.zip'
    with zipfile.ZipFile(z, 'w') as out:
        out.writestr('../escape', 'x')
    with pytest.raises(ValueError):
        extract_zip(z, tmp_path / 'unpacked')
    with pytest.raises(ValueError):
        safe_path(tmp_path, '../../evil')
    # Windows-style absolute / drive / UNC style names
    with pytest.raises(ValueError):
        safe_path(tmp_path, 'C:/Windows/evil.txt')
    with pytest.raises(ValueError):
        safe_path(tmp_path, r'..\..\evil')
    assert not (tmp_path / 'escape').exists()


def test_auth_and_health(server, client):
    assert httpx.get(server + '/api/arena-hub/health').status_code == 401
    h = client.get('/api/arena-hub/health')
    assert h.status_code == 200 and h.json()['sqlite'] == 'ok' and h.json()['playwright_available']
    assert client.get('/api/arena-hub/jobs').status_code == 200
    assert client.get('/api/arena-hub/selectors').status_code == 200


def test_cancel(client):
    r = client.post(
        '/api/arena-hub/jobs',
        json={'idea': 'Build a game', 'mode': 'agent', 'execution_mode': 'mock', 'simulate_captcha': True},
    )
    jid = r.json()['job_id']
    c = client.post(f'/api/arena-hub/jobs/{jid}/cancel')
    assert c.status_code == 200
    j = wait(client, jid)
    assert j['status'] == 'cancelled'


def test_direct_text(client):
    r = client.post('/api/arena-hub/jobs', json={'idea': 'Explain the moon', 'mode': 'text', 'execution_mode': 'direct_api'})
    j = wait(client, r.json()['job_id'])
    assert j['status'] == 'completed'
    assert 'report.json' in j['files']
    assert 'report.md' in j['files']
    # Direct/CDP-fallback writes report.md (not response.md) — still public HTML.
    assert j.get('preview_dir') == 'preview'
    assert j.get('preview_url') and j.get('playable_url')
    anon = client.get(j['preview_url'])
    assert anon.status_code == 200
    assert 'text/html' in anon.headers.get('content-type', '')
    assert b'<pre>' in anon.content
    assert b'Preview unavailable' not in anon.content
    assert b'Authentication required' not in anon.content


def test_direct_media_truthful_failure(client):
    r = client.post('/api/arena-hub/jobs', json={'idea': 'a photo', 'mode': 'image', 'execution_mode': 'direct_api'})
    j = wait(client, r.json()['job_id'])
    assert j['status'] == 'failed' and 'not configured' in j['error']


def test_validation_and_not_found(client):
    assert client.post('/api/arena-hub/jobs', json={'idea': '', 'mode': 'auto'}).status_code == 422
    assert client.get('/api/arena-hub/jobs/nonexistent').status_code == 404


def test_playable_preview_browser(server, client):
    from playwright.sync_api import sync_playwright

    r = client.post(
        '/api/arena-hub/jobs',
        json={'idea': 'A puzzle game', 'mode': 'agent', 'execution_mode': 'mock', 'auto_fallback': False},
    )
    j = wait(client, r.json()['job_id'])
    assert j['status'] == 'completed'
    # Anonymous browser GET (no Bearer) must serve HTML — phone Brave / Tailscale links.
    with httpx.Client(base_url=server, timeout=15) as anon_client:
        anon = anon_client.get(j['preview_url'])
        missing = anon_client.get('/arena-previews/notarealjobid00000000000000000/')
        truncated = anon_client.get('/arena-previews/a870e89c')
    assert anon.status_code == 200
    assert 'text/html' in anon.headers.get('content-type', '')
    assert b'Bearer token required' not in anon.content
    assert missing.status_code == 404
    assert 'text/html' in missing.headers.get('content-type', '')
    assert b'Preview not found' in missing.content
    assert b'Bearer token required' not in missing.content
    assert truncated.status_code == 404
    assert 'text/html' in truncated.headers.get('content-type', '')
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=['--no-sandbox'])
        # No Authorization header — mirrors a normal phone browser.
        page = browser.new_page()
        page.goto(server + j['preview_url'])
        page.get_by_role('button', name='Solve puzzle').click()
        assert page.locator('#score').inner_text() == 'Score: 1'
        browser.close()


def test_resume_requires_challenge(client):
    r = client.post('/api/arena-hub/jobs', json={'idea': 'Research', 'mode': 'text', 'execution_mode': 'direct_api'})
    j = wait(client, r.json()['job_id'])
    assert client.post(f"/api/arena-hub/jobs/{j['id']}/resume").status_code == 409


def test_download_denies_unlisted(client):
    r = client.post('/api/arena-hub/jobs', json={'idea': 'Research', 'mode': 'text', 'execution_mode': 'direct_api'})
    j = wait(client, r.json()['job_id'])
    assert client.get(f"/api/arena-hub/jobs/{j['id']}/download/manifest.json").status_code == 404


@pytest.mark.asyncio
async def test_telegram_complete_uses_public_base_url(tmp_path, monkeypatch):
    """Telegram preview/download links must use PUBLIC_BASE_URL https host, not 127.0.0.1."""
    import zipfile
    from unittest.mock import AsyncMock

    from backend import telegram_bot, tools
    from backend.kai_arena_hub import router as hub

    monkeypatch.setenv('PUBLIC_BASE_URL', 'https://kaif.tail1a52c8.ts.net')
    monkeypatch.setenv('KAI_SUPPRESS_TELEGRAM', '0')
    monkeypatch.delenv('PYTEST_CURRENT_TEST', raising=False)
    monkeypatch.setattr(hub, 'root', lambda: tmp_path)
    (tmp_path / 'arena_jobs').mkdir(parents=True)

    jid = 'abcdef0123456789abcdef0123456789'
    job_dir = tmp_path / 'arena_jobs' / f'{jid}_puzzle'
    preview = job_dir / 'preview'
    preview.mkdir(parents=True)
    (preview / 'index.html').write_text('<html><body>puzzle</body></html>', encoding='utf-8')
    with zipfile.ZipFile(job_dir / 'app.zip', 'w') as z:
        z.writestr('index.html', '<html><body>puzzle</body></html>')

    job = {
        'id': jid,
        'job_id': jid,
        'idea': 'build a puzzle',
        'slug': 'puzzle',
        'mode': 'agent',
        'status': 'completed',
        'stage': 'completed',
        'preview_dir': 'preview',
        'preview_url': f'/arena-previews/{jid}/',
        'files': ['app.zip'],
        'logs': [],
    }

    sent = []
    calls = []

    async def fake_send(text, markup=None):
        sent.append({'text': text, 'markup': markup})

    async def fake_call(method, payload=None, files=None, timeout=35):
        calls.append({'method': method, 'payload': payload, 'has_files': bool(files)})
        return {'ok': True}

    monkeypatch.setattr(telegram_bot, 'notifications_suppressed', lambda: False)
    monkeypatch.setattr(telegram_bot, 'configured', lambda: True)
    monkeypatch.setattr(telegram_bot, 'send', fake_send)
    monkeypatch.setattr(telegram_bot, 'call', fake_call)
    monkeypatch.setattr(tools, 'stopped', False)

    await hub._telegram_complete(job)

    assert sent, 'expected a Telegram message'
    text = sent[0]['text']
    preview_url = f'https://kaif.tail1a52c8.ts.net/arena-previews/{jid}/'
    assert text.startswith('Done:')
    assert 'build a puzzle' in text
    assert preview_url in text
    assert '127.0.0.1' not in text
    assert 'Mode:' not in text
    assert 'Authenticated download' not in text
    assert jid in text  # full job id, not truncated in the URL line
    markup = sent[0]['markup']
    assert markup and markup['inline_keyboard'][0][0]['url'] == preview_url
    assert markup['inline_keyboard'][0][0]['text'] == '▶ Open Preview'
    assert any(c['method'] == 'sendDocument' for c in calls)


@pytest.mark.asyncio
async def test_telegram_text_job_skips_md_attachment(tmp_path, monkeypatch):
    """Text completions: short Done + preview button; never attach response.md chrome."""
    from backend import telegram_bot, tools
    from backend.kai_arena_hub import router as hub

    monkeypatch.setenv('PUBLIC_BASE_URL', 'https://kaif.tail1a52c8.ts.net')
    monkeypatch.setenv('KAI_SUPPRESS_TELEGRAM', '0')
    monkeypatch.delenv('PYTEST_CURRENT_TEST', raising=False)
    monkeypatch.setattr(hub, 'root', lambda: tmp_path)
    (tmp_path / 'arena_jobs').mkdir(parents=True)

    jid = 'fedcba9876543210fedcba9876543210'
    job_dir = tmp_path / 'arena_jobs' / f'{jid}_ad'
    job_dir.mkdir(parents=True)
    (job_dir / 'preview').mkdir()
    (job_dir / 'preview' / 'index.html').write_text('<html>ad</html>', encoding='utf-8')
    (job_dir / 'response.md').write_text(
        'New Chat\nLeaderboard\nAssistant A\n\nReal furniture ad copy.\n',
        encoding='utf-8',
    )

    job = {
        'id': jid,
        'job_id': jid,
        'idea': 'Write a short furniture ad',
        'slug': 'ad',
        'mode': 'text',
        'status': 'completed',
        'stage': 'completed',
        'preview_dir': 'preview',
        'preview_url': f'/arena-previews/{jid}/',
        'files': ['response.md', 'response.json'],
        'logs': [],
    }

    sent = []
    calls = []

    async def fake_send(text, markup=None):
        sent.append({'text': text, 'markup': markup})

    async def fake_call(method, payload=None, files=None, timeout=35):
        calls.append({'method': method, 'has_files': bool(files)})
        return {'ok': True}

    monkeypatch.setattr(telegram_bot, 'notifications_suppressed', lambda: False)
    monkeypatch.setattr(telegram_bot, 'configured', lambda: True)
    monkeypatch.setattr(telegram_bot, 'send', fake_send)
    monkeypatch.setattr(telegram_bot, 'call', fake_call)
    monkeypatch.setattr(tools, 'stopped', False)

    await hub._telegram_complete(job)

    assert sent
    assert sent[0]['text'].startswith('Done:')
    assert 'New Chat' not in sent[0]['text']
    assert 'Leaderboard' not in sent[0]['text']
    assert f'https://kaif.tail1a52c8.ts.net/arena-previews/{jid}/' in sent[0]['text']
    assert not calls, 'text jobs must not attach response.md / json'


def test_text_job_public_preview_no_auth(client):
    """Text completions expose /arena-previews HTML, not Bearer-only download as the Open URL."""
    r = client.post(
        '/api/arena-hub/jobs',
        json={'idea': 'Write a short furniture ad', 'mode': 'text', 'execution_mode': 'mock'},
    )
    j = wait(client, r.json()['job_id'])
    assert j['status'] == 'completed'
    assert j['mode'] == 'text'
    assert j.get('preview_dir') == 'preview'
    assert j['preview_url'].endswith(f"/arena-previews/{j['id']}/")
    assert 'playable_url' in j and j['playable_url'].startswith('http')
    assert j.get('download_url') is None
    assert j.get('zip_url') is None
    anon = client.get(j['preview_url'])
    assert anon.status_code == 200
    assert b'<pre>' in anon.content
    assert b'Authentication required' not in anon.content


def test_find_text_markdown_prefers_response_then_report(tmp_path):
    job_dir = tmp_path / 'job'
    job_dir.mkdir()
    (job_dir / 'report.md').write_text('from fallback', encoding='utf-8')
    assert find_text_markdown(job_dir, ['report.md']).name == 'report.md'
    (job_dir / 'response.md').write_text('from arena', encoding='utf-8')
    assert find_text_markdown(job_dir, ['report.md', 'response.md']).name == 'response.md'


def test_ensure_public_preview_from_report_md(tmp_path):
    """CDP-fallback / direct_api jobs only have report.md — still write preview/index.html."""
    job_dir = tmp_path / 'def8618ff1e645e4a2b0f52d0389294c_furniture'
    job_dir.mkdir()
    body = '# Furniture ad\n\nCozy Haven — dinner is over, style begins.'
    (job_dir / 'report.md').write_text(body, encoding='utf-8')
    (job_dir / 'report.json').write_text('{"content":"x"}', encoding='utf-8')
    job = {
        'id': 'def8618ff1e645e4a2b0f52d0389294c',
        'idea': 'Make me a small ad for furniture',
        'mode': 'text',
        'detected_mode': 'text',
        'status': 'completed',
        'files': ['report.md', 'report.json'],
    }
    assert ensure_public_preview(job_dir, job) == 'preview'
    index = job_dir / 'preview' / 'index.html'
    assert index.is_file()
    html = index.read_text(encoding='utf-8')
    assert 'Cozy Haven' in html
    assert '<pre>' in html


def test_telegram_suppressed_during_pytest():
    from backend import telegram_bot

    assert telegram_bot.notifications_suppressed() is True
