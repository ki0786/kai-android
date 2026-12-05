"""Local knowledge indexing and retrieval. Documents and extracted text stay on disk."""
import csv
import io
import json
import math
import re
import time
import uuid
import zipfile
from pathlib import Path
import httpx
from pypdf import PdfReader
try:
    from openpyxl import load_workbook
except ImportError:
    load_workbook = None
from . import config, db, tools

MAX_UPLOAD=15*1024*1024
MAX_TEXT=500_000
MAX_CHUNKS=700
ALLOWED={'.txt','.md','.csv','.json','.pdf','.xlsx'}

def folder():
    p=tools.safe_path('knowledge')
    p.mkdir(parents=True,exist_ok=True)
    return p

def sections(path):
    ext=path.suffix.lower()
    if ext in ('.txt','.md','.json'):
        return [('text',path.read_text(encoding='utf-8-sig',errors='replace')[:MAX_TEXT])]
    if ext=='.pdf':
        reader=PdfReader(str(path),strict=False)
        if reader.is_encrypted: raise ValueError('Encrypted PDF is not supported')
        if len(reader.pages)>100: raise ValueError('PDF exceeds 100 pages')
        result=[]; total=0
        for n,page in enumerate(reader.pages,1):
            text=(page.extract_text() or '')[:MAX_TEXT-total];total+=len(text)
            if text.strip(): result.append((f'page {n}',text))
            if total>=MAX_TEXT: break
        return result
    if ext=='.csv':
        result=[];total=0
        with path.open('r',encoding='utf-8-sig',errors='replace',newline='') as f:
            reader=csv.reader(f)
            for i,row in enumerate(reader,1):
                if i>5000 or total>=MAX_TEXT: break
                text=' | '.join(str(v)[:1000] for v in row[:100])[:3000]
                if text.strip(): result.append((f'row {i}',text));total+=len(text)
        return result
    if ext=='.xlsx':
        if load_workbook is None: raise ValueError('XLSX indexing requires optional openpyxl')
        with zipfile.ZipFile(path) as z:
            if sum(i.file_size for i in z.infolist())>60*1024*1024 or len(z.infolist())>3000: raise ValueError('Spreadsheet is too large when expanded')
        wb=load_workbook(path,read_only=True,data_only=True,keep_links=False)
        result=[];total=0;rows=0
        try:
            for sheet in wb.worksheets[:30]:
                for i,row in enumerate(sheet.iter_rows(max_col=100,values_only=True),1):
                    rows+=1
                    if rows>5000 or total>=MAX_TEXT: break
                    text=' | '.join(str(v)[:1000] if v is not None else '' for v in row).strip(' |')[:3000]
                    if text: result.append((f'sheet {sheet.title}, row {i}',text));total+=len(text)
                if rows>5000 or total>=MAX_TEXT: break
        finally: wb.close()
        return result
    raise ValueError('Unsupported file type')

def make_chunks(parts):
    result=[]
    for loc,text in parts:
        for start in range(0,len(text),1000):
            chunk=text[start:start+1100].strip()
            if chunk: result.append((loc,chunk))
            if len(result)>=MAX_CHUNKS:return result
    return result

def embeddings(texts):
    if not config.KNOWLEDGE_EMBEDDINGS or not texts: return None
    model=config.KNOWLEDGE_EMBED_MODEL
    if not re.fullmatch(r'[A-Za-z0-9_.:-]{1,150}',model) or '..' in model: return None
    try:
        with httpx.Client(timeout=20,follow_redirects=False) as c:
            r=c.post(config.OLLAMA_URL+'/api/embed',json={'model':model,'input':texts});r.raise_for_status()
            vectors=r.json()['embeddings']
            if len(vectors)!=len(texts) or any(not isinstance(v,list) or not v or len(v)>8192 or any(type(x) not in (int,float) or not math.isfinite(x) for x in v) for v in vectors): return None
            return vectors
    except (httpx.HTTPError,KeyError,ValueError,TypeError): return None

