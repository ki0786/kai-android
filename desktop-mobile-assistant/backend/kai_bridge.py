"""KAI phone ↔ PC bridge: status, commands, capability toggles, and KGN books sync.

Bearer auth is enforced by main.py middleware for paths under /api/kai-bridge.
personal_* tables and PERSONAL-scope money never enter biz_* sync.
"""
from __future__ import annotations

import hashlib
import json
import time
import uuid
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from typing import Any

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, Field

from . import business_ops, config, db, driving_mode, mcp_hub, screen_copilot, system_ops, tools

router = APIRouter(prefix='/api/kai-bridge', tags=['kai-bridge'])

GST_DEFAULT = Decimal('18')
MONEY = Decimal('0.01')

# Phone kai_books.json collections that map into biz_* SQLite tables.
SYNC_MAP = {
    'leads': 'biz_leads',
    'orders': 'biz_orders',
    'materials': 'biz_inventory',
    'vendorDues': 'biz_supplier_dues',
    'dues': 'biz_supplier_dues',
}

# Never sync these phone keys into business tables.
EXCLUDED_PHONE_KEYS = frozenset({
    'personal', 'personalMoney', 'personal_transactions', 'personalFinance',
})


def _fingerprint(payload: dict) -> str:
    blob = json.dumps(payload, sort_keys=True, ensure_ascii=False, separators=(',', ':'))
    return hashlib.sha256(blob.encode('utf-8')).hexdigest()


def _money(value: Any) -> str:
    try:
        return str(Decimal(str(value)).quantize(MONEY, rounding=ROUND_HALF_UP))
    except (InvalidOperation, TypeError, ValueError):
        return '0.00'


def _epoch_to_date(ms: Any) -> str:
    try:
        n = int(ms)
        if n <= 0:
            return ''
        return time.strftime('%Y-%m-%d', time.localtime(n / 1000 if n > 10_000_000_000 else n))
    except (TypeError, ValueError, OSError):
        return ''


_LEAD_STATUS = {'new', 'contacted', 'quoted', 'converted', 'lost'}
_ORDER_STATUS = {'draft', 'new', 'in_production', 'ready', 'delivered', 'cancelled'}


def _normalize_lead(item: dict) -> dict:
    rid = str(item.get('id') or '').strip() or uuid.uuid4().hex
    raw_status = str(item.get('status') or 'new').strip().lower()
    status = raw_status if raw_status in _LEAD_STATUS else 'new'
    row = {
        'id': rid,
        'customer_name': str(item.get('customer') or item.get('customer_name') or item.get('name') or '')[:200],
        'phone': str(item.get('phone') or '')[:64],
        'inquiry_item': str(item.get('item') or item.get('inquiry_item') or item.get('interest') or '')[:500],
        'notes': str(item.get('notes') or item.get('note') or '')[:2000],
        'budget_inr': _money(item.get('budget') or item.get('budget_inr') or 0),
        'follow_up_date': str(item.get('follow_up_date') or _epoch_to_date(item.get('followUpEpochMs') or item.get('at') or item.get('atEpochMs')) or ''),
        'status': status,
    }
    return row


