"""Personal-only deterministic workout and finance functions. No network or LLM calls."""
import csv, hashlib, io, json, re, time, uuid
from datetime import date, datetime, timedelta
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from . import db, tools, system_ops

CATEGORIES=('Food & Dining','Fuel & Transport','Groceries','Bills & Telecom','Shopping','Fitness & Health','EMI & Loans','Subscriptions','Investments/SIP','Transfers','Income','Other')
MODES=('UPI','EMI_NACH','CARD','BANK_TRANSFER','CASH','OTHER')
RECURRING=('none','emi','subscription','sip','utility')
CENT=Decimal('0.01')

def amount(value,allow_negative=False):
    if isinstance(value,bool) or not isinstance(value,(str,int,Decimal)):raise ValueError('Invalid decimal')
    s=str(value).strip().replace('₹','').replace('INR','').strip()
    if not re.fullmatch(r'-?(?:\d{1,3}(?:,\d{2})*,\d{3}|\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,2})?',s):raise ValueError('Invalid monetary amount')
    try:d=Decimal(s.replace(',',''))
    except InvalidOperation:raise ValueError('Invalid monetary amount')
    if not d.is_finite() or abs(d)>Decimal('1000000000000') or (d<0 and not allow_negative):raise ValueError('Amount outside bounds')
    return d.quantize(CENT)

def day(value):
    if not isinstance(value,str) or len(value)>24:raise ValueError('Invalid date')
    value=value.strip()
    for fmt in ('%Y-%m-%d','%d/%m/%Y','%d-%m-%Y','%d/%m/%y','%d-%m-%y','%d %b %Y','%d-%b-%Y'):
        try:return datetime.strptime(value,fmt).date().isoformat()
        except ValueError:continue
    raise ValueError('Invalid date; use YYYY-MM-DD or DD/MM/YYYY')

def text(s,limit=1000,required=False):
    if not isinstance(s,str) or len(s)>limit or '\x00' in s or (required and not s.strip()):raise ValueError('Invalid text')
    return s.strip()

def month_check(month):
    month=month or date.today().strftime('%Y-%m')
    if not isinstance(month,str) or not re.fullmatch(r'\d{4}-(0[1-9]|1[0-2])',month) or not 1900<=int(month[:4])<=9998:raise ValueError('Use YYYY-MM')
    return month

def start_workout(plan_id='',title='',session_date=''):
    if tools.stopped:raise PermissionError('Emergency stop active')
    title=text(title,200);ds=day(session_date) if session_date else date.today().isoformat()
    if ds>date.today().isoformat():raise ValueError('Cannot start a future workout')
    if plan_id:
        from . import reel_vault
        p=reel_vault.plan_get(plan_id);title=title or p['name']
    else:plan_id=None;title=title or 'Quick workout'
    id=uuid.uuid4().hex
    with db.connect() as c:c.execute('INSERT INTO personal_workout_sessions VALUES(?,?,?,?,?,?,?,?,?)',(id,plan_id,ds,title,0,'active','',time.time(),None))
    system_ops.audit('user','personal_workout','session','started');return workout_get(id)

def workout_get(id):
    with db.connect() as c:
        r=c.execute('SELECT * FROM personal_workout_sessions WHERE id=?',(id,)).fetchone()
        if not r:raise LookupError('Workout session not found')
        sets=[dict(x) for x in c.execute('SELECT * FROM personal_workout_sets WHERE session_id=? ORDER BY created_at',(id,))]
    result=dict(r);result['sets']=sets;result['plan']=None
    if result['plan_id']:
        from . import reel_vault
        result['plan']=reel_vault.plan_get(result['plan_id'])['plan']
    return result

def workout_sessions():
    with db.connect() as c:ids=[x[0] for x in c.execute('SELECT id FROM personal_workout_sessions ORDER BY session_date DESC,created_at DESC LIMIT 100')]
    return [workout_get(i) for i in ids]

def log_set(id,name,set_number,reps,weight,rpe=''):
    if tools.stopped:raise PermissionError('Emergency stop active')
    name=text(name,200,True)
    if type(set_number)!=int or not 1<=set_number<=100 or type(reps)!=int or not 1<=reps<=1000:raise ValueError('Invalid set or repetitions')
    w=amount(weight)
    if w>10000:raise ValueError('Weight exceeds limit')
    intensity='' if rpe in ('',None) else str(amount(rpe))
    if intensity and Decimal(intensity)>10:raise ValueError('RPE must be from 0 to 10')
    sid=uuid.uuid4().hex
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE');r=c.execute('SELECT status FROM personal_workout_sessions WHERE id=?',(id,)).fetchone()
        if not r:raise LookupError('Workout session not found')
        if r['status']!='active':raise ValueError('Workout is not active')
        try:c.execute('INSERT INTO personal_workout_sets VALUES(?,?,?,?,?,?,?,?,?)',(sid,id,name,set_number,reps,str(w),intensity,1,time.time()))
        except Exception as e:
            if 'UNIQUE' in str(e):raise ValueError('Set number already logged for this exercise') from None
            raise
    system_ops.audit('user','personal_workout','set','logged');return workout_get(id)

