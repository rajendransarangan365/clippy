package com.clipbridge.app

import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.CryptoEngine
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.core.SmartClassifier
import java.util.UUID

/**
 * Unified legacy + v2 frame types.
 * Keeps existing v1 API (`BridgeMessage`, `TYPE_CALL`, `TYPE_CLIP`, `TYPE_PING`, `encode`, `decode`)
 * 100% intact while adding full Protocol v2 envelope support!
 */
enum class ClipKind { PHONE, URL, OTP, TEXT }

enum class FrameKind { HELLO, HELLO_ACK, CLIP, ACK, PING, REJECT, DIAL_REQ, DIAL_STATUS, DIAL_END, INCOMING_CALL, CALL_ACTION }

data class BridgeMessage(
    val type: String, // "call" | "clip" | "ping"
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
)

data class ProtocolFrame(
    val version: Int = BridgeProtocol.PROTOCOL_VERSION_V2,
    val kind: FrameKind = FrameKind.CLIP,
    val transferId: String = UUID.randomUUID().toString(),
    val eventId: String = UUID.randomUUID().toString(),
    val senderDeviceId: String = "",
    val recipientDeviceId: String = BridgeProtocol.BROADCAST_TARGET,
    val contentType: ContentType = ContentType.TEXT,
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    val contentLength: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val seq: Long = 0L,
    val nonce: String = "",
    val enc: String = BridgeProtocol.ENC_NONE,
    val iv: String = "",
    val sha256: String = "",
    val payload: String = "",
    val ackFor: String = "",
    val ackStatus: String = "",
    val deviceName: String = "",
    val avatar: String = "",
    val platform: String = "ANDROID",
    val publicKey: String = "",
    val transports: List<String> = emptyList(),
)

object BridgeProtocol {
    const val PROTOCOL_VERSION_V1 = 1
    const val PROTOCOL_VERSION_V2 = 2

    const val TYPE_CALL = "call"
    const val TYPE_CLIP = "clip"
    const val TYPE_PING = "ping"

    const val BROADCAST_TARGET = "*"
    const val ENC_NONE = "none"
    const val ENC_AES_GCM = "aes-gcm"

    // Strict DoS / validation guards (S18, S85)
    const val MAX_PLAINTEXT_BYTES = 256 * 1024 // 256 KB UTF-8
    const val MAX_ENCODED_FRAME_BYTES = 384 * 1024 // 384 KB Base64 frame

    // --- Legacy v1 encode (retained for backward interop) ---
    fun encode(msg: BridgeMessage): String {
        val json = buildString {
            append('{')
            append("\"type\":\"").append(escapeJson(msg.type)).append("\",")
            append("\"text\":\"").append(escapeJson(msg.text)).append("\",")
            append("\"ts\":").append(msg.timestamp)
            append('}')
        }
        return CryptoEngine.base64Encode(json.toByteArray(Charsets.UTF_8))
    }

    // --- Protocol v2 encode ---
    fun encodeFrame(frame: ProtocolFrame): String {
        val json = buildString {
            append('{')
            append("\"v\":").append(frame.version).append(',')
            append("\"kind\":\"").append(frame.kind.name).append("\",")
            append("\"transferId\":\"").append(escapeJson(frame.transferId)).append("\",")
            append("\"eventId\":\"").append(escapeJson(frame.eventId)).append("\",")
            append("\"senderDeviceId\":\"").append(escapeJson(frame.senderDeviceId)).append("\",")
            append("\"recipientDeviceId\":\"").append(escapeJson(frame.recipientDeviceId)).append("\",")
            append("\"contentType\":\"").append(frame.contentType.name).append("\",")
            append("\"sensitivity\":\"").append(frame.sensitivity.name).append("\",")
            append("\"contentLength\":").append(frame.contentLength).append(',')
            append("\"createdAt\":").append(frame.createdAt).append(',')
            append("\"seq\":").append(frame.seq).append(',')
            append("\"nonce\":\"").append(escapeJson(frame.nonce)).append("\",")
            append("\"enc\":\"").append(escapeJson(frame.enc)).append("\",")
            append("\"iv\":\"").append(escapeJson(frame.iv)).append("\",")
            append("\"sha256\":\"").append(escapeJson(frame.sha256)).append("\",")
            append("\"payload\":\"").append(escapeJson(frame.payload)).append("\",")
            append("\"ackFor\":\"").append(escapeJson(frame.ackFor)).append("\",")
            append("\"ackStatus\":\"").append(escapeJson(frame.ackStatus)).append("\",")
            append("\"deviceName\":\"").append(escapeJson(frame.deviceName)).append("\",")
            append("\"avatar\":\"").append(escapeJson(frame.avatar)).append("\",")
            append("\"platform\":\"").append(escapeJson(frame.platform)).append("\",")
            append("\"publicKey\":\"").append(escapeJson(frame.publicKey)).append("\",")
            append("\"transports\":[")
            frame.transports.forEachIndexed { idx, t ->
                if (idx > 0) append(',')
                append('"').append(escapeJson(t)).append('"')
            }
            append("]}")
        }
        val encoded = CryptoEngine.base64Encode(json.toByteArray(Charsets.UTF_8))
        require(encoded.length <= MAX_ENCODED_FRAME_BYTES) {
            "Encoded frame exceeds max limit (${encoded.length} > $MAX_ENCODED_FRAME_BYTES)"
        }
        return encoded
    }