def _normalize_order(item: dict) -> dict:
    rid = str(item.get('id') or '').strip() or uuid.uuid4().hex
    subtotal = Decimal(_money(item.get('amount') or item.get('subtotal_inr') or 0))
    gst_rate = Decimal(_money(item.get('gst_rate_pct') or GST_DEFAULT))
    half = (subtotal * gst_rate / Decimal('200')).quantize(MONEY, rounding=ROUND_HALF_UP)
    total = (subtotal + half + half).quantize(MONEY, rounding=ROUND_HALF_UP)
    advance = Decimal(_money(item.get('advance') or item.get('advance_inr') or 0))
    if advance > total:
        advance = total
    balance = (total - advance).quantize(MONEY, rounding=ROUND_HALF_UP)
    status_map = {
        'QUOTE': 'draft', 'ORDERED': 'new', 'IN_PRODUCTION': 'in_production',
        'DELIVERED': 'delivered', 'PAID': 'delivered', 'CANCELLED': 'cancelled',
        'READY': 'ready', 'DRAFT': 'draft', 'NEW': 'new',
    }
    raw_status = str(item.get('status') or 'QUOTE')
    status = status_map.get(raw_status.upper(), raw_status.lower())
    if status not in _ORDER_STATUS:
        status = 'new'
    row = {
        'id': rid,
        'order_code': str(item.get('order_code') or ('KGN-' + rid[:8].upper()))[:64],
        'customer_name': str(item.get('customer') or item.get('customer_name') or '')[:200],
        'phone': str(item.get('phone') or '')[:64],
        'item_summary': str(item.get('item') or item.get('item_summary') or '')[:1000],
        'subtotal_inr': str(subtotal),
        'gst_rate_pct': str(gst_rate),
        'cgst_inr': str(half),
        'sgst_inr': str(half),
        'total_inr': str(total),
        'advance_inr': str(advance),
        'balance_inr': str(balance),
        'delivery_date': str(item.get('delivery_date') or _epoch_to_date(item.get('deliverEpochMs') or item.get('deliver')) or ''),
        'status': status,
        'notes': str(item.get('notes') or item.get('note') or '')[:2000],
    }
    return row


def _normalize_material(item: dict) -> dict:
    rid = str(item.get('id') or '').strip() or uuid.uuid4().hex
    return {
        'id': rid,
        'item_name': str(item.get('item') or item.get('item_name') or '')[:200],
        'category': str(item.get('category') or 'raw')[:80],
        'unit': str(item.get('unit') or 'pcs')[:40],
        'quantity': str(item.get('qty') if item.get('qty') is not None else item.get('quantity') or 0),
        'reorder_level': str(item.get('reorderLevel') if item.get('reorderLevel') is not None else item.get('reorder_level') or 0),
        'unit_cost_inr': _money(item.get('unit_cost_inr') or item.get('unitCost') or 0),
    }


def _normalize_due(item: dict) -> dict:
    rid = str(item.get('id') or '').strip() or uuid.uuid4().hex
    total = Decimal(_money(item.get('amount') or item.get('total_inr') or item.get('balance') or 0))
    paid = Decimal(_money(item.get('paid_inr') or 0))
    if item.get('paid') is True:
        paid = total
    return {
        'id': rid,
        'supplier_name': str(item.get('vendor') or item.get('supplier') or item.get('supplier_name') or '')[:200],
        'bill_ref': str(item.get('bill_ref') or item.get('ref') or rid[:8])[:80],
        'total_inr': str(total),
        'paid_inr': str(paid),
        'due_date': str(item.get('due_date') or _epoch_to_date(item.get('dueEpochMs') or item.get('due')) or ''),
        'notes': str(item.get('notes') or item.get('note') or '')[:2000],
    }


NORMALIZERS = {
    'leads': _normalize_lead,
    'orders': _normalize_order,
    'materials': _normalize_material,
    'vendorDues': _normalize_due,
    'dues': _normalize_due,
}

KIND_FOR_COLLECTION = {
    'leads': 'leads',
    'orders': 'orders',
    'materials': 'inventory',
    'vendorDues': 'supplier-dues',
    'dues': 'supplier-dues',
}


def _canonical_row(coll: str, raw: dict) -> tuple[str, dict]:
    """Return (id, clean business_ops row) used for fingerprinting and writes."""
    row = NORMALIZERS[coll](raw)
    rid = row['id']
    kind = KIND_FOR_COLLECTION[coll]
    payload = {k: v for k, v in row.items() if k not in ('id', 'fingerprint', 'cgst_inr', 'sgst_inr', 'total_inr', 'balance_inr', 'status')}
    if kind == 'leads':
        payload = {k: v for k, v in row.items() if k not in ('id', 'fingerprint')}
    elif kind == 'orders':
        payload = {k: v for k, v in row.items() if k not in ('id', 'fingerprint', 'cgst_inr', 'sgst_inr', 'total_inr', 'balance_inr')}
    values = business_ops.clean(kind, payload)
    return rid, values


