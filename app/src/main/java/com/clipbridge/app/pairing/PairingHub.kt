package com.clipbridge.app.pairing

/**
 * Shared process-wide PairingManager holder linking AddDeviceActivity, NfcHceService,
 * and ClipBridgeService cleanly. Zero permanent secrets retained in memory.
 */
object PairingHub {
    val manager = PairingManager()

    /** True ONLY while AddDeviceActivity is actively waiting for an NFC pairing tap! */
    @Volatile var nfcPairingModeActive: Boolean = false
}
