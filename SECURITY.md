# ClipBridge Security & Privacy Architecture

## 1. Threat Model & Mitigations

| Threat | Mitigation | Scenario |
|---|---|---|
| Unauthorized device attempting to pair/send | Explicit user approval dialog before adding to Trusted Devices; unknown senders rejected | S73–S75 |
| Passive eavesdropping on Bluetooth link | Application-layer **ECDH (P-256) + SHA-256 KDF + AES-256-GCM** (12-byte random IV, 128-bit auth tag) on top of Bluetooth link encryption | S77 |
| Device impersonation / MITM | Persistent EC P-256 device identity keypair with displayed **SHA-256 short fingerprint** (e.g. `A1B2-C3D4-E5F6`) | S76 |
| Replay attacks | Unique random `nonce` + `transferId` tracked in bounded LRU window; duplicates dropped idempotently | S30, S84 |
| Malformed / oversized payload DoS | Strict UTF-8 JSON validation + **256 KB** maximum text payload cap before decoding | S18, S85 |
| Compromised paired phone | One-tap **Revoke** removes trust and drops active session immediately | S28, S79 |
| Accidental leakage of OTP / Wi-Fi / Bank data | `SmartClassifier` flags `OTP`, `BANK_ACCOUNT`, `WIFI_PASSWORD` as `SENSITIVE`; blocked from `AUTO_SYNC` by default | S80–S82 |
| Log leakage | Zero clipboard text in Logcat or Activity Log — only `transferId` prefix, `contentType`, byte length, and status | S86 |
| Network exfiltration | **Zero `INTERNET` permission** declared in `AndroidManifest.xml` | Privacy core |

## 2. Cryptographic Details (`CryptoEngine.kt`)
- **Identity Keypair:** EC (`secp256r1` / P-256). Stored in `AndroidKeyStore` (where supported) or internal `noBackup` private storage for API 21–22 compatibility.
- **Session Key Exchange:** On v2 connection open, each peer sends a `HELLO` frame containing its `deviceId`, `deviceName`, `platform`, `supportedTransports`, and Base64-encoded X.509 EC P-256 public key.
  - Shared secret computed via `KeyAgreement.getInstance("ECDH")`.
  - Session AES-256 key derived as `SHA-256("ClipBridge-v2|" + sortedDeviceIds + "|" + sharedSecret)`.
- **Payload Encryption:** `AES/GCM/NoPadding`, fresh 12-byte `SecureRandom` IV per message, 128-bit authentication tag. AAD binds `transferId | senderDeviceId | seq`.
- **Legacy v1 Interop:** If a peer speaks legacy v1 (no `HELLO`), `ClipBridge` logs an unencrypted-legacy warning badge on that session while keeping transport functional.

## 3. Android Platform Limitations (Documented Honestly)
- **Android 10+ background clipboard read:** Android restricts apps from reading the clipboard while not in focus (default IME excluded). ClipBridge works around this cleanly via foreground read on resume, the `ACTION_PROCESS_TEXT` ("Clipy") toolbar shortcut, Quick Send, Edge Sidebar, and Android 9 `NEW_OUTGOING_CALL` / optional Dialer Accessibility.
- **Android 10+ background clipboard write:** Incoming payloads show a notification with a one-tap `Copy` action (`CopyActionActivity`) and/or the translucent confirmation sheet depending on the user's **Incoming Clipboard Policy**.
- **iOS (future Phase 3):** iOS does not expose classic Bluetooth RFCOMM to third-party apps or arbitrary background clipboard polling — future iOS client will use Local Network / BLE + Share Extension / Widget.
- **No silent actions:** ClipBridge never auto-dials phone numbers (`ACTION_DIAL` only), never auto-opens URLs, never initiates payments, and never executes copied commands.

## 4. Storage Defaults
- `android:allowBackup="false"` prevents automatic cloud backup of device credentials or history.
- History retention defaults to **Memory Only** (no disk persistence unless explicitly opted in).
- When persistence is enabled, expired events are pruned automatically according to the user's retention setting (24h / 7d / 30d).

## 5. Redesign & Remote Call Security Updates
- **ACK-verified Send UX:** The app never displays `"Successfully sent."` until a Protocol v2 `ACK` is received from the destination device (legacy v1 peers show a distinct warning).
- **Sensitive Content Preview Masking:** OTP, Wi-Fi password, UPI, and bank account items are masked by default in Connect, History, and the Send confirmation dialog with an explicit tap-to-reveal option and warning before sending.
- **Metadata-only Search & Logging:** History search skips raw text for sensitive items; `RemoteCallTrampolineActivity` and `placeSimCallFromContext` log only exception class names and outcomes, never phone numbers.
- **Lockscreen Call Gating:** `RemoteCallTrampolineActivity` is non-exported (`android:exported="false"`) and is only launched after `RemoteCallPolicy.evaluateIncomingDial` confirms peer trust, `remote_dial_host` enabled, `CALL_PHONE` permission, and dial-number sanitization.
