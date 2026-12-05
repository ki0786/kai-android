"""SQLite persistence; each operation has its own short-lived connection."""
import sqlite3
import json
from contextlib import contextmanager
import time
import uuid
from . import config

SCHEMA = '''
CREATE TABLE IF NOT EXISTS ops_review_surfaces(id TEXT PRIMARY KEY,source_type TEXT NOT NULL,source_id TEXT NOT NULL,document_json TEXT NOT NULL,status TEXT NOT NULL,created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS visual_qa_reports(id TEXT PRIMARY KEY,title TEXT NOT NULL,order_id TEXT NOT NULL DEFAULT '',reference_image_path TEXT NOT NULL,actual_image_path TEXT NOT NULL,match_score_pct REAL NOT NULL,verdict TEXT NOT NULL,report_json TEXT NOT NULL,output_path TEXT NOT NULL DEFAULT '',created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS ambient_recordings(id TEXT PRIMARY KEY,title TEXT NOT NULL,context_type TEXT NOT NULL,audio_path TEXT NOT NULL,duration_sec REAL NOT NULL DEFAULT 0,transcript TEXT NOT NULL,extracted_json TEXT NOT NULL,surface_id TEXT NOT NULL DEFAULT '',status TEXT NOT NULL,created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS ops_calendar_items(id TEXT PRIMARY KEY,title TEXT NOT NULL,item_type TEXT NOT NULL,event_date TEXT NOT NULL,start_time TEXT NOT NULL DEFAULT '',end_time TEXT NOT NULL DEFAULT '',linked_table TEXT NOT NULL DEFAULT '',linked_id TEXT NOT NULL DEFAULT '',priority TEXT NOT NULL DEFAULT 'normal',notes TEXT NOT NULL DEFAULT '',status TEXT NOT NULL DEFAULT 'open',created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS personal_private_threads(thread_id TEXT PRIMARY KEY REFERENCES threads(id) ON DELETE CASCADE,created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS personal_workout_sessions(id TEXT PRIMARY KEY,plan_id TEXT REFERENCES workout_plans(id),session_date TEXT NOT NULL,title TEXT NOT NULL,duration_min INTEGER NOT NULL DEFAULT 0,status TEXT NOT NULL,notes TEXT NOT NULL DEFAULT '',created_at REAL NOT NULL,completed_at REAL);
CREATE TABLE IF NOT EXISTS personal_workout_sets(id TEXT PRIMARY KEY,session_id TEXT NOT NULL REFERENCES personal_workout_sessions(id),exercise_name TEXT NOT NULL,set_number INTEGER NOT NULL,reps INTEGER NOT NULL,weight_kg TEXT NOT NULL,rpe TEXT NOT NULL,completed INTEGER NOT NULL DEFAULT 1,created_at REAL NOT NULL,UNIQUE(session_id,exercise_name,set_number));
CREATE TABLE IF NOT EXISTS personal_transactions(id TEXT PRIMARY KEY,fingerprint TEXT NOT NULL UNIQUE,txn_date TEXT NOT NULL,narration TEXT NOT NULL,merchant TEXT NOT NULL,payment_mode TEXT NOT NULL,direction TEXT NOT NULL,amount_inr TEXT NOT NULL,balance_inr TEXT NOT NULL,category TEXT NOT NULL,is_recurring INTEGER NOT NULL DEFAULT 0,recurring_type TEXT NOT NULL DEFAULT 'none',account_label TEXT NOT NULL,source_file TEXT NOT NULL,created_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS personal_transactions_date ON personal_transactions(txn_date);
CREATE TABLE IF NOT EXISTS personal_budgets(id TEXT PRIMARY KEY,category TEXT NOT NULL UNIQUE,monthly_limit_inr TEXT NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS vault_secrets(id TEXT PRIMARY KEY,handle TEXT NOT NULL UNIQUE,label TEXT NOT NULL,category TEXT NOT NULL,target_domain TEXT NOT NULL,kdf_algo TEXT NOT NULL,salt_b64 TEXT NOT NULL,nonce_b64 TEXT NOT NULL,ciphertext_b64 TEXT NOT NULL,created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS trust_policies(id TEXT PRIMARY KEY,action_key TEXT NOT NULL UNIQUE,mode TEXT NOT NULL CHECK(mode IN ('ask_every_time','allow_always','deny')),max_auto_per_hour INTEGER NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS trust_auto_events(id TEXT PRIMARY KEY,action_key TEXT NOT NULL,created_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS trust_auto_lookup ON trust_auto_events(action_key,created_at);
CREATE TABLE IF NOT EXISTS demo_recordings(id TEXT PRIMARY KEY,title TEXT NOT NULL,start_url TEXT NOT NULL,steps_json TEXT NOT NULL DEFAULT '[]',compiled_routine_id TEXT NOT NULL DEFAULT '',compiled_skill_slug TEXT NOT NULL DEFAULT '',status TEXT NOT NULL,created_at REAL NOT NULL,finished_at REAL);
CREATE TABLE IF NOT EXISTS copilot_feedback(id TEXT PRIMARY KEY,app_pattern TEXT NOT NULL,kind TEXT NOT NULL,decision TEXT NOT NULL,created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS copilot_suggestions(id TEXT PRIMARY KEY,app_pattern TEXT NOT NULL,kind TEXT NOT NULL,message TEXT NOT NULL,status TEXT NOT NULL,created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS copilot_settings(id INTEGER PRIMARY KEY CHECK(id=1),enabled INTEGER NOT NULL,exclude_keywords TEXT NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS saved_reels(id TEXT PRIMARY KEY,url TEXT UNIQUE NOT NULL,shortcode TEXT NOT NULL DEFAULT '',creator_handle TEXT NOT NULL DEFAULT '',collection_name TEXT NOT NULL DEFAULT '',saved_at REAL,caption TEXT NOT NULL DEFAULT '',category TEXT NOT NULL DEFAULT 'general',status TEXT NOT NULL DEFAULT 'indexed_metadata',title TEXT NOT NULL DEFAULT '',summary TEXT NOT NULL DEFAULT '',transcript TEXT NOT NULL DEFAULT '',visual_notes TEXT NOT NULL DEFAULT '',structured_json TEXT NOT NULL DEFAULT '{}',local_media_path TEXT NOT NULL DEFAULT '',thumbnail_path TEXT NOT NULL DEFAULT '',watchlist_status TEXT NOT NULL DEFAULT '',error TEXT NOT NULL DEFAULT '',created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS saved_reels_filter ON saved_reels(category,status,updated_at);
CREATE TABLE IF NOT EXISTS reel_tools_catalog(id TEXT PRIMARY KEY,reel_id TEXT NOT NULL REFERENCES saved_reels(id) ON DELETE CASCADE,tool_name TEXT NOT NULL,tool_type TEXT NOT NULL,pricing_tier TEXT NOT NULL,reference_url TEXT NOT NULL,what_it_does TEXT NOT NULL,value_for_user TEXT NOT NULL,created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS workout_plans(id TEXT PRIMARY KEY,name TEXT NOT NULL,goal TEXT NOT NULL,days_per_week INTEGER NOT NULL,source_reel_ids_json TEXT NOT NULL,plan_markdown TEXT NOT NULL,plan_json TEXT NOT NULL,created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS reel_fetch_daily(day TEXT PRIMARY KEY,attempts INTEGER NOT NULL,last_fetch REAL NOT NULL);
CREATE TABLE IF NOT EXISTS queue_external_runs(id TEXT PRIMARY KEY,kind TEXT NOT NULL,title TEXT NOT NULL,status TEXT NOT NULL,created_at REAL NOT NULL,finished_at REAL);
CREATE TABLE IF NOT EXISTS skill_proposals(id TEXT PRIMARY KEY,skill_slug TEXT NOT NULL,base_version INTEGER NOT NULL,proposed_markdown TEXT NOT NULL,diff_text TEXT NOT NULL,evidence_json TEXT NOT NULL,verification_json TEXT NOT NULL,status TEXT NOT NULL,created_at REAL NOT NULL,reviewed_at REAL);
CREATE TABLE IF NOT EXISTS skill_versions(id TEXT PRIMARY KEY,skill_slug TEXT NOT NULL,version INTEGER NOT NULL,markdown_content TEXT NOT NULL,created_at REAL NOT NULL,UNIQUE(skill_slug,version));
CREATE TABLE IF NOT EXISTS skill_feedback(id TEXT PRIMARY KEY,thread_id TEXT NOT NULL,message_id INTEGER NOT NULL,rating TEXT NOT NULL,correction TEXT NOT NULL DEFAULT '',created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS chat_skill_policy(message_id INTEGER PRIMARY KEY,allowed_json TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS mission_skill_policy(mission_id TEXT PRIMARY KEY,skill_slugs TEXT NOT NULL,allowed_json TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS ui_surfaces(id TEXT PRIMARY KEY,thread_id TEXT NOT NULL,message_id INTEGER NOT NULL,document_json TEXT NOT NULL,created_at REAL NOT NULL,updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS ui_surface_results(surface_id TEXT PRIMARY KEY,result_json TEXT NOT NULL DEFAULT '{}');
CREATE INDEX IF NOT EXISTS ui_surfaces_message ON ui_surfaces(message_id);
CREATE TABLE IF NOT EXISTS task_jobs(id TEXT PRIMARY KEY, job_type TEXT NOT NULL, ref_id TEXT NOT NULL, title TEXT NOT NULL, status TEXT NOT NULL, priority INTEGER NOT NULL DEFAULT 0, worker_id TEXT NOT NULL DEFAULT '', lease_expires_at REAL NOT NULL DEFAULT 0, attempt INTEGER NOT NULL DEFAULT 0, max_attempts INTEGER NOT NULL DEFAULT 3, next_run_at REAL NOT NULL DEFAULT 0, checkpoint_json TEXT NOT NULL DEFAULT '{}', idempotency_key TEXT NOT NULL UNIQUE, last_error TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, updated_at REAL NOT NULL, finished_at REAL);
CREATE TABLE IF NOT EXISTS task_checkpoints(id TEXT PRIMARY KEY, job_id TEXT NOT NULL REFERENCES task_jobs(id) ON DELETE CASCADE, step_key TEXT NOT NULL, step_index INTEGER NOT NULL, side_effect_class TEXT NOT NULL, idempotency_key TEXT NOT NULL UNIQUE, status TEXT NOT NULL, state_json TEXT NOT NULL DEFAULT '{}', output_preview TEXT NOT NULL DEFAULT '', error TEXT NOT NULL DEFAULT '', attempts INTEGER NOT NULL DEFAULT 0, updated_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS task_checkpoints_job ON task_checkpoints(job_id,step_index);
CREATE TABLE IF NOT EXISTS task_logs(id INTEGER PRIMARY KEY AUTOINCREMENT,job_id TEXT NOT NULL REFERENCES task_jobs(id) ON DELETE CASCADE, level TEXT NOT NULL, message TEXT NOT NULL, details_json TEXT NOT NULL DEFAULT '{}', created_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS task_jobs_claim ON task_jobs(status,next_run_at,priority,created_at);
CREATE TABLE IF NOT EXISTS research_jobs(id TEXT PRIMARY KEY, topic TEXT NOT NULL, depth TEXT NOT NULL, queries_json TEXT NOT NULL DEFAULT '[]', sources_json TEXT NOT NULL DEFAULT '[]', report_md TEXT NOT NULL DEFAULT '', output_path TEXT NOT NULL DEFAULT '', status TEXT NOT NULL, error TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, finished_at REAL);
CREATE TABLE IF NOT EXISTS agent_missions(id TEXT PRIMARY KEY, goal TEXT NOT NULL, status TEXT NOT NULL, plan_json TEXT NOT NULL DEFAULT '[]', final_summary TEXT NOT NULL DEFAULT '', deliverables_json TEXT NOT NULL DEFAULT '[]', error TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, updated_at REAL NOT NULL, finished_at REAL);
CREATE TABLE IF NOT EXISTS agent_steps(id TEXT PRIMARY KEY, mission_id TEXT NOT NULL REFERENCES agent_missions(id) ON DELETE CASCADE, step_index INTEGER NOT NULL, title TEXT NOT NULL, tool_name TEXT NOT NULL, args_json TEXT NOT NULL, requires_approval INTEGER NOT NULL, status TEXT NOT NULL, output_preview TEXT NOT NULL DEFAULT '', artifact_path TEXT NOT NULL DEFAULT '', error TEXT NOT NULL DEFAULT '', started_at REAL, finished_at REAL);
CREATE INDEX IF NOT EXISTS agent_steps_mission ON agent_steps(mission_id,step_index);
CREATE TABLE IF NOT EXISTS routines(id TEXT PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL, trigger_type TEXT NOT NULL, trigger_config_json TEXT NOT NULL, steps_json TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 0, next_run REAL NOT NULL DEFAULT 0, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS routine_runs(id TEXT PRIMARY KEY, routine_id TEXT NOT NULL REFERENCES routines(id), status TEXT NOT NULL, trigger_source TEXT NOT NULL, current_step INTEGER NOT NULL DEFAULT 0, step_logs_json TEXT NOT NULL DEFAULT '[]', output_path TEXT NOT NULL DEFAULT '', error TEXT NOT NULL DEFAULT '', started_at REAL NOT NULL, finished_at REAL);
CREATE INDEX IF NOT EXISTS routine_runs_started ON routine_runs(started_at DESC);
CREATE TABLE IF NOT EXISTS inbox_processed(filepath TEXT PRIMARY KEY, mtime REAL NOT NULL, size INTEGER NOT NULL, processed_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS memory_vault(id TEXT PRIMARY KEY, category TEXT NOT NULL, fact_key TEXT NOT NULL, content TEXT NOT NULL, source TEXT NOT NULL, pinned INTEGER NOT NULL DEFAULT 0, approved INTEGER NOT NULL DEFAULT 1, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS audit_log(id INTEGER PRIMARY KEY AUTOINCREMENT, actor TEXT NOT NULL, action TEXT NOT NULL, target TEXT NOT NULL, status TEXT NOT NULL, details_json TEXT NOT NULL, created_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS audit_log_created ON audit_log(created_at DESC);
CREATE TABLE IF NOT EXISTS driving_settings(id INTEGER PRIMARY KEY CHECK(id=1), enabled INTEGER NOT NULL DEFAULT 0, auto_reply_template TEXT NOT NULL, vip_numbers_json TEXT NOT NULL DEFAULT '[]', repeat_caller_window_sec INTEGER NOT NULL DEFAULT 180, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS driving_events(id INTEGER PRIMARY KEY AUTOINCREMENT, event_type TEXT NOT NULL, sender_name TEXT NOT NULL DEFAULT '', sender_number TEXT NOT NULL DEFAULT '', app_source TEXT NOT NULL DEFAULT '', message_text TEXT NOT NULL DEFAULT '', urgency TEXT NOT NULL, spoken_summary TEXT NOT NULL DEFAULT '', auto_replied INTEGER NOT NULL DEFAULT 0, created_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS driving_events_number_time ON driving_events(event_type,sender_number,created_at);
CREATE TABLE IF NOT EXISTS cloud_daily(day TEXT NOT NULL, provider TEXT NOT NULL, attempts INTEGER NOT NULL, PRIMARY KEY(day,provider));
CREATE TABLE IF NOT EXISTS biz_leads(id TEXT PRIMARY KEY, customer_name TEXT NOT NULL, phone TEXT NOT NULL, inquiry_item TEXT NOT NULL, notes TEXT NOT NULL, budget_inr TEXT NOT NULL, follow_up_date TEXT NOT NULL, status TEXT NOT NULL, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS biz_orders(id TEXT PRIMARY KEY, order_code TEXT NOT NULL UNIQUE, customer_name TEXT NOT NULL, phone TEXT NOT NULL, item_summary TEXT NOT NULL, subtotal_inr TEXT NOT NULL, gst_rate_pct TEXT NOT NULL, cgst_inr TEXT NOT NULL, sgst_inr TEXT NOT NULL, total_inr TEXT NOT NULL, advance_inr TEXT NOT NULL, balance_inr TEXT NOT NULL, delivery_date TEXT NOT NULL, status TEXT NOT NULL, notes TEXT NOT NULL, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS biz_inventory(id TEXT PRIMARY KEY, item_name TEXT NOT NULL, category TEXT NOT NULL, unit TEXT NOT NULL, quantity TEXT NOT NULL, reorder_level TEXT NOT NULL, unit_cost_inr TEXT NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS biz_supplier_dues(id TEXT PRIMARY KEY, supplier_name TEXT NOT NULL, bill_ref TEXT NOT NULL, total_inr TEXT NOT NULL, paid_inr TEXT NOT NULL, balance_inr TEXT NOT NULL, due_date TEXT NOT NULL, status TEXT NOT NULL, notes TEXT NOT NULL, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS threads(id TEXT PRIMARY KEY, title TEXT NOT NULL, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id TEXT NOT NULL REFERENCES threads(id) ON DELETE CASCADE, role TEXT NOT NULL, content TEXT NOT NULL, image_path TEXT DEFAULT '', provider TEXT DEFAULT '', model TEXT DEFAULT '', fallback INTEGER DEFAULT 0, created_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS messages_thread_id ON messages(thread_id, id);
CREATE TABLE IF NOT EXISTS bot_state(key TEXT PRIMARY KEY,value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS browser_tasks(id TEXT PRIMARY KEY, goal TEXT NOT NULL, status TEXT NOT NULL, current_url TEXT NOT NULL DEFAULT '', step_count INTEGER NOT NULL DEFAULT 0, last_message TEXT NOT NULL DEFAULT '', screenshot_path TEXT NOT NULL DEFAULT '', log TEXT NOT NULL DEFAULT '[]', created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS knowledge_documents(id TEXT PRIMARY KEY, name TEXT NOT NULL, stored_name TEXT NOT NULL, created_at REAL NOT NULL, chunk_count INTEGER NOT NULL DEFAULT 0, embed_model TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS knowledge_chunks(id INTEGER PRIMARY KEY AUTOINCREMENT, document_id TEXT NOT NULL REFERENCES knowledge_documents(id) ON DELETE CASCADE, location TEXT NOT NULL, content TEXT NOT NULL, embedding TEXT NOT NULL DEFAULT '');
CREATE INDEX IF NOT EXISTS knowledge_chunks_doc ON knowledge_chunks(document_id);
CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING fts5(content);
CREATE TABLE IF NOT EXISTS activity(id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT NOT NULL, state TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '', reference TEXT NOT NULL DEFAULT '', output_path TEXT NOT NULL DEFAULT '', retry_mode TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE INDEX IF NOT EXISTS activity_updated ON activity(updated_at DESC);
CREATE TABLE IF NOT EXISTS scheduled_reports(id TEXT PRIMARY KEY, name TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, schedule_type TEXT NOT NULL, daily_time TEXT NOT NULL DEFAULT '09:00', interval_minutes INTEGER NOT NULL DEFAULT 60, sources TEXT NOT NULL, workspace_path TEXT NOT NULL DEFAULT '', delivery TEXT NOT NULL DEFAULT 'in_app', allow_fallback INTEGER NOT NULL DEFAULT 0, next_run REAL NOT NULL, last_run REAL, last_status TEXT NOT NULL DEFAULT '', last_output TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS idea_maps(id TEXT PRIMARY KEY, title TEXT NOT NULL, topic TEXT NOT NULL DEFAULT '', audience TEXT NOT NULL DEFAULT '', proof TEXT NOT NULL DEFAULT '', hook TEXT NOT NULL DEFAULT '', score INTEGER NOT NULL DEFAULT 0, feedback TEXT NOT NULL DEFAULT '', conversation TEXT NOT NULL DEFAULT '[]', revision INTEGER NOT NULL DEFAULT 0, created_at REAL NOT NULL, updated_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS memories(id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT NOT NULL, pinned INTEGER DEFAULT 1, created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS presets(id INTEGER PRIMARY KEY AUTOINCREMENT, label TEXT NOT NULL, prompt TEXT NOT NULL, created_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS reminders(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, due_at REAL NOT NULL, fired INTEGER DEFAULT 0, created_at REAL NOT NULL);
'''

