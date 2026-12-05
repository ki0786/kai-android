import asyncio
import json
import re
import httpx
from . import config, tools

class ProviderFailure(Exception):
    def __init__(self, message, retryable=False):
        super().__init__(message); self.retryable = retryable

def validate_model(provider, model):
    if provider not in config.MODELS: raise ProviderFailure('Unknown provider')
    if not isinstance(model,str) or not model or len(model)>150: raise ProviderFailure('Model ID must contain 1 to 150 characters')
    if '..' in model or not re.fullmatch(r'[A-Za-z0-9_.:/-]+',model): raise ProviderFailure('Invalid model ID: whitespace, .., ?, # and special characters are not allowed')
    if '/' in model and provider!='openrouter': raise ProviderFailure('A slash is allowed only in OpenRouter model IDs')
    return model

def reasoning_model(model):
    return model.lower().startswith(('qwen3', 'deepseek-r1', 'gpt-oss'))

def gemini_text(data, streaming=False):
    feedback=data.get('promptFeedback') or {}
    if feedback.get('blockReason'): raise ProviderFailure('Gemini blocked the prompt: '+str(feedback['blockReason']))
    candidates=data.get('candidates') or []
    if not candidates:
        if streaming: return ''
        raise ProviderFailure('Gemini returned no candidates; the prompt may have been blocked or no response was generated.')
    candidate=candidates[0]; reason=candidate.get('finishReason','')
    if reason in ('SAFETY','BLOCKLIST','PROHIBITED_CONTENT','SPII','RECITATION','IMAGE_SAFETY'):
        raise ProviderFailure('Gemini stopped the response: '+reason)
    parts=(candidate.get('content') or {}).get('parts') or []
    text=''.join(p.get('text','') for p in parts if isinstance(p,dict) and isinstance(p.get('text',''),str) and not p.get('thought'))
    if not text and not streaming: raise ProviderFailure('Gemini returned no text content'+(f' (finish reason: {reason})' if reason else '')+'.')
    return text

def prepare(provider, messages, instruction):
    from . import secret_vault
    messages=secret_vault.scrub(messages);instruction=secret_vault.redact_vault_secrets(instruction)
    # Images are raw base64 from verified server-side JPEGs, never user-provided data URLs.
    clean=[m for m in messages if isinstance(m.get('content'),str) and (m['content'].strip() or m.get('image'))]
    image_indices=[i for i,m in enumerate(clean) if m.get('image')][-2:]
    formatted=[]
    for i,m in enumerate(clean):
        text=m['content'] or 'Please describe this image.'
        image=m.get('image') if i in image_indices else None
        if provider=='gemini':
            parts=[{'text':text}]
            if image: parts.append({'inlineData':{'mimeType':'image/jpeg','data':image}})
            formatted.append({'role':'model' if m['role']=='assistant' else 'user','parts':parts})
        elif provider=='openrouter':
            content=text
            if image: content=[{'type':'text','text':text},{'type':'image_url','image_url':{'url':'data:image/jpeg;base64,'+image}}]
            formatted.append({'role':m['role'],'content':content})
        else:
            item={'role':m['role'],'content':text}
            if image: item['images']=[image]
            formatted.append(item)
    if provider!='gemini' and instruction: formatted.insert(0,{'role':'system','content':instruction})
    return formatted

