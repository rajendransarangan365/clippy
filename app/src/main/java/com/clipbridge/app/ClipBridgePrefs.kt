package com.clipbridge.app

import android.content.Context
import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.IncomingClipboardPolicy

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class HistoryRetention(val label: String, val millis: Long) {
    MEMORY_ONLY("Memory only", 0L),
    HOURS_24("24 hours", 24L * 60 * 60 * 1000),
    DAYS_7("7 days", 7L * 24 * 60 * 60 * 1000),
    DAYS_30("30 days", 30L * 24 * 60 * 60 * 1000),
}

object ClipBridgePrefs {
    private const val PREFS_NAME = "clipbridge_prefs"
    private const val KEY_AUTO_SEND_CLIP = "auto_send_clip"
    private const val KEY_AUTO_CAPTURE_CALLS = "auto_capture_calls"
    private const val KEY_AUTO_OPEN_DIALER = "auto_open_dialer"
    private const val KEY_NFC_SHARE_ENABLED = "nfc_share_enabled"
    private const val KEY_NFC_PAYLOAD_MODE = "nfc_payload_mode"
    private const val KEY_LAST_DEVICE_ADDR = "last_device_addr"
    private const val KEY_LAST_DEVICE_NAME = "last_device_name"
    private const val KEY_OVERLAY_ON_LEFT = "overlay_on_left"
    private const val KEY_OVERLAY_Y_FRAC = "overlay_y_frac"
    private const val KEY_PERSIST_RECENTS = "persist_recents"
    private const val KEY_SAVED_RECENTS_JSON = "saved_recents_json"
    private const val KEY_BLOCK_SENSITIVE_AUTO = "block_sensitive_auto_sync"
    private const val KEY_INCOMING_POLICY = "incoming_clipboard_policy"
    private const val KEY_HISTORY_RETENTION = "history_retention"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_AUTO_RECONNECT = "auto_reconnect"
    private const val KEY_NFC_STAGED_TEXT = "nfc_staged_text"
    private const val KEY_NFC_STAGED_TYPE = "nfc_staged_type"
    private const val KEY_DEVICE_MODE = "device_mode"
    private const val KEY_REMOTE_DIAL_INTERCEPT = "remote_dial_intercept"
    private const val KEY_REMOTE_DIAL_HOST = "remote_dial_host"
    private const val KEY_REMOTE_DIAL_SIM_SLOT = "remote_dial_sim_slot"
    private const val KEY_REMOTE_DIAL_INSTANT = "remote_dial_instant"
    private const val KEY_REMOTE_DIAL_TARGET_ID = "remote_dial_target_id"
    private const val KEY_REMOTE_DIAL_TARGET_NAME = "remote_dial_target_name"
    private const val KEY_PEER_AVATAR_PREFIX = "peer_avatar_"

