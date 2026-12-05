"""Bounded local-first generation; cloud only on explicit per-request consent."""
import json
import re
from . import hybrid_router, tools

def check_stop():
    if tools.stopped:raise PermissionError('Emergency stop active')

async def text(prompt,instruction,allow_cloud=False):
    check_stop();result='';route=None
    async for event in hybrid_router.stream([{'role':'user','content':prompt}],instruction,allow_cloud,local_tools=False,stop_check=check_stop):
        check_stop()
        if event['type']=='meta':route=event
        elif event['type']=='delta':result+=event['text']
        if len(result)>50000:raise ValueError('Model response exceeds limit')
    if not result.strip():raise ValueError('Empty model response')
    return result,route

async def json_value(prompt,instruction,allow_cloud=False):
    raw,route=await text(prompt,instruction,allow_cloud)
    raw=re.sub(r'^```(?:json)?\s*|\s*```$', '',raw.strip(),flags=re.I)
    try:return json.loads(raw),route
    except (ValueError,TypeError):raise ValueError('Model returned invalid JSON')
