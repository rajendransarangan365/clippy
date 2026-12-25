package com.clipbridge.app.transport

import android.bluetooth.BluetoothManager
import android.content.Context
import android.nfc.NfcAdapter

/**
 * Selects the best mutually supported transport (Section 5).
 * Unimplemented future transports honestly report `available = false` (no fake mocks).
 */
class TransportManager(private val ctx: Context) {

    fun availableTransports(): List<TransportCapabilities> {
        val btReady = try {
            (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true
        } catch (_: Throwable) { false }
        val nfcReady = try {
            NfcAdapter.getDefaultAdapter(ctx)?.isEnabled == true
        } catch (_: Throwable) { false }

        return listOf(
            TransportCapabilities(
                type = TransportType.BLUETOOTH_CLASSIC,
                displayName = "Bluetooth Classic",
                available = btReady,
                supportsBidirectional = true,
                supportsLargePayloads = false,
                offlineCapable = true,
                statusNote = if (btReady) "Ready (RFCOMM)" else "Bluetooth turned off",
            ),
            TransportCapabilities(
                type = TransportType.NFC_HCE,
                displayName = "NFC Tap (HCE)",
                available = nfcReady,
                supportsBidirectional = false,
                supportsLargePayloads = false,
                offlineCapable = true,
                statusNote = if (nfcReady) "Ready for instant tap" else "Unavailable or off",
            ),
            TransportCapabilities(
                type = TransportType.BLUETOOTH_LE,
                displayName = "Bluetooth LE Discovery",
                available = false,
                supportsBidirectional = false,
                supportsLargePayloads = false,
                offlineCapable = true,
                statusNote = "Planned (Phase 2/3 discovery)",
            ),
            TransportCapabilities(
                type = TransportType.WIFI_DIRECT,
                displayName = "Wi-Fi Direct",
                available = false,
                supportsBidirectional = true,
                supportsLargePayloads = true,
                offlineCapable = true,
                statusNote = "Planned (large files & images)",
            ),
            TransportCapabilities(
                type = TransportType.LOCAL_NETWORK,
                displayName = "Local Network (LAN)",
                available = false,
                supportsBidirectional = true,
                supportsLargePayloads = true,
                offlineCapable = true,
                statusNote = "Planned (Windows / macOS / iOS)",
            ),
        )
    }

    fun selectBestMutual(peerTransports: List<String>, preferred: TransportType?): TransportType? {
        val localReady = availableTransports().filter { it.available && it.supportsBidirectional }.map { it.type }.toSet()
        val mutual = peerTransports.mapNotNull { runCatching { TransportType.valueOf(it) }.getOrNull() }
            .filter { it in localReady }
        if (preferred != null && preferred in mutual) return preferred
        return mutual.firstOrNull() ?: if (TransportType.BLUETOOTH_CLASSIC in localReady) TransportType.BLUETOOTH_CLASSIC else null
    }
}