def make_request(provider, model, messages, instruction, streaming):
    validate_model(provider,model)
    if provider!='ollama' and any(m.get('_local_screen') for m in messages):raise ProviderFailure('Screen captures are restricted to local Ollama',False)
    ctx=tools.finance_context.get()
    if ctx and ctx.get('thread_id'):
        from . import life_os
        if life_os.private_thread(ctx['thread_id']) and provider!='ollama':raise ProviderFailure('Private finance conversation is restricted to local Ollama',False)
    if provider!='ollama' and not config.KEYS[provider]: raise ProviderFailure(f'{provider} API key not configured',True)
    formatted=prepare(provider,messages,instruction)
    if provider=='gemini':
        url=f'https://generativelanguage.googleapis.com/v1beta/models/{model}:' + ('streamGenerateContent?alt=sse' if streaming else 'generateContent')
        payload={'contents':formatted}
        if instruction:
            from . import secret_vault
            payload['systemInstruction']={'parts':[{'text':secret_vault.redact_vault_secrets(instruction)}]}
        return url, {'x-goog-api-key':config.KEYS[provider]}, payload
    if provider=='openrouter':
        return 'https://openrouter.ai/api/v1/chat/completions', {'Authorization':'Bearer '+config.KEYS[provider]}, {'model':model,'messages':formatted,'stream':streaming}
    payload={'model':model,'messages':formatted,'stream':streaming,'options':{'num_ctx':config.OLLAMA_NUM_CTX}}
    if streaming:
        from . import mcp_hub
        allowed=tools.skill_allowed.get()
        payload['tools']=[t for t in TOOL_SCHEMAS if (allowed is None or t['function']['name'] in allowed) and (t['function']['name']!='web_search' or (tools.web_search_allowed.get() and config.BRAVE_SEARCH_API_KEY))] + ([t for t in mcp_hub.tool_schemas() if allowed is None] if allowed is None else [])
        ctx=tools.finance_context.get()
        from . import life_os
        private=bool(ctx and life_os.private_thread(ctx.get('thread_id')))
        if private:payload['tools']=[t for t in payload['tools'] if t['function']['name'] in ('get_personal_cashflow_summary','get_workout_streak') and (t['function']['name']!='get_personal_cashflow_summary' or ctx.get('allow_finance'))]
        else:payload['tools']=[t for t in payload['tools'] if t['function']['name']!='get_personal_cashflow_summary']
    if reasoning_model(model): payload['think']=False
    return config.OLLAMA_URL+'/api/chat', {}, payload

async def invoke(provider, model, messages, system_instruction=None):
    url,headers,payload=make_request(provider,model,messages,system_instruction,False)
    try:
        async with httpx.AsyncClient(timeout=90,follow_redirects=False,trust_env=(provider!='ollama')) as client:
            r=await client.post(url,headers=headers,json=payload)
            if r.status_code>=400: raise ProviderFailure(f'{provider} returned HTTP {r.status_code}',r.status_code==429 or r.status_code>=500)
            data=r.json()
            if provider=='gemini': return gemini_text(data)
            if provider=='openrouter': text=data['choices'][0]['message']['content']
            else: text=data['message'].get('content') or data['message'].get('thinking','')
            if not isinstance(text,str) or not text.strip(): raise ProviderFailure(f'{provider} returned no text content')
            return text
    except (httpx.TimeoutException,httpx.NetworkError,httpx.RemoteProtocolError) as e:
        raise ProviderFailure(f'{provider} network error: {type(e).__name__}',True) from e
    except (KeyError,IndexError,ValueError,TypeError,AttributeError) as e:
        raise ProviderFailure(f'{provider} returned an invalid response') from e

async def chat(provider, model, messages, system_instruction=None):
    validate_model(provider,model or config.MODELS.get(provider,''))
    errors=[]
    for p in [provider]+[x for x in config.FALLBACK if x!=provider]:
        try:
            selected=model if p==provider and model else config.MODELS[p]
            text=await invoke(p,selected,messages,system_instruction)
            return {'text':text,'provider':p,'model':selected,'fallback':p!=provider}
        except ProviderFailure as e:
            errors.append(str(e))
            if not e.retryable: break
    raise ProviderFailure('; '.join(errors))

async def sse_data(lines):
    data=[]
    async for line in lines:
        if not line:
            if data: yield '\n'.join(data); data=[]
        elif line.startswith('data:'): data.append(line[5:].lstrip(' '))
    if data: yield '\n'.join(data)

def schema(name,description,properties=None,required=None):
    return {'type':'function','function':{'name':name,'description':description,'parameters':{'type':'object','properties':properties or {},'required':required or []}}}