def complete_workout(id,duration,notes=''):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if type(duration)!=int or not 0<=duration<=1440:raise ValueError('Invalid duration')
    notes=text(notes,2000)
    with db.connect() as c:
        if not c.execute("UPDATE personal_workout_sessions SET status='completed',duration_min=?,notes=?,completed_at=? WHERE id=? AND status='active'",(duration,notes,time.time(),id)).rowcount:raise ValueError('Active session not found')
    system_ops.audit('user','personal_workout','session','completed');return workout_get(id)

def workout_stats(today=None):
    today=day(today) if today else date.today().isoformat();today=date.fromisoformat(today);monday=today-timedelta(days=today.weekday())
    with db.connect() as c:
        rows=[dict(x) for x in c.execute("SELECT s.session_date, x.exercise_name,x.reps,x.weight_kg FROM personal_workout_sets x JOIN personal_workout_sessions s ON s.id=x.session_id WHERE x.completed=1 AND s.session_date<=?",(today.isoformat(),))]
    dates={date.fromisoformat(x['session_date']) for x in rows};cursor=today if today in dates else today-timedelta(days=1);streak=0
    while cursor in dates:streak+=1;cursor-=timedelta(days=1)
    weekly=[x for x in rows if date.fromisoformat(x['session_date'])>=monday];prs={}
    for row in rows:
        key=row['exercise_name'];w=Decimal(row['weight_kg']);reps=row['reps'];old=prs.get(key)
        if old is None or (w,reps)>(Decimal(old['weight_kg']),old['reps']):prs[key]={'exercise_name':key,'weight_kg':str(w),'reps':reps,'date':row['session_date']}
    return {'current_streak_days':streak,'weekly_active_days':len({x['session_date'] for x in weekly}),'weekly_volume_kg':str(sum((Decimal(x['weight_kg'])*x['reps'] for x in weekly),Decimal('0.00')).quantize(CENT)),'personal_records':sorted(prs.values(),key=lambda x:x['exercise_name'].lower())}

def merchant_of(narration):
    parts=[x.strip() for x in re.split(r'[/|]',narration) if x.strip()]
    if parts and parts[0].upper().startswith('UPI'):
        for p in parts[1:]:
            if '@' in p and not re.fullmatch(r'\d+@\w+',p):return p[:120]
        candidates=[p for p in parts[1:] if not re.fullmatch(r'[0-9A-Za-z]{12,}',p) and p.upper() not in ('DR','CR','P2M','P2P','PAY','DEBIT','CREDIT')]
        if candidates:return candidates[-1][:120]
    return re.sub(r'\s+',' ',narration).strip()[:120]

def classify(narration,direction):
    s=narration.lower()
    if direction=='credit':return 'Income','none'
    rules=[('EMI & Loans','emi',r'\b(?:emi|nach|loan)\b'),('Investments/SIP','sip',r'\b(?:sip|mutual fund|invest)\b'),('Subscriptions','subscription',r'\b(?:netflix|spotify|subscription|autopay|auto pay|prime video)\b'),('Bills & Telecom','utility',r'\b(?:electricity|bescom|telecom|airtel|jio|water bill|broadband)\b'),('Groceries','none',r'\b(?:grocery|groceries|bigbasket|dmart|zepto|blinkit)\b'),('Food & Dining','none',r'\b(?:swiggy|zomato|restaurant|cafe|dining)\b'),('Fuel & Transport','none',r'\b(?:fuel|petrol|diesel|uber|ola|metro)\b'),('Fitness & Health','none',r'\b(?:gym|fitness|pharmacy|hospital|medical)\b'),('Shopping','none',r'\b(?:amazon|flipkart|shopping)\b'),('Transfers','none',r'\b(?:neft|imps|rtgs|transfer)\b')]
    for category,rec,pattern in rules:
        if re.search(pattern,s):return category,rec
    return 'Other','none'

