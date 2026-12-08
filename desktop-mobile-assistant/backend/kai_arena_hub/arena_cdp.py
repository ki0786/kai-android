"""Playwright CDP automation against signed-in Chrome or local mock Arena."""
from __future__ import annotations

import asyncio
import json
import os
import re
from pathlib import Path
from urllib.parse import urljoin, urlparse

import httpx
from playwright.async_api import async_playwright

from .arena_selectors import CHALLENGE_TEXT, MOCK_URLS, SELECTORS, URLS
from .text_clean import clean_arena_text


class ArenaUnavailable(Exception):
    pass


def _cdp_url() -> str:
    return os.getenv('CHROME_CDP_URL') or os.getenv('BROWSER_CDP_URL') or 'http://127.0.0.1:9222'


async def _challenge_visible(page) -> bool:
    guard = page.locator(SELECTORS['captcha']).first
    try:
        if await guard.count() and await guard.is_visible():
            return True
    except Exception:
        pass
    try:
        body = (await page.inner_text('body')).lower()
    except Exception:
        return False
    return any(token in body for token in CHALLENGE_TEXT)


async def _is_generating(page) -> bool:
    try:
        stop = page.locator(SELECTORS['generating']).first
        if await stop.count() and await stop.is_visible():
            return True
    except Exception:
        pass
    try:
        body = (await page.inner_text('body')).lower()
    except Exception:
        return False
    return 'generating' in body


async def _notify_captcha(job_id: str) -> None:
    """Fire webhook and best-effort Telegram when a challenge blocks the job."""
    hook = os.getenv('NOTIFICATION_WEBHOOK')
    if hook:
        try:
            async with httpx.AsyncClient(timeout=5) as client:
                await client.post(hook, json={'job_id': job_id, 'event': 'needs_captcha'})
        except httpx.HTTPError:
            pass
    try:
        from backend import telegram_bot

        # send()/call() no-op when PYTEST_CURRENT_TEST / KAI_SUPPRESS_TELEGRAM set.
        if telegram_bot.configured() and not __import__('backend.tools', fromlist=['tools']).tools.stopped:
            await telegram_bot.send(
                f'Arena Hub needs CAPTCHA/login for job {job_id}. '
                'Solve it in the dedicated Chrome window, then resume the job.'
            )
    except Exception:
        pass


async def _fill_prompt(page, text: str) -> None:
    loc = page.locator(SELECTORS['prompt']).first
    await loc.wait_for(state='visible', timeout=15000)
    tag = (await loc.evaluate('el => (el.tagName || "").toLowerCase()')).strip()
    if tag == 'textarea' or tag == 'input':
        await loc.fill(text, timeout=15000)
        return
    # Contenteditable / TipTap: insert_text keeps newlines from firing Enter/submit.
    await loc.click(timeout=15000)
    await page.keyboard.press('Control+A')
    await page.keyboard.insert_text(text)
    # TipTap sometimes needs an input event nudge for the Send button to mount.
    try:
        current = (await loc.inner_text()).strip()
    except Exception:
        current = ''
    if not current:
        await page.keyboard.type(text.replace('\n', ' ').replace('\r', ' '), delay=0)


async def _click_submit(page) -> None:
    """Send control often mounts only after the composer has text."""
    submit = page.locator(SELECTORS['submit']).first
    await submit.wait_for(state='visible', timeout=15000)
    # Prefer an enabled control; retry briefly if still disabled.
    for _ in range(20):
        try:
            disabled = await submit.is_disabled()
        except Exception:
            disabled = False
        if not disabled:
            break
        await asyncio.sleep(0.2)
    await submit.click(timeout=15000)


