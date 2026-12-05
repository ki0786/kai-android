'use strict';
const assert=require('assert');
class Node {
 constructor(tag){this.tag=tag;this.children=[];this.textContent='';this.className='';this.type=''}
 append(...items){this.children.push(...items)}
 replaceChildren(...items){this.children=items}
 set innerHTML(value){throw Error('Unsafe innerHTML used')}
}
global.document={createElement:tag=>new Node(tag),createTextNode:text=>({textContent:text,tag:'#text'})};
const md=require('../frontend/markdown.js');
const root=new Node('root'), proposals=[], copied=[];
md.render(root,'# Title\n**bold** *italic* `code` <img src=x onerror=alert(1)>\n- one\n1. two\n```js\n<script>alert(1)</script>\n```\n```action_proposal\n{"kind":"app","params":{"name":"notepad"}}\n```\naction_proposal: {"kind":"command","params":{"name":"system_info"}}', {copy:(text)=>copied.push(text),propose:(_,a)=>proposals.push(a)});
assert.equal(proposals.length,2);assert.equal(proposals[0].params.name,'notepad');assert.equal(proposals[1].kind,'command');
const tags=[];function walk(x){tags.push(x.tag);for(const y of x.children||[])walk(y)}walk(root);
assert(tags.includes('h1'));assert(tags.includes('strong'));assert(tags.includes('em'));assert(tags.includes('ul'));assert(tags.includes('ol'));assert(tags.includes('code'));assert(!tags.includes('script'));assert(!tags.includes('img'));
const box=root.children.find(x=>x.className==='code-block');box.children[0].children[1].onclick();assert.equal(copied[0],'<script>alert(1)</script>');
assert.equal(md.proposal('{"kind":"app","params":[]}'),null);assert.equal(md.proposal('{bad'),null);
const links=new Node('root');md.render(links,'[source](https://example.com) https://example.org/a. [bad](javascript:alert(1))',{},true);const l=links.children[0].children.filter(x=>x.tag==='a');assert.equal(l.length,2);assert.equal(l[0].href,'https://example.com/');assert.equal(l[0].rel,'noopener noreferrer');
console.log('Markdown tests passed');
