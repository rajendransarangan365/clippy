# ClipBridge Global Platform Roadmap

## Phase 1 — Android ↔ Android (Current Release: v4.0.0)
- Universal peer-to-peer model (no permanent sender/receiver/host/client)
- Protocol v2 + backward-compatible v1 decoding + explicit `ACK`
- ECDH P-256 + AES-256-GCM application-layer encryption
- Multi-device Bluetooth Classic RFCOMM session hub + per-device trust & auto-sync
- SQLite persistent storage (`Device`, `ClipboardEvent`, `Transfer`, `UserSettings`) with migrations
- Smart classifier (11 content types) + privacy gating for OTP / Wi-Fi / Bank data
- Three sharing modes: **Auto Sync**, **Quick Send**, **Nearby Share**
- Incoming clipboard policies: Apply automatically / History only / Ask before applying
- Apple-inspired responsive UI (Light/Dark/System, 320–480dp, 16:9 to modern tall, landscape)
- NFC Forum Type 4 HCE (`tel:` Dial or Copy Text) + Text-selection toolbar + Edge Sidebar + Quick Settings tile

## Phase 2 — Android ↔ Windows
- Windows desktop companion (Kotlin/Compose Multiplatform or .NET/Rust) using the exact same Protocol v2 JSON framing
- Primary transport: **Local Network (mDNS + TLS TCP)** & optional **Bluetooth Classic RFCOMM** on supported adapters
- Native Windows clipboard listener + system tray quick send + trust approval dialog

## Phase 3 — Android ↔ iOS
- Swift/SwiftUI iOS companion respecting iOS background/clipboard restrictions
- Primary transports: **Local Network (`NWBrowser` / Bonjour + TLS)** and **BLE discovery** (no classic RFCOMM on iOS)
- Share Sheet Extension + Action Button / Shortcut integration + explicit paste notification

## Phase 4 — macOS ↔ Windows ↔ Linux
- Desktop menu-bar / system-tray agents sharing the exact Protocol v2 specification
- Unified trust management and end-to-end encrypted LAN sync

## Phase 5 — Full Multi-Device Ecosystem
- Optional Wi-Fi Direct & LAN chunked **image/file transfer** (Protocol v2 `IMAGE`/`FILE` extension)
- Optional zero-knowledge E2E encrypted relay (strictly opt-in for cross-network sync; offline mode always remains default)
