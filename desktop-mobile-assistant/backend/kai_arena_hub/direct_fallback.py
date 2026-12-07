"""Headless fallback. No synthetic media is misrepresented as a generated image/video."""
from __future__ import annotations

import asyncio
import html
import json
import logging
import os
import re
import zipfile
from pathlib import Path

log = logging.getLogger('kai.arena_hub.direct_fallback')

# Prefer env model, then current Flash ids (2.x ids are retired for new keys).
_MODEL_FALLBACKS = (
    'gemini-3.5-flash-lite',
    'gemini-3.8-flash',
    'gemini-3-flash-preview',
    'gemini-flash-latest',
    'gemini-2.5-flash',
)

_AGENT_PROMPT_RULES = """
Return ONLY a complete standalone HTML5 document (no markdown fences) with inline CSS and JS.
Hard requirements for a phone browser preview:
1. On first load the player must see a VISIBLE playable board (grid of tiles/cells) immediately.
2. Do NOT show a Game Over / win modal on load. Any overlay must start as display:none and only open after play.
3. Include a score (or moves) display and a Restart button that resets to a playable board.
4. Taps/clicks on tiles must change the board (match-3, same-color flood, or 15-sliding puzzle).
5. No network calls, no external scripts/fonts/images. localStorage is optional — wrap in try/catch.
6. Use a simple layout that works on a narrow phone screen (viewport meta tag).
7. Never ship a blank #board or a page that only says Game Over / Score 0 with no tiles.
"""


def _gemini_key() -> str:
    return (os.getenv('GEMINI_API_KEY') or '').strip()


def _model_candidates() -> list[str]:
    primary = (os.getenv('GEMINI_MODEL') or 'gemini-2.5-flash').strip()
    out: list[str] = []
    for name in (primary, *_MODEL_FALLBACKS):
        if name and name not in out:
            out.append(name)
    return out


def _offline_body(job: dict, mode: str) -> str:
    idea = job['idea']
    if mode == 'agent':
        return _known_good_puzzle_html(idea)
    return (
        f"# Offline planning draft\n\nRequest: {idea}\n\n"
        f"{job.get('research_summary', '')}\n\n"
        'Configure GEMINI_API_KEY for a researched answer.\n'
    )


def _known_good_puzzle_html(idea: str) -> str:
    """Deterministic sliding puzzle — always visible board, never Game Over on load."""
    title = html.escape((idea or 'Puzzle').strip()[:48] or 'Puzzle')
    return f'''<!doctype html>
<html lang="en"><head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"/>
<title>{title}</title>
<style>
:root{{--bg:#0f172a;--panel:#1e293b;--tile:#38bdf8;--accent:#f472b6;--text:#f8fafc}}
*{{box-sizing:border-box;-webkit-tap-highlight-color:transparent}}
body{{margin:0;min-height:100vh;background:radial-gradient(circle at top,#1e293b,var(--bg));color:var(--text);
font:16px/1.4 system-ui,Segoe UI,sans-serif;display:flex;flex-direction:column;align-items:center;padding:16px}}
h1{{font-size:1.25rem;margin:8px 0 4px;text-align:center}}
.meta{{opacity:.8;margin-bottom:12px}}
#board{{width:min(92vw,360px);aspect-ratio:1;display:grid;grid-template-columns:repeat(3,1fr);gap:8px;
background:var(--panel);padding:10px;border-radius:16px;box-shadow:0 12px 40px rgba(0,0,0,.35)}}
.tile,.empty{{border:0;border-radius:12px;font-size:1.6rem;font-weight:700;cursor:pointer;min-height:0}}
.tile{{background:linear-gradient(160deg,var(--tile),#0284c7);color:#0f172a}}
.tile:active{{transform:scale(.96)}}
.empty{{background:rgba(255,255,255,.06);cursor:default}}
.bar{{display:flex;gap:10px;margin-top:14px;width:min(92vw,360px)}}
.bar button{{flex:1;padding:12px;border:0;border-radius:12px;background:var(--accent);color:#111;font-weight:700;font-size:1rem}}
#win{{display:none;position:fixed;inset:0;background:rgba(15,23,42,.88);align-items:center;justify-content:center;flex-direction:column;gap:12px;z-index:5}}
#win.show{{display:flex}}
</style></head><body>
<h1>{title}</h1>
<div class="meta">Moves: <strong id="moves">0</strong> · Tap a tile next to the gap</div>
<div id="board" role="grid" aria-label="Sliding puzzle board"></div>
<div class="bar"><button type="button" id="restart">Restart</button><button type="button" id="shuffle">Shuffle</button></div>
<div id="win" role="dialog" aria-live="polite"><h2>You win!</h2><p>Nice solving.</p><button type="button" id="again">Play again</button></div>
<script>
(function(){{
  const size=3, board=document.getElementById('board'), movesEl=document.getElementById('moves');
  const win=document.getElementById('win');
  let cells=[], moves=0, gap=size*size-1;
  function goal(i){{return i+1===size*size?0:i+1}}
  function render(){{
    board.innerHTML='';
    cells.forEach((v,i)=>{{
      const b=document.createElement('button');
      b.type='button';
      b.className=v===0?'empty':'tile';
      b.textContent=v===0?'':String(v);
      b.setAttribute('aria-label', v===0?'empty':('tile '+v));
      if(v!==0) b.addEventListener('click',()=>tryMove(i));
      board.appendChild(b);
    }});
    movesEl.textContent=String(moves);
  }}
  function neighbors(i){{
    const r=Math.floor(i/size),c=i%size,out=[];
    [[r-1,c],[r+1,c],[r,c-1],[r,c+1]].forEach(([rr,cc])=>{{
      if(rr>=0&&rr<size&&cc>=0&&cc<size) out.push(rr*size+cc);
    }});
    return out;
  }}
  function tryMove(i){{
    if(!neighbors(i).includes(gap)) return;
    cells[gap]=cells[i]; cells[i]=0; gap=i; moves++;
    render();
    if(cells.every((v,idx)=>v===goal(idx))) win.classList.add('show');
  }}
  function shuffle(){{
    cells=Array.from({{length:size*size}},(_,i)=>goal(i));
    gap=size*size-1; moves=0; win.classList.remove('show');
    for(let n=0;n<120;n++){{
      const opts=neighbors(gap);
      const j=opts[Math.floor(Math.random()*opts.length)];
      cells[gap]=cells[j]; cells[j]=0; gap=j;
    }}
    if(cells.every((v,idx)=>v===goal(idx))) return shuffle();
    render();
  }}
  document.getElementById('restart').onclick=shuffle;
  document.getElementById('shuffle').onclick=shuffle;
  document.getElementById('again').onclick=shuffle;
  shuffle();
}})();
</script>
</body></html>
'''


