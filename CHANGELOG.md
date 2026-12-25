# Changelog

## v5.0.0 (`versionCode = 36`, local build) — Complete UI/UX Redesign, Locked-Screen Remote Call & Call-End Sync
- **Complete UI/UX Redesign (`DesignTokens.kt`, `AppleUiComponents.kt`, `MainActivity.kt`, `colors.xml`):**
  - Unified Dark (`#090E1B` / `#111827` / `#172235` / `#202D43` / `#3987F6`) and Light (`#F5F7FB` / `#FFFFFF` / `#EDF2F9` / `#1769D2`) themes with System/Light/Dark switcher.
  - Replaced scattered navigation with 3-destination Bottom Navigation: **Connect** | **History** | **Settings**.
  - Redesigned **Connect** dashboard: clean header with live status pill, `Your Devices` compact cards with status badges & actions, `+ Add Device`, `Send | Receive` switcher, calm Receive mode card with honest Android clipboard notice, dynamic Clipboard preview card with sensitive masking/reveal toggle, and `Recent Activity` (last 3 + `View All`).
  - Added dedicated **ACK-verified Send workflow sheet** (content preview, destination selector, sensitive-content warning, spinner waiting for real Protocol v2 `ACK` → `"Successfully sent."` vs `"Unable to send..."`).
  - Redesigned **History** (`Today` / `Yesterday` / `Previous days`, search, `All`/`Sent`/`Received`/`Failed` filters, Copy/Resend/Details/Delete/Clear).
  - Reorganized **Settings** into `General`, `Connection`, `Clipboard`, `Privacy & Security`, and `About` (zero decorative switches).
  - Updated **Add Device** (primary Bluetooth discovery + stop/troubleshooting + optional QR/code/NFC), **Paired Devices** (`TrustedDevicesActivity`), `QrScannerActivity`, and `InCallActivity` to match the unified design system.
- **Fixed Locked-Screen Remote Calls (Moto Z2 → Vivo X300):**
  - Added `RemoteCallTrampolineActivity` (`setShowWhenLocked(true)`, `setTurnScreenOn(true)`), screen wake-lock (`ACQUIRE_CAUSES_WAKEUP`), `USE_FULL_SCREEN_INTENT` manifest permission, metadata-only error logging, and high-priority fallback notification.
- **Fixed Bidirectional Call-End UI Sync:**
  - Added universal `TelephonyCallback.CallStateListener` (API 31+) / `PhoneStateListener` (API 21–30) directly inside `ClipBridgeService` so `ACTIVE`/`ENDED` sync works even when a device uses the stock OEM dialer (e.g., Vivo X300 `com.android.contacts`).
  - Wired `handleRemoteIncomingCall("ENDED")` and `handleIncomingDialEnd()` to reset `lastDialActive`, update `lastDialStatus`, and notify `CallBridgeDialerActivity`, which now displays `"Call Ended"` and auto-dismisses after `2.6s`.
- **Documentation:** Added `PROJECT_AUDIT.md`, `CURRENT_ARCHITECTURE.md`, `REDESIGN_PLAN.md`, `UI_DESIGN_SYSTEM.md`, `BLUETOOTH_PROTOCOL.md`; updated `ARCHITECTURE.md`, `SECURITY.md`, `TESTING.md`, `CHANGELOG.md`.
- **Verification:** `.\gradlew.bat testDebugUnitTest assembleDebug` — `BUILD SUCCESSFUL`, **32/32 JVM unit tests passing**.