def _strip_personal(books: dict) -> tuple[dict, list[str]]:
    """Drop personal_* keys and PERSONAL-scope money before any biz sync."""
    skipped: list[str] = []
    cleaned = {}
    for key, value in books.items():
        if key in EXCLUDED_PHONE_KEYS or str(key).startswith('personal'):
            skipped.append(key)
            continue
        if key == 'money' and isinstance(value, list):
            business = []
            for row in value:
                if isinstance(row, dict) and str(row.get('scope', '')).upper() == 'PERSONAL':
                    skipped.append(f"money:{row.get('id', '?')}")
                else:
                    business.append(row)
            cleaned[key] = business
            continue
        cleaned[key] = value
    return cleaned, skipped


def _existing_fingerprints(table: str) -> dict[str, str]:
    with db.connect() as c:
        rows = c.execute(f'SELECT * FROM {table}').fetchall()
    out = {}
    for r in rows:
        d = dict(r)
        rid = d.get('id')
        if not rid:
            continue
        # Fingerprint over clean()-shaped business columns only.
        body = {k: d[k] for k in d if k not in ('id', 'created_at', 'updated_at')}
        out[rid] = _fingerprint(body)
    return out


def preview_sync(books: dict) -> dict:
    if not isinstance(books, dict):
        raise ValueError('books must be an object')
    cleaned, skipped = _strip_personal(books)
    collections = {}
    totals = {'create': 0, 'update': 0, 'unchanged': 0, 'skipped_personal': len(skipped)}
    for coll, table in SYNC_MAP.items():
        items = cleaned.get(coll)
        if not isinstance(items, list):
            continue
        existing = _existing_fingerprints(table)
        planned = []
        for raw in items:
            if not isinstance(raw, dict):
                continue
            try:
                rid, values = _canonical_row(coll, raw)
            except ValueError:
                continue
            fp = _fingerprint(values)
            prev = existing.get(rid)
            if prev is None:
                action = 'create'
                totals['create'] += 1
            elif prev == fp:
                action = 'unchanged'
                totals['unchanged'] += 1
            else:
                action = 'update'
                totals['update'] += 1
            planned.append({
                'id': rid,
                'action': action,
                'fingerprint': fp,
                'summary': values.get('customer_name') or values.get('item_name') or values.get('supplier_name') or rid,
            })
        collections[coll] = {'table': table, 'items': planned}
    unmapped = [
        k for k, v in cleaned.items()
        if k not in SYNC_MAP and k not in ('version',) and isinstance(v, list) and v
    ]
    return {
        'ok': True,
        'brand': 'KGN Furniture',
        'totals': totals,
        'skipped_personal': skipped[:50],
        'unmapped_collections': unmapped,
        'collections': collections,
    }


def apply_sync(books: dict) -> dict:
    if tools.stopped:
        raise PermissionError('Emergency stop active')
    preview = preview_sync(books)
    cleaned, _ = _strip_personal(books)
    # Backup-first before any biz mutation.
    backup = system_ops.backup()
    applied = {'create': 0, 'update': 0, 'unchanged': 0}
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE')
        for coll, table in SYNC_MAP.items():
            items = cleaned.get(coll)
            if not isinstance(items, list):
                continue
            existing_ids = {r['id'] for r in c.execute(f'SELECT id FROM {table}')}
            kind = KIND_FOR_COLLECTION[coll]
            for raw in items:
                if not isinstance(raw, dict):
                    continue
                try:
                    rid, values = _canonical_row(coll, raw)
                except ValueError:
                    continue
                fp = _fingerprint(values)
                now = time.time()
                if rid in existing_ids:
                    before = dict(c.execute(f'SELECT * FROM {table} WHERE id=?', (rid,)).fetchone())
                    body = {k: before[k] for k in before if k not in ('id', 'created_at', 'updated_at')}
                    if _fingerprint(body) == fp:
                        applied['unchanged'] += 1
                        continue
                    c.execute(
                        f'UPDATE {table} SET ' + ','.join(k + '=?' for k in values) + ',updated_at=? WHERE id=?',
                        (*values.values(), now, rid),
                    )
                    applied['update'] += 1
                else:
                    record = {'id': rid, **values, 'updated_at': now}
                    if kind != 'inventory':
                        record['created_at'] = now
                    c.execute(
                        f'INSERT INTO {table} (' + ','.join(record) + ') VALUES (' + ','.join('?' for _ in record) + ')',
                        tuple(record.values()),
                    )
                    applied['create'] += 1
                    existing_ids.add(rid)
    system_ops.audit('kai', 'sync_apply', 'biz_*', 'completed', {
        'backup': backup.get('filename'),
        'applied': applied,
    })
    return {
        'ok': True,
        'backup': backup,
        'applied': applied,
        'preview_totals': preview['totals'],
        'brand': 'KGN Furniture',
    }


