# ClipBridge — Project Audit

## 1. Build & Toolchain
- **Language:** Kotlin (Android programmatic Views, zero Jetpack Compose dependency)
- **AGP:** `8.7.3` | **Kotlin plugin:** `2.0.21` | **Gradle Wrapper:** `8.9`
- **SDK:** `minSdk = 21`, `compileSdk = 35`, `targetSdk = 35`
- **JVM Target:** `17` (running Gradle Daemon on Microsoft OpenJDK 17)
- **Application ID / Namespace:** `com.clipbridge.app` (`versionCode = 36`, `versionName = 4.9.3`)
- **Dependencies:** `kotlinx-coroutines-android:1.9.0`, `androidx.core:core:1.15.0`, `com.google.zxing:core:3.5.3`, `com.journeyapps:zxing-android-embedded:4.3.0`, `junit:junit:4.13.2` (test)
- **Internet Permission:** **None** — fully offline local-first architecture.

## 2. Connected Test Devices (Live USB Audit)
- **Vivo X300 (`V2515` / `10BFB803AE0018R`):** Android 17 (API 37), `ROLE_DIALER = com.android.contacts` (stock dialer), `CALL_PHONE`/`READ_PHONE_STATE`/`ANSWER_PHONE_CALLS`/`BLUETOOTH_CONNECT`/`POST_NOTIFICATIONS`/`SYSTEM_ALERT_WINDOW` granted, battery optimization whitelisted. `USE_FULL_SCREEN_INTENT` was previously undeclared/default.
- **Motorola Moto Z2 Force (`nash` / `ZY224RHZJD`):** Android 9 (API 28), default dialer = `com.clipbridge.app`, `CALL_PHONE`/`READ_PHONE_STATE`/`ANSWER_PHONE_CALLS`/`PROCESS_OUTGOING_CALLS` granted.

## 3. What Already Works Well
- Offline Protocol v2 over Bluetooth Classic RFCOMM (`ECDH P-256` → `AES-256-GCM`, SHA-256 integrity, Lamport clock, replay protection, explicit `ACK`).
- Smart metadata classification (11 types + sensitive content masking/hold).
- Device identity, SQLite `LocalDatabase`, `DeviceRegistry` (trusted/pending/revoked).
- QR code pairing (`QrCodec`, `QrScannerActivity`) and NFC Forum Type 4 Tag HCE (`NfcHceService`, `NfcTapActivity`).
- JVM unit test suite (`ModePolicyTest`, `NfcHceProtocolTest`, `PairingMatrixTest`, `RemoteCallPolicyTest`, `ScenarioMatrixTest`).

## 4. Issues Identified

### UI/UX Issues
1. **Crowded, decorative Home screen:** Oversized floating dual-orb canvas (`SuperLinkStageView`), silk gradient backdrop (`AmbientBackdropView`), gradient Send pill, and 4-tile quick-action dock push core device state and recent activity out of view.
2. **Inconsistent navigation:** History and Settings were hidden behind tiny top-corner buttons (`History` icon + `•••` menu) instead of a clear 3-tab bottom navigation (`Connect`, `History`, `Settings`).
3. **Scattered design system:** Hardcoded light/dark hexes (`#1485FF`, `#5856D6`, `#EBF0FF`, `#262D3D`, etc.) mixed directly into `MainActivity` instead of centralized semantic tokens.
4. **No dedicated Send confirmation/ACK workflow:** Send button immediately flashed `"Sent"` before verifying receipt of a Protocol v2 `ACK`.
5. **Receive mode visual clutter:** Same large orb canvas used for receiving; lacks calm status messaging (`Receiving is active.` / `Ready to receive.` / `No connected devices.`) and clear Android background clipboard notice.
6. **Dialer mixed into main menu:** `Remote Dialer` appeared first in the overflow menu; kept intact as a supported feature while removing it from the primary clipboard journey.

### Live Functional Bugs Found & Fixed
1. **Locked-screen remote call failure (Moto Z2 → Vivo X300):**
   - `ClipBridgeService.placeSimCall()` called `TelecomManager.placeCall()` directly from a background `Service` even when the device was locked (`isKeyguardShowing=true`) or screen off, silently catching exceptions with no wake-screen or lockscreen Activity trampoline.
   - `AndroidManifest.xml` also lacked `android.permission.USE_FULL_SCREEN_INTENT`.
   - **Fix:** Added `RemoteCallTrampolineActivity` (`setShowWhenLocked(true)`, `setTurnScreenOn(true)`), screen wake-lock on locked/interactive-false, metadata-only error logging, high-priority fallback notification, and `USE_FULL_SCREEN_INTENT` permission.
2. **Call-end UI not syncing between devices:**
   - Vivo X300 uses `com.android.contacts` as its default dialer, so `ClipBridgeInCallService` never ran there and never broadcast `ENDED` when calls finished.
   - `handleRemoteIncomingCall("ENDED")` only cleared the notification without resetting `lastDialActive`, updating `lastDialStatus`, or notifying `CallBridgeDialerActivity`.
   - `CallBridgeDialerActivity` never auto-dismissed completed call cards.
   - **Fix:** Added universal `TelephonyCallback.CallStateListener` (API 31+) / `PhoneStateListener` (API 21–30) directly in `ClipBridgeService` to broadcast `ACTIVE`/`ENDED` regardless of default dialer; wired `handleRemoteIncomingCall` and `handleIncomingDialEnd` to reset state and notify dialer UI; added `"Call Ended"` display with 2.6s auto-dismiss in `CallBridgeDialerActivity`.
