package com.clipbridge.app.core

enum class RemoteCallGateResult {
    ALLOW,
    HOST_DISABLED,
    UNAUTHORIZED,
    NO_PERMISSION,
    INVALID_NUMBER,
}

/**
 * Pure Kotlin validation & security policy for Remote SIM Call Handoff
 * (e.g., Rapido Captain on Moto Z2 Force → SIM call placed on Vivo X300 over encrypted BT).
 */
object RemoteCallPolicy {

    private val ALLOWED_CHARS = setOf('+', '*', '#', ',', ';')

    /**
     * Strictly sanitizes a dialable number before placing a remote cellular call.
     * Strips formatting spaces/dashes/parens; rejects empty, non-dialable, or overly long strings.
     */
    fun sanitizeDialNumber(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 48) return null
        val sb = StringBuilder()
        var digits = 0
        for (ch in trimmed) {
            when {
                ch.isDigit() -> {
                    sb.append(ch)
                    digits++
                }
                ch in ALLOWED_CHARS -> sb.append(ch)
                ch == ' ' || ch == '-' || ch == '(' || ch == ')' || ch == '.' -> Unit
                else -> return null
            }
        }
        val result = sb.toString()
        if (digits < 3 || result.length > 28) return null
        return result
    }

    /** Only abort the local Google Dialer call if intercept is explicitly enabled AND a peer is linked. */
    fun shouldInterceptOutgoingCall(
        interceptEnabled: Boolean,
        isConnected: Boolean,
        hasTrustedConnectedPeer: Boolean,
    ): Boolean = interceptEnabled && isConnected && hasTrustedConnectedPeer

    /** Gate checked on the SIM phone (e.g. Vivo X300) before calling TelecomManager.placeCall(). */
    fun evaluateIncomingDial(
        hostEnabled: Boolean,
        peerTrusted: Boolean,
        hasCallPermission: Boolean,
        rawNumber: String,
    ): RemoteCallGateResult {
        if (!peerTrusted) return RemoteCallGateResult.UNAUTHORIZED
        if (!hostEnabled) return RemoteCallGateResult.HOST_DISABLED
        if (!hasCallPermission) return RemoteCallGateResult.NO_PERMISSION
        if (sanitizeDialNumber(rawNumber) == null) return RemoteCallGateResult.INVALID_NUMBER
        return RemoteCallGateResult.ALLOW
    }
}
