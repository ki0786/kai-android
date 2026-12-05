"""Data-only declarative surfaces. No markup, scripts, expressions or arbitrary calls."""
import csv,io,json,re,time,uuid
from decimal import Decimal,ROUND_HALF_UP,InvalidOperation
from . import db,tools,system_ops,business_ops,task_queue,memory_vault,knowledge,exporter

CATALOG={'Card','Section','Text','Metric','Badge','Table','Input','NumberInput','Slider','Select','Toggle','Button','FormulaRow'}
HANDLERS={'ops_review_save','save_biz_lead','create_biz_order','export_surface_csv','queue_research_job','save_memory_fact','save_surface_knowledge'}
IDENT=re.compile(r'^[A-Za-z][A-Za-z0-9_]{0,63}$')
TEXT_TYPES={'Card','Section','Text','Metric','Badge'}
INPUTS={'Input','NumberInput','Slider','Select','Toggle'}

def safe_string(s,maxlen=500):
    if not isinstance(s,str) or len(s)>maxlen or any(c in s for c in '<>\x00') or any(ord(c)<32 and c not in '\n\t' for c in s):raise ValueError('Unsafe or oversized text')
    return s

def validate_model(data):
    if not isinstance(data,dict) or len(data)>80:raise ValueError('Invalid data model')
    for k,v in data.items():
        if not isinstance(k,str) or not IDENT.fullmatch(k) or k.startswith('_'):raise ValueError('Invalid model key')
        if isinstance(v,str):safe_string(v,2000)
        elif type(v) in (int,float):
            if not -1e9<=v<=1e9:raise ValueError('Invalid model number')
        elif type(v) is bool or v is None:pass
        elif isinstance(v,list):
            if len(v)>50:raise ValueError('Too many rows')
            for row in v:
                if not isinstance(row,dict) or len(row)>12:raise ValueError('Invalid row')
                for col,val in row.items():
                    if not isinstance(col,str) or not IDENT.fullmatch(col):raise ValueError('Invalid column')
                    if isinstance(val,str):safe_string(val,500)
                    elif type(val) in (int,float):
                        if not -1e9<=val<=1e9:raise ValueError('Invalid number')
                    else:raise ValueError('Invalid row value')
        else:raise ValueError('Invalid model value')
    return data