## v4.4.2 (`versionCode = 24`) — Live Connection Progress & Approval Sync Fix
- **In-Screen Connection Progress (`AddDeviceActivity.kt`):** Removed abrupt `finish()` calls on **Connect Now** and QR **Codes Match — Trust**; added a live card showing `Connecting…` (with `Retry` / `Go Back`), `Approve <name>?` (`Trust & Connect` / `Reject`), and `Connected` states.
- **Persisted Pending Approvals (`DeviceRegistry.kt` + `ClipBridgeViewModel.kt`):** Reloaded SQLite `PENDING` devices in `init()` and `getPendingDevices()` so approvals survive restarts and transitions.
- **Live Trust Promotion (`ClipBridgeService.kt` + `MainActivity.kt`):** Added `markPeerTrusted(ctx, deviceId)` (`ACTION_MARK_TRUSTED`) to promote active sessions to `TRUSTED` and flush queued transfers; Home UI shows `Approval Needed` / amber `Approve` badge when a connected peer is still `PENDING`.

## v4.4.1 (`versionCode = 23`) — NFC Result Preservation, Dual-Mode BT & Nearby Names Fix
- **Fixed NFC `"Waiting for sender…"` + Stuck Buttons (`NfcTapActivity.kt`):** Added `showingResult` guard so `onResume()` never wipes received/sent results, explicitly hides `Copy` / `Call` while waiting, adds `FLAG_KEEP_SCREEN_ON` (prevents Android 9 mid-tap `SCREEN_OFF`), and provides a `"Tap here to wait for another transfer"` reset link.
- **Fixed `Find Nearby Devices` Empty List (`AndroidManifest.xml`, `BleDiscovery.kt`, `AddDeviceActivity.kt`):** Added `ACCESS_COARSE_LOCATION` / `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`) for Android 9–11 BLE scans, started BLE advertising automatically in `ClipBridgeService.beginHost()`, and merged paired compatible `PHONE` / `COMPUTER` devices by real Bluetooth name (strictly excluding headphones, speakers, TVs, smartwatches, and scooters).
- **Fixed Dual-Mode `[LE]`/`[BR/EDR]` & Revoked Re-Pair (`ClipBridgeService.kt`, `DeviceRegistry.kt`):** Skipped `DEVICE_TYPE_LE`-only duplicates for Classic RFCOMM, added explicit user-initiated `allowRepair = true` re-approval flow on **Connect Now**, and replaced API 24 `ConcurrentHashMap.newKeySet()` with API 21-compatible `ConcurrentHashMap<String, Boolean>()`.

## v4.4.0 (`versionCode = 22`) — Strict Send / Receive Mode & Vivo Dialer Support
- **Persistent `Send | Receive` Role Enforcement (`ModePolicy.kt`, `ClipBridgePrefs.kt`, `ClipBridgeService.kt`, `NfcHceService.kt`, `NfcTapActivity.kt`, `RecentClipStore.kt`):**
  - Persisted `DeviceMode.SEND` / `DeviceMode.RECEIVE` across Home pill, Settings (*Receive-only mode*), and `NfcTapActivity`.
  - `RECEIVE` mode blocks outbound BT Auto-Sync, Dialer Capture, manual sends (offers 1-tap `Switch to Send`), and NFC staging; `NfcHceService` declines AID selection (`6A82`); `NfcTapActivity` runs Reader Mode only.
  - `SEND` mode disables Reader Mode and rejects incoming BT clipboard overwrites (`ACK` `SEND_MODE_ONLY`).
- **Vivo & OEM Dialer Support (`dialer_accessibility_config.xml`, `DialerCaptureService.kt`, `ProcessTextActivity.kt`, `AndroidManifest.xml`):** Added `com.android.contacts` (Vivo `BBKTwelveKeyDialer`), `com.vivo.contacts`, `com.android.incallui`, `com.android.server.telecomui`, Samsung/OnePlus/ColorOS dialer packages, and `text/x-vcard` / `text/vcard` `ACTION_SEND` parsing via `ModePolicy.extractPhoneFromVcard()`.
- **Tests:** Added `ModePolicyTest` (3/3); **27/27 JVM unit tests passing**.

