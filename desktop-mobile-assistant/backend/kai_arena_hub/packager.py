"""Safe zip extraction and preview discovery (Windows-aware zip-slip hardening)."""
from __future__ import annotations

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


def save_manifest(folder, job):
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    temp = folder / 'manifest.tmp'
    temp.write_text(json.dumps(job, indent=2, ensure_ascii=False), encoding='utf-8')
    os.replace(temp, folder / 'manifest.json')