def validate(doc):
    if not isinstance(doc,dict) or set(doc)!={'createSurface','updateComponents','updateDataModel'}:raise ValueError('Expected createSurface, updateComponents and updateDataModel')
    create=doc['createSurface'];comps=doc['updateComponents'];model=validate_model(doc['updateDataModel'])
    if not isinstance(create,dict) or set(create)!={'title'}:raise ValueError('Invalid createSurface')
    safe_string(create['title'],160)
    if not isinstance(comps,list) or not 1<=len(comps)<=60:raise ValueError('Invalid component list')
    seen=set();actions=set()
    for c in comps:
        if not isinstance(c,dict) or c.get('type') not in CATALOG:raise ValueError('Unknown component')
        t=c['type'];allowed={'id','type','label'}
        if t in INPUTS:allowed|={'bind','min','max','step','options'}
        if t in ('Metric','Badge','Table'):allowed|={'bind','columns'}
        if t=='FormulaRow':allowed|={'operation','inputs'}
        if t=='Button':allowed|={'action_id','handler','format'}
        if set(c)-allowed or not isinstance(c.get('id'),str) or not IDENT.fullmatch(c['id']) or c['id'] in seen:raise ValueError('Invalid component properties or ID')
        seen.add(c['id']);safe_string(c.get('label',''),200)
        if t in INPUTS or t in ('Metric','Badge','Table'):
            if not isinstance(c.get('bind'),str) or c['bind'] not in model:raise ValueError('Unknown binding')
            value=model[c['bind']]
            if t=='Input' and not isinstance(value,str):raise ValueError('Input needs text')
            if t=='Toggle' and type(value) is not bool:raise ValueError('Toggle needs boolean')
            if t in ('NumberInput','Slider'):
                if type(value) not in (int,float,str):raise ValueError('Invalid number')
                number(value)
                for key in ('min','max','step'):
                    if key in c and type(c[key]) not in (int,float):raise ValueError('Invalid numeric bounds')
                if c.get('min',0)<0 or c.get('max',1e9)>1e9 or c.get('min',0)>c.get('max',1e9) or c.get('step',1)<=0:raise ValueError('Invalid numeric bounds')
            if t=='Select':
                opts=c.get('options');
                if not isinstance(opts,list) or not 1<=len(opts)<=30 or any(not isinstance(o,str) or len(o)>100 for o in opts) or value not in opts:raise ValueError('Invalid options')
                for o in opts:safe_string(o,100)
            if t=='Table':
                cols=c.get('columns')
                if not isinstance(value,list) or not isinstance(cols,list) or not 1<=len(cols)<=12 or any(not isinstance(k,str) or not IDENT.fullmatch(k) for k in cols):raise ValueError('Invalid table')
                if any(set(row)-set(cols) for row in value):raise ValueError('Unknown table column')
        if t=='FormulaRow':
            if c.get('operation') not in ('multiply','quote_totals') or not isinstance(c.get('inputs'),list) or any(not isinstance(x,str) or x not in model for x in c['inputs']):raise ValueError('Invalid formula')
            if c['operation']=='multiply' and len(c['inputs'])!=2 or c['operation']=='quote_totals' and c['inputs']!=['qty1','rate1','qty2','rate2','qty3','rate3','gst','gst_rate']:raise ValueError('Unsupported formula')
        if t=='Button':
            if c.get('handler') not in HANDLERS or not isinstance(c.get('action_id'),str) or not IDENT.fullmatch(c['action_id']) or c['action_id'] in actions:raise ValueError('Invalid action')
            actions.add(c['action_id'])
            if c.get('format','csv') not in ('csv','xlsx','pdf'):raise ValueError('Invalid export format')
    return doc

def number(value):
    try:
        if isinstance(value,bool) or not re.fullmatch(r'\d{1,10}(?:\.\d{1,3})?',str(value)):raise ValueError()
        d=Decimal(str(value))
        if d>Decimal('1000000000'):raise ValueError()
        return d
    except (InvalidOperation,ValueError):raise ValueError('Invalid nonnegative decimal')

def quote_totals(m):
    subtotal=sum((number(m.get('qty'+str(i),0))*number(m.get('rate'+str(i),0)) for i in range(1,4)),Decimal(0)).quantize(Decimal('.01'),rounding=ROUND_HALF_UP)
    rate=number(m.get('gst_rate',0)) if m.get('gst',False) else Decimal(0)
    if rate>100:raise ValueError('GST rate cannot exceed 100%')
    half=(subtotal*rate/200).quantize(Decimal('.01'),rounding=ROUND_HALF_UP)
    return {'subtotal':str(subtotal),'cgst':str(half),'sgst':str(half),'total':str(subtotal+2*half),'gst_rate':str(rate.quantize(Decimal('.01')))}

def formula(c,m):
    if c['operation']=='multiply':return str((number(m[c['inputs'][0]])*number(m[c['inputs'][1]])).quantize(Decimal('.01'),rounding=ROUND_HALF_UP))
    return quote_totals(m)

