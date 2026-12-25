# ClipBridge — Redesign Plan

## Goals
Transform ClipBridge into a calm, distinctive, minimalistic, offline-first Android product aligned with Quick Share / Nothing OS / modern native Android clarity while preserving 100% of working Bluetooth, NFC, QR, security, and Remote SIM Calling functionality.

## Decisions
- **Keep Kotlin programmatic Views + MVVM (`StateFlow`)** — avoids unnecessary Compose migration bloat and keeps the APK lightweight (~3 MB) with `minSdk 21` compatibility.
- **Exact Design System (`DesignTokens.kt` + `colors.xml`):**
  - Dark: `#090E1B` bg, `#111827` secondary, `#172235` card, `#202D43` elevated, `#3987F6` primary, `#61A5FF` secondary accent, `#F5F7FB` primary text, `#9BA9BD` secondary text, `#20C997` success, `#F5B942` warning, `#EF5350` error, `#29364A` divider.
  - Light: `#F5F7FB` bg, `#FFFFFF` surface, `#EDF2F9` elevated, `#1769D2` primary, `#172033` primary text, `#68768A` secondary text.
  - Consistent 16–22dp corner radii, 8dp spacing grid, restrained typography (Roboto / sans-serif-medium).
- **3-Destination Bottom Navigation:** `Connect` | `History` | `Settings`.
- **Connect Dashboard:**
  1. Compact header (`ClipBridge`, `Your devices, connected.`, live status pill, Settings button).
  2. Pending approval card (when applicable).
  3. **Your Devices** section (compact cards for this device + connected/paired devices with status indicators, last seen, actions, `+ Add Device`).
  4. Compact **Send | Receive** mode switcher.
  5. **Receive status card** (when in Receive mode: `Receiving is active.` / `Ready to receive.` / `No connected devices.` + honest Android clipboard notice).
  6. **Clipboard preview card** (dynamic type icon/badge, sensitive masking with reveal toggle, `Copy`, `Send to device`, `•••`).
  7. **Recent Activity** (last 3 transfers + `View All`).
- **Dedicated Send Workflow Sheet:** Preview, destination selector, sensitive-content confirmation, live transfer progress awaiting genuine Protocol v2 `ACK` (`Successfully sent.` vs `Unable to send...`).
- **History Screen:** Grouped by `Today` / `Yesterday` / `Previous days`, search, filters (`All`, `Sent`, `Received`, `Failed`), Copy again, Resend, View details, Delete, Clear history.
- **Settings Screen:** Grouped into `General`, `Connection`, `Clipboard`, `Privacy & Security`, `About` — every row wired to real behavior.
- **Secondary Screens Updated:** `AddDeviceActivity` (Bluetooth discovery primary + optional QR/code/NFC), `TrustedDevicesActivity`, `QrScannerActivity`, `NfcTapActivity` all inherit the new palette and spacing cleanly.
- **Remote Call Fixes Preserved:** Over-lockscreen call placement (`RemoteCallTrampolineActivity` + wake-lock + `USE_FULL_SCREEN_INTENT`) and universal call-end sync (`TelephonyCallback` / `PhoneStateListener` inside `ClipBridgeService`).
