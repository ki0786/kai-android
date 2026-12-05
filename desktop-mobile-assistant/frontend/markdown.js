'use strict';
// Construct only fixed, allowlisted DOM elements; text never enters an HTML parser.
(function(root){
 function el(tag, text, cls){const e=document.createElement(tag);if(text!==undefined)e.textContent=text;if(cls)e.className=cls;return e}
 function inline(parent,text){
  const re=/(`[^`\n]+`|\*\*[^*\n]+\*\*|\*[^*\n]+\*|\[[^\]\n]{1,200}\]\(https?:\/\/[^\s)]+\)|https?:\/\/[^\s<>\]\)]+)/gi;let last=0,m;
  while((m=re.exec(text))){
   parent.append(document.createTextNode(text.slice(last,m.index)));const t=m[0];
   if(t[0]==='`'||t[0]==='*') parent.append(el(t[0]==='`'?'code':t.startsWith('**')?'strong':'em',t.slice(t.startsWith('**')?2:1,t.startsWith('**')?-2:-1)));
   else {
    const match=t.match(/^\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)$/i);let url=match?match[2]:t;let suffix='';
    if(!match){const trailing=url.match(/[.,!?;:]+$/);if(trailing){suffix=trailing[0];url=url.slice(0,-suffix.length)}}
    try{const parsed=new URL(url);if(!['http:','https:'].includes(parsed.protocol)||parsed.username||parsed.password)throw Error('invalid');const link=el('a',match?match[1]:url);link.href=parsed.href;link.target='_blank';link.rel='noopener noreferrer';parent.append(link);if(suffix)parent.append(document.createTextNode(suffix))}catch(_){parent.append(document.createTextNode(t))}
   }
   last=re.lastIndex;
  }
  parent.append(document.createTextNode(text.slice(last)));
 }
 function proposal(raw){try{const x=JSON.parse(raw);return x && typeof x==='object' && !Array.isArray(x) && ['command','app','url','gui'].includes(x.kind) && x.params && typeof x.params==='object' && !Array.isArray(x.params)?x:null}catch(_){return null}}
 function render(target,text,callbacks={},actions=true){
  target.replaceChildren();const lines=String(text).replace(/\r\n/g,'\n').split('\n');let i=0;
  while(i<lines.length){let line=lines[i];if(!line.trim()){i++;continue}
   let fence=line.match(/^\s*```([\w-]*)\s*$/);
   if(fence){let lang=fence[1],body=[];i++;while(i<lines.length&&!/^\s*```\s*$/.test(lines[i]))body.push(lines[i++]);if(i<lines.length)i++;
    let code=body.join('\n'),action=lang==='action_proposal' && actions?proposal(code):null;
    if(action && callbacks.propose){callbacks.propose(target,action);continue}
    const box=el('div',undefined,'code-block'),head=el('div',undefined,'code-head');head.append(el('span',lang||'code'));const copy=el('button','Copy','subtle copy-code');copy.type='button';copy.onclick=()=>callbacks.copy?.(code,copy);head.append(copy);box.append(head,el('pre',code));target.append(box);continue;
   }
   let actionLine=line.match(/^\s*action_proposal\s*:\s*(\{.*\})\s*$/i);let action=actionLine&&actions?proposal(actionLine[1]):null;
   if(action && callbacks.propose){callbacks.propose(target,action);i++;continue}
   let heading=line.match(/^(#{1,6})\s+(.+)$/);if(heading){const h=el('h'+heading[1].length);inline(h,heading[2]);target.append(h);i++;continue}
   let list=line.match(/^\s*(?:([-*+])\s+|(\d+)\.\s+)(.+)$/);
   if(list){const ordered=!!list[2],ul=el(ordered?'ol':'ul');while(i<lines.length){const item=lines[i].match(/^\s*(?:([-*+])\s+|(\d+)\.\s+)(.+)$/);if(!item||!!item[2]!==ordered)break;const li=el('li');inline(li,item[3]);ul.append(li);i++}target.append(ul);continue}
   const paragraph=el('p');inline(paragraph,line);target.append(paragraph);i++;
  }
 }
 root.AssistantMarkdown={render,proposal};
 if(typeof module!=='undefined' && module.exports)module.exports={render,proposal};
})(typeof globalThis!=='undefined'?globalThis:window);