def template(kind):
    if kind=='quote':
        m={'customer_name':'','phone':'','order_code':'','item1':'Item 1','item2':'Item 2','item3':'Item 3','qty1':'1','qty2':'0','qty3':'0','rate1':'0','rate2':'0','rate3':'0','gst':True,'gst_rate':'18'}
        c=[{'id':'intro','type':'Text','label':'Indicative quote; confirm rates and tax with your adviser.'}]
        for key,label in [('customer_name','Customer'),('phone','Phone'),('order_code','Draft order code')]:c.append({'id':key,'type':'Input','label':label,'bind':key})
        for i in range(1,4):
            c.extend([{'id':'item'+str(i),'type':'Input','label':'Item '+str(i),'bind':'item'+str(i)},{'id':'qty'+str(i),'type':'Slider','label':'Quantity / sq. ft. '+str(i),'bind':'qty'+str(i),'min':0,'max':1000,'step':1},{'id':'rate'+str(i),'type':'NumberInput','label':'Rate INR '+str(i),'bind':'rate'+str(i),'min':0,'max':1000000,'step':0.01}])
        c.extend([{'id':'gst','type':'Toggle','label':'Apply GST','bind':'gst'},{'id':'gst_rate','type':'NumberInput','label':'GST %','bind':'gst_rate','min':0,'max':100,'step':0.01},{'id':'totals','type':'FormulaRow','label':'Quote totals (INR)','operation':'quote_totals','inputs':['qty1','rate1','qty2','rate2','qty3','rate3','gst','gst_rate']},{'id':'save','type':'Button','label':'Save Draft Order','action_id':'save_order','handler':'create_biz_order'}]);title='Quote & Pricing Calculator'
    elif kind=='comparison':
        m={'rows':[{'option':'Option A','cost':'0','notes':'Edit or replace before deciding'},{'option':'Option B','cost':'0','notes':''}]}
        c=[{'id':'table','type':'Table','label':'Compare options','bind':'rows','columns':['option','cost','notes']},{'id':'xlsx','type':'Button','label':'Export XLSX','action_id':'export_xlsx','handler':'export_surface_csv','format':'xlsx'},{'id':'pdf','type':'Button','label':'Export PDF','action_id':'export_pdf','handler':'export_surface_csv','format':'pdf'},{'id':'kb','type':'Button','label':'Save to Knowledge Base','action_id':'save_kb','handler':'save_surface_knowledge'}];title='Comparison & Decision Matrix'
    elif kind=='lead':
        m={'customer_name':'','phone':'','inquiry_item':'','notes':'','budget_inr':'0','follow_up_date':'','topic':'','content':''}
        c=[{'id':k,'type':'Input','label':label,'bind':k} for k,label in [('customer_name','Customer name'),('phone','Phone'),('inquiry_item','Inquiry'),('notes','Notes'),('budget_inr','Budget INR'),('follow_up_date','Follow-up YYYY-MM-DD'),('topic','Research topic (optional)'),('content','Memory fact (optional)')]]+ [{'id':'save','type':'Button','label':'Confirm & Save','action_id':'save_lead','handler':'save_biz_lead'},{'id':'research','type':'Button','label':'Queue Research','action_id':'queue_research','handler':'queue_research_job'},{'id':'memory','type':'Button','label':'Save Memory Fact','action_id':'save_memory','handler':'save_memory_fact'}];title='Quick Lead Capture'
    else:raise ValueError('Unknown starter surface')
    return validate({'createSurface':{'title':title},'updateComponents':c,'updateDataModel':m})

def register(thread_id,message_id,doc):
    validate(doc);id=uuid.uuid4().hex;now=time.time()
    with db.connect() as c:
        if not c.execute("SELECT 1 FROM messages WHERE id=? AND thread_id=? AND role='assistant'",(message_id,thread_id)).fetchone():raise LookupError('Assistant message not found')
        c.execute('INSERT INTO ui_surfaces VALUES(?,?,?,?,?,?)',(id,thread_id,message_id,json.dumps(doc,ensure_ascii=False),now,now))
    return {'surface_id':id,**doc}

def surfaces(thread_id):
    with db.connect() as c:rows=c.execute('SELECT * FROM ui_surfaces WHERE thread_id=? ORDER BY created_at',(thread_id,)).fetchall()
    with db.connect() as c:patches={r['surface_id']:json.loads(r['result_json']) for r in c.execute('SELECT surface_id,result_json FROM ui_surface_results')}
    return [{'surface_id':r['id'],'message_id':r['message_id'],'result':patches.get(r['id'],{}),**json.loads(r['document_json'])} for r in rows]

