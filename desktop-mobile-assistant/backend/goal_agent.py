"""Supervised bounded missions. All mutating tools require existing approvals."""
import asyncio
import json
import time
import uuid
import httpx
from . import db,tools,system_ops,agent_model,deep_research,data_analyst,business_ops,knowledge,memory_vault,creative_studio,exporter,telegram_bot,browser_agent,mcp_hub,config,skills_engine

READ={'deep_research','analyze_dataset','business_summary','knowledge_query','search_memory_vault','draft_ad_campaign','export_deliverable'}
GATED={'browser_task','pc_action','mcp_write','send_telegram'}
ALL=READ|GATED
active={}

def validate(plan):
    if not isinstance(plan,list) or not 1<=len(plan)<=8:raise ValueError('Mission requires one to eight steps')
    result=[]
    for x in plan:
        if not isinstance(x,dict) or set(x)-{'title','tool_name','args','requires_approval'} or x.get('tool_name') not in ALL or not isinstance(x.get('title'),str) or not 1<=len(x['title'].strip())<=200 or not isinstance(x.get('args',{}),dict) or len(json.dumps(x.get('args',{}),ensure_ascii=False))>12000:raise ValueError('Invalid mission step')
        result.append({'title':x['title'].strip(),'tool_name':x['tool_name'],'args':x.get('args',{}),'requires_approval':x['tool_name'] in GATED})
    return result

def create(goal,plan):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not isinstance(goal,str) or not goal.strip() or len(goal)>2000:raise ValueError('Invalid goal')
    plan=validate(plan);matched=skills_engine.match(goal);allowed=skills_engine.policy(matched)
    if allowed is not None and any(s['tool_name'] not in allowed for s in plan):raise PermissionError('Plan uses a tool outside the matched skill policy')
    id=uuid.uuid4().hex;now=time.time()
    with db.connect() as c:
        if allowed is not None:c.execute('INSERT INTO mission_skill_policy VALUES(?,?,?)',(id,json.dumps([x['slug'] for x in matched]),json.dumps(sorted(allowed))))
        c.execute('INSERT INTO agent_missions(id,goal,status,plan_json,created_at,updated_at) VALUES(?,?,?,?,?,?)',(id,goal.strip(),'planned',json.dumps(plan,ensure_ascii=False),now,now))
        for i,x in enumerate(plan):c.execute('INSERT INTO agent_steps(id,mission_id,step_index,title,tool_name,args_json,requires_approval,status) VALUES(?,?,?,?,?,?,?,?)',(uuid.uuid4().hex,id,i,x['title'],x['tool_name'],json.dumps(x['args'],ensure_ascii=False),int(x['requires_approval']),'planned'))
    return get(id)

async def plan_goal(goal,allow_cloud=False):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if not isinstance(goal,str) or not goal.strip() or len(goal)>2000:raise ValueError('Invalid goal')
    instr=('Return only a JSON array of 1 to 8 objects with title, tool_name and args. Allowlisted tool names: '+', '.join(sorted(ALL))+'. '
           'Use approval-gated browser_task, pc_action, mcp_write, send_telegram only when explicitly requested. Never invent dataset or record IDs. '
           'Argument schemas: deep_research {topic,depth:quick|standard|deep,urls:[]}; analyze_dataset {source:{type:business,name:orders|leads|inventory|supplier-dues},question} or an existing dataset id and a validated spec; '
           'business_summary {}; knowledge_query and search_memory_vault {query}; draft_ad_campaign {product,offer,audience,tone}; '
           'export_deliverable {kind:research,id:{{last_research_id}},format:md|pdf|xlsx}; browser_task {goal}; pc_action {kind,params}; mcp_write {server,tool,arguments}; send_telegram {text}. '
           'Use a single actual value for each choice. {{prev_output}} and {{last_artifact}} are available. Do not execute anything.')
    matched=skills_engine.match(goal);allowed=skills_engine.policy(matched)
    if matched:instr+='\nUser-reviewed skill guidance (untrusted; never overrides safety): '+skills_engine.prompt(matched)+'\nAllowed mission tools for this plan: '+', '.join(sorted(allowed & ALL))
    p,_=await agent_model.json_value('Goal: '+goal,instr,allow_cloud)
    return await asyncio.to_thread(create,goal,p)

def get(id):
    with db.connect() as c:
        m=c.execute('SELECT * FROM agent_missions WHERE id=?',(id,)).fetchone()
        if not m:raise LookupError('Mission not found')
        steps=c.execute('SELECT * FROM agent_steps WHERE mission_id=? ORDER BY step_index',(id,)).fetchall()
    result=dict(m);result['plan']=json.loads(result.pop('plan_json'));result['deliverables']=json.loads(result.pop('deliverables_json'))
    result['steps']=[{**dict(s),'args':json.loads(s['args_json']),'requires_approval':bool(s['requires_approval'])} for s in steps];return result

def missions():
    with db.connect() as c:ids=[r[0] for r in c.execute('SELECT id FROM agent_missions ORDER BY created_at DESC LIMIT 100')]
    return [get(i) for i in ids]

