# CBSync Protocol Spec

Status: Session 1 reverse-engineering findings.
Sources:
- Target APK: `roadsync.apk` (`com.honda.ms.dm.sab`, Honda RoadSync) plus `roadsync-arm64.apk` native libs.
- Decompiled Java/Kotlin: `roadsync-src/` (jadx, heavily obfuscated `defpackage`; some methods failed to decompile).
- Decoded resources: `/tmp/opencode/roadsync-res/`.
- Baseline document: `/home/yuka/roadsync-re/ref-scooterlink/docs/PROTOCOL.md` (the expected `./ref-scooterlink/` copy is absent from this workspace).
- No live `btsnoop_hci.log` from the CB350 H'ness is available yet.

Evidence labels:
- `[SEEN]`: directly observed in APK resources, dex source, or the baseline document.
- `[INFERRED]`: reasoned from observed code/resource structure, not directly proven on the bike.
- `[UNKNOWN]`: requires live capture or missing/unrecoverable code to settle.

Scope exclusion: firmware update / DFU services, characteristics, commands, and native helpers are intentionally not documented or implemented.

---

## 1. Two BLE protocol stacks exist in the APK

### 1.1 Stack A — PCX-2025 baseline UUID/crypto stack

`[SEEN]` Implemented around `nse`/`hse`/`j1f` and the legacy `com.drivemode.sab` runtime. It matches the baseline `PROTOCOL.md` service UUIDs and RSA-1024/AES-128-ECB handshake exactly.

`[SEEN]` GATT layout:

| Role | UUID | Source constant |
|---|---|---|
| Security service | `592c1017-9c7b-4a35-aba6-f268592fb8fc` | `fre.a` |
| Security ControlPoint | `4fa28b27-6938-48f8-980e-7c7c9acc6c1e` | `cre.a` |
| Security DataSource | `ebb3656f-03a5-44ce-a22c-70cfccf5e247` | `dre.a` |
| Security Status | `a65b7152-589e-4933-a426-8f729bfad439` | `ere.a` |
| Data comm service | `8536e103-6771-4d4b-9702-287cb5e1340f` | `bre.a` |
| Data ControlPoint (receipts / commands) | `d2e23443-f1ad-4293-a70b-a9fd163f7b00` | `yqe.a` |
| Data Buttons / Function Source | `6c060578-d1d9-460a-b86f-eb97f01b2227` | `are.a` |
| Data DrivingInfo | `bb1d5836-bf35-11ed-afa1-0242ac120002` | `zqe.a` |
| Assignment service | `f0746e98-61d6-4570-be7e-7635c65c21cb` | `rqe.a` |
| Assignment Control | `4f5fbe6b-474b-4820-833f-95bfbf525d9f` | `qqe.a` |
| Vehicle Info service | `4d87b1ea-528b-4798-b002-e2e1442a2e86` | `sre.a` |

`[SEEN]` Vehicle Info characteristics: `5738696d...`, `0ad39e0b...`, `ddd14e97...`, `3f033888...`, `5074e0e8...`, `55f7910b...` (full UUIDs present in `sre.java`/`qre.java`/`kre.java`/`ore.java`/`gre.java`/`mre.java`/`ire.java`).

`[SEEN]` Standard Device Information reads are performed during setup (`dv5.*`: model number, serial, firmware/hardware/software revision, manufacturer).

### 1.2 Stack B — Gen2 product runtime UUID/crypto stack

`[SEEN]` Implemented in `com.honda.sab.gen2` runtime classes (`l11`, `x21`, `qq`, `t23`, `u43`, `i4e`, `bbf`) with older/different UUIDs:

