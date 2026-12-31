# CBSync

CBSync is a standalone Android companion app for the Honda CB350 H'ness LCD cluster. It implements a cleaned-room subset of the verified Honda RoadSync BLE protocol (Stack A) alongside local media controls, text-to-speech announcements, notification filtering, Google Maps navigation parsing, and a native voice-assistant trigger.

> **Non-affiliation:** CBSync is an independent community project and is **not affiliated with, endorsed by, or sponsored by Honda Motor Co., Ltd., Honda Motorcycle & Scooter India, or any Honda subsidiary.** "Honda", "RoadSync", "CB350", and "H'ness" are trademarks of their respective owners and are used only for descriptive compatibility reference. No Honda proprietary code, assets, strings, or firmware/DFU functionality are included.

> **Road safety:** Do not interact with your phone while riding. Set up, pair, grant permissions, and test CBSync while parked in a safe location before riding. Keep your eyes on the road and follow all local traffic laws. The rider is solely responsible for safe operation of the motorcycle and phone. Never rely on notification readouts or voice features in place of proper attention to riding.

---

## Features

- **BLE connection & handshake** — scans for the bike by Stack A service UUIDs, performs the RSA-1024 / AES-128-ECB handshake, stores the bike key encrypted on-device, reads vehicle/device info, and keeps the connection alive in a foreground service.
- **Handlebar buttons & gestures** — decodes `0x01..0x0A` button notifications into short press, double tap, and long press. Buttons without a double-tap action fire their short press immediately; double-tap buttons use a tight 250 ms window.
- **Battery-efficient auto-connect** — optional `CompanionDeviceManager` association wakes CBSync when `HONDA BTU` powers on, even from the background. Falls back to normal BLE scan/connect if association is unavailable or declined. An Auto-sleep timeout stops the foreground ride service after the bike stays disconnected (default 60 s, configurable in Settings).
- **Dual-device bike + headset** — event-driven headset monitoring via `AudioManager` (no polling). Optional settings: "Speak alerts only when headset connected" (default ON) and "Auto-resume music when Bike + Headset connect" (default OFF).
- **Media control** — play/pause, next/previous, volume/mute via `MediaSessionManager`; supports "Auto (Active Player)" or a preferred app selected from installed media apps (including an option to show all installed apps). Volume, function assignments, and the live-verified 2-byte phone-mode request are preserved.
- **Local TTS announcements** — optional Sherpa-ONNX offline neural TTS (Piper/Kokoro model supplied by the user) with automatic fallback to Android `TextToSpeech`; requests transient audio focus so media ducks during speech.
- **Notifications & blocklist** — captures allowed notifications through a single `NotificationListenerService`, announces them via TTS with cooldowns, stores metadata-only recent notifications, and blocks apps or specific chats/groups. `RemoteInput` reply hooks are cached in memory for potential future use.
- **Google Maps navigation** — parses turn-by-turn navigation notifications locally (maneuver, distance, road) and optionally speaks them.
- **Voice assistant trigger** — long-press **Select** on the handlebar stops current speech and launches the phone's default assistant (Gemini / Google Assistant) via `ACTION_VOICE_COMMAND`, with `ACTION_ASSIST` fallback. No cloud AI, speech recording, or LLM networking is used.
- **Material You UI** — edge-to-edge Material 3 design with dynamic system color (clean fallback palette) and bottom navigation tabs: **Ride**, **Blocklist**, and **Settings**.
- **Developer / BLE Debug screen** — reachable from Settings; contains live BLE diagnostics, scan/connect controls, vehicle info, the raw HEX log with copy/clear, and simulated handlebar buttons (including hold Select to trigger the assistant).

### Default gesture mapping

| Control | Short press | Double tap | Long press |
|---|---|---|---|
| Select | Play / Pause | Next track | Trigger voice assistant |
| Up | Volume up | Next track | Volume up |
| Back | Stop TTS / Mute (stops active speech, otherwise toggles mute) | Play / Pause | Stop announcement |
| Down | Volume down | Previous track | Toggle mute |
| Previous (bike) | Previous track | Volume down | Stop announcement |
| Next (bike) | Next track | Volume up | Toggle mute |
| Volume Mute (bike) | Toggle mute | Play / Pause | Toggle mute |

---

## Build

Requirements:

- JDK 17 (Android Studio's embedded JDK or a local JDK 17)
- Android SDK with platform 35 and build-tools 35 (set `sdk.dir` in a local, gitignored `local.properties`)

Build the debug APK:

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Notes:

- Gradle downloads the Sherpa-ONNX runtime AAR (`app/libs/sherpa-onnx-2.0.4.aar`, gitignored) automatically before the build if it is missing. Voice model weights are not bundled.
- To use offline neural TTS, place a supported Piper/VITS or Kokoro model folder (for example `model.onnx` + `tokens.txt`, plus `espeak-ng-data/` or `voices.bin`) under `Android/data/com.cbsync.app/files/tts/` (or app-internal `files/tts/`). Otherwise Android `TextToSpeech` is used.

---

## Permissions

CBSync requests permissions contextually:

- **Nearby devices** (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, plus legacy Bluetooth permissions on Android 11 and below) — required to scan and connect to the bike.
- **Location** (`ACCESS_FINE_LOCATION`) — scan fallback / BLE scan visibility on relevant Android versions.
- **Notifications** (`POST_NOTIFICATIONS`) — required for the foreground ride-service notification.
- **Notification access** (via `NotificationListenerService` user grant in system settings) — required to observe media sessions and read/filter/announce notifications.
- **Draw over other apps / `SYSTEM_ALERT_WINDOW`** (special access, optional but recommended) — allows CBSync to launch the voice assistant reliably from the background on Android 14/15 (for example, when the phone is in a pocket or the screen is off). Toggle it in CBSync Settings → **Allow background assistant launch**.
- **Foreground service** (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`) — keeps the BLE connection alive while riding.
- **Companion device presence** (`REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`) — lets Android wake CBSync when the associated `HONDA BTU` bike powers on, including from the background. Associate the bike from Settings → **Dual-Device & Auto-Connect** after pairing once; if unavailable or declined, normal BLE scan/connect is used.

`RECORD_AUDIO` and `READ_CONTACTS` are declared in the manifest only for potential future features and are not requested or used in v1.0.

---

## Privacy

- Bike AES keys are stored in encrypted DataStore backed by the Android Keystore and are never logged.
- Notification filtering and Google Maps parsing run locally on-device. Recent notification storage keeps metadata only, not message bodies.
- No Groq, OpenAI, Whisper, or other cloud AI/LLM networking code is included. The voice feature hands off directly to your phone's default assistant; that assistant's own privacy policy applies once it opens.
- Debug logs redact cryptographic key material and can be copied locally from the Debug screen.

---

## License

See [LICENSE](LICENSE).
