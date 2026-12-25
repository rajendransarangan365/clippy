package com.clipbridge.app.transport

enum class TransportType {
    BLUETOOTH_CLASSIC,
    BLUETOOTH_LE,
    WIFI_DIRECT,
    LOCAL_NETWORK,
    NFC_HCE,
    CLOUD_RELAY,
}

data class TransportCapabilities(
    val type: TransportType,
    val displayName: String,
    val available: Boolean,
    val supportsBidirectional: Boolean,
    val supportsLargePayloads: Boolean,
    val offlineCapable: Boolean,
    val statusNote: String,
)

/**
 * Common transport abstraction (Section 5) so ClipBridge protocol & UI never depend
 * exclusively on Bluetooth Classic RFCOMM.
 */
interface TransportAdapter {
    val type: TransportType
    val capabilities: TransportCapabilities
    fun isReady(): Boolean
}