def get(id):
    if not re.fullmatch(r'[a-f0-9]{32}',id):raise ValueError('Invalid surface ID')
    with db.connect() as c:r=c.execute('SELECT * FROM ui_surfaces WHERE id=?',(id,)).fetchone()
    if not r:raise LookupError('Surface not found')
    return dict(r),validate(json.loads(r['document_json']))

def action_spec(id,action_id,data):
    row,doc=get(id);model=validate_model(data)
    if set(model)!=set(doc['updateDataModel']):raise ValueError('Data model fields do not match surface')
    validate({**doc,'updateDataModel':model})
    for c in doc['updateComponents']:
        if c['type'] in INPUTS:
            k=c['bind'];v=model[k]
            if c['type']=='Input' and not isinstance(v,str) or c['type']=='Toggle' and type(v) is not bool:raise ValueError('Invalid input')
            if c['type'] in ('Slider','NumberInput') and not (Decimal(str(c.get('min',0)))<=number(v)<=Decimal(str(c.get('max',1e9)))):raise ValueError('Out of bounds')
            if c['type']=='Select' and v not in c['options']:raise ValueError('Invalid selection')
    # Non-editable fields cannot be changed by a forged client.
    editable={c['bind'] for c in doc['updateComponents'] if c['type'] in INPUTS or c['type']=='Table'}
    for k in model:
        if k not in editable and model[k]!=doc['updateDataModel'][k]:raise ValueError('Read-only data changed')
    button=next((c for c in doc['updateComponents'] if c['type']=='Button' and c['action_id']==action_id),None)
    if not button:raise ValueError('Action is not registered on this surface')
    from . import skills_engine
    skills_engine.check_chat_message(row['message_id'],button['handler'])
    return row,doc,button,model

def export_table(model,fmt):
    rows=model.get('rows')
    if not isinstance(rows,list) or not rows:raise ValueError('No comparison rows')
    columns=list(rows[0]);table=[columns]+[[exporter.guard(row.get(k,'')) for k in columns] for row in rows]
    warning=''
    if fmt=='xlsx':
        try:
            from openpyxl import Workbook
            p=exporter.output('xlsx');wb=Workbook();ws=wb.active
            for row in table:ws.append(row)
            wb.save(p);wb.close()
        except ImportError:fmt='csv';warning='openpyxl unavailable; CSV exported instead.'
    if fmt=='pdf':
        try:
            from reportlab.pdfgen import canvas
            from reportlab.lib.utils import simpleSplit
            if any(ord(x)>255 for row in table for v in row for x in v):raise ImportError('Unicode font unavailable')
            p=exporter.output('pdf');pdf=canvas.Canvas(str(p));y=800
            for row in table:
                for line in simpleSplit(' | '.join(row),'Helvetica',9,500):
                    if y<40:pdf.showPage();y=800
                    pdf.setFont('Helvetica',9);pdf.drawString(40,y,line);y-=14
            pdf.save()
        except ImportError:fmt='csv';warning='PDF support or Unicode font unavailable; CSV exported instead.'
    if fmt=='csv':
        p=exporter.output('csv')
        with p.open('w',encoding='utf-8-sig',newline='') as f:csv.writer(f).writerows(table)
    result=exporter.result(p);result['warning']=warning;return result

