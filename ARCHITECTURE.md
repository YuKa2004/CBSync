# CBSync Architecture

CBSync is a standalone Android companion app for the Honda CB350 H'ness LCD cluster, implementing a cleaned-room subset of the verified Honda RoadSync BLE protocol plus local media/notification/voice automation. No Honda proprietary code, strings, assets, or firmware/DFU behavior are copied.

Target build plan: 5 sessions, each producing a runnable milestone. Session 1 is research/specification only (no app code). Sessions 2–5 build the app incrementally.

---

## 1. System overview

Single Android app with one persistent **`RideService`** (foreground service, `connectedDevice`/`mediaPlayback`/`microphone` types as needed) that owns all runtime state and coordinates five modules:

```
                    ┌──────────────────────────────┐
                    │  Thin Compose UI             │
                    │  (setup, permissions, keys,  │
                    │   blocklist, debug log)      │
                    └──────────────┬───────────────┘
                                   │ StateFlow / intents / bindings
                    ┌──────────────▼───────────────┐
                    │         RideService          │
                    │  lifecycle, state machine,   │
                    │  event bus, wake/reconnect   │
                    └──┬───────┬───────┬───────┬───┘
                       │       │       │       │
          ┌────────────▼─┐ ┌───▼────┐ ┌▼─────┐ ┌▼──────────┐
          │ 1 BLE Module │ │2 Input │ │3 Media│ │4 Notifs   │
          │ BleManager   │ │Button  │ │Media  │ │Listener + │
          │ HondaCrypto  │ │Router  │ │Bridge │ │Blocklist  │
          │ FrameCodec   │ │        │ │TtsEng │ │MapsParser │
          └──────┬───────┘ └───┬────┘ └───┬───┘ └─────┬─────┘
                 │             │          │           │
                 │        ┌────▼──────────▼───────────▼─────┐
                 │        │ 5 Voice AI Module               │
                 │        │ PTT → AudioRecorder →          │
                 │        │ LocalParser → AiClient →       │
                 │        │ ToolExecutor                    │
                 │        └─────────────────────────────────┘
         ┌───────▼─────────────────────────────────────────┐
         │ Data layer: Encrypted DataStore (API keys, bike │
         │ AES key), Room (settings, logs, notif metadata) │
         └─────────────────────────────────────────────────┘
```

Module boundaries:
- Modules communicate through typed events/`SharedFlow` and narrow interfaces owned by `RideService`; no module directly calls another module's internals except through `RideService` coordinators.
- BLE is the only module that touches `BluetoothGatt` and crypto state.
- Input is the only module that translates physical bike buttons into user intents/gestures.
- Media owns audio focus, media transport controls, and all TTS playback.
- Notifications owns notification-listener access, filtering/blocking, and Google Maps parsing.
- Voice AI owns microphone capture, speech-to-text, intent/tool calling, and local contact resolution. It never sends contact lists or message bodies to an LLM.

---

## 2. Modules

### 2.1 BLE module (`ble/`)

Responsibilities:
- Scan/connect by service UUID (Stack A baseline: Security `592C1017...`, Data comm `8536E103...`, Assignment `F0746E98...`, Vehicle Info `4D87B1EA...`), bond handling, MTU negotiation, GATT operation queue, reconnect/backoff.
- `BleManager`: connection state machine, service/characteristic discovery, notifications/indications, write queue, MTU/PHY handling, bond and pairing flows, error classification. Exposes `StateFlow<BleState>`, button events, receipt/assignment events, driving-info events, and connection status to `RideService`.
- `HondaCrypto`: Stack A RSA-1024/AES-128-ECB handshake (`02||modulus` exchange, `[110..126)` key extraction, CRC16 check, `01 00||ct` validation), key storage in Encrypted DataStore, nonce/counter handling. Keep a codec abstraction so a Stack B ECDH/AES-CBC variant can be added later only if live capture shows it is required. Never implement DFU.
- `FrameCodec`: baseline framing/parsing: receipt parser (`npd` style), assignment result parser (`fe0` style), button byte mapping (`0x01..0x0A`), phone/scooter mode bytes, assignment/colour/volume/end builders, driving-info/nav/call/message/media builders and parsers as verified in Session 2/4 captures.
- `VehicleInfoRepository`: reads model/series/meter info, persists last vehicle identity and protocol variant; logs raw hex/decoded frames for debug.