@contextmanager
def connect():
    con = sqlite3.connect(config.DB_PATH, timeout=10)
    con.row_factory = sqlite3.Row
    con.execute('PRAGMA foreign_keys=ON')
    try:
        with con: yield con
    finally: con.close()

def init():
    with connect() as con:
        con.execute('PRAGMA journal_mode=WAL')
        con.executescript(SCHEMA)
        if 'knowledge_query' not in {r[1] for r in con.execute('PRAGMA table_info(scheduled_reports)')}:
            con.execute("ALTER TABLE scheduled_reports ADD COLUMN knowledge_query TEXT NOT NULL DEFAULT ''")
        if not con.execute('SELECT 1 FROM presets LIMIT 1').fetchone():
            con.executemany('INSERT INTO presets(label,prompt,created_at) VALUES(?,?,?)', [(label,prompt,time.time()) for label,prompt in DEFAULT_PRESETS])

def create_thread(title='New chat'):
    now=time.time(); item={'id':uuid.uuid4().hex, 'title':title[:100].strip() or 'New chat', 'created_at':now, 'updated_at':now}
    with connect() as con: con.execute('INSERT INTO threads VALUES (:id,:title,:created_at,:updated_at)',item)
    return item

def list_threads():
    with connect() as con: return [dict(x) for x in con.execute('SELECT * FROM threads ORDER BY updated_at DESC')]

