package com.clipbridge.app.ui

import com.clipbridge.app.ClipKind
import com.clipbridge.app.ConnectedPeerInfo
import com.clipbridge.app.HistoryRetention
import com.clipbridge.app.RecentItem
import com.clipbridge.app.ThemeMode
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.DeviceRecord
import com.clipbridge.app.core.IncomingClipboardPolicy
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.transport.TransportCapabilities

enum class MainTab { CONNECT, HISTORY, SETTINGS }

enum class HistoryFilter(val label: String) {
    ALL("All"),
    SENT("Sent"),
    RECEIVED("Received"),
    FAILED("Failed"),
}

enum class ConnectionPhase {
    BT_OFF,
    DISCONNECTED,
    HOSTING,
    CONNECTING,
    CONNECTED,
}

data class TransferItemUi(
    val raw: RecentItem,
    val displayText: String,
    val kind: ClipKind,
    val contentType: ContentType,
    val sensitivity: Sensitivity,
    val isOutgoing: Boolean,
    val isIncoming: Boolean,
    val isFailed: Boolean,
    val isStagedForNfc: Boolean,
    val timeLabel: String,
    val dateGroup: String, // "Today" | "Yesterday" | "Previous days"
    val statusLabel: String,
)

data class ClipBridgeUiState(
    val activeTab: MainTab = MainTab.CONNECT,
    val connectionPhase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val peerName: String? = null,
    val statusDetail: String = "Ready to connect",
    val lastDeviceName: String? = null,
    val lastDeviceAddress: String? = null,
    val connectedPeers: List<ConnectedPeerInfo> = emptyList(),
    val trustedDevices: List<DeviceRecord> = emptyList(),
    val pendingApprovals: List<DeviceRecord> = emptyList(),
    val localDeviceName: String = "",
    val localFingerprint: String = "",
    val clipboardText: String = "",
    val clipboardDisplay: String = "",
    val clipboardKind: ClipKind = ClipKind.TEXT,
    val clipboardContentType: ContentType = ContentType.TEXT,
    val clipboardSensitivity: Sensitivity = Sensitivity.NORMAL,
    val sendSuccessTick: Long = 0L,
    val lastFeedbackText: String? = null,
    val recentTransfers: List<TransferItemUi> = emptyList(),
    val filteredHistory: List<TransferItemUi> = emptyList(),
    val historyQuery: String = "",
    val historyFilter: HistoryFilter = HistoryFilter.ALL,
    // Automation, privacy & preferences
    val deviceMode: DeviceMode = DeviceMode.SEND,
    val autoSyncClipboard: Boolean = true,
    val autoCaptureCalls: Boolean = true,
    val autoOpenDialer: Boolean = false,
    val blockSensitiveAutoSync: Boolean = true,
    val incomingPolicy: IncomingClipboardPolicy = IncomingClipboardPolicy.ASK_BEFORE_APPLY,
    val historyRetention: HistoryRetention = HistoryRetention.MEMORY_ONLY,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val autoReconnect: Boolean = true,
    val nfcShareEnabled: Boolean = true,
    val nfcTelMode: Boolean = true,
    val nfcAvailable: Boolean = false,
    val nfcEnabled: Boolean = false,
    val nfcReaderActive: Boolean = false,
    val persistRecents: Boolean = false,
    // Transports & system state
    val transports: List<TransportCapabilities> = emptyList(),
    val hasRuntimePerms: Boolean = false,
    val ignoringBattery: Boolean = false,
    val canDrawOverlay: Boolean = false,
    val overlayRunning: Boolean = false,
    val logLines: List<String> = emptyList(),
)
