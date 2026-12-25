package com.clipbridge.app.core

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Multi-device trusted registry managing known peers, pending pairing approvals (S73–S75),
 * per-device auto-sync permissions (S54), and revocation (S28, S79).
 */
object DeviceRegistry {
    @Volatile private var db: LocalDatabase? = null
    val pendingApprovals = CopyOnWriteArrayList<DeviceRecord>()

    fun init(ctx: Context) {
        val d = LocalDatabase.get(ctx)
        db = d
        // Reload any persisted PENDING approval requests so they are never lost across restarts!
        try {
            val persistedPending = d.getAllDevices().filter { it.trustedStatus == TrustStatus.PENDING }
            persistedPending.forEach { rec ->
                if (pendingApprovals.none { it.deviceId == rec.deviceId }) {
                    pendingApprovals.add(rec)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun database(ctx: Context): LocalDatabase = db ?: LocalDatabase.get(ctx).also { db = it }

    fun getAllDevices(ctx: Context): List<DeviceRecord> = database(ctx).getAllDevices()

    fun getTrustedDevices(ctx: Context): List<DeviceRecord> =
        database(ctx).getAllDevices().filter { it.trustedStatus == TrustStatus.TRUSTED }

    fun getPendingDevices(ctx: Context): List<DeviceRecord> {
        val merged = LinkedHashMap<String, DeviceRecord>()
        pendingApprovals.forEach { merged[it.deviceId] = it }
        try {
            database(ctx).getAllDevices()
                .filter { it.trustedStatus == TrustStatus.PENDING }
                .forEach { merged[it.deviceId] = it }
        } catch (_: Throwable) {}
        return merged.values.toList()
    }

    fun getDevice(ctx: Context, deviceId: String): DeviceRecord? = database(ctx).getDevice(deviceId)

    fun getByBtAddress(ctx: Context, address: String): DeviceRecord? = database(ctx).getDeviceByBtAddress(address)

    fun trustDevice(ctx: Context, record: DeviceRecord) {
        val trusted = record.copy(trustedStatus = TrustStatus.TRUSTED, lastSeen = System.currentTimeMillis())
        database(ctx).upsertDevice(trusted)
        pendingApprovals.removeAll { it.deviceId == record.deviceId }
    }

    fun recordPendingApproval(ctx: Context, record: DeviceRecord) {
        val existing = database(ctx).getDevice(record.deviceId)
        if (existing?.trustedStatus == TrustStatus.TRUSTED) {
            database(ctx).upsertDevice(existing.copy(lastSeen = System.currentTimeMillis(), deviceName = record.deviceName, btAddress = record.btAddress ?: existing.btAddress))
            return
        }
        val pending = record.copy(trustedStatus = TrustStatus.PENDING, lastSeen = System.currentTimeMillis())
        database(ctx).upsertDevice(pending)
        pendingApprovals.removeAll { it.deviceId == record.deviceId }
        pendingApprovals.add(0, pending)
    }

    fun setAutoSyncForDevice(ctx: Context, deviceId: String, enabled: Boolean) {
        val existing = database(ctx).getDevice(deviceId) ?: return
        database(ctx).upsertDevice(existing.copy(autoSyncEnabled = enabled))
    }

    fun revokeDevice(ctx: Context, deviceId: String) {
        val existing = database(ctx).getDevice(deviceId) ?: return
        database(ctx).upsertDevice(existing.copy(trustedStatus = TrustStatus.REVOKED, autoSyncEnabled = false))
        pendingApprovals.removeAll { it.deviceId == deviceId }
    }

    /** Explicitly clears REVOKED status when the user intentionally re-connects/re-pairs from AddDeviceActivity. */
    fun resetRevokedByBtAddress(ctx: Context, btAddress: String) {
        val existing = database(ctx).getDeviceByBtAddress(btAddress) ?: return
        if (existing.trustedStatus == TrustStatus.REVOKED) {
            database(ctx).upsertDevice(existing.copy(trustedStatus = TrustStatus.PENDING))
        }
    }

    fun removeDevice(ctx: Context, deviceId: String) {
        database(ctx).deleteDevice(deviceId)
        pendingApprovals.removeAll { it.deviceId == deviceId }
    }

    fun isTrusted(ctx: Context, deviceId: String): Boolean =
        database(ctx).getDevice(deviceId)?.trustedStatus == TrustStatus.TRUSTED

    fun isRevoked(ctx: Context, deviceId: String): Boolean =
        database(ctx).getDevice(deviceId)?.trustedStatus == TrustStatus.REVOKED
}
