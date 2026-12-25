package com.clipbridge.app.transport

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import com.clipbridge.app.ClipBridgeService
import java.util.concurrent.ConcurrentHashMap

data class NearbyClipBridgeDevice(
    val id: String, // Ephemeral advertisement key / device hash (NOT displayed as MAC!)
    val displayName: String,
    val platform: String,
    val deviceType: String, // "Phone" | "Tablet" | "Computer"
    val rssi: Int,
    val lastSeenMs: Long,
    val connectionMethod: String = "Nearby Bluetooth",
    val internalBtAddress: String? = null, // Never displayed in UI; used only for RFCOMM connect
    val isBondedCandidate: Boolean = false,
) {
    fun signalLabel(): String = when {
        isBondedCandidate -> "Paired"
        rssi >= -62 -> "Strong"
        rssi >= -78 -> "Good"
        else -> "Fair"
    }
}

/**
 * ClipBridge-ONLY Bluetooth LE discovery (P14, P15, P17):
 * Uses a strict ScanFilter on ClipBridge's 128-bit Service UUID (`a5d6f7b8-...`).
 * Unrelated Bluetooth headphones, speakers, TVs, smartwatches, and scooters are NEVER returned!
 * Never exposes permanent keys or MAC addresses in advertisements or UI lists.
 */
class BleDiscovery(private val ctx: Context) {

    companion object {
        val CLIPBRIDGE_SERVICE_UUID: ParcelUuid = ParcelUuid(ClipBridgeService.SERVICE_UUID)
        const val MIN_SERVICE_DATA_VERSION: Byte = 2

        /** Pure helper usable by JVM tests to verify strict ClipBridge filtering (P15). */
        fun isClipBridgeAdvertisement(serviceUuids: List<String>, targetUuid: String = ClipBridgeService.SERVICE_UUID.toString()): Boolean =
            serviceUuids.any { it.equals(targetUuid, ignoreCase = true) }
    }

    private val btAdapter = try {
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    } catch (_: Throwable) { null }

    private var scanner: BluetoothLeScanner? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanCb: ScanCallback? = null
    private var advCb: AdvertiseCallback? = null

    val discovered = ConcurrentHashMap<String, NearbyClipBridgeDevice>()

    fun hasScanPermission(): Boolean =
        when {
            Build.VERSION.SDK_INT >= 31 ->
                ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            Build.VERSION.SDK_INT >= 23 ->
                ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            else -> true
        }

    fun hasConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true

    /**
     * Returns bonded phones/computers (or devices exposing ClipBridge's UUID) ONLY —
     * strictly excluding headphones, speakers, TVs, smartwatches, scooters, and LE-only duplicates.
     * Lets users discover their real Bluetooth phone names (e.g. "Moto Z (2)", "SARA300") reliably offline!
     */
    fun bondedCompatibleDevices(): List<NearbyClipBridgeDevice> {
        if (!isBluetoothReady() || !hasConnectPermission()) return emptyList()
        val bonded = try {
            btAdapter?.bondedDevices?.toList().orEmpty()
        } catch (_: SecurityException) {
            return emptyList()
        }
        val byName = LinkedHashMap<String, NearbyClipBridgeDevice>()
        for (dev in bonded) {
            val type = try { dev.type } catch (_: SecurityException) { BluetoothDevice.DEVICE_TYPE_UNKNOWN }
            // Skip LE-only entries when picking RFCOMM Classic peers (avoids dual-mode LE address mismatch!)
            if (type == BluetoothDevice.DEVICE_TYPE_LE) continue

            val hasClipUuid = try {
                dev.uuids?.any { it.uuid == ClipBridgeService.SERVICE_UUID } == true
            } catch (_: SecurityException) { false }
            val major = try { dev.bluetoothClass?.majorDeviceClass ?: -1 } catch (_: SecurityException) { -1 }
            val isPhoneOrComputer = major == BluetoothClass.Device.Major.PHONE ||
                major == BluetoothClass.Device.Major.COMPUTER
            if (!hasClipUuid && !isPhoneOrComputer) continue

            val btName = try { dev.name } catch (_: SecurityException) { null }?.trim().orEmpty()
            if (btName.isBlank()) continue
            val addr = try { dev.address } catch (_: SecurityException) { null } ?: continue
            val deviceTypeLabel = when (major) {
                BluetoothClass.Device.Major.COMPUTER -> "Computer"
                else -> "Phone"
            }
            val key = btName.lowercase()
            val candidate = NearbyClipBridgeDevice(
                id = "bonded-$key",
                displayName = btName.take(36),
                platform = if (deviceTypeLabel == "Computer") "Desktop" else "Android",
                deviceType = deviceTypeLabel,
                rssi = if (hasClipUuid) -45 else -60,
                lastSeenMs = System.currentTimeMillis(),
                connectionMethod = if (hasClipUuid) "ClipBridge Bluetooth" else "Paired $deviceTypeLabel",
                internalBtAddress = addr,
                isBondedCandidate = true,
            )
            // Prefer entry explicitly advertising ClipBridge UUID
            val existing = byName[key]
            if (existing == null || hasClipUuid) {
                byName[key] = candidate
            }
        }
        return byName.values.toList()
    }

