'use strict';
// Only public, static UI resources are cached. Never cache authenticated API data,
// files, screenshots, pairing tokens, or WebSocket traffic.
const CACHE='assistant-static-ultimate-v1';
const ASSETS=['/offline.html','/style.css','/app.js','/markdown.js','/manifest.json','/icon-192.png','/icon-512.png'];
self.addEventListener('install',event=>event.waitUntil(caches.open(CACHE).then(c=>c.addAll(ASSETS))));
self.addEventListener('activate',event=>event.waitUntil(caches.keys().then(keys=>Promise.all(keys.filter(k=>k.startsWith('assistant-static-')&&k!==CACHE).map(k=>caches.delete(k))))));
self.addEventListener('fetch',event=>{
 const req=event.request,url=new URL(req.url);
 if(req.method!=='GET'||url.origin!==self.location.origin)return;
 if(req.mode==='navigate'){
  event.respondWith(fetch(req).catch(async()=>await caches.match('/offline.html')||Response.error()));return;
 }
 if(!ASSETS.includes(url.pathname)||url.search)return;
 event.respondWith(fetch(req).catch(async()=>await caches.match(url.pathname)||Response.error()));
});
