# ClipBridge Wire Protocol Specification (v2)

Transport-independent application protocol designed to run identically over Bluetooth Classic RFCOMM, Wi-Fi Direct, Local Network TCP/TLS, or future relays.

## 1. Framing
- UTF-8 JSON object, Base64-encoded (`NO_WRAP`), terminated by `\n` (newline-delimited frames).
- Maximum raw encoded frame size: **384 KB** (maximum plaintext payload: **256 KB** UTF-8).
- Oversized or malformed frames are rejected before allocation/application.

## 2. Frame Types (`kind`)

| `kind` | Purpose |
|---|---|
| `HELLO` | Peer capability & EC P-256 public key exchange on connection open |
| `HELLO_ACK` | Confirms peer identity, trust status, and negotiated version/encryption |
| `CLIP` | Clipboard transfer payload (plaintext or AES-256-GCM encrypted) |
| `ACK` | Explicit delivery/receipt acknowledgment referencing `ackFor` (`transferId`) |
| `PING` | Keepalive heartbeat (20s interval) |
| `REJECT` | Explicit rejection (unauthorized, revoked, oversized, invalid signature) |

## 3. Protocol v2 Envelope Schema

```json
{
  "v": 2,
  "kind": "CLIP",
  "transferId": "uuid-v4",
  "eventId": "uuid-v4",
  "senderDeviceId": "uuid-v4",
  "recipientDeviceId": "uuid-v4 | *",
  "contentType": "PHONE | EMAIL | URL | OTP | UPI | BANK_ACCOUNT | WIFI_PASSWORD | TRACKING | CODE | JSON | TEXT",
  "sensitivity": "NORMAL | SENSITIVE | RESTRICTED",
  "contentLength": 14,
  "createdAt": 1797668000000,
  "seq": 42,
  "nonce": "base64-12-bytes",
  "enc": "aes-gcm | none",
  "iv": "base64-12-bytes (when enc=aes-gcm)",
  "sha256": "hex-sha256-of-utf8-plaintext",
  "payload": "utf8-text OR base64-ciphertext-with-gcm-tag",
  "ackFor": "transferId (for ACK frames)",
  "ackStatus": "RECEIVED | APPLIED | HISTORY_ONLY | REJECTED",
  "deviceName": "optional (HELLO/HELLO_ACK)",
  "platform": "ANDROID | WINDOWS | IOS | MACOS | LINUX (HELLO/HELLO_ACK)",
  "publicKey": "base64-x509-ec-p256 (HELLO/HELLO_ACK)",
  "transports": ["BLUETOOTH_CLASSIC", "NFC_HCE"]
}
```

## 4. Backward Compatibility (v1)
Legacy v1 frames omit `v` and use:
```json
{ "type": "call | clip | ping", "text": "...", "ts": 1797668000000 }
```
`BridgeProtocol.decode()` transparently parses both v1 and v2 frames into a unified `ProtocolFrame` model, allowing older installs to interoperate cleanly during upgrade.

## 5. Idempotency & Conflict Ordering
- Every transfer has a unique `transferId` and `nonce`. Receivers maintain a bounded seen-ID cache and ignore replays (still responding with `ACK` if already processed so retry loops terminate cleanly).
- Every device increments a monotonic **Lamport logical clock** (`seq`) on every send and updates `localSeq = max(localSeq, incoming.seq) + 1` on receive.
- Conflict ordering compares `(seq, createdAt, senderDeviceId)` so skewed device clocks never reverse causal event order.

## 6. Future Extensions
- `contentType = IMAGE | FILE` reserved with chunked transfer metadata (`chunkIndex`, `chunkCount`) for Wi-Fi Direct / Local Network transports without breaking v2 text frames.