def exists(tid):
    with connect() as con: return con.execute('SELECT 1 FROM threads WHERE id=?',(tid,)).fetchone() is not None

def messages(tid):
    with connect() as con: return [dict(x) for x in con.execute('SELECT * FROM messages WHERE thread_id=? ORDER BY id',(tid,))]

def add_message(tid, role, content, image_path='', provider='', model='', fallback=False,skill_allowed=None):
    if role not in ('user','assistant') or (not content.strip() and not (role=='user' and image_path)):
        raise ValueError('Cannot save an empty message')
    now=time.time()
    with connect() as con:
        cur=con.execute('INSERT INTO messages(thread_id,role,content,image_path,provider,model,fallback,created_at) VALUES(?,?,?,?,?,?,?,?)',(tid,role,content,image_path,provider,model,int(fallback),now))
        if skill_allowed is not None:con.execute('INSERT INTO chat_skill_policy(message_id,allowed_json) VALUES(?,?)',(cur.lastrowid,json.dumps(sorted(skill_allowed))))
        con.execute("UPDATE threads SET updated_at=?, title=CASE WHEN title='New chat' AND ?='user' THEN ? ELSE title END WHERE id=?",(now,role,(content.strip() or 'Image').replace('\n',' ')[:70],tid))
        return cur.lastrowid

