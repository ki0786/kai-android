"""Private exports with spreadsheet formula protection and safe output paths."""
import csv
import html
import io
import json
import uuid
import zipfile
from urllib.parse import quote
from . import config, db, tools, business_ops, system_ops

FIELDS={
 'Orders':['order_code','customer_name','phone','item_summary','subtotal_inr','gst_rate_pct','cgst_inr','sgst_inr','total_inr','advance_inr','balance_inr','delivery_date','status','notes'],
 'Leads':['customer_name','phone','inquiry_item','notes','budget_inr','follow_up_date','status'],
 'Inventory':['item_name','category','unit','quantity','reorder_level','unit_cost_inr'],
 'Supplier Dues':['supplier_name','bill_ref','total_inr','paid_inr','balance_inr','due_date','status','notes']}

def guard(value):
    s=str(value if value is not None else '')
    if s.lstrip().startswith(('=','+','-','@','\t','\r')):s="'"+s
    return s

def output(ext):
    if tools.stopped:raise PermissionError('Emergency stop active')
    folder=tools.safe_path('outputs/exports');folder.mkdir(parents=True,exist_ok=True)
    p=tools.safe_path('outputs/exports/export-'+uuid.uuid4().hex+'.'+ext)
    if p.parent!=folder:raise ValueError('Invalid export path')
    return p

def result(p,requested=None):
    rel='outputs/exports/'+p.name
    return {'path':rel,'url':'/api/file?path='+quote(rel,safe=''),'format':p.suffix[1:],'requested_format':requested or p.suffix[1:]}

def business_data():
    with db.connect() as c:
        c.execute('BEGIN')
        rows={label:[dict(x) for x in c.execute('SELECT * FROM '+table+' ORDER BY rowid')] for label,table in [('Orders','biz_orders'),('Leads','biz_leads'),('Inventory','biz_inventory'),('Supplier Dues','biz_supplier_dues')]}
    # Exact canonical decimal values stored in records are exported as text.
    summary=[['Metric','Value'],['Orders',str(len(rows['Orders']))],['Leads',str(len(rows['Leads']))],['Inventory items',str(len(rows['Inventory']))],['Supplier dues',str(len(rows['Supplier Dues']))]]
    sheets={'Summary':summary}
    for label,items in rows.items():sheets[label]=[FIELDS[label]]+[[guard(row.get(k,'')) for k in FIELDS[label]] for row in items]
    return sheets

def business_xlsx():
    sheets=business_data()
    try:
        from openpyxl import Workbook
        from openpyxl.styles import Font,PatternFill
        from openpyxl.utils import get_column_letter
    except ImportError:
        p=output('zip')
        with zipfile.ZipFile(p,'w',zipfile.ZIP_DEFLATED) as z:
            for name,rows in sheets.items():
                f=io.StringIO(newline='');csv.writer(f).writerows(rows);z.writestr(name+'.csv',f.getvalue().encode('utf-8-sig'))
        r=result(p,'xlsx');r['warning']='openpyxl unavailable; exported CSV bundle instead.'
    else:
        p=output('xlsx');wb=Workbook();wb.remove(wb.active)
        for name,rows in sheets.items():
            ws=wb.create_sheet(name)
            for row in rows:ws.append(row)
            ws.freeze_panes='A2';ws.auto_filter.ref=ws.dimensions
            for cell in ws[1]:cell.font=Font(bold=True,color='FFFFFF');cell.fill=PatternFill('solid',fgColor='263E50')
            for i in range(1,len(rows[0])+1):ws.column_dimensions[get_column_letter(i)].width=min(36,max(14,len(str(rows[0][i-1]))+3))
        wb.save(p);wb.close();r=result(p)
    system_ops.audit('user','export_business',p.name,'completed',{'format':r['format']});return r

