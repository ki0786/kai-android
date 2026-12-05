# Desktop & Mobile Assistant

A small self-hosted FastAPI assistant for a Windows PC and an Android browser on the same trusted network. AI chat uses Ollama, Gemini or OpenRouter; no third-party web automation is included. External generators are used manually. This is a working starting point, **not a security-audited production deployment**.

## Security before you start

* The default LAN server uses **plain HTTP**: tokens, cookies, chat, screenshots and files can be read or modified by anyone able to intercept network traffic. Do not use on public/shared Wi-Fi or expose the port to the internet. Use a trusted private network, or put it behind a properly configured HTTPS reverse proxy/VPN. HTTPS is also generally required for Android microphone, clipboard and PWA install features; HTTP on a LAN IP is not a secure context. A manifest alone does not guarantee installation or offline support.
* The terminal QR includes the access token in its URL fragment. Anyone who photographs it can log in. The fragment is cleared from the address bar and is not sent in the initial HTTP request, but the subsequent login is still unencrypted on HTTP. Session cookies are HttpOnly, SameSite=Strict, expire after 12 hours; they cannot be Secure over HTTP. Restarting the server invalidates all sessions. There is no per-user account, MFA, persistent audit log, or brute-force protection suitable for internet use. Chat history and attached images are stored unencrypted on the PC in workspace/assistant.db and workspace/chat_images, persist across sessions, and are accessible to anyone with filesystem access or an authenticated session. Back them up securely, restrict Windows permissions, and use Clear chat or Delete chat when needed. Browser provider/model preferences remain in localStorage; old versions may have left older chat history there, which must be removed using browser site-data settings.
* A token holder can view screenshots and files, write workspace files, upload, request and approve actions, and control the PC when enabled. Treat the token as a password; use a dedicated non-admin Windows account, restrict workspace data and limit network access. API keys are stored server-side only. Don't put secrets in chat or prompts.
* AI fallback can transmit the complete conversation to a different configured provider. Only configure fallbacks you trust. Cloud provider charges and retention depend on their terms. Ollama is restricted to loopback by current configuration; other network paths and user actions still require care.
* The emergency stop rejects pending approvals and prevents new actions. It cannot interrupt a command, desktop click or typed text **already executing**; close the app/process if necessary. PyAutoGUI's top-left screen corner failsafe also applies when available.
* Workspace containment uses resolved paths and blocks ordinary traversal and symlinks that resolve outside it, but is not a hardened OS sandbox against an attacker who can concurrently change filesystem links. Use filesystem permissions and avoid running untrusted code. Commands are fixed argv, not a general shell. Ollama can invoke a limited set of local tools without separate approval, including reading workspace files and creating reminders; see below. Commands, app launches, URLs, and GUI actions always require human approval.

## Windows setup

1. Install Python 3.11+ from python.org and tick **Add Python to PATH**. Open PowerShell in this project folder.
2. Create the environment and install dependencies:
   ```powershell
   py -3 -m venv .venv
   .\.venv\Scripts\Activate.ps1
   python -m pip install -r requirements.txt
   Copy-Item .env.example .env
   python -c "import secrets; print(secrets.token_urlsafe(32))"
   ```
   If PowerShell blocks activation, use `.\.venv\Scripts\python.exe` instead of `python` below, or adjust your execution policy according to your organization's rules.
3. Edit `.env` in Notepad. Put the generated value after `ACCESS_TOKEN=`. Optionally add `GEMINI_API_KEY` and `OPENROUTER_API_KEY`, obtained from their official services; never paste them into the browser. To use local Ollama, install it from ollama.com and pull a model, for example `ollama pull qwen3.5:4b` (if available in your installed Ollama version). Set `OLLAMA_MODEL=qwen3.5:4b` in `.env` or select it in Settings. Model vision support and VRAM use depend on your Ollama version, model, context length and system; 8 GB is not guaranteed for every workload. Set model IDs in `.env` to ones available to your accounts. A `:free` model may have availability and rate limits; free status is not guaranteed.
4. Start the server:
   ```powershell
   python -m uvicorn backend.main:app --host 0.0.0.0 --port 8765
   ```
   `PORT` controls the advertised QR URL; if changed, also change Uvicorn's `--port` and firewall rule. On startup the terminal prints the LAN address and a pairing QR. Open `http://127.0.0.1:8765/` on the PC and enter your token, or scan the QR on Android. If the printed address is wrong, set `LAN_HOST` in `.env` to your PC's Wi-Fi IPv4 address (`ipconfig`), then restart. Avoid sharing screenshots of the QR.
5. If Windows Firewall asks, allow access on **Private networks** only. Alternatively, from an administrator PowerShell, add a scoped rule (replace the subnet with your actual trusted subnet):
   ```powershell
   New-NetFirewallRule -DisplayName 'Local Assistant 8765' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 8765 -Profile Private -RemoteAddress 192.168.1.0/24
   ```
   Remove it with `Remove-NetFirewallRule -DisplayName 'Local Assistant 8765'`. Never port-forward the service. Wi-Fi client isolation, VPNs, firewall profiles, and multiple adapters can prevent connections.
6. Put your Android phone on the same Wi-Fi, scan the QR with its camera and open it in Chrome. Alternatively visit the printed LAN URL and type your token. For a home-screen shortcut use Chrome's menu; full installability, microphone access, and clipboard APIs may require HTTPS. HTTPS proxies must forward WebSocket connections and preserve the original Host header; configure trusted proxy headers securely, avoid public exposure, and use a valid certificate trusted by Android.

## Usage

* Settings chooses provider/model. On HTTP 429 or network/server failure, fallback follows `FALLBACK_ORDER` in `.env` and uses each fallback's configured default model. Invalid credentials and invalid requests are reported rather than silently retried.
* Manual bridge drafts prompts via your selected provider, saves them in `workspace/prompts`, and gives copy and launch controls. You submit on the external site yourself. Download finished files to `workspace/inbox` on the PC, or upload from the phone. The watcher waits for stable file size/mtime and copies new files to `workspace/outputs`; files are listed with name and size and announced over WebSocket. It does not inspect, extract, execute or AI-summarize content. Inbox files are scanned on startup; filename, size and modification time are recorded in `workspace/.ingested.json` to prevent duplicate copies on restart. Known partial download extensions and zero-byte files are skipped. File stability is a heuristic, so unusually slow downloads may be copied before they finish if the browser does not use a partial extension; verify output files before use. Changes made during copying may require another file event or restart to retry. Files are served as downloads, not inline previews, to avoid running untrusted HTML on the app's origin.
* PC control lets you capture a primary-monitor screenshot and inspect coordinates. `ALLOW_DESKTOP_CONTROL=1` plus the settings toggle is necessary for GUI actions. Windows must have an interactive unlocked desktop. You can request only the fixed commands/apps in `backend/config.py`, HTTPS URLs, and the listed GUI operations. The approval card shows exact action parameters; it expires after 60 seconds. An approval from any logged-in device authorizes the request. Do not approve actions you do not understand. Screenshot capture may expose private information.
* Files can be listed/downloaded and text saved inside `workspace`. Don't store `.env` there. Keep untrusted executable outputs unopened unless independently verified.

## Limitations

Chat can propose an action, but never runs it automatically: you must request approval and separately approve it. The AI may propose an incorrect or dangerous action; review each proposal and its approval card. No autonomous chained task planning, automatic ZIP extraction, or production-grade OS sandbox is included. Later upgrades add an optional static offline helper, local speech output, and Reel rendering. Browser speech synthesis is available as an opt-in. Screen captures are on-demand rather than a continuous stream. This deliberately narrow implementation avoids promising production-grade controls that have not been independently audited. Rate limiting, TLS termination, secure cookie deployment, robust upload quotas, durable monitoring and audit, hardened OS sandboxing, automated tests, and operational monitoring should be added before production use.

## Automated checks

Run `python -m unittest discover -s tests -v` and `python -m compileall -q backend`. These checks use mocked actions and no external AI calls; they do not verify actual Windows UI automation, network setup, provider access or model availability.

## Synced chats, streaming, and images

Chats are shared across all authenticated devices on this server. Create, clear, or delete threads in the Chat tab. Streamed responses appear as they arrive; Stop generating cancels the request, but a reply that finished immediately before cancellation may already have been saved. Only completed, nonempty assistant responses are saved. One generation per thread is allowed at a time; another device receives a conflict if it sends, clears, or deletes that same thread while generation is active. This in-memory guard requires a **single Uvicorn worker**.

Attach Photo accepts JPEG, PNG, or WebP up to 15 MiB, and Attach PC Screen captures the primary monitor. Images are normalized to RGB JPEG at up to 1280 pixels on the longest side. Only the most recent two image attachments in the last 30 messages are included in model context. Your selected model must support images. **Cloud providers and configured cloud fallback providers receive the image and text**; disable cloud fallback in `.env` if this is not desired. A phone image is uploaded immediately when selected and an unused or removed attachment remains on disk; delete unwanted unreferenced files from `workspace/chat_images` manually when no generation is in progress. Clearing or deleting a thread removes images no longer referenced by other messages. SQLite deletion does not guarantee secure erasure from WAL files, backups, or storage media.

The current implementation doesn't import historical browser-local chats from older versions. SQLite and chat images should be backed up together with the server stopped (or via SQLite's online backup API). Plain HTTP exposes chat and image data on the network. The application is not independently security-audited or production-hardened.

## Memory, tools, shortcuts, clipboard and reminders

* **Memory & Presets** stores shared notes and prompt chips in SQLite. Up to 2,000 characters of pinned notes are included in each chat system instruction, including cloud-provider requests or fallbacks. Do not save secrets there. The default presets are seeded if the table is empty at server startup; presets insert text into the composer and do not automatically send it.
* Ollama streaming can call local time, PC status, workspace list/read, memory search and reminder creation tools. Reminder creation changes local state; it is not read-only. Tool results and workspace content can influence the model, and prompt injection can cause inappropriate tool calls; use a dedicated low-privilege account, keep secrets and untrusted files out of the workspace, and review results. The model is instructed to schedule only when asked, but this is not a deterministic authorization boundary. Local tool calls cannot launch apps, run commands, or click. `OLLAMA_NUM_CTX` defaults to 8192; reduce it if memory use is too high. Tool and vision compatibility depends on the installed model and Ollama version, and combined use may not work with every model.
* `workspace/shortcuts.json` is created with an HTTPS example. Edit it as a JSON object mapping display names to absolute `.exe`/`.lnk` files, HTTPS URLs, or existing `.py` files strictly inside `workspace/scripts`. On Windows use JSON escaped backslashes, e.g. `{"My script": "scripts/my_task.py"}` (create the script first), or `{"App": "C:\\Tools\\app.exe"}`. Refresh the browser to update quick-launch buttons. Every launch requires approval. A `.lnk`, executable, or Python script may run arbitrary code under the server's Windows account; approving it is not sandboxing. Do not use untrusted shortcuts or scripts. Paths are revalidated after approval, but the target file's contents or a shortcut's destination can change independently.
* Clipboard pull reads PC clipboard text; clipboard push requires `ALLOW_DESKTOP_CONTROL=1`, a browser confirmation, and no emergency stop. Clipboard contents may contain passwords or other sensitive data. Browser speech and clipboard functionality depend on browser/OS permissions; clipboard APIs may require HTTPS.
* Reminders are checked roughly every ten seconds while the server is running. Due events are delivered only to currently connected browsers; a reminder due while offline is marked fired and remains visible in the reminder list, but will not generate a later notification. Sound may require prior interaction and a supported browser. Reminders are not a replacement for a reliable alarm.
* Markdown is rendered using fixed DOM elements rather than model-supplied HTML. Action proposals remain untrusted and are never executed until requested and individually approved. The model may still misinterpret image questions or tool results.

**Upgrade note:** install the updated `requirements.txt` before starting the server. Existing SQLite chat data is kept; new tables are created automatically. Run one Uvicorn worker.

## Voice-to-Content Idea Map

Open **Idea Map**, create a session and type or dictate your idea. The assistant streams a short interview reply, then makes a second local Ollama request to extract the structured fields and score. The score is an AI estimate, not an objective measurement; verify every claim. Edit the fields and save them before selecting **Build Content Pack**. The generated Markdown is saved in `workspace/outputs` and is available in the Outputs tab on both devices. Sessions and map updates sync through SQLite and WebSockets. Concurrent edits use a revision check; copy unsaved text before reloading if a conflict is reported. One request per map is allowed at a time.

The Idea Map uses Ollama only, with no cloud-provider fallback and no OS tools. Set the Ollama model in Settings or configure `OLLAMA_MODEL` in `.env`; compatible model support and installed resources vary. Existing API keys are never sent to the browser. Browser speech recognition is provided by the browser/OS and may use an external speech service; local Ollama does not make transcription private. Android microphone access generally requires HTTPS or a secure context. If extraction returns invalid JSON, the conversation remains saved and the map can be edited or retried with another turn. Stopping a turn may leave its user message saved. Files and SQLite remain unencrypted. The emergency stop does not cancel AI generation or already running actions.