def delete_or_clear(tid, delete=False):
    with connect() as con:
        if not con.execute('SELECT 1 FROM threads WHERE id=?',(tid,)).fetchone(): return None
        images=[r[0] for r in con.execute("SELECT DISTINCT image_path FROM messages WHERE thread_id=? AND image_path<>''",(tid,))]
        con.execute('DELETE FROM chat_skill_policy WHERE message_id IN (SELECT id FROM messages WHERE thread_id=?)',(tid,))
        con.execute('DELETE FROM ui_surface_results WHERE surface_id IN (SELECT id FROM ui_surfaces WHERE thread_id=?)',(tid,))
        con.execute('DELETE FROM ui_surfaces WHERE thread_id=?',(tid,))
        con.execute('DELETE FROM skill_feedback WHERE thread_id=?',(tid,))
        if delete: con.execute('DELETE FROM threads WHERE id=?',(tid,))
        else:
            con.execute('DELETE FROM messages WHERE thread_id=?',(tid,))
            con.execute('UPDATE threads SET updated_at=? WHERE id=?',(time.time(),tid))
        return [name for name in images if not con.execute('SELECT 1 FROM messages WHERE image_path=? LIMIT 1',(name,)).fetchone()]

DEFAULT_PRESETS = [
    ('Describe Screen', 'Describe what is visible in the attached screenshot.'),
    ('Summarize Clipboard', 'Summarize the text I paste from my clipboard.'),
    ('PC Health Check', 'Check my PC status and explain the results.'),
    ('Draft Prompt', 'Help me draft a clear prompt for an external tool.')
]

