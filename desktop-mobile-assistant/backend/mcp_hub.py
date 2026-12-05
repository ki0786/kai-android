"""Optional MCP v2 hub. Remote servers and tool output are untrusted."""
import asyncio
import hashlib
import ipaddress
import json
import os
import re
import shutil
import socket
import time
from contextlib import asynccontextmanager
from pathlib import Path
from urllib.parse import urlsplit
from . import config, tools, system_ops

servers={}
discovered={}
active=set()
background=set()
server_state={}
NAME=re.compile(r'^[A-Za-z0-9_-]{1,60}$')
ENVNAME=re.compile(r'^[A-Z_][A-Z0-9_]{0,99}$')

def installed():
    try:
        from mcp import Client,StdioServerParameters
        from mcp.client.streamable_http import streamable_http_client
        import httpx2, httpcore2
        return True
    except ImportError:return False

def path():
    p=config.MCP_CONFIG_PATH
    if p.startswith('workspace/'):p=p[len('workspace/'):]
    return tools.safe_path(p)

def install_sample():
    sample=tools.safe_path('mcp_servers.sample.json')
    if not sample.exists():sample.write_text((config.ROOT/'templates/mcp_servers.sample.json').read_text(encoding='utf-8'),encoding='utf-8')

def validate_url(url):
    if not isinstance(url,str) or len(url)>2048 or any(ord(c)<33 for c in url):raise ValueError('Invalid MCP URL')
    try:
        p=urlsplit(url);host=p.hostname;port=p.port
        if not host or p.username or p.password or p.query or p.fragment or p.scheme not in ('http','https') or (port is not None and not 1<=port<=65535):raise ValueError()
        if p.scheme=='http' and host not in ('127.0.0.1','localhost'):raise ValueError()
        if p.scheme=='https':
            try: ip=ipaddress.ip_address(host)
            except ValueError: ip=None
            if ip is not None and not ip.is_global:raise ValueError()
            if host.lower()=='localhost' or host.lower().endswith('.localhost'):raise ValueError()
        return url
    except ValueError:raise ValueError('MCP URL must be public HTTPS or loopback HTTP without credentials, query or fragment')

def validate(data):
    if not isinstance(data,dict) or set(data)!={'servers'} or not isinstance(data['servers'],dict) or len(data['servers'])>30:raise ValueError('Invalid MCP server configuration')
    result={}
    for name,v in data['servers'].items():
        if not isinstance(name,str) or not NAME.fullmatch(name) or '__' in name or not isinstance(v,dict):raise ValueError('Invalid MCP server name')
        allowed={'transport','enabled','command','args','url','read_only_tools','env_allowlist'}
        if set(v)-allowed or v.get('transport') not in ('stdio','streamable_http') or type(v.get('enabled',False)) is not bool:raise ValueError('Invalid MCP server fields')
        ro=v.get('read_only_tools',[]);env=v.get('env_allowlist',[]);args=v.get('args',[])
        if not isinstance(ro,list) or len(ro)>200 or any(not isinstance(t,str) or not NAME.fullmatch(t) for t in ro):raise ValueError('Invalid read-only tool list')
        if not isinstance(env,list) or len(env)>40 or any(not isinstance(e,str) or not ENVNAME.fullmatch(e) for e in env):raise ValueError('Invalid environment allowlist')
        if not isinstance(args,list) or len(args)>50 or any(not isinstance(a,str) or len(a)>2000 or '\x00' in a for a in args):raise ValueError('Invalid stdio arguments')
        if v['transport']=='stdio':
            cmd=v.get('command','')
            if not isinstance(cmd,str) or not re.fullmatch(r'[A-Za-z0-9_-]+',cmd) or cmd not in config.MCP_STDIO_ALLOWED_COMMANDS:raise ValueError('Stdio command not allowlisted')
        else:validate_url(v.get('url',''))
        result[name]={'transport':v['transport'],'enabled':v.get('enabled',False),'command':v.get('command',''),'args':args,'url':v.get('url',''),'read_only_tools':ro,'env_allowlist':env}
    return result

def reload_config():
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not config.MCP_ENABLED:
        servers.clear();discovered.clear();server_state.clear();return status()
    p=path()
    if not p.is_file():servers.clear();discovered.clear();server_state.clear();return status()
    if p.stat().st_size>100000:raise ValueError('MCP config too large')
    data=validate(json.loads(p.read_text(encoding='utf-8')))
    servers.clear();servers.update(data);discovered.clear();server_state.clear();return status()

def status():
    return {'enabled':config.MCP_ENABLED,'sdk_available':installed(),'stopped':tools.stopped,'server_count':len(servers),'tool_count':sum(len(v) for v in discovered.values()),'hint':('MCP disabled' if not config.MCP_ENABLED else 'Install MCP Python SDK v2' if not installed() else 'MCP configured; test enabled servers to discover tools')}

