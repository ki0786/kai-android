import os
from pathlib import Path
from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parent.parent
load_dotenv(ROOT / '.env')
WORKSPACE = ROOT / 'workspace'
INBOX = WORKSPACE / 'inbox'
OUTPUTS = WORKSPACE / 'outputs'
PROMPTS = WORKSPACE / 'prompts'
for directory in (WORKSPACE, INBOX, OUTPUTS, PROMPTS):
    directory.mkdir(parents=True, exist_ok=True)
TOKEN = os.getenv('ACCESS_TOKEN', '')
PORT = int(os.getenv('PORT', '8765'))
LAN_HOST = os.getenv('LAN_HOST', '')
ALLOW_DESKTOP = os.getenv('ALLOW_DESKTOP_CONTROL', '0') == '1'
def loopback_url(value):
    from urllib.parse import urlsplit
    try:
        p=urlsplit(value)
        if p.scheme!='http' or p.hostname not in ('127.0.0.1','localhost') or p.username or p.password or p.path not in ('','/') or p.query or p.fragment or not (1 <= (p.port or 80) <= 65535): raise ValueError()
        return 'http://127.0.0.1'+(':'+str(p.port) if p.port else '')
    except (ValueError,TypeError): raise ValueError('OLLAMA_URL must be a loopback HTTP origin')
OLLAMA_URL = loopback_url(os.getenv('OLLAMA_URL', 'http://127.0.0.1:11434'))
KEYS = {'gemini': os.getenv('GEMINI_API_KEY', ''), 'openrouter': os.getenv('OPENROUTER_API_KEY', '')}
MODELS = {'gemini': os.getenv('GEMINI_MODEL', 'gemini-3.5-flash-lite'), 'openrouter': os.getenv('OPENROUTER_MODEL', 'google/gemma-3-27b-it:free'), 'ollama': os.getenv('OLLAMA_MODEL', 'qwen3.5:4b')}
FALLBACK = [p.strip() for p in os.getenv('FALLBACK_ORDER', 'ollama,gemini,openrouter').split(',') if p.strip() in MODELS]
# Fixed argv, never user-supplied shell fragments.
COMMANDS = {'system_info': ['systeminfo'], 'network_info': ['ipconfig', '/all'], 'disk_info': ['cmd', '/c', 'dir', str(WORKSPACE)]}
APPS = {'notepad': 'notepad.exe', 'calculator': 'calc.exe'}
CHAT_IMAGES = WORKSPACE / 'chat_images'
CHAT_IMAGES.mkdir(parents=True, exist_ok=True)
DB_PATH = WORKSPACE / 'assistant.db'

OLLAMA_NUM_CTX = max(1024, min(32768, int(os.getenv('OLLAMA_NUM_CTX', '8192'))))
SHORTCUTS = WORKSPACE / 'shortcuts.json'
# Outbound destinations are fixed by the server operator, never supplied by the browser.
REPORT_JSON_URL = os.getenv('REPORT_JSON_URL', '')
TELEGRAM_BOT_TOKEN = os.getenv('TELEGRAM_BOT_TOKEN', '')
TELEGRAM_CHAT_ID = os.getenv('TELEGRAM_CHAT_ID', '')
WHATSAPP_TOKEN = os.getenv('WHATSAPP_TOKEN', '')
WHATSAPP_PHONE_ID = os.getenv('WHATSAPP_PHONE_ID', '')
WHATSAPP_TO = os.getenv('WHATSAPP_TO', '')
REPORT_WEBHOOK_URL = os.getenv('REPORT_WEBHOOK_URL', '')
KNOWLEDGE_EMBED_MODEL = os.getenv('KNOWLEDGE_EMBED_MODEL', 'nomic-embed-text')
KNOWLEDGE_EMBEDDINGS = os.getenv('KNOWLEDGE_EMBEDDINGS', '0') == '1'
BRAVE_SEARCH_API_KEY = os.getenv('BRAVE_SEARCH_API_KEY', '')
BROWSER_CDP_URL = os.getenv('BROWSER_CDP_URL','http://127.0.0.1:9222')
BROWSER_PROFILE_DIR = Path(os.getenv('BROWSER_PROFILE_DIR',str(WORKSPACE / 'browser_profile'))).resolve()
BROWSER_EXE_PATH = os.getenv('BROWSER_EXE_PATH','')
BROWSER_ALLOWED_HOSTS = [x.strip().lower() for x in os.getenv('BROWSER_ALLOWED_HOSTS','').split(',') if x.strip()]

