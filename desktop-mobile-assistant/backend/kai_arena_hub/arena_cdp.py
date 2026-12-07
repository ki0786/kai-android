"""Playwright CDP automation against signed-in Chrome or local mock Arena."""
from __future__ import annotations

import asyncio
import json
import os
from pathlib import Path
from urllib.parse import urljoin

import httpx
from playwright.async_api import async_playwright

from .arena_selectors import CHALLENGE_TEXT, MOCK_URLS, SELECTORS, URLS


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
    # Contenteditable / role=textbox: click + select-all + type.
    await loc.click(timeout=15000)
    await page.keyboard.press('Control+A')
    await page.keyboard.type(text, delay=0)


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


async def _wait_artifact(page, job, update, timeout_ms: float):
    """Poll for download/response while re-checking challenge overlays."""
    loop = asyncio.get_running_loop()
    deadline = loop.time() + (timeout_ms / 1000.0)
    while loop.time() < deadline:
        if await _challenge_visible(page):
            raise ArenaUnavailable('Challenge appeared during generation')
        if job['mode'] == 'text':
            response = page.locator(SELECTORS['response']).last
            if await response.count() and await response.is_visible():
                return ('text', response)
        else:
            link = page.locator(SELECTORS['download']).first
            if await link.count() and await link.is_visible():
                return ('download', link)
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
                await page.locator(SELECTORS['submit']).first.click(timeout=15000)

                timeout = float(os.getenv('ARENA_TIMEOUT_SECONDS', '600')) * 1000
                kind, loc = await _wait_artifact(page, job, update, timeout)
                if kind == 'text':
                    text = await loc.inner_text()
                    (folder / 'response.md').write_text(text, encoding='utf-8')
                    (folder / 'response.json').write_text(
                        json.dumps({'content': text}, ensure_ascii=False, indent=2),
                        encoding='utf-8',
                    )
                    return ['response.md', 'response.json']

                await update('downloading', 'Downloading Arena artifact.')
                async with page.expect_download(timeout=30000) as event:
                    await loc.click()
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