async def _handle_challenge(page, job, folder, update, wait_resume) -> None:
    if not await _challenge_visible(page):
        return
    await page.screenshot(path=str(folder / 'captcha.png'))
    await update(
        'needs_captcha',
        'CAPTCHA/login/rate limit detected; solve it in Chrome and resume.',
        status='needs_captcha',
        extras={'captcha_file': 'captcha.png'},
    )
    await _notify_captcha(job['id'])
    deadline = asyncio.get_running_loop().time() + float(os.getenv('CAPTCHA_WAIT_SECONDS', '30'))
    while asyncio.get_running_loop().time() < deadline:
        if not await _challenge_visible(page):
            break
        await wait_resume(min(1, max(0.01, deadline - asyncio.get_running_loop().time())))
    else:
        raise ArenaUnavailable('CAPTCHA grace window expired')
    await update('running_arena', 'Challenge cleared; continuing.', status='running')


def _safe_filename(url: str, default: str) -> str:
    path = Path(urlparse(url).path).name or default
    path = path.split('?')[0]
    path = re.sub(r'[^A-Za-z0-9._-]+', '_', path).strip('._') or default
    return path[:120]


async def _save_http_url(url: str, folder: Path, default_name: str) -> str:
    name = _safe_filename(url, default_name)
    async with httpx.AsyncClient(timeout=60, follow_redirects=True) as client:
        resp = await client.get(url)
        resp.raise_for_status()
        (folder / name).write_bytes(resp.content)
    return name


async def _capture_result_media(page, job, folder) -> list[str] | None:
    """Live Arena image/video often exposes media elements instead of a[download]."""
    mode = job['mode']
    if mode == 'image':
        loc = page.locator(SELECTORS['result_image'])
        count = await loc.count()
        saved: list[str] = []
        for i in range(count):
            el = loc.nth(i)
            try:
                info = await el.evaluate(
                    """el => ({
                        src: el.currentSrc || el.src || '',
                        w: el.naturalWidth || el.width || 0,
                        h: el.naturalHeight || el.height || 0
                    })"""
                )
            except Exception:
                continue
            src = (info or {}).get('src') or ''
            w = int((info or {}).get('w') or 0)
            if w < 128 or not src.startswith(('http://', 'https://', 'blob:')):
                continue
            if 'googleusercontent.com' in src or '/avatars/' in src:
                continue
            if src.startswith('blob:'):
                # Fetch blob via page context.
                data = await page.evaluate(
                    """async (u) => {
                        const r = await fetch(u);
                        const buf = await r.arrayBuffer();
                        const bytes = Array.from(new Uint8Array(buf));
                        return bytes;
                    }""",
                    src,
                )
                name = f'result-{len(saved)}.png'
                (folder / name).write_bytes(bytes(data))
                saved.append(name)
            else:
                saved.append(await _save_http_url(src, folder, f'result-{len(saved)}.webp'))
            if len(saved) >= 2:
                break
        return saved or None
    if mode == 'video':
        loc = page.locator(SELECTORS['result_video'])
        count = await loc.count()
        for i in range(count):
            el = loc.nth(i)
            try:
                src = await el.evaluate('el => el.currentSrc || el.src || ""')
            except Exception:
                continue
            if not src.startswith(('http://', 'https://')):
                continue
            if '/videos/cta/' in src or 'agents-cta' in src:
                continue
            return [await _save_http_url(src, folder, 'result.mp4')]
    return None