    const val NFC_MODE_TEL = "tel"
    const val NFC_MODE_TEXT = "text"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoSendClip(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_SEND_CLIP, true)
    fun setAutoSendClip(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_SEND_CLIP, value).apply()
    }

    fun isAutoCaptureCalls(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_CAPTURE_CALLS, true)
    fun setAutoCaptureCalls(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_CAPTURE_CALLS, value).apply()
    }

    fun isAutoOpenDialer(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_OPEN_DIALER, false)
    fun setAutoOpenDialer(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_OPEN_DIALER, value).apply()
    }

    fun isNfcShareEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_NFC_SHARE_ENABLED, true)
    fun setNfcShareEnabled(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_NFC_SHARE_ENABLED, value).apply()
    }

    fun getNfcPayloadMode(ctx: Context): String = prefs(ctx).getString(KEY_NFC_PAYLOAD_MODE, NFC_MODE_TEL) ?: NFC_MODE_TEL
    fun setNfcPayloadMode(ctx: Context, mode: String) {
        prefs(ctx).edit().putString(KEY_NFC_PAYLOAD_MODE, mode).apply()
    }

    fun getLastDeviceAddress(ctx: Context): String? = prefs(ctx).getString(KEY_LAST_DEVICE_ADDR, null)
    fun getLastDeviceName(ctx: Context): String? = prefs(ctx).getString(KEY_LAST_DEVICE_NAME, null)

    fun setLastDevice(ctx: Context, address: String, name: String) {
        prefs(ctx).edit()
            .putString(KEY_LAST_DEVICE_ADDR, address)
            .putString(KEY_LAST_DEVICE_NAME, name)
            .apply()
    }

    fun isOverlayOnLeft(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_OVERLAY_ON_LEFT, false)
    fun setOverlayOnLeft(ctx: Context, onLeft: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_OVERLAY_ON_LEFT, onLeft).apply()
    }

    fun getOverlayYFraction(ctx: Context): Float = prefs(ctx).getFloat(KEY_OVERLAY_Y_FRAC, 0.30f)
    fun setOverlayYFraction(ctx: Context, frac: Float) {
        prefs(ctx).edit().putFloat(KEY_OVERLAY_Y_FRAC, frac.coerceIn(0.12f, 0.82f)).apply()
    }

    fun isPersistRecents(ctx: Context): Boolean = getHistoryRetention(ctx) != HistoryRetention.MEMORY_ONLY
    fun setPersistRecents(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_PERSIST_RECENTS, enabled).apply()
        setHistoryRetention(ctx, if (enabled) HistoryRetention.DAYS_7 else HistoryRetention.MEMORY_ONLY)
        if (!enabled) clearSavedRecents(ctx)
    }

    fun getHistoryRetention(ctx: Context): HistoryRetention {
        val raw = prefs(ctx).getString(KEY_HISTORY_RETENTION, null)
        if (raw != null) {
            return runCatching { HistoryRetention.valueOf(raw) }.getOrDefault(HistoryRetention.MEMORY_ONLY)
        }
        return if (prefs(ctx).getBoolean(KEY_PERSIST_RECENTS, false)) HistoryRetention.DAYS_7 else HistoryRetention.MEMORY_ONLY
    }

    fun setHistoryRetention(ctx: Context, retention: HistoryRetention) {
        prefs(ctx).edit()
            .putString(KEY_HISTORY_RETENTION, retention.name)
            .putBoolean(KEY_PERSIST_RECENTS, retention != HistoryRetention.MEMORY_ONLY)
            .apply()
    }

    fun isBlockSensitiveAutoSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BLOCK_SENSITIVE_AUTO, true)
    fun setBlockSensitiveAutoSync(ctx: Context, block: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_BLOCK_SENSITIVE_AUTO, block).apply()
    }

    fun getIncomingPolicy(ctx: Context): IncomingClipboardPolicy {
        val raw = prefs(ctx).getString(KEY_INCOMING_POLICY, IncomingClipboardPolicy.ASK_BEFORE_APPLY.name)
        return runCatching { IncomingClipboardPolicy.valueOf(raw ?: "") }.getOrDefault(IncomingClipboardPolicy.ASK_BEFORE_APPLY)
    }

    fun setIncomingPolicy(ctx: Context, policy: IncomingClipboardPolicy) {
        prefs(ctx).edit().putString(KEY_INCOMING_POLICY, policy.name).apply()
    }

    fun getThemeMode(ctx: Context): ThemeMode {
        val raw = prefs(ctx).getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        return runCatching { ThemeMode.valueOf(raw ?: "") }.getOrDefault(ThemeMode.SYSTEM)
    }

    fun setThemeMode(ctx: Context, mode: ThemeMode) {
        prefs(ctx).edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    fun isAutoReconnect(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_RECONNECT, true)
    fun setAutoReconnect(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    fun getDeviceMode(ctx: Context): DeviceMode {
        val raw = prefs(ctx).getString(KEY_DEVICE_MODE, DeviceMode.SEND.name)
        return runCatching { DeviceMode.valueOf(raw ?: "") }.getOrDefault(DeviceMode.SEND)
    }

    fun setDeviceMode(ctx: Context, mode: DeviceMode) {
        prefs(ctx).edit().putString(KEY_DEVICE_MODE, mode.name).apply()
    }

    fun isReceiveMode(ctx: Context): Boolean = getDeviceMode(ctx) == DeviceMode.RECEIVE
    fun isSendMode(ctx: Context): Boolean = getDeviceMode(ctx) == DeviceMode.SEND

    // --- Remote SIM Call Handoff (Bluetooth Dial-Bridge) ---
    fun isRemoteDialInterceptEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_REMOTE_DIAL_INTERCEPT, false)
    fun setRemoteDialInterceptEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_REMOTE_DIAL_INTERCEPT, enabled).apply()
    }

    fun isRemoteDialHostEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_REMOTE_DIAL_HOST, false)
    fun setRemoteDialHostEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_REMOTE_DIAL_HOST, enabled).apply()
    }

    fun getRemoteDialSimSlot(ctx: Context): Int = prefs(ctx).getInt(KEY_REMOTE_DIAL_SIM_SLOT, -1)
    fun setRemoteDialSimSlot(ctx: Context, slot: Int) {
        prefs(ctx).edit().putInt(KEY_REMOTE_DIAL_SIM_SLOT, slot).apply()
    }

    fun isRemoteDialInstant(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_REMOTE_DIAL_INSTANT, false)
    fun setRemoteDialInstant(ctx: Context, instant: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_REMOTE_DIAL_INSTANT, instant).apply()
    }

    fun getRemoteDialTargetId(ctx: Context): String? =
        prefs(ctx).getString(KEY_REMOTE_DIAL_TARGET_ID, null)?.takeIf { it.isNotBlank() }

    fun getRemoteDialTargetName(ctx: Context): String? =
        prefs(ctx).getString(KEY_REMOTE_DIAL_TARGET_NAME, null)?.takeIf { it.isNotBlank() }

    fun setRemoteDialTarget(ctx: Context, deviceId: String?, deviceName: String?) {
        val ed = prefs(ctx).edit()
        if (deviceId.isNullOrBlank()) {
            ed.remove(KEY_REMOTE_DIAL_TARGET_ID).remove(KEY_REMOTE_DIAL_TARGET_NAME)
        } else {
            ed.putString(KEY_REMOTE_DIAL_TARGET_ID, deviceId)
                .putString(KEY_REMOTE_DIAL_TARGET_NAME, deviceName.orEmpty())
        }
        ed.apply()
    }

    fun getPeerAvatar(ctx: Context, deviceId: String?): String? =
        if (deviceId.isNullOrBlank()) null else prefs(ctx).getString(KEY_PEER_AVATAR_PREFIX + deviceId, null)

    fun setPeerAvatar(ctx: Context, deviceId: String, avatarKey: String) {
        if (deviceId.isBlank() || avatarKey.isBlank()) return
        prefs(ctx).edit().putString(KEY_PEER_AVATAR_PREFIX + deviceId, avatarKey).apply()
    }

    fun setNfcStagedClip(ctx: Context, text: String, type: String) {
        prefs(ctx).edit()
            .putString(KEY_NFC_STAGED_TEXT, text)
            .putString(KEY_NFC_STAGED_TYPE, type)
            .apply()
    }

    fun getNfcStagedText(ctx: Context): String? = prefs(ctx).getString(KEY_NFC_STAGED_TEXT, null)
    fun getNfcStagedType(ctx: Context): String = prefs(ctx).getString(KEY_NFC_STAGED_TYPE, BridgeProtocol.TYPE_CLIP) ?: BridgeProtocol.TYPE_CLIP
    fun clearNfcStaged(ctx: Context) {
        prefs(ctx).edit().remove(KEY_NFC_STAGED_TEXT).remove(KEY_NFC_STAGED_TYPE).apply()
    }

    fun getSavedRecentsJson(ctx: Context): String? = prefs(ctx).getString(KEY_SAVED_RECENTS_JSON, null)
    fun setSavedRecentsJson(ctx: Context, json: String) {
        prefs(ctx).edit().putString(KEY_SAVED_RECENTS_JSON, json).apply()
    }
    fun clearSavedRecents(ctx: Context) {
        prefs(ctx).edit().remove(KEY_SAVED_RECENTS_JSON).apply()
    }
}