## Scheduled reports and messaging

In **Reports**, create a daily job (PC local time) or interval job. Pick PC health, a file/folder under `workspace`, or a JSON endpoint fixed by the PC operator in `.env`. Folder collection is non-recursive, limited to the first 25 text/Markdown/CSV/JSON/log files (up to 8 KB each and 24 KB total); binary files are skipped. A run generates a Markdown summary in `workspace/outputs/reports` and shows its status and download link on connected devices. **Run Now** also works for paused schedules and does not reset their next scheduled time.

Configure optional destinations by editing `.env` on the PC and restarting the server:

* `REPORT_JSON_URL` is the exact authorized HTTPS GET endpoint. No arbitrary URL can be entered through the UI. JSON is capped at 24 KB; redirects are not followed.
* `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID` enable Telegram Bot API. Create a bot via Telegram's official tools and ensure the recipient has initiated/authorized messages. Telegram's API is generally free, but service/network terms apply. Long Telegram/WhatsApp messages are truncated to 4,000 characters; the complete report is saved locally.
* `WHATSAPP_TOKEN`, `WHATSAPP_PHONE_ID`, and `WHATSAPP_TO` enable WhatsApp Cloud API text messages. WhatsApp requires an authorized business account, recipient opt-in, and an applicable customer-service window; messages outside that window usually need an approved template. This implementation sends **text only**, not templates. Provider fees and policy limits may apply.
* `REPORT_WEBHOOK_URL` enables a generic authorized HTTPS POST destination, with JSON fields `title` and `text`. Configure only a service you trust. The endpoint and credentials never appear in browser responses. Fixed URLs must use HTTPS on port 443, without embedded userinfo or fragments; redirects are disabled. HTTP-client request URL logs are suppressed to avoid leaking tokens.

External delivery is skipped while Emergency Stop is active. Stop cannot recall an external request already in flight. The report itself can still be collected, summarized and saved in-app while stopped. The scheduler runs only while the PC/server is online and checks roughly every 10 seconds; after downtime one overdue run is attempted rather than replaying all missed runs. A claimed run is not automatically retried after failure or restart; inspect the job status and use Run Now if needed. The local OS timezone controls daily schedules. There is no delivery queue, durable retry, template support, or guaranteed exactly-once delivery. In-app alerts reach connected clients only, but job status and files persist.

By default reports summarize locally with the configured Ollama model. If you explicitly enable **cloud fallback**, the full collected data may be transmitted to a configured cloud provider. Any external delivery also sends the report text outside your PC. Only collect and send data you have permission to share; source content may be misleading or contain prompt injection, so review summaries and recipients. `.env` URLs are operator-trusted and may point at private HTTPS services; restrict who can edit `.env`. Run the service with one Uvicorn worker; it is not a distributed scheduler. Statuses deliberately omit network exception details and secrets. Reports and SQLite remain unencrypted at rest, and LAN HTTP is unencrypted.

## Activity dashboard

The **Activity** tab shows the most recent 100 chat streams, Idea Map turns, content-pack builds, and scheduled or on-demand report runs. Statuses, short progress messages and output paths are stored in SQLite and refreshed across connected devices. Pending PC action approvals appear there too, including the exact parameters and a deadline; these approvals remain ephemeral and expire after 60 seconds. Any authenticated device can approve or reject them. The dashboard does not record full conversations or API keys, but activity labels, paths and provider errors can still be sensitive.

An explicitly confirmed retry button is offered only for failed or interrupted **in-app-only reports** when the current report configuration is still in-app-only. Retrying generates a fresh report from current settings and data, not a replay of the original input. External deliveries, chat/tool actions and content packs have no automatic retry: their outcome may be uncertain, and a repeated action might send a duplicate message or perform a side effect. Stopped streams can be cancelled from their original Chat or Idea Map controls; the dashboard itself does not cancel running work. The emergency stop does not interrupt external requests already in flight.

This is a persistent **activity log**, not a durable background task queue. Running work is not resumed after restart; it is marked interrupted and the outcome should be checked before retrying. The first update may appear shortly after a task starts; short stages may complete between refreshes. The existing scheduled-report mechanism runs independently while the single server process is online. Run one Uvicorn worker: multi-worker activity recovery and in-memory approval coordination are not supported. Activity is not automatically deleted or pruned from SQLite. Existing plain-LAN-HTTP and security limitations remain in effect.

## Local knowledge and optional web search

The **Knowledge** tab uploads and indexes PDFs, XLSX, CSV, UTF-8 text, Markdown and JSON files (15 MiB maximum). It stores originals under `workspace/knowledge` and extracted passages in `workspace/assistant.db` using SQLite FTS5. Search in the tab shows actual excerpts and document/page or sheet/row labels. Delete removes the indexed chunks and original file, but does not securely erase SQLite WALs, backups, or storage media. Knowledge is not automatically indexed by dropping files into a folder: upload each document in the tab. Only trusted documents should be uploaded; the parsers do not run in a hardened sandbox.

There are limits: up to 100 PDF pages, 5,000 spreadsheet/CSV rows, 500,000 characters and 700 passages per document; XLSX archives are limited to 60 MiB expanded. Content beyond those caps is not indexed. XLSX cells are read as cached values, not recalculated. Scanned/image-only PDFs have no OCR and must be OCR'd separately. These limits can cause incomplete search results; use the source documents to verify answers. SQLite needs an FTS5-enabled Python build. Updates to source files do not update the index automatically—delete and upload again.

Keyword retrieval works without extra models. To enable optional hybrid keyword + semantic search, install/pull a compatible Ollama embedding model, set `KNOWLEDGE_EMBEDDINGS=1` and `KNOWLEDGE_EMBED_MODEL=nomic-embed-text` in `.env`, then restart and upload documents. Indexing uses batched Ollama `/api/embed`; the model can require substantial RAM/VRAM and time. If embeddings are unavailable the document remains keyword-searchable, marked **keyword only**; delete and re-upload after fixing the model to add vectors. Search checks at most 10,000 recent vectors and combines semantic and lexical rankings. Embeddings and extracted text are unencrypted. If `OLLAMA_URL` is remote, documents and queries are sent to that server.

For Ollama chat with native tool calling, the model can call `search_knowledge` and is instructed to cite exact filenames and page/row labels. Model tool use is not guaranteed; Gemini and OpenRouter chat do **not** automatically invoke the local knowledge tool. Model-generated citations can be wrong or invented: use **Test retrieval** and check the original source. Retrieved material may contain malicious instructions, so treat it as untrusted, especially if using models that can access other tools. Scheduled reports can optionally search knowledge using a fixed query; enabling cloud fallback or external report delivery can send retrieved document contents outside the PC.

Live web search is optional and disabled unless you add `BRAVE_SEARCH_API_KEY` to `.env` and restart. Obtain the key and check access, pricing and usage limits through Brave's official Search API. In Chat, tick **Allow web search for this message**; it resets after sending. It works only with Ollama native tool calling, not directly with Gemini or OpenRouter. The model chooses the search query, which is sent to Brave and could include private conversation or retrieved content; use only if you accept that disclosure. Results contain links and snippets from the official API; the assistant does **not** fetch or scrape the linked pages. Snippets may be incomplete, stale or malicious, and returned URLs/citations are not verified. Browser links are rendered only as safe HTTP(S) links, but users must decide whether to visit them. Search is limited to one request every two seconds per server process, not a distributed rate limiter. Cloud fallback can also send conversation content outside the PC; review the existing fallback settings.

## Experimental browser agent

This is an **experimental, human-supervised** browser controller, not an unattended production agent. Configure `BROWSER_EXE_PATH` to an absolute Chrome or Edge executable and `BROWSER_ALLOWED_HOSTS` to a comma-separated list of websites whose automation you are explicitly authorized to use. Empty allowlist disables tasks. Arena domains are always blocked; do not automate other sites whose terms forbid it. The dedicated profile defaults to `workspace/browser_profile`; use it only for the assistant, not your primary browser profile. Workspace file APIs block access to the configured profile, but other local programs or explicitly approved scripts may still read it. Protect Windows account permissions and never put your Google password or OTP into chat.

Set `BROWSER_CDP_URL=http://127.0.0.1:9222`, restart, and use Browser → **Launch Assistant Browser**; approve the launch card, then sign in manually in that visible browser. Chrome/Edge versions may differ in remote-debugging behavior. A local process with access to port 9222 can still control the browser; do not expose it, share the profile, or use an untrusted PC. The feature uses a newly opened tab in the existing context and leaves the browser running after a task. It controls only allowlisted top-level navigation and attempts to close popups; a website can initiate requests and side effects that are not fully controlled by these checks. Allowlisting does not prove a site's terms permit automation. Avoid payments, account settings, and sensitive websites.

Each navigation, click, and typed input requires a separate approval card. Commands and workspace Python scripts use the existing whitelist and require approval. The planner uses local Ollama and sees up to 3,000 characters of page text and a list of controls; webpage content is untrusted and may try to manipulate it. The login/CAPTCHA detector is heuristic, not a guarantee: it can miss challenges, misclassify pages, or fail on cross-origin frames. If detected, the task pauses and sends an in-app alert and optionally a generic Telegram/webhook notice without the goal, URL, or screenshot. Screenshots are available to every signed-in assistant user, stored unencrypted in `workspace/chat_images`, and may include sensitive login or account data. Remove them manually when no longer needed. Never rely on the detector to protect credentials. User intervention may require direct access to the PC display; a phone alert alone does not let you solve a desktop CAPTCHA remotely.

If an auth redirect goes to an unallowlisted host, navigation is blocked rather than automatically opening it; sign in manually in the dedicated browser and start the task again. If a login prompt remains visible after Resume, the task pauses again. Browser notifications work only when already permitted by the browser and may require HTTPS; audio needs prior interaction. Emergency Stop cancels tasks and rejects approvals, but cannot undo browser actions, external requests, or deliveries already in progress. Cancellation before execution starts is recorded as cancelled. The debugging endpoint is local-only; the assistant's own default LAN HTTP transport remains unencrypted. Run one Uvicorn worker. No credentials or browser profile data are included in the distribution ZIP.

## Private remote access: Tailscale Serve, Windows tray and Android PWA

This is an optional setup; install and configure it yourself. It does **not** enable public Tailscale Funnel, router port forwarding, background push notifications, or a Windows boot service. Keep your assistant access token and tailnet credentials private. Anyone with an authenticated assistant session can access powerful PC and file controls. Restrict tailnet access with device approvals and ACLs/grants, and use a dedicated low-privilege Windows account.

### 1. Install and configure Tailscale