async def _extract_text_answer(page) -> str | None:
    """Prefer Assistant A/B message bodies over full-page chrome dumps."""
    try:
        scraped = await page.evaluate(
            """() => {
                const labels = Array.from(document.querySelectorAll('body *'))
                    .filter(el => {
                        const t = (el.childNodes && el.childNodes.length === 1
                            ? (el.textContent || '')
                            : '').trim();
                        return /^Assistant\\s+[AB]$/i.test(t);
                    });
                const blocks = [];
                for (const labelEl of labels) {
                    const label = (labelEl.textContent || '').trim();
                    let root = labelEl.parentElement || labelEl;
                    // Climb a few levels to the battle card root.
                    for (let i = 0; i < 4 && root.parentElement; i++) {
                        const sibs = root.parentElement.querySelectorAll
                            ? root.parentElement.querySelectorAll('*')
                            : [];
                        // Prefer a container that has substantial text beyond the label.
                        if ((root.innerText || '').length > label.length + 80) break;
                        root = root.parentElement;
                    }
                    const text = (root.innerText || '').trim();
                    if (text.length > label.length + 20) {
                        blocks.push(text);
                    }
                }
                if (blocks.length) return blocks.join('\\n\\n');
                const msgs = Array.from(document.querySelectorAll(
                    '[data-response], [data-testid="assistant-message"], [data-role="assistant"], '
                    + 'article[data-message], .assistant-message, [data-testid*="assistant"], '
                    + '[class*="assistant-message"], [data-testid*="message-content"], '
                    + '[class*="MessageContent"], [class*="markdown"], main article, [role="article"]'
                ));
                const parts = [];
                for (const el of msgs) {
                    const t = (el.innerText || '').trim();
                    if (t.length >= 40) parts.push(t);
                }
                // Deduplicate nested duplicates by keeping longest unique-ish chunks.
                const uniq = [];
                for (const p of parts.sort((a, b) => b.length - a.length)) {
                    if (!uniq.some(u => u.includes(p) || p.includes(u))) uniq.push(p);
                }
                return uniq.slice(0, 2).join('\\n\\n') || '';
            }"""
        )
    except Exception:
        scraped = ''
    cleaned = clean_arena_text(str(scraped or ''))
    if len(cleaned) >= 40:
        return cleaned
    return None


async def _wait_artifact(page, job, folder, update, timeout_ms: float):
    """Poll for download/response/media while re-checking challenge overlays."""
    loop = asyncio.get_running_loop()
    deadline = loop.time() + (timeout_ms / 1000.0)
    saw_generating = False
    idle_ticks = 0
    while loop.time() < deadline:
        if await _challenge_visible(page):
            raise ArenaUnavailable('Challenge appeared during generation')
        generating = await _is_generating(page)
        if generating:
            saw_generating = True
            idle_ticks = 0
            await asyncio.sleep(0.5)
            continue
        if saw_generating:
            idle_ticks += 1
        if job['mode'] == 'text':
            if (saw_generating and idle_ticks >= 2) or ('/c/' in (page.url or '') and idle_ticks >= 3):
                extracted = await _extract_text_answer(page)
                if extracted:
                    return ('text_body', extracted)
                response = page.locator(SELECTORS['response']).last
                if await response.count() and await response.is_visible():
                    return ('text', response)
                body = (await page.inner_text('body')).strip()
                if len(body) > 40:
                    return ('text_body', body)
            else:
                response = page.locator(SELECTORS['response']).last
                if await response.count() and await response.is_visible():
                    # Only accept early if it already looks like a real answer (not chrome).
                    try:
                        sample = clean_arena_text(await response.inner_text())
                    except Exception:
                        sample = ''
                    if len(sample) >= 40:
                        return ('text', response)
        else:
            link = page.locator(SELECTORS['download']).first
            if await link.count():
                try:
                    if await link.is_visible():
                        return ('download', link)
                except Exception:
                    pass
            # Live Arena often shows media without a[download] after Stop disappears.
            if (saw_generating and idle_ticks >= 2) or (
                '/c/' in (page.url or '') and not generating and idle_ticks >= 1
            ):
                saved = await _capture_result_media(page, job, folder)
                if saved:
                    return ('files', saved)
            # Mock server returns the download link without a generating phase.
            if not saw_generating and await link.count():
                try:
                    if await link.is_visible():
                        return ('download', link)
                except Exception:
                    pass
        await asyncio.sleep(0.4)
    raise ArenaUnavailable('Timed out waiting for Arena artifact')


