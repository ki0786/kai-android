"""Ledger stores monetary values as canonical decimal strings, never SQLite floats."""
import html
import json
import re
import time
import uuid
from datetime import date
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from . import config, db, tools

SPECS={
 'leads':{'customer_name':'text!','phone':'text','inquiry_item':'text','notes':'text','budget_inr':'money','follow_up_date':'date','status':'lead_status'},
 'orders':{'order_code':'text!','customer_name':'text!','phone':'text','item_summary':'text!','subtotal_inr':'money','gst_rate_pct':'rate','advance_inr':'money','delivery_date':'date','status':'order_status','notes':'text'},
 'inventory':{'item_name':'text!','category':'text','unit':'text!','quantity':'qty','reorder_level':'qty','unit_cost_inr':'money'},
 'supplier-dues':{'supplier_name':'text!','bill_ref':'text','total_inr':'money','paid_inr':'money','due_date':'date','notes':'text'},
}
TABLE={'leads':'biz_leads','orders':'biz_orders','inventory':'biz_inventory','supplier-dues':'biz_supplier_dues'}
STATUS={'lead_status':('new','contacted','quoted','converted','lost'),'order_status':('draft','new','in_production','ready','delivered','cancelled')}
TWO=Decimal('0.01')

def number(value, kind):
    try:
        if isinstance(value,bool) or not re.fullmatch(r'\d+(?:\.\d{1,'+('3' if kind=='qty' else '2')+r'})?',str(value)): raise ValueError()
        d=Decimal(str(value))
        if not d.is_finite() or d>Decimal('1000000000') or (kind=='rate' and d>100): raise ValueError()
        return d.quantize(Decimal('0.001') if kind=='qty' else TWO, rounding=ROUND_HALF_UP)
    except (ValueError,InvalidOperation): raise ValueError('Invalid non-negative '+kind+' (max 1,000,000,000; no excess decimals)')

def clean(kind, data):
    if kind not in SPECS or not isinstance(data,dict): raise ValueError('Invalid business record')
    spec=SPECS[kind]
    derived={'cgst_inr','sgst_inr','total_inr','balance_inr'} if kind=='orders' else ({'status','balance_inr'} if kind=='supplier-dues' else set())
    extra=set(data)-set(spec)-derived-{'id','created_at','updated_at'}
    if extra: raise ValueError('Unknown fields: '+', '.join(sorted(extra)))
    out={}
    for field,typ in spec.items():
        v=data.get(field,'new' if typ in STATUS else ('0' if typ in ('money','rate','qty') else ''))
        if typ.startswith('text'):
            if not isinstance(v,str) or len(v)>2000 or '\x00' in v or (typ.endswith('!') and not v.strip()): raise ValueError('Invalid '+field)
            out[field]=v.strip()
        elif typ=='date':
            if not isinstance(v,str) or len(v)>10: raise ValueError('Invalid '+field)
            if v:
                try: date.fromisoformat(v)
                except ValueError: raise ValueError('Invalid '+field+'; use YYYY-MM-DD')
            out[field]=v
        elif typ in STATUS:
            if v not in STATUS[typ]: raise ValueError('Invalid status')
            out[field]=v
        else: out[field]=str(number(v,typ))
    if kind=='orders':
        subtotal=Decimal(out['subtotal_inr']);rate=Decimal(out['gst_rate_pct']);advance=Decimal(out['advance_inr'])
        # Explicit policy: independently round CGST and SGST half-up to paise.
        half=(subtotal*rate/Decimal('200')).quantize(TWO,rounding=ROUND_HALF_UP)
        total=subtotal+half+half
        if advance>total: raise ValueError('Advance cannot exceed total')
        out.update(cgst_inr=str(half),sgst_inr=str(half),total_inr=str(total),balance_inr=str(total-advance))
    if kind=='supplier-dues':
        total=Decimal(out['total_inr']);paid=Decimal(out['paid_inr'])
        if paid>total: raise ValueError('Paid amount cannot exceed total')
        out.update(balance_inr=str(total-paid),status=('paid' if total==paid else 'partial' if paid>0 else 'open'))
    return out

def list_records(kind):
    if kind not in TABLE: raise ValueError('Unknown record type')
    with db.connect() as c: return [dict(r) for r in c.execute('SELECT * FROM '+TABLE[kind]+' ORDER BY updated_at DESC')]

def get(kind,id):
    if kind not in TABLE: raise ValueError('Unknown record type')
    with db.connect() as c:
        row=c.execute('SELECT * FROM '+TABLE[kind]+' WHERE id=?',(id,)).fetchone()
        if not row: raise LookupError('Record not found')
        return dict(row)

def _save(c,kind,data,id=None,expected=None):
    if kind not in TABLE: raise ValueError('Unknown record type')
    if id:
        row=c.execute('SELECT * FROM '+TABLE[kind]+' WHERE id=?',(id,)).fetchone()
        if not row: raise LookupError('Record not found')
        if expected is not None and row['updated_at']!=expected: raise FileExistsError('Record changed since approval was requested; retry')
        data={**dict(row),**data}
    values=clean(kind,data);now=time.time()
    if id:
        c.execute('UPDATE '+TABLE[kind]+' SET '+','.join(k+'=?' for k in values)+',updated_at=? WHERE id=?',(*values.values(),now,id))
    else:
        id=uuid.uuid4().hex;values={'id':id,**values,'updated_at':now}
        if kind!='inventory':values['created_at']=now
        c.execute('INSERT INTO '+TABLE[kind]+' ('+','.join(values)+') VALUES ('+','.join('?' for _ in values)+')',tuple(values.values()))
    return dict(c.execute('SELECT * FROM '+TABLE[kind]+' WHERE id=?',(id,)).fetchone())

