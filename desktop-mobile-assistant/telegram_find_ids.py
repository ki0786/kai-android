"""Print private-chat numeric IDs from recent Telegram updates without printing the bot token.
Run only while the assistant poller is stopped; send the bot a private message first.
"""
import re
import logging
import sys
import httpx
from backend import config
logging.getLogger('httpx').setLevel(logging.WARNING)
logging.getLogger('httpcore').setLevel(logging.WARNING)

def main():
    token=config.TELEGRAM_BOT_TOKEN
    if not re.fullmatch(r'[0-9]+:[A-Za-z0-9_-]+',token):
        raise SystemExit('Set TELEGRAM_BOT_TOKEN in .env first.')
    try:
        with httpx.Client(timeout=12,follow_redirects=False) as client:
            response=client.post('https://api.telegram.org/bot'+token+'/getUpdates',json={'timeout':5,'allowed_updates':['message']})
            if response.status_code!=200:raise ValueError('Telegram API HTTP '+str(response.status_code))
            data=response.json()
            if not data.get('ok'):raise ValueError('Telegram API rejected the request')
        seen=set()
        for update in data.get('result',[]):
            message=update.get('message') or {};chat=message.get('chat') or {};sender=message.get('from') or {}
            if chat.get('type')=='private' and type(chat.get('id')) is int and type(sender.get('id')) is int:
                seen.add((chat['id'],sender['id']))
        if not seen:print('No private messages found. Stop other pollers, send the bot a private message, then try again.')
        for chat,sender in sorted(seen):print('TELEGRAM_CHAT_ID='+str(chat)+'  TELEGRAM_ALLOWED_USER_ID='+str(sender))
    except (httpx.HTTPError,ValueError,TypeError):
        print('Unable to read updates. Check connectivity, token, and whether a webhook or another poller is active.',file=sys.stderr);raise SystemExit(1)
if __name__=='__main__':main()