    /** Unified decoder supporting BOTH Protocol v2 envelopes and legacy v1 frames. */
    fun decodeFrame(line: String): ProtocolFrame? {
        if (line.isBlank()) return null
        val trimmed = line.trim()
        if (trimmed.length > MAX_ENCODED_FRAME_BYTES) return null
        return try {
            val raw = String(CryptoEngine.base64Decode(trimmed), Charsets.UTF_8)
            if (!raw.startsWith("{") || !raw.endsWith("}")) return null
            val fields = parseSimpleJsonObject(raw) ?: return null
            val version = fields["v"]?.toIntOrNull()
            if (version != null && version >= PROTOCOL_VERSION_V2) {
                val kindName = fields["kind"] ?: return null
                val kind = runCatching { FrameKind.valueOf(kindName) }.getOrNull() ?: return null
                val ctName = fields["contentType"] ?: ContentType.TEXT.name
                val contentType = runCatching { ContentType.valueOf(ctName) }.getOrDefault(ContentType.TEXT)
                val sensName = fields["sensitivity"] ?: Sensitivity.NORMAL.name
                val sensitivity = runCatching { Sensitivity.valueOf(sensName) }.getOrDefault(Sensitivity.NORMAL)
                val payload = fields["payload"].orEmpty()
                if (payload.toByteArray(Charsets.UTF_8).size > MAX_ENCODED_FRAME_BYTES) return null
                ProtocolFrame(
                    version = version,
                    kind = kind,
                    transferId = fields["transferId"]?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                    eventId = fields["eventId"]?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                    senderDeviceId = fields["senderDeviceId"].orEmpty(),
                    recipientDeviceId = fields["recipientDeviceId"] ?: BROADCAST_TARGET,
                    contentType = contentType,
                    sensitivity = sensitivity,
                    contentLength = fields["contentLength"]?.toIntOrNull() ?: payload.length,
                    createdAt = fields["createdAt"]?.toLongOrNull() ?: System.currentTimeMillis(),
                    seq = fields["seq"]?.toLongOrNull() ?: 0L,
                    nonce = fields["nonce"].orEmpty(),
                    enc = fields["enc"] ?: ENC_NONE,
                    iv = fields["iv"].orEmpty(),
                    sha256 = fields["sha256"].orEmpty(),
                    payload = payload,
                    ackFor = fields["ackFor"].orEmpty(),
                    ackStatus = fields["ackStatus"].orEmpty(),
                    deviceName = fields["deviceName"].orEmpty(),
                    avatar = fields["avatar"].orEmpty(),
                    platform = fields["platform"] ?: "ANDROID",
                    publicKey = fields["publicKey"].orEmpty(),
                    transports = parseStringArray(fields["transports"].orEmpty()),
                )
            } else {
                // Legacy v1 frame fallback
                val type = fields["type"] ?: TYPE_CLIP
                val text = fields["text"].orEmpty()
                if (text.toByteArray(Charsets.UTF_8).size > MAX_PLAINTEXT_BYTES) return null
                val ts = fields["ts"]?.toLongOrNull() ?: System.currentTimeMillis()
                val cls = SmartClassifier.classify(text, type)
                ProtocolFrame(
                    version = PROTOCOL_VERSION_V1,
                    kind = if (type == TYPE_PING) FrameKind.PING else FrameKind.CLIP,
                    contentType = cls.contentType,
                    sensitivity = cls.sensitivity,
                    contentLength = text.toByteArray(Charsets.UTF_8).size,
                    createdAt = ts,
                    sha256 = if (text.isNotEmpty()) CryptoEngine.sha256Hex(text) else "",
                    payload = text,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Legacy convenience decoder returning BridgeMessage for v1 callers. */
    fun decode(line: String): BridgeMessage? {
        val frame = decodeFrame(line) ?: return null
        val type = when {
            frame.kind == FrameKind.PING -> TYPE_PING
            frame.contentType == ContentType.PHONE -> TYPE_CALL
            else -> TYPE_CLIP
        }
        return BridgeMessage(type, frame.payload, frame.createdAt)
    }

    /** Helper to build a validated, optionally AES-256-GCM encrypted v2 CLIP frame. */
    fun buildClipFrame(
        senderDeviceId: String,
        recipientDeviceId: String,
        plaintext: String,
        seq: Long,
        hintType: String? = null,
        sessionKey: ByteArray? = null,
        transferId: String = UUID.randomUUID().toString(),
        eventId: String = UUID.randomUUID().toString(),
    ): ProtocolFrame {
        val utf8Len = plaintext.toByteArray(Charsets.UTF_8).size
        require(utf8Len <= MAX_PLAINTEXT_BYTES) {
            "Payload exceeds max allowed size ($utf8Len > $MAX_PLAINTEXT_BYTES bytes)"
        }
        val cls = SmartClassifier.classify(plaintext, hintType)
        val sha = CryptoEngine.sha256Hex(plaintext)
        val nonce = CryptoEngine.randomNonceBase64(12)
        val aad = "$transferId|$senderDeviceId|$seq"

        return if (sessionKey != null && sessionKey.size == 32) {
            val enc = CryptoEngine.encryptAesGcm(sessionKey, plaintext, aad)
            ProtocolFrame(
                version = PROTOCOL_VERSION_V2,
                kind = FrameKind.CLIP,
                transferId = transferId,
                eventId = eventId,
                senderDeviceId = senderDeviceId,
                recipientDeviceId = recipientDeviceId,
                contentType = cls.contentType,
                sensitivity = cls.sensitivity,
                contentLength = utf8Len,
                createdAt = System.currentTimeMillis(),
                seq = seq,
                nonce = nonce,
                enc = ENC_AES_GCM,
                iv = enc.ivBase64,
                sha256 = sha,
                payload = enc.ciphertextBase64,
            )
        } else {
            ProtocolFrame(
                version = PROTOCOL_VERSION_V2,
                kind = FrameKind.CLIP,
                transferId = transferId,
                eventId = eventId,
                senderDeviceId = senderDeviceId,
                recipientDeviceId = recipientDeviceId,
                contentType = cls.contentType,
                sensitivity = cls.sensitivity,
                contentLength = utf8Len,
                createdAt = System.currentTimeMillis(),
                seq = seq,
                nonce = nonce,
                enc = ENC_NONE,
                sha256 = sha,
                payload = plaintext,
            )
        }
    }

    /** Helper to build a validated, optionally AES-256-GCM encrypted v2 DIAL_REQ frame. */
    fun buildDialRequestFrame(
        senderDeviceId: String,
        recipientDeviceId: String,
        dialNumber: String,
        seq: Long,
        sessionKey: ByteArray? = null,
        transferId: String = UUID.randomUUID().toString(),
    ): ProtocolFrame {
        val base = buildClipFrame(
            senderDeviceId = senderDeviceId,
            recipientDeviceId = recipientDeviceId,
            plaintext = dialNumber,
            seq = seq,
            hintType = TYPE_CALL,
            sessionKey = sessionKey,
            transferId = transferId,
        )
        return base.copy(kind = FrameKind.DIAL_REQ, contentType = ContentType.PHONE)
    }

    /** Decrypts (if AES-GCM) and verifies SHA-256 integrity of a received CLIP frame. */
    fun extractAndVerifyPayload(frame: ProtocolFrame, sessionKey: ByteArray?): String? {
        if (frame.contentLength > MAX_PLAINTEXT_BYTES) return null
        val plaintext = when (frame.enc) {
            ENC_AES_GCM -> {
                if (sessionKey == null || sessionKey.size != 32 || frame.iv.isBlank()) return null
                val aad = "${frame.transferId}|${frame.senderDeviceId}|${frame.seq}"
                runCatching {
                    CryptoEngine.decryptAesGcm(sessionKey, frame.iv, frame.payload, aad)
                }.getOrNull() ?: return null
            }
            ENC_NONE -> frame.payload
            else -> return null
        }
        if (plaintext.toByteArray(Charsets.UTF_8).size > MAX_PLAINTEXT_BYTES) return null
        if (frame.sha256.isNotBlank() && CryptoEngine.sha256Hex(plaintext) != frame.sha256) {
            return null // Integrity check failed (tampered or corrupted)!
        }
        return plaintext
    }

    // --- Existing helper APIs preserved 100% ---
    fun normalizePhoneNumber(raw: String): String = SmartClassifier.normalizePhoneNumber(raw)
    fun looksLikePhoneNumber(raw: String): Boolean = SmartClassifier.looksLikePhoneNumber(raw)
    fun looksLikeOtp(raw: String): Boolean = SmartClassifier.looksLikeOtp(raw)
    fun looksLikeUrl(raw: String): Boolean = SmartClassifier.looksLikeUrl(raw)

    fun classify(raw: String, explicitType: String? = null): ClipKind {
        return when (SmartClassifier.classify(raw, explicitType).contentType) {
            ContentType.URL -> ClipKind.URL
            ContentType.OTP -> ClipKind.OTP
            ContentType.PHONE -> ClipKind.PHONE
            else -> ClipKind.TEXT
        }
    }

    fun formatDisplay(raw: String): String = SmartClassifier.formatDisplay(raw)

    // --- Minimal strict RFC 8259 JSON escaping/parsing (zero Android dependency, full Unicode/newline/code preservation!) ---

    internal fun escapeJson(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun parseSimpleJsonObject(json: String): Map<String, String>? {
        val map = LinkedHashMap<String, String>()
        var i = 0
        val n = json.length
        fun skipWs() { while (i < n && json[i].isWhitespace()) i++ }
        fun readString(): String? {
            if (i >= n || json[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = json[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= n) return null
                        when (val esc = json[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > n) return null
                                val code = json.substring(i, i + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }

        skipWs()
        if (i >= n || json[i++] != '{') return null
        skipWs()
        if (i < n && json[i] == '}') return map
        while (i < n) {
            skipWs()
            val key = readString() ?: return null
            skipWs()
            if (i >= n || json[i++] != ':') return null
            skipWs()
            if (i >= n) return null
            val value = when (json[i]) {
                '"' -> readString() ?: return null
                '[' -> {
                    val start = i
                    var depth = 0
                    while (i < n) {
                        val c = json[i]
                        if (c == '"') { readString() ?: return null; continue }
                        if (c == '[') depth++
                        else if (c == ']') { depth--; i++; if (depth == 0) break; continue }
                        i++
                    }
                    json.substring(start, i)
                }
                else -> {
                    val start = i
                    while (i < n && json[i] != ',' && json[i] != '}' && !json[i].isWhitespace()) i++
                    json.substring(start, i)
                }
            }
            map[key] = value
            skipWs()
            if (i >= n) return null
            when (json[i]) {
                ',' -> i++
                '}' -> return map
                else -> return null
            }
        }
        return null
    }

    private fun parseStringArray(rawArray: String): List<String> {
        val t = rawArray.trim()
        if (!t.startsWith("[") || !t.endsWith("]")) return emptyList()
        val inner = t.substring(1, t.length - 1).trim()
        if (inner.isEmpty()) return emptyList()
        return inner.split(",").map { it.trim().trim('"') }.filter { it.isNotEmpty() }
    }
}