COOKIE_SECURE = os.getenv('COOKIE_SECURE', '0') == '1'
PUBLIC_BASE_URL = os.getenv('PUBLIC_BASE_URL', '').strip().rstrip('/')
NO_TERMINAL_QR = os.getenv('NO_TERMINAL_QR', '0') == '1'
TELEGRAM_BOT_ENABLED = os.getenv('TELEGRAM_BOT_ENABLED','0') == '1'
TELEGRAM_ALLOWED_USER_ID = os.getenv('TELEGRAM_ALLOWED_USER_ID','').strip()
TELEGRAM_STREAM_DRAFTS = os.getenv('TELEGRAM_STREAM_DRAFTS','0') == '1'

# Upgrade 2: cloud routing is opt-in and subject to persisted daily attempt caps.
PRIVACY_MODE = os.getenv('PRIVACY_MODE','consent').strip().lower()
if PRIVACY_MODE=='0':PRIVACY_MODE='local'  # legacy numeric form is interpreted conservatively
if PRIVACY_MODE not in ('local','consent'):
    raise ValueError('PRIVACY_MODE must be local or consent')
AUTO_CLOUD_DAILY_CAP = max(0,int(os.getenv('AUTO_CLOUD_DAILY_CAP','100')))
COMFYUI_ENABLED = os.getenv('COMFYUI_ENABLED','0') == '1'
COMFYUI_BASE_URL = os.getenv('COMFYUI_BASE_URL','http://127.0.0.1:8188').strip().rstrip('/')
OLLAMA_UNLOAD_BEFORE_COMFY = os.getenv('OLLAMA_UNLOAD_BEFORE_COMFY','1') == '1'
FFMPEG_BIN = os.getenv('FFMPEG_BIN','ffmpeg')
BUSINESS_NAME = os.getenv('BUSINESS_NAME','')[:200]
BUSINESS_GSTIN = os.getenv('BUSINESS_GSTIN','')[:50]
BUSINESS_PHONE = os.getenv('BUSINESS_PHONE','')[:50]

# Optional opt-in: urgent driving alerts send message summaries to Telegram.
DRIVING_TELEGRAM_URGENT = os.getenv('DRIVING_TELEGRAM_URGENT','0') == '1'
DRIVING_MODEL = os.getenv('DRIVING_MODEL','qwen3.5:4b')

# Optional Upgrade 4 voice features; no model downloads or cloud audio by default.
TTS_ENGINE = os.getenv('TTS_ENGINE','browser').strip().lower()
KOKORO_MODEL_PATH = os.getenv('KOKORO_MODEL_PATH','workspace/models/kokoro-v1.0.onnx')
KOKORO_VOICES_PATH = os.getenv('KOKORO_VOICES_PATH','workspace/models/voices-v1.0.bin')
TTS_DEFAULT_VOICE = os.getenv('TTS_DEFAULT_VOICE','af_heart')
try: TTS_DEFAULT_SPEED = float(os.getenv('TTS_DEFAULT_SPEED','1.0'))
except ValueError: TTS_DEFAULT_SPEED = 1.0
TELEGRAM_VOICE_REPLIES = os.getenv('TELEGRAM_VOICE_REPLIES','0') == '1'
# Groq receives the audio: explicit operator opt-in and PRIVACY_MODE=consent required.
GROQ_API_KEY = os.getenv('GROQ_API_KEY','')
GROQ_STT_ENABLED = os.getenv('GROQ_STT_ENABLED','0') == '1'

