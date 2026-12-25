# ClipBridge Architecture

**Product:** ClipBridge (*"Your Clipboard. Everywhere."*)  
**Baseline Audited:** v3.0.0 (`com.clipbridge.app`, Kotlin, `minSdk 21`, `targetSdk 35`, zero `INTERNET` permission)  
**Target Platform Release:** v4.0.0 (Universal Android-to-Android Core)

---

- **Updated Architecture Notes:** See [CURRENT_ARCHITECTURE.md](CURRENT_ARCHITECTURE.md), [UI_DESIGN_SYSTEM.md](UI_DESIGN_SYSTEM.md), [REDESIGN_PLAN.md](REDESIGN_PLAN.md), and [BLUETOOTH_PROTOCOL.md](BLUETOOTH_PROTOCOL.md) for the v5.0.0 redesign, locked-screen remote call trampoline (`RemoteCallTrampolineActivity`), and universal call-state observer (`TelephonyCallback` / `PhoneStateListener` inside `ClipBridgeService`).

## 1. Pre-Modification Audit Report

| Module | Current State (v3.0.0) | Gaps Identified | Action in v4.0.0 |
|---|---|---|---|
| `BridgeProtocol.kt` | Base64 JSON `{type, text, ts}`; 4 kinds (`PHONE`, `URL`, `OTP`, `TEXT`) | No versioned envelope, `transferId`, `eventId`, Lamport `seq`, SHA-256 integrity, nonce, size cap, or ACK | Upgrade to **Protocol v2** with **100% v1 backward compatibility** |
| `ClipBridgeService.kt` | Single `activeSocket` / `writer` RFCOMM loop + 20s `PING` | Cannot manage 2+ simultaneous peers, no `HELLO`/ECDH key exchange, no `ACK` tracking, logs raw clipboard snippets | Refactor to **multi-device session map**, **Transport abstraction**, **metadata-only logging**, **ECDH + AES-256-GCM**, and **real ACK** |
| `ClipBridgePrefs.kt` / `RecentClipStore.kt` | SharedPreferences JSON opt-in (last 5) | Missing `Device`, `ClipboardEvent`, `Transfer`, `UserSettings` schema, indexes, migrations, retention, individual delete | Add native **`LocalDatabase` (SQLiteOpenHelper)** with migrations & indexes |
| `DialerCaptureService.kt` / `OutgoingCallReceiver.kt` / `ProcessTextActivity.kt` / `NfcHceService.kt` | Working capture & HCE Type 4 Tag | Raw numbers/text logged to activity log | Preserve capture/HCE 100%; switch all logs to **metadata-only** |
| `MainActivity.kt` / `ui/*` | Apple-inspired Light/Dark, `StateFlow`, responsive 16:9/expanded/landscape | Missing Trusted Device manager, Search/Filter/Delete in History, 3 sharing mode controls, Incoming Policy, Sensitive rules, Theme override | Extend cleanly without discarding verified responsive design |
| `src/test/` | None | Zero automated scenario tests | Add JUnit 4 JVM suite covering S01–S87 logic |

---

## 2. Layered Architecture (v4.0.0)

```text
com.clipbridge.app/
├── core/
│   ├── DeviceIdentity.kt       # Persistent UUID, platform, EC P-256 keypair, SHA-256 fingerprint
│   ├── SmartClassifier.kt      # Content-type detection (S31–S40) & sensitivity policy (S80–S82)
│   ├── CryptoEngine.kt         # ECDH P-256 -> HKDF/SHA-256 -> AES-256-GCM + replay nonce check
│   ├── ConflictResolver.kt     # Lamport logical clock, dedup, out-of-order & incoming policy
│   ├── LocalDatabase.kt        # SQLiteOpenHelper: devices, clipboard_events, transfers, user_settings
│   └── DeviceRegistry.kt       # Trusted devices, pending approvals, revoke/remove, per-device sync
├── protocol/
│   └── BridgeProtocol.kt       # Versioned v2 envelope + v1 legacy fallback + strict validation
├── transport/
│   ├── Transport.kt            # TransportType, TransportCapabilities, TransportAdapter interface
│   ├── TransportManager.kt     # Mutual transport selection & multi-transport registry
│   └── BluetoothClassicTransport.kt # Real RFCOMM socket helper + multi-session state
├── service/ (root pkg preserved for Manifest compatibility)
│   ├── ClipBridgeService.kt    # Persistent foreground multi-device hub (zero permanent host/client)
│   ├── NfcHceService.kt        # NFC Forum Type 4 Tag HCE (AID D2760000850101)
│   ├── OverlayService.kt       # 3-state responsive Edge Sidebar
│   ├── ClipyTileService.kt     # Quick Settings Tile (API 24+)
│   ├── DialerCaptureService.kt # Optional dialer Accessibility fallback
│   ├── OutgoingCallReceiver.kt # Android 9 outgoing call broadcast
│   ├── ProcessTextActivity.kt  # Text-selection toolbar shortcut
│   └── CopyActionActivity.kt   # Android 10+ foreground clipboard helper
└── ui/
    ├── DesignTokens.kt         # Light/Dark semantic tokens (System / Light / Dark override)
    ├── UiState.kt              # Immutable StateFlow state model
    ├── ClipBridgeViewModel.kt  # Business-state orchestrator
    ├── BluetoothDeviceView.kt  # AirDrop/Continuity-inspired minimal connection illustration
    ├── AppleUiComponents.kt    # Inset-grouped cards, toggles, pills, rows
    └── MainActivity.kt         # Responsive Connect / History / Settings UI
```

---

## 3. Core Design Principles
1. **No permanent sender/receiver/host/client:** Every peer advertises capabilities, accepts inbound RFCOMM connections, and initiates outbound RFCOMM connections identically.
2. **Offline-first & zero mandatory cloud:** Zero `INTERNET` permission in the Android build.
3. **Platform-independent protocol:** `BridgeProtocol` uses pure UTF-8 JSON (Base64 line-framed on stream transports) with no Android-only types required on future Windows/macOS/Linux/iOS clients.
4. **Honest capability reporting:** Unimplemented future transports (`BLE`, `WIFI_DIRECT`, `LOCAL_NETWORK`, `CLOUD_RELAY`) report `available = false` rather than fake mock connections.
5. **Sensitive data safety:** Clipboard contents are never logged to Logcat or in-app activity logs; OTPs, bank account numbers, and Wi-Fi passwords are blocked from automatic sync by default.