def contents(kind,id):
    if not isinstance(id,str) or not id or len(id)>100:raise ValueError('Invalid document id')
    if kind in ('quote','invoice'):
        o=business_ops.get('orders',id)
        pairs=[('Business',config.BUSINESS_NAME),('GSTIN',config.BUSINESS_GSTIN),('Phone',config.BUSINESS_PHONE)]+[(f.replace('_',' ').title(),o[f]) for f in FIELDS['Orders']]
        return kind.title()+' - '+o['order_code'],'\n'.join(k+': '+str(v) for k,v in pairs)+'\n\nReview tax applicability and invoice details with your tax adviser.'
    if kind=='visual_qa':
        from . import vision_ops
        report=vision_ops.get(id);return 'Visual QA: '+report['title'],json.dumps(report['report'],ensure_ascii=False,indent=2)+'\n\nAI estimates are not a substitute for a physical inspection.'
    if kind=='workout_plan':
        from . import reel_vault
        plan=reel_vault.plan_get(id);return 'Workout plan: '+plan['name'],plan['plan_markdown']
    if kind=='research':
        from . import deep_research
        job=deep_research.get(id)
        if job['status']!='completed':raise ValueError('Research is not completed')
        return 'Research dossier: '+job['topic'],job['report_md']
    if kind=='chat':
        if not db.exists(id):raise LookupError('Thread not found')
        from . import life_os
        if life_os.private_thread(id):raise PermissionError('Private finance conversations cannot be exported')
        rows=db.messages(id)
        return 'Chat thread', '\n\n'.join(str(r['role']).upper()+':\n'+str(r['content']) for r in rows)
    if kind=='routine':
        with db.connect() as c:r=c.execute('SELECT output_path FROM routine_runs WHERE id=?',(id,)).fetchone()
        if not r or not r['output_path']:raise LookupError('Routine output not found')
        p=tools.safe_path(r['output_path'])
        if not p.is_file() or p.stat().st_size>1000000:raise ValueError('Invalid routine output')
        return 'Routine output',p.read_text(encoding='utf-8',errors='replace')
    raise ValueError('Unknown document type')

def document(kind,id,fmt):
    if fmt=='xlsx' and kind=='research':return research_xlsx(id)
    if fmt not in ('pdf','html','md'):raise ValueError('Unsupported format')
    if tools.stopped:raise PermissionError('Emergency stop active')
    title,text=contents(kind,id);title=title[:200];text=text[:1000000]
    warning=''
    if fmt=='pdf' and any(ord(ch)>255 for ch in title+text):
        fmt='html';warning='This text needs a Unicode font; exported print-ready HTML instead of PDF.'
    if fmt=='pdf':
        try:
            from reportlab.pdfgen import canvas
            from reportlab.lib.pagesizes import A4
            from reportlab.lib.utils import simpleSplit
        except ImportError:
            fmt='html';warning='reportlab unavailable; exported print-ready HTML instead.'
    p=output(fmt)
    if fmt=='pdf':
        c=canvas.Canvas(str(p),pagesize=A4);w,h=A4;c.setTitle(title);y=h-50
        def line(value,font='Helvetica',size=10):
            nonlocal y
            if y<45:c.showPage();y=h-50
            c.setFont(font,size);c.drawString(40,y,value);y-=size+5
        line(title,'Helvetica-Bold',15);line('')
        for paragraph in text.splitlines():
            lines=simpleSplit(paragraph or ' ', 'Helvetica',10,w-80) or ['']
            for part in lines:line(part)
        c.save()
    elif fmt=='md':p.write_text('# '+title.replace('\n',' ')+'\n\n'+text,encoding='utf-8')
    else:p.write_text('<!doctype html><html><head><meta charset="utf-8"><title>'+html.escape(title)+'</title><style>body{font:14px system-ui;max-width:760px;margin:40px auto;color:#17202b}pre{white-space:pre-wrap;font:inherit;line-height:1.5}@media print{body{margin:0}}</style></head><body><h1>'+html.escape(title)+'</h1><pre>'+html.escape(text)+'</pre></body></html>',encoding='utf-8')
    r=result(p,'pdf' if warning else fmt)
    if warning:r['warning']=warning
    system_ops.audit('user','export_document',p.name,'completed',{'kind':kind,'format':fmt});return r

def research_xlsx(id):
    from . import deep_research
    job=deep_research.get(id)
    if job['status']!='completed':raise ValueError('Research is not completed')
    sheets={'Dossier':[['Report line']]+[[guard(line[:32000])] for line in job['report_md'].splitlines()], 'Sources':[['Title','URL','Excerpt']]+[[guard(s['title']),guard(s['url']),guard(s['excerpt'])] for s in job['sources']]}
    try:from openpyxl import Workbook
    except ImportError:
        p=output('zip')
        with zipfile.ZipFile(p,'w',zipfile.ZIP_DEFLATED) as z:
            for name,rows in sheets.items():
                f=io.StringIO(newline='');csv.writer(f).writerows(rows);z.writestr(name+'.csv',f.getvalue().encode('utf-8-sig'))
        r=result(p,'xlsx');r['warning']='openpyxl unavailable; exported CSV bundle instead.'
    else:
        p=output('xlsx');wb=Workbook();wb.remove(wb.active)
        for name,rows in sheets.items():
            ws=wb.create_sheet(name)
            for row in rows:ws.append(row)
            ws.freeze_panes='A2';ws.column_dimensions['A'].width=60
        wb.save(p);wb.close();r=result(p)
    system_ops.audit('user','export_document',p.name,'completed',{'kind':'research','format':r['format']});return r
