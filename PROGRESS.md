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
