"""Centralized Arena.ai URLs and locators. Real UI drifts — keep fallbacks broad.

Selector strings are Playwright locator queries (CSS lists). Challenge text
patterns are checked separately in arena_cdp so engines are not mixed.
"""

URLS = {
    'agent': 'https://arena.ai/agent',
    'video': 'https://arena.ai/video',
    'image': 'https://arena.ai/image',
    'text': 'https://arena.ai/',
}

SELECTORS = {
    'prompt': (
        'textarea[name="prompt"], textarea[data-testid*="prompt"], '
        '[contenteditable="true"][data-prompt], [role="textbox"][data-prompt], '
        'form textarea, textarea, [contenteditable="true"], [role="textbox"]'
    ),
    'upload': (
        'input[type="file"][accept*="image"], input[type="file"][data-testid*="upload"], '
        'input[type="file"]'
    ),
    'submit': (
        'button[type="submit"], button[aria-label="Send"], button[aria-label="Submit"], '
        'button[data-testid*="submit"], button[data-testid*="send"], '
        'form button:not([disabled])'
    ),
    'download': (
        'a[data-artifact], a[download], a[href*=".zip"], a[href*=".mp4"], a[href*=".png"], '
        'button[data-testid*="download"], [data-testid="download"]'
    ),
    'response': (
        '[data-response], [data-testid="assistant-message"], [data-role="assistant"], '
        'article[data-message], .assistant-message'
    ),
    # Cloudflare Turnstile, login walls, rate-limit overlays (CSS only).
    'captcha': (
        'iframe[src*="turnstile"], iframe[src*="challenges.cloudflare"], '
        '.cf-turnstile, [data-captcha], [data-login-wall], [data-rate-limit]'
    ),
    'generating': '[data-generating], [aria-busy="true"]',
}

# Case-insensitive substrings scanned via page content during waits.
CHALLENGE_TEXT = (
    'verify you are human',
    'sign in to continue',
    'log in to continue',
    'rate limit',
    'too many requests',
    'complete the security check',
)

MOCK_URLS = {m: '/mock/' + m for m in URLS}