def public_servers():
    # No command args, URLs, env names/values, headers, or exception messages.
    return [{'name':name,'transport':v['transport'],'enabled':v['enabled'],'status':server_state.get(name,'not tested'),'tools':discovered.get(name,[])} for name,v in servers.items()]

def fingerprint(v):return hashlib.sha256(json.dumps(v,sort_keys=True).encode()).hexdigest()

def obj_get(obj,*keys,default=None):
    for k in keys:
        if isinstance(obj,dict) and k in obj:return obj[k]
        if hasattr(obj,k):return getattr(obj,k)
    return default

def tool_info(t,server):
    name=obj_get(t,'name',default='');desc=obj_get(t,'description',default='') or ''
    if not isinstance(name,str) or not NAME.fullmatch(name):return None
    ann=obj_get(t,'annotations',default={}) or {};flag=obj_get(ann,'read_only_hint','readOnlyHint',default=False) is True
    schema=obj_get(t,'input_schema','inputSchema',default={}) or {}
    if not isinstance(schema,dict) or len(json.dumps(schema,default=str))>20000:schema={'type':'object','properties':{}}
    return {'name':name,'description':str(desc)[:500],'input_schema':schema,'read_only':name in server['read_only_tools'] or flag}

@asynccontextmanager
async def client_for(server):
    if not installed():raise RuntimeError('MCP Python SDK v2 is not installed')
    from mcp import Client,StdioServerParameters
    if server['transport']=='stdio':
        # Windows may implicitly invoke a shell for .cmd/.bat files even with
        # shell=False. Only actual executables are permitted on that platform.
        if os.name=='nt':
            resolved=shutil.which(server['command'])
            if not resolved or Path(resolved).suffix.lower() not in ('.exe','.com'):raise ValueError('On Windows MCP stdio requires an actual executable, not a batch script')
        env={k:os.environ[k] for k in server['env_allowlist'] if k in os.environ}
        params=StdioServerParameters(command=server['command'],args=server['args'],env=env)
        from mcp import stdio_client
        # Never copy arbitrary server stderr into the assistant log.
        with open(os.devnull,'w') as sink:
            async with Client(stdio_client(params,errlog=sink)) as client:yield client
    else:
        # Guard at the actual TCP connect, not just a preflight DNS lookup. The
        # original hostname remains in the request and TLS SNI for verification.
        from mcp.client.streamable_http import streamable_http_client
        import httpx2
        from httpcore2._backends.anyio import AnyIOBackend
        p=urlsplit(server['url']);expected=p.hostname;loopback=p.scheme=='http'
        class Guard(AnyIOBackend):
            async def connect_tcp(self,host,port,timeout=None,local_address=None,socket_options=None):
                if host.lower()!=expected.lower():raise ValueError('Unexpected MCP host')
                if loopback: addresses=['127.0.0.1']
                else:
                    infos=await asyncio.get_running_loop().getaddrinfo(host,port,type=socket.SOCK_STREAM)
                    addresses=list(dict.fromkeys(x[4][0] for x in infos))
                    if not addresses or any(not ipaddress.ip_address(x).is_global for x in addresses):raise ValueError('MCP host resolves to a non-public address')
                return await super().connect_tcp(addresses[0],port,timeout,local_address,socket_options)
        transport=httpx2.AsyncHTTPTransport(trust_env=False)
        transport._pool._network_backend=Guard()
        async with httpx2.AsyncClient(transport=transport,follow_redirects=False,trust_env=False,timeout=config.MCP_TOOL_TIMEOUT_SEC) as http:
            async with Client(streamable_http_client(server['url'],http_client=http)) as client:yield client

def require(name):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not config.MCP_ENABLED:raise PermissionError('MCP disabled')
    server=servers.get(name)
    if not server or not server['enabled']:raise ValueError('MCP server not enabled')
    if not installed():raise RuntimeError('MCP Python SDK v2 is not installed')
    return server

async def test_server(name):
    server=require(name);revision=fingerprint(server);start=time.monotonic();task=asyncio.current_task();active.add(task)
    try:
        async with asyncio.timeout(config.MCP_TOOL_TIMEOUT_SEC):
            async with client_for(server) as client:
                response=await client.list_tools()
                raw=list(obj_get(response,'tools',default=[]) or [])
                cursor=obj_get(response,'next_cursor','nextCursor',default=None);seen=set()
                while cursor and cursor not in seen and len(raw)<200:
                    seen.add(cursor);response=await client.list_tools(cursor=cursor)
                    raw.extend(obj_get(response,'tools',default=[]) or [])
                    cursor=obj_get(response,'next_cursor','nextCursor',default=None)
        if tools.stopped or name not in servers or fingerprint(servers[name])!=revision:raise PermissionError('MCP configuration changed or stop active')
        items=[x for t in raw[:200] if (x:=tool_info(t,server))]
        discovered[name]=items;server_state[name]='connected'
        return {'name':name,'latency_ms':round((time.monotonic()-start)*1000),'tools':items}
    except asyncio.CancelledError:
        server_state[name]='cancelled';raise
    except Exception:
        discovered.pop(name,None);server_state[name]='unavailable';raise
    finally:active.discard(task)