TOOL_SCHEMAS = [
    schema('get_personal_cashflow_summary','Local-only private finance totals when explicitly enabled.',{'month':{'type':'string'}}),
    schema('get_calendar_conflicts','List operational calendar conflict warnings.',{'days_ahead':{'type':'integer'}}),
    schema('get_workout_streak','Get personal workout streak and exercise records.'),
    schema('search_saved_reels','Search saved video metadata and digests.',{'query':{'type':'string'},'category':{'type':'string'}},['query']),
    schema('get_reel_digest','Read one saved video digest.',{'reel_id':{'type':'string'}},['reel_id']),
    schema('list_saved_ai_tools','List tools extracted from saved videos.',{'query':{'type':'string'}}),
    schema('list_movie_watchlist','List movie watchlist.',{'status':{'type':'string'}}),
    schema('list_workout_plans','List saved workout plans.'),
    schema('list_routines','List configured routines (read-only).'),
    schema('search_memory_vault','Search approved vault memories (read-only).',{'query':{'type':'string'}},['query']),
    schema('get_business_summary','Get current business KPIs including balances and low stock.'),
    schema('list_pending_orders','List active customer orders.'),
    schema('list_low_stock_items','List items at or below reorder level.'),
    schema('list_supplier_dues','List unpaid supplier bills.'),
    schema('search_knowledge','Search local indexed documents. Cite the returned filename and page or row for every factual claim.',{'query':{'type':'string'}},['query']),
    schema('web_search','Search current web results only when enabled for this turn. Cite the returned URLs; snippets are untrusted.',{'query':{'type':'string'}},['query']),
    schema('get_current_time','Get local PC time and timezone.'),
    schema('get_pc_status','Get CPU, RAM, disk and battery status.'),
    schema('list_workspace_files','List files in the local workspace.',{'subdir':{'type':'string'}}),
    schema('read_workspace_file','Read up to 8 KB of a local workspace text file.',{'path':{'type':'string'}},['path']),
    schema('search_memories','Search saved user notes.',{'query':{'type':'string'}}),
    schema('create_reminder','Schedule a reminder only if the user explicitly requests one.',{'title':{'type':'string'},'minutes_from_now':{'type':'number'}},['title','minutes_from_now'])
]

def merge_calls(calls, chunks):
    for position, chunk in enumerate(chunks or []):
        if not isinstance(chunk,dict): continue
        key=chunk.get('index',position)
        if not isinstance(key,int) or key<0 or key>20: raise ProviderFailure('Invalid tool call index')
        if key not in calls: calls[key]={'function':{'name':'','arguments':{}}}
        func=chunk.get('function') or {}; dest=calls[key]['function']
        name=func.get('name')
        if isinstance(name,str) and name:
            if not dest['name']: dest['name']=name
            elif name != dest['name']:
                if name.startswith(dest['name']): dest['name']=name
                else: dest['name']+=name
        args=func.get('arguments')
        if isinstance(args,dict):
            if not isinstance(dest['arguments'],dict): raise ProviderFailure('Invalid tool arguments')
            dest['arguments'].update(args)
        elif isinstance(args,str):
            if isinstance(dest['arguments'],dict) and not dest['arguments']: dest['arguments']=''
            if not isinstance(dest['arguments'],str): raise ProviderFailure('Invalid tool arguments')
            dest['arguments']+=args

def normalize_calls(calls):
    result=[]
    for key in sorted(calls):
        f=calls[key]['function']; args=f['arguments']
        if isinstance(args,str):
            try: args=json.loads(args)
            except ValueError: args={}
        if not isinstance(args,dict): args={}
        result.append({'function':{'name':f['name'],'arguments':args}})
    return result

async def ollama_final(client,url,headers,payload):
    payload['messages'].append({'role':'user','content':'No more tools are available. Answer concisely using the results already gathered; acknowledge missing information.'})
    sent=False; thinking=[]
    async with client.stream('POST',url,headers=headers,json=payload) as response:
        if response.status_code>=400: raise ProviderFailure(f'ollama returned HTTP {response.status_code}',response.status_code==429 or response.status_code>=500)
        async for line in response.aiter_lines():
            if not line: continue
            try: obj=json.loads(line)
            except ValueError as e: raise ProviderFailure('ollama returned malformed streaming data') from e
            if obj.get('error'): raise ProviderFailure('ollama streaming error: '+str(obj['error']))
            msg=obj.get('message') or {}
            text=msg.get('content') or ''
            if isinstance(text,str) and text: sent=True; yield text
            if isinstance(msg.get('thinking'),str): thinking.append(msg['thinking'])
    if not sent and thinking: sent=True; yield ''.join(thinking)
    if not sent: raise ProviderFailure('ollama returned no text content')