async def execute(job, folder, update, wait_resume):
    folder = Path(folder)
    mock = job['execution_mode'] == 'mock'
    async with async_playwright() as p:
        browser = None
        try:
            if mock:
                # Prefer bundled Chromium; fall back if headless-shell package is missing.
                launch_kwargs = {'headless': True, 'args': ['--no-sandbox']}
                exe = os.getenv('PLAYWRIGHT_CHROMIUM_EXECUTABLE')
                if exe and Path(exe).is_file():
                    launch_kwargs['executable_path'] = exe
                try:
                    browser = await p.chromium.launch(**launch_kwargs)
                except Exception:
                    # Older installs may only have full chromium-*, not chromium_headless_shell-*.
                    local = Path(os.environ.get('LOCALAPPDATA', '')) / 'ms-playwright'
                    candidates = sorted(local.glob('chromium-*/chrome-win64/chrome.exe'), reverse=True)
                    if not candidates:
                        raise
                    launch_kwargs['executable_path'] = str(candidates[0])
                    browser = await p.chromium.launch(**launch_kwargs)
                context = await browser.new_context()
            else:
                browser = await p.chromium.connect_over_cdp(_cdp_url(), timeout=5000)
                context = browser.contexts[0] if browser.contexts else await browser.new_context()
            page = await context.new_page()
            try:
                base = os.getenv('MOCK_ARENA_BASE', 'http://127.0.0.1:8000')
                url = urljoin(base, MOCK_URLS[job['mode']]) if mock else URLS[job['mode']]
                if mock and job.get('simulate_captcha'):
                    url = urljoin(base, '/mock/captcha?mode=' + job['mode'])
                await page.goto(url, wait_until='domcontentloaded', timeout=30000)
                await _handle_challenge(page, job, folder, update, wait_resume)

                uploads = job.get('uploads') or []
                if uploads:
                    loc = page.locator(SELECTORS['upload']).first
                    if not await loc.count():
                        raise ArenaUnavailable('Upload control not found')
                    await loc.set_input_files([str(folder / x) for x in uploads])

                await _fill_prompt(page, job['arena_prompt'])
                await _click_submit(page)

                timeout = float(os.getenv('ARENA_TIMEOUT_SECONDS', '600')) * 1000
                kind, payload = await _wait_artifact(page, job, folder, update, timeout)
                if kind == 'text':
                    text = clean_arena_text(await payload.inner_text())
                    (folder / 'response.md').write_text(text, encoding='utf-8')
                    (folder / 'response.json').write_text(
                        json.dumps({'content': text}, ensure_ascii=False, indent=2),
                        encoding='utf-8',
                    )
                    return ['response.md', 'response.json']
                if kind == 'text_body':
                    text = clean_arena_text(str(payload))
                    (folder / 'response.md').write_text(text, encoding='utf-8')
                    (folder / 'response.json').write_text(
                        json.dumps({'content': text}, ensure_ascii=False, indent=2),
                        encoding='utf-8',
                    )
                    return ['response.md', 'response.json']
                if kind == 'files':
                    await update('downloading', 'Saving Arena media artifact.')
                    return list(payload)

                await update('downloading', 'Downloading Arena artifact.')
                async with page.expect_download(timeout=30000) as event:
                    await payload.click()
                download = await event.value
                name = Path(download.suggested_filename.replace('\\', '/')).name
                allowed = {
                    'agent': ('.zip',),
                    'video': ('.mp4',),
                    'image': ('.png', '.webp', '.jpg', '.jpeg'),
                }[job['mode']]
                if not name.lower().endswith(allowed):
                    raise ArenaUnavailable('Unexpected artifact extension')
                await download.save_as(str(folder / name))
                return [name]
            finally:
                await page.close()
        except asyncio.CancelledError:
            raise
        except ArenaUnavailable:
            raise
        except Exception as e:
            raise ArenaUnavailable(f'Arena automation failed: {e}') from e
        finally:
            if browser and mock:
                await browser.close()
