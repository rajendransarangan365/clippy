package com.clipbridge.app.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

enum class TrustStatus {
    PENDING,
    TRUSTED,
    REVOKED,
    ONE_TIME,
}

data class DeviceRecord(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val publicKey: String,
    val fingerprint: String,
    val btAddress: String?,
    val trustedStatus: TrustStatus,
    val autoSyncEnabled: Boolean,
    val lastSeen: Long,
    val supportedTransports: List<String>,
    val capabilities: String = "text-v2",
)

data class ClipboardEventRecord(
    val eventId: String,
    val senderDeviceId: String,
    val contentType: ContentType,
    val payload: String,
    val createdAt: Long,
    val sequenceNumber: Long,
    val sensitivity: Sensitivity,
    val expirationTime: Long,
    val direction: String, // "sent" | "received" | "local"
    val status: String, // "Sent" | "Received" | "Delivered" | "Queued" | "Copied" | "Staged" | "Failed"
)

data class TransferRecord(
    val transferId: String,
    val eventId: String,
    val sourceDeviceId: String,
    val destinationDeviceId: String,
    val transport: String,
    val status: String,
    val retryCount: Int,
    val createdAt: Long,
    val completedAt: Long?,
)

/**
 * Local SQLite database implementing the ClipBridge v4 schema (Section 10)
 * with explicit indexes and safe migrations (zero Room/KAPT build overhead, API 21–37).
 */
