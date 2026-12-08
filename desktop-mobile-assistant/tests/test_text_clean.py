"""Arena CDP/body chrome stripping for text jobs."""
from backend.kai_arena_hub.text_clean import clean_arena_text

NOISY = """New Chat
Leaderboard
Inbox
Search
See more
TODAY
Provide a structured, accurate response; distinguish uncertainty, and cite sources when available.
Create a high-resolution image with precise composition, lighting, texture, subject and color. Respe
Get More Done With Agents

Start evaluating agentic AI on Arena today. Learn more

Try it now
Hide this
kai923326@gmail.com
Terms of Use
Privacy Policy
Cookies
Assistant A

This is a screenshot of an Android app called KAI.

Mic off: muted.
Gear icon: Opens settings.

Source: Text visible in the screenshot.

Assistant B

This is a screenshot of KAI, a voice-first assistant.

Provide a structured, accurate response; distinguish uncertainty, and cite sources when available.

Request: what is this

Research context: Offline planning: prioritize the requested outcome.

A is better
Both are good
Both are bad
B is better




Chat

ChatCompare and test the latest models
AgentLet agents get work done for you
Model
"""


def test_clean_extracts_assistant_a_and_b():
    cleaned = clean_arena_text(NOISY)
    assert 'New Chat' not in cleaned
    assert 'Leaderboard' not in cleaned
    assert 'Get More Done With Agents' not in cleaned
    assert 'Terms of Use' not in cleaned
    assert 'A is better' not in cleaned
    assert 'Provide a structured' not in cleaned
    assert 'Request: what is this' not in cleaned
    assert '## Assistant A' in cleaned
    assert '## Assistant B' in cleaned
    assert 'Android app called KAI' in cleaned
    assert 'voice-first assistant' in cleaned


def test_clean_single_assistant_without_headers():
    raw = (
        "New Chat\nLeaderboard\nAssistant A\n\n"
        "Buy the teak sofa this week — free delivery in Mysore.\n\n"
        "A is better\nBoth are good\n"
    )
    cleaned = clean_arena_text(raw)
    assert cleaned.startswith('Buy the teak sofa')
    assert '## Assistant' not in cleaned
    assert 'New Chat' not in cleaned


def test_clean_already_clean_passthrough():
    body = 'A short furniture ad for KGN teak chairs.'
    assert clean_arena_text(body) == body