async def ollama_plain_stream(model,messages,instruction):
    url,headers,payload=make_request('ollama',model,messages,instruction,True)
    payload.pop('tools',None)
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(90,connect=10),follow_redirects=False,trust_env=False) as client:
            async with client.stream('POST',url,headers=headers,json=payload) as response:
                if response.status_code>=400: raise ProviderFailure(f'ollama returned HTTP {response.status_code}',response.status_code==429 or response.status_code>=500)
                sent=False; thinking=[]
                async for line in response.aiter_lines():
                    if not line: continue
                    try: obj=json.loads(line)
                    except ValueError as e: raise ProviderFailure('ollama returned malformed streaming data') from e
                    if obj.get('error'): raise ProviderFailure('ollama streaming error: '+str(obj['error']))
                    msg=obj.get('message') or {}; text=msg.get('content') or ''
                    if isinstance(text,str) and text: sent=True; yield text
                    if isinstance(msg.get('thinking'),str): thinking.append(msg['thinking'])
                if not sent and thinking: sent=True; yield ''.join(thinking)
                if not sent: raise ProviderFailure('ollama returned no text content')
    except (httpx.TimeoutException,httpx.NetworkError,httpx.RemoteProtocolError) as e:
        raise ProviderFailure(f'ollama network error: {type(e).__name__}',True) from e

async def ollama_stream(model,messages,instruction):
    url,headers,payload=make_request('ollama',model,messages,instruction,True)
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(90,connect=10),follow_redirects=False,trust_env=False) as client:
            seen=set()
            for iteration in range(5):
                final = iteration == 4
                if final:
                    payload.pop('tools',None)
                    payload['messages'].append({'role':'user','content':'No more tools are available. Answer concisely using the results already gathered; acknowledge any missing information.'})
                calls={}; content=[]; thinking=[]; sent=False
                async with client.stream('POST',url,headers=headers,json=payload) as response:
                    if response.status_code>=400: raise ProviderFailure(f'ollama returned HTTP {response.status_code}',response.status_code==429 or response.status_code>=500)
                    async for line in response.aiter_lines():
                        if not line: continue
                        try: obj=json.loads(line)
                        except ValueError as e: raise ProviderFailure('ollama returned malformed streaming data') from e
                        if obj.get('error'): raise ProviderFailure('ollama streaming error: '+str(obj['error']))
                        msg=obj.get('message') or {}
                        merge_calls(calls,msg.get('tool_calls'))
                        text=msg.get('content') or ''
                        if isinstance(text,str) and text:
                            content.append(text);sent=True;yield text
                        if isinstance(msg.get('thinking'),str): thinking.append(msg['thinking'])
                if not calls:
                    if not sent and thinking:
                        yield ''.join(thinking);sent=True
                    if not sent: raise ProviderFailure('ollama returned no text content')
                    return
                if final: raise ProviderFailure('Ollama returned tool calls despite tools being disabled')
                normalized=normalize_calls(calls)
                keys=[(c['function']['name'],json.dumps(c['function']['arguments'],sort_keys=True,ensure_ascii=False,separators=(',',':'))) for c in normalized]
                if iteration==3 or any(k in seen for k in keys) or len(set(keys)) != len(keys):
                    # Skip this batch, and make the fifth call without tools.
                    if content: payload['messages'].append({'role':'assistant','content':''.join(content)})
                    # Jump to the final iteration, even if duplication occurs early.
                    payload.pop('tools',None)
                    async for chunk in ollama_final(client,url,headers,payload): yield chunk
                    return
                seen.update(keys)
                payload['messages'].append({'role':'assistant','content':''.join(content),'tool_calls':normalized})
                for call in normalized:
                    if tools.stopped: raise ProviderFailure('Emergency stop active; local tool execution halted')
                    f=call['function']; name=f['name']
                    allowed=tools.skill_allowed.get()
                    ctx=tools.finance_context.get()
                    from . import life_os
                    if ctx and life_os.private_thread(ctx.get('thread_id')) and (name not in ('get_personal_cashflow_summary','get_workout_streak') or (name=='get_personal_cashflow_summary' and not ctx.get('allow_finance'))):
                        payload['messages'].append({'role':'tool','tool_name':name,'content':json.dumps({'error':'Tool disabled in private-finance conversations'})});continue
                    if allowed is not None and name not in allowed:
                        payload['messages'].append({'role':'tool','tool_name':name,'content':json.dumps({'error':'Tool not permitted by active skill policy'})});continue
                    # Announce before invoking so no provider fallback can repeat a side effect.
                    yield {'type':'tool','name':name,'status':'running'}
                    try:
                        if name.startswith('mcp__'):
                            from . import mcp_hub, main
                            _,server,tool=name.split('__',2)
                            result=await mcp_hub.invoke(server,tool,f['arguments'],main.broadcast)
                        else: result=await asyncio.to_thread(tools.local_tool,name,f['arguments'])
                    except Exception as e: result={'error':str(e)[:500]}
                    from . import secret_vault
                    payload['messages'].append({'role':'tool','tool_name':name,'content':json.dumps(secret_vault.scrub(result),ensure_ascii=False)})
                    yield {'type':'tool','name':name,'status':'done'}
    except (httpx.TimeoutException,httpx.NetworkError,httpx.RemoteProtocolError) as e:
        raise ProviderFailure(f'ollama network error: {type(e).__name__}',True) from e

