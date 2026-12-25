# ClipBridge — Issues Faced & Fixes Log

Complete record of real runtime, hardware, protocol, UX, build, and Android-version issues encountered while building and testing **ClipBridge (`com.clipbridge.app`)** on two physical devices:
- **Vivo X300** (`V2515`, Android 17 / API 37, `450×978dp`)
- **Motorola Moto Z2 Force** (`nash`, `XT1789-06`, Android 9 / API 28, `360×640dp` 16:9)

---

## 1. Bluetooth Classic & Pairing Issues

### 1.1 Raw System Paired-Device List Exposed Unrelated Peripherals
- **Symptom:** Original pairing UI displayed every Android system bonded device (headphones, speakers, TVs, smartwatches, scooters).
- **Root Cause:** Direct enumeration of `BluetoothAdapter.bondedDevices` without filtering.
- **Fix (`v4.1.0`):** Replaced with `AddDeviceActivity` ("Connect a Device") offering offline QR Code pairing, ClipBridge-only BLE discovery (`ScanFilter` on UUID `a5d6f7b8-1234-4cde-9abc-1234567890ab`), 6-digit rate-limited manual code, and optional NFC bootstrap. Added `TrustedDevicesActivity` with zero MAC addresses in the main list.

### 1.2 Duplicate Host Loops Closing `serverSocket` Every 0.5s
- **Symptom:** Live Moto Z2 Force `logcat` showed repeated `clipbridge-host` threads fighting over RFCOMM and closing each other's `BluetoothServerSocket`, accompanied by constant notification updates.
- **Root Cause:** Calling `ClipBridgeService.startHost()` multiple times spawned overlapping listener threads without a singleton guard.
- **Fix (`v4.2.2`):** Added `AtomicBoolean hostLoopRunning`, `activeClientLoops` per address, and `lastPostedStatus` deduplication before calling `NotificationManager.notify()`.

### 1.3 Post-QR RFCOMM Connection Left Both Phones in Host Mode
- **Symptom:** After QR verification, Bluetooth MAC masking on Android 6+ left `btHint` blank, so neither device initiated an RFCOMM client socket.
- **Root Cause:** `connectTo()` required an explicit MAC address.
- **Fix (`v4.2.2`):** Added `ClipBridgeService.connectToPeerByIdentity()`, which resolves the matching peer silently via `btHint` → saved SQLite `bt_address` → bonded `PHONE`/`COMPUTER` `SERVICE_UUID` / name match (without showing unrelated peripherals).

### 1.4 Dual-Mode `[LE]` vs `[BR/EDR]` Bonded Address Collision
- **Symptom:** Classic RFCOMM connections failed intermittently when the remote device exposed both `[LE]` and `[BR/EDR]` bonded entries (e.g., on Moto Z2 Force: `70:F1:BB:98:AA:02 [LE] SARA300` vs `6C:C3:6A:35:11:DC [BR/EDR] SARA300`).
- **Root Cause:** `bondedDevices` iteration did not exclude `BluetoothDevice.DEVICE_TYPE_LE`-only entries.
- **Fix (`v4.4.1`):** Filtered out `DEVICE_TYPE_LE`-only records in both `BleDiscovery.bondedCompatibleDevices()` and `ClipBridgeService.resolveAndConnectPeer()`.

### 1.5 `Find Nearby Devices` Showed No Device Names
- **Symptom:** Opening **Find Nearby Devices** showed nothing on Android 9 and Android 17.
- **Root Causes:**
  1. `AndroidManifest.xml` lacked `ACCESS_COARSE_LOCATION` / `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`), required on Android 9–11 for BLE scans.
  2. BLE advertising only ran after manually opening **Show My QR**, not during normal `ClipBridgeService` hosting.
- **Fix (`v4.4.1`):**
  - Declared location permissions strictly capped at `maxSdkVersion="30"` (Android 12+ continues using `BLUETOOTH_SCAN` with `neverForLocation`).
  - Started BLE advertising automatically inside `ClipBridgeService.beginHost()`.
  - Merged compatible paired `PHONE` / `COMPUTER` devices (real Bluetooth names like `Moto Z (2)` and `SARA300`) immediately alongside live BLE sightings — still strictly excluding headphones, speakers, TVs, smartwatches, and scooters.