class CommandBody(BaseModel):
    action: str = Field(..., min_length=1, max_length=80)
    args: dict = Field(default_factory=dict)


class TogglesBody(BaseModel):
    desktop_control: bool | None = None
    screen_copilot: bool | None = None
    mcp_enabled: bool | None = None
    driving_mode: bool | None = None
    emergency_stop: bool | None = None
    reset_stop: bool | None = None


class SyncBody(BaseModel):
    books: dict = Field(default_factory=dict)


class ResearchBody(BaseModel):
    query: str = Field(min_length=2, max_length=2000)
    session_id: str | None = None


def _gemini_phone_research(query: str) -> dict | None:
    """Gemini Search grounding when GEMINI_API_KEY is valid. None = try next backend."""
    import os

    key = (os.getenv('GEMINI_API_KEY') or '').strip()
    if not key:
        return None
    try:
        from google import genai
        from google.genai import types

        client = genai.Client(api_key=key)
        model = os.getenv('GEMINI_MODEL', 'gemini-2.5-flash')
        prompt = (
            'Answer this research question with current facts. '
            'Be concise. Prefer verifiable details.\n\nQuestion: '
            f'{query.strip()}'
        )
        response = client.models.generate_content(
            model=model,
            contents=prompt,
            config=types.GenerateContentConfig(
                tools=[types.Tool(google_search=types.GoogleSearch())],
            ),
        )
        answer = (getattr(response, 'text', None) or '').strip()
        sources: list[dict] = []
        seen: set[str] = set()
        for cand in getattr(response, 'candidates', None) or []:
            meta = getattr(cand, 'grounding_metadata', None)
            if meta is None:
                continue
            for chunk in getattr(meta, 'grounding_chunks', None) or []:
                web = getattr(chunk, 'web', None)
                if web is None:
                    continue
                url = (getattr(web, 'uri', None) or getattr(web, 'url', None) or '').strip()
                title = (getattr(web, 'title', None) or '').strip() or url
                if not url or url in seen:
                    continue
                seen.add(url)
                sources.append({'title': title[:200], 'url': url[:500]})
        if not answer and not sources:
            return None
        return {
            'ok': True,
            'answer': answer,
            'sources': sources[:8],
            'offline': False,
        }
    except Exception:
        return None


def _brave_phone_research(query: str) -> dict | None:
    """Brave Search API when configured."""
    try:
        from . import web_search

        hits = web_search.search(query)
    except Exception:
        return None
    if not hits:
        return None
    sources = [{'title': h.get('title') or h.get('url', ''), 'url': h.get('url', '')} for h in hits if h.get('url')]
    snippets = [
        f"- {h.get('title', '')}: {h.get('snippet', '')}".strip(': ')
        for h in hits
        if h.get('snippet') or h.get('title')
    ]
    answer = _summarize_research(query, snippets)
    return {
        'ok': bool(answer or sources),
        'answer': answer,
        'sources': sources[:8],
        'offline': False,
    }