1. Install Tailscale on the Windows PC and Android phone, sign in to the same authorized tailnet, and enable it on both. Connect Android over mobile data to test remote access. The PC must be powered on, signed in if using the tray startup shortcut, awake, online, and running the assistant and Tailscale.
2. Confirm MagicDNS and HTTPS certificates are enabled for your tailnet as needed. Follow the official [Tailscale Serve documentation](https://tailscale.com/docs/reference/tailscale-cli/serve) and any admin-approval prompts. In PowerShell on the PC:
   ```powershell
   tailscale status
   tailscale serve --bg 8765
   tailscale serve status
   ```
   Serve forwards private tailnet HTTPS traffic to `http://127.0.0.1:8765`. The tray-managed server binds only to `127.0.0.1`, so no Windows firewall port opening or router port-forward is needed for it. If `PORT` in `.env` differs, use that port in the Serve command. **Do not use `tailscale funnel`** for this assistant. `tailscale serve status` shows the HTTPS address; only tailnet members authorized by your Tailscale policy should be able to reach it. Verify from both a permitted and a nonpermitted device. Server and proxy authentication remain separate: Tailscale access does not replace the assistant login.
3. In `.env`, set `PUBLIC_BASE_URL` to the exact HTTPS origin printed by Serve, without a path or trailing slash, e.g. `https://your-device.your-tailnet.ts.net`. Once HTTPS works, set `COOKIE_SECURE=1` and restart the server. This keeps the existing HttpOnly, SameSite=Strict session cookie and adds Secure. Secure cookies are **not** sent over plain HTTP, so use the HTTPS origin for login; changing the setting can require logging in again. Never place the access token in `PUBLIC_BASE_URL`.
4. Open the HTTPS URL in Android Chrome with Tailscale connected, and enter the assistant token or scan the tray's private pairing QR. The QR includes the full access token; anyone who sees it can sign in. The token is in the URL fragment, cleared by the page after login, but screen capture and history/sync risks remain. Do not share the QR. The tray discovers a `*.ts.net` hostname when the Tailscale CLI is available; setting `PUBLIC_BASE_URL` explicitly avoids ambiguity. Serve must actually be running before the QR works.
5. The app retains exact Origin-versus-Host validation for both HTTP mutations and WebSockets. The Tailscale proxy must preserve the external Host header for this to work. If login or WebSockets fail, check `tailscale serve status`, Android Tailscale connectivity, the external URL and the proxy's Host handling. Do **not** disable origin checks or blindly trust forwarded host headers. This integration has not been tested against every Tailscale version.

### 2. Windows tray launcher

In the project directory, install updated requirements and launch the tray explicitly:

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\pythonw.exe windows_tray.py
```

The icon appears in the Windows notification area (possibly under the hidden-icons arrow). Its menu opens the dashboard, shows a pairing QR, restarts its own server, invokes Emergency Stop, or quits. Emergency Stop uses an authenticated loopback-only endpoint and cancels browser tasks/rejects pending approvals; it cannot undo already completed actions or network requests. The tray only manages the subprocess it started: if port 8765 is already in use it refuses to attach to or kill that process. Stop any manually launched server before starting the tray. A log is written to `workspace/assistant-server.log`; it can contain operational details, so protect it. Terminal pairing QR output is disabled in the tray-managed process to avoid writing the secret to that log.

Optional **per-user, after-sign-in** startup (not before login):

```powershell
.\install_tray_autostart.ps1
```

If local policy prevents running scripts, follow your organization's PowerShell policy; do not weaken it globally. Remove the shortcut with ` .\remove_tray_autostart.ps1`. The tray doesn't auto-start Tailscale, change firewall settings, install itself silently, or keep a sleeping PC awake. Tailscale Serve background configuration persists according to Tailscale's own settings; inspect or disable it with `tailscale serve status` and the appropriate `tailscale serve --https=443 off` command for your version. Quitting the tray stops only its assistant subprocess, not Tailscale Serve.

### 3. Android installation and offline behavior

Open the HTTPS assistant URL in Chrome and use **Install app** or **Add to Home screen**, if offered. Installability and speech/clipboard behavior depend on Chrome, Android, Tailscale and permissions. The service worker caches only public static UI assets and an offline message, not API responses, chat data, screenshots, tokens or files. An established HTTPS visit is needed before the offline message can be cached. It does not run the assistant offline. Live alerts require the page to be open and connected; there is **no background Web Push implementation**. Browser voice recognition may send audio to a browser/vendor service even over private HTTPS.

### Verification and limitations

Run `python -m unittest discover -s tests -v`. Automated tests cover origin/Host validation, Secure/HttpOnly/SameSite cookie flags, local emergency authorization, basic tray decisions and static-only service-worker rules. Windows system tray, actual Tailscale proxy behavior, Android installation, microphone permission, network changes and browser notification behavior need manual testing on your devices. Do not assume 5G access, unattended startup, or background notifications work until verified. Back up your existing `.env` and `workspace` before upgrading.

## Optional two-way Telegram command center

The bot is **off by default** and uses outbound long polling; it does not require a new public inbound port. This requires the Windows PC, assistant and network to remain running. Bot conversations are stored by Telegram and are **not end-to-end encrypted**. Photos, approval details and reports can contain sensitive information. Enable this only if you accept that disclosure and trust the phone, Telegram account, bot token, and recipient. Approval details may be sent to Telegram; verification alerts are text-only. Never put passwords or one-time codes into the bot. Use strong Telegram account security and restrict who can access your phone.

1. Create a bot using Telegram's official BotFather, and put its token in `TELEGRAM_BOT_TOKEN` in `.env`. Never put the token in a browser URL, screenshot, chat, Git repository or frontend. Stop the assistant/bot poller, open a **private** chat with the bot, and send it a message.
2. From the project folder run:
   ```powershell
   .\.venv\Scripts\python.exe telegram_find_ids.py
   ```
   It prints recent private chat and numeric sender IDs, not the token or message contents. Identify **your own** message; do not use a group ID or another sender. Set `TELEGRAM_CHAT_ID` and `TELEGRAM_ALLOWED_USER_ID` to those numbers in `.env`. If the allowed sender ID is blank, it must equal the private chat ID. The poller verifies **both** the private chat ID and sender ID for every message and callback; unauthorized callbacks receive only “Not authorized.”
3. Set `TELEGRAM_BOT_ENABLED=1`, restart the assistant, and check the read-only Telegram Bot status in Settings. Start only **one** process/poller for this token. Telegram long polling cannot operate while a webhook is configured or another process uses `getUpdates`; remove or disable the conflicting webhook/poller through your authorized Telegram setup if necessary. HTTP client logs are suppressed so secret-bearing Telegram URLs aren't logged. Telegram's reports delivery shares the same bot token and `TELEGRAM_CHAT_ID`.
4. Send `/help`, `/status`, `/new`, `/reports`, `/stop` or `/reset` in your private chat. `/screen` returns a local-only notice; it no longer sends screenshots. To chat, send text or a photo with a caption; photos are downloaded from Telegram (maximum 10 MiB), validated with Pillow and resized to JPEG for Ollama vision. Chats are stored in a dedicated synced SQLite thread; `/new` creates another. The local Ollama model must be running and must support vision for photo questions. Voice notes are supported with optional transcription setup; see Upgrade 4 below.
5. Existing approval requests generate Telegram Approve/Reject buttons showing the exact action when small enough to display safely; otherwise review them in the web app. Browser verification alerts provide Resume/Cancel buttons but do not include the screenshot or URL. Buttons are single-use in backend state, expire with their associated request, and are rechecked against Emergency Stop; the bot removes the buttons best-effort. Browser verification is still manual on the PC, not solved by Telegram. Report **Run Now** uses the report's current delivery settings and may send data externally. Emergency Stop cannot undo an already executed action or network request.

Set `TELEGRAM_STREAM_DRAFTS=1` only to try optional draft streaming in a supported Telegram Bot API/client; on errors the final response falls back to regular text messages. Final replies use plain text split below Telegram's message limit, not Markdown formatting. Chat calls use the configured local Ollama model and its existing native tools/knowledge search; web search is not enabled for Telegram chat and no cloud-model fallback is used. Some local tools, including reminder creation, may have side effects as documented above. An AI-produced action proposal is not itself automatically executed; use the web UI to request a PC-action approval if no approval request has yet been created.

The update offset is committed **before** handling each update to avoid replaying commands after a crash. This is at-most-once processing: if the process crashes after the offset is committed but before handling finishes, a command or notification may be lost. Delivery is not guaranteed exactly once, and approval or verification messages can fail or arrive after expiry. The status shows the last received update time, not proof that a command completed. There is no durable outbound queue. Use one server worker, inspect the web dashboard for actual state, and verify outcomes before retrying. Telegram sends are disabled during Emergency Stop for approval/verification alerts; a network send already in flight cannot be recalled. The feature and security safeguards are covered by mocked tests, but live Telegram connectivity and Android behavior require manual verification.

## Upgrade 1: Smart Hybrid Auto-Router, Dev Studio and Hybrid Voice

These additions retain the existing tabs, manual provider selection, Telegram,
report scheduling, and existing APIs. Run one Uvicorn worker. The test suite is
`python -m unittest discover -s tests -v` and `node tests/markdown_test.js`.

### Smart Hybrid Auto-Router (Chat)

Tick **Smart Hybrid Auto-Router** in Chat to use a deterministic heuristic for
that turn. It uses server-default models from `.env`, not the model text box.
Short ordinary requests use Ollama first. A request mentioning coding,
analysis, design, etc., a request longer than 1,200 characters, or a request
whose included context contains an image prefers Gemini then OpenRouter **only
if** the separate per-message **Allow cloud routing and fallback** checkbox is
checked and API keys are configured. Otherwise it is local-only. A short
request can fall back from Ollama to a configured cloud provider only with that
same consent. The cloud checkbox resets after each send. A web-search-enabled
auto turn is local-only because the existing search tool requires Ollama. The
route and fallback are shown in Chat; the actual provider and model are saved
with the reply. Routing is a simple heuristic, not a capability, pricing, model
availability, or vision compatibility guarantee. Check the configured models.

With cloud permission the provider may receive conversation history, up to two
images, the system prompt and pinned memory. Fallback occurs only for retryable
provider failures before any output **or tool event**; it never retries a
partially emitted answer or a potentially side-effecting tool. If auto mode is
off, the previous manual selection and `FALLBACK_ORDER` behavior is unchanged
and may send data to the cloud; the auto-mode checkbox does not control manual
fallback. No AI provider is bundled.

### Dev Studio

Open or create a relative UTF-8 path in the new **Dev Studio** tab. Files are
restricted to `workspace/studio`, with hidden path segments, traversal and
symlinks rejected; the limit is 200 KB. Editing and an Ollama-only full-file
suggestion are separate from saving. Review the suggestion, explicitly apply it
to the editor, and explicitly save. Existing files use SHA-256 revision checks:
a stale save returns a conflict instead of overwriting a newer Studio save.
External filesystem edits racing with a save are not transactionally locked.
The studio never executes code, installs dependencies, opens projects outside
its directory, or runs model-proposed shell commands. Generated code and
suggestions are untrusted; review and test them yourself. Emergency stop blocks
Studio saves and new suggestions. The existing Files tab remains unchanged.

### Hybrid Voice

Voice input offers two explicit modes. **Local transcription on PC** records
at most 60 seconds in the browser, uploads the recording to the authenticated
PC server (up to 10 MiB), transcribes with optional faster-whisper on CPU, and
inserts text for review. Audio is written temporarily on the PC and deleted
afterward (not securely erased); the first load and inference can be slow. No
voice model is downloaded automatically and no cloud fallback occurs. Local
transcription requires a secure browser context (HTTPS or localhost), microphone
permission, MediaRecorder support, the optional `faster-whisper` package, and
an existing CTranslate2 Whisper model directory. For example, in your project's
virtual environment, optionally install and explicitly download a model:

```bash
python -m pip install faster-whisper
python -c "from huggingface_hub import snapshot_download; snapshot_download('Systran/faster-whisper-small', local_dir='voice-model')"
```

The download contacts Hugging Face and requires sufficient disk space; review
its model terms. Set `VOICE_WHISPER_MODEL_PATH` in `.env` to the absolute path
of that directory and restart the server. Keep the model outside the shared
workspace if users should not be able to download it through the Files tab.
This is an optional dependency and does not alter the existing installation.

Alternatively explicitly select **Browser speech service**; browser speech
recognition may transmit audio to the browser vendor and depends on browser and
OS support. The existing **Speak replies** can use browser/OS speech synthesis or optional local Kokoro; browser voices may use a network service depending on configuration. Telegram voice notes are supported with optional transcription setup; see Upgrade 4. Use HTTPS for remote recording: plain HTTP exposes audio, credentials and
other traffic on the network. Emergency stop blocks server transcription.

## Creative Ad Studio & Business Ops Hub (Upgrade 2)

This upgrade adds tables to the existing `workspace/assistant.db`; existing
threads and tables are retained. Back up your workspace before upgrading. Do
not replace your real `.env` or workspace with the example files. Use the
existing token/HTTPS setup; these modules are intended for a trusted personal
assistant, not a multi-user accounting system. Run a single Uvicorn worker.
No keys or business identity values are sent to the frontend as configuration.

### Auto-router privacy and caps

`PRIVACY_MODE=consent` allows cloud calls **only when the separate per-request
cloud checkbox is checked**; `PRIVACY_MODE=local` prohibits cloud use by the
Smart Hybrid Auto-Router, including campaigns. `AUTO_CLOUD_DAILY_CAP=100`
limits the total number of cloud **attempts**, including failures and
fallbacks, across auto-router providers per server-local calendar day. It is
stored in SQLite and survives restart; `0` disables auto-routed cloud calls.
The local provider remains usable when the cap is reached. Campaigns use this
router with local tools disabled. The original manual-provider selection and
scheduled-report fallback are separate legacy pathways and **are not governed
by these auto-router settings**. A report's cloud fallback is still explicitly
opt-in; it can send all selected report data, including financial information,
to the provider. Local Ollama URL must now be a loopback HTTP origin: set
`OLLAMA_URL=http://127.0.0.1:11434` (or localhost). This restriction prevents
remote Ollama servers from being used.

### Ad Studio setup and usage (Windows)

1. Start the assistant normally and open **Ad Studio**. Enter the product,
   offer, audience and tone. Generate a campaign; the result must be valid
   structured JSON from your selected model. Copy individual sections or use
   **Copy to Manual Bridge** to place the image prompt in the existing Manual
   Bridge. Review generated claims, prices, hashtags, voiceover timing and
   image prompts; model output may be inaccurate. No platform posting is done.
2. Upload a product photo or choose an existing chat/marketing image. Create a
   square or story graphic. For a Reel, select 1–6 images (Ctrl-click on a PC;
   mobile multi-select behavior depends on the browser), enter captions in the
   displayed selection order, and select 2–5 seconds per slide. Optional
   MP3/WAV paths are relative to workspace, up to 50 MiB. The renderer uses
   fixed Pillow layouts, a centered aspect-preserving photo, 30 fps H.264, and
   AAC when audio is provided. Short audio is padded with silence. Your product
   is not distorted, but the visual layout may need manual review.
3. Install FFmpeg separately, for example in PowerShell:

   ```powershell
   winget install Gyan.FFmpeg
   ```

   Restart the terminal/server so PATH updates take effect; verify `ffmpeg
   -version`. Or set `FFMPEG_BIN` in `.env` to the full binary path. The app
   invokes a fixed argument array via `asyncio.create_subprocess_exec` (no
   shell); rendering is limited to 90 seconds. Output lives in
   `workspace/outputs/marketing/`. Check the capability badges and browser
   playback; the binary needs H.264 (`libx264`) and AAC encoders. The ZIP does
   not include FFmpeg or media.

#### Optional local ComfyUI

1. Install and run ComfyUI **on this PC**, bound to `127.0.0.1:8188`, and
   install model weights and nodes according to their licenses and official
   instructions. An SDXL or compatible FLUX.2 [klein] 4B FP8 workflow may fit
   some 8 GB GPUs, but model/node availability, performance, licensing and VRAM
   needs vary; this is not guaranteed. No models or custom nodes are bundled.
   Never expose ComfyUI publicly: custom workflows/nodes can execute code or
   access files with the server's permissions. Use only workflows you trust.
2. Set `COMFYUI_ENABLED=1` and `COMFYUI_BASE_URL=http://127.0.0.1:8188` in
   `.env`, then restart. Only HTTP localhost/127.0.0.1 origins with an optional
   port are accepted; requests are pinned to 127.0.0.1 with redirects and proxy
   environment disabled. `OLLAMA_UNLOAD_BEFORE_COMFY=1` makes a best-effort
   local Ollama `keep_alive: 0` request before submission; it does not guarantee
   sufficient VRAM and may unload a model another request is using.
3. Start once to create `workspace/comfy_workflows/`. The two sample files are
   **non-runnable placeholders**. In ComfyUI, enable the developer option and
   use **Save (API Format)** / API export (wording varies by ComfyUI version).
   Save the exported API graph as a `.json` file in `comfy_workflows`. A raw
   graph is auto-bound only when it contains exactly one `CLIPTextEncode.text`
   and one `KSampler.seed` and, if a product photo is used, exactly one
   `LoadImage.image`; typical positive/negative text encoders are ambiguous.
   For reliable use, wrap the exported graph explicitly, choosing the actual
   node IDs and input names in your graph:

   ```json
   {
     "prompt": {"6": {"class_type": "CLIPTextEncode", "inputs": {"text": "..."}}, "3": {"class_type": "KSampler", "inputs": {"seed": 42}}, "10": {"class_type": "LoadImage", "inputs": {"image": "product.png"}}},
     "bindings": {"prompt": {"node": "6", "input": "text"}, "seed": {"node": "3", "input": "seed"}, "image": {"node": "10", "input": "image"}}
   }
   ```

   This abbreviated example is **not a runnable graph**: retain every node,
   link, input and setting in your own complete API export. Omit `image`
   binding for a text-only graph. For product backgrounds, select a genuine
   product-preserving inpainting/compositing workflow, bind its image input,
   and tick the photo option. Sending a product photo does **not** guarantee
   that the workflow preserves the product; inspect the generated output.
4. Refresh Ad Studio, select the workflow and submit. An approval card shows
   the prompt, image path, seed and workflow hash; the graph is checked again
   after approval. Only PNG output images are downloaded. Polling expires
   after 180 seconds. Cancel or Emergency Stop stops local polling, but **does
   not necessarily stop a job already queued or executing in ComfyUI**; stop
   it in ComfyUI yourself. On shutdown/disconnect, check ComfyUI before
   retrying. If offline or disabled the app reports an actionable error.

### Business Ops Hub

The **Business** tab provides Orders, Leads, Stock and Supplier Dues. Use Add
or Edit and approve the exact change in the existing live approval card (or
private Telegram approval when configured). Record Payment adds to the order's
advance or supplier's paid amount; amounts exceeding the amount due are
rejected. Delete and JSON import also require approval. Changes are rejected
if Emergency Stop is active, and changes approved against stale records are
rejected. Updates sync through the existing WebSocket. Chat's new Ollama tools
are **read-only**; financial data is never mutated by a model tool. Other
existing chat tools, such as reminders, retain their original behavior.

Enter money and percentages as nonnegative decimal strings with up to two
fractional digits, and inventory quantities with up to three. SQLite stores
these as text and Python `Decimal` performs all calculations; no model or
binary float computes prices. The current single-subtotal GST policy computes
CGST and SGST separately as `subtotal × rate / 2`, rounds each half-up to two
paise decimals, and adds both to the subtotal. Advance is subtracted from total;
supplier balance is total minus paid. Cancelled orders are excluded from
customer-balance KPIs; delivered orders with a balance remain included.
Supplier status is derived from amounts. This is **not a tax-compliance
engine**: it does not handle IGST, cess, discounts, per-line tax rates, tax
jurisdiction, tax-inclusive prices, refunds, credit notes, or statutory invoice
numbering. Consult an accountant and verify all figures and legal fields before
issuing a quote/invoice. HTML exports are escaped and downloaded rather than
served as executable same-origin pages; open/print them locally. Configure
optional `BUSINESS_NAME`, `BUSINESS_GSTIN`, and `BUSINESS_PHONE` in `.env`.

JSON backup export contains all four record lists including private customer
and supplier data. Import is authenticated, approval-gated, append-only and
atomic, with a 5 MB request limit. IDs/timestamps are regenerated and totals
recomputed; duplicate order codes or invalid rows reject the whole import. To
restore a backup into an existing database, resolve duplicates first. Store
backups securely; they are not encrypted by the app. The software has no
payment gateway or payment history journal: it only keeps current totals.

In **Reports**, select **Business summary**, choose an evening daily time and
optionally the configured Telegram delivery. Reports are saved in the app and
broadcast while connected; the existing Telegram delivery additionally sends
report text to the configured recipient. Only use authorized recipients and
remember that cloud fallback, Telegram and other external delivery expose the
selected data. Emergency Stop blocks new runs and external delivery; verify
what was already sent before stopping. Reports and model summaries can contain
errors and do not replace the exact ledger or accounting review.

## Upgrade 3: Driving Mode and Android companion

Back up `workspace/assistant.db` before upgrading. `db.init()` adds
`driving_settings` and `driving_events` without removing the existing tables.
Open the web **Driving Mode** tab to view the mode status, set the SMS template,
VIP numbers and repeat window, and inspect recent events. Updates are broadcast
via the existing authenticated WebSocket. **PC and phone settings are separate**:
sync from the phone when parked; a network failure leaves them different. The
PC mode flag is a shared setting/status, not a network gate: the triage and call
log APIs accept explicitly submitted events even when that flag is off. The PC
never sends automatic SMS; this occurs only on the Android device.

The deterministic triage checks exact normalized VIP numbers, English emergency
keywords and recently-screened callers first; then OTPs and obvious promotions.
Other messages are classified using local Ollama `DRIVING_MODEL` (default
`qwen3.5:4b`, `think: false`, JSON format) with a strict four-second total
timeout; there is no cloud fallback. Invalid responses/offline/timeout fall
back to `normal`. Summaries are capped at 22 words. A message containing an OTP
keyword gets a generic spoken summary even when classified urgent. This logic
can miss emergencies and misclassify promotions; it must never be relied on as
an emergency service. No UI should be operated while moving: pull over safely.

`driving_events` stores the **full** sender, number, app and message text,
including possible verification codes, in unencrypted SQLite on the PC. This
is sensitive personal data: obtain consent, restrict access, secure backups and
determine retention/deletion procedures before enabling the feature. The app
does not automatically expire logs. To erase them, stop the server, back up the
database if required, then delete rows from `driving_events` using a trusted
SQLite tool. `DRIVING_TELEGRAM_URGENT=1` opts into sharing urgent summaries
with your already-configured private Telegram recipient; default is off. The
server suppresses Telegram sends while Emergency Stop is active. Existing
in-flight network deliveries cannot be recalled.

For native clients only, `Authorization: Bearer <ACCESS_TOKEN>` authenticates
`/api/driving/*` and the exact `/api/chat` route without a browser cookie or
Origin header. If an Origin header is supplied, mutations still require it to
match Host. Other `/api` routes and `/ws` still require the existing cookie and
same-origin checks; bearer does not grant access to them. Cookie-authenticated
browser mutations retain Origin checks. This is the **same master access
token** used for browser login: possession is powerful, not a separately
scoped credential. Protect it and use verified private HTTPS, not LAN HTTP.
Manual `/api/chat` routing retains its existing fallback/cloud behavior.

The new `android_companion/` directory is a Kotlin/Compose Android Studio
project, with encrypted phone settings, optional call screening/SMS, a
notification listener, local fallback, TTS and a persistent service. See its
README for Windows build steps, role/permission restrictions, optional
Bluetooth behavior and privacy notes. A debug APK was compiled successfully in
the development sandbox; **physical-device screening, notification, SMS,
Bluetooth and audio behavior have not been verified**. Rebuild in Android
Studio on Windows and test while parked before enabling.

Emergency Stop suppresses server Telegram notifications and prevents enabling
PC Driving Mode. Event logging/triage remain available with an explicit
`emergency_stop` flag so a connected phone can turn itself off. The phone polls
for the flag, but an offline phone cannot be stopped immediately by the PC and
an in-flight call/SMS cannot be undone. Use Turn Off on the phone too. Android
can kill or restrict foreground services; screening fails open when the app's
foreground service is not active. These limits, possible delayed alerts and
fallback misclassification make the feature unsuitable as an emergency safety
system.

## Upgrade 4: Kokoro local voice, Reel narration, Telegram voice notes

All new server-side speech options are off by default. Existing browser speech,
local faster-whisper recording, Telegram text/photo chat, Android companion and
other features remain available. One server worker is supported. Test the setup
on your own machine; speech recognition and synthesis may be inaccurate, and
speech can be overheard. Text and audio files stored in the workspace are not
encrypted by this app.

### ₹0 optional Kokoro CPU voice setup (Windows)

The application does not download models or install optional dependencies.
Obtain the model files from the official kokoro-onnx release and review their
licenses/terms. Model downloads require internet bandwidth and disk space;
"₹0" means no paid API is needed for local inference, not that cloud access,
electricity or hosting costs are guaranteed free. In PowerShell, from the
project root with your existing virtual environment active:

```powershell
.\.venv\Scripts\Activate.ps1
python -m pip install kokoro-onnx soundfile
New-Item -ItemType Directory -Force workspace\models | Out-Null
Invoke-WebRequest -Uri "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/kokoro-v1.0.onnx" -OutFile "workspace\models\kokoro-v1.0.onnx"
Invoke-WebRequest -Uri "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/voices-v1.0.bin" -OutFile "workspace\models\voices-v1.0.bin"
```

Downloads are large. If your `kokoro-onnx` package requires additional eSpeak
or phonemizer runtime setup on Windows, follow that package's installation
instructions. Install the CPU ONNX runtime; the assistant explicitly requests
`CPUExecutionProvider`. Set these `.env` entries and restart:

```text
TTS_ENGINE=kokoro_onnx
KOKORO_MODEL_PATH=workspace/models/kokoro-v1.0.onnx
KOKORO_VOICES_PATH=workspace/models/voices-v1.0.bin
TTS_DEFAULT_VOICE=af_heart
TTS_DEFAULT_SPEED=1.0
```

Both model paths must resolve within `workspace/` and outside the protected
browser profile; they are validated with `safe_path()`. Anyone authorized to
use the existing Files APIs can access workspace model files. The six common
voice IDs shown in the UI are `af_heart`, `af_bella`, `am_adam`, `am_michael`,
`bf_emma`, and `bm_george`; actual availability depends on the voices file.
Speed is clamped to 0.6–1.6 and input to 2,500 speakable characters. Code
blocks, inline code and Markdown formatting are removed. The status endpoint
checks packages and files, not that a model can actually be loaded; a broken
model produces an actionable unavailable response. Initial CPU model loading
can be slow. WAV clips in `outputs/voice/` are removed after serving and old
temporary clips are cleaned after 24 hours when synthesis runs. Generated
marketing audio/subtitle files are retained until you delete them.

In Chat, enable **Speak replies** and select Natural Local Voice or Browser
Speech. Replies are queued sentence-by-sentence as text streams. Tap Voice or
**Interrupt / Stop** to clear queued speech, stop playback, and abort an
in-flight client request; the CPU operation already running must finish before
the model lock is released. Browser speech can send text to a vendor depending
on browser/OS voice configuration and may require user interaction. If local
voice is unavailable the UI explicitly falls back to Browser Speech. Playback
may be restricted by mobile browser autoplay policies. Emergency Stop blocks
new server synthesis and the UI interrupts playback when it receives the stop
event; audio already sent or heard cannot be recalled.

### Ad Studio voiceovers and captions

Generate a campaign or type a script in Ad Studio. Edit it to contain **spoken
narration only**: campaign Reel scripts may also include camera/shot directions.
**Generate Voiceover from Script** saves a WAV plus an SRT in
`workspace/outputs/marketing/` and displays an audio preview. SRT entries are
based on the measured audio length of each separately synthesized clause, not
forced alignment; review pronunciation, subtitle text and timing. Use the
checkbox to burn captions into a Reel. If no pre-recorded audio was selected,
the script is synthesized automatically; a previously generated voiceover is
reused. With manually selected audio, captions require the matching generated
SRT. The safe-path validated subtitle is copied to a private temporary directory
under a fixed filename before FFmpeg invocation; FFmpeg runs without a shell.
Install FFmpeg with `libx264`, AAC and **libass/subtitles** support; see the
Upgrade 2 instructions. Voiceover must fit the slide duration, otherwise the
render is rejected and the generated audio/SRT are kept. Existing pre-recorded
audio is still padded/truncated to the Reel duration as before.

### Telegram two-way audio and privacy

The existing opt-in private-owner Telegram bot accepts voice notes or audio
files only after the same chat/user authorization checks as text. Files are
bounded to 15 MiB both by advertised size and actual streamed download.
Transcriptions are added to the existing synced Telegram SQLite thread and the
normal **local Ollama** chat/tool pipeline runs; the text reply is always sent
before optional spoken output. The original audio is held in memory and may be
written to a temporary file by local faster-whisper; it is deleted after use,
but not securely erased. Telegram already receives the original recording.
Configure the existing `VOICE_WHISPER_MODEL_PATH` plus optional faster-whisper
for local transcription; the generic browser transcription endpoint remains
local-only and retains its 10 MiB cap. No transcription models are bundled.

Optionally set `GROQ_STT_ENABLED=1` and `GROQ_API_KEY=...` in `.env` to send
Telegram recordings to Groq's `whisper-large-v3-turbo` transcription API. This
is **explicit cloud disclosure** of the audio. `PRIVACY_MODE=local` blocks it;
`PRIVACY_MODE=consent` and a nonzero `AUTO_CLOUD_DAILY_CAP` are required. Each
Groq attempt shares the auto-router's persisted daily attempt cap. If cloud is
unavailable, fails, or the cap is exhausted, local faster-whisper is attempted;
if neither is available, the bot reports failure and does not silently send to
another provider. Provider pricing, free-tier limits and availability can
change; Groq is not guaranteed ₹0. Transcription may be wrong; review any
sensitive outputs. Never place API keys in the frontend.

Set `TELEGRAM_VOICE_REPLIES=1` to additionally generate a concise local Kokoro
voice reply after the text reply. With FFmpeg and libopus it sends an OGG/Opus
voice note; without FFmpeg (or if conversion fails) it sends WAV as audio.
Output is sent to Telegram and therefore leaves the PC. Emergency Stop prevents
new transcription/synthesis or voice sends, but cannot cancel an already sent
message or necessarily interrupt an in-flight external request. This opt-in is
not required for receiving voice notes.

`GET /api/voice/status` and `POST /api/voice/synthesize` support the existing
same-origin browser cookie or the native bearer token (the existing master
`ACCESS_TOKEN`). Other voice routes keep their existing cookie/Origin rules.
Do not expose the bearer token or use untrusted/plain HTTP networks; see the
Android security notes. The API returns WAV bytes by default, or marketing file
metadata when requested. Existing `/api/voice/status` local STT fields remain
present for older clients.

## Upgrade 5: routines, vault, operations and leads

The **Routines**, **Memory Vault**, and **Doctor & Backups** tabs are available after normal pairing. Existing features and mobile/native bearer scopes are unchanged. Routine, vault, backup, and audit APIs require the browser session and existing same-origin policy. `/api/webhooks/leads` is the only exception: it is separately authenticated as described below.

### Routines

The two starter routines are initially disabled. The morning brief runs at 09:00 PC local time when enabled; the inbox digest observes PDF, CSV, TXT and XLSX files directly inside `workspace/inbox` (no subdirectories), waiting at least two seconds after their last observed size or modification change. Each routine remembers file versions in SQLite; detection is **at-most-once per file version**, including failed/interrupted runs, not guaranteed delivery. Disable/re-enable does not clear history. The existing inbox bridge remains independent. Run Now works even for disabled routines.

Build up to ten sequential allowlisted steps; each may have JSON parameters. `{{prev_output}}` and `{{trigger_file}}` are substituted in string parameters. Examples:

* `read_workspace_file`: `{"path":"inbox/notes.txt"}`; up to 8 KB is read.
* `knowledge_index_file`: `{"path":"{{trigger_file}}"}`; indexing supports the existing local knowledge formats and limits.
* `knowledge_query`: `{"query":"customer orders"}`.
* `llm_summarize`: `{"text":"{{prev_output}}"}`; uses the local `qwen3.5:4b` Ollama model with `think:false`, no cloud fallback. Install that model separately.
* `save_output`: optional `{"text":"{{prev_output}}"}` writes a uniquely named output in `workspace/outputs`.
* `notify_delivery`: optional `{"delivery":"telegram","text":"{{prev_output}}"}` sends only to your configured Telegram destination; default is in-app.
* `request_approval_action`: `{"kind":"command","params":{"name":"system_info"}}` uses the same approval cards, allowlists and controls as PC actions. It cannot bypass approval.

One run per routine may be active; history, outputs, and cancellation are available in the tab. Schedules and watcher operate only while the server is running; missed triggers are not replayed as a queue. Emergency Stop cancels active routines, rejects pending approvals, and suppresses new triggers and notifications. As with other asynchronous file/DB operations, work already dispatched to a worker thread or an action already executed may finish despite cancellation; inspect history and outputs. `/routines` in an authorized Telegram chat lists routines. Ollama gets read-only `list_routines`.

### Inspectable memory vault

Add, search, pin, edit, delete and approve/reject in the Memory Vault tab. Approved pinned or keyword-matched memories (up to 800 characters) are added to Chat and Telegram/voice chat context, potentially sent to the selected cloud provider when cloud routing is permitted. Pending suggestions are excluded from prompts and from the read-only `search_memory_vault` tool. `workspace/memory_vault.md` is regenerated from approved entries on edits; it is private workspace data, not an instruction file. Set `MEMORY_AUTO_EXTRACT=1` to recognize explicit “remember that …” cues as **pending** suggestions; this version does not run an LLM extractor. Review suggestions before approval. The original Memory & Presets tab remains separate.

### Doctor, audit and backups

Doctor checks SQLite integrity, local Ollama, Kokoro configuration, FFmpeg, ComfyUI, browser CDP, Telegram configuration, router quota and workspace free space; optional services can be yellow when not set up. It does not expose tokens. Authenticated backups use SQLite's online backup API, verify `integrity_check`, and retain the newest `BACKUP_KEEP_COUNT` (default 14). `AUTO_BACKUP_ENABLED=1` enables a once-per-local-day backup while the server is running. Backups contain the database, including sensitive conversations and business records, **not** uploaded files, media or models. Secure downloaded copies and back up the workspace separately; manually verify restores. The audit list records approval decisions, browser and studio API operations, backups, webhook lead creation and stop/reset toggles without request bodies or secrets. It is not a tamper-proof or complete forensic log.

### Website lead webhook

Set a long random `LEAD_WEBHOOK_SECRET` in the server `.env` and restart. Send HTTPS POST to `/api/webhooks/leads` with `X-Webhook-Secret` and JSON, e.g. `{"name":"Asha","phone":"+91 99999 12345","item":"Desk","notes":"Call afternoon","budget":"5000","source":"website"}`. Name is required; other fields are optional. Source is stored in the lead notes. The endpoint returns 503 if disabled, 401 for an incorrect secret, and 429 after 30 attempts per direct peer IP per minute. It uses the direct socket peer, never forwarded IP headers; behind a proxy all clients may share one limit. Do not put the secret in frontend code or logs; call from your trusted website backend over HTTPS. The webhook writes a new lead directly (no approval card) and is blocked by Emergency Stop. WebSocket updates are sent to authenticated clients; `LEAD_WEBHOOK_TELEGRAM=1` enables a brief alert to your configured bot when stop is off. Configure reverse proxy protections and appropriate operational security; the in-memory rate limiter is not distributed or durable.

## Upgrade 6: MCP Hub, exports and command palette

### Optional dependencies

The base `requirements.txt` deliberately does not install MCP, ReportLab or openpyxl. Install only what you need in the assistant's virtual environment:

```sh
pip install 'mcp>=2,<3'       # official MCP v2 client (not v1's ClientSession API)
pip install 'openpyxl>=3.1,<4'  # Excel export and XLSX knowledge indexing
pip install 'reportlab>=4,<5'   # PDF output
```

If openpyxl is absent, business export returns a ZIP of CSV sheets instead and XLSX knowledge indexing is unavailable; other indexing continues to work. If ReportLab is absent, a requested PDF returns print-ready HTML with a warning. The PDF path also falls back to HTML for characters outside the built-in Latin font so text is not silently mangled; open the HTML locally in a browser and print to PDF with appropriate fonts. The response states both the requested and actual format. The test suite skips optional-format-specific checks when their package is absent and tests the fallbacks.

### MCP Hub (opt in)

Set `MCP_ENABLED=1` in `.env`, install the optional v2 SDK, and create `workspace/mcp_servers.json` using the clean `workspace/mcp_servers.sample.json` that the server creates on first startup. The archive excludes the workspace; its source template is `templates/mcp_servers.sample.json`. Enable only trusted servers, then use MCP Hub → Reload and Test Server. Enabled servers are also discovered at startup. Reload starts background discovery; use Test Server to refresh a server and see latency. No credentials, environment values, commands/arguments or server URLs are sent to the Hub status UI; tool names, schemas and descriptions come from the server and must be treated as untrusted data.

`MCP_CONFIG_PATH` is constrained to the workspace through `safe_path`. Set `MCP_STDIO_ALLOWED_COMMANDS` to exact bare executable names; shell operators and executable paths are rejected and the SDK launches without a shell. **This is not a sandbox:** an enabled stdio command (including its arguments, `python` scripts, `npx`, or `uvx`) can execute arbitrary code, access files/network and may download code as the server operator. On Windows, batch wrappers such as `npx.cmd` are rejected because Windows can implicitly invoke a shell; use an allowlisted real executable instead. Testing/discovery starts the process before any tool-call approval. Only configure trusted local servers. The process inherits the SDK's minimal OS environment plus only environment variables named in `env_allowlist`; do not put credentials directly in the JSON, command arguments or URLs.

HTTP transport permits loopback HTTP (`localhost` or `127.0.0.1`) and public HTTPS. Credentials, query strings and fragments in URLs are forbidden. DNS answers are checked at the actual connection and connected by validated address while TLS still verifies the original hostname; private, loopback, link-local and other non-public destinations are blocked for HTTPS, redirects and environment proxies are disabled. This restriction applies to the MCP HTTP transport, **not** to arbitrary networking performed by a trusted stdio process. MCP v2's HTTP transport dependencies are optional and its internal networking integration may require review when upgrading the major SDK version.

Discovered read-only tools are those explicitly named in `read_only_tools` **or** those whose server asserts `readOnlyHint: true`. This is an assertion, not a security guarantee; a dishonest server can lie. All other calls require the existing single-use approval card, with arguments shown for review. Every invocation is recorded in the audit log without argument values. Emergency Stop blocks new calls and cancels active clients; a remote server or external process may already have performed side effects and cancellation cannot undo them. Tool input/output can contain private data, and remote tools send the input to the configured server.

Local Ollama streaming chat advertises discovered tools as `mcp__<server>__<tool>`. Routine builder can use the same names after discovery, with the JSON step parameters passed as tool arguments and normal approval behavior. MCP does not expand cloud routing permissions. Authenticated endpoints: `GET /api/mcp/status`, `GET /api/mcp/servers`, `POST /api/mcp/servers/reload`, `POST /api/mcp/servers/{name}/test`, and `POST /api/mcp/call` with `{"server":"name","tool":"tool_name","arguments":{}}`. These use the regular cookie and Origin policy; existing native Bearer routes are unchanged.

### Exports

Business → Export Excel makes `Summary`, `Orders`, `Leads`, `Inventory` and `Supplier Dues` sheets. Stored amounts are preserved as exact decimal **text**, rather than rounded binary floats. Spreadsheet formula-like values are escaped. The order cards export quote PDFs; Chat exports its current thread. API clients can use `POST /api/export/business-xlsx` or `POST /api/export/document` with `{"kind":"quote|invoice|routine|chat","id":"record-or-run-id","format":"pdf|html|md"}` (use one actual kind and format). Routine ID here is the **run ID** with a saved output. Exports are stored under `workspace/outputs/exports/` and download using the authenticated `/api/file` endpoint. They contain private data; protect and remove them appropriately. Export cards can send the saved file to the configured Telegram chat after confirmation; both export and Telegram delivery are blocked by Emergency Stop. Telegram is an external recipient; review privacy before sending. The endpoints log export and successful delivery events without file contents.

### Command palette

Use Ctrl+K / Cmd+K or the search button in the header. Type to fuzzy-filter tabs and actions; arrows, Enter and Escape work from the search box. Routines appear as individual Run Routine entries. Quick actions include driving mode, backups, exports, stop/reset and privacy mode. The palette privacy switch changes the server's current `PRIVACY_MODE` only **until restart**; it does not edit `.env`, change cloud caps, or grant per-request cloud consent. The existing manual provider selection/fallback rules remain separate. Switching from local to consent asks for confirmation.

## Upgrade 7: Deep Research, Data Analyst and Goal Agent

The **Research**, **Analyst** and **Agent** tabs work with the existing authenticated session and same-origin checks; they also appear in Ctrl+K. Existing native Bearer scopes remain unchanged. All generated material, web pages, spreadsheets and model output are untrusted data. Inspect results before acting on them.

### Optional dependencies

The base installation works without new packages. To enable the optional article extractor, pandas profiling backend and Matplotlib chart renderer, install:

```sh
pip install 'trafilatura>=1.12,<3' 'pandas>=2,<4' 'matplotlib>=3.8,<4'
# Optional from Upgrade 6:
pip install 'openpyxl>=3.1,<4' 'reportlab>=4,<5'
```

Article extraction falls back to the standard-library HTML parser. Profiling uses the standard library when pandas is absent, while arithmetic always uses bounded `Decimal`/rational operations. Charts use Matplotlib's noninteractive Agg canvas if installed, otherwise Pillow. XLSX datasets need openpyxl; CSV works without it. PDF/XLSX research exports retain the Upgrade 6 HTML/CSV-bundle fallbacks when optional dependencies are unavailable.

### Deep Research

Enter a topic, select quick/standard/deep and optionally supply public URLs. The engine asks the Hybrid Auto-Router for 3–6 focused queries. If the model returns invalid query JSON, simple topic-based queries are used; transient model connection failures are retried by the queue and may ultimately fail. Brave Search runs only if `BRAVE_SEARCH_API_KEY` is configured; otherwise supply at least one accessible public URL. **Starting research sends search queries to Brave and requests pages from websites** even in local privacy mode. The cloud checkbox separately authorizes model routing of the topic and source excerpts; `PRIVACY_MODE` and daily caps are still enforced. Without cloud consent, model work is local only. A reachable model is normally needed; invalid model JSON can still produce a fallback excerpt-only dossier.

The fetcher permits public HTTP(S), checks DNS answers at each actual TCP connection, rejects private, loopback, link-local, multicast, reserved and metadata destinations, connects to a validated IP while preserving TLS hostname verification, and revalidates every redirect. It disables proxy environment settings, has a 12-second per-URL deadline, and caps each uncompressed page at 2 MiB. Compressed responses are rejected rather than risk decompression bombs. Some legitimate sources may not load because of robots restrictions, JavaScript, paywalls, compression or network policy. The dossier includes source links and numbered citations; those numbers identify fetched pages, **not verified support for model claims**. Always check sources and confirm currency. Raw excerpts and the resulting report are stored in SQLite and `workspace/outputs/research/`. Export PDF, Markdown or Excel through the tab; exported files can be sent to the configured Telegram chat after explicit confirmation. Emergency Stop cancels active work; already sent requests cannot be recalled.

Research API: `POST /api/research/run` with `{"topic":"...","depth":"quick|standard|deep","urls":[],"allow_cloud":false}` (use one depth), and `GET /api/research/jobs` / `GET /api/research/jobs/{id}`. Exports use `POST /api/export/document` with `kind: "research"`, the research job ID and `format: "pdf"`, `"md"` or `"xlsx"`. No API credentials are included in the browser.

### Data & Chart Analyst

Upload CSV/XLSX (15 MiB maximum) or choose a live Business table. Files are stored under `workspace/datasets/` with random names; uploads reject duplicate/blank headers, more than 200 columns or 50,000 data rows, and excessively expanded spreadsheets. XLSX reads the active sheet's cached values and does not execute formulas. Live Business data is read-only and loaded from a bounded snapshot. Profile counts, inferred numeric/text types, missing values and numeric statistics are deterministic. Exact sums and extrema are decimal strings; recurring averages additionally include `mean_exact` / `value_exact` as rational strings. Decimal `mean` / `value` displays use up to 100 digits of precision. Non-numeric values are excluded from numeric aggregations, and `numeric_count` shows how many contributed. `count` counts matching rows. Chart labels/positions are illustrative floating-point renderings; rely on the table for exact values.

Ask Your Data sends the question and column profile to the selected model route. Cloud use is off unless explicitly selected and allowed by the router; the profile can contain sensitive statistics. The model returns only a JSON specification, not code. The server validates its columns, filters, aggregation, sort, limit and chart type and then executes deterministic Python operations; no generated code is run. The direct authenticated API `POST /api/analyst/query` may instead supply a reviewed `spec` (without a question), e.g. `{"source":{"type":"business","name":"orders"},"spec":{"filters":[],"group_by":"status","metric_col":"total_inr","agg":"sum","sort_desc":true,"top_n":10,"chart_type":"bar"}}`. Valid filters use `column`, `op` (`eq`, `ne`, `contains`, `gt`, `gte`, `lt`, `lte`), and `value`; grouping is one column. Charts are saved in `workspace/outputs/charts/`; analyses are audited without dataset contents. `POST /api/analyst/upload`, `/api/analyst/profile` and `/api/analyst/query` require the usual browser authentication.

### Goal Agent

Plan a goal, review the editable JSON array, save and start it. The server enforces a maximum of eight allowlisted steps and computes approval requirements itself: editing `requires_approval` cannot disable them. Agent plans do not execute until Start; browser tasks, PC actions, MCP write tools and sending Telegram messages each use existing approval cards. Browser tasks continue to use their own per-action approvals. Configured MCP servers are trusted separately; `mcp_write` only accepts tools already classified as approval-gated. No financial/order mutation tool is exposed to the agent. Draft ad campaigns and research run local-first; mission execution does not grant cloud permission from planning.

Step arguments can refer to `{{prev_output}}`, `{{last_research_id}}`, or `{{last_artifact}}`. For example, a research step can be followed by `{"title":"Export report","tool_name":"export_deliverable","args":{"kind":"research","id":"{{last_research_id}}","format":"md"}}`. Other tools use the existing APIs' corresponding arguments. Steps run sequentially; read-only steps retry transient timeouts, network errors and HTTP 429/5xx with backoff (up to three attempts by default). Deliverable-producing steps are treated as side effects. Approval-gated actions are never automatically retried because the side effect might already have occurred. Missions expose progress, step outputs, errors and deliverable links via `/ws` and the Agent tab. Cancellation/Emergency Stop cancels active and waiting missions and blocks new starts. Already completed actions, requests or worker-thread writes cannot be undone, and interrupted work must be checked before retrying. Mission data and steps are stored locally in SQLite; queued missions now recover through the durable queue; legacy non-queued work is marked cancelled on restart.

Agent APIs: `POST /api/agent/plan`, `PUT /api/agent/missions/{id}` to save a revised planned array, `POST /api/agent/missions/{id}/start`, `POST /api/agent/missions/{id}/cancel`, and `GET /api/agent/missions` / `GET /api/agent/missions/{id}`. Use `/api/approval/{action_id}` or the existing UI card to resolve individual approvals.


## Upgrade 8: Queue & Recovery

Research and missions submitted through the API are durable queue jobs. SQLite uses WAL, atomic `BEGIN IMMEDIATE` claims, unique lease tokens, heartbeats, fenced checkpoints and a supervised runner. Each query, page fetch, synthesis and mission step persists its result before the next step. Mission placeholders and deliverables are reconstructed from checkpointed results. Research reports and generated artifacts are stored locally; database backups include queue state, but operators must separately back up output files.

Open **Queue & Recovery**, or search for it with Ctrl+K. Filter and expand a job to inspect checkpoints and its timeline. Pause, resume, cancel and retry are status-dependent. Live `task_queue_update` events update the tab and display completion, failure and review notices while connected; inspect persisted status after reconnecting. The Doctor card reports active, queued, expired/orphaned and review counts. Routine history and post/reel render monitoring are listed separately: **they are not queue-managed, checkpointed or automatically resumed**. Studio render monitoring starts with Upgrade 8 and is not historical.

Read-only timeout, network and HTTP 429/5xx failures retry with exponential delays, normally 1 and 2 seconds, for at most three attempts. Deterministic validation failures do not automatically retry. `QUEUE_AUTO_RESUME_READONLY=1` (default) requeues an expired read-only lease; set it to `0` to leave it paused. `QUEUE_LEASE_SEC=30` controls the lease (15–300 seconds); a different worker ID alone never proves a lease has expired. Graceful shutdown pauses active work. Paused jobs require manual resume.

PC actions, Telegram sends, Browser Agent tasks and MCP writes are side effects, as are artifact-producing steps. A failure, interruption, timeout, lease expiry, pause or stop while such a step is in flight produces `needs_review` and **never automatically replays it**. Inspect the external system: an action may still finish after cancellation, including a thread-dispatched write or an external browser/process action. Choose **skip as completed** only after independently verifying success, **request replay** only if duplication is acceptable, or **cancel**. Skip records a human confirmation, not the original output; downstream steps may not have an output/artifact to use and may fail. Replay requires the explicit confirmation checkbox *and* the existing approval card, and the original action's own approval checks still apply. Replaying is not exactly-once and may duplicate a late action. Cancel never guarantees reversal or termination of an external operation.

Emergency Stop latches a durable queue stop, fences active leases, quarantines in-flight side effects and pauses other queue work. It prevents claims, resume and replay until reset; reset does not automatically resume jobs. Other existing emergency-stop restrictions remain in force. Queue-specific Telegram alerts are not implemented: delivery itself would be a side effect that needs durable review/approval; use the in-app notices. Existing Telegram functionality remains unchanged.

Authenticated queue API: `GET /api/queue/jobs?status=needs_review&job_type=mission` (filters optional), `GET /api/queue/jobs/{id}`, `POST /api/queue/jobs/{id}/pause`, `/resume`, `/cancel`, `/retry`, and `POST /api/queue/jobs/{id}/resolve-review` with `{"decision":"skip_as_completed|replay_step|cancel","confirm_side_effect":true}` (choose one decision). Replays await the normal approval flow; requests may remain open while approval is pending. `GET /api/queue/other-activity` lists the separate routine and render monitors. All routes retain the normal session/Bearer and same-origin protections.

## Upgrade 9: interactive surfaces and reviewed skills

### Data-only A2UI-style surfaces

Chat has **Quote calculator**, **Decision matrix** and **Lead form** buttons. They add a persisted interactive card to the current conversation; opening another client or reloading restores the last submitted data. Edits are local to that browser until an action is approved. The quote preview uses JavaScript numeric arithmetic and is **indicative**: the server independently calculates Decimal, half-up subtotal, CGST and SGST, and includes authoritative totals in the approval. Tax applicability must be verified separately. An approved quote creates an order with `draft` status; drafts are excluded from active-order and customer-balance KPIs until changed to a live status. The decision table is editable, filterable and sortable. XLSX export falls back to CSV without openpyxl; PDF falls back to CSV without ReportLab or when its built-in font cannot represent the text. Spreadsheet cells starting with formula-triggering characters are escaped. Knowledge Base indexing and all card actions require approval.

A model can emit a fenced `a2ui` JSON object in an assistant reply. Only validated objects are attached to that reply, and invalid objects remain inert text. This is an A2UI-*style* protocol implemented by this project, not a claim of wire compatibility with a particular A2UI standard. Example:

```json
{"createSurface":{"title":"Quick note"},"updateComponents":[{"id":"message","type":"Text","label":"Review the result"},{"id":"fact","type":"Input","label":"Fact to remember","bind":"content"},{"id":"save","type":"Button","label":"Save fact","action_id":"save_fact","handler":"save_memory_fact"}],"updateDataModel":{"content":""}}
```

The allowlisted components are `Card`, `Section`, `Text`, `Metric`, `Badge`, `Table`, `Input`, `NumberInput`, `Slider`, `Select`, `Toggle`, `Button`, and `FormulaRow`. Components have unique alphanumeric/underscore IDs, a `type` and `label`; bound components use `bind` pointing to a data-model key. `Select` has an `options` list, `Table` has a `columns` list and a bounded array of row objects. `FormulaRow` supports only `multiply` (two data bindings) and the fixed quote totals operation. It does not interpret expressions. Buttons bind an `action_id` to a registered handler: `save_biz_lead`, `create_biz_order`, `export_surface_csv` (with optional `format` of `csv`, `xlsx` or `pdf`), `queue_research_job`, `save_memory_fact`, or `save_surface_knowledge`. The server validates the catalog, fields, types, sizes, data and action bindings again on dispatch. Markup characters, arbitrary event attributes, URLs, HTML and executable code are not part of the protocol; the browser constructs DOM nodes using text and native controls.

`POST /api/ui/create` takes `{"thread_id":"...","template":"quote|comparison|lead"}` (choose one template); `GET /api/ui/surfaces?thread_id=...` retrieves cards. `POST /api/ui/action` takes `{"surface_id":"...","action_id":"...","data_model":{...}}`. The server presents the exact action and submitted data through the existing approval system, checks Emergency Stop, audits completion, and returns an `updateDataModel` result patch. Results are also persisted with the surface. An interrupted request may have completed; inspect the relevant business record or output before submitting again. Clearing/deleting a conversation removes its associated surfaces and feedback. The optional research quick action needs configured Brave search to produce results without supplied URLs.

### Skills & Evolution

At startup, the application installs three starter playbooks into `workspace/skills/<slug>/SKILL.md` if absent: `business-quote-advisor`, `research-dossier-writer`, and `code-error-fixer`. The runtime workspace is intentionally excluded from the distribution ZIP. PyYAML is a required base dependency; install/update `requirements.txt`. Frontmatter is parsed with the safe YAML loader, with aliases, tags and duplicate keys rejected. Required fields are `name` (matching the slug), `description`, `when_to_use`, `allowed-tools` (a list), integer `version`, and boolean `enabled`. Slugs are lowercase letters, digits and hyphens; paths are checked with `safe_path()`. Body, frontmatter and tool names are bounded and validated.

For Chat and Goal Agent, keyword matching selects up to two enabled skills. Their guidance is explicitly treated as untrusted, subordinate context and is capped at `SKILL_CONTEXT_MAX_CHARS` (default 1000; maximum 1000). If skills match, automatic Chat tool schemas and dispatch are restricted to the **intersection** of their allowlists. A mission captures its matched tool policy when planned; it is enforced during plan creation, edits and execution, including queued execution and resume. Existing approvals remain mandatory. A skill does not grant a tool that the application has not otherwise exposed or authorized. Restrictions can prevent a mixed-purpose mission from running; disable or revise skills through review, then create a new mission. Model-generated surface actions and PC action proposals also use the originating reply’s saved skill policy. Independently opened manual controls and previously authorized operations retain their own existing boundaries.

Thumbs-up/down buttons save feedback; a thumbs-down can include a manual correction. **Reflect on recent traces** collects bounded recent queue warnings/errors and feedback, then calls the local Hybrid Auto-Router with cloud consent off. Evidence is untrusted, and common secret patterns plus currently configured credentials are filtered; this heuristic cannot detect every secret. Avoid including credentials or sensitive information in feedback. The model proposes a complete next-version file, never directly modifies a live skill. Deterministic verification checks frontmatter, name, allowed tools, bounds, a heuristic secret scan and a nonempty diff. A pending proposal is inert and cannot enter prompts. Review the side-by-side current/proposed text and diff, then approve (using the existing approval card) or reject. To edit, increment `version` by one and submit a proposal; toggling enabled also creates a proposal. The new-skill draft field can ask reflection to create a proposal for a new slug. No automatic/nightly reflection is enabled in this release.

Activation snapshots the prior and new content in `skill_versions`; restoring an older version creates a **new** monotonically increasing version and requires approval. A stale proposal cannot overwrite a newer active version. Approvals and rollbacks are audited. Skills are ordinary files plus SQLite history: back up both the database and `workspace/skills/`; a SQLite-only backup does not include the active files. Filesystem replacement and SQLite commits are separate operations, so after a crash during activation inspect the file and version history before proceeding. Human review remains essential: schema validation and secret scanning do not establish that advice is correct or safe.

APIs: `GET /api/skills`, `GET /api/skills/{slug}`, `GET /api/skills/{slug}/versions`, `POST /api/skills/reflect` with `{"slug":"..."}`, `POST /api/skills/proposals` with `{"slug":"...","markdown":"..."}`, `GET /api/skills/proposals`, `POST /api/skills/proposals/{id}/approve` or `/reject`, and `POST /api/skills/{slug}/rollback/{version}`. `POST /api/chat/feedback` accepts `thread_id`, an assistant `message_id`, `rating` (`up` or `down`) and optional `correction`. These routes use the same authenticated session and same-origin checks as the rest of the application. The activation/rollback requests wait for a separate approval card.

## Upgrade 11: Reels & Video Intelligence Vault

**Reels Vault** stores saved-link metadata locally and, on request, analyzes selected videos through the existing durable queue. The implementation starts from Upgrade 9; it does not require or imply an Upgrade 10. Search metadata immediately, filter by category or backlog, select videos for analysis, inspect structured digests and transcripts, mark movies watched, and build an outline from analyzed fitness videos. Ctrl+K opens the tab. Results are generated from sampled frames and audio, **not the full video**, and can be wrong or incomplete. Verify movie identification, tool descriptions/prices/links, exercise technique and all source claims. Workout outlines are general information, not medical advice; consult a qualified professional for injuries, health conditions or a suitable training plan.

### Import your official Instagram saved export

1. In Instagram, open your profile menu → **Accounts Center** (or Meta Account) → **Your information and permissions** → **Export your information**. Labels may vary by app version.
2. Choose **Create export**, select your Instagram account, then **Export to device**. Select the **Saved** information category if available, choose **All time**, and select **JSON**.
3. Once Meta makes the export available, download it securely. Look for `saved_posts.json` and `saved_collections.json`, generally under `your_instagram_activity/saved/`. The export usually contains links and metadata, not copies of other people's videos. See [Meta's export help](https://www.facebook.com/help/212802592074644) and the [saved-export format overview](https://savedthat.app/blog/export-instagram-saved-posts).
4. In Reels Vault, select one JSON or the original ZIP (maximum 50 MiB) and approve the import in the browser. ZIP entries are inspected without extraction; unsafe paths, symlinks, oversized and suspiciously compressed members are rejected. Known mojibake is repaired when decoding is unambiguous; links and shortcodes are deduplicated. Collection membership is stored as one collection name per entry. This metadata import makes **no external requests**, including Telegram approval notifications. It does not download videos.

The parser handles `saved_saved_media`, legacy flat `saved_saved_collections`, and common `label_values` variants; Meta can change its format. If your export has no recognized links, check the date range, format and Saved selection rather than assuming analysis succeeded. Source URLs are normalized; only Instagram post/reel and YouTube video/Short HTTPS links are accepted.

### Analysis setup and privacy

- Install **FFmpeg and ffprobe** from a trusted distribution and put both on PATH; set `FFMPEG_BIN` if needed. Extraction only permits local file/pipe protocols and selected video demuxers. `ffmpeg` runs without a shell. Uploaded videos are limited to 60 MiB and stored under `workspace/reels/media/`; extracted audio and frames are under `workspace/reels/derived/`.
- For 100% local processing of uploaded videos, install `faster-whisper`, download its model separately, set `VOICE_WHISPER_MODEL_PATH` to that local model directory, and start a vision-capable Ollama model at the configured loopback URL. Upload analysis uses local STT only, even if Groq is enabled. If STT is unavailable or the file has no audio, the analysis can continue with visual observations and an empty transcript. If FFmpeg/ffprobe or vision is unavailable, the job fails with a setup hint.
- To fetch a remote link, install a **trusted, current** [yt-dlp release](https://github.com/yt-dlp/yt-dlp#installation) yourself, e.g. in the project's virtual environment `pip install -U yt-dlp`, and set `YTDLP_BIN` to its executable if it is not on PATH. Do not install binaries from untrusted links. Fetching contacts the video service, can be subject to its terms and availability, and may fail for private, removed, age-restricted or login-only content. Do not use it to bypass access restrictions. The downloader is not bundled.
- `YTDLP_COOKIES_BROWSER` is blank by default. A supported browser name (e.g. `chrome` or `edge`) explicitly allows yt-dlp to access that browser's logged-in cookies; this is sensitive and may fail if the browser/profile or OS keyring is locked. No cookies or token values are sent to the frontend or included in the ZIP. Prefer uploading a video you are entitled to use. Do not point the application at an untrusted executable.
- Downloading uses an ephemeral authenticated loopback CONNECT proxy that validates each destination's DNS addresses as public before connecting, including redirects; only HTTPS port 443 is permitted. yt-dlp runs with configuration and plugins disabled, JavaScript runtimes disabled, the native downloader, and a direct HTTPS MP4 format. These restrictions protect local-network/metadata endpoints but can prevent YouTube or other sources from downloading. The proxy is **not an OS sandbox**: use only a trusted yt-dlp binary and keep the OS/network firewall configured appropriately. A failed fetch suggests local upload or browser-cookie configuration. No shell commands are assembled from a URL.
- `REEL_FETCH_SLEEP_SEC=5` is a global minimum interval between remote attempts, `REEL_DAILY_FETCH_CAP=15` is a hard maximum per UTC day (may be set lower, including zero), and `REEL_MAX_KEYFRAMES=8` is capped at eight. Attempts count even when they fail. Queued items reserve batch capacity conservatively, and the cap is checked transactionally at actual fetch time; concurrently queued individual jobs can still fail when the quota is exhausted.
- For remote media only, the existing `GROQ_STT_ENABLED=1`, configured Groq key and `PRIVACY_MODE=consent` permit cloud transcription under the existing cloud-attempt cap, with local fallback. This sends the extracted audio to Groq. Vision and structured synthesis use local Ollama; no cloud routing is enabled for them. Local uploads do not use Groq. The source caption, transcript, frames, model digest and output paths are private local data. The completed digest is also added to Knowledge Base and can appear in ordinary chat search. Database backups alone do not contain the media, thumbnails or Knowledge Base files; back up the workspace separately.

Analysis steps are checkpointed. Downloads, media extraction, digest/index writes and Telegram delivery are conservatively classified as side effects. A failure, restart, cancellation or stop while one is in flight can put the queue job in **needs_review**: do not replay until you have checked the existing file, Knowledge Base or message destination. Some actions or local STT threads may continue briefly after cancellation; Emergency Stop prevents new claims and actions but cannot undo completed external requests. An uncertain step skipped as completed may not have the expected output, so later processing may fail rather than invent a result.

An authorized owner can share an Instagram `/reel/` or `/p/` link with the configured private Telegram bot, or send `/reel URL`. It saves and queues analysis unless stopped. To preserve the existing approval boundary, the eventual structured summary is **not sent silently**: the owner must approve the separate Telegram-summary action. If approval is rejected, times out or the delivery becomes uncertain, Queue & Recovery requires review; it will not auto-replay the send.

APIs (authenticated, same-origin for browser mutations): `POST /api/reels/import-meta` multipart `file`; `POST /api/reels/add-url` with `url` and optional `queue_analysis`; `POST /api/reels/upload-video` multipart `file`; `GET /api/reels?q=...&category=...&status=...`; `GET /api/reels/{id}` and `/{id}/thumbnail`; `POST /api/reels/queue` with `reel_ids`; `GET /api/reels/tools`, `/watchlist` and `/workout-plans`; `POST /api/reels/{id}/watchlist` with `status`; and `POST /api/reels/build-workout-plan` with `reel_ids`, `goal` and `days_per_week`. Mutations require the existing approval flow. Export plans via `POST /api/export/document` with `kind: "workout_plan"`, the plan ID and `format: "md"` or `"pdf"` (PDF may fall back to HTML). Chat/voice read-only tools are `search_saved_reels`, `get_reel_digest`, `list_saved_ai_tools`, `list_movie_watchlist`, and `list_workout_plans`; existing skill tool restrictions still apply.

## Upgrade 10: sealed credentials, Teach Mode and local Screen Co-Pilot

This upgrade is layered on Upgrade 11. Existing Reels Vault data and all previous modules remain in place. **Security limitations below matter; this is not a guarantee that secrets can never escape arbitrary third-party code, images, historical data, or external services.**

### Configure the credential vault

1. Install `requirements.txt`, including `cryptography`. Generate a unique random master secret of at least 32 characters on the PC (for example, run `python -c "import secrets; print(secrets.token_urlsafe(48))"` locally), put it in the backend's `.env` as `VAULT_MASTER_SECRET`, and restart. Do not paste it into chat, logs, frontend settings, or this README. Use a trusted encrypted connection when entering a credential: the secret is transmitted once from the browser to the PC in the authenticated request. It is not stored in frontend storage or returned by the vault API. A missing key or crypto library returns 503 with setup guidance.
2. In **Vault & Trust**, enter a handle, label, category, exact target domain (no scheme, wildcard or port), and secret. Approve the operation. Listing shows metadata only; values cannot be retrieved through the API. Deletion and replacement require approval. Each write uses AES-256-GCM, new 16-byte salt and 12-byte nonce, and the handle as authenticated associated data. The key is derived using Argon2id when the installed cryptography provides it, or PBKDF2-SHA256 with 600,000 iterations otherwise. The chosen KDF is stored per row. The handle is `vault://handle` in reviewed steps.
3. Back up the master secret separately in a secure password manager. Losing/changing it makes existing ciphertext unrecoverable; there is no recovery or automatic rotation. Back up the database and master key separately. SQLite backups contain encrypted credentials and metadata, not the master key. Do not share `.env`, browser profiles, database backups or workspace files.

Exact-match redaction is applied to registered secret values and the master secret in ordinary model-router prompts, JSON GET responses, queue logs/checkpoints, audit writes, WebSocket events, and configured Python log-handler tracebacks. Decrypted literals are held in process memory to make this possible; cached old values are retained for the life of the process after replacement/deletion. If existing ciphertext cannot be authenticated, the redactor fails closed for these paths. This is **not universal data-loss prevention**: it cannot detect unknown secrets, transformed or split strings, image pixels, old database content, arbitrary third-party libraries or every existing file/download/stream. Do not put credentials into chat, notes, screenshots or other files. Previously stored content is not retroactively scrubbed; deleted/replaced plaintext cannot be recognized after a restart. A site or MCP server receiving a credential can also misuse or forward it. The exact-domain check prevents accidental delivery to a different configured domain; it cannot make that domain, its JavaScript, or its server trustworthy. Do not use this feature with untrusted websites or MCP servers.

A domain-matched HTTPS remote MCP tool may accept an opaque handle as an argument, subject to explicit `vault_fill_submit` approval; the executor resolves it only during the tool call and redacts a literal echo from the result. Local stdio/HTTP MCP servers cannot receive vault values. MCP configuration/header injection is **not implemented**. As before, an MCP server is independently privileged and may forward its arguments; this is not a network sandbox.

Trust policies default to `ask_every_time`; `deny` blocks the corresponding approval path. `pc_shell_command`, `mcp_write` and `vault_fill_submit` cannot be automatically allowed. To preserve existing approval boundaries, `allow_always` is supported **only for low-risk `copilot_feedback`**, and only after an approved policy change with a positive `max_auto_per_hour`. Usage is transactionally counted over the past hour and audited; exceeding the limit reverts to asking. All other mutations retain individual approval, even if they would otherwise be convenient to automate. Policy changes are audited.

### Teach a workflow

Launch the dedicated supervised browser with its existing approved host allowlist, and open an allowed site. In **Teach Mode**, approve **Start recording**. Interact with that tab; the listener records navigation without query strings and semantic selectors, labels, roles, input type and clicks. It **never reads any input or select value**, even in nonsensitive fields: input/select steps are flagged and get the placeholder `vault://<choose_handle>`. Narration notes are recorded only when explicitly supplied; do not include secrets. Stop and approve compilation to create a **disabled manual Routine**. Inspect the timeline and editable JSON, and replace placeholders only with permitted handles. Generic CSS selectors can become stale or ambiguous; review them before each replay.

Queue replay from Teach Mode or run its compiled Routine manually. The Routine only enqueues; actual browser work runs as `demo_replay` in the existing Task Queue. It takes an immutable snapshot, uses a supervised CDP page, and requires fresh approval for navigation and **every** click/fill, including submit/send/delete/pay. Every browser step is a side-effect checkpoint; interruption or uncertainty enters **needs_review**, never silent replay. Reopening after recovery is a separate approved checkpoint. Replaying completed actions or marking an uncertain action complete can duplicate side effects or leave the page in the wrong state; inspect the website first.

The existing Browser Agent authentication/CAPTCHA/verification blocker is preserved: replay **will not fill password fields or proceed on blocked sign-in/verification pages**. Handle-based replay therefore works only on eligible non-blocked pages; complete sign-in manually. This deliberate restriction means fully automated password-login demonstrations are not supported. Active recordings are in-memory sessions; a server restart disconnects recording, and the recording may need to be stopped/recompiled. This is not an OS-level browser sandbox.

### Screen Co-Pilot and Show & Talk

The observer is off by default (`SCREEN_COPILOT_ENABLED=0`). Approve enabling it in **Screen Co-Pilot**. It checks the active title before capture, applies immutable password/password-manager/incognito/banking/UPI exclusions plus your editable list, captures only an active window, confirms the same eligible window remains active, downsizes and analyzes only changed images. On Windows it uses Pillow's `ImageGrab.grab(window=hwnd)` if supported. If safe window-only capture is unavailable, it pauses rather than falling back to a full-screen image. Other platforms require a suitable capture provider; the included default reports unavailable. Title keywords are heuristic and cannot detect every sensitive window, and the window contents can contain secrets even when its title is innocuous. Turn the observer off when privacy matters.

Frames and titles are sent directly to the configured loopback Ollama URL only (`qwen3.5:4b`, `think: false`, no cloud router, proxies, redirects or model tools). Suggestions are advisory; Accept records feedback and does not execute an action. Snooze suppresses the pattern for 30 minutes; three dismissals in 24 hours suppress the app-pattern for that period. The stored app-pattern is a hash, not the window title. Emergency Stop cancels the loop, discards pending suggestions and stops Teach/queue workers; it cannot retract an already delivered frame. Changing exclusions or enabling monitoring requires approval. Exclusion changes add to, and cannot remove, the mandatory list.

**Show & Talk** sends an explicitly selected camera image and either typed question or uploaded voice recording to the same local-only vision path. Voice transcription uses local faster-whisper, never Groq; install/configure the existing local voice model first. Camera images can contain credentials; the local model receives the image pixels, which literal text redaction cannot sanitize. The native bearer route is `POST /api/copilot/show-talk`; the PWA uses the existing authenticated cookie. No camera image or transcript is intentionally persisted by this feature. `PRIVACY_MODE=0` is accepted as the conservative `local` alias; it does not relax this lock.

Verification includes encryption/tamper/domain/redaction tests, mocked local-only observer tests, a real headless CDP recording/replay smoke test, and existing Upgrade 11 regression tests. The Windows-only capture provider, live production sites, real MCP servers and a running Ollama vision model require validation on the target system.

## Integrated Vision Ops, Ambient Calendar and Life OS

These additions retain Reels Vault, Task Queue, Skills, Generative UI, vault, Teach and Screen Co-Pilot. Install the updated requirements, including Pillow 13, and make a secure backup before upgrading. Tables are added without deleting existing data. This is a first-party local application, **not an independently security-audited product**.

### Vision Ops

In **Vision Ops**, upload a JPEG, PNG or WebP bill, measurement note or inventory slip. Uploads are capped at 15 MiB and 25 million pixels; images are re-encoded to remove metadata and saved under `workspace/uploads/vision`. Approve local extraction, then inspect and edit the generated review before requesting and separately approving a business save. Extracted values, dates and taxes can be wrong; verify them. No business record is created by extraction alone. Visual QA accepts a reference and finished-build photo, validates the local model's structured comparison, and saves an advisory report. It is not a measurement or safety inspection. Markdown and PDF/print-ready HTML exports use the existing export system; sending an export to Telegram is a separate approval and Emergency Stop blocks it.

Vision processing uses loopback Ollama with `qwen3.5:4b`, `think:false`, no cloud fallback and requires a compatible installed vision model. It may be slow or fail if the model does not support image inputs. The owner Telegram `/bill` and `/note` commands accept a photo/caption and require the same local processing approval and later review in the web UI. Existing screenshots newly captured by the app are marked and rejected by the cloud model router, including when retained in chat history. Screenshots saved by **older versions** lack this marker; clear those chats/images before using a cloud provider. A manually re-uploaded screenshot cannot be recognized reliably as a screenshot; do not send one to cloud chat. Screen Co-Pilot frames and window titles remain local-only.

### Ambient & Calendar

Obtain every participant's consent before recording. **Ambient & Calendar** uses browser MediaRecorder where supported (HTTPS or localhost is normally required), or a file fallback. Audio is limited to 25 MiB and 10 minutes; install FFmpeg and FFprobe on PATH or configure the existing binary paths. Processing re-encodes audio with `shell=False`, local faster-whisper by default, and local extraction. Explicitly allowing configured Groq transcription may send audio to Groq only when the existing voice privacy/consent settings also permit it; extraction remains local. Telegram `/meeting` accepts an owner voice/audio message and still requires approval. The extraction creates a review, not a lead, order or calendar event; approve the edited result separately.

The calendar aggregates active deliveries, open lead follow-ups, unpaid supplier dues, pending reminders and approved calendar items. It warns on time overlap, daily capacity and multiple deliveries with overdue dues; nearest-open suggestions are advisory, not reservations. Set `CALENDAR_MAX_DELIVERIES_PER_DAY` (default 3) and `CALENDAR_MAX_TOTAL_EVENTS_PER_DAY` (default 6) in `.env`. Export `.ics` with stable event UIDs and RFC 5545 escaping and CRLF. Times are floating local times; configure the recipient's calendar timezone. The local read-only tool `get_calendar_conflicts` accepts `days_ahead` from 1 to 365. A draft order is excluded from active deliveries until its business status is changed.

### Life OS and privacy boundaries

Workouts can start from an existing Reels workout plan or a custom session. Start, log and complete actions use separate approvals. Streaks, weekly volume and weight-based personal records are estimates; the 60-second rest timer is browser-side and does not persist. Consult a qualified professional about exercise.

Private Finance imports CSV statements up to 15 MiB, recognizes common Indian dates/headers and UPI narrations, uses local deterministic `Decimal` calculations and content fingerprints for repeat imports, and estimates recurring bills and budgets. Banks use inconsistent formats: review dates, debit/credit direction, merchants, categories and totals before relying on them. Recurring estimates are heuristics, not financial advice. Finance is stored in `personal_*` tables and is excluded from business summaries, exports and widgets; authenticated users with access to the app or workspace can still see it. SQLite databases, WAL files and backups may contain **unencrypted personal finance**. Protect the PC, the token, filesystem, backups and network; backups are not anonymized. Temporary statement files are removed after the import attempt. Do not place statement copies in ordinary workspace folders that other tools can read.

For an optional owner-requested AI summary, select Ollama in Chat, disable cloud/web routing, and check **Allow personal finance tool**. This permanently marks that conversation local-only, even after the box is unchecked or messages are cleared. The tool `get_personal_cashflow_summary(month)` is available only for an explicitly enabled message in a marked thread; only Ollama receives it, other tools are restricted in that thread, and provider fallback to cloud is blocked. Generated private-chat surfaces, memory suggestions, skill feedback, browser speech and chat exports are disabled there. Existing chat messages remain on disk; deleting the thread removes its local-only marker. Do not copy private data into a different cloud chat, upload it to external tools, or approve actions that transmit it. These controls do not turn the app into a universal data-loss-prevention or OS sandbox. `get_workout_streak` is a separate local read-only tool. Emergency Stop blocks new personal and business mutations but cannot undo work already running.

Authenticated APIs include `/api/vision/snap-to-ledger`, `/api/vision/visual-qa`, `/api/ops/reviews`, `/api/ops/review/{id}/apply`, `/api/ambient/upload`, `/api/calendar/feed`, `/api/calendar/check-conflicts`, `/api/calendar/items`, `/api/calendar/export.ics`, `/api/life/workouts/*`, and `/api/life/finance/*`. All new mutation endpoints require the existing per-action approval; rejected, expired and stopped approvals do not apply changes. All personal records and review screens remain available to any authenticated token holder. Ctrl+K opens the existing navigation palette and WebSockets refresh changed views.

To enforce local-only screen handling, Telegram `/screen` now returns a local-app notice rather than sending a screenshot, and verification alerts no longer attach screenshots or URLs. Open the authenticated app locally to inspect them. Telegram voice downloads retain the existing 15 MiB limit even though web ambient uploads allow 25 MiB.
