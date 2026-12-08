"""Centralized Arena.ai URLs and locators. Real UI drifts — keep fallbacks broad.

Selector strings are Playwright locator queries (CSS lists). Challenge text
patterns are checked separately in arena_cdp so engines are not mixed.

Live UI notes (2026-12-07 CDP audit on arena.ai):
- Prompt is TipTap/ProseMirror contenteditable (not a named textarea).
- Hidden g-recaptcha-response textarea is always present — ignore it for prompt.
- Submit is button[aria-label="Send message"][type="submit"] (appears after text).
- Generating: body text "generating" + button[aria-label="Stop generation"];
  conversation navigates to /c/{id}.
- Image artifacts are <img> on messages-prod R2 (often no a[download]).
- Invisible reCAPTCHA is ambient — do not treat as captcha by itself.
"""

URLS = {
    'agent': 'https://arena.ai/agent',
    'video': 'https://arena.ai/video',
    'image': 'https://arena.ai/image',
    'text': 'https://arena.ai/',
}

SELECTORS = {
    # Prefer TipTap composer; avoid g-recaptcha-response and other hidden textareas.
    'prompt': (
        '.tiptap.ProseMirror[contenteditable="true"], '
        'div.ProseMirror[contenteditable="true"], '
        '[contenteditable="true"][data-prompt], [role="textbox"][data-prompt], '
        'textarea[name="prompt"], textarea[data-testid*="prompt"], '
        'form textarea:not(.g-recaptcha-response):not([name="g-recaptcha-response"]), '
        '[contenteditable="true"], [role="textbox"]'
    ),
    'upload': (
        'input[type="file"][accept*="image"], input[type="file"][data-testid*="upload"], '
        'input[type="file"]'
    ),
    'submit': (
        'button[aria-label="Send message"], '
        'button[type="submit"][aria-label*="Send" i], '
        'button[aria-label="Send"], button[aria-label="Submit"], '
        'button[type="submit"], button[data-testid*="submit"], button[data-testid*="send"]'
    ),
    'download': (
        'a[data-artifact], a[download], '
        'a[href*=".zip"], a[href*=".mp4"], a[href*=".png"], a[href*=".webp"], a[href*=".jpg"], '
        'button[aria-label*="Download" i], a[aria-label*="Download" i], '
        'button[data-testid*="download"], [data-testid="download"]'
    ),
    # Live image/video results (Arena battle cards); exclude tiny avatars via CDP filters.
    'result_image': (
        'img[src*="cloudflarestorage.com"], img[src*="messages-prod"], '
        'img[alt*=".webp"], img[alt*=".png"], img[alt*=".jpg"], '
        'img.cursor-pointer[src^="http"], img[src^="blob:"]'
    ),
    'result_video': (
        'video[src*="cloudflarestorage.com"], video[src*="messages-prod"], '
        'video[src^="blob:"], video[src^="http"]'
    ),
    'response': (
        '[data-response], [data-testid="assistant-message"], [data-role="assistant"], '
        'article[data-message], .assistant-message, '
        '[data-testid*="assistant"], [class*="assistant-message"], '
        # Arena battle / compare cards (Assistant A/B).
        '[data-testid*="response"], [data-testid*="message-content"], '
        '[class*="MessageContent"], [class*="markdown"], '
        'main article, [role="article"]'
    ),
    # Cloudflare Turnstile / login walls / rate-limit overlays (CSS only).
    # Do NOT include ambient g-recaptcha-response — it is always in the DOM.
    'captcha': (
        'iframe[src*="turnstile"], iframe[src*="challenges.cloudflare"], '
        '.cf-turnstile, [data-captcha], [data-login-wall], [data-rate-limit]'
    ),
    'generating': (
        'button[aria-label="Stop generation"], [data-generating], [aria-busy="true"]'
    ),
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