def list_memories(query=''):
    with connect() as con:
        return [dict(r) for r in con.execute('SELECT * FROM memories WHERE instr(lower(content),lower(?))>0 OR ?=\'\' ORDER BY pinned DESC,id DESC',(query,query))]

def add_memory(content):
    with connect() as con:
        cur=con.execute('INSERT INTO memories(content,pinned,created_at) VALUES(?,1,?)',(content,time.time()))
        return dict(con.execute('SELECT * FROM memories WHERE id=?',(cur.lastrowid,)).fetchone())

def pin_memory(id, pinned):
    with connect() as con: return bool(con.execute('UPDATE memories SET pinned=? WHERE id=?',(int(pinned),id)).rowcount)

def delete_memory(id):
    with connect() as con: return bool(con.execute('DELETE FROM memories WHERE id=?',(id,)).rowcount)

def pinned_memory():
    entries=[r['content'] for r in list_memories() if r['pinned']]
    return '\n'.join('- '+s.replace('\n',' ') for s in entries)[:2000]

def list_presets():
    with connect() as con: return [dict(r) for r in con.execute('SELECT * FROM presets ORDER BY id')]

def add_preset(label,prompt):
    with connect() as con:
        cur=con.execute('INSERT INTO presets(label,prompt,created_at) VALUES(?,?,?)',(label,prompt,time.time()))
        return dict(con.execute('SELECT * FROM presets WHERE id=?',(cur.lastrowid,)).fetchone())

