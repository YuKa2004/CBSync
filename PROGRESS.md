# CBSync Progress

## Session 1 — Reverse engineering & specifications (COMPLETE)

### Objective
Reverse-engineer Honda RoadSync APK against PCX 2025 BLE baseline and write `protocol_spec.md`, `ARCHITECTURE.md`, and `PROGRESS.md`. No Android app code in Session 1.

### Completed
- **APK/resources/native inspection**
  - `roadsync.apk` (`com.honda.ms.dm.sab`, 4 dex files) and `roadsync-arm64.apk` inspected.
  - Native arm64 libs extracted to `/tmp/opencode/armlibs/lib/arm64-v8a/`: `libheresdk.so`, `liblanguage_id_l2c_jni.so`, `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`. No BLE/GATT/Honda protocol logic found in native code; HERE SDK contains generic crypto symbols only. BLE/protocol is in Java/Kotlin dex.
  - `jadx -d ./roadsync-src ./roadsync.apk --no-res` already run (exit 3, 438 decompile errors, ~170M sources; heavily obfuscated `defpackage`); decoded resources at `/tmp/opencode/roadsync-res/` (`package="com.honda.ms.dm.sab"`, app name "Honda RoadSync").
- **Baseline comparison**
  - Read `/home/yuka/roadsync-re/ref-scooterlink/docs/PROTOCOL.md` (expected `./ref-scooterlink/` absent from workspace; file ignored by `.gitignore`).
  - Confirmed **Stack A** (`nse`/`hse`/`j1f`, legacy `com.drivemode.sab` runtime) matches baseline: UUIDs (`fre/cre/dre/ere/bre/yqe/are/zqe/rqe/qqe/sre`), RSA-1024 raw modulus handshake, AES-128-ECB-PKCS7 key validation/decrypt, CRC16 reflected table, receipt `npd` parser, assignment result `fe0` parser, button bytes `0x01..0x0A` (`yf0`), assignment end `{0x03}`.
  - Confirmed **Stack B** (`com.honda.sab.gen2` product runtime: `l11`/`x21`/`qq`/`t23`/`u43`/`i4e`/`bbf`) uses different older UUID table (`s7g`: Assignment `0BEC048B...`, DataComm `363BC61C...`, Security `5EEC815B...`, DrivingData `AC69F0A1...`), ECDH secp256r1 + AES/CBC/PKCS5Padding + CRC16 poly `0x8005`, assignment builders (`01` function, `02` colour slot, `03` end), and data-comm commands `01` activateIndicators, `02` projectToWidget, `03` projectToAppScreen, `04` projectToPopup, `06` configureVehicleData.
  - Mapped `rt5` 14-button function enum (UP/DOWN/LEFT/RIGHT/ENTER/MENU_UP/MENU_DOWN × short/long) in Stack B.
- **CB350 H'ness / LCD cluster mapping**
  - `assets/vehicle_name.json`: `MO-1 = H'ness CB350`; `hze` maps `CB350 -> MO-1`, `CB350RS -> MO-8`, `PCX125 -> MO-30`.
  - `ApiV2$MeterType` includes `INDICATOR_NS_TYPE1..4` and TFT types; `ApiV2$MeterGeneration` = `GENERATION_1_0(1)`, `GENERATION_1_5(2)`, `GENERATION_2_0(3)`.
  - `elh.b()`/`gu8`: Gen2 runtime (`GENERATION_2_0`) exposed/selected only when `Gen1RuntimeSwitchRequesterRegistry` is registered and vehicle meter generation is 3. `[INFERRED]` CB350 H'ness LCD is Gen1-era `INDICATOR_NS_TYPE*` using Stack A; exact meter type/series code requires live read/capture.
- **Documentation written**
  - `protocol_spec.md`: labeled `[SEEN]`/`[INFERRED]`/`[UNKNOWN]` findings, both stacks, crypto, UUIDs, buttons, assignment/data-comm packets, baseline differences, exclusions (DFU ignored).
  - `ARCHITECTURE.md`: `RideService` + 5 modules (BLE `BleManager`/`HondaCrypto`/`FrameCodec`; Input `ButtonRouter`; Media `MediaBridge`/`MediaAppSelector`/`TtsEngine`; Notifications `RideNotificationListener`/`BlocklistStore`/`MapsParser`; Voice AI `AudioRecorder`/`LocalParser`/`AiClient`/`ToolExecutor`), data/privacy rules, 5-session build plan.
  - `ARCHITECTURE.md` Media App selector requirement: Settings offers "Auto (Active Player)" (controls active/most-recent `MediaController` via `MediaSessionManager`) or a user-selected preferred app discovered dynamically via `PackageManager` (querying `MediaBrowserService` / `ACTION_MEDIA_BUTTON` receivers) plus a "Show all installed apps" toggle so modded apps like YouTube Music Morphe always appear; if nothing is playing when handlebar Play is pressed, dispatch media play intent to the selected preferred app.
  - `PROGRESS.md`: this file.