## v4.3.0 (`versionCode = 21`) — Luminous Dual-Orb UI Redesign
- **Redesigned Home Screen (`MainActivity.kt` + `AmbientBackdropView.kt` + `SuperLinkStageView.kt`):**
  - Soft silk-gradient atmospheric backdrop (Light & Dark modes).
  - Top bar with circular frosted **History** button, centered **ClipBridge** ring logo + title + tagline, and circular **`•••`** menu (`History`, `Trusted Devices`, `Settings`, `Auto Sync`, `Edge Sidebar`, `Theme`).
  - Floating **`Send | Receive`** segmented control pill.
  - Animated **Dual-Device Floating Glass Orb Stage** (left blue phone orb `This device` ↔ luminous cyan energy wave + glowing link orb ↔ right lavender phone orb `Peer / Nearby / Tap to pair`).
  - Frosted **`Clipboard`** card with **`Use Clipboard ⌄`** picker, smart **`Detected: ...`** pill, soft **`Copy`**, and vivid blue → indigo gradient **`Send to Device`** button.
  - **4-Tile Quick Action Dock:** `Tap to Share (NFC)`, `Scan QR (Connect)`, `Find Nearby Devices`, and `My QR (Receive)` — each launching directly into its flow (`AddDeviceActivity.EXTRA_AUTO_ACTION`).
  - **16:9 Polish:** Shortened tile #2 label to prevent truncation, added tinted icon halos, widened dual-orb spacing on `360dp`, and added `shortenLabel()` to trim duplicated brand prefixes.

## v4.2.2 (`versionCode = 20`) — Post-QR RFCOMM Connect & Host-Loop Thrash Fix
- **Fixed Infinite Host-Loop Thrash (`ClipBridgeService.kt`):** Added `AtomicBoolean hostLoopRunning` and `activeClientLoops` guards so calling `startHost()` / `connectTo()` multiple times never spawns duplicate fighting threads that close each other's `serverSocket` every 0.5s.
- **Fixed Notification Spam:** Only calls `NotificationManager.notify()` when `statusText` actually changes.
- **Fixed Silent Post-QR RFCOMM Connection:** Added `connectToPeerByIdentity()` to silently resolve the matching ClipBridge RFCOMM peer when Android 6+ masks Bluetooth MACs in QR codes (tries `btHint`, saved `deviceId` address, UUID/name match, then bonded `PHONE`/`COMPUTER` `SERVICE_UUID` probe — never exposing headphones, TVs, speakers, or scooters in the UI).

## v4.2.1 (`versionCode = 19`) — Portrait QR Scanner, Clock-Skew Fix & Compact QR
- **Custom Portrait QR Scanner (`QrScannerActivity.kt`):** Replaced ZXing's sideways `sensorLandscape` `CaptureActivity` with a portrait-locked full-screen Apple-inspired scanner featuring a rounded blue corner reticle, Torch toggle, and Close button (no red laser line or black letterbox bars).
- **Fixed Real-Phone Clock-Skew Lockout:** Moto Z2 Force was **2 min 2 sec** behind Vivo X300, causing every 120s QR code to expire immediately on scan and trip the manual lockout counter. Raised TTL to **5 min**, added **±15-min scanner clock-skew grace** (host enforces exact expiry), and separated accidental QR scan failures from the 5-attempt manual-code brute-force lockout.
- **Ultra-Compact Sharp QR (`cb://p?...`):** URL-safe Base64 encoding, EC Level `L`, integer pixel scaling (`QrCodec.kt`), and larger `244dp` display for fast scanning off phone screens.
- **Fixed `"No apps can perform this action."`:** Added `ACTION_NDEF_DISCOVERED` + `ACTION_VIEW` intent filters for `cb://p` and `clipbridge://pair` on `AddDeviceActivity`, handled incoming URIs in `onCreate`/`onNewIntent`, and forwarded pairing taps from `NfcTapActivity`.
- **Tests:** **24/24 JVM unit tests passing** (added `invalid_qr_scans_never_lock_out_user` and clock-skew tolerance assertions).