    fun hasAdvertisePermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
        } else true

    fun isBluetoothReady(): Boolean = try { btAdapter?.isEnabled == true } catch (_: Throwable) { false }

    fun startScanning(onUpdated: (List<NearbyClipBridgeDevice>) -> Unit): Boolean {
        if (!isBluetoothReady() || !hasScanPermission()) return false
        stopScanning()
        discovered.clear()
        val s = try { btAdapter?.bluetoothLeScanner } catch (_: Throwable) { null } ?: return false
        scanner = s

        val filter = ScanFilter.Builder().setServiceUuid(CLIPBRIDGE_SERVICE_UUID).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val uuids = record.serviceUuids?.map { it.uuid.toString() }.orEmpty()
                if (!isClipBridgeAdvertisement(uuids)) return

                val svcData = record.getServiceData(CLIPBRIDGE_SERVICE_UUID)
                val deviceType = when (svcData?.getOrNull(1)?.toInt()) {
                    2 -> "Tablet"
                    3 -> "Computer"
                    else -> "Phone"
                }
                val rawName = try {
                    record.deviceName ?: result.device?.name
                } catch (_: SecurityException) { null }?.takeIf { it.isNotBlank() } ?: "ClipBridge $deviceType"

                val idHash = svcData?.drop(2)?.takeIf { it.isNotEmpty() }
                    ?.joinToString("") { "%02x".format(it) }
                    ?: result.device?.address?.hashCode()?.toUInt()?.toString(16)
                    ?: "cb-${discovered.size + 1}"

                    discovered[idHash] = NearbyClipBridgeDevice(
                        id = idHash,
                        displayName = rawName.take(36),
                        platform = "Android",
                        deviceType = deviceType,
                        rssi = result.rssi,
                        lastSeenMs = System.currentTimeMillis(),
                        internalBtAddress = try { result.device?.address } catch (_: SecurityException) { null },
                    )
                    onUpdated(mergedList())
            }
        }
        scanCb = cb
        return try {
            if (Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) return false
            s.startScan(listOf(filter), settings, cb)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun stopScanning() {
        val cb = scanCb ?: return
        scanCb = null
        try {
            if (Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) return
            scanner?.stopScan(cb)
        } catch (_: SecurityException) {
        } catch (_: Throwable) {}
    }

    fun startAdvertising(deviceTypeCode: Byte = 1, shortIdBytes: ByteArray = ByteArray(4)): Boolean {
        if (!isBluetoothReady() || !hasAdvertisePermission()) return false
        stopAdvertising()
        val adv = try { btAdapter?.bluetoothLeAdvertiser } catch (_: Throwable) { null } ?: return false
        advertiser = adv

        // Compact payload: [version, deviceType (1=Phone,2=Tablet,3=Computer), 4-byte ephemeral hash]
        val payload = byteArrayOf(MIN_SERVICE_DATA_VERSION, deviceTypeCode) + shortIdBytes.take(4).toByteArray()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false) // Keep packet tiny so UUID + service data always fit!
            .addServiceUuid(CLIPBRIDGE_SERVICE_UUID)
            .addServiceData(CLIPBRIDGE_SERVICE_UUID, payload)
            .build()
        val scanResp = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()

        val cb = object : AdvertiseCallback() {}
        advCb = cb
        return try {
            if (Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) return false
            adv.startAdvertising(settings, data, scanResp, cb)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun stopAdvertising() {
        val cb = advCb ?: return
        advCb = null
        try {
            if (Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) return
            advertiser?.stopAdvertising(cb)
        } catch (_: SecurityException) {
        } catch (_: Throwable) {}
    }

    fun mergedList(): List<NearbyClipBridgeDevice> {
        val out = LinkedHashMap<String, NearbyClipBridgeDevice>()
        // Put bonded compatible devices first so real Bluetooth names appear immediately
        bondedCompatibleDevices().forEach { b ->
            out[b.displayName.lowercase()] = b
        }
        // Overlay fresh BLE ClipBridge sightings (keeping bonded RFCOMM address if names match!)
        sortedList().forEach { ble ->
            val key = ble.displayName.lowercase()
            val prev = out[key]
            if (prev != null) {
                out[key] = prev.copy(
                    rssi = ble.rssi,
                    lastSeenMs = ble.lastSeenMs,
                    connectionMethod = "ClipBridge Nearby",
                )
            } else {
                out[ble.id] = ble
            }
        }
        return out.values.sortedWith(compareByDescending<NearbyClipBridgeDevice> { it.isBondedCandidate && it.connectionMethod.contains("ClipBridge") }.thenByDescending { it.rssi })
    }

    fun sortedList(): List<NearbyClipBridgeDevice> {
        val cutoff = System.currentTimeMillis() - 30_000L
        return discovered.values.filter { it.lastSeenMs >= cutoff }.sortedByDescending { it.rssi }
    }
}
