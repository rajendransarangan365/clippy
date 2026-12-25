package com.clipbridge.app

import com.clipbridge.app.core.ConflictAction
import com.clipbridge.app.core.ConflictResolver
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.CryptoEngine
import com.clipbridge.app.core.IncomingClipboardPolicy
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.core.SmartClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated JVM scenario verification covering ClipBridge S01–S86 logic:
 * protocol v1/v2 round-trips, international Unicode, smart classifier, ECDH/AES-256-GCM crypto,
 * replay/tamper defense, conflict ordering, and privacy gating.
 */
class ScenarioMatrixTest {

    private fun roundTripEncrypted(payload: String, senderId: String = "dev-vivo", receiverId: String = "dev-moto"): String {
        val alice = CryptoEngine.generateIdentityKeyPair()
        val bob = CryptoEngine.generateIdentityKeyPair()
        val kAlice = CryptoEngine.deriveSessionKey(alice.private, bob.public, senderId, receiverId)
        val kBob = CryptoEngine.deriveSessionKey(bob.private, alice.public, receiverId, senderId)
        assertTrue("Derived ECDH keys must match", kAlice.contentEquals(kBob))

        val frame = BridgeProtocol.buildClipFrame(
            senderDeviceId = senderId,
            recipientDeviceId = receiverId,
            plaintext = payload,
            seq = 1L,
            sessionKey = kAlice,
        )
        assertEquals(BridgeProtocol.ENC_AES_GCM, frame.enc)
        val wire = BridgeProtocol.encodeFrame(frame)
        val decoded = BridgeProtocol.decodeFrame(wire)
        assertNotNull(decoded)
        assertEquals(frame.transferId, decoded!!.transferId)
        val recovered = BridgeProtocol.extractAndVerifyPayload(decoded, kBob)
        assertNotNull(recovered)
        return recovered!!
    }

    // --- A. Basic & International Clipboard Scenarios (S01–S20) ---

    @Test fun s01_s02_phone_bidirectional_roundtrip() {
        val num = "+919876543210"
        assertEquals(num, roundTripEncrypted(num, "vivo-x300", "moto-z2"))
        assertEquals(num, roundTripEncrypted(num, "moto-z2", "vivo-x300"))
        assertEquals("+91 98765 43210", SmartClassifier.formatDisplay(num))
    }

    @Test fun s03_s07_text_url_email_address_roundtrip() {
        assertEquals("Hello from Android", roundTripEncrypted("Hello from Android"))
        assertEquals("https://example.com/path?a=1&b=2#frag", roundTripEncrypted("https://example.com/path?a=1&b=2#frag"))
        assertEquals("alex.dev@example.org", roundTripEncrypted("alex.dev@example.org"))
        assertEquals("221B Baker Street, London NW1 6XE", roundTripEncrypted("221B Baker Street, London NW1 6XE"))
    }

    @Test fun s08_s09_long_paragraph_and_multiline() {
        val para = "ClipBridge universal clipboard sync. ".repeat(120)
        assertEquals(para, roundTripEncrypted(para))
        val multi = "Line 1\nLine 2\r\nLine 3\n\nLine 5"
        assertEquals(multi, roundTripEncrypted(multi))
    }

    @Test fun s10_s12_unicode_scripts_and_emoji() {
        val samples = listOf(
            "வணக்கம் ClipBridge", // Tamil
            "नमस्ते दुनिया",       // Hindi
            "مرحبا بالعالم",       // Arabic
            "你好世界",             // Chinese
            "こんにちは世界",        // Japanese
            "🚀📋🔒✨ café naïve Ω∑√",
        )
        samples.forEach { assertEquals("Failed for: $it", it, roundTripEncrypted(it)) }
    }

    @Test fun s13_s15_code_json_math_indentation_preserved() {
        val code = "fun greet(name: String) {\n    println(\"Hello, \$name\")\n}"
        assertEquals(code, roundTripEncrypted(code))
        val json = "{\n  \"name\": \"ClipBridge\",\n  \"items\": [1, 2, 3]\n}"
        assertEquals(json, roundTripEncrypted(json))
        val math = "∀x∈ℝ: f(x) = ∑(i=1..n) xᵢ² ≥ 0"
        assertEquals(math, roundTripEncrypted(math))
    }

