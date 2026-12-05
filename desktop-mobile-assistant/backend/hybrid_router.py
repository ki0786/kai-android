"""Opt-in, deterministic routing; never expands the user's cloud consent."""
import re
from . import config, llm_router, db

COMPLEX = re.compile(r'\b(debug|refactor|architecture|implement|code|coding|program|compare|analy[sz]e|reason|complex|design|derive|proof)\b', re.I)

def plan(messages, allow_cloud=False, require_local=False):
    last=next((m for m in reversed(messages) if m.get('role')=='user'), {})
    text=last.get('content','')
    # A prior image can still be included in the request context.
    vision=any(m.get('image') for m in messages)
    complex_task=vision or len(text)>1200 or bool(COMPLEX.search(text))
    clouds=[p for p in ('gemini','openrouter') if config.KEYS.get(p)] if allow_cloud and not require_local and config.PRIVACY_MODE=='consent' else []
    if clouds and complex_task:
        order=clouds+['ollama']; reason='Image or complex request; cloud permitted for this message'
    else:
        order=['ollama']+clouds
        reason='Local tools required' if require_local else ('Local-first; cloud fallback permitted' if clouds else 'Local-only; cloud not permitted or not configured')
    return order, reason

async def stream(messages, instruction=None, allow_cloud=False, require_local=False, local_tools=True, stop_check=None):
    order,reason=plan(messages,allow_cloud,require_local)
    errors=[]
    for index,p in enumerate(order):
        if stop_check: stop_check()
        model=config.MODELS[p]; emitted=False
        if p!='ollama' and not db.claim_cloud_attempt(p,config.AUTO_CLOUD_DAILY_CAP):
            errors.append('Daily auto-router cloud cap reached'); continue
        try:
            source=(llm_router.ollama_plain_stream(model,messages,instruction) if p=='ollama' and not local_tools else llm_router.provider_stream(p,model,messages,instruction))
            async for event in source:
                if not emitted:
                    emitted=True
                    yield {'type':'meta','provider':p,'model':model,'fallback':index>0,'route_reason':reason}
                yield event if isinstance(event,dict) else {'type':'delta','text':event}
            return
        except llm_router.ProviderFailure as e:
            errors.append(str(e))
            if emitted or not e.retryable: break
    raise llm_router.ProviderFailure('; '.join(errors) or 'No provider produced a response')