def index_bytes(filename,data):
    name=''.join(c for c in Path(filename.replace('\\','/')).name if ord(c)>=32 and ord(c)!=127)[:180]
    ext=Path(name).suffix.lower()
    if ext not in ALLOWED: raise ValueError('Supported formats: PDF, XLSX, CSV, TXT, Markdown, JSON')
    if not data or len(data)>MAX_UPLOAD: raise ValueError('File must be nonempty and at most 15 MiB')
    id=uuid.uuid4().hex; stored=id+ext; path=tools.safe_path('knowledge/'+stored)
    if path.parent!=folder().resolve(): raise ValueError('Invalid knowledge path')
    try:
        path.write_bytes(data)
        chunks=make_chunks(sections(path))
        if not chunks: raise ValueError('No text extracted; scanned PDFs need OCR before upload')
        vectors=None
        if config.KNOWLEDGE_EMBEDDINGS:
            vectors=[]
            for i in range(0,len(chunks),16):
                batch=embeddings([x[1] for x in chunks[i:i+16]])
                if batch is None: vectors=None;break
                vectors.extend(batch)
        with db.connect() as con:
            con.execute('INSERT INTO knowledge_documents VALUES (?,?,?,?,?,?)',(id,name,stored,time.time(),len(chunks),config.KNOWLEDGE_EMBED_MODEL if vectors is not None else ''))
            for index,(location,text) in enumerate(chunks):
                vec=json.dumps(vectors[index]) if vectors is not None else ''
                cur=con.execute('INSERT INTO knowledge_chunks(document_id,location,content,embedding) VALUES (?,?,?,?)',(id,location,text,vec))
                con.execute('INSERT INTO knowledge_fts(rowid,content) VALUES (?,?)',(cur.lastrowid,text))
        return {'id':id,'name':name,'chunks':len(chunks),'embedded':vectors is not None,'note':'Keyword-only index; embedding model unavailable or disabled' if vectors is None else 'Hybrid index ready'}
    except Exception:
        path.unlink(missing_ok=True)
        raise

def documents():
    with db.connect() as con: return [dict(r) for r in con.execute('SELECT id,name,created_at,chunk_count,embed_model FROM knowledge_documents ORDER BY created_at DESC')]

def delete(id):
    with db.connect() as con:
        item=con.execute('SELECT stored_name FROM knowledge_documents WHERE id=?',(id,)).fetchone()
        if not item:return False
        con.execute('DELETE FROM knowledge_fts WHERE rowid IN (SELECT id FROM knowledge_chunks WHERE document_id=?)',(id,))
        con.execute('DELETE FROM knowledge_documents WHERE id=?',(id,))
    p=tools.safe_path('knowledge/'+item['stored_name'])
    if p.parent==folder().resolve():p.unlink(missing_ok=True)
    return True

def search(query,limit=5):
    if not isinstance(query,str) or not query.strip() or len(query)>500: raise ValueError('Query must contain 1–500 characters')
    tokens=re.findall(r'\w+',query,flags=re.UNICODE)[:24]
    if not tokens:return []
    expression=' OR '.join('"'+x+'"' for x in tokens)
    with db.connect() as con:
        lexical=con.execute('SELECT c.id,c.document_id,c.location,c.content,d.name FROM knowledge_fts f JOIN knowledge_chunks c ON c.id=f.rowid JOIN knowledge_documents d ON d.id=c.document_id WHERE knowledge_fts MATCH ? ORDER BY bm25(knowledge_fts) LIMIT 40',(expression,)).fetchall()
        ranked={r['id']:{'row':dict(r),'score':1/(60+i)} for i,r in enumerate(lexical,1)}
        vector=embeddings([query]) if config.KNOWLEDGE_EMBEDDINGS else None
        if vector:
            # Bound the local scan; lexical retrieval remains available if there are more chunks.
            candidates=con.execute('SELECT c.id,c.document_id,c.location,c.content,c.embedding,d.name FROM knowledge_chunks c JOIN knowledge_documents d ON d.id=c.document_id WHERE d.embed_model=? AND c.embedding<>\'\' ORDER BY c.id DESC LIMIT 10000',(config.KNOWLEDGE_EMBED_MODEL,)).fetchall()
            q=vector[0];qn=math.sqrt(sum(x*x for x in q));scores=[]
            if qn:
                for row in candidates:
                    try:
                        v=json.loads(row['embedding'])
                        if len(v)!=len(q):continue
                        vn=math.sqrt(sum(x*x for x in v))
                        if vn:scores.append((sum(a*b for a,b in zip(q,v))/(qn*vn),row))
                    except (ValueError,TypeError):continue
                for rank,(_,row) in enumerate(sorted(scores,key=lambda x:x[0],reverse=True)[:40],1):
                    d=dict(row);d.pop('embedding',None);entry=ranked.setdefault(row['id'],{'row':d,'score':0});entry['score']+=1/(60+rank)
    results=[]
    for entry in sorted(ranked.values(),key=lambda x:x['score'],reverse=True)[:max(1,min(limit,10))]:
        r=entry['row']; results.append({'citation':f"[{r['name']} — {r['location']}]",'document_id':r['document_id'],'filename':r['name'],'location':r['location'],'excerpt':r['content']})
    return results