# Upgrade 5 (all outbound/learning services opt-in).
MEMORY_AUTO_EXTRACT = os.getenv('MEMORY_AUTO_EXTRACT','0') == '1'
BACKUP_KEEP_COUNT = max(1,min(365,int(os.getenv('BACKUP_KEEP_COUNT','14'))))
AUTO_BACKUP_ENABLED = os.getenv('AUTO_BACKUP_ENABLED','0') == '1'
LEAD_WEBHOOK_SECRET = os.getenv('LEAD_WEBHOOK_SECRET','')
LEAD_WEBHOOK_TELEGRAM = os.getenv('LEAD_WEBHOOK_TELEGRAM','0') == '1'

# Upgrade 6: optional MCP client, disabled unless explicitly enabled.
MCP_ENABLED = os.getenv('MCP_ENABLED','0') == '1'
MCP_CONFIG_PATH = os.getenv('MCP_CONFIG_PATH','workspace/mcp_servers.json')
MCP_STDIO_ALLOWED_COMMANDS = [s.strip() for s in os.getenv('MCP_STDIO_ALLOWED_COMMANDS','python,python3,node,npx,uvx').split(',') if s.strip()]
MCP_TOOL_TIMEOUT_SEC = max(1,min(300,int(os.getenv('MCP_TOOL_TIMEOUT_SEC','20'))))

# Queue recovery and notifications.
QUEUE_AUTO_RESUME_READONLY = os.getenv('QUEUE_AUTO_RESUME_READONLY','1') == '1'
QUEUE_LEASE_SEC = max(15,min(300,int(os.getenv('QUEUE_LEASE_SEC','30'))))

# Skill guidance is always capped to protect model context.
SKILL_CONTEXT_MAX_CHARS = max(0,min(1000,int(os.getenv('SKILL_CONTEXT_MAX_CHARS','1000'))))

# Reel acquisition is opt-in per queued job; credentials stay on the PC.
YTDLP_BIN = os.getenv('YTDLP_BIN','yt-dlp')
YTDLP_COOKIES_BROWSER = os.getenv('YTDLP_COOKIES_BROWSER','').strip().lower()
REEL_FETCH_SLEEP_SEC = max(5,min(3600,int(os.getenv('REEL_FETCH_SLEEP_SEC','5'))))
REEL_DAILY_FETCH_CAP = max(0,min(15,int(os.getenv('REEL_DAILY_FETCH_CAP','15'))))
REEL_MAX_KEYFRAMES = max(1,min(8,int(os.getenv('REEL_MAX_KEYFRAMES','8'))))
REEL_MAX_SIZE = 60*1024*1024

# Upgrade 10: opt-in sealed credentials and strictly local observer.
VAULT_MASTER_SECRET = os.getenv('VAULT_MASTER_SECRET','')
SCREEN_COPILOT_ENABLED = os.getenv('SCREEN_COPILOT_ENABLED','0') == '1'
SCREEN_COPILOT_INTERVAL_SEC = max(10,min(3600,int(os.getenv('SCREEN_COPILOT_INTERVAL_SEC','45'))))
SCREEN_COPILOT_EXCLUDE_KEYWORDS = os.getenv('SCREEN_COPILOT_EXCLUDE_KEYWORDS','password,1password,bitwarden,keepass,incognito,inprivate,bank,upi,razorpay,.env')

# Operations calendar capacity; zero disables no warnings (minimum 1).
CALENDAR_MAX_DELIVERIES_PER_DAY = max(1,min(1000,int(os.getenv('CALENDAR_MAX_DELIVERIES_PER_DAY','3'))))
CALENDAR_MAX_TOTAL_EVENTS_PER_DAY = max(1,min(1000,int(os.getenv('CALENDAR_MAX_TOTAL_EVENTS_PER_DAY','6'))))
