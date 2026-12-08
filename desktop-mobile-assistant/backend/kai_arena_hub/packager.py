"""Safe zip extraction and preview discovery (Windows-aware zip-slip hardening)."""
from __future__ import annotations

import html
import json
import os
import shutil
import stat
import zipfile
from pathlib import Path


def safe_path(root, name):
    """Resolve name under root; reject absolute, drive, null, and parent escapes."""
    root = Path(root).resolve()
    raw = str(name)
    if '\x00' in raw:
        raise ValueError('Unsafe path')
    normalized = raw.replace('\\', '/')
    if normalized.startswith('/') or normalized.startswith('//'):
        raise ValueError('Unsafe path')
    candidate = Path(normalized)
    if candidate.is_absolute() or getattr(candidate, 'drive', ''):
        raise ValueError('Unsafe path')
    parts = []
    for part in candidate.parts:
        if part in ('', '.', '/'):
            continue
        if part == '..' or part.endswith(':'):
            raise ValueError('Unsafe path')
        parts.append(part)
    target = root.joinpath(*parts).resolve() if parts else root
    try:
        target.relative_to(root)
    except ValueError as e:
        raise ValueError('Path escapes workspace') from e
    return target


def extract_zip(path, destination):
    destination = Path(destination)
    destination.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path) as z:
        infos = z.infolist()
        if len(infos) > 2000 or sum(x.file_size for x in infos) > 200_000_000:
            raise ValueError('Archive too large')
        for info in infos:
            # Zip always uses forward slashes; still reject Windows drive / UNC / parent.
            name = info.filename.replace('\\', '/')
            if not name or name.endswith('/'):
                if name:
                    safe_path(destination, name.rstrip('/')).mkdir(parents=True, exist_ok=True)
                continue
            target = safe_path(destination, name)
            if stat.S_ISLNK(info.external_attr >> 16):
                raise ValueError('Symlinks forbidden')
            target.parent.mkdir(parents=True, exist_ok=True)
            with z.open(info) as src, target.open('wb') as dst:
                shutil.copyfileobj(src, dst)


def find_preview(root):
    root = Path(root)
    candidates = [root / 'dist' / 'index.html', root / 'build' / 'index.html', root / 'index.html']
    candidates += sorted(root.glob('*/dist/index.html')) + sorted(root.glob('*/index.html'))
    return next((p.parent for p in candidates if p.is_file()), None)


def _shell_html(title: str, body_inner: str) -> str:
    safe_title = html.escape((title or 'Arena preview').strip()[:80] or 'Arena preview')
    return (
        '<!doctype html><html lang="en"><head><meta charset="utf-8"/>'
        '<meta name="viewport" content="width=device-width,initial-scale=1"/>'
        f'<title>{safe_title}</title>'
        '<style>'
        'body{margin:0;background:#0f172a;color:#f8fafc;font:17px/1.5 system-ui,Segoe UI,sans-serif;'
        'padding:1.25rem;max-width:44rem;margin-inline:auto}'
        'h1{font-size:1.25rem;margin:0 0 .75rem}'
        'pre{white-space:pre-wrap;word-break:break-word;background:#1e293b;padding:1rem;'
        'border-radius:12px;overflow:auto}'
        'img,video{max-width:100%;height:auto;border-radius:12px;display:block;margin:.75rem 0}'
        'p.meta{opacity:.75;font-size:.9rem;margin:0 0 1rem}'
        '</style></head><body>'
        f'<h1>{safe_title}</h1>'
        f'{body_inner}'
        '</body></html>'
    )


def write_text_preview(job_dir: Path, markdown: str, title: str = 'Text result') -> Path:
    """Public HTML render of text markdown (no Bearer) under preview/index.html."""
    from .text_clean import clean_arena_text

    preview = Path(job_dir) / 'preview'
    preview.mkdir(parents=True, exist_ok=True)
    cleaned = clean_arena_text(markdown or '') or (markdown or '')
    body = f'<p class="meta">Text result</p><pre>{html.escape(cleaned)}</pre>'
    (preview / 'index.html').write_text(_shell_html(title, body), encoding='utf-8')
    return preview


