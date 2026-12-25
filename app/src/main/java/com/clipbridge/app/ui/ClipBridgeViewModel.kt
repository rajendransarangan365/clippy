package com.clipbridge.app.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.PowerManager
import com.clipbridge.app.BridgeProtocol
import com.clipbridge.app.ClipBridgePrefs
import com.clipbridge.app.ClipBridgeService
import com.clipbridge.app.OverlayService
import com.clipbridge.app.RecentClipStore
import com.clipbridge.app.RecentItem
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.DeviceIdentity
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.core.SmartClassifier
import com.clipbridge.app.transport.TransportManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * State holder separating ClipBridge business/protocol state from UI views.
 * Exposes a single immutable StateFlow<ClipBridgeUiState> observed by MainActivity.
 */
class ClipBridgeViewModel {

    private val _uiState = MutableStateFlow(ClipBridgeUiState())
    val uiState: StateFlow<ClipBridgeUiState> = _uiState.asStateFlow()

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setHistoryFilter(filter: HistoryFilter) {
        _uiState.update { prev ->
            prev.copy(
                historyFilter = filter,
                filteredHistory = applyFilter(prev.recentTransfers, prev.historyQuery, filter),
            )
        }
    }

    fun setHistoryQuery(query: String) {
        _uiState.update { prev ->
            prev.copy(
                historyQuery = query,
                filteredHistory = applyFilter(prev.recentTransfers, query, prev.historyFilter),
            )
        }
    }

    fun setNfcReaderActive(active: Boolean) {
        _uiState.update { it.copy(nfcReaderActive = active) }
    }

    fun markSendSuccess(label: String) {
        _uiState.update {
            it.copy(
                sendSuccessTick = System.currentTimeMillis(),
                lastFeedbackText = label,
            )
        }
    }

    fun refresh(
        ctx: Context,
        bluetooth: BluetoothAdapter?,
        nfcAdapter: NfcAdapter?,
        currentClipboard: String,
    ) {
        val me = try { DeviceIdentity.get(ctx) } catch (_: Throwable) { null }
        val btOn = try { bluetooth?.isEnabled == true } catch (_: SecurityException) { false }
        val connected = ClipBridgeService.isConnected
        val hosting = ClipBridgeService.isHostListening
        val statusMsg = ClipBridgeService.statusText
        val connecting = !connected && (
            statusMsg.startsWith("Connecting", ignoreCase = true) ||
                statusMsg.startsWith("Reconnecting", ignoreCase = true)
            )
        val phase = when {
            !btOn -> ConnectionPhase.BT_OFF
            connected -> ConnectionPhase.CONNECTED
            connecting -> ConnectionPhase.CONNECTING
            hosting -> ConnectionPhase.HOSTING
            else -> ConnectionPhase.DISCONNECTED
        }

        val peersList = ClipBridgeService.connectedPeers.values.toList()
        val detail = when (phase) {
            ConnectionPhase.BT_OFF -> "Bluetooth is off"
            ConnectionPhase.CONNECTED -> {
                val enc = peersList.count { it.encrypted }
                if (peersList.size > 1) "${peersList.size} devices · $enc encrypted"
                else if (enc > 0) "Encrypted · Local"
                else "Connected"
            }
            ConnectionPhase.HOSTING -> "Searching · Discoverable"
            ConnectionPhase.CONNECTING -> statusMsg
            ConnectionPhase.DISCONNECTED -> {
                val last = ClipBridgePrefs.getLastDeviceName(ctx)
                if (!last.isNullOrBlank()) "Offline · Last: $last" else "No connected devices"
            }
        }

        val stagedText = RecentClipStore.getNfcItem()?.text
        val now = System.currentTimeMillis()
        val transfers = RecentClipStore.items.toList().map { item ->
            toTransferUi(item, stagedText, now)
        }

        val effectiveClip = currentClipboard.ifBlank { stagedText.orEmpty() }
        val cls = if (effectiveClip.isNotBlank()) SmartClassifier.classify(effectiveClip) else null
        val clipContentType = cls?.contentType ?: ContentType.TEXT
        val clipSensitivity = cls?.sensitivity ?: Sensitivity.NORMAL
        val clipDisplay = when {
            effectiveClip.isBlank() -> ""
            clipContentType == ContentType.PHONE -> SmartClassifier.formatDisplay(effectiveClip, clipContentType)
            else -> effectiveClip
        }

        val ignoringBatt = if (Build.VERSION.SDK_INT < 23) true else {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(ctx.packageName)
        }
        val trusted = try { DeviceRegistry.getTrustedDevices(ctx) } catch (_: Throwable) { emptyList() }
        val pending = try { DeviceRegistry.getPendingDevices(ctx) } catch (_: Throwable) { DeviceRegistry.pendingApprovals.toList() }
        val transports = try { TransportManager(ctx).availableTransports() } catch (_: Throwable) { emptyList() }

        _uiState.update { prev ->
            prev.copy(
                connectionPhase = phase,
                peerName = ClipBridgeService.peerName,
                statusDetail = detail,
                lastDeviceName = ClipBridgePrefs.getLastDeviceName(ctx),
                lastDeviceAddress = ClipBridgePrefs.getLastDeviceAddress(ctx),
                connectedPeers = peersList,
                trustedDevices = trusted,
                pendingApprovals = pending,
                localDeviceName = me?.deviceName ?: "Android Device",
                localFingerprint = me?.fingerprint ?: "",
                clipboardText = effectiveClip,
                clipboardDisplay = clipDisplay,
                clipboardKind = BridgeProtocol.classify(effectiveClip),
                clipboardContentType = clipContentType,
                clipboardSensitivity = clipSensitivity,
                recentTransfers = transfers,
                filteredHistory = applyFilter(transfers, prev.historyQuery, prev.historyFilter),
                deviceMode = ClipBridgePrefs.getDeviceMode(ctx),
                autoSyncClipboard = ClipBridgePrefs.isAutoSendClip(ctx),
                autoCaptureCalls = ClipBridgePrefs.isAutoCaptureCalls(ctx),
                autoOpenDialer = ClipBridgePrefs.isAutoOpenDialer(ctx),
                blockSensitiveAutoSync = ClipBridgePrefs.isBlockSensitiveAutoSync(ctx),
                incomingPolicy = ClipBridgePrefs.getIncomingPolicy(ctx),
                historyRetention = ClipBridgePrefs.getHistoryRetention(ctx),
                themeMode = ClipBridgePrefs.getThemeMode(ctx),
                autoReconnect = ClipBridgePrefs.isAutoReconnect(ctx),
                nfcShareEnabled = ClipBridgePrefs.isNfcShareEnabled(ctx),
                nfcTelMode = ClipBridgePrefs.getNfcPayloadMode(ctx) == ClipBridgePrefs.NFC_MODE_TEL,
                nfcAvailable = nfcAdapter != null,
                nfcEnabled = nfcAdapter?.isEnabled == true,
                persistRecents = ClipBridgePrefs.isPersistRecents(ctx),
                transports = transports,
                hasRuntimePerms = hasRequiredRuntimePermissions(ctx),
                ignoringBattery = ignoringBatt,
                canDrawOverlay = OverlayService.canDraw(ctx),
                overlayRunning = OverlayService.isRunning,
                logLines = ClipBridgeService.logLines.takeLast(24),
            )
        }
    }

