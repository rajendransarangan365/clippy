# ClipBridge Scenario Testing Report (`S01–S87`)

**Latest Redesign Build:** `v5.0.0` UI redesign + locked-screen remote call fix + call-end sync (`versionCode = 36`, `versionName = 4.9.3`)  
**Automated Unit Suite (`.\gradlew.bat testDebugUnitTest`):** **32/32 PASSED** (0 failures, 0 errors):
- `ModePolicyTest`: `3/3`
- `NfcHceProtocolTest`: `3/3`
- `PairingMatrixTest`: `8/8`
- `RemoteCallPolicyTest`: `5/5`
- `ScenarioMatrixTest`: `13/13`  
**Debug APK Build (`.\gradlew.bat assembleDebug`):** `BUILD SUCCESSFUL` (`app/build/outputs/apk/debug/app-debug.apk`, `3,477,975` bytes)  
**Baseline Historical Run:** `4.0.0` (`versionCode = 15`) — `ScenarioMatrixTest` 13/13 passed, `lintDebug` 0 errors.  
**Physical Devices Installed:**
- **Vivo X300** (`10BFB803AE0018R`, Android 17 / API 37, `450×978dp`)
- **Motorola Moto Z2 Force** (`ZY224RHZJD`, Android 9 / API 28, `360×640dp` 16:9)

> **Honesty Rule (Section 13):** No scenario is marked `PASS` unless the corresponding code path actually executed. Scenarios requiring unlocked multi-phone Bluetooth/NFC interaction or future Windows/iOS/macOS clients are marked `PENDING_DEVICE` or `PLANNED_PLATFORM`.

| Scenarios | Area | Verification Method | Actual Status |
|---|---|---|---|
| **S01–S02** | Phone number bidirectional round-trip + formatting (`+91 98765 43210`) | JVM (`s01_s02_phone_bidirectional_roundtrip`) | **PASS (JVM)** / `PENDING_DEVICE` (live BT) |
| **S03–S04** | Plain text bidirectional encrypted round-trip | JVM (`s03_s07_text_url_email_address_roundtrip`) | **PASS (JVM)** / `PENDING_DEVICE` |
| **S05–S07** | URL, email, address round-trip | JVM (`s03_s07_text_url_email_address_roundtrip`) | **PASS (JVM)** |
| **S08–S09** | Long paragraphs & multiline text (`\n`, `\r\n`) | JVM (`s08_s09_long_paragraph_and_multiline`) | **PASS (JVM)** |
| **S10–S12** | Unicode, Tamil, Hindi, Arabic, Chinese, Japanese, emoji | JVM (`s10_s12_unicode_scripts_and_emoji`) | **PASS (JVM)** |
| **S13–S15** | Code indentation, JSON, mathematical symbols | JVM (`s13_s15_code_json_math_indentation_preserved`) | **PASS (JVM)** |
| **S16–S17, S20** | Consecutive copies, empty handling, repeated text | Code guard + `RecentClipStore` | `PENDING_DEVICE` (live clipboard) |
| **S18** | Extremely long text (>256 KB rejected cleanly) | JVM (`s17_s20_whitespace_and_oversized_guards`) | **PASS (JVM)** |
| **S19** | Leading/trailing whitespace preservation | JVM (`s17_s20_whitespace_and_oversized_guards`) | **PASS (JVM)** |
| **S21–S23** | Targeted device send, broadcast (`*`), ACK frame | JVM (`s21_s23_broadcast_and_ack_frames`) | **PASS (JVM)** / `PENDING_DEVICE` (3+ phones) |
| **S24–S29** | Multi-device selection, add/remove/revoke, simultaneous transfers | Implemented (`ConcurrentHashMap` sessions, `DeviceRegistry`, picker dialog) | `PENDING_DEVICE` (3+ phones) |
| **S30** | Duplicate transfer suppression | JVM (`s30_s48_s51_s55_idempotency_and_lamport_ordering`) | **PASS (JVM)** |
| **S31–S40** | Smart classifier (`PHONE`, `EMAIL`, `URL`, `OTP`, `UPI`, `BANK_ACCOUNT`, `WIFI_PASSWORD`, `TRACKING`, `CODE`, `JSON`) | JVM (`s31_s40_smart_content_detection`) | **PASS (JVM)** |
| **S41–S47** | Sent/received history, timestamps, resend, individual delete, clear-all confirm, retention | Implemented (`LocalDatabase` SQLite + UI controls) | `PENDING_DEVICE` |
| **S48, S51, S55** | Dedup, delayed out-of-order handling, Lamport logical clock vs skewed wall clock | JVM (`s30_s48_s51_s55_idempotency_and_lamport_ordering`) | **PASS (JVM)** |
| **S49–S54** | Pending queue flush, ordering, per-device auto-sync, manual/auto modes | Implemented (`ClipBridgeService`, `DeviceRegistry`) | `PENDING_DEVICE` |
| **S56–S58** | Offline BT / Wi-Fi / no connectivity | Zero `INTERNET` perm verified; BT Classic offline | `PENDING_DEVICE` (live toggle) |
| **S59–S67** | BT disconnect/range/disable, battery saver, background, process kill, reboot | Foreground `connectedDevice` + reconnect backoff + keepalive | `PENDING_DEVICE` |
| **S68–S72** | Auto-reconnect, similar device names (UUID + fingerprint), retry without dupes, transport switch | Implemented | `PENDING_DEVICE` |
| **S73–S75** | Unknown pairing approval, reject unauthorized/revoked peers | Implemented (`pendingApprovals` banner + `REJECT` frame) | `PENDING_DEVICE` |
| **S76–S77** | EC P-256 identity, ECDH key agreement, AES-256-GCM encryption | JVM (`s77_s85_tamper_and_wrong_key_rejected` + all round-trips) | **PASS (JVM)** |
| **S78–S79** | `noBackupFilesDir` credential storage, `allowBackup="false"`, revoke device | Implemented | `PENDING_DEVICE` |
| **S80–S82, S86** | Sensitive OTP/Wi-Fi/Bank gating, masking, metadata-only logs | JVM (`s80_s82_s86_sensitive_gating_masking_and_safe_logging`) | **PASS (JVM)** |
| **S83** | Clear local clipboard history with confirmation | Implemented | `PENDING_DEVICE` |
| **S84–S85** | Replay nonce rejection, GCM AAD tamper, SHA-256 integrity, malformed/oversized frame | JVM (`s77_s85_tamper_and_wrong_key_rejected`) | **PASS (JVM)** |
| **S87** | Trusted-device management screen | Implemented in `Connect` tab | `PENDING_DEVICE` |
| **Legacy v1** | Backward compatibility with v1 Base64 JSON frames | JVM (`legacy_v1_backward_compatibility`) | **PASS (JVM)** |
| **Cross-OS** | Windows, macOS, Linux, iOS clients | Protocol v2 transport-independent | `PLANNED_PLATFORM` (Phases 2–4) |

