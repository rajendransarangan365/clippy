package com.clipbridge.app

import android.content.Context
import com.clipbridge.app.core.ClipboardEventRecord
import com.clipbridge.app.core.DeviceIdentity
import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.LocalDatabase
import com.clipbridge.app.core.ModePolicy
import com.clipbridge.app.core.SmartClassifier
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

data class RecentItem(
    val text: String,
    val type: String, // BridgeProtocol.TYPE_CALL | BridgeProtocol.TYPE_CLIP
    val source: String, // "dialer" | "clipboard" | "manual" | "received" | "nfc" | "clipy" | "sent"
    val timestamp: Long = System.currentTimeMillis(),
    val status: String = "Ready", // "Sent" | "Delivered" | "Received" | "Queued" | "Copied" | "Staged" | "Blocked" | "Failed"
    val eventId: String = UUID.randomUUID().toString(),
)

/**
 * Unified history store backed by memory by default and SQLite (`LocalDatabase`) when retention
 * is opted in (24h / 7d / 30d). Supports individual deletion, pruning, and transfer status updates.
 */
object RecentClipStore {
    private const val MAX_ITEMS = 50
    val items = CopyOnWriteArrayList<RecentItem>()

    @Volatile var selectedForNfc: RecentItem? = null
    @Volatile private var appCtx: Context? = null

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        val retention = ClipBridgePrefs.getHistoryRetention(app)
        if (retention != HistoryRetention.MEMORY_ONLY && items.isEmpty()) {
            try {
                val db = LocalDatabase.get(app)
                db.pruneExpired()
                db.getRecentEvents(MAX_ITEMS).forEach { ev ->
                    val type = if (ev.contentType.name == "PHONE") BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
                    items.add(
                        RecentItem(
                            text = ev.payload,
                            type = type,
                            source = ev.direction,
                            timestamp = ev.createdAt,
                            status = ev.status,
                            eventId = ev.eventId,
                        ),
                    )
                }
                selectedForNfc = items.firstOrNull()
            } catch (_: Throwable) {}
        }
    }

    fun record(
        text: String,
        type: String,
        source: String,
        status: String = when (source) {
            "received", "nfc" -> "Received"
            "sent" -> "Sent"
            "clipboard" -> "Copied"
            else -> "Staged"
        },
        eventId: String = UUID.randomUUID().toString(),
        seq: Long = 0L,
    ): RecentItem? {
        // Keep intentional whitespace when copying code/text, only drop completely empty strings.
        if (text.isEmpty() || text.isBlank()) return null
        val existing = items.firstOrNull { it.text == text }
        if (existing != null) items.remove(existing)
        val entry = RecentItem(text, type, source, System.currentTimeMillis(), status, eventId)
        items.add(0, entry)
        while (items.size > MAX_ITEMS) {
            items.removeAt(items.size - 1)
        }
        val mode = appCtx?.let { ClipBridgePrefs.getDeviceMode(it) } ?: DeviceMode.SEND
        if (ModePolicy.shouldStageForNfc(mode, source)) {
            selectedForNfc = entry
            appCtx?.let { ClipBridgePrefs.setNfcStagedClip(it, entry.text, entry.type) }
        }
        persistIfEnabled(entry, seq)
        return entry
    }

    fun updateStatus(text: String, status: String, newSource: String? = null) {
        val idx = items.indexOfFirst { it.text == text }
        if (idx < 0) return
        val prev = items[idx]
        val updated = prev.copy(
            source = newSource ?: prev.source,
            status = status,
            timestamp = System.currentTimeMillis(),
        )
        items[idx] = updated
        if (selectedForNfc?.text == text) selectedForNfc = updated
        persistIfEnabled(updated, 0L)
    }

    fun updateStatusByEventId(eventId: String, status: String) {
        val idx = items.indexOfFirst { it.eventId == eventId }
        if (idx < 0) return
        val prev = items[idx]
        val updated = prev.copy(status = status)
        items[idx] = updated
        if (selectedForNfc?.eventId == eventId) selectedForNfc = updated
        persistIfEnabled(updated, 0L)
    }

    fun deleteItem(item: RecentItem) {
        items.removeAll { it.eventId == item.eventId }
        if (selectedForNfc?.eventId == item.eventId) {
            selectedForNfc = items.firstOrNull()
        }
        appCtx?.let {
            try { LocalDatabase.get(it).deleteEvent(item.eventId) } catch (_: Throwable) {}
        }
    }

    fun clear() {
        items.clear()
        selectedForNfc = null
        appCtx?.let {
            ClipBridgePrefs.clearSavedRecents(it)
            ClipBridgePrefs.clearNfcStaged(it)
            try { LocalDatabase.get(it).clearAllHistory() } catch (_: Throwable) {}
        }
    }

    fun syncPersistencePreference(ctx: Context, enabled: Boolean) {
        val retention = if (enabled) HistoryRetention.DAYS_7 else HistoryRetention.MEMORY_ONLY
        applyRetention(ctx, retention)
    }

    fun applyRetention(ctx: Context, retention: HistoryRetention) {
        val app = ctx.applicationContext
        appCtx = app
        ClipBridgePrefs.setHistoryRetention(app, retention)
        try {
            val db = LocalDatabase.get(app)
            if (retention == HistoryRetention.MEMORY_ONLY) {
                db.clearAllHistory()
            } else {
                db.pruneExpired()
                items.forEach { persistIfEnabled(it, 0L) }
            }
        } catch (_: Throwable) {}
    }

    fun getNfcItem(): RecentItem? {
        selectedForNfc?.let { return it }
        items.firstOrNull()?.let { return it }
        val ctx = appCtx ?: return null
        val saved = ClipBridgePrefs.getNfcStagedText(ctx)?.takeIf { it.isNotBlank() } ?: return null
        val type = ClipBridgePrefs.getNfcStagedType(ctx)
        return RecentItem(saved, type, "staged", System.currentTimeMillis(), "Staged")
    }

    private fun persistIfEnabled(entry: RecentItem, seq: Long) {
        val ctx = appCtx ?: return
        val retention = ClipBridgePrefs.getHistoryRetention(ctx)
        if (retention == HistoryRetention.MEMORY_ONLY) return
        try {
            val cls = SmartClassifier.classify(entry.text, entry.type)
            val exp = entry.timestamp + retention.millis
            val direction = when (entry.source) {
                "received", "nfc" -> "received"
                "sent", "manual", "dialer", "clipy" -> "sent"
                else -> "local"
            }
            LocalDatabase.get(ctx).upsertEvent(
                ClipboardEventRecord(
                    eventId = entry.eventId,
                    senderDeviceId = DeviceIdentity.get(ctx).deviceId,
                    contentType = cls.contentType,
                    payload = entry.text,
                    createdAt = entry.timestamp,
                    sequenceNumber = seq,
                    sensitivity = cls.sensitivity,
                    expirationTime = exp,
                    direction = direction,
                    status = entry.status,
                ),
            )
        } catch (_: Throwable) {}
    }
}
