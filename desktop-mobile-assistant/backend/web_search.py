"""Authorized Brave Search API only; no page fetching or scraping."""
import time
import logging
import threading
from urllib.parse import urlsplit
import httpx
from . import config

# The search query may itself contain sensitive data.
logging.getLogger('httpx').setLevel(logging.WARNING)
logging.getLogger('httpcore').setLevel(logging.WARNING)
_lock=threading.Lock()
_last=0.0

def search(query,raise_transient=False):
    global _last
    if not isinstance(query,str) or not query.strip() or len(query)>300: raise ValueError('Search query must contain 1–300 characters')
    if not config.BRAVE_SEARCH_API_KEY: raise ValueError('Web search is not configured')
    with _lock:
        now=time.monotonic()
        if now-_last<2: raise ValueError('Web search rate limit: wait two seconds')
        _last=now
    try:
        with httpx.Client(timeout=10,follow_redirects=False) as client:
            response=client.get('https://api.search.brave.com/res/v1/web/search',headers={'X-Subscription-Token':config.BRAVE_SEARCH_API_KEY,'Accept':'application/json'},params={'q':query,'count':5})
            if response.status_code>=400:
                if raise_transient and (response.status_code==429 or response.status_code>=500):response.raise_for_status()
                raise ValueError(f'Web search failed (HTTP {response.status_code})')
            data=response.json()
        results=[]
        for item in (data.get('web') or {}).get('results',[])[:5]:
            url=item.get('url','');p=urlsplit(url)
            if p.scheme not in ('http','https') or not p.hostname or p.username or p.password: continue
            results.append({'title':str(item.get('title',''))[:250],'url':url[:2000],'snippet':str(item.get('description',''))[:800]})
        return results
    except (httpx.HTTPError,TypeError,KeyError) as e:
        if raise_transient and isinstance(e,(httpx.TimeoutException,httpx.NetworkError,httpx.HTTPStatusError)):raise
        raise ValueError('Web search unavailable') from e