def execute(id,action_id,data):
    if tools.stopped:raise PermissionError('Emergency stop active')
    row,doc,button,m=action_spec(id,action_id,data);handler=button['handler']
    if handler=='save_biz_lead':
        result=business_ops.save('leads',{k:m.get(k,'') for k in ('customer_name','phone','inquiry_item','notes','budget_inr','follow_up_date')})
        patch={'status':'Lead saved','record_id':result['id']}
    elif handler=='create_biz_order':
        totals=quote_totals(m);items='; '.join(str(m.get('item'+str(i),''))+' × '+str(m.get('qty'+str(i),'0'))+' @ '+str(m.get('rate'+str(i),'0')) for i in range(1,4) if number(m.get('qty'+str(i),0))>0)
        record={'order_code':m.get('order_code',''),'customer_name':m.get('customer_name',''),'phone':m.get('phone',''),'item_summary':items,'subtotal_inr':totals['subtotal'],'gst_rate_pct':totals['gst_rate'],'status':'draft','notes':'Draft estimate; verify details.'}
        result=business_ops.save('orders',record);patch={'status':'Draft order saved','record_id':result['id'],'totals':totals}
    elif handler=='export_surface_csv':result=export_table(m,button.get('format','csv'));patch={'status':'Export ready','export':result}
    elif handler=='save_surface_knowledge':
        lines=['Comparison matrix']+[' | '.join(str(v) for v in r.values()) for r in m.get('rows',[])]
        result=knowledge.index_bytes('comparison.txt','\n'.join(lines).encode());patch={'status':'Saved to Knowledge Base','document_id':result['id']}
    elif handler=='queue_research_job':
        rid,jid=task_queue.create_research(m.get('topic',''),m.get('depth','quick'),[],False);patch={'status':'Research queued','research_id':rid,'queue_id':jid}
    elif handler=='save_memory_fact':result=memory_vault.save({'category':'surface','content':m.get('content',''),'source':'interactive surface','approved':True});patch={'status':'Memory saved','record_id':result['id']}
    else:raise ValueError('Unknown handler')
    doc['updateDataModel']=m
    with db.connect() as c:
        c.execute('UPDATE ui_surfaces SET document_json=?,updated_at=? WHERE id=?',(json.dumps(doc,ensure_ascii=False),time.time(),id))
        c.execute('INSERT INTO ui_surface_results(surface_id,result_json) VALUES(?,?) ON CONFLICT(surface_id) DO UPDATE SET result_json=excluded.result_json',(id,json.dumps(patch,ensure_ascii=False)))
    system_ops.audit('user','ui_action',id,'completed',{'handler':handler,'action_id':action_id})
    return {'updateDataModel':patch}


def generated_surfaces(thread_id,message_id,text):
    # Fenced JSON is inert unless it passes exactly the same server validator.
    results=[]
    for raw in re.findall(r'```a2ui\s*\n([\s\S]*?)\n```',text,re.I)[:3]:
        if len(raw)>30000:continue
        try:results.append(register(thread_id,message_id,json.loads(raw)))
        except (ValueError,TypeError,LookupError):continue
    return results


def ops_surface(source_type,source_id,fields):
    """Standalone operations review, validated by the standard data-only schema."""
    if source_type not in ('vision','ambient'):raise ValueError('Invalid review source')
    targets=['supplier-dues','inventory','orders'] if source_type=='vision' else ['leads','orders','calendar']
    model={'target':targets[0],'party_name':'','phone':'','bill_ref':'','items':'','dimensions_sqft':'','subtotal_inr':'0','gst_inr':'0','total_inr':'0','due_date':'','follow_up_date':'','order_code':'','quantity':'1','unit':'piece','notes':''}
    for k in model:
        if k in fields and k!='target':model[k]=str(fields[k] if fields[k] is not None else '')[:500].replace('<','').replace('>','').replace('\x00','')
    components=[{'id':'intro','type':'Text','label':'Extraction may be inaccurate. Edit and verify all values before saving.'},{'id':'target','type':'Select','label':'Save to','bind':'target','options':targets}]
    labels={'party_name':'Customer or supplier','phone':'Phone','bill_ref':'Bill reference','items':'Items and specifications','dimensions_sqft':'Dimensions / square feet','subtotal_inr':'Subtotal INR','gst_inr':'GST INR (reference)','total_inr':'Total INR','due_date':'Due / delivery date YYYY-MM-DD','follow_up_date':'Follow-up date YYYY-MM-DD','order_code':'Order code (required for orders)','quantity':'Inventory quantity','unit':'Inventory unit','notes':'Notes'}
    components += [{'id':k,'type':'Input','label':label,'bind':k} for k,label in labels.items()]
    components.append({'id':'save','type':'Button','label':'Review and save','action_id':'save','handler':'ops_review_save'})
    doc=validate({'createSurface':{'title':'Review extracted information'},'updateComponents':components,'updateDataModel':model})
    id=uuid.uuid4().hex;now=time.time()
    with db.connect() as c:c.execute('INSERT INTO ops_review_surfaces VALUES(?,?,?,?,?,?,?)',(id,source_type,source_id,json.dumps(doc,ensure_ascii=False),'pending',now,now))
    return {'surface_id':id,'standalone_ops':True,**doc}