## Responsive Visual Tests (Executed on `Pixel_10a` Emulator on v3.0 UI base)
- `320×568dp` Light, `360×640dp` Light/Dark (Moto Z2 Force), `450×978dp` Light/Dark (Vivo X300), History, Settings, and `640×360dp` Landscape two-pane all verified with zero clipping.
- Re-verification of the v4.0.0 additions (Trusted Devices, Search/Filter History, Privacy/Theme Settings) on unlocked Moto Z2 Force & Vivo X300 is queued once both phones are unlocked.

## Universal Secure Pairing Verification (`P01–P20`, v4.1.0)
| Test | Scenario | Verification | Status |
|---|---|---|---|
| **P01–P02** | QR pairing bootstrap URI round-trip & offline no-private-key check | JVM (`p01_p02_p04_qr_and_nfc_bootstrap_uri_roundtrip`) | **PASS (JVM)** / `PENDING_DEVICE` (camera scan) |
| **P03** | Non-NFC fallback UI recommends QR Code | Implemented (`AddDeviceActivity`) | `PENDING_DEVICE` (no-NFC phone) |
| **P04** | NFC ephemeral bootstrap URI (zero permanent secrets) | JVM (`p01_p02_p04_qr_and_nfc_bootstrap_uri_roundtrip`) + `NfcHceService` | **PASS (JVM)** / `PENDING_DEVICE` (live tap) |
| **P05** | Manual 6-digit pairing code verification | JVM (`p05_manual_code_verification_succeeds_once`) | **PASS (JVM)** |
| **P06** | Expired QR code / session rejected | JVM (`p06_expired_qr_code_rejected`) | **PASS (JVM)** |
| **P07, P19** | Reused single-use token & replay nonce rejected | JVM (`p07_p19_reused_qr_and_replay_nonce_rejected`) | **PASS (JVM)** |
| **P08** | Mutual 6-digit SAS matches peers & differs under MITM | JVM (`p08_mutual_sas_matches_both_peers_and_rejects_mitm`) | **PASS (JVM)** |
| **P09–P10** | Unknown peer requires explicit trust; unauthorized transfers rejected | Implemented (`ClipBridgeService.handleHello` & `handleIncomingClip`) | `PENDING_DEVICE` |
| **P11–P13** | Revocation, reconnect after restart, BT unavailable handling | Implemented (`TrustedDevicesActivity`, `ClipBridgeService`) | `PENDING_DEVICE` |
| **P14–P15** | BLE `ScanFilter` excludes headphones, TVs, and scooters | JVM (`p14_p15_ble_discovery_excludes_unrelated_devices`) | **PASS (JVM)** |
| **P16–P18** | Camera denial, Nearby permission denial, interrupted pairing | Implemented with graceful fallback messages | `PENDING_DEVICE` |
| **P20** | Brute-force lockout after 5 failed attempts (60s cooldown) | JVM (`p20_rate_limiting_locks_after_five_failed_attempts`) | **PASS (JVM)** |
