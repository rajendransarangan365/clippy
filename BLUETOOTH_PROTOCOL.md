# ClipBridge — Bluetooth & Local Communication Protocol

## Transport
- **Primary live transport:** Bluetooth Classic RFCOMM (`SERVICE_UUID = a5d6f7b8-1234-4cde-9abc-1234567890ab`).
- **Discovery assist:** BLE advertising/scanning strictly filtered by ClipBridge's service UUID (`BleDiscovery`), merged with bonded compatible `PHONE`/`COMPUTER` devices (excludes dual-mode `DEVICE_TYPE_LE`-only duplicates and unrelated peripherals like headphones/speakers/TVs).
- **Optional tap transport:** NFC Forum Type 4 Tag HCE (`AID D2760000850101`, `application/vnd.clipbridge.clip`).
- **Zero internet / cloud dependency:** No `INTERNET` permission in `AndroidManifest.xml`.

## Protocol v2 Frame Envelope
Base64-encoded RFC 8259 JSON line per frame (max plaintext `256 KB`, max encoded frame `384 KB`):
- `HELLO` / `HELLO_ACK`: Identity, device name, platform, avatar key, ECDH P-256 public key, supported transports.
- `CLIP`: `transferId`, `eventId`, `seq` (Lamport clock), `nonce`, `enc` (`aes-gcm` or `none`), `iv`, `sha256`, `contentType`, `sensitivity`, `payload`.
- `ACK`: Explicit delivery confirmation referencing `ackFor = transferId` (`APPLIED`, `HISTORY_ONLY`, `DUPLICATE`, `SEND_MODE_ONLY`, `UNAUTHORIZED`, `REJECTED`).
- `PING`: 20-second keepalive heartbeat.
- `REJECT`: Explicit session rejection for revoked peers.
- `DIAL_REQ` / `DIAL_STATUS` / `DIAL_END` / `INCOMING_CALL` / `CALL_ACTION`: Encrypted remote SIM call handoff & bidirectional state sync (`RINGING`, `ACTIVE`, `ENDED`, `DIALING`, `LOCKED_BLOCKED`, etc.).

## Universal Call-State Sync (Added)
- `ClipBridgeService` registers `TelephonyCallback.CallStateListener` (API 31+) or `PhoneStateListener` (API 21–30) so `OFFHOOK` → `ACTIVE` and `RINGING`/`OFFHOOK` → `IDLE` → `ENDED` are broadcast to trusted peers **even when the device uses the stock OEM dialer** (e.g., Vivo X300 `com.android.contacts`).
- Deduplicated within a `1.2s` window against `ClipBridgeInCallService` events.

## Locked-Screen Remote Call Placement (Added)
- When `KeyguardManager.isKeyguardLocked` or `!PowerManager.isInteractive`, `ClipBridgeService` acquires a brief wake lock (`ACQUIRE_CAUSES_WAKEUP`) and launches `RemoteCallTrampolineActivity` (`setShowWhenLocked(true)`, `setTurnScreenOn(true)`).
- Falls back to a high-priority notification with `fullScreenIntent` (`USE_FULL_SCREEN_INTENT`) if Activity launch fails.
- Never logs raw phone numbers or clipboard contents.