def mode_of(n):
    s=n.upper()
    if 'UPI' in s:return 'UPI'
    if re.search(r'\b(EMI|NACH|AUTOPAY)\b',s):return 'EMI_NACH'
    if re.search(r'\b(CARD|POS)\b',s):return 'CARD'
    if re.search(r'\b(NEFT|IMPS|RTGS|TRANSFER)\b',s):return 'BANK_TRANSFER'
    if 'CASH' in s:return 'CASH'
    return 'OTHER'

def record(d,account='',source=''):
    if not isinstance(d,dict):raise ValueError('Invalid transaction')
    ds=day(d.get('txn_date',''));n=text(d.get('narration',''),1000,True);direction=d.get('direction')
    if direction not in ('debit','credit'):raise ValueError('Direction required')
    val=amount(d.get('amount_inr',''))
    if val<=0:raise ValueError('Amount must be positive')
    balance='' if d.get('balance_inr') in (None,'') else str(amount(d['balance_inr'],True))
    account=text(account or d.get('account_label',''),100);source=text(source,200);merchant=text(d.get('merchant') or merchant_of(n),120,True)
    category,rec=classify(n+' '+merchant,direction)
    if d.get('category'):
        if d['category'] not in CATEGORIES:raise ValueError('Invalid category')
        category=d['category']
    mode=d.get('payment_mode') or mode_of(n)
    if mode not in MODES:raise ValueError('Invalid payment mode')
    raw=json.dumps([account.casefold(),ds,re.sub(r'\s+',' ',n).casefold(),direction,str(val),balance],ensure_ascii=False,separators=(',',':'))
    return {'id':uuid.uuid4().hex,'fingerprint':hashlib.sha256(raw.encode()).hexdigest(),'txn_date':ds,'narration':n,'merchant':merchant,'payment_mode':mode,'direction':direction,'amount_inr':str(val),'balance_inr':balance,'category':category,'is_recurring':int(rec!='none'),'recurring_type':rec,'account_label':account,'source_file':source,'created_at':time.time()}

def normheader(s):return re.sub(r'[^a-z0-9]','',s.lower())
ALIASES={'date':('date','txndate','transactiondate','valuedate','postingdate'),'narration':('narration','description','particulars','remarks','transactionremarks'),'debit':('withdrawal','withdrawalamt','debit','debitamount','withdrawalamount'),'credit':('deposit','depositamt','credit','creditamount','depositamount'),'amount':('amount','transactionamount','txnamount'),'drcr':('drcr','type','transactiontype'),'balance':('closingbalance','balance','availablebalance','runningbalance')}

def parse_csv(data,account='',source='statement.csv'):
    if not isinstance(data,bytes) or not data or len(data)>15*1024*1024:raise ValueError('CSV must be nonempty and at most 15 MiB')
    try:raw=data.decode('utf-8-sig')
    except UnicodeDecodeError:raise ValueError('CSV must be UTF-8 encoded') from None
    csv.field_size_limit(100000);rows=csv.reader(io.StringIO(raw,newline=''));mapping=None;result=[];invalid=0
    for index,row in enumerate(rows):
        if index>100000:raise ValueError('Too many statement rows')
        if mapping is None:
            headers=[normheader(s) for s in row];m={k:next((i for i,h in enumerate(headers) if h in aliases),None) for k,aliases in ALIASES.items()}
            if m['date'] is not None and m['narration'] is not None and ((m['debit'] is not None and m['credit'] is not None) or (m['amount'] is not None and m['drcr'] is not None)):mapping=m
            if index>=100 and mapping is None:raise ValueError('Could not detect statement headers')
            continue
        if not any(x.strip() for x in row):continue
        def col(k):return row[mapping[k]].strip() if mapping[k] is not None and mapping[k]<len(row) else ''
        try:
            if mapping['debit'] is not None and mapping['credit'] is not None:
                debit=amount(col('debit') or '0');credit=amount(col('credit') or '0')
                if (debit>0)==(credit>0):raise ValueError('Ambiguous direction')
                direction='debit' if debit else 'credit';val=debit or credit
            else:
                val=amount(col('amount'));dc=col('drcr').lower().strip()
                if dc not in ('dr','cr','debit','credit','d','c'):raise ValueError('Unknown debit/credit marker')
                direction='debit' if dc in ('dr','debit','d') else 'credit'
            result.append(record({'txn_date':col('date'),'narration':col('narration'),'direction':direction,'amount_inr':str(val),'balance_inr':col('balance')},account,source))
        except ValueError:invalid+=1
        if len(result)>50000:raise ValueError('Too many transactions')
    if mapping is None:raise ValueError('Could not detect statement headers')
    return result,invalid