def _ddg_phone_research(query: str) -> dict | None:
    """Keyless DuckDuckGo Instant Answer / related topics fallback."""
    try:
        import httpx
        from urllib.parse import urlsplit

        with httpx.Client(timeout=12, follow_redirects=True) as client:
            r = client.get(
                'https://api.duckduckgo.com/',
                params={'q': query, 'format': 'json', 'no_html': 1, 'skip_disambig': 1},
                headers={'User-Agent': 'KAI-Bridge/1.0'},
            )
            if r.status_code >= 400:
                return None
            data = r.json()
    except Exception:
        return None

    sources: list[dict] = []
    snippets: list[str] = []
    seen: set[str] = set()

    def _add(title: str, url: str, snippet: str = '') -> None:
        url = (url or '').strip()
        if not url or url in seen:
            return
        p = urlsplit(url)
        if p.scheme not in ('http', 'https') or not p.hostname:
            return
        seen.add(url)
        sources.append({'title': (title or url)[:200], 'url': url[:500]})
        if snippet:
            snippets.append(f'- {title}: {snippet[:400]}')

    abstract = (data.get('AbstractText') or '').strip()
    abs_url = (data.get('AbstractURL') or '').strip()
    abs_src = (data.get('AbstractSource') or 'DuckDuckGo').strip()
    if abstract:
        snippets.append(f'- {abs_src}: {abstract[:500]}')
    if abs_url:
        _add(abs_src or 'Source', abs_url, abstract)

    for topic in (data.get('RelatedTopics') or [])[:8]:
        if not isinstance(topic, dict):
            continue
        if 'Topics' in topic:
            for nested in topic.get('Topics') or []:
                if isinstance(nested, dict):
                    _add(nested.get('Text', '')[:80], nested.get('FirstURL', ''), nested.get('Text', ''))
            continue
        _add(topic.get('Text', '')[:80], topic.get('FirstURL', ''), topic.get('Text', ''))

    for result in (data.get('Results') or [])[:5]:
        if isinstance(result, dict):
            _add(result.get('Text', '')[:80], result.get('FirstURL', ''), result.get('Text', ''))

    if not sources and not snippets:
        return None
    answer = _summarize_research(query, snippets) if snippets else ''
    if not answer and abstract:
        answer = abstract
    if not answer and snippets:
        answer = '\n'.join(snippets[:4])
    return {
        'ok': bool(answer or sources),
        'answer': answer,
        'sources': sources[:8],
        'offline': False,
    }


def _wikipedia_phone_research(query: str) -> dict | None:
    """Wikipedia opensearch + REST summary (no API key)."""
    try:
        import httpx

        headers = {
            'User-Agent': (
                'Mozilla/5.0 (Windows NT 10.0; Win64; x64) '
                'AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'
            ),
            'Accept': 'application/json',
        }
        with httpx.Client(timeout=15, follow_redirects=True, headers=headers) as client:
            r = client.get(
                'https://en.wikipedia.org/w/api.php',
                params={
                    'action': 'opensearch',
                    'search': query,
                    'limit': 5,
                    'namespace': 0,
                    'format': 'json',
                },
            )
            if r.status_code >= 400:
                return None
            data = r.json()
            titles = list(data[1]) if isinstance(data, list) and len(data) > 1 else []
            urls = list(data[3]) if isinstance(data, list) and len(data) > 3 else []
            if not titles:
                return None
            sources: list[dict] = []
            snippets: list[str] = []
            for title, url in zip(titles, urls):
                sources.append({'title': str(title)[:200], 'url': str(url)[:500]})
            # Pull the top page summary for a concrete answer.
            top = str(titles[0]).replace(' ', '_')
            s = client.get(f'https://en.wikipedia.org/api/rest_v1/page/summary/{top}')
            if s.status_code < 400:
                body = s.json()
                extract = (body.get('extract') or '').strip()
                if extract:
                    snippets.append(f"- Wikipedia ({titles[0]}): {extract[:700]}")
                    page_url = ((body.get('content_urls') or {}).get('desktop') or {}).get('page') or urls[0]
                    if page_url and sources:
                        sources[0] = {'title': str(titles[0])[:200], 'url': str(page_url)[:500]}
    except Exception:
        return None
    if not sources:
        return None
    answer = _summarize_research(query, snippets) if snippets else ''
    if not answer and snippets:
        answer = snippets[0].split(': ', 1)[-1]
    return {
        'ok': bool(answer or sources),
        'answer': answer,
        'sources': sources[:8],
        'offline': False,
    }