| Role | UUID | Source |
|---|---|---|
| Assignment service | `0BEC048B-BAD1-490E-BBAE-C06BEDE2F212` | `i4e` |
| Assignment control characteristic | `C8158F8B-E479-4D49-BB1C-43805D343056` | `i4e` |
| Assignment write/notify (extra) | `CB95D6EB-...` / related table in `s7g` | `s7g` |
| Data comm service | `363BC61C-474D-4B32-A605-EB7E8A09C78C` | `s7g`, `u43` |
| Data comm ControlPoint | `4E99BA5C-1E8F-447F-B55C-800934A6DC09` | `u43` |
| Data comm Function Notification | `2DFDC72A-B2EB-43AA-8874-4A3E8BC2E7F6` | `u43` |
| Data comm Meter Status | `6A0DEA86-FEA4-4C15-A22B-D9D9E19E67EF` | `u43` |
| Security service | `5EEC815B-5131-40FB-A51A-FC3F1D035F91` | `bbf` |
| Security chars | `622D99EB-4E78-4338-BD25-87AB1375F31E`, `C33E8625-510F-476F-B765-C24CB1500537`, `900A5AD4-F9C0-44CB-9856-8F7D33D2C38B` | `bbf` |
| Driving Data service | `AC69F0A1-C6F7-4E59-9ABD-42951A989EA1` | `s7g` |
| Image Transfer service | `F33535A6-ABA9-44CD-98D6-F11EF085E2BC` | `s7g` |

`[SEEN]` Stack B security uses ECDH secp256r1 + AES/CBC/PKCS5Padding + CRC16 poly `0x8005` (`bbf`), distinct from Stack A's RSA-1024 + AES/ECB/PKCS7.

`[SEEN]` Meter/vehicle info reads on Stack B include `readMeterType` (`26C9DEF5-1D19-425A-A81B-D419B9093FF8`), `readSeriesCode` (`ABC7F194-25C6-4892-B323-C6B143B0EE88`), `readLanguageType` (`6BB4A2D7-11D3-44D6-B013-14984F7BE75E`).

---

## 2. Stack A (PCX baseline) details verified

### 2.1 Connection / initialization order

`[SEEN]` `hse` connection flow:
1. Discover services/characteristics.
2. Subscribe to Data ControlPoint `yqe.a` notifications (receipts).
3. Request MTU (logged `##### Request MTU #####`).
4. If DrivingInfo `zqe.a` exists, subscribe to its notifications.
5. Discover Assignment service `rqe.a`, subscribe Assignment Control `qqe.a`; if notifications are enabled, register assignments.
6. Send end-assignment command `{0x03}` to Assignment Control `qqe.a` (same as baseline `end` command).
7. Subscribe to Button/Function Source `are.a`.
8. Wait for first meter mode (`pwe.FIRST_METER_MODE_RECEIVED`).

`[SEEN]` Assignment result handling (`fe0`, 1–5 bytes): `[command (1/2/3), requestId (2 bytes LE), status, optional errorPos]`; statuses seen `1 = ok`, `11 = invalid command`, `12 = invalid params`, `13 = ok/duplicate-style success used by baseline`, `0` generic error. `nse.f` treats receipt `npd` (1–4 bytes) with `[id, requestId lo, requestId hi, status, optional errorPos]`; status `1` ok, `11` invalid command, `12` invalid params. `[SEEN]`

`[SEEN]` Because `xre` (assignment write callback) failed to decompile, the exact Stack A assignment write builder is only confirmed indirectly by the parsers and the baseline document; byte layout `01 id function 02`, volume `01 id 05|06 01 07 80|81 00`, colour `02 id slot R G B`, end `03` is `[SEEN]` in the baseline `PROTOCOL.md` and consistent with the Stack A `fe0` parser, but the corresponding APK builder method itself is `[UNKNOWN]` due to decompiler failure.

### 2.2 Stack A crypto handshake

`[SEEN]` `naf` / `aye` / `ba2` / `w2f` / `cr9` / `iaf`:
- Client generates RSA-1024 key (`F4`).
- Writes `0x02 || unsigned big-endian modulus` to Security ControlPoint `cre.a`.
- Vehicle responds; client reads via `aye(9)`, decrypts with `RSA/ECB/NoPadding` (`ba2(20)`), and parses:
  - bytes `[0..110)` padding,
  - bytes `[110..126)` = 16-byte AES-128 key,
  - bytes `[126..128)` = CRC16.
- CRC16 check (`w2f(15)`) uses a reflected table algorithm: `crc = table[(crc ^ b) & 0xFF] ^ (crc >>> 8)`, little-endian result. `[INFERRED]` this is CRC-16/ARC as stated in the baseline.
- Key validation (`aye` case 10): AES-128-ECB-PKCS7 encrypt plaintext `{0x03} || CRC16_LE({0x03})`, write `0x01 0x00 || ciphertext` to `cre.a`.
- Validate response (`aye` case 8): decrypt with AES-128-ECB-PKCS7 (fallback NoPadding), drop first 2 bytes, first remaining byte must be status `0x01`, followed by a little-endian incrementing counter.
- Matches the baseline `PROTOCOL.md` flow.