class LocalDatabase(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "clipbridge.db"
        private const val DB_VERSION = 1

        @Volatile private var instance: LocalDatabase? = null

        fun get(ctx: Context): LocalDatabase {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: LocalDatabase(ctx).also { instance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS devices (
                device_id TEXT PRIMARY KEY,
                device_name TEXT NOT NULL,
                platform TEXT NOT NULL,
                public_key TEXT NOT NULL,
                fingerprint TEXT NOT NULL,
                bt_address TEXT,
                trusted_status TEXT NOT NULL,
                auto_sync INTEGER NOT NULL DEFAULT 1,
                last_seen INTEGER NOT NULL,
                supported_transports TEXT NOT NULL,
                capabilities TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_devices_trust ON devices(trusted_status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_devices_bt ON devices(bt_address)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS clipboard_events (
                event_id TEXT PRIMARY KEY,
                sender_device_id TEXT NOT NULL,
                content_type TEXT NOT NULL,
                encrypted_payload TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                sequence_number INTEGER NOT NULL,
                sensitivity TEXT NOT NULL,
                expiration_time INTEGER NOT NULL,
                direction TEXT NOT NULL,
                status TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_created ON clipboard_events(created_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_exp ON clipboard_events(expiration_time)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transfers (
                transfer_id TEXT PRIMARY KEY,
                event_id TEXT NOT NULL,
                source_device_id TEXT NOT NULL,
                destination_device_id TEXT NOT NULL,
                transport TEXT NOT NULL,
                status TEXT NOT NULL,
                retry_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                completed_at INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_transfers_status ON transfers(status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_transfers_dest ON transfers(destination_device_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_settings (
                setting_key TEXT PRIMARY KEY,
                setting_value TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Versioned migrations go here as schema evolves.
        onCreate(db)
    }

    // --- Device CRUD ---

    fun upsertDevice(record: DeviceRecord) {
        val cv = ContentValues().apply {
            put("device_id", record.deviceId)
            put("device_name", record.deviceName)
            put("platform", record.platform)
            put("public_key", record.publicKey)
            put("fingerprint", record.fingerprint)
            put("bt_address", record.btAddress)
            put("trusted_status", record.trustedStatus.name)
            put("auto_sync", if (record.autoSyncEnabled) 1 else 0)
            put("last_seen", record.lastSeen)
            put("supported_transports", record.supportedTransports.joinToString(","))
            put("capabilities", record.capabilities)
        }
        writableDatabase.insertWithOnConflict("devices", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getDevice(deviceId: String): DeviceRecord? {
        readableDatabase.query(
            "devices", null, "device_id = ?", arrayOf(deviceId), null, null, null,
        ).use { c ->
            return if (c.moveToFirst()) readDevice(c) else null
        }
    }

    fun getDeviceByBtAddress(address: String): DeviceRecord? {
        readableDatabase.query(
            "devices", null, "bt_address = ?", arrayOf(address), null, null, "last_seen DESC", "1",
        ).use { c ->
            return if (c.moveToFirst()) readDevice(c) else null
        }
    }

    fun getAllDevices(): List<DeviceRecord> {
        val list = mutableListOf<DeviceRecord>()
        readableDatabase.query("devices", null, null, null, null, null, "last_seen DESC").use { c ->
            while (c.moveToNext()) list.add(readDevice(c))
        }
        return list
    }

    fun deleteDevice(deviceId: String) {
        writableDatabase.delete("devices", "device_id = ?", arrayOf(deviceId))
    }

    private fun readDevice(c: android.database.Cursor): DeviceRecord = DeviceRecord(
        deviceId = c.getString(c.getColumnIndexOrThrow("device_id")),
        deviceName = c.getString(c.getColumnIndexOrThrow("device_name")),
        platform = c.getString(c.getColumnIndexOrThrow("platform")),
        publicKey = c.getString(c.getColumnIndexOrThrow("public_key")),
        fingerprint = c.getString(c.getColumnIndexOrThrow("fingerprint")),
        btAddress = c.getString(c.getColumnIndexOrThrow("bt_address")),
        trustedStatus = runCatching {
            TrustStatus.valueOf(c.getString(c.getColumnIndexOrThrow("trusted_status")))
        }.getOrDefault(TrustStatus.PENDING),
        autoSyncEnabled = c.getInt(c.getColumnIndexOrThrow("auto_sync")) != 0,
        lastSeen = c.getLong(c.getColumnIndexOrThrow("last_seen")),
        supportedTransports = c.getString(c.getColumnIndexOrThrow("supported_transports"))
            .split(',').filter { it.isNotBlank() },
        capabilities = c.getString(c.getColumnIndexOrThrow("capabilities")),
    )

    // --- ClipboardEvent CRUD ---

    fun upsertEvent(event: ClipboardEventRecord) {
        val cv = ContentValues().apply {
            put("event_id", event.eventId)
            put("sender_device_id", event.senderDeviceId)
            put("content_type", event.contentType.name)
            put("encrypted_payload", event.payload)
            put("created_at", event.createdAt)
            put("sequence_number", event.sequenceNumber)
            put("sensitivity", event.sensitivity.name)
            put("expiration_time", event.expirationTime)
            put("direction", event.direction)
            put("status", event.status)
        }
        writableDatabase.insertWithOnConflict("clipboard_events", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getRecentEvents(limit: Int = 50): List<ClipboardEventRecord> {
        val out = mutableListOf<ClipboardEventRecord>()
        readableDatabase.query(
            "clipboard_events", null, null, null, null, null, "created_at DESC", limit.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ClipboardEventRecord(
                        eventId = c.getString(c.getColumnIndexOrThrow("event_id")),
                        senderDeviceId = c.getString(c.getColumnIndexOrThrow("sender_device_id")),
                        contentType = runCatching {
                            ContentType.valueOf(c.getString(c.getColumnIndexOrThrow("content_type")))
                        }.getOrDefault(ContentType.TEXT),
                        payload = c.getString(c.getColumnIndexOrThrow("encrypted_payload")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                        sequenceNumber = c.getLong(c.getColumnIndexOrThrow("sequence_number")),
                        sensitivity = runCatching {
                            Sensitivity.valueOf(c.getString(c.getColumnIndexOrThrow("sensitivity")))
                        }.getOrDefault(Sensitivity.NORMAL),
                        expirationTime = c.getLong(c.getColumnIndexOrThrow("expiration_time")),
                        direction = c.getString(c.getColumnIndexOrThrow("direction")),
                        status = c.getString(c.getColumnIndexOrThrow("status")),
                    ),
                )
            }
        }
        return out
    }

    fun deleteEvent(eventId: String) {
        writableDatabase.delete("clipboard_events", "event_id = ?", arrayOf(eventId))
        writableDatabase.delete("transfers", "event_id = ?", arrayOf(eventId))
    }

    fun clearAllHistory() {
        writableDatabase.delete("clipboard_events", null, null)
        writableDatabase.delete("transfers", null, null)
    }

    fun pruneExpired(now: Long = System.currentTimeMillis()) {
        writableDatabase.delete("clipboard_events", "expiration_time > 0 AND expiration_time < ?", arrayOf(now.toString()))
    }

    // --- Transfer CRUD ---

    fun upsertTransfer(t: TransferRecord) {
        val cv = ContentValues().apply {
            put("transfer_id", t.transferId)
            put("event_id", t.eventId)
            put("source_device_id", t.sourceDeviceId)
            put("destination_device_id", t.destinationDeviceId)
            put("transport", t.transport)
            put("status", t.status)
            put("retry_count", t.retryCount)
            put("created_at", t.createdAt)
            if (t.completedAt != null) put("completed_at", t.completedAt) else putNull("completed_at")
        }
        writableDatabase.insertWithOnConflict("transfers", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun markTransferCompleted(transferId: String, status: String, completedAt: Long = System.currentTimeMillis()) {
        val cv = ContentValues().apply {
            put("status", status)
            put("completed_at", completedAt)
        }
        writableDatabase.update("transfers", cv, "transfer_id = ?", arrayOf(transferId))
    }

    // --- UserSettings KV ---

    fun putSetting(key: String, value: String) {
        val cv = ContentValues().apply {
            put("setting_key", key)
            put("setting_value", value)
        }
        writableDatabase.insertWithOnConflict("user_settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getSetting(key: String): String? {
        readableDatabase.query(
            "user_settings", arrayOf("setting_value"), "setting_key = ?", arrayOf(key), null, null, null,
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }
}
