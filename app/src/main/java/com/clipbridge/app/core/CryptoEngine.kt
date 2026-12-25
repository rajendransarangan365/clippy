package com.clipbridge.app.core

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedBlob(
    val ivBase64: String,
    val ciphertextBase64: String,
)

/**
 * Pure JVM / Android-compatible cryptographic engine (no AndroidX dependency):
 * - EC P-256 (secp256r1) device identity keypair
 * - ECDH key agreement -> SHA-256 derived AES-256 session key
 * - AES-256-GCM authenticated encryption (12-byte random IV, 128-bit tag, AAD binding)
 * - SHA-256 integrity hashing & short human-verifiable fingerprint
 * - Pure RFC 4648 Base64 codec (works API 21–37 AND plain JVM JUnit without Robolectric!)
 */
object CryptoEngine {
    private const val EC_ALGO = "EC"
    private const val EC_CURVE = "secp256r1"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    private val rng = SecureRandom()

    fun generateIdentityKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance(EC_ALGO)
        gen.initialize(ECGenParameterSpec(EC_CURVE), rng)
        return gen.generateKeyPair()
    }

    fun decodePublicKey(base64X509: String): PublicKey {
        val bytes = base64Decode(base64X509)
        return KeyFactory.getInstance(EC_ALGO).generatePublic(X509EncodedKeySpec(bytes))
    }

    fun decodePrivateKey(base64Pkcs8: String): PrivateKey {
        val bytes = base64Decode(base64Pkcs8)
        return KeyFactory.getInstance(EC_ALGO).generatePrivate(PKCS8EncodedKeySpec(bytes))
    }

    fun encodeKey(bytes: ByteArray): String = base64Encode(bytes)

    /** Derives a symmetric 256-bit AES session key via ECDH + SHA-256 KDF bound to both device IDs. */
    fun deriveSessionKey(
        myPrivateKey: PrivateKey,
        peerPublicKey: PublicKey,
        myDeviceId: String,
        peerDeviceId: String,
    ): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(myPrivateKey)
        ka.doPhase(peerPublicKey, true)
        val sharedSecret = ka.generateSecret()
        val orderedIds = listOf(myDeviceId, peerDeviceId).sorted().joinToString(":")
        val md = MessageDigest.getInstance("SHA-256")
        md.update("ClipBridge-v2|$orderedIds|".toByteArray(Charsets.UTF_8))
        md.update(sharedSecret)
        return md.digest() // 32 bytes = AES-256
    }

    fun encryptAesGcm(
        sessionKey: ByteArray,
        plaintext: String,
        aad: String = "",
    ): EncryptedBlob {
        val iv = ByteArray(GCM_IV_LEN).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return EncryptedBlob(base64Encode(iv), base64Encode(ct))
    }

    fun decryptAesGcm(
        sessionKey: ByteArray,
        ivBase64: String,
        ciphertextBase64: String,
        aad: String = "",
    ): String {
        val iv = base64Decode(ivBase64)
        require(iv.size == GCM_IV_LEN) { "Invalid GCM IV length" }
        val ct = base64Decode(ciphertextBase64)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    fun randomNonceBase64(numBytes: Int = 12): String =
        base64Encode(ByteArray(numBytes).also { rng.nextBytes(it) })

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Short human-readable fingerprint for verifying peer identity during pairing (e.g., A1B2-C3D4-E5F6). */
    fun publicKeyFingerprint(publicKeyBytes: ByteArray): String {
        val hex = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
            .take(6)
            .joinToString("") { "%02X".format(it) }
        return "${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}"
    }

    // --- Pure Kotlin RFC 4648 Base64 (API 21+ & plain JVM safe) ---

    private const val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_DECODE = IntArray(128) { -1 }.apply {
        for (i in B64_CHARS.indices) this[B64_CHARS[i].code] = i
    }

    fun base64Encode(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val hasB1 = i + 1 < input.size
            val hasB2 = i + 2 < input.size
            val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(B64_CHARS[(triple ushr 18) and 0x3F])
            out.append(B64_CHARS[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) B64_CHARS[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) B64_CHARS[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    fun base64Decode(input: String): ByteArray {
        val clean = input.filter { !it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        require(clean.length % 4 == 0) { "Invalid Base64 length" }
        var pad = 0
        if (clean.endsWith("==")) pad = 2
        else if (clean.endsWith("=")) pad = 1
        val outLen = (clean.length / 4) * 3 - pad
        val out = ByteArray(outLen)
        var i = 0
        var o = 0
        while (i < clean.length) {
            val c0 = decodeChar(clean[i])
            val c1 = decodeChar(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') 0 else decodeChar(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') 0 else decodeChar(clean[i + 3])
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (o < outLen) out[o++] = ((triple ushr 16) and 0xFF).toByte()
            if (o < outLen) out[o++] = ((triple ushr 8) and 0xFF).toByte()
            if (o < outLen) out[o++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out
    }

    private fun decodeChar(ch: Char): Int {
        val v = if (ch.code in 0..127) B64_DECODE[ch.code] else -1
        require(v >= 0) { "Invalid Base64 character" }
        return v
    }
}