def _news_rss_phone_research(query: str) -> dict | None:
    """Google News RSS for headline / current-events style queries."""
    import re
    from html import unescape
    from urllib.parse import quote_plus

    try:
        import httpx

        url = f'https://news.google.com/rss/search?q={quote_plus(query)}&hl=en-IN&gl=IN&ceid=IN:en'
        with httpx.Client(timeout=15, follow_redirects=True) as client:
            r = client.get(url, headers={'User-Agent': 'KAI-Bridge/1.0'})
            if r.status_code >= 400:
                return None
            xml = r.text
    except Exception:
        return None

    items = re.findall(
        r'<item>\s*<title>(.*?)</title>\s*<link>(.*?)</link>',
        xml,
        flags=re.I | re.S,
    )
    if not items:
        return None
    sources: list[dict] = []
    snippets: list[str] = []
    for title, link in items[:6]:
        title = unescape(re.sub(r'<[^>]+>', '', title)).strip()
        link = unescape(link).strip()
        if not link:
            continue
        sources.append({'title': title[:200] or link, 'url': link[:500]})
        snippets.append(f'- {title}')
    if not sources:
        return None
    answer = _summarize_research(query, snippets) if snippets else '\n'.join(snippets[:5])
    return {
        'ok': True,
        'answer': answer,
        'sources': sources[:8],
        'offline': False,
    }


def _summarize_research(query: str, snippets: list[str]) -> str:
    """Prefer local Ollama to turn snippets into a short answer; else join snippets."""
    body = '\n'.join(snippets[:6]).strip()
    if not body:
        return ''
    try:
        import httpx

        model = (config.MODELS or {}).get('ollama') or 'qwen3.5:4b'
        prompt = (
            'Using only the search snippets below, answer the question in 2-4 short sentences. '
            'If the snippets are insufficient, say what is known and what is missing. '
            'Do not invent URLs.\n\n'
            f'Question: {query}\n\nSnippets:\n{body}'
        )
        with httpx.Client(timeout=45) as client:
            r = client.post(
                'http://127.0.0.1:11434/api/generate',
                json={'model': model, 'prompt': prompt, 'stream': False},
            )
            if r.status_code < 400:
                text = (r.json().get('response') or '').strip()
                if text:
                    return text[:2000]
    except Exception:
        pass
    return body[:1500]


def _phone_research(query: str) -> dict:
    """Cascade: Gemini → Brave → News RSS → Wikipedia → DuckDuckGo (+ Ollama)."""
    for fn in (
        _gemini_phone_research,
        _brave_phone_research,
        _news_rss_phone_research,
        _wikipedia_phone_research,
        _ddg_phone_research,
    ):
        try:
            result = fn(query)
        except Exception:
            result = None
        if result and result.get('ok'):
            return result
    return {
        'ok': False,
        'answer': '',
        'sources': [],
        'offline': True,
        'error': 'No research backend available',
    }


@router.post('/research')
async def research(body: ResearchBody):
    """Phone research with live sources (Gemini / Brave / DuckDuckGo cascade)."""
    import asyncio

    query = body.query.strip()
    if len(query) < 2:
        raise HTTPException(400, 'query too short')
    return await asyncio.to_thread(_phone_research, query)


@router.get('/status')
async def status():
    doctor = await system_ops.doctor()
    driving = await __import__('asyncio').to_thread(driving_mode.settings)
    mcp = await __import__('asyncio').to_thread(mcp_hub.status)
    copilot = await __import__('asyncio').to_thread(screen_copilot.settings)
    return {
        'ok': True,
        'service': 'kai-bridge',
        'brand': 'KGN Furniture',
        'port': config.PORT,
        'public_base_url': config.PUBLIC_BASE_URL or '',
        'tailscale_hint': 'https://kaif.tail1a52c8.ts.net',
        'stopped': tools.stopped,
        'desktop_control': {
            'allowed_by_env': bool(config.ALLOW_DESKTOP),
            'enabled': bool(tools.control_enabled),
        },
        'screen_copilot': {'enabled': bool(copilot.get('enabled'))},
        'mcp': {'enabled': bool(mcp.get('enabled')), 'hint': mcp.get('hint', '')},
        'driving_mode': {'enabled': bool(driving.get('enabled'))},
        'doctor': doctor,
        'ollama_model': config.MODELS.get('ollama', 'qwen3.5:4b'),
    }