### 2.3 Buttons / function source (Stack A)

`[SEEN]` `cse` parses a 1-byte notification from `are.a` as `yf0.values()[b - 1]`; invalid values are rejected and logged.

`[SEEN]` `yf0` button byte values (`ordinal + 1`):

| Byte | Name |
|---|---|
| `0x01` | PREVIOUS |
| `0x02` | NEXT |
| `0x03` | BACK |
| `0x04` | SELECT |
| `0x05` | VOLUME_UP |
| `0x06` | VOLUME_DOWN |
| `0x07` | VOLUME_MUTE |
| `0x08` | MENU |
| `0x09` | MODE_SAB (phone/SAB mode) |
| `0x0A` | MODE_HU (scooter/head-unit mode) |

`[SEEN]` `vre` logs `Button pressed: <name>` and forwards to `nse.o`. MODE_SAB/MODE_HU are also routed to the UI `tx0` stream and switch phone/HU mode; a suppression flag (`nse.v`) swallows `MODE_HU` when set.

### 2.4 Stack A assignment / projection packets

`[SEEN]` `nse` stores assignment registrations in a `LinkedHashMap` and receives `fe0` results; first meter mode triggers state `FIRST_METER_MODE_RECEIVED`. Projection payloads are queued (`nse.l`); duplicate leading command bytes replace old pending projections.

`[SEEN]` Baseline `PROTOCOL.md` describes phone-screen command `0A requestId` and live-screen drawing commands `01/02/03/0A/0B`; the APK Stack A code confirms notification/queue plumbing but the exact builder methods were not recovered in full. `[UNKNOWN]` exact LCD-cluster rendering packets pending live capture.

### 2.5 Keep-alive / heartbeat / phone mode

`[UNKNOWN]` No explicit heartbeat/keep-alive timer or battery `2A19` handling was located in the recovered Stack A classes (search covered `nse`, `hse`, `j1f`, `ma2`, `qq`, `l11`, `x21`, `u43`, `t23`). Phone/HU mode is represented by button bytes `0x09`/`0x0A` and UI state; the on-wire phone-mode request from baseline (`0A requestId`) is baseline-documented but its Stack A APK builder is not recovered. Live `btsnoop_hci.log` is required to confirm idle traffic and keep-alive cadence.

---

## 3. Stack B (Gen2) details verified

### 3.1 Assignment writes (Stack B)

`[SEEN]` `i4e` builds assignment writes on service `0BEC048B...`, char `C8158F8B...`:
- Function/indicator registration: `{0x01, requestId_lo, requestId_hi, functionByte, 0x02}` (start), plus result batching.
- Colour slot registration: `{0x02, requestId_lo, requestId_hi, slot, R, G, B}`; palette enum maps 22 named colours to RGB (first: `FF FF FF`, `00 00 00`, `00 95 FF`, …).
- End assignment: `{0x03}` (`END_ASSIGNMENT` log).
- Volume writes (baseline `05|06 ...`) were not found in Stack B `i4e`; `[UNKNOWN]` if present.

### 3.2 Data communication commands (Stack B)

`[SEEN]` `t23`/`u43` over service `363BC61C...`, ControlPoint `4E99BA5C...`, request framing `(requestId, commandId)`, 5000 ms timeout, 50 ms serialization spacing:
- Command `0x01`: `activateIndicators` — payload `{0x01, requestId, indicatorByte, packed[0], packed[1]}`.
  - Indicator block is 8 bytes packed from enum states; config packs `(index (7 bits), reserved 1 bit, level? (4 bits), 1 (2 bits), reserved 2 bits)` into 2 bytes via a bit writer.
  - Preconditions: index `0..100`, second value `0..10`.
