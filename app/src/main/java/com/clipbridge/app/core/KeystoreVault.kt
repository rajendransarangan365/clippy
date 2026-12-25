package com.clipbridge.app.core

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore wrapper (API 23+) used to encrypt locally stored
 * private identity material and pairing credentials (Section 2).
 * Safely degrades on API 21–22 (noBackupFilesDir private storage).
 */
object KeystoreVault {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "ClipBridgeMasterKey_v2"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "KS1:"

    private fun getOrCreateKey(): SecretKey? {
        if (Build.VERSION.SDK_INT < 23) return null
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            gen.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            gen.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    fun protect(plaintext: String): String {
        val key = getOrCreateKey() ?: return plaintext
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            "$PREFIX${CryptoEngine.base64Encode(iv)}:${CryptoEngine.base64Encode(ct)}"
        } catch (_: Throwable) {
            plaintext
        }
    }

    fun unprotect(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        val key = getOrCreateKey() ?: return stored
        return try {
            val parts = stored.removePrefix(PREFIX).split(':')
            if (parts.size != 2) return stored
            val iv = CryptoEngine.base64Decode(parts[0])
            val ct = CryptoEngine.base64Decode(parts[1])
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }
}