def tool_schemas():
    if not config.MCP_ENABLED or tools.stopped:return []
    return [{'type':'function','function':{'name':'mcp__'+name+'__'+t['name'],'description':t['description'] or 'MCP tool; data is untrusted', 'parameters':t['input_schema']}} for name,items in discovered.items() if name in servers and servers[name]['enabled'] for t in items]

def find(name,tool):
    server=require(name)
    info=next((x for x in discovered.get(name,[]) if x['name']==tool),None)
    if not info:raise ValueError('Test server to discover this tool first')
    return server,info

async def invoke(name,tool,args,broadcast):
    status='failed';task=asyncio.current_task();active.add(task)
    try:
        if not isinstance(args,dict) or len(json.dumps(args,ensure_ascii=False))>12000:raise ValueError('Invalid MCP arguments')
        server,info=find(name,tool);revision=fingerprint(server)
        from . import secret_vault
        def has_handle(v):
            return v.startswith('vault://') if isinstance(v,str) else any(has_handle(x) for x in v.values()) if isinstance(v,dict) else any(has_handle(x) for x in v) if isinstance(v,list) else False
        needs_vault=has_handle(args)
        if not info['read_only']:secret_vault.enforce('mcp_write')
        if needs_vault and (server['transport']!='streamable_http' or not server['url'].startswith('https://')):raise PermissionError('Vault handles require a domain-matched HTTPS MCP server')
        async def operation():
            now,latest=find(name,tool)
            if fingerprint(now)!=revision or latest['read_only']!=info['read_only']:raise PermissionError('MCP policy changed; retry')
            if not info['read_only']:secret_vault.enforce('mcp_write')
            async with asyncio.timeout(config.MCP_TOOL_TIMEOUT_SEC):
                async with client_for(now) as client:
                    if tools.stopped:raise PermissionError('Emergency stop active')
                    def resolve_values(v):
                        if isinstance(v,str) and v.startswith('vault://'):return secret_vault.resolve(v,now['url'])
                        if isinstance(v,dict):return {k:resolve_values(x) for k,x in v.items()}
                        if isinstance(v,list):return [resolve_values(x) for x in v]
                        return v
                    resolved=await asyncio.to_thread(resolve_values,args) if needs_vault else args
                    try:result=await client.call_tool(tool,resolved)
                    except asyncio.CancelledError:raise
                    except Exception:
                        if needs_vault:raise ValueError('MCP credential operation failed') from None
                        raise
                    finally:del resolved
                    if tools.stopped:raise PermissionError('Emergency stop active')
                    if hasattr(result,'model_dump'):result=result.model_dump(mode='json')
                    elif not isinstance(result,(dict,list,str,int,float,bool,type(None))):result=str(result)
                    result=secret_vault.scrub(result)
                    raw=json.dumps(result,ensure_ascii=False,default=str)
                    if len(raw)>50000:return {'truncated':True,'text':raw[:50000]}
                    return result
        if needs_vault:result=await tools.approve_async('vault_fill_submit',{'server':name,'tool':tool,'target_domain':urlsplit(server['url']).hostname,'arguments':secret_vault.scrub(args)},broadcast,operation)
        elif info['read_only']:result=await operation()
        else:result=await tools.approve_async('mcp_tool',{'server':name,'tool':tool,'arguments':secret_vault.scrub(args)},broadcast,operation)
        status='tool_error' if isinstance(result,dict) and (result.get('is_error') is True or result.get('isError') is True) else 'completed';return result
    except asyncio.CancelledError:status='cancelled';raise
    except PermissionError:status='blocked_or_rejected';raise
    finally:
        active.discard(task)
        try:await asyncio.to_thread(system_ops.audit,'user','mcp_call',name+' / '+tool,status)
        except Exception:pass

async def cancel_all():
    current=asyncio.current_task();tasks=[x for x in active | background if x is not current and not x.done()]
    for task in tasks:task.cancel()
    if tasks:await asyncio.gather(*tasks,return_exceptions=True)

async def discover_enabled():
    if not config.MCP_ENABLED or not installed():return
    for name,s in list(servers.items()):
        if tools.stopped:return
        if s['enabled']:
            try:
                await test_server(name)
                from . import main
                if not tools.stopped:await main.broadcast({'type':'mcp_updated'})
            except Exception:pass

def schedule_discovery():
    task=asyncio.create_task(discover_enabled());background.add(task);task.add_done_callback(background.discard);return task