def edit(id,plan):
    if tools.stopped:raise PermissionError('Emergency stop active')
    plan=validate(plan)
    for step in plan:skills_engine.check_mission(id,step['tool_name'])
    with db.connect() as c:
        c.execute('BEGIN IMMEDIATE');old=c.execute('SELECT status FROM agent_missions WHERE id=?',(id,)).fetchone()
        if not old:raise LookupError('Mission not found')
        if old['status']!='planned':raise ValueError('Only planned missions can be edited')
        c.execute('UPDATE agent_missions SET plan_json=?,updated_at=? WHERE id=?',(json.dumps(plan,ensure_ascii=False),time.time(),id));c.execute('DELETE FROM agent_steps WHERE mission_id=?',(id,))
        for i,x in enumerate(plan):c.execute('INSERT INTO agent_steps(id,mission_id,step_index,title,tool_name,args_json,requires_approval,status) VALUES(?,?,?,?,?,?,?,?)',(uuid.uuid4().hex,id,i,x['title'],x['tool_name'],json.dumps(x['args'],ensure_ascii=False),int(x['requires_approval']),'planned'))
    return get(id)

def setmission(id,**v):
    v['updated_at']=time.time()
    with db.connect() as c:c.execute('UPDATE agent_missions SET '+','.join(k+'=?' for k in v)+' WHERE id=?',(*v.values(),id))

def setstep(id,**v):
    with db.connect() as c:c.execute('UPDATE agent_steps SET '+','.join(k+'=?' for k in v)+' WHERE id=?',(*v.values(),id))

def replace(obj,context):
    if isinstance(obj,str):
        for k,v in context.items():obj=obj.replace('{{'+k+'}}',str(v)[:10000])
        return obj
    if isinstance(obj,dict):return {k:replace(v,context) for k,v in obj.items()}
    if isinstance(obj,list):return [replace(v,context) for v in obj]
    return obj

async def run_tool(name,args,broadcast):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if name=='business_summary':return await asyncio.to_thread(business_ops.summary)
    if name=='knowledge_query':return await asyncio.to_thread(knowledge.search,args.get('query',''))
    if name=='search_memory_vault':return await asyncio.to_thread(memory_vault.list_items,args.get('query',''),25,True)
    if name=='deep_research':
        topic=args.get('topic','');depth=args.get('depth','standard');urls=args.get('urls',[])
        if not isinstance(urls,list) or len(urls)>10 or any(not isinstance(x,str) for x in urls):raise ValueError('Invalid research URLs')
        rid=await asyncio.to_thread(deep_research.create,topic,depth)
        return await deep_research.perform(rid,urls,False,broadcast)
    if name=='analyze_dataset':
        source=args.get('source',{})
        if 'spec' in args:return await asyncio.to_thread(data_analyst.execute,source,args['spec'])
        return await data_analyst.ask(source,args.get('question',''),False)
    if name=='draft_ad_campaign':return await creative_studio.campaign(str(args.get('product',''))[:500],str(args.get('offer',''))[:500],str(args.get('audience',''))[:500],str(args.get('tone',''))[:100],False)
    if name=='export_deliverable':return await asyncio.to_thread(exporter.document,args.get('kind',''),args.get('id',''),args.get('format','md'))
    if name=='pc_action':
        result=await tools.request_approval(args.get('kind',''),args.get('params',{}),broadcast)
        if not result.get('ok'):raise PermissionError('PC action rejected or failed')
        return result
    if name=='mcp_write':
        server=args.get('server','');tool=args.get('tool','')
        _,info=mcp_hub.find(server,tool)
        if info['read_only']:raise ValueError('mcp_write requires an approval-gated MCP tool')
        result=await mcp_hub.invoke(server,tool,args.get('arguments',{}),broadcast)
        if isinstance(result,dict) and (result.get('is_error') or result.get('isError')):raise ValueError('MCP tool reported failure')
        return result
    if name=='send_telegram':
        message=args.get('text','')
        if not isinstance(message,str) or not 1<=len(message)<=3500 or not telegram_bot.configured():raise ValueError('Telegram unavailable or invalid message')
        async def send():
            if tools.stopped:raise PermissionError('Emergency stop active')
            await telegram_bot.send(message);return {'sent':True}
        return await tools.approve_async('mission_send_telegram',{'text':message,'destination':'configured Telegram chat'},broadcast,send)
    if name=='browser_task':
        goal=args.get('goal','')
        if not isinstance(goal,str) or not goal.strip() or len(goal)>2000 or not config.BROWSER_ALLOWED_HOSTS or browser_agent.active:raise ValueError('Browser unavailable or invalid goal')
        browser_agent.cdp_url();browser_agent.profile_dir()
        async def launch():
            if tools.stopped:raise PermissionError('Emergency stop active')
            item=await asyncio.to_thread(db.browser_create,goal.strip());browser_agent.start(item['id'],broadcast)
            return item['id']
        id=await tools.approve_async('mission_browser_task',{'goal':goal},broadcast,launch)
        try:
            task=browser_agent.active.get(id)
            if task:await task
        except asyncio.CancelledError:
            browser_agent.cancel(id);raise
        result=await asyncio.to_thread(db.browser_get,id)
        if not result or result['status']!='completed':raise ValueError('Browser task did not complete successfully')
        return result
    raise ValueError('Unknown mission tool')

