"""Ephemeral CONNECT-only egress guard for trusted yt-dlp binaries.

No response URL can connect to private/loopback/link-local addresses through the
proxy. This is not an OS sandbox: administrators must use a trusted yt-dlp binary.
"""
import asyncio,base64,hmac,secrets,socket
from .deep_research import public_addresses

class GuardProxy:
    def __init__(self):self.user=secrets.token_hex(12);self.password=secrets.token_hex(24);self.server=None
    async def __aenter__(self):
        self.server=await asyncio.start_server(self.handle,'127.0.0.1',0,limit=32768)
        port=self.server.sockets[0].getsockname()[1]
        self.url='http://'+self.user+':'+self.password+'@127.0.0.1:'+str(port)
        return self
    async def __aexit__(self,*args):self.server.close();await self.server.wait_closed()
    async def handle(self,reader,writer):
        upstream=None
        try:
            raw=await asyncio.wait_for(reader.readuntil(b'\r\n\r\n'),5)
            lines=raw.decode('latin-1').split('\r\n');parts=lines[0].split(' ')
            if len(parts)!=3 or parts[0]!='CONNECT':raise ValueError('CONNECT only')
            auth=next((x.split(':',1)[1].strip() for x in lines[1:] if x.lower().startswith('proxy-authorization:')),'')
            expected='Basic '+base64.b64encode((self.user+':'+self.password).encode()).decode()
            if not hmac.compare_digest(auth,expected):raise ValueError('Unauthorized')
            hostport=parts[1]
            if hostport.startswith('['):host,rest=hostport[1:].split(']',1);port=int(rest.removeprefix(':'))
            else:host,port=hostport.rsplit(':',1);port=int(port)
            if port!=443:raise ValueError('HTTPS port only')
            addresses=await public_addresses(host,port)
            upstream,upwriter=await asyncio.wait_for(asyncio.open_connection(addresses[0],port),10)
            writer.write(b'HTTP/1.1 200 Connection Established\r\n\r\n');await writer.drain()
            async def relay(source,dest):
                while True:
                    data=await source.read(65536)
                    if not data:break
                    dest.write(data);await dest.drain()
            tasks=[asyncio.create_task(relay(reader,upwriter)),asyncio.create_task(relay(upstream,writer))]
            try:await asyncio.wait(tasks,return_when=asyncio.FIRST_COMPLETED)
            finally:
                for t in tasks:t.cancel()
                await asyncio.gather(*tasks,return_exceptions=True);upwriter.close();await upwriter.wait_closed()
        except Exception:
            try:writer.write(b'HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');await writer.drain()
            except Exception:pass
        finally:
            writer.close()
            try:await writer.wait_closed()
            except Exception:pass