### Verified in source (`[SEEN]`)
- Stack A handshake details (`naf`, `aye`, `ba2`, `w2f`, `cr9`, `iaf`) match baseline.
- Stack A connection sequence (`hse`): discover services, subscribe `yqe.a`, request MTU, subscribe `zqe.a` DrivingInfo if present, Setup Assignment service/control + notifications, subscribe `are.a` buttons, send `{0x03}` to `qqe.a`, wait for first meter mode (`pwe.FIRST_METER_MODE_RECEIVED`).
- Stack A button parser (`cse`) decodes single byte `bArr[0]-1` to `yf0`; `vre` logs/forwards; `MODE_SAB`/`MODE_HU` handled in `nse.v`/`tx0`.
- Stack A `fe0` assignment result layout and `npd` receipt layout; statuses `1/11/12/13/0`.
- Stack A vehicle info services/characteristics and `re` enum (`MOTORCYCLE`, `INDICATOR`, `POP_UP_DISPLAY`, `MYSTERY_BOX`, etc.).
- Stack B assignment request bytes, data-comm command framing/bit-packed indicators, and `rt5` button enum.

### Still `[UNKNOWN]` / needs live `btsnoop_hci.log`
- Stack A assignment write builder byte-exact confirmation (APK `xre` failed to decompile; baseline `PROTOCOL.md` supplies expected `01 id function 02`, volume `05|06`, colour `02 id slot RGB`, end `03`).
- Stack A phone-mode request (`0A requestId`) and exact phone/scooter mode switching on wire.
- Idle/keep-alive/heartbeat traffic (`2A19` or custom polling) cadence and payloads.
- CB350 H'ness actual meterType/seriesCode/meterGeneration and confirmation it uses Stack A (not Gen2 switch).
- LCD cluster rendering for navigation arrows/distance, call/message/media indicators, live-screen/live-command packets, MTU/fragmentation behavior, reconnect timings.
- Stack B function notification byte mapping for `rt5` and any volume assignment writes.

### Next: Session 2 checklist — Minimal BLE + handshake + raw button logger app

