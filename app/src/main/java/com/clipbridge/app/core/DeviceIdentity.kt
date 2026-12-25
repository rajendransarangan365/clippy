package com.clipbridge.app.core

import android.content.Context
import android.os.Build
import java.io.File
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.util.UUID

data class LocalDeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val publicKeyBase64: String,
    val fingerprint: String,
    val avatarKey: String = "blue",
)

/**
 * Persistent cryptographic device identity (S76).
 * Uses `noBackupFilesDir` (API 21+) and `allowBackup="false"` so credentials are never synced to cloud backup.
 */
object DeviceIdentity {
    private const val PREFS_NAME = "clipbridge_identity"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEY_AVATAR_KEY = "avatar_key"
    private const val PRIV_FILE = "identity_ec_priv.key"
    private const val PUB_FILE = "identity_ec_pub.key"

    @Volatile private var cachedInfo: LocalDeviceInfo? = null
    @Volatile private var cachedPrivateKey: PrivateKey? = null
    @Volatile private var cachedPublicKey: PublicKey? = null

    @Synchronized
    fun get(ctx: Context): LocalDeviceInfo {
        cachedInfo?.let { return it }
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val deviceId = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also {
                prefs.edit().putString(KEY_DEVICE_ID, it).apply()
            }
        val defaultName = buildDefaultName()
        val deviceName = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultName
        val avatarKey = prefs.getString(KEY_AVATAR_KEY, null)?.takeIf { it.isNotBlank() } ?: "blue"

        val (pub, priv) = loadOrCreateKeyPair(app)
        cachedPublicKey = pub
        cachedPrivateKey = priv
        val pubB64 = CryptoEngine.encodeKey(pub.encoded)
        val fp = CryptoEngine.publicKeyFingerprint(pub.encoded)

        val info = LocalDeviceInfo(
            deviceId = deviceId,
            deviceName = deviceName,
            platform = "ANDROID",
            publicKeyBase64 = pubB64,
            fingerprint = fp,
            avatarKey = avatarKey,
        )
        cachedInfo = info
        return info
    }

    @Synchronized
    fun privateKey(ctx: Context): PrivateKey {
        cachedPrivateKey?.let { return it }
        get(ctx)
        return cachedPrivateKey!!
    }

    @Synchronized
    fun setDeviceName(ctx: Context, name: String) {
        val cleaned = name.trim().take(48).ifBlank { buildDefaultName() }
        val prefs = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_DEVICE_NAME, cleaned).apply()
        cachedInfo = cachedInfo?.copy(deviceName = cleaned)
    }

    @Synchronized
    fun setAvatarKey(ctx: Context, avatarKey: String) {
        val valid = DeviceAvatar.byKey(avatarKey).key
        val prefs = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_AVATAR_KEY, valid).apply()
        cachedInfo = cachedInfo?.copy(avatarKey = valid)
    }

    private fun buildDefaultName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val mfg = Build.MANUFACTURER?.trim().orEmpty()
        return when {
            model.isBlank() -> "Android Device"
            mfg.isBlank() || model.startsWith(mfg, ignoreCase = true) -> model
            else -> "${mfg.replaceFirstChar { it.uppercase() }} $model"
        }
    }

    private fun loadOrCreateKeyPair(app: Context): Pair<PublicKey, PrivateKey> {
        val dir = if (Build.VERSION.SDK_INT >= 21) app.noBackupFilesDir else app.filesDir
        val privFile = File(dir, PRIV_FILE)
        val pubFile = File(dir, PUB_FILE)
        if (privFile.exists() && pubFile.exists()) {
            try {
                val rawPriv = KeystoreVault.unprotect(privFile.readText())
                if (rawPriv.isNotBlank()) {
                    val priv = CryptoEngine.decodePrivateKey(rawPriv)
                    val pub = CryptoEngine.decodePublicKey(pubFile.readText())
                    return pub to priv
                }
            } catch (_: Throwable) {
                // Regenerate corrupted key material cleanly.
            }
        }
        val kp: KeyPair = CryptoEngine.generateIdentityKeyPair()
        privFile.writeText(KeystoreVault.protect(CryptoEngine.encodeKey(kp.private.encoded)))
        pubFile.writeText(CryptoEngine.encodeKey(kp.public.encoded))
        return kp.public to kp.private
    }
}
