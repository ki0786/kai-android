"""Execution strategy dispatcher. CDP errors can be handled by the queue's fallback policy."""
from . import arena_cdp, direct_fallback

async def execute(job, folder, update, wait_resume):
 if job['execution_mode']=='direct_api':
  return await direct_fallback.execute(job,folder)
 return await arena_cdp.execute(job,folder,update,wait_resume)