    @Test fun s17_s20_whitespace_and_oversized_guards() {
        val ws = "   leading and trailing   "
        assertEquals(ws, roundTripEncrypted(ws))

        val huge = "A".repeat(BridgeProtocol.MAX_PLAINTEXT_BYTES + 10)
        val threw = runCatching {
            BridgeProtocol.buildClipFrame("a", "b", huge, 1L)
        }.isFailure
        assertTrue("Oversized payload must be rejected (S18/S85)", threw)
    }

    // --- B. Multi-device & Legacy Interop (S21–S30) ---

    @Test fun s21_s23_broadcast_and_ack_frames() {
        val bcast = BridgeProtocol.buildClipFrame("dev-1", BridgeProtocol.BROADCAST_TARGET, "hi all", 3L)
        assertEquals("*", BridgeProtocol.decodeFrame(BridgeProtocol.encodeFrame(bcast))?.recipientDeviceId)

        val ack = ProtocolFrame(kind = FrameKind.ACK, senderDeviceId = "dev-2", recipientDeviceId = "dev-1", ackFor = bcast.transferId, ackStatus = "APPLIED")
        val decodedAck = BridgeProtocol.decodeFrame(BridgeProtocol.encodeFrame(ack))
        assertEquals(FrameKind.ACK, decodedAck?.kind)
        assertEquals(bcast.transferId, decodedAck?.ackFor)
        assertEquals("APPLIED", decodedAck?.ackStatus)
    }

    @Test fun legacy_v1_backward_compatibility() {
        val v1Wire = BridgeProtocol.encode(BridgeMessage(BridgeProtocol.TYPE_CALL, "+919876543210", 123456L))
        val decoded = BridgeProtocol.decodeFrame(v1Wire)
        assertNotNull(decoded)
        assertEquals(BridgeProtocol.PROTOCOL_VERSION_V1, decoded!!.version)
        assertEquals(ContentType.PHONE, decoded.contentType)
        assertEquals("+919876543210", decoded.payload)
    }

    // --- C. Smart Content Classifier (S31–S40) ---

    @Test fun s31_s40_smart_content_detection() {
        assertEquals(ContentType.PHONE, SmartClassifier.classify("+1 (415) 555-2671").contentType)
        assertEquals(ContentType.EMAIL, SmartClassifier.classify("user.name@example.com").contentType)
        assertEquals(ContentType.URL, SmartClassifier.classify("https://developer.android.com/").contentType)
        assertEquals(ContentType.OTP, SmartClassifier.classify("482910").contentType)
        assertEquals(Sensitivity.SENSITIVE, SmartClassifier.classify("Your OTP code is 938271").sensitivity)
        assertEquals(ContentType.UPI, SmartClassifier.classify("alex@okaxis").contentType)
        assertEquals(ContentType.BANK_ACCOUNT, SmartClassifier.classify("IFSC: SBIN0001234 Account No 123456789012").contentType)
        assertEquals(ContentType.WIFI_PASSWORD, SmartClassifier.classify("WIFI:T:WPA;S:HomeNet;P:SecretPass99;;").contentType)
        assertEquals(Sensitivity.RESTRICTED, SmartClassifier.classify("WIFI:T:WPA;S:HomeNet;P:SecretPass99;;").sensitivity)
        assertEquals(ContentType.TRACKING, SmartClassifier.classify("1Z999AA10123456784").contentType)
        assertEquals(ContentType.CODE, SmartClassifier.classify("fun add(a: Int, b: Int) {\n  return a + b\n}").contentType)
        assertEquals(ContentType.JSON, SmartClassifier.classify("{\"ok\": true, \"count\": 2}").contentType)
    }

    // --- D. Conflict Resolution & Ordering (S30, S48–S55) ---