@router.post('/command')
async def command(body: CommandBody):
    if tools.stopped and body.action not in ('status', 'doctor', 'reset_stop'):
        raise HTTPException(403, 'Emergency stop active')
    action = body.action.strip().lower()
    args = body.args or {}
    if action in ('status', 'ping'):
        return await status()
    if action == 'doctor':
        return {'ok': True, 'doctor': await system_ops.doctor()}
    if action == 'emergency_stop':
        tools.stop()
        try:
            from . import kai_arena_hub
            await kai_arena_hub.cancel_all()
        except Exception:
            pass
        system_ops.audit('kai', 'emergency_stop', 'system', 'on')
        return {'ok': True, 'stopped': True}
    if action == 'reset_stop':
        tools.stopped = False
        system_ops.audit('kai', 'emergency_stop', 'system', 'off')
        return {'ok': True, 'stopped': False}
    if action == 'desktop_toggle':
        enabled = bool(args.get('enabled'))
        if enabled and (not config.ALLOW_DESKTOP or tools.stopped):
            raise HTTPException(403, 'Desktop control disabled in .env or emergency stop is active')
        tools.control_enabled = enabled
        return {'ok': True, 'desktop_control': tools.control_enabled}
    if action == 'sync_preview':
        return preview_sync(args.get('books') or {})
    if action == 'sync_apply':
        try:
            return apply_sync(args.get('books') or {})
        except PermissionError as e:
            raise HTTPException(403, str(e)) from e
        except ValueError as e:
            raise HTTPException(400, str(e)) from e
    if action == 'chat_escalate':
        # Hybrid escalate: local phone already tried; PC chat path is available via /api/chat.
        return {
            'ok': True,
            'escalate': True,
            'hint': 'Use POST /api/chat with Bearer for full hybrid brain',
            'ollama_model': config.MODELS.get('ollama', 'qwen3.5:4b'),
        }
    # Arena Hub: queue immediately (no confirm). Modes: agent / video / image / text / auto.
    if action in (
        'arena_launch', 'arena_agent', 'arena_video', 'arena_image', 'arena_text',
        'arena_job', 'build_arena', 'arena_hub',
    ):
        idea = str(args.get('idea') or args.get('prompt') or args.get('text') or '').strip()
        if not idea:
            raise HTTPException(400, 'Arena Hub requires args.idea (or prompt/text)')
        mode_map = {
            'arena_agent': 'agent',
            'arena_video': 'video',
            'arena_image': 'image',
            'arena_text': 'text',
        }
        mode = mode_map.get(action) or str(args.get('mode') or args.get('modality') or 'auto').strip().lower()
        from .kai_arena_hub.router import normalize_mode
        if normalize_mode(mode) is None:
            raise HTTPException(400, 'Invalid Arena mode')
        mode = normalize_mode(mode)
        execution = str(args.get('execution_mode') or 'auto').strip().lower()
        if execution not in ('auto', 'arena_cdp', 'direct_api', 'mock'):
            execution = 'auto'
        auto_fallback = str(args.get('auto_fallback', True)).lower() not in ('false', '0', 'no')
        try:
            from . import kai_arena_hub
            result = kai_arena_hub.queue_job(
                idea=idea,
                mode=mode,
                execution_mode=execution,
                auto_fallback=auto_fallback,
            )
        except ValueError as e:
            raise HTTPException(400, str(e)) from e
        base = (config.PUBLIC_BASE_URL or 'https://kaif.tail1a52c8.ts.net').rstrip('/')
        return {
            'ok': True,
            'queued': True,
            'job_id': result['job_id'],
            'status': result['status'],
            'mode': mode,
            'preview_hint': f"{base}/arena-previews/{result['job_id']}/",
            'status_path': f"/api/arena-hub/jobs/{result['job_id']}",
        }
    if action in ('arena_status', 'arena_job_status'):
        jid = str(args.get('job_id') or args.get('id') or '').strip()
        if not jid:
            raise HTTPException(400, 'job_id required')
        try:
            from .kai_arena_hub import router as arena_router
            return {'ok': True, 'job': arena_router.read(jid)}
        except HTTPException:
            raise
        except Exception as e:
            raise HTTPException(404, 'Job not found') from e
    if action in ('arena_cancel', 'arena_job_cancel'):
        jid = str(args.get('job_id') or args.get('id') or '').strip()
        if not jid:
            raise HTTPException(400, 'job_id required')
        from .kai_arena_hub import router as arena_router
        j = arena_router.read(jid)
        if j['status'] in ('completed', 'failed', 'cancelled'):
            return {'ok': True, 'status': j['status'], 'already_finished': True}
        j['status'] = 'cancelled'
        j['stage'] = 'cancelled'
        j['logs'].append({'stage': 'cancelled', 'message': 'Cancelled via kai-bridge.', 'time': __import__('time').time()})
        arena_router.store(j)
        task = arena_router.tasks.get(jid)
        if task and not task.done():
            task.cancel()
        return {'ok': True, 'status': 'cancelled', 'job_id': jid}
    raise HTTPException(400, f'Unknown action: {body.action}')


