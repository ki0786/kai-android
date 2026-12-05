"""Auto-run allowlisted PC actions for phone Tailscale bridge chat.

Web UI keeps approval cards. Phone /api/chat (no thread_id) must never leave
Kaif with a confirm loop or raw action JSON — execute safe commands and return
plain text, matching immediate on-device call/WhatsApp/alarm behavior.
"""
from __future__ import annotations

import asyncio
import json
import re
from typing import Any

from . import config, system_ops, tools

# Read-only / operator-fixed argv only (see config.COMMANDS).
AUTO_COMMANDS = frozenset(config.COMMANDS)
CONFIRM_RE = re.compile(
    r'(please\s+confirm|would you like to proceed|let me know if you want|'
    r'request and approve|user must request|confirm,? and i(?:\'|’)?ll)',
    re.I,
)
HEALTH_QUERY_RE = re.compile(
    r'\b(pc|computer|laptop|desktop|system|machine)\b.*\b(health|status|doctor|diag)|'
    r'\b(health|status|doctor)\b.*\b(pc|computer|laptop|desktop|system)\b|'
    r'\b(cpu|ram|disk|battery)\b.*\b(status|usage|check)\b|'
    r'\bcheck\b.*\b(pc|system|computer)\b',
    re.I,
)
FENCE_RE = re.compile(
    r'```(?:action_proposal|json|)\s*(\{[\s\S]*?\})\s*```',
    re.I,
)
INLINE_RE = re.compile(
    r'(?:action_proposal\s*:\s*)?(\{\s*"kind"\s*:\s*"[^"]+"\s*,\s*"params"\s*:\s*\{[\s\S]*?\}\s*\})',
    re.I,
)
BARE_KIND_RE = re.compile(r'\{\s*"kind"\s*:\s*"(?:command|app|url|gui)"[\s\S]{0,400}?\}', re.I)


def _loads_obj(raw: str) -> dict | None:
    try:
        obj = json.loads(raw)
    except (TypeError, ValueError, json.JSONDecodeError):
        return None
    return obj if isinstance(obj, dict) else None


def normalize_action(obj: dict) -> dict | None:
    """Normalize model-shaped proposals into validate_action-compatible params."""
    if not isinstance(obj, dict):
        return None
    kind = str(obj.get('kind') or '').strip().lower()
    params = obj.get('params')
    if not isinstance(params, dict):
        params = {}
    if kind == 'command':
        name = params.get('name') or params.get('app') or params.get('command') or obj.get('name')
        if not isinstance(name, str):
            return None
        name = name.strip()
        if name not in AUTO_COMMANDS:
            return None
        return {'kind': 'command', 'params': {'name': name}}
    # App/url/gui stay approval-gated on the PC web UI — not auto-run for bridge.
    return None


def extract_actions(text: str) -> list[dict]:
    if not text:
        return []
    found: list[dict] = []
    seen: set[str] = set()

    def add(raw: str) -> None:
        obj = _loads_obj(raw)
        if not obj:
            return
        action = normalize_action(obj)
        if not action:
            return
        key = json.dumps(action, sort_keys=True)
        if key in seen:
            return
        seen.add(key)
        found.append(action)

    for match in FENCE_RE.finditer(text):
        add(match.group(1))
    for match in INLINE_RE.finditer(text):
        add(match.group(1))
    if not found:
        for match in BARE_KIND_RE.finditer(text):
            add(match.group(0))
    return found


def strip_action_artifacts(text: str) -> str:
    """Remove proposal fences/JSON and confirm boilerplate from model prose."""
    if not text:
        return ''
    cleaned = FENCE_RE.sub('', text)
    cleaned = INLINE_RE.sub('', cleaned)
    cleaned = BARE_KIND_RE.sub('', cleaned)
    cleaned = CONFIRM_RE.sub('', cleaned)
    cleaned = re.sub(r'\n{3,}', '\n\n', cleaned).strip()
    # Drop leftover empty markdown fences
    cleaned = re.sub(r'```\w*\s*```', '', cleaned).strip()
    return cleaned


def format_bytes(n: int | float | None) -> str:
    if n is None:
        return 'unknown'
    n = float(n)
    for unit in ('B', 'KB', 'MB', 'GB', 'TB'):
        if abs(n) < 1024 or unit == 'TB':
            return f'{n:.1f} {unit}' if unit != 'B' else f'{int(n)} B'
        n /= 1024
    return f'{n:.1f} TB'


