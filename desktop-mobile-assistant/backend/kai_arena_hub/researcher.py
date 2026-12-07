"""Mode routing + Gemini Search Grounding research with clean offline fallback."""
from __future__ import annotations

import os
import re


GUIDANCE = {
    'agent': (
        'Create a complete accessible, responsive interactive app. '
        'Include all required files, controls, and instructions; make it usable on mobile.'
    ),
    'video': (
        'Create a cinematic video with clear subject, action, camera movement, '
        'lighting, pacing and coherent visual continuity.'
    ),
    'image': (
        'Create a high-resolution image with precise composition, lighting, texture, '
        'subject and color. Respect supplied reference images.'
    ),
    'text': (
        'Provide a structured, accurate response; distinguish uncertainty, '
        'and cite sources when available.'
    ),
}

ARTIFACT = {'agent': 'zip', 'video': 'mp4', 'image': 'png', 'text': 'md'}


def detect_mode(idea: str) -> str:
    s = idea.lower()
    if re.search(r'\b(video|film|cinematic|animation|commercial|clip)\b', s):
        return 'video'
    if re.search(r'\b(image|photo|photograph|picture|illustration|portrait|edit image)\b', s):
        return 'image'
    if re.search(r'\b(app|game|puzzle|website|web site|tool|interactive)\b', s):
        return 'agent'
    return 'text'


def _slug(idea: str) -> str:
    return re.sub(r'[^a-z0-9]+', '-', idea.lower()).strip('-')[:50].strip('-') or 'project'


def _gemini_research(idea: str, mode: str) -> str | None:
    key = (os.getenv('GEMINI_API_KEY') or '').strip()
    if not key:
        return None
    try:
        from google import genai
        from google.genai import types

        client = genai.Client(api_key=key)
        model = os.getenv('GEMINI_MODEL', 'gemini-2.5-flash')
        prompt = (
            f'Research practical, current considerations for this {mode} request. '
            f'Be concise and indicate uncertainty: {idea}'
        )
        response = client.models.generate_content(
            model=model,
            contents=prompt,
            config=types.GenerateContentConfig(
                tools=[types.Tool(google_search=types.GoogleSearch())],
            ),
        )
        text = (getattr(response, 'text', None) or '').strip()
        return text or None
    except Exception:
        # Offline / quota / SDK errors: fall through to local planner.
        return None


def research(idea: str, mode: str = 'auto') -> dict:
    mode = detect_mode(idea) if mode == 'auto' else mode
    if mode not in GUIDANCE:
        mode = 'text'
    summary = (
        'Offline planning: prioritize the requested outcome, usability, '
        'and modality-specific quality.'
    )
    grounded = _gemini_research(idea, mode)
    if grounded:
        summary = grounded
    return {
        'detected_mode': mode,
        'project_slug': _slug(idea),
        'research_summary': summary,
        'arena_prompt': f"{GUIDANCE[mode]}\n\nRequest: {idea}\n\nResearch context: {summary}",
        'expected_artifact_type': ARTIFACT[mode],
    }