def delete_preset(id):
    with connect() as con: return bool(con.execute('DELETE FROM presets WHERE id=?',(id,)).rowcount)

def add_reminder(title,due_at):
    with connect() as con:
        cur=con.execute('INSERT INTO reminders(title,due_at,fired,created_at) VALUES(?,?,0,?)',(title,due_at,time.time()))
        return dict(con.execute('SELECT * FROM reminders WHERE id=?',(cur.lastrowid,)).fetchone())

def list_reminders():
    with connect() as con: return [dict(r) for r in con.execute('SELECT * FROM reminders ORDER BY due_at DESC')]

def delete_reminder(id):
    with connect() as con: return bool(con.execute('DELETE FROM reminders WHERE id=?',(id,)).rowcount)

def claim_due():
    with connect() as con:
        con.execute('BEGIN IMMEDIATE')
        due=[dict(r) for r in con.execute('SELECT * FROM reminders WHERE fired=0 AND due_at<=? ORDER BY due_at',(time.time(),))]
        con.executemany('UPDATE reminders SET fired=1 WHERE id=?',[(r['id'],) for r in due])
        return due

IDEA_FIELDS=('topic','audience','proof','hook','score','feedback')

def idea_list():
    with connect() as con: return [dict(r) for r in con.execute('SELECT id,title,revision,created_at,updated_at FROM idea_maps ORDER BY updated_at DESC')]