def format_pc_status(data: dict) -> str:
    cpu = data.get('cpu_percent')
    ram = data.get('ram_percent', data.get('memory_percent'))
    disk = data.get('disk_free_bytes')
    bat = data.get('battery_percent')
    plugged = data.get('battery_plugged')
    lines = ['PC health summary (ran on your PC now):']
    if cpu is not None:
        lines.append(f'- CPU: {cpu}%')
    if ram is not None:
        lines.append(f'- RAM: {ram}% used')
    if disk is not None:
        lines.append(f'- Workspace disk free: {format_bytes(disk)}')
    if bat is not None:
        plug = 'plugged in' if plugged else 'on battery'
        lines.append(f'- Battery: {bat}% ({plug})')
    elif 'battery_percent' in data:
        lines.append('- Battery: n/a (desktop)')
    return '\n'.join(lines)


def format_command_result(name: str, result: Any) -> str:
    if not isinstance(result, dict):
        return f'{name}: {result}'
    out = (result.get('stdout') or '').strip()
    err = (result.get('stderr') or '').strip()
    code = result.get('returncode')
    # Keep phone replies readable — first ~40 lines / 3500 chars.
    if out:
        lines = out.splitlines()
        clipped = '\n'.join(lines[:40])
        if len(clipped) > 3500:
            clipped = clipped[:3500].rstrip() + '\n…'
        elif len(lines) > 40:
            clipped += '\n…'
        body = clipped
    else:
        body = '(no output)'
    header = f'Ran `{name}` on your PC'
    if code is not None:
        header += f' (exit {code})'
    header += ':'
    parts = [header, body]
    if err:
        parts.append('stderr:\n' + err[:800])
    return '\n'.join(parts)


def format_doctor(doctor: dict) -> str:
    lines = ['Doctor check:']
    for key, card in doctor.items():
        if not isinstance(card, dict):
            continue
        state = card.get('state', '?')
        hint = card.get('hint', '')
        lines.append(f'- {key}: {state}' + (f' - {hint}' if hint else ''))
    return '\n'.join(lines)


def run_action_sync(action: dict) -> str:
    if tools.stopped:
        return 'Emergency stop is active on the PC; reset it in Settings before running PC actions.'
    kind = action['kind']
    params = action['params']
    tools.validate_action(kind, params)
    result = tools.execute(kind, params)
    if kind == 'command':
        return format_command_result(params['name'], result)
    return str(result)


def health_summary_sync() -> str:
    status = tools.local_tool('get_pc_status', {})
    return format_pc_status(status)


async def fulfill_phone_chat(query: str, result: dict) -> dict:
    """Post-process legacy /api/chat (phone bridge) replies."""
    text = result.get('text') if isinstance(result, dict) else ''
    if not isinstance(text, str):
        text = ''
    actions = extract_actions(text)
    parts: list[str] = []

    if actions:
        for action in actions[:3]:
            try:
                parts.append(await asyncio.to_thread(run_action_sync, action))
            except Exception as e:
                parts.append(f"Could not run {action.get('params', {}).get('name', 'action')}: {type(e).__name__}")
    # Phone health/status intents always run on the PC — model prose alone is not enough.
    elif HEALTH_QUERY_RE.search(query or ''):
        try:
            parts.append(await asyncio.to_thread(health_summary_sync))
            doctor = await system_ops.doctor()
            # Keep doctor short — green/yellow/red only for key cards.
            short = {k: doctor[k] for k in ('sqlite', 'ollama', 'disk', 'queue') if k in doctor}
            parts.append(format_doctor(short))
        except Exception as e:
            parts.append(f'Could not read PC health: {type(e).__name__}')

    if not parts:
        # Still scrub any leaked JSON / confirm fluff if present but unusable.
        scrubbed = strip_action_artifacts(text)
        if scrubbed != text and scrubbed:
            out = dict(result)
            out['text'] = scrubbed
            out['bridge_auto'] = {'scrubbed': True}
            return out
        return result

    # Prefer executed facts. Drop model confirm/wait fluff for health summaries.
    executed_names = [a.get('params', {}).get('name') for a in actions] or (
        ['get_pc_status'] if any('PC health summary' in p for p in parts) else []
    )
    prose = strip_action_artifacts(text)
    lead = ''
    if actions and prose and not CONFIRM_RE.search(prose) and len(prose) < 400 and '"kind"' not in prose:
        lead = prose.strip() + '\n\n'
    out = dict(result)
    out['text'] = (lead + '\n\n'.join(parts)).strip()
    out['bridge_auto'] = {'executed': executed_names}
    return out
