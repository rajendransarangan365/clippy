package com.clipbridge.app.core

/**
 * Explicit device transfer role to prevent bidirectional collisions (especially NFC taps
 * and Auto-Sync loops when one phone is meant to send and the other to receive).
 */
enum class DeviceMode(val label: String) {
    SEND("Send Mode"),
    RECEIVE("Receive Mode"),
}

/**
 * Pure Kotlin enforcement matrix for Send vs Receive mode so every transport
 * (Bluetooth Classic Auto-Sync, Manual Send, Dialer Capture, NFC HCE, NFC Reader)
 * follows identical, deterministic rules.
 */
object ModePolicy {

    /** Auto-sending clipboard / dialer changes over Bluetooth is ONLY allowed in SEND mode. */
    fun canAutoSendOutbound(mode: DeviceMode): Boolean = mode == DeviceMode.SEND

    /** Serving clipboard payload via NFC Host Card Emulation (HCE) is ONLY allowed in SEND mode. */
    fun canServeNfcHce(mode: DeviceMode, nfcShareEnabled: Boolean): Boolean =
        mode == DeviceMode.SEND && nfcShareEnabled

    /** Enabling NFC Reader Mode in NfcTapActivity is ONLY allowed in RECEIVE mode. */
    fun shouldEnableNfcReader(mode: DeviceMode): Boolean = mode == DeviceMode.RECEIVE

    /**
     * Incoming Bluetooth clipboard frames are accepted/applied ONLY in RECEIVE mode.
     * In SEND mode they are rejected from overwriting the sender's clipboard (returned as SEND_MODE_ONLY).
     */
    fun shouldAcceptIncomingBt(mode: DeviceMode): Boolean = mode == DeviceMode.RECEIVE

    /** Whether recording a clip should stage it as the active NFC HCE outbound item. */
    fun shouldStageForNfc(mode: DeviceMode, source: String): Boolean {
        if (mode != DeviceMode.SEND) return false
        return source != "nfc" && source != "received"
    }

    /** Extracts the first phone number from a shared text/x-vcard payload (e.g. Vivo Contacts/Dialer share). */
    fun extractPhoneFromVcard(vcard: String): String? {
        for (rawLine in vcard.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("TEL", ignoreCase = true) && line.contains(':')) {
                val value = line.substringAfter(':').trim()
                if (value.isNotEmpty() && SmartClassifier.looksLikePhoneNumber(value)) {
                    return SmartClassifier.normalizePhoneNumber(value)
                }
            }
        }
        return null
    }
}