def save_transactions(items,invalid=0):
    if tools.stopped:raise PermissionError('Emergency stop active')
    added=0
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        for item in items:
            if tools.stopped:raise PermissionError('Emergency stop active')
            cols=list(item);added+=c.execute('INSERT OR IGNORE INTO personal_transactions('+','.join(cols)+') VALUES('+','.join('?' for _ in cols)+')',tuple(item.values())).rowcount
    system_ops.audit('user','personal_finance','import','completed',{'added':added,'duplicates':len(items)-added,'invalid_rows':invalid})
    return {'added':added,'duplicates':len(items)-added,'invalid_rows':invalid}

def transaction_list(query='',month=''):
    query=text(query,200);month=month_check(month) if month else ''
    with db.connect() as c:return [dict(r) for r in c.execute("SELECT * FROM personal_transactions WHERE (?='' OR substr(txn_date,1,7)=?) AND (?='' OR instr(lower(narration||' '||merchant||' '||category),lower(?))>0) ORDER BY txn_date DESC,created_at DESC LIMIT 500",(month,month,query,query))]

def recurrence():
    with db.connect() as c:rows=[dict(r) for r in c.execute("SELECT * FROM personal_transactions WHERE direction='debit' ORDER BY txn_date DESC,created_at DESC")]
    groups={}
    for r in rows:
        key=(r['account_label'].casefold(),re.sub(r'\s+',' ',r['merchant'].casefold()).strip());groups.setdefault(key,[]).append(r)
    result=[]
    for (account,name),group in groups.items():
        explicit=next((x['recurring_type'] for x in group if x['recurring_type']!='none'),'none')
        latest=group[0];base=Decimal(latest['amount_inr'])
        similar=[x for x in group if abs(Decimal(x['amount_inr'])-base)<=base*Decimal('0.05')]
        if explicit=='none' and len({x['txn_date'][:7] for x in similar})<2:continue
        result.append({'merchant':latest['merchant'],'account_label':latest['account_label'],'recurring_type':explicit if explicit!='none' else 'monthly_pattern','estimated_monthly_inr':str(base),'last_date':latest['txn_date'],'observed_months':len({x['txn_date'][:7] for x in similar})})
    return result

def budget(category,limit):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if category not in CATEGORIES:raise ValueError('Invalid budget category')
    limit=str(amount(limit))
    with db.connect() as c:c.execute('INSERT INTO personal_budgets VALUES(?,?,?,?) ON CONFLICT(category) DO UPDATE SET monthly_limit_inr=excluded.monthly_limit_inr,updated_at=excluded.updated_at',(uuid.uuid4().hex,category,limit,time.time()))
    system_ops.audit('user','personal_finance','budget','updated');return {'category':category,'monthly_limit_inr':limit}

def summary(month=None):
    month=month_check(month)
    with db.connect() as c:
        rows=[dict(x) for x in c.execute('SELECT direction,amount_inr,category FROM personal_transactions WHERE substr(txn_date,1,7)=?',(month,))]
        budgets=[dict(x) for x in c.execute('SELECT category,monthly_limit_inr FROM personal_budgets')]
    inflow=sum((Decimal(x['amount_inr']) for x in rows if x['direction']=='credit'),Decimal('0.00'));outflow=sum((Decimal(x['amount_inr']) for x in rows if x['direction']=='debit'),Decimal('0.00'))
    for b in budgets:
        spent=sum((Decimal(x['amount_inr']) for x in rows if x['direction']=='debit' and x['category']==b['category']),Decimal('0.00'));b['spent_inr']=str(spent);b['alert']=spent>Decimal(b['monthly_limit_inr'])
    commitments=recurrence()
    return {'month':month,'inflow_inr':str(inflow),'outflow_inr':str(outflow),'net_savings_inr':str(inflow-outflow),'estimated_monthly_commitments_inr':str(sum((Decimal(x['estimated_monthly_inr']) for x in commitments),Decimal('0.00'))),'budgets':budgets,'transaction_count':len(rows)}


def private_thread(thread_id):
    if not thread_id:return False
    with db.connect() as c:return bool(c.execute('SELECT 1 FROM personal_private_threads WHERE thread_id=?',(thread_id,)).fetchone())

def protect_thread(thread_id):
    if not thread_id:raise ValueError('A persistent thread is required')
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        if not c.execute('SELECT 1 FROM threads WHERE id=?',(thread_id,)).fetchone():raise LookupError('Conversation not found')
        c.execute('INSERT OR IGNORE INTO personal_private_threads VALUES(?,?)',(thread_id,time.time()))