## v4.2.0 (`versionCode = 18`) — Two-Way NFC Clipboard Fix & HarmonyOS Fluid Blob UI
- **Fixed Two-Way NFC Clipboard Sharing (`NfcHceService.kt`):**
  - Prefix-matching for `SELECT CC` / `SELECT NDEF` APDUs (fixes NFC stacks appending `Le=0x00`).
  - Gated pairing bootstrap behind `PairingHub.nfcPairingModeActive` so normal clipboard taps are never hijacked after opening QR setup.
  - Persisted latest NFC-staged clip + Android 9 live background clipboard fallback so Moto Z2 Force & Vivo X300 never serve empty text.
  - Added `application/vnd.clipbridge.clip` MIME NDEF record + `NfcTapActivity` intent filters for instant zero-chooser handoff (also bypasses Android 9's broken Rapido `TAG_DISCOVERED` crash!).
  - Raised Type 4 Tag max size from `1024 B` to **`4096 B`**.
- **New HarmonyOS-Inspired Fluid Blob UI (`FluidBlobView.kt` + `NfcTapActivity.kt`):**
  - Organic liquid metaball blobs with Bezier bridge, magnetic attraction/outward waves, touch-drag pull with haptics, emerald merge shockwave + checkmark, and choreographed `VibratorManager` haptics.
  - Clear **`Send`** (`CardEmulation.setPreferredService`) / **`Receive`** (`enableReaderMode` with `FLAG_READER_NO_PLATFORM_SOUNDS`) toggle + **`Tap`** button right inside the `Clipboard` card.
- **Tests:** Added `NfcHceProtocolTest` (3/3 passing; **23/23 total JVM tests passing**).

## v4.1.1 (`versionCode = 17`) — QR Scanner Crash Fix
- Added missing `androidx.core:core:1.15.0` dependency required by `zxing-android-embedded:4.3.0` (`CaptureManager` calls `ContextCompat` / `ActivityCompat`), fixing `NoClassDefFoundError` when launching **Scan QR Code**.

## v4.1.0 (`versionCode = 16`) — Universal Secure Pairing Redesign
- **Eliminated Raw System Bluetooth List:** Replaced the Android paired-device list popup (headphones, TVs, speakers, watches, scooters) with ClipBridge's own discovery & pairing experience.
- **New `AddDeviceActivity` ("Connect a Device"):**
  - **Method A (Primary): QR Code** — ZXing offline QR generator (`Show My QR`) with 120s countdown & expiry + offline camera scanner (`Scan QR Code`) with graceful permission-denied fallback.
  - **Method B: ClipBridge-Only Nearby Discovery (`BleDiscovery.kt`)** — strict BLE `ScanFilter` on ClipBridge's 128-bit Service UUID (`a5d6f7b8-...`) showing device name, platform/type, signal strength (`Strong`/`Good`/`Fair`), and connection method.
  - **Method C: Manual 6-Digit Pairing Code** — short-lived, single-use, brute-force rate-limited (**5 failed attempts → 60s lockout**).
  - **Method D (Optional): Tap with NFC** — emits ephemeral `clipbridge://pair?...` bootstrap URI (no permanent secrets) when NFC is available; gracefully recommends QR Code when NFC is absent/off.
- **Security Hardening:** Added `KeystoreVault` (Android Keystore AES-256-GCM wrapper for stored EC P-256 identity key), `PairingManager` (ephemeral P-256 ECDH, single-use tokens, nonce replay defense, 6-digit mutual SAS verification), and enforced strict non-bond trust in `ClipBridgeService` (Bluetooth bonding alone no longer grants ClipBridge trust; unauthorized peers are blocked).
- **New `TrustedDevicesActivity`:** Dedicated management screen showing name, platform, device type, connection status, last connected time, transports, trust status, and Rename / Revoke / Remove / Details actions — with zero MAC addresses in the main list.
- **Tests:** Added `PairingMatrixTest` covering P01–P20 core logic (20 total automated JVM tests passing).

## v4.0.0 (`versionCode = 15`) — Universal Android-to-Android Core
- **Universal Device Identity & Registry:** Added `DeviceIdentity` (persistent UUID + EC P-256 keypair + SHA-256 fingerprint), `LocalDatabase` (`SQLiteOpenHelper`: `devices`, `clipboard_events`, `transfers`, `user_settings` with indexes), and `DeviceRegistry` (trusted devices, pending approval banner, per-device auto-sync, revoke/remove).
- **Protocol v2 + E2E Encryption:** Upgraded `BridgeProtocol` with versioned v2 envelope (`HELLO`, `HELLO_ACK`, `CLIP`, `ACK`, `PING`, `REJECT`), **ECDH P-256 + SHA-256 + AES-256-GCM**, SHA-256 integrity hash, 12-byte replay nonces, **256 KB** payload limit, pure-Kotlin RFC 4648 Base64 codec, and **100% legacy v1 backward compatibility**.
- **Smart Classifier & Privacy Gating:** Added `SmartClassifier` detecting 11 content types (`PHONE`, `EMAIL`, `URL`, `OTP`, `UPI`, `BANK_ACCOUNT`, `WIFI_PASSWORD`, `TRACKING`, `CODE`, `JSON`, `TEXT`) with sensitivity gating (holds OTP / Wi-Fi / Bank data locally by default).
- **Conflict Resolution:** Added `ConflictResolver` with monotonic Lamport logical clock, idempotent `transferId`/nonce deduplication, and `ASK_BEFORE_APPLY` / `AUTO_APPLY` / `HISTORY_ONLY` incoming policies.
- **Multi-Device Service:** Upgraded `ClipBridgeService` to `ConcurrentHashMap<String, PeerSession>` supporting multiple simultaneous Bluetooth Classic peers, real delivery `ACK`s, pending queue flush on reconnect, and **metadata-only logging** (zero clipboard leakage).
- **Transport Abstraction:** Added `Transport.kt` and `TransportManager.kt` reporting real availability honestly (`BLUETOOTH_CLASSIC`, `NFC_HCE` live; `BLE`, `WIFI_DIRECT`, `LOCAL_NETWORK` planned).
- **UI Enhancements:** Branded header to **ClipBridge — Your Clipboard. Everywhere.**, added Trusted Devices manager, multi-device Quick Send destination picker, History Search + Filter chips + individual delete + Clear All confirm, Theme picker (`System`/`Light`/`Dark`), History Retention picker, Incoming Policy picker, and device rename dialog.
- **Testing & Docs:** Added `ScenarioMatrixTest` (**13/13 JUnit tests passing**) plus `ARCHITECTURE.md`, `SECURITY.md`, `PROTOCOL.md`, `ROADMAP.md`, `TESTING.md`, `CHANGELOG.md`.

## v3.0.0 (`versionCode = 14`) — Apple-Inspired Responsive UI
- System-controlled Light (`#F5F5F7`/`#FFFFFF`/`#007AFF`) & Dark (`#000000`/`#1C1C1E`/`#0A84FF`) themes.
- `ClipBridgeViewModel` + `StateFlow`, `BluetoothDeviceView`, `AppleUiComponents`, updated squircle launcher icon & native splash screens.
- Verified `320×568dp`, `360×640dp` (Moto Z2 Force), `450×978dp` (Vivo X300), and Landscape two-pane layouts.

## v2.1.0 (`versionCode = 13`)
- Added Quick Settings tile (`ClipyTileService` with API 34+ `PendingIntent` fix), smart formatting, live Edge Sidebar status dot, opt-in local persistence.

## v2.0.0 (`versionCode = 12`)
- NameDrop-style animated Drop card, dual-tone sonar ripple, two-way Bluetooth keepalive ping.