def ops_get(id):
    with db.connect() as c:r=c.execute('SELECT * FROM ops_review_surfaces WHERE id=?',(id,)).fetchone()
    if not r:raise LookupError('Review surface not found')
    return dict(r)

def ops_review(id,model):
    row=ops_get(id);doc=validate(json.loads(row['document_json']));validate_model(model)
    if set(model)!=set(doc['updateDataModel']):raise ValueError('Review fields changed')
    validate({**doc,'updateDataModel':model})
    if row['status']!='pending':raise ValueError('Review already applied')
    return row

def ops_apply(id,model):
    if tools.stopped:raise PermissionError('Emergency stop active')
    ops_review(id,model);target=model['target'];now=time.time();rid=uuid.uuid4().hex
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        row=c.execute('SELECT status FROM ops_review_surfaces WHERE id=?',(id,)).fetchone()
        if not row or row['status']!='pending':raise ValueError('Review already applied')
        if target=='supplier-dues':
            result=business_ops._save(c,'supplier-dues',{'supplier_name':model['party_name'],'bill_ref':model['bill_ref'],'total_inr':model['total_inr'],'due_date':model['due_date'],'notes':model['notes']});rid=result['id']
        elif target=='inventory':
            result=business_ops._save(c,'inventory',{'item_name':model['items'],'unit':model['unit'],'quantity':model['quantity'],'category':'','reorder_level':'0','unit_cost_inr':'0'});rid=result['id']
        elif target=='orders':
            result=business_ops._save(c,'orders',{'order_code':model['order_code'],'customer_name':model['party_name'],'phone':model['phone'],'item_summary':model['items'],'subtotal_inr':model['subtotal_inr'],'gst_rate_pct':'0','status':'draft','delivery_date':model['due_date'],'notes':'Verify GST and totals. '+model['notes']});rid=result['id']
        elif target=='leads':
            result=business_ops._save(c,'leads',{'customer_name':model['party_name'],'phone':model['phone'],'inquiry_item':model['items'],'budget_inr':model['total_inr'],'follow_up_date':model['follow_up_date'],'notes':model['notes']});rid=result['id']
        elif target=='calendar':
            from . import ambient_calendar
            ambient_calendar.insert_item(c,{'title':model['items'] or model['party_name'],'item_type':'site_visit','event_date':model['due_date'],'notes':model['notes']},rid)
        else:raise ValueError('Unknown review target')
        c.execute("UPDATE ops_review_surfaces SET status='applied',updated_at=? WHERE id=?",(now,id))
        c.execute("INSERT INTO audit_log(actor,action,target,status,details_json,created_at) VALUES('user','ops_review_apply',?,'completed',?,?)",(id,json.dumps({'target':target,'record_id':rid}),now))
    result={'status':'Saved after approval','record_id':rid,'target':target}
    if model['due_date'] and target in ('orders','calendar'):
        from . import ambient_calendar
        result['conflicts']=ambient_calendar.check(model['due_date'],False)
    return result
