"""Deterministic, bounded tabular analysis. No generated code is executed."""
import csv
import io
import json
import re
import statistics
import time
import uuid
import zipfile
from decimal import Decimal, InvalidOperation, localcontext
from fractions import Fraction
from pathlib import Path
from PIL import Image,ImageDraw
from . import config,db,tools,system_ops,agent_model

MAX_UPLOAD=15*1024*1024
MAX_ROWS=50000
MAX_COLS=200
TABLES={'orders':'biz_orders','leads':'biz_leads','inventory':'biz_inventory','supplier-dues':'biz_supplier_dues'}

def dataset_path(id):
    if not isinstance(id,str) or not re.fullmatch(r'[0-9a-f]{32}\.(?:csv|xlsx)',id):raise ValueError('Invalid dataset id')
    folder=tools.safe_path('datasets');p=tools.safe_path('datasets/'+id)
    if p.parent!=folder:raise ValueError('Invalid dataset path')
    return p

def save(filename,data):
    if tools.stopped:raise PermissionError('Emergency stop active')
    ext=Path(filename).suffix.lower()
    if ext not in ('.csv','.xlsx') or not data or len(data)>MAX_UPLOAD:raise ValueError('Upload CSV or XLSX up to 15 MiB')
    id=uuid.uuid4().hex+ext;p=dataset_path(id);p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(data)
    try:load({'type':'dataset','id':id})
    except (csv.Error,zipfile.BadZipFile,KeyError,UnicodeError) as e:
        p.unlink(missing_ok=True);raise ValueError('Invalid dataset file') from e
    except Exception:p.unlink(missing_ok=True);raise
    return {'id':id,'name':Path(filename).name[:180]}

def header(values):
    if not values or len(values)>MAX_COLS:raise ValueError('Dataset must have 1–200 columns')
    result=[str(x if x is not None else '').strip() for x in values]
    if any(not x or len(x)>200 for x in result) or len(set(result))!=len(result):raise ValueError('Headers must be unique, nonempty and at most 200 characters')
    return result

def normalize(rows):
    out=[]
    for row in rows:
        if len(out)>=MAX_ROWS:raise ValueError('Dataset exceeds 50000 rows')
        if any(len(str(v))>10000 for v in row.values() if v is not None):raise ValueError('Cell exceeds limit')
        out.append({k:('' if v is None else str(v)) for k,v in row.items()})
    return out

def load(source):
    if not isinstance(source,dict):raise ValueError('Invalid source')
    if source.get('type')=='business' and set(source)=={'type','name'} and source['name'] in TABLES:
        with db.connect() as c:
            table=TABLES[source['name']];columns=[r[1] for r in c.execute('PRAGMA table_info('+table+')')];rows=c.execute('SELECT * FROM '+table+' LIMIT ?', (MAX_ROWS+1,)).fetchall()
        return columns,normalize([dict(r) for r in rows])
    if source.get('type')!='dataset' or set(source)!={'type','id'}:raise ValueError('Invalid source')
    p=dataset_path(source['id'])
    if not p.is_file() or p.stat().st_size>MAX_UPLOAD:raise ValueError('Dataset not found or too large')
    if p.suffix=='.csv':
        with p.open('r',encoding='utf-8-sig',errors='strict',newline='') as f:
            reader=csv.reader(f);cols=header(next(reader,[]));rows=[]
            for values in reader:
                if len(values)>len(cols):raise ValueError('CSV row has too many columns')
                rows.append(dict(zip(cols,values+['']*(len(cols)-len(values)))))
                if len(rows)>MAX_ROWS:raise ValueError('Dataset exceeds 50000 rows')
        return cols,normalize(rows)
    try:from openpyxl import load_workbook
    except ImportError:raise ValueError('XLSX analysis requires openpyxl')
    with zipfile.ZipFile(p) as z:
        if len(z.infolist())>3000 or sum(x.file_size for x in z.infolist())>60*1024*1024:raise ValueError('Spreadsheet expands beyond limit')
    wb=load_workbook(p,read_only=True,data_only=True,keep_links=False)
    try:
        ws=wb.active
        if ws.max_column>MAX_COLS or ws.max_row>MAX_ROWS+1:raise ValueError('Spreadsheet dimensions exceed limit')
        it=ws.iter_rows(values_only=True);cols=header(next(it,[]));rows=[]
        for vals in it:
            if len(vals)>len(cols) and any(v is not None for v in vals[len(cols):]):raise ValueError('Spreadsheet row has too many columns')
            rows.append(dict(zip(cols,list(vals[:len(cols)])+[None]*max(0,len(cols)-len(vals)))))
            if len(rows)>MAX_ROWS:raise ValueError('Dataset exceeds 50000 rows')
        return cols,normalize(rows)
    finally:wb.close()

