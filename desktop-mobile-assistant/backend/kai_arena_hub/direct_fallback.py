"""Headless fallback. No synthetic media is misrepresented as a generated image/video."""
from __future__ import annotations

import asyncio
import html
import json
import logging
import os
import zipfile
from pathlib import Path

log = logging.getLogger('kai.arena_hub.direct_fallback')

# Prefer env model, then current Flash ids (2.x ids are retired for new keys).
_MODEL_FALLBACKS = (
    'gemini-3.5-flash-lite',
    'gemini-3.8-flash',
    'gemini-3-flash-preview',
    'gemini-flash-latest',
    'gemini-2.5-flash',
)


def _gemini_key() -> str:
    return (os.getenv('GEMINI_API_KEY') or '').strip()


def _model_candidates() -> list[str]:
    primary = (os.getenv('GEMINI_MODEL') or 'gemini-2.5-flash').strip()
    out: list[str] = []
    for name in (primary, *_MODEL_FALLBACKS):
        if name and name not in out:
            out.append(name)
    return out


def _offline_body(job: dict, mode: str) -> str:
    idea = job['idea']
    if mode == 'agent':
        return (
            '<!doctype html><html><head><meta name="viewport" content="width=device-width">'
            '<title>Offline starter</title>'
            '<style>body{font:18px system-ui;background:#111827;color:white;text-align:center;padding:3rem}'
            'button{padding:1rem;border:0;border-radius:12px;background:#a78bfa}</style></head><body>'
            f'<h1>Offline starter</h1><p>{html.escape(idea)}</p>'
            '<p>This is a placeholder, not an AI-generated implementation. '
            'Configure GEMINI_API_KEY for a tailored build.</p>'
            '<button onclick="this.textContent=\'It works!\'">Try interaction</button>'
            '</body></html>'
        )
    return (
        f"# Offline planning draft\n\nRequest: {idea}\n\n"
        f"{job.get('research_summary', '')}\n\n"
        'Configure GEMINI_API_KEY for a researched answer.\n'
    )


def _generate_with_gemini(key: str, prompt: str) -> str:
    from google import genai

    client = genai.Client(api_key=key)
    last_err: Exception | None = None
    for model in _model_candidates():
        try:
            result = client.models.generate_content(model=model, contents=prompt)
            body = (result.text or '').strip()
            if body.startswith('```'):
                lines = body.splitlines()
                # Drop opening fence and optional closing fence.
                body = '\n'.join(lines[1:] if not lines[-1].startswith('```') else lines[1:-1]).strip()
            if not body:
                raise RuntimeError(f'Empty response from Gemini model {model}')
            if model != _model_candidates()[0]:
                log.info('Gemini succeeded with fallback model %s', model)
            return body
        except Exception as e:
            last_err = e
            log.warning('Gemini model %s failed: %s', model, e)
            continue
    raise RuntimeError(f'Gemini direct generation failed: {last_err}') from last_err


async def execute(job, folder):
    mode = job['mode']
    idea = job['idea']
    folder = Path(folder)
    if mode in ('image', 'video'):
        raise RuntimeError(
            f'Direct {mode} generation is not configured; use Arena or configure a supported media provider.'
        )
    key = _gemini_key()
    if not key:
        # Only ship the offline placeholder when no key is configured at all.
        body = _offline_body(job, mode)
    else:
        prompt = job['arena_prompt'] + (
            '\nReturn ONLY a complete, standalone HTML document with inline CSS and JavaScript. '
            'It must be a real playable interactive experience (not a placeholder or stub). '
            'Include clear on-screen controls and a visible score or win state.'
            if mode == 'agent'
            else '\nReturn a detailed Markdown report.'
        )
        # Key is set: never silently substitute the offline starter — that misled phone previews.
        body = await asyncio.to_thread(_generate_with_gemini, key, prompt)
        if mode == 'agent' and 'Offline starter' in body and 'Configure GEMINI_API_KEY' in body:
            raise RuntimeError('Gemini returned the offline placeholder text unexpectedly')
    if mode == 'agent':
        p = folder / 'app.zip'
        with zipfile.ZipFile(p, 'w', zipfile.ZIP_DEFLATED) as z:
            z.writestr('index.html', body)
        return [p.name]
    p = folder / 'report.md'
    p.write_text(body, encoding='utf-8')
    (folder / 'report.json').write_text(
        json.dumps({'idea': idea, 'content': body}, ensure_ascii=False, indent=2),
        encoding='utf-8',
    )
    return ['report.md', 'report.json']
