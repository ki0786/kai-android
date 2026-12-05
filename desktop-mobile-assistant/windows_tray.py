"""Optional Windows per-user tray launcher; does not configure Tailscale or autostart."""
import json
import os
import socket
import subprocess
import sys
import threading
import time
import webbrowser
from pathlib import Path
from urllib.parse import urlsplit

from backend import config

ROOT=Path(__file__).resolve().parent
process=None
log_handle=None
lock=threading.Lock()

def valid_origin(url):
    try:
        p=urlsplit(url)
        return p.scheme=='https' and bool(p.hostname) and not p.username and not p.password and p.path in ('','/') and not p.query and not p.fragment
    except ValueError:return False

def tailscale_origin():
    try:
        result=subprocess.run(['tailscale','status','--json'],capture_output=True,text=True,timeout=5,check=True,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        data=json.loads(result.stdout);dns=data['Self']['DNSName'].rstrip('.').lower()
        if dns.endswith('.ts.net') and all(c.isalnum() or c in '.-' for c in dns):return 'https://'+dns
    except (OSError,subprocess.SubprocessError,ValueError,KeyError,TypeError):pass
    return ''

def dashboard_origin():
    if config.PUBLIC_BASE_URL:
        if not valid_origin(config.PUBLIC_BASE_URL):raise ValueError('PUBLIC_BASE_URL must be an HTTPS origin')
        return config.PUBLIC_BASE_URL.rstrip('/')
    return tailscale_origin() or f'http://127.0.0.1:{config.PORT}'

def python_exe():
    executable=Path(sys.executable)
    if executable.name.lower()=='pythonw.exe':
        console=executable.with_name('python.exe')
        if console.exists():return str(console)
    return str(executable)

def port_open():
    with socket.socket() as s:
        s.settimeout(.3)
        return s.connect_ex(('127.0.0.1',config.PORT))==0

def start_server():
    global process,log_handle
    with lock:
        if process and process.poll() is None:return 'Assistant server is already running.'
        if len(config.TOKEN)<24:raise ValueError('Set a random ACCESS_TOKEN of at least 24 characters in .env first.')
        if port_open():raise RuntimeError('Port is already in use. Refusing to attach to or stop an unknown server.')
        config.WORKSPACE.mkdir(parents=True,exist_ok=True)
        log_handle=(config.WORKSPACE/'assistant-server.log').open('a',encoding='utf-8')
        env=os.environ.copy();env['NO_TERMINAL_QR']='1'
        try:
            process=subprocess.Popen([python_exe(),'-m','uvicorn','backend.main:app','--host','127.0.0.1','--port',str(config.PORT),'--no-access-log'],cwd=str(ROOT),env=env,stdin=subprocess.DEVNULL,stdout=log_handle,stderr=subprocess.STDOUT,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        except Exception:
            log_handle.close();log_handle=None;raise
    # The UI stays responsive: menu callbacks run on the tray worker thread.
    for _ in range(40):
        if process.poll() is not None:raise RuntimeError('Server exited during startup. See workspace/assistant-server.log.')
        if port_open():return 'Assistant server started on localhost.'
        time.sleep(.25)
    raise RuntimeError('Server did not become ready. See workspace/assistant-server.log.')

def stop_server():
    global process,log_handle
    with lock:
        if process and process.poll() is None:
            process.terminate()
            try:process.wait(timeout=8)
            except subprocess.TimeoutExpired:process.kill();process.wait(timeout=5)
        process=None
        if log_handle:log_handle.close();log_handle=None

def emergency_stop():
    # Only send the token to the child we started, on loopback, with an explicit Origin.
    import httpx
    with lock:
        if not process or process.poll() is not None:raise RuntimeError('The tray-managed server is not running.')
    url=f'http://127.0.0.1:{config.PORT}'
    with httpx.Client(timeout=5,trust_env=False,follow_redirects=False) as client:
        response=client.post(url+'/api/local-emergency-stop',headers={'Origin':url,'X-Local-Access-Token':config.TOKEN})
        response.raise_for_status()

def show_qr(url):
    import tkinter as tk
    from PIL import ImageTk
    import qrcode
    window=tk.Tk();window.title('Assistant pairing QR — private');window.resizable(False,False)
    window.attributes('-topmost',True)
    tk.Label(window,text='Private pairing code: anyone who scans it can access your assistant.',wraplength=420).pack(padx=12,pady=10)
    image=qrcode.make(url+'/#pair='+config.TOKEN).convert('RGB').resize((360,360))
    photo=ImageTk.PhotoImage(image);label=tk.Label(window,image=photo);label.image=photo;label.pack(padx=12)
    tk.Label(window,text=url,wraplength=420).pack(pady=8)
    tk.Button(window,text='Close',command=window.destroy).pack(pady=8)
    window.mainloop()

def main():
    if os.name!='nt':raise SystemExit('The tray launcher is supported on Windows only.')
    import ctypes
    mutex=ctypes.windll.kernel32.CreateMutexW(None,False,'Local\\DesktopMobileAssistantTray')
    if ctypes.windll.kernel32.GetLastError()==183:raise SystemExit('Tray launcher is already running.')
    import pystray
    from PIL import Image,ImageDraw
    img=Image.new('RGB',(64,64),'#172132');draw=ImageDraw.Draw(img);draw.rounded_rectangle((4,4,60,60),radius=12,fill='#253b49');draw.text((24,18),'A',fill='#a9efcb')
    def notify(message):
        try:icon.notify(message,'Desktop & Mobile Assistant')
        except Exception:pass
    def guarded(fn):
        def action(icon,item):
            try:fn()
            except Exception as e:notify(str(e)[:250])
        return action
    def open_dashboard():
        url=dashboard_origin()
        if config.COOKIE_SECURE and url.startswith('http:'):raise ValueError('Secure cookies are enabled; set PUBLIC_BASE_URL or connect Tailscale first.')
        webbrowser.open(url+'/')
    def pairing():
        url=dashboard_origin()
        if url.startswith('http:'):raise ValueError('Phone pairing needs a reachable HTTPS URL. Start Tailscale Serve or set PUBLIC_BASE_URL.')
        threading.Thread(target=show_qr,args=(url,),daemon=True).start()
    def restart():stop_server();notify(start_server())
    def quit_app():stop_server();icon.stop()
    icon=pystray.Icon('desktop_assistant',img,'Desktop & Mobile Assistant',menu=pystray.Menu(
        pystray.MenuItem('Open Dashboard',guarded(open_dashboard),default=True),
        pystray.MenuItem('Show Pairing QR',guarded(pairing)),
        pystray.MenuItem('Restart Server',guarded(restart)),
        pystray.MenuItem('Emergency Stop',guarded(lambda:(emergency_stop(),notify('Emergency stop activated.')))),
        pystray.MenuItem('Quit',guarded(quit_app))))
    def setup(icon):
        icon.visible=True
        try:notify(start_server())
        except Exception as e:notify(str(e)[:250])
    try:icon.run(setup=setup)
    finally:
        stop_server()
        if mutex:ctypes.windll.kernel32.CloseHandle(mutex)

if __name__=='__main__':main()
