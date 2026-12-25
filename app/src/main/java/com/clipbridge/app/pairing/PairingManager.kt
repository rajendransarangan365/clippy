package com.clipbridge.app.pairing

import com.clipbridge.app.core.CryptoEngine
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.util.UUID

/**
 * Ephemeral, single-use pairing session bootstrap payload (QR / NFC / Manual Code).
 * Uses URL-safe compact encoding (`cb://p?...`) so QR codes stay large, crisp, and fast to scan,
 * while remaining backward compatible with legacy `clipbridge://pair?...` URIs.
 * NEVER contains permanent private keys, long-lived tokens, or reusable credentials!
 */
data class PairingBootstrap(
    val version: Int = 2,
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val deviceType: String, // "PHONE" | "TABLET" | "COMPUTER"
    val btHint: String, // Optional transient connection hint (never used as trust identity!)
    val ephemeralPublicKey: String,
    val singleUseToken: String,
    val nonce: String,
    val expiresAt: Long,
    val ttlSeconds: Int = 300,
) {
    /**
     * Checks expiration with optional clock-skew tolerance so two phones with slightly
     * different system clocks (e.g., 2 minutes apart) never fail valid live QR scans!
     * Exact strict expiry is always enforced on the hosting device itself.
     */
    fun isExpired(now: Long = System.currentTimeMillis(), skewToleranceMs: Long = 0L): Boolean =
        now > (expiresAt + skewToleranceMs)

    fun toUriString(): String {
        fun b64url(s: String): String = s.replace('+', '-').replace('/', '_').trimEnd('=')
        val cleanName = deviceName.replace("&", "").replace("=", "").replace("?", "").take(24)
        val shortSid = sessionId.replace("-", "").take(12)
        val shortDid = deviceId.take(36)
        val expSec = expiresAt / 1000L
        return buildString {
            append("cb://p?s=").append(shortSid)
            append("&d=").append(java.net.URLEncoder.encode(shortDid, "UTF-8"))
            append("&n=").append(java.net.URLEncoder.encode(cleanName, "UTF-8"))
            append("&k=").append(b64url(ephemeralPublicKey))
            append("&t=").append(b64url(singleUseToken))
            append("&x=").append(b64url(nonce))
            append("&e=").append(expSec)
            if (btHint.isNotBlank()) append("&b=").append(b64url(btHint.replace(":", "")))
        }
    }

    companion object {
        private fun fromB64Url(s: String): String {
            var fixed = s.replace('-', '+').replace('_', '/')
            while (fixed.length % 4 != 0) fixed += "="
            return fixed
        }

        private fun expandMacIfCompact(raw: String): String {
            val clean = raw.trim()
            if (clean.length == 12 && !clean.contains(":")) {
                return clean.chunked(2).joinToString(":") { it.uppercase() }
            }
            return clean
        }

        fun fromUriString(raw: String): PairingBootstrap? {
            val trimmed = raw.trim()
            val isCompact = trimmed.startsWith("cb://p?", ignoreCase = true)
            val isLegacy = trimmed.startsWith("clipbridge://pair?", ignoreCase = true)
            if (!isCompact && !isLegacy) return null

            return try {
                val query = trimmed.substringAfter("?")
                val map = mutableMapOf<String, String>()
                for (pair in query.split("&")) {
                    val idx = pair.indexOf('=')
                    if (idx <= 0) continue
                    val k = pair.substring(0, idx)
                    val v = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    map[k] = v
                }

                if (isCompact) {
                    val sid = map["s"]?.takeIf { it.isNotBlank() } ?: return null
                    val did = map["d"]?.takeIf { it.isNotBlank() } ?: return null
                    val pk = map["k"]?.takeIf { it.isNotBlank() }?.let { fromB64Url(it) } ?: return null
                    val tk = map["t"]?.takeIf { it.isNotBlank() }?.let { fromB64Url(it) } ?: return null
                    val n = map["x"]?.takeIf { it.isNotBlank() }?.let { fromB64Url(it) } ?: return null
                    val expSec = map["e"]?.toLongOrNull() ?: return null
                    PairingBootstrap(
                        version = 2,
                        sessionId = sid,
                        deviceId = did,
                        deviceName = map["n"]?.take(48).orEmpty().ifBlank { "ClipBridge Device" },
                        platform = "ANDROID",
                        deviceType = "PHONE",
                        btHint = map["b"]?.let { expandMacIfCompact(it) }.orEmpty(),
                        ephemeralPublicKey = pk,
                        singleUseToken = tk,
                        nonce = n,
                        expiresAt = expSec * 1000L,
                    )
                } else {
                    val sid = map["sid"]?.takeIf { it.isNotBlank() } ?: return null
                    val did = map["did"]?.takeIf { it.isNotBlank() } ?: return null
                    val pk = map["pk"]?.takeIf { it.isNotBlank() } ?: return null
                    val tk = map["tk"]?.takeIf { it.isNotBlank() } ?: return null
                    val n = map["n"]?.takeIf { it.isNotBlank() } ?: return null
                    val exp = map["exp"]?.toLongOrNull() ?: return null
                    PairingBootstrap(
                        version = map["v"]?.toIntOrNull() ?: 2,
                        sessionId = sid,
                        deviceId = did,
                        deviceName = map["dn"]?.take(48).orEmpty().ifBlank { "ClipBridge Device" },
                        platform = map["pf"].orEmpty().ifBlank { "ANDROID" },
                        deviceType = map["dt"].orEmpty().ifBlank { "PHONE" },
                        btHint = map["bh"].orEmpty(),
                        ephemeralPublicKey = pk,
                        singleUseToken = tk,
                        nonce = n,
                        expiresAt = exp,
                    )
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

enum class PairingError {
    INVALID_PAYLOAD,
    SESSION_EXPIRED,
    TOKEN_ALREADY_USED,
    REPLAY_DETECTED,
    RATE_LIMITED,
    INVALID_CODE,
    SELF_PAIRING,
    CRYPTO_ERROR,
}

sealed class PairingResult<out T> {
    data class Success<T>(val value: T) : PairingResult<T>()
    data class Failure(val error: PairingError, val message: String, val retryAfterMs: Long = 0L) : PairingResult<Nothing>()
}

data class ActivePairingSession(
    val bootstrap: PairingBootstrap,
    val ephemeralKeyPair: KeyPair,
    val manualCode: String,
    @Volatile var consumed: Boolean = false,
)

/**
 * Pure-JVM secure pairing session manager (P01–P20):
 * - Ephemeral EC P-256 keypair per session
 * - 5-min host TTL with clock-skew tolerance on scanner side (fixes real phone clock drift!)
 * - Single-use token enforcement (P07)
 * - Nonce replay tracking (P19)
 * - Rate limiting & brute-force lockout strictly on manual 6-digit codes (P20)
 * - 6-digit Short Authentication String (SAS) for mutual verification (P08)
 */
class PairingManager(
    private val sessionTtlMs: Long = DEFAULT_TTL_MS,
    private val maxFailedAttempts: Int = MAX_FAILED_ATTEMPTS,
    private val lockoutWindowMs: Long = LOCKOUT_MS,
    private val scannerClockSkewToleranceMs: Long = DEFAULT_CLOCK_SKEW_TOLERANCE_MS,
) {
    companion object {
        const val DEFAULT_TTL_MS = 300_000L // 5 minutes
        const val DEFAULT_CLOCK_SKEW_TOLERANCE_MS = 15 * 60_000L // ±15m grace for drifting phone clocks
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_MS = 60_000L
        private const val MAX_SEEN = 256
    }

    private val rng = SecureRandom()
    @Volatile var currentHostedSession: ActivePairingSession? = null
        private set
    @Volatile var pendingNfcBootstrap: PairingBootstrap? = null
        private set

    private val usedTokens = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > MAX_SEEN
    }
    private val seenNonces = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > MAX_SEEN
    }
    private val failedAttempts = mutableListOf<Long>()
    @Volatile private var lockedUntilMs: Long = 0L

    @Synchronized
    fun createSession(
        localDeviceId: String,
        localDeviceName: String,
        platform: String = "ANDROID",
        deviceType: String = "PHONE",
        btHint: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): ActivePairingSession {
        val kp = CryptoEngine.generateIdentityKeyPair()
        val token = CryptoEngine.randomNonceBase64(10)
        val nonce = CryptoEngine.randomNonceBase64(8)
        val codeInt = rng.nextInt(900_000) + 100_000
        val bootstrap = PairingBootstrap(
            version = 2,
            sessionId = UUID.randomUUID().toString(),
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            platform = platform,
            deviceType = deviceType,
            btHint = btHint,
            ephemeralPublicKey = CryptoEngine.encodeKey(kp.public.encoded),
            singleUseToken = token,
            nonce = nonce,
            expiresAt = nowMs + sessionTtlMs,
            ttlSeconds = (sessionTtlMs / 1000L).toInt(),
        )
        val session = ActivePairingSession(bootstrap, kp, codeInt.toString())
        currentHostedSession = session
        pendingNfcBootstrap = bootstrap
        return session
    }

    @Synchronized
    fun clearHostedSession() {
        currentHostedSession = null
        pendingNfcBootstrap = null
        PairingHub.nfcPairingModeActive = false
    }

    /**
     * Validates a scanned QR or NFC pairing URI.
     * NOTE: Does NOT increment manual-code brute-force lockout so accidental bad camera frames
     * never lock the user out! Single-use tokens, nonces, and expiry are strictly enforced.
     */
    @Synchronized
    fun validateIncomingBootstrap(
        rawUri: String,
        localDeviceId: String,
        nowMs: Long = System.currentTimeMillis(),
        strictExpiry: Boolean = false,
    ): PairingResult<PairingBootstrap> {
        val boot = PairingBootstrap.fromUriString(rawUri)
            ?: return PairingResult.Failure(
                PairingError.INVALID_PAYLOAD,
                "This isn't a valid ClipBridge QR code. Tap 'Show My QR' on the other device.",
            )

        if (boot.deviceId == localDeviceId) {
            return PairingResult.Failure(PairingError.SELF_PAIRING, "You scanned this same device's QR code.")
        }
        val skew = if (strictExpiry) 0L else scannerClockSkewToleranceMs
        if (boot.isExpired(nowMs, skewToleranceMs = skew)) {
            return PairingResult.Failure(PairingError.SESSION_EXPIRED, "This pairing code has expired. Tap Regenerate on the other device.")
        }
        if (usedTokens.containsKey(boot.singleUseToken)) {
            return PairingResult.Failure(PairingError.TOKEN_ALREADY_USED, "This pairing code was already used. Tap Regenerate for a new code.")
        }
        if (seenNonces.containsKey(boot.nonce)) {
            return PairingResult.Failure(PairingError.REPLAY_DETECTED, "Duplicate pairing request rejected.")
        }
        runCatching { CryptoEngine.decodePublicKey(boot.ephemeralPublicKey) }.getOrNull()
            ?: return PairingResult.Failure(PairingError.CRYPTO_ERROR, "Invalid pairing key inside QR code.")

        usedTokens[boot.singleUseToken] = true
        seenNonces[boot.nonce] = true
        return PairingResult.Success(boot)
    }

    @Synchronized
    fun verifyManualCode(
        enteredCode: String,
        nowMs: Long = System.currentTimeMillis(),
    ): PairingResult<ActivePairingSession> {
        checkLockout(nowMs)?.let { return it }
        val session = currentHostedSession
            ?: return recordFailure(PairingError.INVALID_CODE, "No active pairing session. Tap 'Show My QR' first.", nowMs)
        if (session.bootstrap.isExpired(nowMs, skewToleranceMs = 0L)) {
            return recordFailure(PairingError.SESSION_EXPIRED, "Pairing code expired. Tap Regenerate.", nowMs)
        }
        if (session.consumed) {
            return recordFailure(PairingError.TOKEN_ALREADY_USED, "Pairing code already used.", nowMs)
        }
        val cleaned = enteredCode.filter { it.isDigit() }
        if (cleaned.length != 6 || cleaned != session.manualCode) {
            return recordFailure(PairingError.INVALID_CODE, "Incorrect pairing code. Please check and try again.", nowMs)
        }
        session.consumed = true
        usedTokens[session.bootstrap.singleUseToken] = true
        seenNonces[session.bootstrap.nonce] = true
        failedAttempts.clear()
        return PairingResult.Success(session)
    }

    @Synchronized
    fun consumeHostedSessionIfMatch(token: String, nowMs: Long = System.currentTimeMillis()): PairingResult<ActivePairingSession> {
        val s = currentHostedSession ?: return PairingResult.Failure(PairingError.INVALID_PAYLOAD, "No active session")
        if (s.bootstrap.isExpired(nowMs, skewToleranceMs = 0L)) return PairingResult.Failure(PairingError.SESSION_EXPIRED, "Session expired")
        if (s.consumed || usedTokens.containsKey(token)) return PairingResult.Failure(PairingError.TOKEN_ALREADY_USED, "Token already used")
        if (s.bootstrap.singleUseToken != token) return PairingResult.Failure(PairingError.INVALID_PAYLOAD, "Invalid session token")
        s.consumed = true
        usedTokens[token] = true
        return PairingResult.Success(s)
    }

    fun deriveVerificationSas(
        myDeviceId: String,
        peerDeviceId: String,
        sharedSecret: ByteArray,
        nonce: String,
    ): String {
        val ordered = listOf(myDeviceId, peerDeviceId).sorted().joinToString(":")
        val md = MessageDigest.getInstance("SHA-256")
        md.update("ClipBridge-SAS|$ordered|$nonce|".toByteArray(Charsets.UTF_8))
        md.update(sharedSecret)
        val digest = md.digest()
        val num = (((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)) % 900_000 + 100_000
        val s = num.toString()
        return "${s.substring(0, 3)} ${s.substring(3, 6)}"
    }

    fun computeSharedSecret(myEphemeralKp: KeyPair, peerEphemeralPub: PublicKey): ByteArray {
        val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
        ka.init(myEphemeralKp.private)
        ka.doPhase(peerEphemeralPub, true)
        return ka.generateSecret()
    }

    @Synchronized
    fun remainingAttempts(nowMs: Long = System.currentTimeMillis()): Int {
        pruneOldAttempts(nowMs)
        return (maxFailedAttempts - failedAttempts.size).coerceAtLeast(0)
    }

    @Synchronized
    fun resetLockout() {
        failedAttempts.clear()
        lockedUntilMs = 0L
    }

    @Synchronized
    private fun checkLockout(nowMs: Long): PairingResult.Failure? {
        if (nowMs < lockedUntilMs) {
            val remain = lockedUntilMs - nowMs
            val secs = ((remain + 999L) / 1000L).coerceAtLeast(1L)
            return PairingResult.Failure(
                PairingError.RATE_LIMITED,
                "Too many attempts. Try again in ${secs}s.",
                retryAfterMs = remain,
            )
        }
        return null
    }

    private fun recordFailure(err: PairingError, msg: String, nowMs: Long): PairingResult.Failure {
        pruneOldAttempts(nowMs)
        failedAttempts.add(nowMs)
        if (failedAttempts.size >= maxFailedAttempts) {
            lockedUntilMs = nowMs + lockoutWindowMs
            failedAttempts.clear()
            return PairingResult.Failure(
                PairingError.RATE_LIMITED,
                "Too many failed attempts. Locked for ${lockoutWindowMs / 1000}s.",
                retryAfterMs = lockoutWindowMs,
            )
        }
        return PairingResult.Failure(err, msg)
    }

    private fun pruneOldAttempts(nowMs: Long) {
        failedAttempts.removeAll { (nowMs - it) > lockoutWindowMs }
    }
}