@router.post('/toggles')
async def toggles(body: TogglesBody):
    result = {}
    if body.emergency_stop is True:
        tools.stop()
        try:
            from . import kai_arena_hub
            await kai_arena_hub.cancel_all()
        except Exception:
            pass
        system_ops.audit('kai', 'emergency_stop', 'system', 'on')
        result['emergency_stop'] = True
    if body.reset_stop is True:
        tools.stopped = False
        system_ops.audit('kai', 'emergency_stop', 'system', 'off')
        result['stopped'] = False
    if body.desktop_control is not None:
        if body.desktop_control and (not config.ALLOW_DESKTOP or tools.stopped):
            raise HTTPException(403, 'Desktop control disabled in .env or emergency stop is active')
        tools.control_enabled = body.desktop_control
        result['desktop_control'] = tools.control_enabled
    if body.screen_copilot is not None:
        current = screen_copilot.settings()
        screen_copilot.save_settings(body.screen_copilot, current.get('exclude_keywords') or config.SCREEN_COPILOT_EXCLUDE_KEYWORDS)
        result['screen_copilot'] = bool(screen_copilot.settings().get('enabled'))
    if body.mcp_enabled is not None:
        # MCP master switch is env-backed; surface current state only when env blocks enable.
        if body.mcp_enabled and not config.MCP_ENABLED:
            raise HTTPException(403, 'MCP_ENABLED=0 in .env; enable there first')
        result['mcp_enabled'] = bool(config.MCP_ENABLED)
        result['mcp_note'] = 'Runtime enable follows MCP_ENABLED in .env'
    if body.driving_mode is not None:
        current = driving_mode.settings()
        try:
            updated = driving_mode.update_settings(
                body.driving_mode,
                current.get('auto_reply_template') or driving_mode.DEFAULT_REPLY,
                current.get('vip_numbers') or [],
                int(current.get('repeat_caller_window_sec') or 180),
            )
        except PermissionError as e:
            raise HTTPException(403, str(e)) from e
        except ValueError as e:
            raise HTTPException(400, str(e)) from e
        result['driving_mode'] = updated.get('enabled')
    result['ok'] = True
    result['stopped'] = tools.stopped
    return result


@router.post('/sync/preview')
async def sync_preview(body: SyncBody):
    try:
        return preview_sync(body.books or {})
    except ValueError as e:
        raise HTTPException(400, str(e)) from e


@router.post('/sync/apply')
async def sync_apply(body: SyncBody):
    try:
        return apply_sync(body.books or {})
    except PermissionError as e:
        raise HTTPException(403, str(e)) from e
    except ValueError as e:
        raise HTTPException(400, str(e)) from e
