"""Strip Arena.ai UI chrome from CDP/body scrapes so response.md is answer-only."""
from __future__ import annotations

import re

# Exact lines that are Arena chrome / nav / footer / voting (case-folded match).
_CHROME_EXACT = frozenset(
    {
        'new chat',
        'leaderboard',
        'inbox',
        'search',
        'see more',
        'today',
        'yesterday',
        'get more done with agents',
        'try it now',
        'hide this',
        'terms of use',
        'privacy policy',
        'cookies',
        'a is better',
        'both are good',
        'both are bad',
        'b is better',
        'chat',
        'model',
        'agent',
        'text',
        'image',
        'video',
        'home',
        'settings',
        'sign in',
        'log in',
        'login',
        'sign up',
        'learn more',
        'share',
        'copy',
        'regenerate',
        'continue',
        'stop',
        'send',
        'assistant a',
        'assistant b',
    }
)

# Prompt-catalog / marketing stubs that leak into body scrapes.
_CHROME_SUBSTRINGS = (
    'provide a structured, accurate response',
    'create a high-resolution image',
    'create a complete accessible',
    'create a cinematic video',
    'start evaluating agentic',
    'chatcompare and test',
    'agentlet agents',
    'compare and test the latest models',
    'let agents get work done for you',
    'get more done with agents',
    'modality',
    'terms of use',
    'privacy policy',
)

_ASSISTANT_SPLIT = re.compile(
    r'(?im)^\s*Assistant\s+([AB])\s*$',
)
_EMAIL = re.compile(r'^[^\s@]+@[^\s@]+\.[^\s@]+$')
_REQUEST_LINE = re.compile(r'(?im)^\s*Request:\s*.+$')
_RESEARCH_LINE = re.compile(r'(?im)^\s*Research context:\s*.+$')
_WHITESPACE = re.compile(r'\n{3,}')


def _is_chrome_line(line: str) -> bool:
    stripped = line.strip()
    if not stripped:
        return False
    low = stripped.lower()
    if low in _CHROME_EXACT:
        return True
    if _EMAIL.match(stripped):
        return True
    if any(token in low for token in _CHROME_SUBSTRINGS):
        return True
    if _REQUEST_LINE.match(stripped) or _RESEARCH_LINE.match(stripped):
        return True
    # Truncated prompt-catalog rows often end with ellipsis glyphs.
    if low.endswith(('…', '...')) and (
        low.startswith('create ') or low.startswith('provide ') or 'composition' in low
    ):
        return True
    return False


def _strip_chrome_lines(text: str) -> str:
    kept: list[str] = []
    for line in (text or '').splitlines():
        if _is_chrome_line(line):
            continue
        kept.append(line.rstrip())
    # Drop leading/trailing blank runs.
    while kept and not kept[0].strip():
        kept.pop(0)
    while kept and not kept[-1].strip():
        kept.pop()
    return _WHITESPACE.sub('\n\n', '\n'.join(kept)).strip()


def _extract_assistant_blocks(text: str) -> dict[str, str]:
    """Pull Assistant A/B bodies from a full-page scrape."""
    matches = list(_ASSISTANT_SPLIT.finditer(text or ''))
    if not matches:
        return {}
    blocks: dict[str, str] = {}
    for i, match in enumerate(matches):
        label = match.group(1).upper()
        start = match.end()
        end = matches[i + 1].start() if i + 1 < len(matches) else len(text)
        body = _strip_chrome_lines(text[start:end])
        # Stop at voting / footer leftovers that survived strip.
        cut_markers = (
            '\nA is better',
            '\nBoth are good',
            '\nChat\n',
            '\nGet More Done',
        )
        cut_at = len(body)
        for marker in cut_markers:
            idx = body.find(marker)
            if idx != -1:
                cut_at = min(cut_at, idx)
        body = body[:cut_at].strip()
        if body:
            blocks[label] = body
    return blocks


def clean_arena_text(raw: str) -> str:
    """Return answer-only markdown from an Arena CDP/body scrape.

    Prefers Assistant A (and B when present). Falls back to chrome-stripped full text.
    """
    text = (raw or '').replace('\r\n', '\n').replace('\r', '\n').strip()
    if not text:
        return ''

    blocks = _extract_assistant_blocks(text)
    if blocks:
        parts: list[str] = []
        if 'A' in blocks:
            if 'B' in blocks:
                parts.append('## Assistant A\n\n' + blocks['A'])
            else:
                parts.append(blocks['A'])
        if 'B' in blocks:
            if 'A' in blocks:
                parts.append('## Assistant B\n\n' + blocks['B'])
            else:
                parts.append(blocks['B'])
        cleaned = '\n\n'.join(parts).strip()
        if cleaned:
            return cleaned

    had_chrome = any(
        marker in text
        for marker in (
            'New Chat',
            'Leaderboard',
            'Get More Done With Agents',
            'Terms of Use',
            'Assistant A',
            'Assistant B',
        )
    )
    cleaned = _strip_chrome_lines(text)
    if had_chrome and cleaned:
        # Drop leftover sidebar/history stubs (short lines without sentence punctuation).
        paras = []
        for block in re.split(r'\n\s*\n', cleaned):
            block = block.strip()
            if not block:
                continue
            if (
                len(block) < 120
                and not re.search(r'[.!?]', block)
                and '\n' not in block
            ):
                continue
            paras.append(block)
        cleaned = '\n\n'.join(paras).strip()
    # If stripping removed almost everything, keep a short original slice rather than empty.
    if len(cleaned) < 40 and len(text) > 80 and not had_chrome:
        # Last resort: drop known chrome exact lines only.
        kept = [ln for ln in text.splitlines() if ln.strip().lower() not in _CHROME_EXACT]
        cleaned = _WHITESPACE.sub('\n\n', '\n'.join(kept)).strip()
    return cleaned