def number(value):
    if value is None or str(value).strip()=='':return None
    s=str(value).strip()
    if len(s)>100 or not re.fullmatch(r'[+-]?\d+(?:\.\d+)?',s):return None
    try:
        n=Decimal(s)
        if not n.is_finite() or n.adjusted()>30 or n.adjusted()<-30:return None
        return n
    except InvalidOperation:return None

def show(n):
    if n==0:return '0'
    return format(n,'f')

def profile(source):
    cols,rows=load(source);stats=[]
    try:
        import pandas as pd
        frame=pd.DataFrame(rows,columns=cols,dtype=object);engine='pandas + Decimal'
    except ImportError:
        frame=None;engine='stdlib + Decimal'
    with localcontext() as ctx:
        ctx.prec=100
        for col in cols:
            raw=frame[col].tolist() if frame is not None else [r[col] for r in rows]
            values=[v for v in raw if str(v).strip()];nums=[number(v) for v in values];numeric=bool(values) and all(n is not None for n in nums)
            item={'name':col,'type':'number' if numeric else 'text','missing':len(rows)-len(values)}
            if numeric:
                ordered=sorted(nums);count=len(nums);median=(ordered[(count-1)//2]+ordered[count//2])/2
                item['stats']={'sum':show(sum(nums,Decimal(0))),'mean':show(sum(nums,Decimal(0))/count),'mean_exact':str(Fraction(sum(nums,Decimal(0)))/count),'median':show(median),'min':show(min(nums)),'max':show(max(nums))}
            stats.append(item)
    return {'rows':len(rows),'columns':len(cols),'fields':stats,'engine':engine}

def validate(spec,cols):
    if not isinstance(spec,dict) or set(spec)-{'filters','group_by','metric_col','agg','sort_desc','top_n','chart_type'}:raise ValueError('Invalid analysis specification')
    filters=spec.get('filters',[]);group=spec.get('group_by','');metric=spec.get('metric_col','');agg=spec.get('agg','count');sort=spec.get('sort_desc',True);top=spec.get('top_n',20);chart=spec.get('chart_type','none')
    if not isinstance(filters,list) or len(filters)>10 or group not in ['']+cols or metric not in ['']+cols or agg not in ('sum','mean','count','min','max') or (agg!='count' and not metric) or type(sort)!=bool or type(top)!=int or not 1<=top<=100 or chart not in ('bar','line','pie','none'):raise ValueError('Invalid analysis specification')
    for f in filters:
        if not isinstance(f,dict) or set(f)!={'column','op','value'} or f['column'] not in cols or f['op'] not in ('eq','ne','contains','gt','gte','lt','lte') or not isinstance(f['value'],(str,int,float)) or isinstance(f['value'],bool) or len(str(f['value']))>500:raise ValueError('Invalid filter')
    return {'filters':filters,'group_by':group,'metric_col':metric,'agg':agg,'sort_desc':sort,'top_n':top,'chart_type':chart}

def matches(row,filters):
    for f in filters:
        value=row[f['column']];target=str(f['value']);op=f['op']
        if op=='eq' and value!=target:return False
        if op=='ne' and value==target:return False
        if op=='contains' and target.casefold() not in value.casefold():return False
        if op in ('gt','gte','lt','lte'):
            a=number(value);b=number(target)
            if a is None or b is None:return False
            if not {'gt':a>b,'gte':a>=b,'lt':a<b,'lte':a<=b}[op]:return False
    return True

def aggregate(cols,rows,spec):
    spec=validate(spec,cols);groups={}
    for row in rows:
        if not matches(row,spec['filters']):continue
        key=row[spec['group_by']] if spec['group_by'] else 'All rows';groups.setdefault(key,[]).append(row)
    results=[]
    with localcontext() as ctx:
        ctx.prec=100
        for key,items in groups.items():
            vals=[number(x[spec['metric_col']]) for x in items] if spec['metric_col'] else []
            vals=[v for v in vals if v is not None];agg=spec['agg']
            if agg=='count':v=Decimal(len(items))
            elif not vals:continue
            elif agg=='sum':v=sum(vals,Decimal(0))
            elif agg=='mean':v=sum(vals,Decimal(0))/len(vals)
            elif agg=='min':v=min(vals)
            else:v=max(vals)
            results.append({'group':key,'value':show(v),'value_exact':str(Fraction(sum(vals,Decimal(0)))/len(vals)) if agg=='mean' else show(v),'rows':len(items),'numeric_count':len(vals)})
    results.sort(key=lambda x:Decimal(x['value']),reverse=spec['sort_desc']);return spec,results[:spec['top_n']]

def chart(rows,kind):
    if not rows or kind=='none':return ''
    if tools.stopped:raise PermissionError('Emergency stop active')
    vals=[float(Decimal(r['value'])) for r in rows[:20]]
    if kind=='pie' and (any(v<0 for v in vals) or not sum(vals)):raise ValueError('Pie chart requires positive values')
    label=lambda s:str(s).encode('latin-1','replace').decode('latin-1')
    p=tools.safe_path('outputs/charts/chart-'+uuid.uuid4().hex+'.png');p.parent.mkdir(parents=True,exist_ok=True)
    try:
        from matplotlib.figure import Figure
        from matplotlib.backends.backend_agg import FigureCanvasAgg
    except ImportError:pass
    else:
        fig=Figure(figsize=(9,5.2),tight_layout=True);FigureCanvasAgg(fig);ax=fig.subplots()
        labels=[r['group'][:25] for r in rows[:20]]
        if kind=='pie':ax.pie(vals,labels=labels)
        elif kind=='line':ax.plot(range(len(vals)),vals,marker='o');ax.set_xticks(range(len(vals)),labels,rotation=45,ha='right')
        else:ax.bar(range(len(vals)),vals);ax.set_xticks(range(len(vals)),labels,rotation=45,ha='right')
        ax.set_title('Dataset analysis');fig.savefig(p,format='png');return 'outputs/charts/'+p.name
    img=Image.new('RGB',(900,520),'white');draw=ImageDraw.Draw(img);draw.text((30,18),'Dataset analysis - '+kind,fill='#243447')
    if kind=='pie':
        start=0
        for idx,(row,val) in enumerate(zip(rows[:20],vals)):
            end=start+360*val/sum(vals);color=['#3974ab','#37a27b','#d39f40','#a75f99','#69a9b1'][idx%5];draw.pieslice((45,60,430,445),start,end,fill=color);draw.text((465,65+idx*21),label(row['group'])[:34]+' : '+row['value'][:22],fill='#263746');start=end
    else:
        scale=max(max(abs(v) for v in vals),1);zero=260;points=[]
        for idx,(row,val) in enumerate(zip(rows[:20],vals)):
            y=60+idx*21;x=zero+val/scale*450;draw.text((10,y),label(row['group'])[:26],fill='#263746');draw.line((zero,y,zero,y+16),fill='#cccccc')
            if kind=='bar':draw.rectangle((min(zero,x),y,max(zero,x),y+13),fill='#3974ab')
            else:points.append((x,y+7));draw.ellipse((x-3,y+4,x+3,y+10),fill='#3974ab')
            draw.text((min(730,max(270,int(x)+6)),y),row['value'][:20],fill='#263746')
        if kind=='line' and len(points)>1:draw.line(points,fill='#3974ab',width=2)
    img.save(p,'PNG');return 'outputs/charts/'+p.name

def execute(source,spec):
    if tools.stopped:raise PermissionError('Emergency stop active')
    cols,rows=load(source);spec,result=aggregate(cols,rows,spec);path=chart(result,spec['chart_type'])
    system_ops.audit('user','dataset_analysis',source.get('type',''),'completed',{'aggregation':spec['agg'],'row_count':len(rows)})
    return {'spec':spec,'rows':result,'chart_path':path,'chart_url':('/api/analyst/chart/'+Path(path).name if path else ''),'takeaway':('Top result: '+result[0]['group']+' = '+result[0]['value'] if result else 'No rows matched the validated query.')}

async def ask(source,question,allow_cloud=False):
    if not isinstance(question,str) or not question.strip() or len(question)>2000:raise ValueError('Invalid question')
    prof=await __import__('asyncio').to_thread(profile,source)
    prompt='Question: '+question+'\nColumns and inferred types: '+json.dumps(prof['fields'],ensure_ascii=False)
    spec,_=await agent_model.json_value(prompt,'Return only JSON: {"filters":[],"group_by":"", "metric_col":"", "agg":"sum|mean|count|min|max", "sort_desc":true, "top_n":20, "chart_type":"bar|line|pie|none"}. Filters use {"column":"...","op":"eq|ne|contains|gt|gte|lt|lte","value":"..."}. Choose actual column names, use one actual aggregation and chart type. Never provide code.',allow_cloud)
    return await __import__('asyncio').to_thread(execute,source,spec)