    @Test fun s30_s48_s51_s55_idempotency_and_lamport_ordering() {
        val resolver = ConflictResolver()
        val first = resolver.evaluateIncoming("tx-1", "n1", incomingSeq = 10L, createdAt = 1000L, senderDeviceId = "dev-a", policy = IncomingClipboardPolicy.AUTO_APPLY, isSensitive = false)
        assertEquals(ConflictAction.ACCEPT_AND_APPLY, first)

        // Duplicate transferId
        val dup = resolver.evaluateIncoming("tx-1", "n2", incomingSeq = 11L, createdAt = 1005L, senderDeviceId = "dev-a", policy = IncomingClipboardPolicy.AUTO_APPLY, isSensitive = false)
        assertEquals(ConflictAction.IGNORE_DUPLICATE, dup)

        // Replay nonce with new transferId
        val replay = resolver.evaluateIncoming("tx-2", "n1", incomingSeq = 12L, createdAt = 1010L, senderDeviceId = "dev-a", policy = IncomingClipboardPolicy.AUTO_APPLY, isSensitive = false)
        assertEquals(ConflictAction.IGNORE_DUPLICATE, replay)

        // Delayed event with higher wall-clock timestamp BUT lower Lamport sequence (clock skew S55!)
        val skewed = resolver.evaluateIncoming("tx-3", "n3", incomingSeq = 5L, createdAt = 9999999L, senderDeviceId = "dev-b", policy = IncomingClipboardPolicy.AUTO_APPLY, isSensitive = false)
        assertEquals(ConflictAction.IGNORE_OUTDATED, skewed)

        // Newer Lamport sequence wins cleanly
        val newer = resolver.evaluateIncoming("tx-4", "n4", incomingSeq = 15L, createdAt = 500L, senderDeviceId = "dev-b", policy = IncomingClipboardPolicy.AUTO_APPLY, isSensitive = false)
        assertEquals(ConflictAction.ACCEPT_AND_APPLY, newer)
    }

    // --- F. Security & Privacy (S76–S86) ---

    @Test fun s77_s85_tamper_and_wrong_key_rejected() {
        val alice = CryptoEngine.generateIdentityKeyPair()
        val bob = CryptoEngine.generateIdentityKeyPair()
        val eve = CryptoEngine.generateIdentityKeyPair()
        val kAlice = CryptoEngine.deriveSessionKey(alice.private, bob.public, "a", "b")
        val kEve = CryptoEngine.deriveSessionKey(eve.private, bob.public, "e", "b")
        assertFalse(kAlice.contentEquals(kEve))

        val frame = BridgeProtocol.buildClipFrame("a", "b", "secret note", 7L, sessionKey = kAlice)
        assertNull("Wrong session key must fail GCM auth", BridgeProtocol.extractAndVerifyPayload(frame, kEve))

        // Tampered seq (bound via AAD) must fail decryption
        val tampered = frame.copy(seq = 99L)
        assertNull("Tampered AAD must fail GCM auth", BridgeProtocol.extractAndVerifyPayload(tampered, kAlice))

        // Corrupt SHA-256 on plaintext frame must be rejected
        val plain = BridgeProtocol.buildClipFrame("a", "b", "hello", 8L, sessionKey = null)
        assertNull(BridgeProtocol.extractAndVerifyPayload(plain.copy(sha256 = "deadbeef"), null))

        // Malformed wire garbage must return null safely
        assertNull(BridgeProtocol.decodeFrame("not-base64!!!@@@"))
        assertNull(BridgeProtocol.decodeFrame(""))
    }

    @Test fun s80_s82_s86_sensitive_gating_masking_and_safe_logging() {
        val resolver = ConflictResolver()
        val otpAction = resolver.evaluateIncoming(
            "tx-otp", "n-otp", incomingSeq = 1L, createdAt = 1L, senderDeviceId = "a",
            policy = IncomingClipboardPolicy.AUTO_APPLY,
            isSensitive = true,
            blockSensitiveAutoApply = true,
        )
        assertEquals("Sensitive OTP must ask user instead of auto-applying", ConflictAction.ASK_USER, otpAction)

        val secretOtp = "482910"
        val masked = SmartClassifier.maskIfSensitive(secretOtp, Sensitivity.SENSITIVE, true)
        assertFalse("Masked value must not expose OTP", masked.contains(secretOtp))

        val log = SmartClassifier.safeMetadataSummary(ContentType.OTP, secretOtp.length, Sensitivity.SENSITIVE)
        assertFalse("Log summary must never expose clipboard text", log.contains(secretOtp))
        assertNotEquals(secretOtp, masked)
    }

    @Test fun base64_codec_matches_edge_lengths() {
        listOf("", "a", "ab", "abc", "abcd", "héllo🌍").forEach { s ->
            val bytes = s.toByteArray(Charsets.UTF_8)
            val enc = CryptoEngine.base64Encode(bytes)
            assertTrue(bytes.contentEquals(CryptoEngine.base64Decode(enc)))
        }
    }
}
