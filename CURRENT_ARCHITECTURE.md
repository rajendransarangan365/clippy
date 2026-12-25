# ClipBridge — Current Architecture

## Layer Overview
- **UI Layer (`com.clipbridge.app.ui` + `MainActivity.kt`):**
  - Programmatic Android Views styled with `AppColors` (`DesignTokens.kt`) and reusable builders (`ClipBridgeComponents` / `AppleUiComponents`).
  - `ClipBridgeViewModel` holds immutable `StateFlow<ClipBridgeUiState>` collected lifecycle-safely by `MainActivity`.
  - Supporting Activities: `AddDeviceActivity` (pairing/discovery), `TrustedDevicesActivity` (device management), `QrScannerActivity` (portrait ZXing scanner), `NfcTapActivity` (NFC HCE/Reader), `CallBridgeDialerActivity` & `InCallActivity` (preserved Remote SIM Dialer), `RemoteCallTrampolineActivity` (over-lockscreen call placement), `DropAnimationActivity`, `CopyActionActivity`, `ProcessTextActivity`.
- **Core / Domain (`com.clipbridge.app.core`):**
  - `CryptoEngine` (ECDH P-256 + HKDF-SHA256 + AES-256-GCM + SHA-256).
  - `DeviceIdentity` (persistent per-install identity + keypair + avatar).
  - `DeviceRegistry` + `LocalDatabase` (SQLite persistence for devices, pending approvals, optional retention events, transfers).
  - `SmartClassifier` (11 content types, sensitivity levels, masking, formatting).
  - `ConflictResolver` (Lamport logical clock, replay/duplicate prevention).
  - `ModePolicy` & `RemoteCallPolicy` (pure Kotlin business policies covered by JVM tests).
- **Pairing & Transports (`com.clipbridge.app.pairing`, `com.clipbridge.app.transport`):**
  - `PairingManager`, `PairingHub`, `QrCodec` (compact `cb://p?...` URI, TTL + SAS verification, manual code rate limit).
  - `BleDiscovery` (ClipBridge service-UUID filtered BLE advertising/scanning + compatible paired device merge).
  - `TransportManager` (transport capability reporting).
- **Background Services:**
  - `ClipBridgeService` (foreground `connectedDevice` service managing Bluetooth Classic RFCOMM sockets, Protocol v2 framing, keepalive pings, clipboard listener, universal `TelephonyCallback`/`PhoneStateListener` call-state sync, and remote dial dispatch).
  - `NfcHceService` (NFC Forum Type 4 Tag HCE emulation).
  - `ClipBridgeInCallService` (Telecom `InCallService` when set as default dialer).
  - `OverlayService`, `DialerCaptureService`, `ClipyTileService`.

## Remote Dialer Decision
Remote SIM calling (`CallBridgeDialerActivity`, `InCallActivity`, `ClipBridgeInCallService`, `OutgoingCallReceiver`, `RemoteCallTrampolineActivity`) is an **actively used core feature** on the user's Moto Z2 Force ↔ Vivo X300 setup. It is preserved 100% intact (including launcher alias `.ClipyDialerLauncher`), fixed for locked-screen calls and call-end UI sync, and kept out of the primary ClipBridge clipboard dashboard (accessible from Settings → Connection → Remote SIM Calling and device menus).
