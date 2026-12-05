"""Backend-only sealed credentials. Never serialize plaintext or ciphertext to clients."""
import base64, re, os, time, uuid, threading, sqlite3, logging, traceback
from urllib.parse import urlsplit
from . import config, db, tools
try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC
    try: from cryptography.hazmat.primitives.kdf.argon2 import Argon2id
    except ImportError: Argon2id=None
except ImportError:
    AESGCM=None;Argon2id=None

HIGH_RISK={'pc_shell_command','mcp_write','vault_fill_submit'}
HANDLE=re.compile(r'[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}\Z')
_cache={};_retired={};_lock=threading.RLock();_cache_key=None
class Unavailable(Exception):pass

def ready():
    if AESGCM is None:raise Unavailable('Install cryptography to enable the sealed vault')
    if len(config.VAULT_MASTER_SECRET)<32:raise Unavailable('Set VAULT_MASTER_SECRET to a unique high-entropy value of at least 32 characters')

def domain(value):
    if not isinstance(value,str) or not value or len(value)>253 or value!=value.strip():raise ValueError('Invalid exact target domain')
    try:
        d=value.lower().rstrip('.').encode('idna').decode('ascii')
    except UnicodeError:raise ValueError('Invalid exact target domain')
    if not re.fullmatch(r'(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?',d):raise ValueError('Enter a domain only, without scheme, port or wildcard')
    return d

def derive(salt,algo):
    ready();password=config.VAULT_MASTER_SECRET.encode('utf-8')
    if algo=='argon2id-v1':
        if Argon2id is None:raise Unavailable('This vault needs cryptography with Argon2id support')
        return Argon2id(salt=salt,length=32,iterations=3,lanes=1,memory_cost=65536).derive(password)
    if algo=='pbkdf2-sha256-600000':return PBKDF2HMAC(algorithm=hashes.SHA256(),length=32,salt=salt,iterations=600000).derive(password)
    raise Unavailable('Unsupported vault key derivation algorithm')

def decrypt(row):
    try:return AESGCM(derive(base64.b64decode(row['salt_b64'],validate=True),row['kdf_algo'])).decrypt(base64.b64decode(row['nonce_b64'],validate=True),base64.b64decode(row['ciphertext_b64'],validate=True),row['handle'].encode()).decode('utf-8')
    except Unavailable:raise
    except Exception:raise Unavailable('Vault authentication failed; check the master secret and backup integrity') from None

def refresh():
    """Memory-only cache enables literal redaction without decrypting per log line."""
    global _cache_key,_cache,_retired
    ready()
    with _lock:
        with db.connect() as c:rows=c.execute('SELECT * FROM vault_secrets ORDER BY handle').fetchall()
        new={r['handle']:decrypt(r) for r in rows}
        if _cache_key!=(str(config.DB_PATH),config.VAULT_MASTER_SECRET):_retired={}
        _cache=new;_cache_key=(str(config.DB_PATH),config.VAULT_MASTER_SECRET)

def cached():
    with _lock:
        if _cache_key!=(str(config.DB_PATH),config.VAULT_MASTER_SECRET):refresh()
        return dict(_cache)

def redact_vault_secrets(text):
    if not isinstance(text,str):return text
    if not config.VAULT_MASTER_SECRET:
        try:
            with db.connect() as c:
                if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='vault_secrets'").fetchone() and c.execute('SELECT 1 FROM vault_secrets LIMIT 1').fetchone():return '[redaction unavailable]'
        except Exception:return '[redaction unavailable]'
        return text
    if AESGCM is None:return '[redaction unavailable]'
    try:secrets=cached()
    except Exception:return '[redaction unavailable]'
    with _lock:pairs=list(secrets.items())+list(_retired.items())
    for handle,value in sorted(pairs,key=lambda p:len(p[1]),reverse=True):
        if value:text=text.replace(value,'vault://'+handle.split('#',1)[0])
    if config.VAULT_MASTER_SECRET:text=text.replace(config.VAULT_MASTER_SECRET,'[vault master secret]')
    return text