async def provider_stream(provider,model,messages,instruction):
    if provider=='ollama':
        async for event in ollama_stream(model,messages,instruction): yield event
        return
    url,headers,payload=make_request(provider,model,messages,instruction,True)
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(90,connect=10),follow_redirects=False) as client:
            async with client.stream('POST',url,headers=headers,json=payload) as response:
                if response.status_code>=400: raise ProviderFailure(f'{provider} returned HTTP {response.status_code}',response.status_code==429 or response.status_code>=500)
                thinking=[]; emitted=False
                events=response.aiter_lines() if provider=='ollama' else sse_data(response.aiter_lines())
                async for line in events:
                    if not line or line=='[DONE]': continue
                    try: obj=json.loads(line)
                    except (ValueError,TypeError) as e: raise ProviderFailure(f'{provider} returned malformed streaming data') from e
                    if obj.get('error'):
                        err=obj['error']; code=err.get('code') if isinstance(err,dict) else None
                        raise ProviderFailure(f'{provider} streaming error: '+str(err),code==429 or (isinstance(code,int) and code>=500))
                    if provider=='ollama':
                        msg=obj.get('message') or {}; text=msg.get('content') or ''
                        if msg.get('thinking'): thinking.append(msg['thinking'])
                    elif provider=='gemini': text=gemini_text(obj,streaming=True)
                    else:
                        choices=obj.get('choices') or []
                        text=(choices[0].get('delta') or {}).get('content') or '' if choices else ''
                    if isinstance(text,str) and text:
                        emitted=True; yield text
                if not emitted and thinking:
                    yield ''.join(thinking); emitted=True
                if not emitted: raise ProviderFailure(f'{provider} returned no text content')
    except (httpx.TimeoutException,httpx.NetworkError,httpx.RemoteProtocolError) as e:
        raise ProviderFailure(f'{provider} network error: {type(e).__name__}',True) from e

async def stream_chat(provider,model,messages,instruction=None):
    validate_model(provider,model or config.MODELS.get(provider,''))
    errors=[]
    for p in [provider]+[x for x in config.FALLBACK if x!=provider]:
        selected=model if p==provider and model else config.MODELS[p]
        emitted=False
        try:
            async for event in provider_stream(p,selected,messages,instruction):
                if not emitted:
                    emitted=True
                    yield {'type':'meta','provider':p,'model':selected,'fallback':p!=provider}
                if isinstance(event,dict): yield event
                else: yield {'type':'delta','text':event}
            return
        except ProviderFailure as e:
            errors.append(str(e))
            if emitted or not e.retryable: break
    raise ProviderFailure('; '.join(errors))