def save(kind,data,id=None,expected=None):
    if tools.stopped: raise PermissionError('Emergency stop active')
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE');return _save(c,kind,data,id,expected)

def payment(kind,id,amount,expected=None):
    if tools.stopped: raise PermissionError('Emergency stop active')
    if kind not in ('orders','supplier-dues'): raise ValueError('Payments only apply to orders and supplier dues')
    amount=number(amount,'money')
    if amount<=0: raise ValueError('Payment must be positive')
    key='advance_inr' if kind=='orders' else 'paid_inr'
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        row=c.execute('SELECT * FROM '+TABLE[kind]+' WHERE id=?',(id,)).fetchone()
        if not row: raise LookupError('Record not found')
        if expected is not None and row['updated_at']!=expected: raise FileExistsError('Record changed since approval was requested; retry')
        return _save(c,kind,{key:str(Decimal(row[key])+amount)},id)

def delete(kind,id,expected=None):
    if tools.stopped: raise PermissionError('Emergency stop active')
    if kind not in TABLE: raise ValueError('Unknown record type')
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        row=c.execute('SELECT updated_at FROM '+TABLE[kind]+' WHERE id=?',(id,)).fetchone()
        if not row: raise LookupError('Record not found')
        if expected is not None and row['updated_at']!=expected: raise FileExistsError('Record changed since approval was requested; retry')
        c.execute('DELETE FROM '+TABLE[kind]+' WHERE id=?',(id,))

def summary():
    with db.connect() as c:
        c.execute('BEGIN')
        all_rows={k:[dict(r) for r in c.execute('SELECT * FROM '+v)] for k,v in TABLE.items()}
    leads=all_rows['leads'];orders=all_rows['orders'];stock=all_rows['inventory'];dues=all_rows['supplier-dues']
    active=[x for x in orders if x['status'] not in ('draft','delivered','cancelled')]
    return {'open_leads':sum(x['status'] not in ('converted','lost') for x in leads),'active_orders':len(active),
            'customer_balance_inr':str(sum((Decimal(x['balance_inr']) for x in orders if x['status'] not in ('draft','cancelled')),Decimal('0.00'))),
            'low_stock_items':[x for x in stock if Decimal(x['quantity'])<=Decimal(x['reorder_level'])],
            'supplier_dues_inr':str(sum((Decimal(x['balance_inr']) for x in dues),Decimal('0.00')))}

def export_data():
    with db.connect() as c:
        c.execute('BEGIN')
        records={k:[dict(r) for r in c.execute('SELECT * FROM '+v)] for k,v in TABLE.items()}
    return {'format':'business-ops-v1','records':records}

def import_data(data):
    if tools.stopped: raise PermissionError('Emergency stop active')
    if not isinstance(data,dict) or data.get('format')!='business-ops-v1' or not isinstance(data.get('records'),dict) or set(data['records'])!=set(TABLE): raise ValueError('Invalid business backup')
    records=data['records']
    if any(not isinstance(v,list) for v in records.values()): raise ValueError('Invalid backup records')
    # Append only, atomically; validate every record and reject duplicate order codes.
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        for kind,items in records.items():
            for item in items: _save(c,kind,item)
    return {k:len(v) for k,v in records.items()}

def quote(id,document_type='quote'):
    if tools.stopped: raise PermissionError('Emergency stop active')
    if document_type not in ('quote','invoice'): raise ValueError('Invalid document type')
    order=get('orders',id);esc=lambda x:html.escape(str(x),quote=True)
    folder=tools.safe_path('outputs/invoices');folder.mkdir(parents=True,exist_ok=True)
    name=document_type+'-'+uuid.uuid4().hex+'.html';path=tools.safe_path('outputs/invoices/'+name)
    rows=[('Order',order['order_code']),('Customer',order['customer_name']),('Phone',order['phone']),('Item',order['item_summary']),('Subtotal (INR)',order['subtotal_inr']),('GST rate (%)',order['gst_rate_pct']),('CGST (INR)',order['cgst_inr']),('SGST (INR)',order['sgst_inr']),('Total (INR)',order['total_inr']),('Advance (INR)',order['advance_inr']),('Balance (INR)',order['balance_inr']),('Delivery date',order['delivery_date']),('Notes',order['notes'])]
    page='<!doctype html><html><head><meta charset="utf-8"><title>'+esc(document_type.title())+'</title><style>body{font:16px system-ui;max-width:760px;margin:40px auto;padding:20px;color:#17202b}h1{border-bottom:2px solid #27364a}table{width:100%;border-collapse:collapse}td{padding:10px;border-bottom:1px solid #ddd}td:first-child{font-weight:bold;width:36%}p{white-space:pre-wrap}</style></head><body><h1>'+esc(document_type.title())+'</h1><p>'+esc(config.BUSINESS_NAME)+'<br>GSTIN: '+esc(config.BUSINESS_GSTIN)+'<br>Phone: '+esc(config.BUSINESS_PHONE)+'</p><table>'+''.join('<tr><td>'+esc(k)+'</td><td>'+esc(v)+'</td></tr>' for k,v in rows)+'</table><p>Review tax applicability and invoice details with your tax adviser.</p></body></html>'
    path.write_text(page,encoding='utf-8');return {'path':'outputs/invoices/'+name,'url':'/api/file?path=outputs%2Finvoices%2F'+name}
