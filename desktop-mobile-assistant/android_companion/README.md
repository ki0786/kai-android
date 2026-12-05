# Driving Companion (Android)

A private Android companion for the existing Desktop & Mobile Assistant. **Set
up while parked; never operate the UI or dial while driving. Pull over safely
before responding.** This is an advisory convenience, not an emergency service
or a reliable safety system. It can miss urgent messages or allow/reject calls
unexpectedly; do not depend on it for medical or emergency communications.

## Build and install on Windows

1. Install current Android Studio with Android SDK Platform **36**, build tools,
   and a JDK compatible with Android Gradle Plugin 8.10.1 (JDK 17 or newer).
   Open the `android_companion` directory as an existing Android Studio project,
   let it download/sync the included Gradle 8.11.1 wrapper and dependencies,
   and use **Build > Build APK(s)**. The first build requires internet access.
   Alternatively in PowerShell from this directory: `./gradlew.bat assembleDebug`.
2. The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
   It is debug-signed, not production-signed. Install on your own test device;
   use a properly signed release and review Android/Play policies before any
   distribution. This source ZIP does **not** include a prebuilt APK or SDK.
   The project compiled as a debug APK in the development sandbox, but has not
   been installed or exercised on a real Android device. Rebuild in Android
   Studio on Windows and verify on each intended device/Android version.
3. The app requires Android 10 (API 29) or newer. Connect the PC via the
   existing private Tailscale HTTPS setup with a valid certificate. Enter only
   an `https://...` **origin** (no path, query, credentials or fragment) and
   the assistant's access token, then tap **Test connection**. The app does not
   allow cleartext HTTP, redirects, or invalid TLS certificates. `localhost`
   on the phone means the phone itself, not the PC. Set PC `COOKIE_SECURE=1`
   only when all browser access uses HTTPS, as explained in the main README.
4. Grant the Call Screening role through the checklist, and enable this app in
   Notification Access. Android 13+ may require Settings > Apps > Driving
   Companion > the three-dot menu > **Allow restricted settings** first for a
   sideloaded APK; actual steps differ by manufacturer. Grant Notifications on
   Android 13+ so urgent notifications are visible. Contacts is optional and
   is not used for a contacts database lookup. Grant SMS only if you explicitly
   enable SMS auto-replies. SMS permissions/automatic SMS may be restricted by
   Android, device/carrier policy, app store policy, multiple SIMs, or mobile
   plans. Availability or delivery is not guaranteed. Verify and comply with
   applicable consent, messaging and privacy rules.
5. Enter VIP numbers with country codes in the **same form as the incoming
   phone/notification**. Matching is exact after spaces, hyphens, parentheses
   and dots are removed; `+91...` and a different national form do not match.
   Configure an SMS template and repeat-caller breakthrough, then **Save** and
   **Sync phone settings to PC**. Turn on Driving Mode while the app is open.
   A persistent notification offers **Turn Off**. Test with consenting people
   while parked, including VIPs, repeated calls, notifications and offline mode.

## What the app does

* For incoming calls, the screening callback uses local encrypted preferences
  to decide immediately, calls `respondToCall` **before** any SMS, TTS or
  network call, and then performs optional side effects asynchronously. It aims
  for the requested sub-200 ms response, but timing cannot be guaranteed on a
  cold start or slow device. Unknown/unparseable numbers and detected emergency
  numbers are allowed. VIP and repeat callers within 3 minutes are allowed;
  other known incoming numbers are rejected when active. Android may not deliver
  all calls to the screening service (including some contacts, depending on OS
  and role); a role grant does not guarantee universal interception.
* A rejected call can send one SMS per number per 15 minutes if explicitly
  enabled and allowed. Cooldown is reserved before sending, including failed
  sends, to prevent loops. "Auto replied" means the SMS was handed to Android,
  **not** that it was delivered; no delivery receipt is requested. The app
  never sends a WhatsApp message automatically.
* For listed WhatsApp and SMS packages, ordinary non-ongoing, non-group and
  non-self notification text is sent to the PC for local-only triage. OS/app
  notification formats vary, so group/self filtering and sender identification
  are best effort. When offline, Kotlin keyword/VIP/recently-screened fallback
  runs without the PC; ambiguous messages default to normal. Verification-code
  text is not spoken, but raw notification text is still sent to and logged by
  the PC. Unknown senders cannot be called back automatically: the button is
  disabled if no valid number is present. The card opens `ACTION_DIAL`, never
  places a call itself. Android may not show the activity automatically from
  the background; tap the high-priority notification **after pulling over**.
* Speech uses the device's TTS engine with navigation-guidance audio attributes
  and transient ducking audio focus. Voice output may be overheard, use a network
  TTS voice depending on device configuration, be silent, or be delayed. It is
  not an emergency alert system. The live urgent card is process-local; it may
  be lost on process death. The high-priority notification contains the sender
  name and is marked private on the lock screen.
* Optional Bluetooth auto-trigger checks a configured exact MAC address and is
  best-effort only while this app's process is alive, Bluetooth permission is
  granted, and Android permits a foreground-service start. It does not turn off
  when disconnected, does not scan for devices, and does not start on boot.
  Background-start restrictions may prevent activation. It is disabled by
  default; test with your car before relying on it.

## Security and stop behavior

The app encrypts preference **values**, including the token, with an AES-GCM
key held in Android Keystore; automatic app backup is disabled. Per-number
cooldown/call-time preference names contain SHA-256 number fingerprints, which
can reveal metadata. Android Keystore protection is not a defense against a
compromised/unlocked device. The master token also permits the existing browser
login and powerful PC actions, so a stolen token has broad consequences. Use a
secure lock screen, trusted devices, private Tailscale HTTPS and a long random
token. There is no separate limited-scope mobile token, revocation list or token
rotation UI. Rotate `ACCESS_TOKEN` on the PC and reconnect all clients if lost.

The phone makes local screening decisions without waiting for the PC. The
foreground service polls PC Emergency Stop roughly every 10 seconds with a
five-second network timeout and disables phone mode once the stop is observed;
triage and call-log responses also carry the stop state. **PC Emergency Stop
cannot instantly or reliably disable an offline/disconnected phone**, and an
in-flight SMS/call decision may already have happened. Use **Turn Off on the
phone** as well. When the foreground service is destroyed the app fails open
and disables phone mode; Android can stop processes without warning, and there
is no guarantee of background operation. Server settings and phone settings are
separate and synchronization is best effort, not an atomic shared switch.

No notification contents or access tokens are logged intentionally by the app,
but PC `driving_events` stores the full incoming text, including possible OTPs,
and the phone sends it over HTTPS to the PC. The optional PC Telegram setting
shares urgent summaries with Telegram. Review consent, retention and private
storage before granting notification access. Remote logs are best effort and
are not queued for later delivery when offline.
