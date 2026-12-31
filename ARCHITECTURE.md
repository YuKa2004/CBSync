# CBSync Architecture

CBSync is a standalone Android companion app for the Honda CB350 H'ness LCD cluster, implementing a cleaned-room subset of the verified Honda RoadSync BLE protocol plus local media/notification automation and a native voice-assistant trigger. No Honda proprietary code, strings, assets, or firmware/DFU behavior are copied.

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
                 │        │ 5 Assistant module              │
                 │        │ AssistantTrigger → stop TTS →   │
                 │        │ ACTION_VOICE_COMMAND /          │
                 │        │ ACTION_ASSIST fallback          │
                 │        └─────────────────────────────────┘
         ┌───────▼─────────────────────────────────────────┐
         │ Data layer: Encrypted DataStore (bike AES key), │
         │ Room (blocklist, recent notification metadata), │
         │ preferences DataStore (settings), DebugLog      │
         └─────────────────────────────────────────────────┘
```

Module boundaries:
- Modules communicate through typed events/`SharedFlow` and narrow interfaces owned by `RideService`; no module directly calls another module's internals except through `RideService` coordinators.
- BLE is the only module that touches `BluetoothGatt` and crypto state.
- Input is the only module that translates physical bike buttons into user intents/gestures.
- Media owns audio focus, media transport controls, and all TTS playback.
- Notifications owns notification-listener access, filtering/blocking, and Google Maps parsing.
- Assistant owns only launching the phone's default voice assistant (with TTS yield and Android 14/15 background-launch permission checks). It performs no speech recognition, cloud calls, or message sending; notification `RemoteInput` reply hooks remain cached for possible future use.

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
  - `SELECT` long-press: trigger the phone's default voice assistant via `AssistantTrigger` (stop current TTS, then launch `ACTION_VOICE_COMMAND` / `ACTION_ASSIST`).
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
- `CallStateBridge` (lightweight): observes call state/audio mode where available for ducking and call indicators; no telephony dialing.

### 2.4 Notifications module (`notifications/`)

Responsibilities:
- `RideNotificationListener` (`NotificationListenerService`): captures posted/removed notifications, filters ongoing/system noise, extracts app/package, title, text, `EXTRA_CONVERSATION_TITLE`, `EXTRA_TITLE`, messaging style/conversation info, and timestamps. Persists a bounded recent-notification store in Room.
- `BlocklistStore`: per-app enable/disable toggles plus per-chat/group matching rules. Matching checks app package and conversation/chat/group identifiers from `EXTRA_CONVERSATION_TITLE`/`EXTRA_TITLE` (and messaging extras where available). Supports allow/block modes and per-app "all chats" vs "selected chats only".
- `NotificationRouter`/`RecentNotificationPicker`: decides which notifications are shown/sent to the bike and TTS; user can pick a recent notification from the phone UI to reply/mark or add its chat to the blocklist. Deduplicates updates to the same notification key.
- `MapsParser`: parses Google Maps navigation notifications (and optionally navigation state) into maneuver text/distance/ETA/turn icon hints; emits normalized navigation events to BLE display builder and TTS. Only local parsing of notification content; no cloud keys required.

### 2.5 Assistant module (`assistant/`)

Responsibilities:
- `AssistantTrigger`: lightweight native Android bridge triggered by `SELECT` long-press (and the Settings "Test Voice Assistant" button / Debug simulated Select hold).
  - Stops/yields `TtsEngine` speech briefly before launching so the assistant microphone does not hear CBSync announcements.
  - Resolves and launches the phone's default voice assistant via `Intent.ACTION_VOICE_COMMAND` with `FLAG_ACTIVITY_NEW_TASK`, falling back to `Intent.ACTION_ASSIST` when no activity resolves.
  - Checks `Settings.canDrawOverlays(context)` (`SYSTEM_ALERT_WINDOW`) and logs when missing; Settings provides an "Allow background assistant launch" shortcut to grant the special permission so Android 14/15 background activity launch restrictions do not block pocket/screen-off triggering.
  - Logs trigger/launch outcome to the shared debug log; no microphone capture, cloud STT, LLM, contacts, SMS, or network code is implemented.
- Notification `RemoteInput` / `ReplyCache` hooks from Session 4 are intentionally left intact for a possible future on-device reply feature, but no Groq/OpenAI/Whisper networking is used.

---

## 3. Shared/data/UI layers

- **Data layer**:
  - `Encrypted DataStore` for the derived bike AES key/session secrets. Keys excluded from logs/backups; never committed.
  - `Room` for per-app/chat blocklist rules and recent notification metadata (bounded; no message bodies).
  - Plain preferences DataStore for non-sensitive app settings (media app mode, spoken navigation, etc.).
  - In-memory `DebugLog` for redacted diagnostic logging.
- **`RideService`**: persistent foreground service; owns BLE connection, `ButtonRouter`, `MediaBridge`/`TtsEngine`, notification listener glue, and `AssistantTrigger`; exposes state flows and binds to Compose UI; handles Android lifecycle, notification channel, Doze/wake-lock/reconnect policy, and graceful teardown.
- **Thin Compose UI**:
  - Connection/pairing debug screen (device scan, status, raw button/telemetry debug log, simulated handlebar buttons).
  - Permissions flow (Bluetooth, Nearby Devices, Notification access / Notification Listener, Location; overlay permission prompt for background assistant launch).
  - Settings: **Media App selector** ("Auto (Active Player)" vs preferred app picked from PackageManager-discovered media apps, with "Show all installed apps" toggle for modded apps such as YouTube Music Morphe), TTS status/test, navigation speech toggle, voice-assistant test + "Allow background assistant launch" overlay prompt, gesture mapping table, debug log export.
  - Blocklist screen with notification-access onboarding, per-app toggles, per-chat rules, and recent notification picker.
- **Threading/concurrency**: Kotlin coroutines + flows; BLE GATT callbacks serialized on a dedicated executor/queue; crypto off main thread; audio/TTS on dedicated dispatchers; Room/DataStore suspend APIs.

---

## 4. Security & privacy constraints

- Clean-room: only protocol behavior and public/standard APIs; no Honda assets/code/strings.
- Never commit APKs, logs, `roadsync-src/`, `ref-scooterlink/`, or keys (`AGENTS.md`).
- Bike AES key stored only in Encrypted DataStore; not in logs, Room, or crash reports.
- Assistant privacy: CBSync does not record audio, run cloud STT/LLM tool-calling, read contacts, or send messages. It only hands off to the phone's user-selected default assistant, which is governed by that assistant's own privacy settings.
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

### Session 5 — Native assistant trigger + v1.0 polish
- Implement lightweight `AssistantTrigger` (no cloud AI/LLM): long-press `SELECT` stops/yields TTS, then launches `ACTION_VOICE_COMMAND` with `FLAG_ACTIVITY_NEW_TASK`, falling back to `ACTION_ASSIST`.
- Handle Android 14/15 background activity launch restrictions: declare/check `SYSTEM_ALERT_WINDOW` (`Settings.canDrawOverlays`) and add a Settings "Allow background assistant launch" prompt plus "Test Voice Assistant".
- Wire long-press Select in the gesture mapping table and Debug simulated Select hold to `AssistantTrigger`; keep Session 4 `RemoteInput`/`ReplyCache` hooks untouched for future use.
- Hardening: permission edge cases, reconnect/error handling, redacted logging, clean `./gradlew assembleDebug`, README, and final `PROGRESS.md`.
- Acceptance: long-press Select or Settings test opens the default phone assistant reliably, TTS is silenced first, fallback intent works, and no Groq/OpenAI/Whisper/network code is present.