def find_text_markdown(job_dir: Path, files: list[str] | None = None) -> Path | None:
    """Pick the primary text-like markdown artifact for public HTML preview.

    Prefers response.md (Arena CDP), then report.md (direct/CDP-fallback), then the
    first listed *.md file that exists on disk (excluding nested paths under preview/).
    """
    job_dir = Path(job_dir)
    preferred = ('response.md', 'report.md')
    for name in preferred:
        candidate = job_dir / name
        if candidate.is_file():
            return candidate

    for name in files or []:
        lower = str(name).replace('\\', '/').lower()
        if not lower.endswith('.md'):
            continue
        if lower.startswith('preview/') or '/preview/' in lower:
            continue
        try:
            candidate = safe_path(job_dir, name)
        except ValueError:
            continue
        if candidate.is_file():
            return candidate
    return None


def write_media_preview(job_dir: Path, files: list[str], title: str = 'Media result') -> Path | None:
    """Copy image/video artifacts into preview/ and write a public HTML wrapper."""
    job_dir = Path(job_dir)
    media = [
        name
        for name in files or []
        if str(name).lower().endswith(('.png', '.jpg', '.jpeg', '.webp', '.mp4'))
    ]
    if not media:
        return None
    preview = job_dir / 'preview'
    preview.mkdir(parents=True, exist_ok=True)
    parts = ['<p class="meta">Media result</p>']
    for name in media:
        src = job_dir / name
        if not src.is_file():
            continue
        dest_name = Path(name).name
        dest = preview / dest_name
        if src.resolve() != dest.resolve():
            shutil.copy2(src, dest)
        lower = dest_name.lower()
        safe = html.escape(dest_name)
        if lower.endswith('.mp4'):
            parts.append(f'<video controls playsinline src="{safe}"></video>')
        else:
            parts.append(f'<img alt="{safe}" src="{safe}"/>')
    if len(parts) == 1:
        return None
    (preview / 'index.html').write_text(_shell_html(title, ''.join(parts)), encoding='utf-8')
    return preview


def ensure_public_preview(job_dir: Path, job: dict) -> str | None:
    """Ensure preview/index.html exists for phone browsers. Returns relative preview_dir or None.

    Agent/zip jobs keep extracted playable HTML. Text/image/video get a readable public page
    so Open Preview never hits Bearer-only /api/.../download. Text artifacts may be
    response.md, report.md (direct fallback), or another primary *.md listed in files.
    """
    job_dir = Path(job_dir)
    existing = job.get('preview_dir')
    if existing:
        index = job_dir / existing / 'index.html'
        if index.is_file():
            return str(existing)

    mode = (job.get('mode') or job.get('detected_mode') or '').lower()
    files = list(job.get('files') or [])
    title = (job.get('idea') or 'Arena result').strip()[:80] or 'Arena result'

    # Prefer existing extracted agent preview discovery.
    extracted = job_dir / 'preview'
    found = find_preview(extracted) if extracted.is_dir() else None
    if found and (found / 'index.html').is_file():
        return str(found.relative_to(job_dir))

    md = find_text_markdown(job_dir, files)
    has_zip = any(str(f).lower().endswith('.zip') for f in files)
    if md is not None and (mode in ('text', 'copy', 'auto', '') or md.suffix.lower() == '.md'):
        # Text (and mixed) jobs: HTML from markdown beats empty agent folder.
        if mode != 'agent' or not has_zip:
            write_text_preview(job_dir, md.read_text(encoding='utf-8', errors='replace'), title)
            return 'preview'

    media_dir = write_media_preview(job_dir, files, title)
    if media_dir is not None:
        return 'preview'

    if md is not None:
        write_text_preview(job_dir, md.read_text(encoding='utf-8', errors='replace'), title)
        return 'preview'
    return None


def save_manifest(folder, job):
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    temp = folder / 'manifest.tmp'
    temp.write_text(json.dumps(job, indent=2, ensure_ascii=False), encoding='utf-8')
    os.replace(temp, folder / 'manifest.json')