def idea_get(id):
    with connect() as con:
        row=con.execute('SELECT * FROM idea_maps WHERE id=?',(id,)).fetchone()
        if not row: return None
        result=dict(row); result['conversation']=json.loads(result['conversation']); return result

def idea_create(title):
    now=time.time(); id=uuid.uuid4().hex
    with connect() as con: con.execute('INSERT INTO idea_maps(id,title,created_at,updated_at) VALUES(?,?,?,?)',(id,title,now,now))
    return idea_get(id)

def idea_update(id,revision,values):
    allowed={'title','topic','audience','proof','hook','score','feedback','conversation'}
    if not values or set(values)-allowed: raise ValueError('Invalid fields')
    fields=dict(values)
    if 'conversation' in fields: fields['conversation']=json.dumps(fields['conversation'],ensure_ascii=False)
    assignments=','.join(k+'=?' for k in fields)
    with connect() as con:
        result=con.execute('UPDATE idea_maps SET '+assignments+',revision=revision+1,updated_at=? WHERE id=? AND revision=?',(*fields.values(),time.time(),id,revision))
        return bool(result.rowcount)

def idea_delete(id):
    with connect() as con: return bool(con.execute('DELETE FROM idea_maps WHERE id=?',(id,)).rowcount)

REPORT_FIELDS=('name','enabled','schedule_type','daily_time','interval_minutes','sources','workspace_path','delivery','allow_fallback','next_run','knowledge_query')

def report_row(row):
    if row is None: return None
    item=dict(row);item['sources']=json.loads(item['sources']);return item

def report_list():
    with connect() as con: return [report_row(r) for r in con.execute('SELECT * FROM scheduled_reports ORDER BY updated_at DESC')]

def report_get(id):
    with connect() as con: return report_row(con.execute('SELECT * FROM scheduled_reports WHERE id=?',(id,)).fetchone())

def report_create(values):
    id=uuid.uuid4().hex; now=time.time(); data={**values,'id':id,'created_at':now,'updated_at':now}
    data['sources']=json.dumps(data['sources']); data.setdefault('knowledge_query','')
    fields=('id',)+REPORT_FIELDS+('created_at','updated_at')
    with connect() as con: con.execute('INSERT INTO scheduled_reports('+','.join(fields)+') VALUES('+','.join(':'+x for x in fields)+')',data)
    return report_get(id)

def report_update(id,values):
    values={**values}; values.setdefault('knowledge_query','')
    if set(values)!=set(REPORT_FIELDS): raise ValueError('Invalid report fields')
    data={**values,'id':id,'updated_at':time.time()};data['sources']=json.dumps(data['sources'])
    with connect() as con: return bool(con.execute('UPDATE scheduled_reports SET '+','.join(x+'=:'+x for x in REPORT_FIELDS)+',updated_at=:updated_at WHERE id=:id',data).rowcount)

def report_delete(id):
    with connect() as con: return bool(con.execute('DELETE FROM scheduled_reports WHERE id=?',(id,)).rowcount)

def report_claim(id,now,next_run):
    with connect() as con:
        return bool(con.execute('UPDATE scheduled_reports SET next_run=? WHERE id=? AND enabled=1 AND next_run<=?',(next_run,id,now)).rowcount)

def report_finish(id,status,output):
    with connect() as con: con.execute('UPDATE scheduled_reports SET last_run=?,last_status=?,last_output=?,updated_at=? WHERE id=?',(time.time(),status[:500],output,time.time(),id))


