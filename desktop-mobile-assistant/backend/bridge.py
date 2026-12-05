import asyncio
import json
import os
import shutil
import time
import uuid
from pathlib import Path
from watchdog.events import FileSystemEventHandler
from watchdog.observers import Observer
from . import config

STATE = config.WORKSPACE / '.ingested.json'
INCOMPLETE = ('.crdownload', '.part', '.tmp', '.opdownload')
# Serialize state writes and duplicate checks across watcher and startup tasks.
_lock = None
_active = set()
_tasks = set()

def eligible(path):
    return not path.name.lower().endswith(INCOMPLETE) and not path.name.startswith('.') and not path.is_symlink() and path.parent.resolve() == config.INBOX.resolve()

def load_state():
    try:
        data = json.loads(STATE.read_text(encoding='utf-8'))
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError): return {}

def save_state(data):
    tmp = STATE.with_name('.ingested-' + uuid.uuid4().hex + '.tmp')
    try:
        tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding='utf-8')
        os.replace(tmp, STATE)
    finally: tmp.unlink(missing_ok=True)

async def ingest(path, broadcast):
    path = Path(path)
    key = str(path)
    if key in _active: return
    _active.add(key)
    try:
        if not eligible(path): return
        previous, stable = None, 0
        for _ in range(120):
            try:
                if not eligible(path) or not path.is_file(): return
                st = path.stat()
                current = (st.st_size, st.st_mtime_ns)
            except OSError: return
            stable = stable + 1 if current == previous and st.st_size > 0 else 0
            previous = current
            if stable >= 2: break
            await asyncio.sleep(1)
        else: return
        async with _lock:
            if not eligible(path) or not path.is_file(): return
            st = path.stat()
            fingerprint = {'size': st.st_size, 'mtime_ns': st.st_mtime_ns}
            if st.st_size == 0 or (st.st_size, st.st_mtime_ns) != current: return
            state = load_state()
            if state.get(path.name) == fingerprint: return
            dest = config.OUTPUTS / (uuid.uuid4().hex[:8] + '_' + path.name)
            try:
                await asyncio.to_thread(shutil.copyfile, path, dest)
                after = path.stat()
                if (after.st_size, after.st_mtime_ns) != current:
                    dest.unlink(missing_ok=True)
                    return
                state[path.name] = fingerprint
                save_state(state)
            except Exception:
                dest.unlink(missing_ok=True)
                raise
        await broadcast({'type':'new_output', 'name':dest.name, 'size':fingerprint['size']})
    except (OSError, ValueError):
        return
    finally: _active.discard(key)

def schedule(path, broadcast):
    task = asyncio.create_task(ingest(path, broadcast))
    _tasks.add(task)
    task.add_done_callback(_tasks.discard)

class Handler(FileSystemEventHandler):
    def __init__(self, loop, broadcast): self.loop, self.broadcast = loop, broadcast
    def submit(self, path): self.loop.call_soon_threadsafe(schedule, path, self.broadcast)
    def on_created(self, event):
        if not event.is_directory: self.submit(event.src_path)
    def on_modified(self, event):
        if not event.is_directory: self.submit(event.src_path)
    def on_moved(self, event):
        if not event.is_directory: self.submit(event.dest_path)

def start(loop, broadcast):
    global _lock
    _lock = asyncio.Lock()
    observer = Observer()
    observer.schedule(Handler(loop, broadcast), str(config.INBOX), recursive=False)
    observer.start()
    # Schedule after observer starts so events are not missed during scanning.
    for path in config.INBOX.iterdir(): schedule(path, broadcast)
    return observer

async def shutdown():
    for task in list(_tasks): task.cancel()
    if _tasks: await asyncio.gather(*list(_tasks), return_exceptions=True)