Session 2 deliverable uses this module minimally: scan → connect → security handshake → read vehicle info → subscribe buttons → log raw notifications and decoded buttons.

### 2.2 Input module (`input/`)

Responsibilities:
- `ButtonRouter`: subscribes to decoded bike button events from `BleManager`; implements gesture recognition (short press, long press, auto-repeat where needed) and routes commands:
  - `PREVIOUS`/`NEXT`: media track control (or list navigation when a popup/menu is active).
  - `BACK`: back/cancel/dismiss popup; exits menus.
  - `SELECT` short: context-dependent confirm / play-pause / open notification / media action.
  - `SELECT` long-press: push-to-talk for Voice AI (start recording on press, stop/send on release), with configurable debounce.
  - `VOLUME_UP`/`VOLUME_DOWN`/`VOLUME_MUTE`: system/media volume or bike volume assignment as appropriate.
  - `MENU`: open/close phone menu or notification list.
  - `MODE_SAB`/`MODE_HU`: switch phone/scooter mode and update UI.
- Maintains a small focus stack (idle, media, notification/menu, voice listening, active call) so the same buttons map predictably; publishes intents to `RideService`.

### 2.3 Media module (`media/`)

Responsibilities:
- `MediaBridge`: wraps `MediaSessionManager` + `MediaController` (with notification-listener permission). Observes the active media session, reads metadata/playback state, sends play/pause/next/previous/seek/volume actions, and reports current track/state to bike indicators/UI. Handles multiple sessions and fallback to `AudioManager` volume/mute.
- `MediaAppSelector` (persisted preference, configured in Settings):
  - **Option 1 — "Auto (Active Player)"**: controls whichever `MediaController` is currently active / most recently played via `MediaSessionManager`; tracks the last active package/session so handlebar controls follow the latest playback source.
  - **Option 2 — User-selected preferred media app**: a preferred package chosen from a dynamic list populated via `PackageManager`, querying media apps that expose a `MediaBrowserService` and/or handle `ACTION_MEDIA_BUTTON` receivers. The selector includes a **"Show all installed apps"** toggle so modded/patched apps that may not advertise standard media intents (e.g. YouTube Music Morphe) are always visible and selectable.
  - If nothing is currently playing when the user presses Play on the handlebar, `MediaBridge` dispatches a media play intent (`ACTION_MEDIA_BUTTON` / media key play or the selected app's launch/play intent fallback) to the selected preferred app. In "Auto (Active Player)" mode with no active session, it falls back to the last active player, then to the configured preferred app if one is set.
- `TtsEngine`: local TTS abstraction:
  - Primary: Sherpa-ONNX (Kokoro/Piper) on-device model bundled or downloaded; streams audio, supports interrupt/cancel.
  - Fallback: Android `TextToSpeech`.
  - Handles audio focus request/abandon and **ducking** of active media during announcements (duck on start, restore on completion/cancel), configurable volume/rate.
- `CallStateBridge` (lightweight): observes call state/audio mode where available for ducking and call indicators; no telephony dialing unless explicitly requested via Voice AI tool.

### 2.4 Notifications module (`notifications/`)

Responsibilities:
- `RideNotificationListener` (`NotificationListenerService`): captures posted/removed notifications, filters ongoing/system noise, extracts app/package, title, text, `EXTRA_CONVERSATION_TITLE`, `EXTRA_TITLE`, messaging style/conversation info, and timestamps. Persists a bounded recent-notification store in Room.
- `BlocklistStore`: per-app enable/disable toggles plus per-chat/group matching rules. Matching checks app package and conversation/chat/group identifiers from `EXTRA_CONVERSATION_TITLE`/`EXTRA_TITLE` (and messaging extras where available). Supports allow/block modes and per-app "all chats" vs "selected chats only".
- `NotificationRouter`/`RecentNotificationPicker`: decides which notifications are shown/sent to the bike and TTS; user can pick a recent notification from the phone UI to reply/mark or add its chat to the blocklist. Deduplicates updates to the same notification key.
- `MapsParser`: parses Google Maps navigation notifications (and optionally navigation state) into maneuver text/distance/ETA/turn icon hints; emits normalized navigation events to BLE display builder and TTS. Only local parsing of notification content; no cloud keys required.

### 2.5 Voice AI module (`voice/`)

Responsibilities:
- `AudioRecorder`: microphone push-to-talk capture from `ButtonRouter` long-press SELECT; records 16 kHz mono PCM/WAV to a temporary file only while held; stops/deletes temp audio after processing; shows clear recording indicator and respects mic permission/foreground-service requirements.
- `LocalParser`: zero-latency regex/keyword fast path (no network, no LLM) for common commands: play/pause/next/previous, volume, call `<contact>`, navigate to `<place/address>`, read/call recent message, etc. Executes via `ToolExecutor` when confident.
- `AiClient`: for non-trivial utterances, sends audio to Groq `whisper-large-v3` for speech-to-text; then performs **stateless single-turn tool-calling** on Groq (with Gemini Flash-Lite OpenAI-compatible fallback). Only the transcribed user text and a fixed tool schema are sent. Never send contact lists, phone numbers, SMS content, notification history, or device identifiers to the LLM.
- `ToolExecutor`: executes the four allowed tools locally:
  1. `call_contact(name)` — resolves name locally via `ContactsContract` (normalized matching, ambiguity handling through local prompts), then places `ACTION_CALL`/telephony intent with confirmation rules.
  2. `play_music(query|artist|playlist)` — resolves locally against available media apps/session or launches a search/assistant intent; never sends contact data.
  3. `start_navigation(query|address)` — opens local maps navigation intent (`geo:`/Google Maps navigation) with resolved destination; bridge to `MapsParser` for turn-by-turn display.
  4. `send_or_reply_message(recipient?, message)` — resolves recipient locally, obtains confirmation where required, sends via `SmsManager`/default SMS intent or replies to the latest allowed notification conversation. Message body is generated locally or returned by the single-turn LLM only as the requested text; contact resolution and actual sending stay on-device.
- `VoiceSessionCoordinator`: orchestrates PTT press/release, cancellation, timeout, error feedback via `TtsEngine`, and permission checks.

---

## 3. Shared/data/UI layers

- **Data layer**:
  - `Encrypted DataStore` for API keys (Groq, Gemini fallback) and derived bike AES key/session secrets. Keys excluded from logs/backups; never committed.
  - `Room` for app settings, per-app/chat blocklist rules, recent notifications (bounded), saved contacts aliases (optional local only), ride/link debug logs (redacted by default).
  - Plain `SharedPreferences`/DataStore only for non-sensitive preferences.
- **`RideService`**: persistent foreground service; owns BLE connection, `ButtonRouter`, `MediaBridge`/`TtsEngine`, notification listener glue, `VoiceSessionCoordinator`; exposes `StateFlow<RideState>` and binds to Compose UI; handles Android lifecycle, notification channel, Doze/wake-lock/reconnect policy, and graceful teardown.
- **Thin Compose UI**:
  - Connection/pairing screen (device scan, status, raw button/telemetry debug log toggle).
  - Permissions wizard (Bluetooth, Nearby Devices, Notification Listener, Microphone, Contacts, Phone/SMS, Location as needed).
  - Settings: **Media App selector** ("Auto (Active Player)" vs preferred app picked from PackageManager-discovered media apps, with "Show all installed apps" toggle for modded apps such as YouTube Music Morphe), TTS engine/voice/rate, media ducking, blocklist per-app and per-chat, recent notification picker, API key entry (masked), protocol debug log export.
  - Minimal riding status screen showing connected bike, mode, current media, navigation/notification/voice state.
- **Threading/concurrency**: Kotlin coroutines + flows; BLE GATT callbacks serialized on a dedicated executor/queue; crypto off main thread; audio/TTS on dedicated dispatchers; Room/DataStore suspend APIs.

---

## 4. Security & privacy constraints

- Clean-room: only protocol behavior and public/standard APIs; no Honda assets/code/strings.
- Never commit APKs, logs, `roadsync-src/`, `ref-scooterlink/`, or keys (`AGENTS.md`).
- API keys and bike AES key stored only in Encrypted DataStore; not in logs, Room, or crash reports.
- Voice privacy: no contacts, phone numbers, SMS contents, or notification contents sent to cloud STT/LLM beyond the single user utterance audio/text required for the command; tool results/contact lookup stay local. Temp audio deleted promptly.
- Notification privacy: blocklist/per-chat matching; redact sensitive notification text from debug logs by default.
- No firmware/DFU code or characteristics.
- Runtime permissions requested contextually with clear rationale; foreground service notifications visible.

---

## 5. Five-session build plan

### Session 1 — Reverse engineering & specifications (complete)
- Run jadx/resource extraction; inspect arm64 libs (no BLE/crypto in native libs; HERE SDK only).
- Verify UUIDs, RSA-1024/AES-128-ECB handshake, receipts/assignments, buttons against baseline `PROTOCOL.md`.
- Map both protocol stacks and CB350 H'ness/meter-generation selection.
- Write `protocol_spec.md`, `ARCHITECTURE.md`, `PROGRESS.md`. No app code.

### Session 2 — Minimal BLE + handshake + raw button logger app
Goal: installable Compose app that connects to the CB350 H'ness and proves Stack A protocol end-to-end.
- Project scaffolding (Kotlin, Gradle, Compose, min/target SDK), permissions flow, foreground service stub, Encrypted DataStore for bike key.
- Implement `BleManager` scan/connect/discover/MTU/notification setup for Stack A services; GATT queue and logging.
- Implement `HondaCrypto` handshake (RSA-1024 keygen, `02||modulus`, response decode CRC/key, key validation `01 00||ct`, counter handling).
- Read Vehicle Info/Device Info; display model/series/meter info.
- Subscribe Button/Function Source `6C060578...`, parse `0x01..0x0A`, show and log raw hex + decoded button events.
- Assignment registration minimal: send end or verify read-only flow as safe; log receipts/results (`npd`/`fe0`).
- Raw debug log screen/export; capture a live `btsnoop_hci.log` from the bike for remaining unknowns (assignment writes, mode/keepalive, LCD display packets).
- Acceptance: handshake completes on real bike, buttons log correctly, vehicle info displays, log file captured without secrets.

### Session 3 — RideService + Input + Media/TTS core
- Build `RideService` foreground service with state machine, reconnect, event bus, lifecycle.
- Implement `ButtonRouter` gesture recognition/short-long press and focus stack; map buttons to media/volume/menu/mode.
- Implement `MediaBridge` via `MediaSessionManager`/`MediaController`, now-playing/playback state, transport controls, volume/mute, and the Settings "Media App" selector (Auto Active Player vs PackageManager-discovered preferred app with "Show all installed apps" toggle; Play with nothing playing dispatches to the selected preferred app).
- Implement `TtsEngine` (Sherpa-ONNX Kokoro/Piper primary, Android TTS fallback, audio focus ducking).
- Send display-indicator updates for media/volume/mode where verified; debug-log any unverified packets.
- Acceptance: bike buttons control music/volume; TTS announcements duck media; service survives reconnect/background.

### Session 4 — Notifications + Google Maps/navigation display
- Implement `RideNotificationListener`, Room bounded recent notification store, permission onboarding.
- Implement `BlocklistStore` per-app toggles and per-chat/group matching using `EXTRA_CONVERSATION_TITLE`/`EXTRA_TITLE`; build recent-notification picker UI.
- Implement `NotificationRouter`: show/speak allowed notifications, dedupe, block per rules; TTS via `MediaBridge`.
- Implement `MapsParser` for Google Maps navigation notifications (maneuver/distance/ETA) and normalized nav events.
- Extend `FrameCodec` with verified navigation/call/message/media indicator/projection builders (using captured LCD packets where available; safe fallback to TTS + basic indicators).
- Acceptance: incoming messages/calls/navigation produce allowed TTS + bike display updates; blocked apps/chats never leak; Maps prompts parse reliably.

### Session 5 — Voice AI PTT + tools + hardening
- Implement `AudioRecorder` PTT flow (long-press SELECT) with indicator, cancellation, temp cleanup.
- Implement `LocalParser` regex fast path and `AiClient` (Groq `whisper-large-v3` STT + stateless single-turn Groq tool-calling, Gemini Flash-Lite OpenAI-compatible fallback), keys in Encrypted DataStore.
- Implement `ToolExecutor` for `call_contact`, `play_music`, `start_navigation`, `send_or_reply_message` with local `ContactsContract` resolution and confirmation; enforce no contact/message leakage to cloud.
- Wire TTS feedback, error/offline handling, and optional phone-screen fallback for unsupported cluster features.
- Hardening: permission edge cases, reconnect/error handling, battery/Doze, redacted logging, release build check, finalize `PROGRESS.md` and verification checklist.
- Acceptance: PTT commands work for all four tools with local resolution/privacy guarantees; offline fast path works; fallback provider works; full ride flow stable.