def scrub(value):
    if isinstance(value,str):return redact_vault_secrets(value)
    if isinstance(value,list):return [scrub(x) for x in value]
    if isinstance(value,dict):return {redact_vault_secrets(str(k)):scrub(v) for k,v in value.items()}
    return value

def metadata():
    ready()
    with db.connect() as c:return [dict(r) for r in c.execute('SELECT handle,label,category,target_domain,created_at,updated_at FROM vault_secrets ORDER BY label')]

def store(handle,label,category,target_domain,value):
    ready()
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not isinstance(handle,str) or not HANDLE.fullmatch(handle) or not isinstance(value,str) or not 8<=len(value)<=4096:raise ValueError('Invalid handle or secret (8–4096 characters)')
    if not isinstance(label,str) or not 1<=len(label)<=120 or not isinstance(category,str) or len(category)>80:raise ValueError('Invalid credential metadata')
    target_domain=domain(target_domain)
    if any(value in x or config.VAULT_MASTER_SECRET in x for x in (handle,label,category,target_domain)):raise ValueError('Secret cannot appear in credential metadata')
    # Refuse to add if current ciphertext cannot be authenticated.
    existing=cached()
    if any(v and any(v in m for m in (handle,label,category,target_domain)) for v in existing.values()):raise ValueError('A stored secret cannot appear in credential metadata')
    salt=os.urandom(16);nonce=os.urandom(12);algo='argon2id-v1' if Argon2id else 'pbkdf2-sha256-600000'
    ciphertext=AESGCM(derive(salt,algo)).encrypt(nonce,value.encode('utf-8'),handle.encode());now=time.time()
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        c.execute('INSERT INTO vault_secrets VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(handle) DO UPDATE SET label=excluded.label,category=excluded.category,target_domain=excluded.target_domain,kdf_algo=excluded.kdf_algo,salt_b64=excluded.salt_b64,nonce_b64=excluded.nonce_b64,ciphertext_b64=excluded.ciphertext_b64,updated_at=excluded.updated_at',(uuid.uuid4().hex,handle,label,category,target_domain,algo,base64.b64encode(salt).decode(),base64.b64encode(nonce).decode(),base64.b64encode(ciphertext).decode(),now,now))
    with _lock:
        if handle in _cache and _cache[handle]!=value:_retired[handle+'#'+uuid.uuid4().hex]=_cache[handle]
        _cache[handle]=value
    from . import system_ops
    system_ops.audit('user','vault_secret_write','vault://'+handle,'saved');return {'handle':'vault://'+handle}

def delete(handle):
    ready()
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not HANDLE.fullmatch(handle):raise ValueError('Invalid handle')
    with db.connect() as c:
        if not c.execute('DELETE FROM vault_secrets WHERE handle=?',(handle,)).rowcount:raise LookupError('Handle not found')
    # Keep removed value redacted for the lifetime of this process; it may be in existing logs.
    from . import system_ops
    system_ops.audit('user','vault_secret_delete','vault://'+handle,'deleted')

def resolve(reference,url):
    ready()
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not isinstance(reference,str) or not reference.startswith('vault://') or not HANDLE.fullmatch(reference[8:]):raise ValueError('Invalid vault handle')
    p=urlsplit(url)
    if p.scheme!='https' or not p.hostname or p.username or p.password:raise ValueError('Credentials require an HTTPS target')
    with db.connect() as c:r=c.execute('SELECT * FROM vault_secrets WHERE handle=?',(reference[8:],)).fetchone()
    if not r or domain(p.hostname)!=r['target_domain']:raise PermissionError('Vault target domain mismatch or handle not found')
    return decrypt(r)

def policies():
    with db.connect() as c:items={r['action_key']:dict(r) for r in c.execute('SELECT action_key,mode,max_auto_per_hour,updated_at FROM trust_policies')}
    for key in HIGH_RISK:items.setdefault(key,{'action_key':key,'mode':'ask_every_time','max_auto_per_hour':0,'updated_at':0})
    return sorted(items.values(),key=lambda x:x['action_key'])