### 1.6 `Connect Now` & QR Scan Appeared to Close Without Connecting
- **Symptom:** Tapping **Connect Now** (or completing QR verification) displayed a `"Connecting…"` toast, immediately closed `AddDeviceActivity`, and appeared stuck/disconnected.
- **Root Causes (confirmed live via ADB):**
  1. The phones **had actually connected and derived an E2E-encrypted session** (`Connected to Vivo V2515 (Encrypted)` on Moto Z2; `Motorola Moto Z (2) | 63:A4:A2:61:5C:50 | PENDING` in Vivo's SQLite DB), but `AddDeviceActivity` called `finish()` immediately without showing live progress or the approval prompt.
  2. `DeviceRegistry.pendingApprovals` was in-memory only and never reloaded `TrustStatus.PENDING` rows from SQLite.
  3. Tapping **Trust** updated the DB without promoting the active `PeerSession.trustStatus` or flushing `pendingQueue`.
  4. A previous test had left Moto Z2 marked `REVOKED` on Vivo X300 with a blank `bt_address`, silently rejecting reconnection attempts.
- **Fix (`v4.4.1` & `v4.4.2`):**
  - Added `allowRepair = true` on explicit user **Connect Now** taps so a previously `REVOKED` peer surfaces a fresh approval prompt instead of silently looping `REJECT`.
  - Replaced immediate `finish()` with a live **Connection Progress & Approval Card** inside `AddDeviceActivity` (`Connecting…` → `Approve <name>?` / `Trust & Connect` → `Connected & Encrypted` with `Done` / `Retry`).
  - Reloaded persisted `PENDING` rows from SQLite in `DeviceRegistry.init()` and `getPendingDevices()`.
  - Added `ClipBridgeService.markPeerTrusted(ctx, deviceId)` (`ACTION_MARK_TRUSTED`) to promote live sessions to `TRUSTED` and flush queued transfers; updated Home UI to display `Approval Needed` / amber `Approve` badge when a connected peer is still `PENDING`.

---

## 2. QR Code Scanning Issues

### 2.1 Crash on Launch: `NoClassDefFoundError: ContextCompat`
- **Symptom:** Tapping **Scan QR Code** on Vivo X300 crashed immediately after granting camera permission.
- **Root Cause:** `com.journeyapps:zxing-android-embedded:4.3.0` omits `androidx.core:core` from its transitive POM dependencies, yet `CaptureManager.openCameraWithPermission()` calls `ContextCompat` / `ActivityCompat`.
- **Fix (`v4.1.1`):** Added `implementation("androidx.core:core:1.15.0")` to `app/build.gradle.kts`.

### 2.2 Sideways Orientation, Red Laser Line & Dense QR Code
- **Symptom:** ZXing's default `CaptureActivity` opened sideways (`sensorLandscape`), cropped awkwardly with a red line, and struggled to scan the dense ~360-character QR code off another phone screen.
- **Fix (`v4.2.1`):**
  - Built portrait-locked custom `QrScannerActivity` with rounded blue corner reticle, Torch toggle, and Close button.
  - Switched QR payload to ultra-compact URL-safe `cb://p?...`, Error Correction Level `L`, integer pixel scaling (`QrCodec.kt`), and a larger `244dp` render area.

### 2.3 False `"Too many failed attempts. Locked for 60s."` Error
- **Symptom:** Valid QR codes immediately failed as expired and locked out pairing after a few scans.
- **Root Cause:** Real device clocks differed by **2 min 2 sec** (Vivo X300 ahead of Moto Z2 Force), exceeding the original 120s TTL — and failed QR scans shared the same rate-limit counter as manual 6-digit code entry.
- **Fix (`v4.2.1`):** Raised host QR TTL to **5 minutes**, added **±15-minute scanner clock-skew grace** (host enforces exact expiry), and separated QR scan errors from the 5-attempt/60s manual-code lockout.

### 2.4 `"No apps can perform this action."` on QR/NFC Links
- **Symptom:** Scanning a `cb://p?...` QR or tapping an NFC bootstrap URI externally showed `"No apps can perform this action."`
- **Root Cause:** Missing `NDEF_DISCOVERED` / `VIEW` intent filters on `AddDeviceActivity` for `cb://p` and `clipbridge://pair`.
- **Fix (`v4.2.1`):** Registered both intent filters on `AddDeviceActivity`, handled incoming URIs in `onCreate` / `onNewIntent`, and forwarded pairing URIs from `NfcTapActivity`.

---

## 3. NFC Two-Way Sharing Issues

### 3.1 NFC Clipboard Not Transferring Either Way
- **Symptom:** Tapping backs between Moto Z2 Force and Vivo X300 failed to transfer copied phone numbers in either direction.
- **Root Causes:**
  1. `NfcHceService` used exact `contentEquals` on `SELECT CC` / `SELECT NDEF` APDUs, failing when NFC stacks appended `Le=0x00`.
  2. Stale pairing bootstrap URIs hijacked normal clipboard taps after opening QR setup.
  3. Background/restarted HCE service served empty text when Android restricted clipboard reads.
  4. Generic `text/plain` NDEF triggered Android's chooser instead of handing off straight to ClipBridge.
- **Fix (`v4.2.0`):**
  - Switched APDU matching to prefix matching (`matchesPrefix`).
  - Gated pairing bootstrap emission strictly behind `PairingHub.nfcPairingModeActive`.
  - Persisted `nfc_staged_text` / `nfc_staged_type` in `ClipBridgePrefs` plus Android 9 live clipboard fallback inside HCE.
  - Added custom `application/vnd.clipbridge.clip` MIME NDEF record + `NfcTapActivity` intent filters and raised Type 4 Tag max payload from 1024 B to **4096 B**.
  - Added HarmonyOS-inspired fluid blob UI (`FluidBlobView.kt` + `NfcTapActivity.kt`) with choreographed haptics.

### 3.2 Third-Party `Nfc Service keeps stopping` Crash on Moto Z2 Force
- **Symptom:** Android 9 system dialog `"Nfc Service keeps stopping"` appeared during raw NFC taps on Moto Z2 Force.
- **Root Cause (confirmed via `dumpsys dropbox`):** **NOT ClipBridge.** Third-party app **Rapido (`com.rapido.rider`)** declares an embedded Cashfree SDK activity (`CashfreeNativeCheckoutActivity`) for `TAG_DISCOVERED` without `android:exported="true"`, crashing Android 9's `com.android.nfc` whenever a raw tag intent fires.
- **Fix / Mitigation (`v4.2.0`):** Using `NfcAdapter.enableReaderMode()` with `FLAG_READER_NO_PLATFORM_SOUNDS` inside `NfcTapActivity` and custom `application/vnd.clipbridge.clip` MIME bypasses `TAG_DISCOVERED` for ClipBridge-to-ClipBridge taps. (Permanent system-wide fix on Moto Z2 Force requires updating/uninstalling/disabling Rapido.)

### 3.3 NFC Screen Showed `"Waiting for sender…"` with `Copy` & `Call` Stuck Visible
- **Symptom:** On Vivo X300 in Receive Mode, the card displayed `"Waiting for sender…"` alongside visible `Copy` and `Call` buttons.
- **Root Causes:**
  1. `NfcTapActivity.onResume()` ran immediately after `onCreate()` / `onNewIntent()` and called `applyNfcMode()`, overwriting the just-received text back to `"Waiting for sender…"` without hiding `resultActionsRow`.
  2. Live Moto Z2 Force `logcat` showed `NfcService: screen state android.intent.action.SCREEN_OFF`, turning off Android 9 HCE discovery mid-tap.
- **Fix (`v4.4.1`):**
  - Added `showingResult` guard in `NfcTapActivity` so `onResume()` preserves received/sent results and explicitly hides `Copy` / `Call` when waiting.
  - Added `FLAG_KEEP_SCREEN_ON` while `NfcTapActivity` is open.
  - Added `"Tap here to wait for another transfer"` reset control beneath result actions.

---

## 4. Send / Receive Mode Collision Issues

### 4.1 Receive-Mode Phone Still Auto-Sent Its Clipboard & Collapsed NFC
- **Symptom:** Setting Moto Z2 Force to **Receive** and Vivo X300 to **Send** still caused Moto Z2 Force to send its clipboard out over Bluetooth and collide during NFC taps.
- **Root Cause:** `isReceiveMode` was only a local UI boolean inside `MainActivity.kt`. `ClipBridgeService`, `OutgoingCallReceiver`, `DialerCaptureService`, `RecentClipStore`, `NfcHceService`, and `NfcTapActivity` had no shared mode state.
- **Fix (`v4.4.0`):**
  - Added pure, unit-tested `ModePolicy.kt` + persisted `DeviceMode` (`SEND` / `RECEIVE`) in `ClipBridgePrefs`, synchronized across **Home `Send | Receive` pill**, **Settings → Receive-only mode**, and **`NfcTapActivity`**.
  - **In `RECEIVE` mode:** Blocks outbound BT Auto-Sync, Dialer Capture, manual sends (prompts 1-tap `Switch to Send`), and NFC staging; `NfcHceService` declines AID selection (`6A82`, except active NFC pairing); `NfcTapActivity` runs **Reader Mode only**.
  - **In `SEND` mode:** Enables outbound BT, Dialer Capture, and NFC HCE; `NfcTapActivity` disables Reader Mode; incoming BT frames are rejected with `ACK` `SEND_MODE_ONLY` so the sender's clipboard is never overwritten.

---

## 5. Vivo Dialer Integration Issue

### 5.1 No Option to Clip Numbers from Vivo X300 Dialer
- **Symptom:** User couldn't clip dialed/selected numbers from Vivo X300's built-in dialer into ClipBridge.
- **Root Causes (confirmed via ADB):**
  1. Vivo X300's default dialer package is **`com.android.contacts`** (`com.android.dialer.TwelveKeyDialer` / `BBKTwelveKeyDialer`), which was **missing** from `dialer_accessibility_config.xml` and `DialerCaptureService.kt`'s package filter.
  2. `ProcessTextActivity` didn't handle contact vCard shares (`text/x-vcard` / `text/vcard`).
  3. Vivo's custom dialer floating toolbar can truncate third-party `ACTION_PROCESS_TEXT` items; additionally `Dialer Accessibility` was not enabled on Vivo X300 (`enabled_accessibility_services=null`).
- **Fix (`v4.4.0`):**
  - Expanded `dialer_accessibility_config.xml` and `DialerCaptureService.kt` to include `com.android.contacts`, `com.vivo.contacts`, `com.android.incallui`, `com.android.server.telecomui`, `com.samsung.android.dialer`, `com.samsung.android.incallui`, `com.coloros.contacts`, and `com.oneplus.dialer`.
  - Added `text/x-vcard` and `text/vcard` `ACTION_SEND` filters and `ModePolicy.extractPhoneFromVcard()` in `ProcessTextActivity.kt` so **Share → ClipBridge** extracts phone numbers cleanly.

---

## 6. UI, Responsiveness & Early Crash Fixes

### 6.1 Early Startup & Edge-Service Crashes
- `DecorView.getWindowInsetsController()` NPE before `setContentView()` (`v1.0.0`) → deferred until after `setContentView()`.
- `NfcHceService.<init>` NPE accessing `baseContext` before service attach (`v1.1.1`) → guarded with `baseContext != null`.
- Edge Sidebar gesture conflict on gesture-nav phones (`v1.1.0`) → applied `systemGestureExclusionRects` on API 29+.
- Light status bar icon visibility (`v3.0.0`) → added `values-v23/styles.xml` and `values-v31/styles.xml`.

### 6.2 `v4.3.0` Redesign Polish on 16:9 (`360×640dp`) Displays
- **Bottom tile #2 label truncated (`"Scan to Conne..."`):** Shortened to **`Scan QR`** / **`(Connect)`** and added subtle tinted icon halos.
- **Dual-orb spacing tight on `360dp`:** Reduced `orbRadius` and widened horizontal offset in `SuperLinkStageView.kt` so the center link badge and wave breathe clearly between both orbs.
- **Awkward name truncation (`"Motorola Moto"`):** Added `shortenLabel()` to trim duplicated brand prefixes (`Motorola Moto...` → `Moto...`, `Samsung Galaxy...` → `Galaxy...`, `Google Pixel...` → `Pixel...`).

---

## 7. Build, Lint & Environment Issues

- **Kotlin lambda `continue` compile error (`v4.0.0`):** Replaced `continue` inside `run {}` in `ClipBridgeService.kt` with explicit `if (frame == null) { ...; continue }`.
- **Gradle `--offline` dependency resolution (`v4.0.0`):** Dropped `--offline` to resolve `kotlinx-coroutines-android:1.9.0`.
- **API 22 lint error (`v4.2.0`):** `FluidBlobView.kt` implicit `BaseInterpolator` → `TimeInterpolator` cast replaced with explicit statement assignment for `minSdk 21`.
- **API 24 lint errors (`v4.4.1`):** `ConcurrentHashMap.newKeySet()` in `ClipBridgeService.kt` flagged `[NewApi]` under `minSdk 21` → replaced with `ConcurrentHashMap<String, Boolean>()`.
- **Play Protect sideload warning (environmental):** Installing debug APKs via Google Drive triggers Enhanced Fraud Protection because the app declares `BIND_ACCESSIBILITY_SERVICE`, `PROCESS_OUTGOING_CALLS`, and `SYSTEM_ALERT_WINDOW`. Direct `adb install -r` installs cleanly.
- **Emulator Bluetooth abort (environmental):** Android emulator `Pixel_10a` virtual BT stack occasionally aborted (`Hardware Error Event 0x42`), so real Bluetooth/NFC verification was done on physical **Vivo X300** + **Moto Z2 Force**.

---

## 8. Final Verified State (`v4.4.2`, `versionCode = 24`)
- **Automated JVM Tests:** `27/27` passing (`ModePolicyTest` 3, `NfcHceProtocolTest` 3, `PairingMatrixTest` 8, `ScenarioMatrixTest` 13).
- **Lint:** `0` errors.
- **Physical Device Verification:** Confirmed working end-to-end by user on **Vivo X300** + **Moto Z2 Force**.