- Command `0x02`: `projectToWidget` — `{0x02, requestId, 24-byte title, attrs…, 24-byte body…}`; title/body max 24 chars.
- Command `0x03`: `projectToAppScreen` — `{0x03, requestId, screenInfo packed, optional data, optional 5 ints}`.
- Command `0x04`: `projectToPopup` — `{0x04, requestId, popupInfo packed, 15 bytes, text length, text}`.
- Command `0x06`: `configureVehicleData` — `{0x06, requestId, configData}`; cached config persisted in prefs.

`[SEEN]` Function notifications subscribe on `2DFDC72A...`; meter status notifications subscribe on `6A0DEA86...`. `rt5` button enum: `UP/DOWN/LEFT/RIGHT/ENTER/MENU_UP/MENU_DOWN` × `SHORT/LONG` (14 values), exposed as `FunctionNotification(functionId=...)`. Exact on-wire byte mapping for `rt5` in the recovered notification parser was not located (`[UNKNOWN]`); likely a single enum ordinal/value byte, pending capture.

---

## 4. CB350 H'ness / LCD cluster mapping

`[SEEN]` `assets/vehicle_name.json` maps `modelId: MO-1` to `H'ness CB350`; `hze` maps `"CB350" -> "MO-1"`, `"CB350RS" -> "MO-8"`, `"PCX125" -> "MO-30"`, `"CB350_" -> "MO-12"`.

`[SEEN]` `ApiV2$MeterType` includes `INDICATOR_NS_TYPE1..4`, `TFT_VISTEON_5INCH_TYPE1`, `TFT_NS_5INCH_24YM_TYPE1`, `TFT_NS_5INCH_25YM_TYPE1`, `TFT_NS_4_2INCH_25YM_TYPE1`, `TFT_VISTEON_4_2INCH_TYPE1`. `ApiV2$MeterGeneration` is `GENERATION_1_0(1)`, `GENERATION_1_5(2)`, `GENERATION_2_0(3)`.

`[SEEN]` `elh.b()` offers only `GENERATION_1_0`/`GENERATION_1_5` unless `Gen1RuntimeSwitchRequesterRegistry.b` is true, in which case `GENERATION_2_0` is included. `gu8` requests a Gen2 runtime switch only when the selected vehicle's meter generation is `GENERATION_2_0` (`3`). `ize.m()` treats `INDICATOR_NS_TYPE1..4` as one indicator display family.

`[INFERRED]` The CB350 H'ness (LCD/indicator cluster) is a Gen1-era vehicle, so it should use Stack A (`592C1017...`, RSA-1024/AES-128-ECB, `yf0` button bytes) with `INDICATOR_NS_TYPE*` and generation `1_0`/`1_5`. The Gen2 product runtime (`363BC61C...`, ECDH/AES-CBC) appears intended for `GENERATION_2_0` TFT clusters. This naming is inverted relative to intuition because the legacy `com.drivemode.sab` runtime carries the PCX-baseline UUID table.

`[UNKNOWN]` The concrete `meterType`/`seriesCode`/`meterGeneration` reported by the user's specific CB350 H'ness, and therefore whether any Gen2 runtime switch ever occurs, must be confirmed by reading Vehicle Info on a live bike and/or inspecting `btsnoop_hci.log`.

---

## 5. Differences vs baseline PROTOCOL.md

`[SEEN]` For Stack A, UUIDs, RSA-1024/AES-128-ECB handshake, receipt/assignment result binary layouts, button byte map, assignment end command `0x03`, and baseline live-screen command bytes all align with `ref-scooterlink/docs/PROTOCOL.md`. No contradictions were found, only missing builder source in the decompiled APK.

`[SEEN]` The APK additionally contains the Stack B Gen2 runtime with a completely different UUID table, ECDH/AES-CBC security, 14-button `rt5` mapping, packed indicator/bitfield commands, and product-runtime widget/popup/app-screen projections. Do not assume Stack B UUIDs apply to the CB350 H'ness LCD cluster.

`[UNKNOWN]` Exact assignment write bytes emitted by Stack A, phone-mode `0A` request details, idle/keep-alive traffic, LCD cluster indicator/navigation/call/message/media rendering encodings, notification fragmentation/MTU behavior, and reconnection timing still require a live `btsnoop_hci.log` from the CB350 H'ness.

---

## 6. Excluded functionality

`[SEEN]` Firmware update / DFU service UUID `0EA1BD92-...`, DFU control points/commands, and helper classes are intentionally omitted and must not be implemented.