def set_policy(key,mode,limit):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not isinstance(key,str) or not re.fullmatch(r'[a-z][a-z0-9_]{0,63}',key) or mode not in ('ask_every_time','allow_always','deny') or type(limit)!=int or not 0<=limit<=60:raise ValueError('Invalid policy')
    if mode=='allow_always' and (key!='copilot_feedback' or limit<1):raise ValueError('Automatic trust is limited to copilot_feedback with a positive hourly limit; all other actions require approval or may be denied')
    with db.connect() as c:c.execute('INSERT INTO trust_policies VALUES(?,?,?,?,?) ON CONFLICT(action_key) DO UPDATE SET mode=excluded.mode,max_auto_per_hour=excluded.max_auto_per_hour,updated_at=excluded.updated_at',(uuid.uuid4().hex,key,mode,limit,time.time()))
    from . import system_ops
    system_ops.audit('user','trust_policy',key,mode,{'max_auto_per_hour':limit})

def enforce(action):
    key={'command':'pc_shell_command','mcp_tool':'mcp_write','vault_fill_submit':'vault_fill_submit'}.get(action,action)
    try:
        with db.connect() as c:r=c.execute('SELECT mode FROM trust_policies WHERE action_key=?',(key,)).fetchone()
    except sqlite3.OperationalError as e:
        if 'no such table' in str(e):return  # During first-run initialization: always ask.
        raise
    if r and r['mode']=='deny':raise PermissionError('Trust policy denies this action')

class RedactionFilter(logging.Filter):
    def filter(self,record):
        try:
            # Uvicorn's access formatter reads the original 5-tuple after filters run.
            if record.name=='uvicorn.access' and isinstance(record.args,tuple) and len(record.args)==5:
                record.args=tuple(redact_vault_secrets(a) if isinstance(a,str) else a for a in record.args)
                return True
            msg=record.getMessage()
            if record.exc_info:msg+='\n'+''.join(traceback.format_exception(*record.exc_info))
            if record.stack_info:msg+='\n'+record.stack_info
            record.msg=redact_vault_secrets(msg);record.args=();record.exc_info=None;record.exc_text=None;record.stack_info=None
        except Exception:
            record.msg='[redaction unavailable]';record.args=();record.exc_info=None;record.exc_text=None;record.stack_info=None
        return True

def install_log_filter():
    for logger in [logging.getLogger(),logging.getLogger('uvicorn'),logging.getLogger('uvicorn.error'),logging.getLogger('uvicorn.access')]:
        for handler in logger.handlers:
            if not any(isinstance(f,RedactionFilter) for f in handler.filters):handler.addFilter(RedactionFilter())

def consume_auto(action):
    """Only preapproved low-risk feedback may bypass a per-click approval."""
    if action!='copilot_feedback' or tools.stopped:return False
    now=time.time()
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        row=c.execute('SELECT mode,max_auto_per_hour FROM trust_policies WHERE action_key=?',(action,)).fetchone()
        if not row or row['mode']!='allow_always' or row['max_auto_per_hour']<1:return False
        if c.execute("SELECT value FROM bot_state WHERE key='queue_stop'").fetchone() and c.execute("SELECT value FROM bot_state WHERE key='queue_stop'").fetchone()[0]=='1':return False
        count=c.execute('SELECT count(*) FROM trust_auto_events WHERE action_key=? AND created_at>?',(action,now-3600)).fetchone()[0]
        if count>=row['max_auto_per_hour']:return False
        c.execute('INSERT INTO trust_auto_events VALUES(?,?,?)',(uuid.uuid4().hex,action,now))
        c.execute("INSERT INTO audit_log(actor,action,target,status,details_json,created_at) VALUES('policy','trust_auto',?,'approved','{}',?)",(action,now))
    return True

def has_records():
    try:
        with db.connect() as c:
            if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='vault_secrets'").fetchone():return False
            return bool(c.execute('SELECT 1 FROM vault_secrets LIMIT 1').fetchone())
    except Exception:return True  # Fail closed if the vault status cannot be checked.