def _strip_fences(body: str) -> str:
    body = (body or '').strip()
    if body.startswith('```'):
        lines = body.splitlines()
        body = '\n'.join(lines[1:] if not lines[-1].strip().startswith('```') else lines[1:-1]).strip()
    return body


def _is_playable_agent_html(body: str) -> bool:
    """Reject Gemini pages that blank the board or open Game Over on load."""
    if not body or '<html' not in body.lower():
        return False
    low = body.lower()
    if 'offline starter' in low and 'configure gemini_api_key' in low:
        return False
    # Must have script-driven interactivity.
    if '<script' not in low:
        return False
    if not re.search(r'button|onclick|addeventlistener', low):
        return False
    # Visible board/grid hooks.
    if not re.search(r'id=["\']board["\']|role=["\']grid["\']|class=["\'][^"\']*board', low):
        # sliding tiles / canvas also OK
        if 'canvas' not in low and not re.search(r'tile|cell|grid', low):
            return False
    # Modal/overlays must not start visible as flex/block without none.
    # Flag patterns like style="display:flex" on a game-over node at rest.
    if re.search(
        r'id=["\'][^"\']*(modal|gameover|game-over|overlay)[^"\']*["\'][^>]*style=["\'][^"\']*display\s*:\s*flex',
        low,
    ):
        return False
    # CSS default display:flex on #modal without a .hidden/none companion is risky —
    # require display:none somewhere for modal/gameover if those words appear.
    if re.search(r'game\s*over|gameover', low) and 'display:none' not in low.replace(' ', ''):
        if 'display: none' not in low:
            return False
    return True


def _generate_with_gemini(key: str, prompt: str) -> str:
    from google import genai

    client = genai.Client(api_key=key)
    last_err: Exception | None = None
    for model in _model_candidates():
        try:
            result = client.models.generate_content(model=model, contents=prompt)
            body = _strip_fences(result.text or '')
            if not body:
                raise RuntimeError(f'Empty response from Gemini model {model}')
            if model != _model_candidates()[0]:
                log.info('Gemini succeeded with fallback model %s', model)
            return body
        except Exception as e:
            last_err = e
            log.warning('Gemini model %s failed: %s', model, e)
            continue
    raise RuntimeError(f'Gemini direct generation failed: {last_err}') from last_err


async def execute(job, folder):
    mode = job['mode']
    idea = job['idea']
    folder = Path(folder)
    if mode in ('image', 'video'):
        raise RuntimeError(
            f'Direct {mode} generation is not configured; use Arena or configure a supported media provider.'
        )
    key = _gemini_key()
    if not key:
        body = _offline_body(job, mode)
    elif mode != 'agent':
        prompt = job['arena_prompt'] + '\nReturn a detailed Markdown report.'
        body = await asyncio.to_thread(_generate_with_gemini, key, prompt)
    else:
        prompt = (
            job.get('arena_prompt')
            or job.get('idea')
            or 'Build a simple puzzle game'
        ) + '\n' + _AGENT_PROMPT_RULES
        try:
            body = await asyncio.to_thread(_generate_with_gemini, key, prompt)
        except Exception as e:
            log.warning('Gemini agent generation failed (%s); using known-good puzzle template', e)
            body = _known_good_puzzle_html(idea)
        if not _is_playable_agent_html(body):
            log.warning('Gemini HTML failed playable checks; using known-good puzzle template')
            body = _known_good_puzzle_html(idea)
    if mode == 'agent':
        if not _is_playable_agent_html(body):
            body = _known_good_puzzle_html(idea)
        p = folder / 'app.zip'
        with zipfile.ZipFile(p, 'w', zipfile.ZIP_DEFLATED) as z:
            z.writestr('index.html', body)
        return [p.name]
    p = folder / 'report.md'
    p.write_text(body, encoding='utf-8')
    (folder / 'report.json').write_text(
        json.dumps({'idea': idea, 'content': body}, ensure_ascii=False, indent=2),
        encoding='utf-8',
    )
    return ['report.md', 'report.json']
