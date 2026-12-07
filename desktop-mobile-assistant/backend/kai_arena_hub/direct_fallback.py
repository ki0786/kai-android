"""Headless fallback. No synthetic media is misrepresented as a generated image/video."""
from __future__ import annotations

import asyncio
import html
import json
import os
import zipfile
from pathlib import Path


def _gemini_key() -> str:
    return (os.getenv('GEMINI_API_KEY') or '').strip()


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
        body = _offline_body(job, mode)
    else:
        try:
            from google import genai

            client = genai.Client(api_key=key)
            prompt = job['arena_prompt'] + (
                '\nReturn ONLY a complete, standalone HTML document with inline CSS and JavaScript.'
                if mode == 'agent'
                else '\nReturn a detailed Markdown report.'
            )
            result = await asyncio.to_thread(
                client.models.generate_content,
                model=os.getenv('GEMINI_MODEL', 'gemini-2.5-flash'),
                contents=prompt,
            )
            body = (result.text or '').strip()
            if body.startswith('```'):
                body = '\n'.join(body.splitlines()[1:-1])
            if not body:
                raise RuntimeError('Empty response from Gemini')
        except Exception:
            # Invalid key / quota / network: never fail the job when offline starter works.
            body = _offline_body(job, mode)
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