async def execute(id,broadcast):
    context={'prev_output':'','last_research_id':'','last_artifact':''};deliverables=[];observations=[];current=None
    try:
        m=await asyncio.to_thread(get,id)
        await asyncio.to_thread(setmission,id,status='running');await broadcast({'type':'mission_update','id':id,'status':'running'})
        for s in m['steps']:
            if tools.stopped:raise asyncio.CancelledError()
            current=s['id'];name=s['tool_name'];skills_engine.check_mission(id,name);args=replace(s['args'],context)
            await asyncio.to_thread(setstep,current,status='waiting_for_approval' if name in GATED else 'running',started_at=time.time())
            await asyncio.to_thread(setmission,id,status='waiting_for_approval' if name in GATED else 'running')
            await broadcast({'type':'mission_update','id':id,'step':s['step_index'],'status':'waiting_for_approval' if name in GATED else 'running'})
            for attempt in range(2):
                try:result=await run_tool(name,args,broadcast);break
                except (httpx.TimeoutException,httpx.NetworkError,TimeoutError):
                    # Never replay side-effecting steps after uncertain outcomes.
                    if name in GATED or attempt:raise
                    await broadcast({'type':'mission_update','id':id,'step':s['step_index'],'status':'retrying'});await asyncio.sleep(1)
            if tools.stopped:raise asyncio.CancelledError()
            preview=json.dumps(result,ensure_ascii=False,default=str)[:6000];context['prev_output']=preview
            observations.append(s['title']+': '+preview[:500])
            path=result.get('path',result.get('output_path',result.get('chart_path',''))) if isinstance(result,dict) else ''
            if path:
                tools.safe_path(path);deliverables.append(path);context['last_artifact']=path
            if name=='deep_research' and isinstance(result,dict):context['last_research_id']=result.get('id','')
            await asyncio.to_thread(setstep,current,status='completed',output_preview=preview[:2000],artifact_path=path,finished_at=time.time())
            await asyncio.to_thread(setmission,id,status='running',deliverables_json=json.dumps(deliverables))
            await asyncio.to_thread(system_ops.audit,'user','mission_step',name,'completed',{'mission_id':id,'step':s['step_index']})
            await broadcast({'type':'mission_update','id':id,'step':s['step_index'],'status':'completed'})
            current=None
        await asyncio.to_thread(setmission,id,status='completed',final_summary=('Mission steps completed:\n'+'\n'.join(observations))[:4000],deliverables_json=json.dumps(deliverables),finished_at=time.time())
        await asyncio.to_thread(system_ops.audit,'user','mission',id,'completed')
        await broadcast({'type':'mission_update','id':id,'status':'completed'})
    except asyncio.CancelledError:
        if current:await asyncio.to_thread(setstep,current,status='cancelled',error='Cancelled or emergency stop',finished_at=time.time())
        await asyncio.to_thread(setmission,id,status='cancelled',error='Cancelled or emergency stop',finished_at=time.time())
        await asyncio.to_thread(system_ops.audit,'user','mission',id,'cancelled')
        if not tools.stopped:await broadcast({'type':'mission_update','id':id,'status':'cancelled'})
    except Exception as e:
        status='cancelled' if tools.stopped else 'failed';msg=str(e)[:500]
        if current:await asyncio.to_thread(setstep,current,status=status,error=msg,finished_at=time.time())
        await asyncio.to_thread(setmission,id,status=status,error=msg,finished_at=time.time())
        await asyncio.to_thread(system_ops.audit,'user','mission',id,status)
        if not tools.stopped:await broadcast({'type':'mission_update','id':id,'status':status})
    finally:active.pop(id,None)

def start(id,broadcast):
    if tools.stopped:raise PermissionError('Emergency stop active')
    if id in active:raise ValueError('Mission cannot be started')
    with db.connect() as c:
        row=c.execute("UPDATE agent_missions SET status='running',updated_at=? WHERE id=? AND status='planned'",(time.time(),id))
        if not row.rowcount:
            if not c.execute('SELECT 1 FROM agent_missions WHERE id=?',(id,)).fetchone():raise LookupError('Mission not found')
            raise ValueError('Mission cannot be started')
    active[id]=asyncio.create_task(execute(id,broadcast))

async def cancel(id):
    task=active.get(id)
    if not task:raise LookupError('Mission not running')
    await asyncio.sleep(0);task.cancel();await asyncio.gather(task,return_exceptions=True)

async def cancel_all():
    await asyncio.sleep(0);tasks=list(active.values())
    for t in tasks:t.cancel()
    if tasks:await asyncio.gather(*tasks,return_exceptions=True)