def activity_create(kind,title,reference='',retry_mode=''):
    id=uuid.uuid4().hex;now=time.time()
    with connect() as con: con.execute("INSERT INTO activity(id,kind,title,state,reference,retry_mode,created_at,updated_at) VALUES(?,?,?,'running',?,?,?,?)",(id,kind,title[:160],reference,retry_mode,now,now))
    return id

def activity_update(id,state,detail='',output_path=''):
    if state not in ('running','completed','failed','cancelled','interrupted'): raise ValueError('Invalid state')
    with connect() as con: con.execute('UPDATE activity SET state=?,detail=?,output_path=?,updated_at=? WHERE id=?',(state,detail[:500],output_path,time.time(),id))

def activity_get(id):
    with connect() as con:
        row=con.execute('SELECT * FROM activity WHERE id=?',(id,)).fetchone()
        return dict(row) if row else None

def activity_list(limit=100):
    with connect() as con: return [dict(r) for r in con.execute('SELECT * FROM activity ORDER BY updated_at DESC LIMIT ?', (limit,))]

def activity_recover():
    with connect() as con: con.execute("UPDATE activity SET state='interrupted',detail='Server restarted before completion; verify the outcome before retrying.',updated_at=? WHERE state='running'",(time.time(),))


def browser_create(goal):
    id=uuid.uuid4().hex;now=time.time()
    with connect() as con: con.execute("INSERT INTO browser_tasks(id,goal,status,created_at,updated_at) VALUES(?,?,'queued',?,?)",(id,goal,now,now))
    return browser_get(id)

def browser_get(id):
    with connect() as con:
        row=con.execute('SELECT * FROM browser_tasks WHERE id=?',(id,)).fetchone()
        if not row:return None
        item=dict(row);item['log']=json.loads(item['log']);return item

def browser_list():
    with connect() as con:
        return [dict(r) for r in con.execute('SELECT id,goal,status,current_url,step_count,last_message,screenshot_path,created_at,updated_at FROM browser_tasks ORDER BY updated_at DESC LIMIT 100')]

def browser_update(id,**values):
    valid={'status','current_url','step_count','last_message','screenshot_path','log'}
    if not values or set(values)-valid:raise ValueError('Invalid fields')
    values=dict(values)
    if 'log' in values:values['log']=json.dumps(values['log'][-60:],ensure_ascii=False)
    with connect() as con:con.execute('UPDATE browser_tasks SET '+','.join(k+'=?' for k in values)+',updated_at=? WHERE id=?',(*values.values(),time.time(),id))

def browser_recover():
    with connect() as con:con.execute("UPDATE browser_tasks SET status='cancelled',last_message='Server restarted; task was not resumed.',updated_at=? WHERE status IN ('queued','running','waiting_for_human','waiting_for_approval')",(time.time(),))


def bot_get(key,default=''):
    with connect() as con:
        row=con.execute('SELECT value FROM bot_state WHERE key=?',(key,)).fetchone()
        return row[0] if row else default

def bot_set(key,value):
    with connect() as con: con.execute('INSERT INTO bot_state(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value',(key,str(value)))

def bot_claim_update(update_id, key='telegram_offset'):
    # Commit before executing: at-most-once, not exactly-once. A crash can lose an update.
    with connect() as con:
        con.execute('BEGIN IMMEDIATE')
        row=con.execute('SELECT value FROM bot_state WHERE key=?',(key,)).fetchone()
        offset=int(row[0]) if row else 0
        if update_id<offset:return False
        con.execute('INSERT INTO bot_state(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value',(key,str(update_id+1)))
        return True


def claim_cloud_attempt(provider, cap):
    from datetime import date
    if cap <= 0: return False
    with connect() as con:
        con.execute('BEGIN IMMEDIATE')
        con.execute('CREATE TABLE IF NOT EXISTS cloud_daily(day TEXT NOT NULL, provider TEXT NOT NULL, attempts INTEGER NOT NULL, PRIMARY KEY(day,provider))')
        day=date.today().isoformat()
        total=con.execute('SELECT COALESCE(SUM(attempts),0) FROM cloud_daily WHERE day=?',(day,)).fetchone()[0]
        if total>=cap: return False
        con.execute('INSERT INTO cloud_daily(day,provider,attempts) VALUES(?,?,1) ON CONFLICT(day,provider) DO UPDATE SET attempts=attempts+1',(day,provider))
        return True