Exact tasks:
1. Confirm project scaffolding choice (Kotlin + Jetpack Compose, Gradle KTS, min SDK supporting BLE/Compose, application id e.g. `com.cbsync.app`), initialize Android project and build config; ensure `.gitignore` covers build artifacts/secrets.
2. Add permissions flow and manifest: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` (Android 12+), legacy Bluetooth permissions, `ACCESS_FINE_LOCATION` fallback for scan, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, notification permission, microphone/contacts/notification-listener permissions declared for later sessions but requested only when used.
3. Implement Encrypted DataStore wrapper for bike AES key/session state (placeholder until handshake derives key) and settings; no keys in logs.
4. Implement `BleManager`: scan filter by Stack A service UUIDs (`592C1017...`, `8536E103...`, `F0746E98...`, `4D87B1EA...`), connect GATT, discover services/characteristics, request MTU, enable notifications on `yqe.a`/`zqe.a`/`qqe.a`/`are.a`, serialized operation queue, disconnect/reconnect handling, raw hex logging.
5. Implement `HondaCrypto`: RSA-1024 keypair generation, write `0x02 || unsigned modulus` to Security ControlPoint `4fa28b27...`, read/decrypt response `RSA/ECB/NoPadding`, split padding/key/CRC, verify CRC16 reflected table, encrypt `{0x03}||CRC16_LE` with AES-128-ECB-PKCS7, write `0x01 0x00 || ct`, validate returned status `0x01` + LE counter, derive/store AES key securely.
6. Implement Stack A receipt parser (`[id, reqLo, reqHi, status, errorPos?]`) and assignment result parser (`fe0`), log decoded receipts and results; include vehicle info/device info reads (`sre.a` chars and Device Information service) and display model/series/meter info.
7. Implement Stack A button parsing: subscribe Button/Function Source `6c060578...`, map `0x01..0x0A` via `yf0` names, handle MODE_SAB/MODE_HU events; show live list of raw bytes + decoded button presses on debug screen and persist/share log.
8. Add a minimal Compose UI: scan/connect/disconnect controls, connection/handshake status stepper, device/vehicle info card, live button/raw frame log, permissions status, "export debug log" (redacted, local only).
9. Add foreground `RideService` stub hosting BLE connection so logging continues while app backgrounded; notification channel.
10. Verify on real CB350 H'ness or emulator where possible: build clean, scan/connect, handshake completes, buttons decode correctly, log captures; if live bike available, capture `btsnoop_hci.log` (Android Developer options Bluetooth HCI snoop) and inspect to resolve Session 1 unknowns before Session 3.
11. Update `PROGRESS.md` with Session 2 built/verified/next status; do not commit APKs/logs/`roadsync-src/`/`ref-scooterlink/`/keys; do not push.

### Workspace state
- Files added: `protocol_spec.md`, `ARCHITECTURE.md`, `PROGRESS.md` (committed as Session 1 docs).
- No app code written yet; no pushes.

---

## Session 2 — Minimal BLE + handshake + raw button logger app (BUILT, pending live-bike verification)

### Environment setup
- Downloaded Android command-line tools to `~/Android/Sdk/cmdline-tools/latest` (no sudo).
- Accepted SDK licenses and installed `platform-tools`, `platforms;android-35`, `build-tools;35.0.0` (AGP also auto-installed `build-tools;34.0.0`).
- `local.properties` written with `sdk.dir=/home/yuka/Android/Sdk` (gitignored).
- Build uses JDK 17 (`/usr/lib/jvm/java-17-openjdk`) because the system default is JDK 27; `org.gradle.java.home` is set locally in `~/.gradle/gradle.properties` (not committed) so the repo stays portable.

### Built (Session 2 scope only)
- **Project scaffolding**: Kotlin + Jetpack Compose (Material 3), Gradle wrapper (8.9), AGP 8.7.3, Kotlin 2.0.21, `applicationId`/namespace `com.cbsync.app`, `minSdk 31`, `targetSdk 35`, `compileSdk 35`.
- **Manifest/permissions**: runtime `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT`, `ACCESS_FINE_LOCATION` scan fallback, legacy Bluetooth permissions (maxSdk 30), `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`; `RECORD_AUDIO`/`READ_CONTACTS` declared only for later sessions. No notification-listener service, media/TTS, blocklist, or voice code.
- **`data/SecureStore.kt`**: Encrypted DataStore using an Android Keystore AES-256-GCM master key; stores encrypted bike AES-128 key and last device address. Bike key is never logged; only ciphertext is on disk.
- **`ble/FrameCodec.kt`**: Stack A UUIDs (Security/Data comm/Assignment/Vehicle Info + full Vehicle Info char UUIDs, standard DIS, Battery 2A19, CCCD) and scan UUID list; button enum `0x01..0x0A` (`PREVIOUS`..`MODE_HU`); receipt parser; assignment result parser; status labels; builders for function, volume, colour-slot, end-assignment (`03`), and phone-mode (`0A || requestId LE`) writes. No DFU/firmware UUIDs or commands.
- **`ble/HondaCrypto.kt`**: RSA-1024 (e=65537) key generation, `02 || unsigned modulus` builder, raw RSA response decrypt/split (`padding[0..110)`, key `[110..126)`, CRC `[126..128)`), reflected CRC-16/ARC (`0xA001`, LE), `03 || CRC16_LE(03)` AES-128-ECB-PKCS7 validation write (`01 00 || ct`), validation response decrypt/status `01` + LE counter parse.
- **`ble/BleManager.kt`**: service-UUID-filtered BLE scan (12s), GATT connect/discover, MTU 512 request, serialized GATT operation queue with timeouts, Stack A setup order (security status/read RSA pair or stored-key validation, Data/Assignment/Button/Battery subscriptions, function assignment writes + end `03`, Vehicle Info/DIS reads, phone-mode request), notification decoding/logging, 15s keep-alive (`Security.Status` read), exponential-backoff reconnect, manual disconnect, Forget Bike (clears key/address; no hidden `removeBond` API), raw hex logs with crypto key material redacted.
- **`input/ButtonRouter.kt`**: gesture detection over raw `0x01..0x0A` notifications using the baseline's auto-repeat behavior: single burst -> `SHORT_PRESS`, two merged presses -> `DOUBLE_TAP`, auto-repeat/held duration -> `LONG_PRESS` (emitted once).
- **`service/RideService.kt`**: foreground service (`connectedDevice`) hosting `BleManager` + `ButtonRouter`, notification channel/status updates; started only after BLE permissions are granted (Android 14 connectedDevice FGS prerequisite), bindable before that.
- **`ui/DebugScreen.kt` + `MainActivity.kt`**: Compose debug screen with Scan/Stop Scan, Connect, Forget Bike buttons (permission flow with pending action), live BLE state, permissions status, scan-result selector, vehicle/device info card, battery/phone-mode status, scrolling raw hex + decoded button/receipt log, Copy Log and Clear buttons. `RideService` is bound via `LocalBinder`.

### Verified
- `./gradlew assembleDebug` — **BUILD SUCCESSFUL** (with JDK 17 via local `~/.gradle/gradle.properties`).
- APK produced: `app/build/outputs/apk/debug/app-debug.apk` (~25 MB).
- No APK/log/`roadsync-src/`/`ref-scooterlink/`/keys staged or committed.

### Not yet verified / known notes
- No live CB350 H'ness or Android device available in this environment: scan/connect/handshake/assignment/button logging are implemented against Session 1 spec but **not hardware-tested**.
- Stack A assignment write builder is implemented from baseline layout (`01 id function 02`, volume/colour/end) — exact bike acceptance pending live test.
- Phone-mode request is sent automatically once ~300 ms after `Ready` (baseline-documented flow); confirm on bike and capture `btsnoop_hci.log` for idle/keep-alive timing, LCD cluster packets, and assignment byte-exactness.
- ButtonRouter long/double detection assumes raw notification bursts/auto-repeat; verify real repeat cadence and adjust `longPressMs`/`repeatGapMaxMs` if needed.
- Session 2 explicitly excludes TTS, MediaBridge, NotificationListener, Blocklist, Voice AI, and DFU.

### Next: Session 3
- Per `ARCHITECTURE.md`: flesh out `RideService` state machine/event bus, full ButtonRouter focus stack, `MediaBridge`/`MediaAppSelector`, `TtsEngine` with ducking, and verified display-indicator updates.
- If a live bike is available, first capture `btsnoop_hci.log` and verify Session 2 end-to-end (pairing, validation, assignments, buttons decoded, vehicle info) before adding media/TTS.
- Wait for user confirmation of Session 2 build/behavior before staging/committing; do not push automatically.

---

## Session 3 — MediaBridge + TtsEngine + Settings UI + simulated handlebar buttons (BUILT, pending device verification)

Scope kept to Module 3 (`MediaBridge` + `TtsEngine`), its Settings UI, and debug simulated handlebar test buttons. NotificationListener, Blocklist, and Voice AI were intentionally **not** implemented.

### Built
- **`data/SettingsStore.kt`**: plain DataStore preferences (`media_app_mode`, `preferred_media_package`, `media_show_all_apps`) exposed as `StateFlow<AppSettings>`.
- **`media/MediaAppSelector.kt`**: dynamic media app discovery via `PackageManager.queryIntentServices` for `MediaBrowserService.SERVICE_INTERFACE`, `queryBroadcastReceivers` for `ACTION_MEDIA_BUTTON`, and optional launcher query when "Show all installed apps" is enabled (so modded apps like YouTube Music Morphe appear). Manifest `<queries>` added for all three intents.
- **`media/MediaBridge.kt`**:
  - Uses `MediaSessionManager` + `MediaController` callback tracking with `StateFlow<MediaState>` (active app/track/playback/volume/session count).
  - **Auto (Active Player)** mode: prefers the playing session, then most-recent/last-active package.
  - **Preferred App** mode: selects the controller for the chosen package; if no active session, dispatches `ACTION_MEDIA_BUTTON` play/next/previous broadcast key to that package, and launches its launch intent when it has no media button receiver (explicit play broadcast when it does). Auto mode falls back to last active, then configured preferred package.
  - Transport controls: play/pause, next, previous; volume up/down/mute via `AudioManager.STREAM_MUSIC`.
  - Notification-access check via `Settings.Secure` enabled listeners. `service/MediaSessionAccessService.kt` is an **empty** `NotificationListenerService` permission anchor solely required by `MediaSessionManager.getActiveSessions()`; it contains no notification handling (Session 4).
  - Settings UI prompts to open Android notification-listener access with detail-screen intent and list fallback.
- **`media/TtsEngine.kt`**:
  - Sherpa-ONNX offline TTS integration via reflection against official runtime API; discovers Piper/VITS (`model.onnx` + `tokens.txt` [+ `espeak-ng-data`, `lexicon.txt`]) and Kokoro (`voices.bin`) model folders from `Context.getExternalFilesDir("tts")` and `filesDir/tts`. Model weights are **not** bundled in the repo.
  - Official runtime AAR fetched to `app/libs/sherpa-onnx-2.0.4.aar` (~56 MB, runtime/JNI only; no model weights). The AAR is gitignored (`app/libs/*.aar`) and a Gradle task `downloadSherpaOnnx` wired before `preBuild` downloads it from the official GitHub release URL if missing, so fresh clones build cleanly (`useLegacyPackaging = true` keeps debug APK ~86 MB). Reflection API verified against AAR `javap` signatures (`OfflineTtsConfig`, `OfflineTtsModelConfig`, VITS/Kokoro configs, `OfflineTts(AssetManager, Config)`, `generate(String, int, float)`, `GeneratedAudio.getSamples/getSampleRate`).
  - In-app `StateFlow<TtsStatus>` reports backend, model installed/type/folder, Sherpa runtime availability, Android TTS readiness, speaking state, and last error.
  - Automatic fallback to Android `TextToSpeech` when no ONNX model is installed or Sherpa init/playback fails.
  - Requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` through `AudioFocusRequest` with speech `AudioAttributes`, plays generated PCM via `AudioTrack` or Android TTS, and releases audio focus on completion/cancel/stop.
- **`input/GestureMapping.kt`**: maps `ButtonRouter` gestures to `GestureAction` and exposes the same rows displayed in Settings:
  - Select: short play/pause; double next; long speak test announcement
  - Up: short volume up; double next; long volume up
  - Back: short previous; double play/pause; long stop announcement
  - Down: short volume down; double previous; long toggle mute
  - Bike Previous/Next/Volume-Mute mapped as documented in Settings; Menu/Mode bytes remain no-op for now.
- **`service/RideService.kt`**: owns `SettingsStore`, `MediaAppSelector`, `MediaBridge`, `TtsEngine`; collects `ButtonRouter.events`, logs gesture + action, routes actions to media/TTS; closes/shuts down on destroy.
- **Compose UI**:
  - `MainActivity.kt` adds Debug / Settings tabs.
  - `ui/SettingsScreen.kt`: Media App card (access status + prompt, mode radios, active player/track/volume, "Show all installed apps" toggle, app list with package + source tags, refresh), TTS card (status indicator, model search path guidance, **Speak Test Announcement**, Stop, Refresh Model Status), and Current Gesture Mapping card.
  - `ui/DebugScreen.kt`: 4 simulated handlebar buttons (`Up`, `Down`, `Back`, `Select`) using real press/hold pointer handling: quick tap -> single raw opcode, two taps -> double, hold -> repeated raw opcodes triggering `LONG_PRESS`; they call `service.buttonRouter.onRawOpcode()` directly.

### Verified
- `./gradlew clean assembleDebug` after deleting `app/libs/sherpa-onnx-2.0.4.aar` — **BUILD SUCCESSFUL** (JDK 17); `downloadSherpaOnnx` fetched the AAR from the official v2.0.4 GitHub release URL, confirming fresh-clone builds work.
- APK produced: `app/build/outputs/apk/debug/app-debug.apk` (~86 MB, includes Sherpa-ONNX native runtimes).
- `app/libs/*.aar` ignored by git; no `.apk`, `.aar`, `.log`, `local.properties`, or `roadsync-src/` files committed.

### Not yet verified / known notes
- No Android device/emulator available in this environment: MediaSession control, notification-access prompt, TTS audio focus/ducking, and simulated handlebar gestures are **not runtime-tested**.
- No ONNX voice model installed in the workspace/device, so Sherpa playback path is not exercised; default runtime path is the Android `TextToSpeech` fallback. To test Sherpa, place a Piper/Kokoro model folder under `Android/data/com.cbsync.app/files/tts/` (or app internal `files/tts/`) and press "Refresh Model Status".
- `MediaSessionAccessService` exists only as the enabled-listener component required for `getActiveSessions`; Session 4 should extend/replace it with real notification handling.
- `RideService` broader state machine/event bus, verified display-indicator BLE packets, Notifications/Blocklist/Maps, and Voice AI remain for later sessions.
- No files staged/committed; no push.

---

## Session 4 — Notifications + Blocklist + Recent Picker + Google Maps Nav parser (BUILT, pending device verification)

Scope kept to Module 4 only. Voice AI (Groq/Whisper/LLM, PTT capture, ToolExecutor) was intentionally **not** implemented.

### Built
- **Single NotificationListenerService**: removed `service/MediaSessionAccessService.kt`; added `notifications/RideNotificationListener.kt` and replaced the manifest entry so `AndroidManifest.xml` has exactly one `NotificationListenerService`. `MediaBridge` and notification-access settings now reference `RideNotificationListener`, preserving `MediaSessionManager.getActiveSessions()` compatibility. `MediaBridge.hasNotificationAccess()` now requires the exact `RideNotificationListener` component (old Session 3 component won't count).
- **Room persistence** (`build.gradle.kts` + root: Room 2.6.1 + KSP `2.0.21-1.0.28`):
  - `notifications/BlocklistDatabase.kt`: `AppRuleEntity` (package, label, enabled), `BlockedChatEntity` (id, package scope or global, conversation name, EXACT/CONTAINS match type, unique index), `RecentNotificationEntity` (package, conversation title, timestamp — **no message body**), DAO with transactional recent-buffer dedupe/trim to last 30, and `BlocklistDatabase` singleton (`blocklist.db`).
  - `notifications/BlocklistStore.kt`: process-wide singleton backed by Room with `StateFlow` app rules / blocked chats / recent notifications, suspended seed of defaults (`com.whatsapp` → WhatsApp, `com.discord` → Discord, enabled), user app add with package label resolution, enable/disable app, add/delete blocked chat rules, case-insensitive EXACT or CONTAINS matching, and metadata-only recent recording.
- **Filtering & alert pipeline** (`notifications/NotificationProcessor.kt`, `NotificationModels.kt`, `RideNotificationListener.kt`):
  - Ignores self-posted, `FLAG_ONGOING_EVENT`, and `FLAG_GROUP_SUMMARY` notifications (except Google Maps navigation handled first because nav notifications are ongoing).
  - Extracts sender/group/title/message from `EXTRA_CONVERSATION_TITLE`, `EXTRA_TITLE`, `EXTRA_TEXT`/`EXTRA_BIG_TEXT`, and `MessagingStyle` message bundles; deduplicates repeated updates by notification key + visible-content signature.
  - Drops notifications from disabled apps or blocked chat/group rules silently (redacted debug-log note only).
  - Stores allowed incoming notifications in the recent buffer, emits `NotificationAlert` via process-wide `NotificationBus`, and shares `DebugLog.shared` with `RideService`/UI.
  - Caches direct-reply `RemoteInput` + `PendingIntent` actions in memory in `ReplyCache` keyed by package + chat title (and notification key) for Session 5 Voice AI replies.
  - `NotificationAnnouncementQueue`: serialized TTS announcements with 4 s global / 12 s per-chat cooldowns; `RideService` builds spoken text ("Message from …") and calls `TtsEngine.speak()`.
  - Exposes `BleManager.forwardClusterAlert()` / `forwardNavigationUpdate()` hooks. Unverified LCD payload bytes are isolated in `ble/UnverifiedLcdFrames.kt` behind `ENABLED = false` (placeholder builders return null and only log until a live CB350 capture verifies the frames).
- **Google Maps turn-by-turn parser** (`notifications/MapsNavParser.kt`):
  - Local-only parsing of `com.google.android.apps.maps` navigation notifications (title/text/big-text/sub-text/summary/info/text lines), distance extraction + metre conversion (`m`, `km`, `mi`, `ft`, `yd`), road extraction (`onto`, `on`, `toward(s)`, `via`), maneuver text cleanup, and mapping to `NavManeuver` enum (straight, turn/slight/sharp/keep left/right, U-turn, roundabout, merge, exit, depart, arrive, unknown).
  - Deduplicates identical nav updates, logs `MAPS` entries to the Debug screen, forwards to `BleManager` (unverified frame flag), and optionally speaks `spokenText` when the new **Speak Google Maps directions** setting is enabled (`SettingsStore.spokenNavigationEnabled`, toggle added in Settings).
- **Compose UI**:
  - `MainActivity.kt` adds a third **Blocklist** tab.
  - `ui/BlocklistScreen.kt`: notification-access status + onboarding shortcut; app toggles (seeded WhatsApp/Discord + add package input); manual blocked chat/group input with Exact/Contains selector + list with Delete buttons; **Recent Notifications** list (last 30 metadata-only entries) with one-tap **Block** buttons and Clear.

### Verified
- `./gradlew assembleDebug` — **BUILD SUCCESSFUL** (JDK 17, Room/KSP resolved and KSP generated DAO code).
- APK produced: `app/build/outputs/apk/debug/app-debug.apk`.
- No `.apk`, `.log`, keys, `roadsync-src/`, or `ref-scooterlink/` staged/committed (none staged; no commit made).

### Not yet verified / known notes
- No Android device/emulator available in this environment: real WhatsApp/Discord/Maps notification shapes, notification-access re-grant after replacing the listener component, TTS announcements/cooldowns, reply-cache handles, and recent-picker behavior are **not runtime-tested**.
- Users upgrading from Session 3 must re-enable notification access for the new `RideNotificationListener` component because the old `MediaSessionAccessService` component was removed.
- Google Maps parser is built from standard title/text/extras patterns; verify against the installed Maps version and adjust patterns if needed. Spoken nav is off by default.
- Unverified LCD cluster alert/navigation frames remain disabled (`UnverifiedLcdFrames.ENABLED = false`) pending live `btsnoop_hci.log` capture.
- Voice AI (Groq/Whisper/LLM, PTT recording, LocalParser, ToolExecutor) remains for Session 5; no files staged/committed and no push.

---

## Session 5 — Native AssistantTrigger + v1.0 polish (BUILT, pending device verification)

The planned Groq/Whisper/LLM Voice AI module was intentionally replaced with a lightweight native Android assistant trigger. No Groq, OpenAI, Whisper, or other cloud AI/network code exists in the app. Session 4's `RemoteInput`/`ReplyCache` hooks remain untouched for future use.

### Built
- **`assistant/AssistantTrigger.kt`** (new package `com.cbsync.app.assistant`):
  - Stops/yields `TtsEngine` (150 ms yield) before launching so the assistant mic does not hear CBSync announcements.
  - Resolves and launches default voice assistant via `Intent.ACTION_VOICE_COMMAND` with `FLAG_ACTIVITY_NEW_TASK`, falling back to `Intent.ACTION_ASSIST` when no activity matches; logs outcome (including no-handler / launch failure) to the shared debug log.
  - Checks `Settings.canDrawOverlays(context)` (`SYSTEM_ALERT_WINDOW`) and logs a warning when missing; exposes `hasOverlayPermission()`, `isAssistantAvailable()`, and `openOverlaySettings()`.
- **Manifest**: added `SYSTEM_ALERT_WINDOW` permission and `<queries>` entries for `android.intent.action.VOICE_COMMAND` and `android.intent.action.ASSIST`.
- **Gesture mapping / wiring**:
  - Added `GestureAction.TRIGGER_ASSISTANT("Trigger voice assistant")`; mapped **Select long-press** to it in `GestureMapping.actionFor` and in the Settings gesture table.
  - `RideService` owns `AssistantTrigger` and routes `TRIGGER_ASSISTANT` actions to it; Debug screen's simulated Select hold already emits repeated SELECT opcodes through `ButtonRouter`, now triggering the assistant on long-press (comment added documenting this).
- **Settings UI** (`ui/SettingsScreen.kt`): new **Voice Assistant** card with background-launch (`Draw over other apps`) status, default-assistant availability status, explanation text, **Test Voice Assistant** button, **Allow background assistant launch** button opening the system overlay permission screen, and refresh; status refreshes on resume.
- **Docs & release hygiene**:
  - `ARCHITECTURE.md` Module 5 and Session 5 plan updated from Voice AI/Groq/LLM to native `AssistantTrigger`; data layer/security/privacy/UI notes updated accordingly.
  - Added `README.md` for `YuKa2004/CBSync` with features, gesture table, build instructions (`./gradlew assembleDebug`), permissions, privacy notes, and non-affiliation/road-safety disclaimers.

### Verified
- `./gradlew assembleDebug` — **BUILD SUCCESSFUL** (JDK 17); APK produced at `app/build/outputs/apk/debug/app-debug.apk`.
- `git status` checked: no `.apk`, `.aar`, `.log`, `local.properties`, or `roadsync-src/` files tracked; only project source/docs/README changes remain unstaged.
- No files staged/committed; no push.

### Not yet verified / known notes
- No Android device/emulator in this environment: real assistant launch (`ACTION_VOICE_COMMAND`/`ACTION_ASSIST`), TTS yield timing, and Android 14/15 background-launch behavior with/without `SYSTEM_ALERT_WINDOW` are **not runtime-tested**.
- Assistant availability depends on the phone having a default assistant configured (Gemini / Google Assistant etc.); if neither intent resolves, CBSync logs the failure and does nothing else.
- Overlay permission is special access (`ACTION_MANAGE_OVERLAY_PERMISSION`), granted/revoked by the user in system settings; the Settings button labels it "Allow background assistant launch".
- No live-bike verification has been possible in this environment; BLE/handshake/button/display verification remains pending hardware testing.

---

## Session 6 — Live CB350 H'ness MODE_SAB debugging + BLE/logging hardening (LIVE-VERIFIED on hardware)

### Root cause found in decompiled Stack A code
- `e39.i()` builds the Data.ControlPoint phone-screen request as **2 bytes**: `0A || requestId` where `requestId` is a single byte (`lsj.k` incremented and masked with `0xFF`). The app was sending 3 bytes `0A || reqLo || reqHi` (first write `0A 00 01`).
- `npd` parses receipts as 3 or 4 bytes: `[command, requestId (1 byte), status, optional errorPos]`; it rejects anything outside 3–4 bytes. `nse.f()` maps status `11` = Invalid Command and status `12` = Invalid Parameters with `errorPos`.
- Therefore the live receipt `0A 00 0C 01` was command `0A`, requestId `00`, status `0x0C` (12 = Invalid Parameters), errorPos `01` — the extra third request byte was rejected at position 1. The app had mis-parsed it as requestId `0x0C00`, status `1` (OK), masking the failure.

### Assignment / capability findings
- `gse.java` always registers **VOLUME_UP (0x05)** and **VOLUME_DOWN (0x06)** assignment writes in both capability branches (`{01, id_lo, id_hi, 05|06, 01, 07, 80|81, 00}`), before the function assignments. The app had omitted them; now added (IDs follow volume then functions, ending with `03`).
- The `gse` branch only checks vehicle type (`qre`) and series model (`mre`, excluded list includes `03F5`/`0365` etc. for `F5 03` live series code); it does **not** use `switchType` (`ore`) or `displayCapability` (`kre`). No extra init is required for `switchType=00` / `displayCapability=01`; for CB350 `z=false`, official also skips colour slots.

### Built / changed
- **`ble/FrameCodec.kt`**: `buildPhoneModeRequest()` now sends exact 2-byte `0A || requestId`; `parseReceipt()` now uses 1-byte requestId and 3–4 byte layout `[command, requestId, status, errorPos?]`.
- **`ble/BleManager.kt`**:
  - Phone request ID is now an 8-bit rolling counter (`0..255`).
  - Added VOLUME_UP/VOLUME_DOWN assignment writes before function assignments.
  - Added connect guard (`connectLock`/`connectInProgress`) rejecting overlapping `connect()`/reconnect attempts while a connection is transitioning; allows intentional reconnect from Ready.
  - Added uniform `RX RAW <short-uuid> <hex>` log line for every incoming notification on every subscribed characteristic.
  - Updates `PhoneMode` from `MODE_SAB`/`MODE_HU` button notifications.
- **`MainActivity.kt`**: binds `RideService` in `onCreate` and unbinds in `onDestroy` (instead of unbinding in `onStop`), preventing service recreation and repeated `[TTS]`/`[MEDIA]` init logs when resuming without an FGS-started service.

### Verified
- `./gradlew assembleDebug` — **BUILD SUCCESSFUL** (JDK 17); APK at `app/build/outputs/apk/debug/app-debug.apk`.
- **Live hardware (CB350 H'ness)**:
  - Stack A pairing (RSA-1024 key exchange + AES-128 key validation) completes successfully, and subsequent reconnects reuse the stored key.
  - `MODE_SAB` activation works after the corrected 2-byte `0A || requestId` phone-mode request.
  - All 4 physical CB350 H'ness handlebar keys are live-verified end-to-end: **PREVIOUS**, **NEXT**, **BACK**, and **SELECT**.

### Next
- Remaining live verification: LCD/display frames, volume up/down button forwarding, and other physical controls not on this CB350 handlebar cluster.

---

## Session 6 — Battery-efficient auto-connect, dual-device, input determinism & Material You UI (BUILT, pending device verification)

### Built
- **CompanionDeviceManager auto-connect (zero-drain background wake)**:
  - `companion/BikeCompanionManager.kt`: manages CDM association state (`StateFlow<CompanionState>`), API 33+ `associate(request, executor, callback)` with `onAssociationPending`/`onAssociationCreated` consent flow, API 31–32 legacy `associate(request, callback, handler)` fallback, `myAssociations`/`associations` reading with uppercase MAC normalization, `startObservingDevicePresence` only for the saved/associated bike while Auto-Connect is enabled, `stopObservingDevicePresence` when disabled, and `forget()` via association ID (`disassociate(int)` on API 33+) or legacy MAC fallback. If CDM is unavailable or association is declined, normal BLE scan/connect remains the fallback.
  - `companion/BikePresenceService.kt`: `CompanionDeviceService` using the API 31+ `onDeviceAppeared(String)` callback (API 33+ default `AssociationInfo` overload delegates to it); starts `RideService` with `ACTION_BIKE_APPEARED` + address via `ContextCompat.startForegroundService` so the service can be woken from the background.
  - `AndroidManifest.xml`: added `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`, optional `android.software.companion_device_setup` feature, and the `BikePresenceService` declaration (`BIND_COMPANION_DEVICE_SERVICE`, `android.companion.CompanionDeviceService` intent filter).
  - `RideService`: auto-connects on service start and on bike-presence wake when Auto-Connect is enabled; waits for the persisted settings snapshot before acting. Association itself is initiated from Settings (Activity) because CDM consent requires launching the system `IntentSender` via `StartIntentSenderForResult`; `RideService` never tries to launch the consent UI from a service.
  - Auto-sleep: when the bike leaves `Ready` and stays disconnected (`Reconnecting`/`Disconnected`/`Error`), a timer arms once from the start of the disconnection episode (not reset by intermediate reconnect attempts) and gives reconnect attempts until the deadline. On expiry `RideService` closes the BLE manager, stops foreground, and `stopSelf()`s cleanly. `BleManager.close()` resets connected state, battery, phone mode, and vehicle info to `Idle`. Manual connect cancels the pending timer. Default 60 s, configurable 15–3600 s (Settings chips 30 s / 1 min / 2 min / 5 min).
- **Dual-device bike + headset**:
  - `media/HeadsetMonitor.kt`: event-driven `AudioManager.registerAudioDeviceCallback()` monitor (`StateFlow<HeadsetState>`) tracking A2DP, SCO, BLE headset/speaker, hearing aid, USB, and wired outputs (name + connected state). No polling loop; unregisters on service destroy.
  - `SettingsStore`: added `spokenAlertsEnabled` (default true), `speakAlertsOnlyWithHeadset` (default true), `autoResumeMusicOnConnect` (default false), `autoConnectEnabled` (default true), `autoSleepTimeoutSec` (default 60), plus a `loaded` StateFlow for first-snapshot gating.
  - `RideService`: spoken alerts and navigation announcements are suppressed when disabled or when "Speak alerts only when headset connected" is ON and no headset is attached. Auto-resume arms on the transition to Bike Ready + Headset connected and calls new `MediaBridge.play()` only when enabled. Existing `TtsEngine` `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` + `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` behavior is preserved.
- **Input/QoL determinism**:
  - `ButtonRouter`: buttons without a mapped double-tap action emit `SHORT_PRESS` immediately on arrival while merging repeats for `LONG_PRESS`; double-tap buttons wait a tight 250 ms idle window; long-press threshold/repeat handling preserved. Removed the 500 ms release-silence delay.
  - `GestureMapping`: added `STOP_TTS_OR_MUTE`; Back short-press now stops active TTS or toggles mute (removing the duplicate previous-track mapping shared with Previous). Previous/Next/Select short actions unchanged.
  - Startup log dedupe: `DebugLog.addOnce(key, tag, message)`; `MediaBridge` uses a single settings collector (removed duplicate init `refresh()`), and repeated no-session/status media fallback lines plus TTS init/model lines are logged once.
- **Material You UI**:
  - `ui/Theme.kt`: `CBSyncTheme` uses Material 3 dynamic dark/light color schemes from the system wallpaper (API 31+ / minSdk 31) following system theme, with a clean teal fallback palette if dynamic color is disabled.
  - `MainActivity`: `enableEdgeToEdge()`, bottom `NavigationBar` with **Ride**, **Blocklist**, **Settings** tabs; Settings links to a dedicated Developer / BLE Debug screen with a top app bar and back handling.
  - `ui/RideScreen.kt`: new home screen with bike status (battery, phone mode), headset status, primary connect/scan/disconnect card, scan results, now-playing controls, active navigation card, quick toggles, and vehicle identity.
  - `ui/SettingsScreen.kt`: regrouped cards including Dual-Device & Auto-Connect (headset, alert-only-with-headset, auto-resume, Auto-Connect + CDM association launcher, auto-sleep timeout chips), Permissions Health Check, gesture mapping, assistant, media/TTS, and Developer / BLE Debug link.
  - `ui/DebugScreen.kt`: restyled and moved raw HEX log, BLE diagnostics, vehicle info, scan/connect, and simulated handlebar buttons into the dedicated Developer screen (scrollable, reachable only from Settings).
  - Shared `ui/Components.kt` and `ui/PermissionUtils.kt`; added `androidx.compose.material:material-icons-core` for navigation icons.

### Verified
- `./gradlew assembleDebug --console=plain` — **BUILD SUCCESSFUL** (JDK 17); APK at `app/build/outputs/apk/debug/app-debug.apk`. Only existing deprecation warnings remain.
- `./gradlew lintDebug` was run for API-level checking: no `NewApi` issues in the new companion code after API guards/`@RequiresApi(TIRAMISU)` (lint still reports pre-existing `MissingPermission`/`ProduceState`/manifest errors unrelated to this session).
- No live Android device/emulator available in this environment: CDM consent/background wake, auto-sleep timing, headset callback/auto-resume, gesture timing, and the new Compose UI are **not runtime-tested**.
- `git status` checked: no `.apk`, `.aar`, `.log`, `local.properties`, or `roadsync-src/` staged/tracked; changes left unstaged, no commit, no push.

### Next
- Live-test on CB350 H'ness + Android phone: associate bike via Settings CDM prompt, verify background wake when bike powers on, verify 60 s auto-sleep, headset TTS gating/auto-resume, Back short stop-TTS/mute, and 250 ms double-tap/long-press behavior. Re-verify Stack A handshake, 2-byte phone-mode request, assignments, and handlebar buttons remain intact.