    fun hasRequiredRuntimePermissions(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return false
        if (Build.VERSION.SDK_INT in 23..28 &&
            ctx.checkSelfPermission(Manifest.permission.PROCESS_OUTGOING_CALLS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return true
    }

    private fun applyFilter(
        items: List<TransferItemUi>,
        query: String,
        filter: HistoryFilter,
    ): List<TransferItemUi> {
        val q = query.trim().lowercase()
        return items.filter { ui ->
            val filterOk = when (filter) {
                HistoryFilter.ALL -> true
                HistoryFilter.SENT -> ui.isOutgoing && !ui.isFailed
                HistoryFilter.RECEIVED -> ui.isIncoming && !ui.isFailed
                HistoryFilter.FAILED -> ui.isFailed
            }
            if (!filterOk) return@filter false
            if (q.isEmpty()) return@filter true
            val searchableText = if (ui.sensitivity != Sensitivity.NORMAL) "" else ui.raw.text.lowercase()
            searchableText.contains(q) ||
                ui.contentType.name.lowercase().contains(q) ||
                ui.statusLabel.lowercase().contains(q) ||
                ui.dateGroup.lowercase().contains(q)
        }
    }

    private fun toTransferUi(item: RecentItem, stagedText: String?, now: Long): TransferItemUi {
        val cls = SmartClassifier.classify(item.text, item.type)
        val display = if (cls.contentType == ContentType.PHONE) SmartClassifier.formatDisplay(item.text, cls.contentType) else item.text
        val isIncoming = item.source == "received" || item.source == "nfc" || item.status == "Received" || item.status == "History only" || item.status == "Tap to copy"
        val isOutgoing = item.source == "sent" || item.source == "manual" || item.source == "dialer" || item.status == "Sent" || item.status == "Delivered" || item.status == "Queued"
        val isFailed = item.status.contains("fail", ignoreCase = true) ||
            item.status.contains("block", ignoreCase = true) ||
            item.status.contains("reject", ignoreCase = true) ||
            item.status.contains("unauthor", ignoreCase = true)
        return TransferItemUi(
            raw = item,
            displayText = display,
            kind = BridgeProtocol.classify(item.text, item.type),
            contentType = cls.contentType,
            sensitivity = cls.sensitivity,
            isOutgoing = isOutgoing,
            isIncoming = isIncoming,
            isFailed = isFailed,
            isStagedForNfc = item.text == stagedText,
            timeLabel = formatRelativeTime(item.timestamp, now),
            dateGroup = formatDateGroup(item.timestamp, now),
            statusLabel = item.status,
        )
    }

    private fun formatDateGroup(ts: Long, now: Long): String {
        val calNow = Calendar.getInstance().apply { timeInMillis = now }
        val calTs = Calendar.getInstance().apply { timeInMillis = ts }
        val sameYear = calNow.get(Calendar.YEAR) == calTs.get(Calendar.YEAR)
        val dayDiff = calNow.get(Calendar.DAY_OF_YEAR) - calTs.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> "Today"
            sameYear && dayDiff == 1 -> "Yesterday"
            else -> "Previous days"
        }
    }

    private fun formatRelativeTime(ts: Long, now: Long): String {
        val diff = (now - ts).coerceAtLeast(0L)
        return when {
            diff < 45_000L -> "Just now"
            diff < 3_600_000L -> "${diff / 60_000L}m ago"
            diff < 86_400_000L -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ts))
            else -> SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(ts))
        }
    }
}
