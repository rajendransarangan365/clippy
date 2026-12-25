# ClipBridge — Your Clipboard. Everywhere.

Offline-first, privacy-first, universal cross-device clipboard synchronization and sharing platform (`com.clipbridge.app`, Kotlin, `minSdk 21`, `targetSdk 35`, **zero `INTERNET` permission**).

## Capabilities (v4.0.0 — Android ↔ Android Core)
- **Universal Peer-to-Peer Model:** No permanent sender, receiver, host, or client role. Connect 2+ authorized devices simultaneously.
- **Three Sharing Modes:**
  1. **Auto Sync** — automatically forwards eligible clipboard changes with per-device controls and sensitive-data protection.
  2. **Quick Send** — one-tap manual send with single or multi-device broadcast destination picker.
  3. **Nearby Share** — discoverable listening mode + pairing fingerprint verification + explicit trust/revoke controls.
- **End-to-End Encrypted Protocol v2:** ECDH P-256 key agreement → AES-256-GCM authenticated encryption, SHA-256 integrity verification, Lamport logical clock ordering, replay protection, explicit delivery `ACK`, and backward compatibility with legacy v1 frames.
- **Smart Metadata Detection (11 types):** Phone, Email, URL, OTP, UPI ID, Bank Account/IFSC, Wi-Fi Password, Tracking Number, Code Snippet, JSON, and Plain Text — with automatic privacy hold for sensitive content (`OTP`, `WIFI_PASSWORD`, `BANK_ACCOUNT`).
- **Offline Transports:** Bluetooth Classic RFCOMM (live) + NFC Forum Type 4 Tag HCE (`AID D2760000850101`, works Android 9 ↔ Android 17 without Android Beam). `BLE`, `Wi-Fi Direct`, and `Local Network` adapters are architected and planned for Phases 2–5.
- **Apple-Inspired Responsive UI:** System / Light / Dark themes, compact 16:9 (`320×568dp`, `360×640dp`) to modern tall (`450×978dp`) and landscape two-pane layouts, inset-grouped cards, History search/filter/delete, and Edge Sidebar + Quick Settings tile.

## Build & Install
```powershell
# Run JVM tests, build debug APK, and lint
gradle testDebugUnitTest assembleDebug lintDebug

# Install on connected Android device(s)
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
*(For signed production release APKs, configure a private keystore via `signingConfigs.create("release")` in `app/build.gradle.kts` — do not commit keystores or passwords.)*

## Documentation
- [ARCHITECTURE.md](ARCHITECTURE.md) — Pre-modification audit & layered module design
- [SECURITY.md](SECURITY.md) — Threat model, ECDH/AES-GCM details, Android limitations
- [PROTOCOL.md](PROTOCOL.md) — Versioned Protocol v2 wire specification & v1 interop
- [ROADMAP.md](ROADMAP.md) — Phases 1–5 (Android, Windows, iOS, macOS/Linux, Files)
- [TESTING.md](TESTING.md) — Honest `S01–S87` test matrix & executed results
- [ISSUES_AND_FIXES.md](ISSUES_AND_FIXES.md) — Complete log of hardware, protocol, UX, NFC, QR & BT issues faced and fixes applied
- [CHANGELOG.md](CHANGELOG.md) — Release history
