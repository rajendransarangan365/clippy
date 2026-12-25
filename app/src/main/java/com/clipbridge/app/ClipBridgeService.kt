package com.clipbridge.app

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.widget.Toast
import com.clipbridge.app.ui.RemoteCallTrampolineActivity
import com.clipbridge.app.core.ConflictAction
import com.clipbridge.app.core.ConflictResolver
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.CryptoEngine
import com.clipbridge.app.core.DeviceIdentity
import com.clipbridge.app.core.DeviceRecord
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.LocalDatabase
import com.clipbridge.app.core.ModePolicy
import com.clipbridge.app.core.RemoteCallGateResult
import com.clipbridge.app.core.RemoteCallPolicy
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.core.SmartClassifier
import com.clipbridge.app.core.TransferRecord
import com.clipbridge.app.core.TrustStatus
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread

data class ConnectedPeerInfo(
    val btAddress: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val fingerprint: String,
    val encrypted: Boolean,
    val protocolVersion: Int,
    val trustStatus: TrustStatus,
    val avatar: String = "",
)

class ClipBridgeService : Service() {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("a5d6f7b8-1234-4cde-9abc-1234567890ab")

        const val CHANNEL_BRIDGE = "clipbridge_status"
        const val CHANNEL_RECEIVED = "clipbridge_received"
        private const val NOTIF_ID_STATUS = 1001
        private const val NOTIF_ID_RECEIVED_BASE = 2000

        const val ACTION_START_HOST = "com.clipbridge.app.ACTION_START_HOST"
        const val ACTION_CONNECT = "com.clipbridge.app.ACTION_CONNECT"
        const val ACTION_CONNECT_PEER = "com.clipbridge.app.ACTION_CONNECT_PEER"
        const val ACTION_DISCONNECT = "com.clipbridge.app.ACTION_DISCONNECT"
        const val ACTION_DISCONNECT_PEER = "com.clipbridge.app.ACTION_DISCONNECT_PEER"
        const val ACTION_SEND_TEXT = "com.clipbridge.app.ACTION_SEND_TEXT"
        const val ACTION_DIAL_REMOTE = "com.clipbridge.app.ACTION_DIAL_REMOTE"
        const val ACTION_END_REMOTE_DIAL = "com.clipbridge.app.ACTION_END_REMOTE_DIAL"
        const val ACTION_BROADCAST_CALL_STATE = "com.clipbridge.app.ACTION_BROADCAST_CALL_STATE"
        const val ACTION_SEND_CALL_ACTION = "com.clipbridge.app.ACTION_SEND_CALL_ACTION"
        const val ACTION_MARK_TRUSTED = "com.clipbridge.app.ACTION_MARK_TRUSTED"
        const val ACTION_BROADCAST_PROFILE = "com.clipbridge.app.ACTION_BROADCAST_PROFILE"
        const val ACTION_REPORT_TRAMPOLINE_RESULT = "com.clipbridge.app.ACTION_REPORT_TRAMPOLINE_RESULT"
        const val ACTION_STOP_SERVICE = "com.clipbridge.app.ACTION_STOP_SERVICE"
        private const val NOTIF_ID_REMOTE_CALL = 3099
        private const val NOTIF_ID_REMOTE_PLACE_FALLBACK = 3100

        const val EXTRA_DEVICE_ADDRESS = "device_address"
        const val EXTRA_PEER_ID = "peer_device_id"
        const val EXTRA_PEER_NAME = "peer_device_name"
        const val EXTRA_TEXT = "text"
        const val EXTRA_TYPE = "type"
        const val EXTRA_TARGETS = "target_device_ids"
        const val EXTRA_EVENT_ID = "event_id"
        const val EXTRA_TRANSFER_ID = "transfer_id"
        const val EXTRA_CALL_OK = "call_ok"
        const val EXTRA_IS_AUTO = "is_auto"
        const val EXTRA_ALLOW_REPAIR = "allow_repair"

        @Volatile var statusText: String = "Not connected"
            private set
        @Volatile var isConnected: Boolean = false
            private set
        @Volatile var isHostListening: Boolean = false
            private set
        @Volatile var peerName: String? = null
            private set
        @Volatile var lastDialStatus: String = ""
            private set
        @Volatile var lastDialNumber: String = ""
            private set
        @Volatile var lastDialActive: Boolean = false
            private set
        @Volatile var lastDialEndedAtMs: Long = 0L
            private set
        @Volatile private var dialUiListener: (() -> Unit)? = null
        @Volatile private var transferAckListener: ((eventId: String, status: String) -> Unit)? = null
        private val recentRemotePlaced = ConcurrentHashMap<String, Long>()

        fun clearDialStatus() {
            lastDialStatus = ""
            lastDialNumber = ""
            lastDialActive = false
            lastDialEndedAtMs = 0L
            notifyDialUi()
        }

        fun setTransferAckListener(listener: ((eventId: String, status: String) -> Unit)?) {
            transferAckListener = listener
        }

        private fun notifyTransferAck(eventId: String, status: String) {
            Handler(Looper.getMainLooper()).post { transferAckListener?.invoke(eventId, status) }
        }

        /**
         * Places a real cellular SIM call using the caller's Context (Activity preferred when locked
         * so Android 14–17 / Vivo OriginOS lockscreen policies allow the call).
         * Never logs the raw phone number.
         */
        fun placeSimCallFromContext(ctx: Context, number: String): Boolean {
            val uri = Uri.parse("tel:${Uri.encode(number)}")
            val simSlot = ClipBridgePrefs.getRemoteDialSimSlot(ctx)
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    val tm = ctx.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
                    val extras = android.os.Bundle()
                    if (simSlot >= 0 &&
                        ctx.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        try {
                            val accounts = tm?.callCapablePhoneAccounts.orEmpty()
                            accounts.getOrNull(simSlot)?.let { acct ->
                                extras.putParcelable(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, acct)
                            }
                        } catch (_: SecurityException) {}
                    }
                    if (tm != null &&
                        ctx.checkSelfPermission(android.Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        tm.placeCall(uri, extras)
                        addLog("SIM call invoked via TelecomManager")
                        return true
                    }
                }
            } catch (e: Throwable) {
                addLog("TelecomManager.placeCall failed (${e.javaClass.simpleName}); trying ACTION_CALL")
            }
            return try {
                val i = Intent(Intent.ACTION_CALL, uri).apply {
                    if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(i)
                addLog("SIM call invoked via ACTION_CALL")
                true
            } catch (e: Throwable) {
                addLog("ACTION_CALL failed (${e.javaClass.simpleName})")
                false
            }
        }

        fun reportTrampolineCallResult(ctx: Context, peerAddr: String, transferId: String, ok: Boolean) {
            try {
                startCompat(
                    ctx,
                    Intent(ctx, ClipBridgeService::class.java).apply {
                        action = ACTION_REPORT_TRAMPOLINE_RESULT
                        putExtra(EXTRA_DEVICE_ADDRESS, peerAddr)
                        putExtra(EXTRA_TRANSFER_ID, transferId)
                        putExtra(EXTRA_CALL_OK, ok)
                    },
                )
            } catch (_: Throwable) {}
        }

        /**
         * Loop-prevention guard (fixes A -> B -> A ping-pong when both phones have
         * "Transfer call" AND "Allow Remote SIM Calls" enabled!).
         */
        fun markRemotePlacedCall(number: String) {
            val clean = RemoteCallPolicy.sanitizeDialNumber(number) ?: number
            val digitsOnly = clean.filter { it.isDigit() }.takeLast(10)
            val now = System.currentTimeMillis()
            recentRemotePlaced[clean] = now
            if (digitsOnly.length >= 6) recentRemotePlaced[digitsOnly] = now
        }

        fun isRecentlyRemotePlaced(number: String): Boolean {
            val now = System.currentTimeMillis()
            recentRemotePlaced.entries.removeAll { (now - it.value) > 15_000L }
            val clean = RemoteCallPolicy.sanitizeDialNumber(number) ?: number
            val digitsOnly = clean.filter { it.isDigit() }.takeLast(10)
            return recentRemotePlaced.containsKey(clean) ||
                (digitsOnly.length >= 6 && recentRemotePlaced.containsKey(digitsOnly))
        }

        fun broadcastIncomingCallState(ctx: Context, state: String, callerNumber: String, callerName: String) {
            if (!isConnected || !hasTrustedConnectedPeer()) return
            try {
                startCompat(
                    ctx,
                    Intent(ctx, ClipBridgeService::class.java).apply {
                        action = ACTION_BROADCAST_CALL_STATE
                        putExtra(EXTRA_TYPE, state)
                        putExtra(EXTRA_TEXT, callerNumber)
                        putExtra(EXTRA_PEER_NAME, callerName)
                    },
                )
            } catch (_: Throwable) {}
        }

        fun sendRemoteCallAction(ctx: Context, callAction: String, targetDeviceId: String?) {
            try {
                startCompat(
                    ctx,
                    Intent(ctx, ClipBridgeService::class.java).apply {
                        action = ACTION_SEND_CALL_ACTION
                        putExtra(EXTRA_TYPE, callAction)
                        if (!targetDeviceId.isNullOrBlank()) putExtra(EXTRA_PEER_ID, targetDeviceId)
                    },
                )
            } catch (_: Throwable) {}
        }

        fun setDialUiListener(listener: (() -> Unit)?) {
            dialUiListener = listener
        }

        private fun notifyDialUi() {
            Handler(Looper.getMainLooper()).post { dialUiListener?.invoke() }
        }

        fun hasTrustedConnectedPeer(): Boolean =
            connectedPeers.values.any { it.trustStatus == TrustStatus.TRUSTED }

        fun broadcastProfileUpdate(ctx: Context) {
            if (!isConnected) return
            try {
                startCompat(ctx, Intent(ctx, ClipBridgeService::class.java).apply { action = ACTION_BROADCAST_PROFILE })
            } catch (_: Throwable) {}
        }

        fun sendRemoteDial(ctx: Context, rawNumber: String, targetDeviceId: String? = null) {
            val clean = RemoteCallPolicy.sanitizeDialNumber(rawNumber) ?: return
            val targetName = targetDeviceId?.let { id ->
                connectedPeers.values.firstOrNull { it.deviceId == id }?.deviceName
            } ?: ClipBridgePrefs.getRemoteDialTargetName(ctx) ?: peerName ?: "paired phone"
            lastDialNumber = clean
            lastDialStatus = "Sending to $targetName…"
            lastDialActive = true
            notifyDialUi()
            startCompat(
                ctx,
                Intent(ctx, ClipBridgeService::class.java).apply {
                    action = ACTION_DIAL_REMOTE
                    putExtra(EXTRA_TEXT, clean)
                    if (!targetDeviceId.isNullOrBlank()) putExtra(EXTRA_PEER_ID, targetDeviceId)
                },
            )
        }

        fun endRemoteDial(ctx: Context) {
            lastDialStatus = "Ending remote call…"
            notifyDialUi()
            startCompat(
                ctx,
                Intent(ctx, ClipBridgeService::class.java).apply { action = ACTION_END_REMOTE_DIAL },
            )
        }

        val connectedPeers = ConcurrentHashMap<String, ConnectedPeerInfo>()
        val logLines = CopyOnWriteArrayList<String>()
        val conflictResolver = ConflictResolver()

        private var uiListener: (() -> Unit)? = null
        fun setUiListener(listener: (() -> Unit)?) {
            uiListener = listener
        }

        private fun notifyUi() {
            Handler(Looper.getMainLooper()).post { uiListener?.invoke() }
        }

        /** Metadata-only logging (S86): never pass raw clipboard contents to this method! */
        fun addLog(msg: String) {
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            logLines.add("[$stamp] $msg")
            while (logLines.size > 120) {
                logLines.removeAt(0)
            }
            notifyUi()
        }

        fun startHost(ctx: Context) {
            startCompat(ctx, Intent(ctx, ClipBridgeService::class.java).apply { action = ACTION_START_HOST })
        }

        fun connectTo(ctx: Context, address: String, allowRepair: Boolean = false) {
            startCompat(
                ctx,
                Intent(ctx, ClipBridgeService::class.java).apply {
                    action = ACTION_CONNECT
                    putExtra(EXTRA_DEVICE_ADDRESS, address)
                    putExtra(EXTRA_ALLOW_REPAIR, allowRepair)
                },
            )
        }

        /**
         * Connects to a freshly paired ClipBridge peer even when Android 6+ masks Bluetooth MACs
         * in QR codes (`btHint` blank). Silently resolves the matching RFCOMM peer in the background
         * without ever exposing unrelated headphones, speakers, or TVs to the user.
         */
        fun connectToPeerByIdentity(ctx: Context, peerDeviceId: String, peerDeviceName: String, btHint: String = "") {
            startCompat(
                ctx,
                Intent(ctx, ClipBridgeService::class.java).apply {
                    action = ACTION_CONNECT_PEER
                    putExtra(EXTRA_PEER_ID, peerDeviceId)
                    putExtra(EXTRA_PEER_NAME, peerDeviceName)
                    putExtra(EXTRA_DEVICE_ADDRESS, btHint)
                },
            )
        }

        fun disconnectPeer(ctx: Context, addressOrDeviceId: String) {
            startCompat(
                ctx,
                Intent(ctx, ClipBridgeService::class.java).apply {
                    action = ACTION_DISCONNECT_PEER
                    putExtra(EXTRA_DEVICE_ADDRESS, addressOrDeviceId)
                },
            )
        }

        fun markPeerTrusted(ctx: Context, deviceId: String) {
            startCompat(
                ctx,
                Intent(ctx, ClipBridgeService::class.java).apply {
                    action = ACTION_MARK_TRUSTED
                    putExtra(EXTRA_PEER_ID, deviceId)
                },
            )
        }

        fun sendPayload(
            ctx: Context,
            text: String,
            type: String,
            targetDeviceIds: List<String>? = null,
            eventId: String = UUID.randomUUID().toString(),
            isAuto: Boolean = false,
        ) {
            if (ClipBridgePrefs.isReceiveMode(ctx)) {
                addLog("Blocked outbound send (Receive mode active)")
                return
            }
            val i = Intent(ctx, ClipBridgeService::class.java).apply {
                action = ACTION_SEND_TEXT
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_TYPE, type)
                putExtra(EXTRA_EVENT_ID, eventId)
                putExtra(EXTRA_IS_AUTO, isAuto)
                if (!targetDeviceIds.isNullOrEmpty()) {
                    putStringArrayListExtra(EXTRA_TARGETS, ArrayList(targetDeviceIds))
                }
            }
            try {
                startCompat(ctx, i)
            } catch (_: Exception) {
                addLog("Deferred background send (len=${text.length})")
            }
        }

        fun disconnect(ctx: Context) {
            startCompat(ctx, Intent(ctx, ClipBridgeService::class.java).apply { action = ACTION_DISCONNECT })
        }

        private fun startCompat(ctx: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
    }

    private class PeerSession(
        val btAddress: String,
        val socket: BluetoothSocket,
        val writer: PrintWriter,
        @Volatile var peerDeviceId: String = btAddress,
        @Volatile var peerName: String,
        @Volatile var avatar: String = "",
        @Volatile var platform: String = "ANDROID",
        @Volatile var fingerprint: String = "",
        @Volatile var sessionKey: ByteArray? = null,
        @Volatile var protocolVersion: Int = BridgeProtocol.PROTOCOL_VERSION_V1,
        @Volatile var trustStatus: TrustStatus = TrustStatus.PENDING,
    ) {
        fun toInfo(): ConnectedPeerInfo = ConnectedPeerInfo(
            btAddress = btAddress,
            deviceId = peerDeviceId,
            deviceName = peerName,
            platform = platform,
            fingerprint = fingerprint,
            encrypted = sessionKey != null,
            protocolVersion = protocolVersion,
            trustStatus = trustStatus,
            avatar = avatar,
        )
    }

    private data class QueuedTransfer(
        val text: String,
        val type: String,
        val eventId: String,
        val targets: List<String>?,
        val createdAt: Long = System.currentTimeMillis(),
    )

    private lateinit var bluetooth: BluetoothAdapter
    private lateinit var clipboard: ClipboardManager
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessions = ConcurrentHashMap<String, PeerSession>()
    private val pendingQueue = CopyOnWriteArrayList<QueuedTransfer>()
    private val transferToEventId = ConcurrentHashMap<String, String>()
    private val hostLoopRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val activeClientLoops = ConcurrentHashMap<String, Boolean>()
    private val allowRepairAddresses = ConcurrentHashMap<String, Boolean>()
    private var bleAdvertiser: com.clipbridge.app.transport.BleDiscovery? = null
    private var telephonyManager: TelephonyManager? = null
    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null
    @Volatile private var lastTelephonyState: Int = TelephonyManager.CALL_STATE_IDLE
    @Volatile private var lastBroadcastCallState: String = ""
    @Volatile private var lastBroadcastCallStateMs: Long = 0L
    @Volatile private var screenWakeLock: PowerManager.WakeLock? = null

    @Volatile private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var running = true
    @Volatile private var handlingIncoming = false
    @Volatile private var hostMode = false
    @Volatile private var wantReconnectAddress: String? = null
    @Volatile private var lastPostedStatus = ""
    @Volatile private var lastSentHash = ""
    @Volatile private var lastSentTs = 0L
    @Volatile private var lastReceivedHash = ""
    private var receivedNotifCounter = 0

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (handlingIncoming) return@OnPrimaryClipChangedListener
        val text = readClipboard()
        if (text.isBlank()) return@OnPrimaryClipChangedListener
        val hash = CryptoEngine.sha256Hex(text)
        if (hash == lastReceivedHash) return@OnPrimaryClipChangedListener

        val cls = SmartClassifier.classify(text)
        val type = if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP

        // Privacy rule (S80–S82): prevent accidental auto-sharing of sensitive items
        if (ClipBridgePrefs.isBlockSensitiveAutoSync(this) && cls.sensitivity != Sensitivity.NORMAL) {
            RecentClipStore.record(text, type, "clipboard", status = "Held (Private)")
            addLog("Sensitive clip held locally (${SmartClassifier.safeMetadataSummary(cls.contentType, text.length, cls.sensitivity)})")
            return@OnPrimaryClipChangedListener
        }

        val entry = RecentClipStore.record(text, type, "clipboard", status = "Copied")
        addLog("Clipboard captured (${SmartClassifier.safeMetadataSummary(cls.contentType, text.length, cls.sensitivity)})")
        val mode = ClipBridgePrefs.getDeviceMode(this)
        if (!ModePolicy.canAutoSendOutbound(mode)) {
            addLog("Auto-sync skipped (Receive mode active)")
            return@OnPrimaryClipChangedListener
        }
        if (ClipBridgePrefs.isAutoSendClip(this) && sessions.isNotEmpty()) {
            // Respect per-device auto-sync toggles (S54)
            val allowedTargets = sessions.values.filter { s ->
                val dbRec = DeviceRegistry.getDevice(this, s.peerDeviceId)
                dbRec == null || (dbRec.trustedStatus == TrustStatus.TRUSTED && dbRec.autoSyncEnabled)
            }.map { it.peerDeviceId }
            if (allowedTargets.isNotEmpty()) {
                enqueueSend(text, type, allowedTargets, entry?.eventId ?: UUID.randomUUID().toString())
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        DeviceRegistry.init(this)
        val mgr = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetooth = mgr.adapter
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        createNotificationChannels()
        startForegroundCompat("ClipBridge ready")
        clipboard.addPrimaryClipChangedListener(clipListener)
        registerCallStateObserver()
        addLog("Multi-device bridge service started (v2 protocol).")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_STICKY
        when (intent.action) {
            ACTION_START_HOST -> beginHost()
            ACTION_CONNECT -> {
                val addr = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                val repair = intent.getBooleanExtra(EXTRA_ALLOW_REPAIR, false)
                if (!addr.isNullOrBlank()) {
                    if (repair) {
                        allowRepairAddresses[addr] = true
                        DeviceRegistry.resetRevokedByBtAddress(this, addr)
                    }
                    beginClient(addr)
                }
            }
            ACTION_CONNECT_PEER -> {
                val pid = intent.getStringExtra(EXTRA_PEER_ID).orEmpty()
                val pname = intent.getStringExtra(EXTRA_PEER_NAME).orEmpty()
                val hint = intent.getStringExtra(EXTRA_DEVICE_ADDRESS).orEmpty()
                resolveAndConnectPeer(pid, pname, hint)
            }
            ACTION_DISCONNECT -> closeAllConnections(clearIntent = true)
            ACTION_DISCONNECT_PEER -> {
                val target = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (!target.isNullOrBlank()) {
                    val match = sessions.values.firstOrNull { it.btAddress == target || it.peerDeviceId == target }
                    if (match != null) closeSession(match, "Peer disconnected by user")
                }
            }
            ACTION_SEND_TEXT -> {
                val text = intent.getStringExtra(EXTRA_TEXT) ?: ""
                val type = intent.getStringExtra(EXTRA_TYPE) ?: BridgeProtocol.TYPE_CLIP
                val targets = intent.getStringArrayListExtra(EXTRA_TARGETS)
                val eventId = intent.getStringExtra(EXTRA_EVENT_ID) ?: UUID.randomUUID().toString()
                if (!ModePolicy.canAutoSendOutbound(ClipBridgePrefs.getDeviceMode(this))) {
                    addLog("Rejected outbound send (Receive mode active)")
                    return START_STICKY
                }
                if (text.isNotEmpty()) {
                    enqueueSend(text, type, targets, eventId)
                }
            }
            ACTION_DIAL_REMOTE -> {
                val raw = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                val explicitTarget = intent.getStringExtra(EXTRA_PEER_ID)
                sendDialRequestFrame(raw, explicitTarget)
            }
            ACTION_BROADCAST_PROFILE -> {
                sessions.values.forEach { s -> sendHello(s, isAck = true) }
            }
            ACTION_END_REMOTE_DIAL -> {
                sendDialEndFrame()
            }
            ACTION_BROADCAST_CALL_STATE -> {
                val state = intent.getStringExtra(EXTRA_TYPE).orEmpty()
                val num = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                val name = intent.getStringExtra(EXTRA_PEER_NAME).orEmpty()
                val me = DeviceIdentity.get(this)
                sessions.values.filter { it.trustStatus == TrustStatus.TRUSTED }.forEach { s ->
                    val frame = ProtocolFrame(
                        version = BridgeProtocol.PROTOCOL_VERSION_V2,
                        kind = FrameKind.INCOMING_CALL,
                        senderDeviceId = me.deviceId,
                        recipientDeviceId = s.peerDeviceId,
                        ackStatus = state,
                        deviceName = name,
                        payload = num,
                    )
                    sendFrameRaw(s, frame)
                }
            }
            ACTION_SEND_CALL_ACTION -> {
                val callAction = intent.getStringExtra(EXTRA_TYPE).orEmpty()
                val targetId = intent.getStringExtra(EXTRA_PEER_ID)
                val target = resolveDialTarget(targetId)
                if (target != null && callAction.isNotBlank()) {
                    sendFrameRaw(
                        target,
                        ProtocolFrame(
                            version = BridgeProtocol.PROTOCOL_VERSION_V2,
                            kind = FrameKind.CALL_ACTION,
                            senderDeviceId = DeviceIdentity.get(this).deviceId,
                            recipientDeviceId = target.peerDeviceId,
                            ackStatus = callAction,
                        ),
                    )
                }
                if (callAction == "DECLINE" || callAction == "ANSWER") {
                    clearRemoteIncomingNotification()
                }
            }
            ACTION_MARK_TRUSTED -> {
                val pid = intent.getStringExtra(EXTRA_PEER_ID).orEmpty()
                if (pid.isNotBlank()) {
                    sessions.values.filter { it.peerDeviceId == pid }.forEach { s ->
                        s.trustStatus = TrustStatus.TRUSTED
                        addLog("Peer approved & ready (${s.peerName})")
                        flushPendingQueue(s)
                    }
                    refreshAggregateState()
                }
            }
            ACTION_REPORT_TRAMPOLINE_RESULT -> {
                val addr = intent.getStringExtra(EXTRA_DEVICE_ADDRESS).orEmpty()
                val transferId = intent.getStringExtra(EXTRA_TRANSFER_ID).orEmpty()
                val ok = intent.getBooleanExtra(EXTRA_CALL_OK, false)
                val session = sessions[addr] ?: sessions.values.firstOrNull { it.trustStatus == TrustStatus.TRUSTED }
                if (session != null && transferId.isNotBlank()) {
                    sendDialStatus(session, transferId, if (ok) "DIALING" else "LOCKED_BLOCKED")
                }
                addLog("Lockscreen remote call ${if (ok) "placed" else "blocked"}")
                if (ok) {
                    mainHandler.post { Toast.makeText(this, "Calling via SIM…", Toast.LENGTH_SHORT).show() }
                }
            }
            ACTION_STOP_SERVICE -> {
                running = false
                closeAllConnections(clearIntent = true)
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        unregisterCallStateObserver()
        releaseScreenWakeLock()
        try { clipboard.removePrimaryClipChangedListener(clipListener) } catch (_: Exception) {}
        closeAllConnections(clearIntent = true)
        sendExecutor.shutdownNow()
        addLog("Bridge service stopped.")
        super.onDestroy()
    }

    /**
     * Universal call-state monitor that works even when Clipy Dialer is NOT the Default Phone App
     * (fixes Vivo X300 stock dialer never notifying Moto Z2 when a call becomes active or ends!).
     */
    private fun registerCallStateObserver() {
        try {
            if (Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
            telephonyManager = tm
            if (Build.VERSION.SDK_INT >= 31) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        handleSystemCallStateChange(state)
                    }
                }
                tm.registerTelephonyCallback(mainExecutor, cb)
                telephonyCallback = cb
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        handleSystemCallStateChange(state)
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                legacyPhoneListener = listener
            }
        } catch (e: Throwable) {
            addLog("Call state monitor unavailable (${e.javaClass.simpleName})")
        }
    }

    private fun unregisterCallStateObserver() {
        try {
            val tm = telephonyManager ?: return
            if (Build.VERSION.SDK_INT >= 31) {
                (telephonyCallback as? TelephonyCallback)?.let { tm.unregisterTelephonyCallback(it) }
                telephonyCallback = null
            } else {
                @Suppress("DEPRECATION")
                legacyPhoneListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
                legacyPhoneListener = null
            }
        } catch (_: Throwable) {}
    }

    private fun handleSystemCallStateChange(state: Int) {
        val prev = lastTelephonyState
        lastTelephonyState = state
        when (state) {
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                if (prev != TelephonyManager.CALL_STATE_OFFHOOK) {
                    emitCallStateToTrustedPeers("ACTIVE")
                }
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                if (prev == TelephonyManager.CALL_STATE_OFFHOOK || prev == TelephonyManager.CALL_STATE_RINGING) {
                    emitCallStateToTrustedPeers("ENDED")
                    lastDialActive = false
                    lastDialStatus = "Call ended"
                    lastDialEndedAtMs = System.currentTimeMillis()
                    clearRemoteIncomingNotification()
                    try {
                        (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID_REMOTE_PLACE_FALLBACK)
                    } catch (_: Throwable) {}
                    notifyDialUi()
                    notifyUi()
                }
            }
        }
    }

    private fun emitCallStateToTrustedPeers(state: String) {
        val now = System.currentTimeMillis()
        if (state == lastBroadcastCallState && (now - lastBroadcastCallStateMs) < 1200L) return
        lastBroadcastCallState = state
        lastBroadcastCallStateMs = now
        val me = DeviceIdentity.get(this)
        val trusted = sessions.values.filter { it.trustStatus == TrustStatus.TRUSTED }
        if (trusted.isEmpty()) return
        trusted.forEach { s ->
            sendFrameRaw(
                s,
                ProtocolFrame(
                    version = BridgeProtocol.PROTOCOL_VERSION_V2,
                    kind = FrameKind.INCOMING_CALL,
                    senderDeviceId = me.deviceId,
                    recipientDeviceId = s.peerDeviceId,
                    ackStatus = state,
                ),
            )
            if (state == "ENDED") {
                sendDialStatus(s, UUID.randomUUID().toString(), "ENDED")
            }
        }
        addLog("Call state synced → $state")
    }

    private fun wakeScreenForRemoteCall() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (pm.isInteractive) return
            releaseScreenWakeLock()
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "clipbridge:remote_call_wake",
            )
            wl.setReferenceCounted(false)
            wl.acquire(5_000L)
            screenWakeLock = wl
        } catch (_: Throwable) {}
    }

    private fun releaseScreenWakeLock() {
        try {
            screenWakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {}
        screenWakeLock = null
    }

    private fun startForegroundCompat(text: String) {
        val notif = buildStatusNotification(text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID_STATUS, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID_STATUS, notif)
        }
    }

    private fun refreshAggregateState(fallbackStatus: String? = null) {
        connectedPeers.clear()
        sessions.values.forEach { s ->
            connectedPeers[s.btAddress] = s.toInfo()
        }
        isConnected = sessions.isNotEmpty()
        peerName = when (sessions.size) {
            0 -> null
            1 -> sessions.values.first().peerName
            else -> "${sessions.size} devices connected"
        }
        val text = when {
            sessions.size == 1 -> {
                val s = sessions.values.first()
                when {
                    s.trustStatus == TrustStatus.PENDING -> "Tap Trust to approve ${s.peerName}"
                    s.sessionKey != null -> "Connected to ${s.peerName} (Encrypted)"
                    else -> "Connected to ${s.peerName} (Legacy)"
                }
            }
            sessions.size > 1 -> "Connected to ${sessions.size} devices"
            isHostListening -> "Discoverable — waiting for device"
            fallbackStatus != null -> fallbackStatus
            else -> "Not connected"
        }
        statusText = text
        if (text != lastPostedStatus) {
            lastPostedStatus = text
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID_STATUS, buildStatusNotification(text))
        }
        OverlayService.refreshIfRunning()
        ClipyTileService.requestUpdate(this)
        notifyUi()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BRIDGE, "ClipBridge Connection", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Keeps multi-device clipboard bridge active offline"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECEIVED, "Received Clips & Numbers", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alerts with Copy / Call / Open Link buttons"
            },
        )
    }

    private fun pendingFlags(): Int = if (Build.VERSION.SDK_INT >= 23) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    } else PendingIntent.FLAG_UPDATE_CURRENT

    private fun buildStatusNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), pendingFlags())
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_BRIDGE)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle("ClipBridge")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun beginHost() {
        hostMode = true
        // Advertise ClipBridge BLE service UUID in background so nearby ClipBridge phones see our real name!
        try {
            val adv = bleAdvertiser ?: com.clipbridge.app.transport.BleDiscovery(this).also { bleAdvertiser = it }
            val meId = DeviceIdentity.get(this).deviceId
            val hashBytes = CryptoEngine.sha256Hex(meId).take(8).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            adv.startAdvertising(deviceTypeCode = 1, shortIdBytes = hashBytes)
        } catch (_: Throwable) {}
        // Prevent duplicate host threads from fighting and closing each other's serverSocket!
        if (!hostLoopRunning.compareAndSet(false, true)) {
            refreshAggregateState()
            return
        }
        thread(name = "clipbridge-host") {
            try {
                while (running && hostMode) {
                    try {
                        if (!bluetooth.isEnabled) {
                            refreshAggregateState("Turn Bluetooth ON")
                            Thread.sleep(2500)
                            continue
                        }
                        if (Build.VERSION.SDK_INT >= 31 &&
                            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) {
                            refreshAggregateState("Grant Nearby devices permission")
                            Thread.sleep(2500)
                            continue
                        }
                        serverSocket?.close()
                        serverSocket = bluetooth.listenUsingRfcommWithServiceRecord("ClipBridge", SERVICE_UUID)
                        isHostListening = true
                        refreshAggregateState()
                        addLog("Discoverable: listening for ClipBridge devices…")
                        val accepted = serverSocket?.accept() ?: break
                        isHostListening = false
                        try { serverSocket?.close() } catch (_: Exception) {}
                        serverSocket = null
                        val session = attachSocket(accepted, isServer = true)
                        thread(name = "cb-peer-${session.btAddress.takeLast(5)}") {
                            readLoop(session)
                        }
                    } catch (e: Exception) {
                        isHostListening = false
                        if (running && hostMode) {
                            addLog("Listener retrying in 2s…")
                            try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
                        }
                    }
                }
            } finally {
                isHostListening = false
                try { serverSocket?.close() } catch (_: Exception) {}
                serverSocket = null
                hostLoopRunning.set(false)
            }
        }
    }

    /**
     * Silently finds the matching bonded ClipBridge RFCOMM peer after QR/NFC pairing
     * without ever exposing unrelated Bluetooth peripherals to the user.
     */
    private fun resolveAndConnectPeer(peerDeviceId: String, peerDeviceName: String, btHint: String) {
        thread(name = "cb-resolve-peer") {
            // 1. Direct hint if valid MAC
            if (btHint.length == 17 && btHint != "02:00:00:00:00:00" && btHint.contains(":")) {
                beginClient(btHint)
                return@thread
            }
            // 2. Existing database address for this verified deviceId
            val existingAddr = DeviceRegistry.getDevice(this, peerDeviceId)?.btAddress
            if (!existingAddr.isNullOrBlank() && existingAddr != "02:00:00:00:00:00") {
                beginClient(existingAddr)
                return@thread
            }
            // 3. Silently match against bonded devices advertising ClipBridge UUID (never shown in UI!)
            if (Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                beginHost()
                return@thread
            }
            val bonded = try { bluetooth.bondedDevices?.toList().orEmpty() } catch (_: SecurityException) { emptyList() }
            val nameTokens = peerDeviceName.lowercase().split(" ").filter { it.length >= 3 }
            val ordered = bonded.sortedByDescending { dev ->
                val dn = try { dev.name.orEmpty().lowercase() } catch (_: SecurityException) { "" }
                when {
                    dn == peerDeviceName.lowercase() -> 100
                    nameTokens.any { dn.contains(it) } -> 50
                    else -> 0
                }
            }
            for (dev in ordered) {
                try {
                    val devType = try { dev.type } catch (_: SecurityException) { BluetoothDevice.DEVICE_TYPE_UNKNOWN }
                    // Never open Classic RFCOMM against LE-only dual-mode duplicates!
                    if (devType == BluetoothDevice.DEVICE_TYPE_LE) continue
                    val hasUuid = dev.uuids?.any { it.uuid == SERVICE_UUID } == true
                    val nameMatch = nameTokens.any { try { dev.name.orEmpty().lowercase().contains(it) } catch (_: SecurityException) { false } }
                    val major = try { dev.bluetoothClass?.majorDeviceClass ?: -1 } catch (_: SecurityException) { -1 }
                    val isPhoneOrComputer = major == android.bluetooth.BluetoothClass.Device.Major.PHONE ||
                        major == android.bluetooth.BluetoothClass.Device.Major.COMPUTER
                    if (!hasUuid && !nameMatch && !isPhoneOrComputer) continue
                    val addr = dev.address
                    if (sessions.containsKey(addr)) return@thread
                    addLog("Connecting silently to verified peer…")
                    val sock = dev.createRfcommSocketToServiceRecord(SERVICE_UUID)
                    try {
                        val canScan = Build.VERSION.SDK_INT < 31 ||
                            checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (canScan) bluetooth.cancelDiscovery()
                    } catch (_: SecurityException) {}
                    sock.connect()
                    val session = attachSocket(sock, isServer = false)
                    readLoop(session)
                    return@thread
                } catch (_: Exception) {
                    // Try next matching candidate quietly
                }
            }
            // Fallback: stay discoverable so the peer can initiate inbound RFCOMM too
            addLog("Waiting for peer to finish linking…")
            beginHost()
        }
    }

    private fun beginClient(address: String) {
        wantReconnectAddress = address
        if (activeClientLoops.putIfAbsent(address, true) != null) {
            return
        }
        thread(name = "clipbridge-client-${address.takeLast(5)}") {
            try {
                var backoffMs = 1500L
                while (running && wantReconnectAddress == address) {
                    if (sessions.containsKey(address)) {
                        Thread.sleep(2000)
                        continue
                    }
                    try {
                        if (!bluetooth.isEnabled) {
                            refreshAggregateState("Turn Bluetooth ON")
                            Thread.sleep(2500)
                            continue
                        }
                        if (Build.VERSION.SDK_INT >= 31 &&
                            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) {
                            refreshAggregateState("Grant Nearby devices permission")
                            Thread.sleep(2500)
                            continue
                        }
                        val device = bluetooth.getRemoteDevice(address)
                        val name = safeName(device)
                        refreshAggregateState("Connecting to $name…")
                        addLog("Connecting to $name…")
                        val sock = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                        try {
                            val canScan = Build.VERSION.SDK_INT < 31 ||
                                checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            if (canScan) bluetooth.cancelDiscovery()
                        } catch (_: SecurityException) {}
                        sock.connect()
                        backoffMs = 1500L
                        ClipBridgePrefs.setLastDevice(this, address, name)
                        val session = attachSocket(sock, isServer = false)
                        readLoop(session)
                        if (!ClipBridgePrefs.isAutoReconnect(this)) break
                    } catch (e: Exception) {
                        if (running && wantReconnectAddress == address) {
                            refreshAggregateState("Reconnecting in ${backoffMs / 1000}s…")
                            addLog("Connect retry in ${backoffMs / 1000}s")
                            try { Thread.sleep(backoffMs) } catch (_: InterruptedException) { break }
                            backoffMs = (backoffMs * 2).coerceAtMost(10000L)
                        }
                    }
                }
            } finally {
                activeClientLoops.remove(address)
            }
        }
    }

    private fun attachSocket(s: BluetoothSocket, isServer: Boolean): PeerSession {
        val addr = try { s.remoteDevice.address } catch (_: Exception) { UUID.randomUUID().toString() }
        val name = safeName(s.remoteDevice)
        val writer = PrintWriter(s.outputStream, true)
        val session = PeerSession(btAddress = addr, socket = s, writer = writer, peerName = name)
        sessions[addr]?.let { old -> try { old.socket.close() } catch (_: Exception) {} }
        sessions[addr] = session
        if (isServer) {
            try { ClipBridgePrefs.setLastDevice(this, addr, name) } catch (_: Exception) {}
        }
        refreshAggregateState()
        addLog("Peer linked ($name); negotiating Protocol v2…")
        sendHello(session, isAck = false)
        startKeepAlive(session)
        return session
    }

    private fun sendHello(session: PeerSession, isAck: Boolean) {
        val me = DeviceIdentity.get(this)
        val hello = ProtocolFrame(
            version = BridgeProtocol.PROTOCOL_VERSION_V2,
            kind = if (isAck) FrameKind.HELLO_ACK else FrameKind.HELLO,
            senderDeviceId = me.deviceId,
            recipientDeviceId = session.peerDeviceId,
            seq = conflictResolver.nextLocalSeq(),
            nonce = CryptoEngine.randomNonceBase64(12),
            deviceName = me.deviceName,
            avatar = me.avatarKey,
            platform = me.platform,
            publicKey = me.publicKeyBase64,
            transports = listOf("BLUETOOTH_CLASSIC", "NFC_HCE"),
        )
        sendFrameRaw(session, hello)
    }

    private fun startKeepAlive(session: PeerSession) {
        thread(name = "cb-ping-${session.btAddress.takeLast(5)}") {
            while (running && sessions[session.btAddress] === session) {
                try {
                    Thread.sleep(20_000L)
                    if (sessions[session.btAddress] !== session || !running) break
                    val ping = ProtocolFrame(
                        version = session.protocolVersion,
                        kind = FrameKind.PING,
                        senderDeviceId = DeviceIdentity.get(this).deviceId,
                        payload = "ping",
                    )
                    sendExecutor.execute {
                        try {
                            val line = if (session.protocolVersion >= 2) {
                                BridgeProtocol.encodeFrame(ping)
                            } else {
                                BridgeProtocol.encode(BridgeMessage(BridgeProtocol.TYPE_PING, "ping"))
                            }
                            session.writer.println(line)
                            session.writer.flush()
                            if (session.writer.checkError()) throw IllegalStateException("stream closed")
                        } catch (_: Exception) {
                            closeSession(session, "Keepalive timeout")
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun readLoop(session: PeerSession) {
        try {
            val reader = BufferedReader(InputStreamReader(session.socket.inputStream, Charsets.UTF_8))
            while (running && sessions[session.btAddress] === session) {
                val line = reader.readLine() ?: break
                val frame = BridgeProtocol.decodeFrame(line)
                if (frame == null) {
                    addLog("Rejected malformed/oversized frame")
                    continue
                }
                when (frame.kind) {
                    FrameKind.PING -> continue
                    FrameKind.HELLO -> handleHello(session, frame, replyAck = true)
                    FrameKind.HELLO_ACK -> handleHello(session, frame, replyAck = false)
                    FrameKind.ACK -> handleAck(frame)
                    FrameKind.REJECT -> {
                        addLog("Peer rejected session")
                        closeSession(session, "Rejected by peer")
                        break
                    }
                    FrameKind.CLIP -> handleIncomingClip(session, frame)
                    FrameKind.DIAL_REQ -> handleIncomingDialRequest(session, frame)
                    FrameKind.DIAL_STATUS -> handleIncomingDialStatus(session, frame)
                    FrameKind.DIAL_END -> handleIncomingDialEnd(session, frame)
                    FrameKind.INCOMING_CALL -> handleRemoteIncomingCall(session, frame)
                    FrameKind.CALL_ACTION -> handleRemoteCallAction(session, frame)
                }
            }
        } catch (e: Exception) {
            addLog("Peer disconnected: ${session.peerName}")
        } finally {
            closeSession(session, null)
        }
    }

    private fun handleHello(session: PeerSession, frame: ProtocolFrame, replyAck: Boolean) {
        val me = DeviceIdentity.get(this)
        if (frame.senderDeviceId.isBlank() || frame.publicKey.isBlank()) return

        if (DeviceRegistry.isRevoked(this, frame.senderDeviceId)) {
            // If the user explicitly tapped Connect Now on this phone in AddDeviceActivity, allow re-approval prompt!
            if (allowRepairAddresses.remove(session.btAddress) != null) {
                addLog("User requested re-pairing for previously revoked peer (${frame.deviceName})")
            } else {
                sendFrameRaw(session, ProtocolFrame(kind = FrameKind.REJECT, senderDeviceId = me.deviceId, ackStatus = "REVOKED"))
                addLog("Blocked revoked device (${frame.deviceName})")
                closeSession(session, "Revoked device blocked")
                return
            }
        }

        val peerPub = runCatching { CryptoEngine.decodePublicKey(frame.publicKey) }.getOrNull() ?: return
        val sessionKey = runCatching {
            CryptoEngine.deriveSessionKey(DeviceIdentity.privateKey(this), peerPub, me.deviceId, frame.senderDeviceId)
        }.getOrNull() ?: return
        val fingerprint = CryptoEngine.publicKeyFingerprint(peerPub.encoded)

        session.peerDeviceId = frame.senderDeviceId
        session.peerName = frame.deviceName.ifBlank { session.peerName }
        if (frame.avatar.isNotBlank()) {
            session.avatar = frame.avatar
            ClipBridgePrefs.setPeerAvatar(this, frame.senderDeviceId, frame.avatar)
        } else {
            session.avatar = ClipBridgePrefs.getPeerAvatar(this, frame.senderDeviceId).orEmpty()
        }
        session.platform = frame.platform.ifBlank { "ANDROID" }
        session.fingerprint = fingerprint
        session.sessionKey = sessionKey
        session.protocolVersion = BridgeProtocol.PROTOCOL_VERSION_V2

        val existing = DeviceRegistry.getDevice(this, frame.senderDeviceId)
        val alreadyTrusted = existing?.trustedStatus == TrustStatus.TRUSTED
        val record = DeviceRecord(
            deviceId = frame.senderDeviceId,
            deviceName = session.peerName,
            platform = session.platform,
            publicKey = frame.publicKey,
            fingerprint = fingerprint,
            btAddress = session.btAddress,
            // Bonding alone NEVER grants ClipBridge trust! Unknown peers require explicit user approval.
            trustedStatus = if (alreadyTrusted) TrustStatus.TRUSTED else TrustStatus.PENDING,
            autoSyncEnabled = existing?.autoSyncEnabled ?: true,
            lastSeen = System.currentTimeMillis(),
            supportedTransports = frame.transports.ifEmpty { listOf("BLUETOOTH_CLASSIC") },
        )
        if (alreadyTrusted) {
            DeviceRegistry.trustDevice(this, record)
            session.trustStatus = TrustStatus.TRUSTED
            addLog("E2E encrypted channel ready (${session.peerName}, fp=${fingerprint.take(4)}…)")
            if (replyAck) sendHello(session, isAck = true)
            refreshAggregateState()
            flushPendingQueue(session)
        } else {
            DeviceRegistry.recordPendingApproval(this, record)
            session.trustStatus = TrustStatus.PENDING
            addLog("Pending approval for unknown peer (${session.peerName}, fp=${fingerprint.take(4)}…)")
            if (replyAck) sendHello(session, isAck = true)
            refreshAggregateState()
        }
    }

    private fun handleAck(frame: ProtocolFrame) {
        if (frame.ackFor.isBlank()) return
        val status = frame.ackStatus.ifBlank { "OK" }
        try { LocalDatabase.get(this).markTransferCompleted(frame.ackFor, "Delivered") } catch (_: Throwable) {}
        val eventId = transferToEventId.remove(frame.ackFor)
        if (eventId != null) {
            RecentClipStore.updateStatusByEventId(eventId, if (status == "REJECTED" || status == "UNAUTHORIZED") "Failed" else "Delivered")
            notifyTransferAck(eventId, status)
        }
        addLog("ACK received (${frame.ackFor.take(6)}… → $status)")
        notifyUi()
    }

    private fun handleIncomingClip(session: PeerSession, frame: ProtocolFrame) {
        // Strict authorization check (P10): reject clipboard transfers from unapproved or revoked peers!
        val senderId = frame.senderDeviceId.ifBlank { session.peerDeviceId }
        if (!DeviceRegistry.isTrusted(this, senderId)) {
            addLog("Blocked unauthorized clip transfer from unapproved peer")
            sendAck(session, frame.transferId, "UNAUTHORIZED")
            return
        }
        // Strict Receive-only gate: a phone in SEND mode must not accept/overwrite its clipboard from incoming transfers!
        if (!ModePolicy.shouldAcceptIncomingBt(ClipBridgePrefs.getDeviceMode(this))) {
            addLog("Ignored incoming clip (this device is in Send mode)")
            sendAck(session, frame.transferId, "SEND_MODE_ONLY")
            return
        }
        val plaintext = BridgeProtocol.extractAndVerifyPayload(frame, session.sessionKey) ?: run {
            addLog("Integrity/decrypt check failed for incoming frame")
            sendAck(session, frame.transferId, "REJECTED")
            return
        }
        if (plaintext.isBlank()) return

        val policy = ClipBridgePrefs.getIncomingPolicy(this)
        val isSensitive = frame.sensitivity != Sensitivity.NORMAL
        val action = conflictResolver.evaluateIncoming(
            transferId = frame.transferId,
            nonce = frame.nonce.ifBlank { null },
            incomingSeq = frame.seq,
            createdAt = frame.createdAt,
            senderDeviceId = frame.senderDeviceId.ifBlank { session.peerDeviceId },
            policy = policy,
            isSensitive = isSensitive,
            blockSensitiveAutoApply = ClipBridgePrefs.isBlockSensitiveAutoSync(this),
        )

        if (action == ConflictAction.IGNORE_DUPLICATE) {
            sendAck(session, frame.transferId, "DUPLICATE")
            return
        }

        val hintType = if (frame.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
        lastReceivedHash = CryptoEngine.sha256Hex(plaintext)
        val initialStatus = when (action) {
            ConflictAction.ACCEPT_AND_APPLY -> "Received"
            ConflictAction.ACCEPT_HISTORY_ONLY -> "History only"
            ConflictAction.IGNORE_OUTDATED -> "Older event"
            ConflictAction.ASK_USER -> "Tap to copy"
            ConflictAction.IGNORE_DUPLICATE -> "Duplicate"
        }
        RecentClipStore.record(plaintext, hintType, "received", status = initialStatus, eventId = frame.eventId, seq = frame.seq)
        addLog("Incoming (${SmartClassifier.safeMetadataSummary(frame.contentType, plaintext.length, frame.sensitivity)} → $initialStatus)")
        sendAck(session, frame.transferId, if (action == ConflictAction.ACCEPT_AND_APPLY) "APPLIED" else "HISTORY_ONLY")

        mainHandler.post {
            if (action == ConflictAction.ACCEPT_AND_APPLY) {
                putClipboard(plaintext)
            }
            val isCall = frame.contentType == ContentType.PHONE
            showReceivedNotification(plaintext, frame.contentType, frame.sensitivity)
            if (action != ConflictAction.ACCEPT_HISTORY_ONLY) {
                DropAnimationActivity.launch(this, plaintext, "received", session.peerName, isCall)
            }
        }
    }

    private fun sendAck(session: PeerSession, transferId: String, status: String) {
        if (session.protocolVersion < 2) return
        val ack = ProtocolFrame(
            version = BridgeProtocol.PROTOCOL_VERSION_V2,
            kind = FrameKind.ACK,
            senderDeviceId = DeviceIdentity.get(this).deviceId,
            recipientDeviceId = session.peerDeviceId,
            ackFor = transferId,
            ackStatus = status,
        )
        sendFrameRaw(session, ack)
    }

    private fun sendDialStatus(session: PeerSession, transferId: String, status: String) {
        val frame = ProtocolFrame(
            version = BridgeProtocol.PROTOCOL_VERSION_V2,
            kind = FrameKind.DIAL_STATUS,
            senderDeviceId = DeviceIdentity.get(this).deviceId,
            recipientDeviceId = session.peerDeviceId,
            ackFor = transferId,
            ackStatus = status,
        )
        sendFrameRaw(session, frame)
    }

    private fun resolveDialTarget(explicitTargetId: String? = null): PeerSession? {
        val preferred = explicitTargetId?.takeIf { it.isNotBlank() }
            ?: ClipBridgePrefs.getRemoteDialTargetId(this)
        val trusted = sessions.values.filter { it.trustStatus == TrustStatus.TRUSTED }
        if (!preferred.isNullOrBlank()) {
            trusted.firstOrNull { it.peerDeviceId == preferred }?.let { return it }
        }
        return trusted.firstOrNull()
    }

    private fun sendDialRequestFrame(rawNumber: String, explicitTargetId: String? = null) {
        val clean = RemoteCallPolicy.sanitizeDialNumber(rawNumber)
        if (clean == null) {
            lastDialStatus = "Invalid phone number"
            lastDialActive = false
            notifyDialUi()
            return
        }
        val target = resolveDialTarget(explicitTargetId)
        if (target == null) {
            lastDialStatus = "No trusted phone connected"
            lastDialActive = false
            notifyDialUi()
            mainHandler.post { Toast.makeText(this, "Connect a trusted phone first for Remote Call", Toast.LENGTH_SHORT).show() }
            return
        }
        val me = DeviceIdentity.get(this)
        val seq = conflictResolver.nextLocalSeq()
        val frame = BridgeProtocol.buildDialRequestFrame(
            senderDeviceId = me.deviceId,
            recipientDeviceId = target.peerDeviceId,
            dialNumber = clean,
            seq = seq,
            sessionKey = target.sessionKey,
        )
        lastDialNumber = clean
        lastDialStatus = "Dialing via ${target.peerName}…"
        lastDialActive = true
        notifyDialUi()
        RecentClipStore.record(clean, BridgeProtocol.TYPE_CALL, "dialer", status = "Remote Dial")
        addLog("Remote call sent → ${target.peerName} (len=${clean.length})")
        sendFrameRaw(target, frame)
    }

    private fun sendDialEndFrame() {
        val target = resolveDialTarget() ?: return
        val frame = ProtocolFrame(
            version = BridgeProtocol.PROTOCOL_VERSION_V2,
            kind = FrameKind.DIAL_END,
            senderDeviceId = DeviceIdentity.get(this).deviceId,
            recipientDeviceId = target.peerDeviceId,
        )
        sendFrameRaw(target, frame)
    }

    private fun handleIncomingDialRequest(session: PeerSession, frame: ProtocolFrame) {
        val senderId = frame.senderDeviceId.ifBlank { session.peerDeviceId }
        val trusted = DeviceRegistry.isTrusted(this, senderId)
        val hostOn = ClipBridgePrefs.isRemoteDialHostEnabled(this)
        val hasCallPerm = Build.VERSION.SDK_INT < 23 ||
            checkSelfPermission(android.Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val decrypted = BridgeProtocol.extractAndVerifyPayload(frame, session.sessionKey) ?: run {
            sendDialStatus(session, frame.transferId, "DECRYPT_FAIL")
            return
        }
        when (RemoteCallPolicy.evaluateIncomingDial(hostOn, trusted, hasCallPerm, decrypted)) {
            RemoteCallGateResult.UNAUTHORIZED -> {
                addLog("Blocked remote call from unauthorized peer")
                sendDialStatus(session, frame.transferId, "UNAUTHORIZED")
            }
            RemoteCallGateResult.HOST_DISABLED -> {
                addLog("Remote call rejected (Remote Call Host is OFF)")
                sendDialStatus(session, frame.transferId, "DISABLED")
            }
            RemoteCallGateResult.NO_PERMISSION -> {
                addLog("Remote call rejected (CALL_PHONE permission missing)")
                sendDialStatus(session, frame.transferId, "NO_PERMISSION")
            }
            RemoteCallGateResult.INVALID_NUMBER -> {
                sendDialStatus(session, frame.transferId, "INVALID_NUMBER")
            }
            RemoteCallGateResult.ALLOW -> {
                val clean = RemoteCallPolicy.sanitizeDialNumber(decrypted)!!
                // Check SIM state honestly before trying to place a cellular call
                val telMgr = try { getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager } catch (_: Throwable) { null }
                if (telMgr?.simState == android.telephony.TelephonyManager.SIM_STATE_ABSENT) {
                    addLog("Remote call rejected (no SIM card in this device)")
                    sendDialStatus(session, frame.transferId, "NO_SIM")
                    return
                }
                // Mark as remote-placed BEFORE calling placeCall so OutgoingCallReceiver NEVER loops it back!
                markRemotePlacedCall(clean)
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isLockedOrOff = (km?.isKeyguardLocked == true) || (pm?.isInteractive == false)
                if (isLockedOrOff) {
                    wakeScreenForRemoteCall()
                    try {
                        // Launch over-lockscreen Activity so Android 14–17 / Vivo OriginOS allows placing the call.
                        RemoteCallTrampolineActivity.launch(this, clean, frame.transferId, session.btAddress, session.peerName)
                        addLog("Launching lockscreen trampoline for remote call from ${session.peerName}")
                        sendDialStatus(session, frame.transferId, "DIALING")
                        return
                    } catch (e: Throwable) {
                        addLog("Trampoline launch failed (${e.javaClass.simpleName}); attempting direct placeCall")
                    }
                }
                val ok = placeSimCall(clean)
                sendDialStatus(session, frame.transferId, if (ok) "DIALING" else "FAILED")
                addLog("Remote SIM call ${if (ok) "placed" else "failed"} for ${session.peerName} (len=${clean.length})")
                if (ok) {
                    mainHandler.post {
                        Toast.makeText(this, "Calling via SIM for ${session.peerName}", Toast.LENGTH_SHORT).show()
                    }
                } else if (isLockedOrOff) {
                    showRemoteCallFallbackNotification(clean, session.peerName)
                }
            }
        }
    }

    private fun handleIncomingDialStatus(session: PeerSession, frame: ProtocolFrame) {
        val status = frame.ackStatus
        lastDialStatus = when (status) {
            "DIALING" -> "Calling on ${session.peerName}…"
            "ACTIVE" -> "Call active on ${session.peerName}"
            "ENDED" -> "Call ended on ${session.peerName}"
            "DISABLED" -> "Open ClipBridge → Calls on ${session.peerName} and turn on 'Make calls from this phone'"
            "NO_PERMISSION", "END_NO_PERM" -> "Allow Phone permission on ${session.peerName}"
            "UNAUTHORIZED" -> "Approve trust on ${session.peerName} first"
            "INVALID_NUMBER" -> "Number cannot be dialed"
            "NO_SIM" -> "No SIM card inserted in ${session.peerName}"
            "LOCKED_BLOCKED" -> "${session.peerName} is locked and blocked placing the call. Unlock once or allow lockscreen notifications."
            "END_OEM_BLOCKED", "END_UNSUPPORTED" -> "Android blocked ending the call on ${session.peerName} — hang up on that phone"
            else -> "Call status: $status"
        }
        val wasActive = lastDialActive
        lastDialActive = (status == "DIALING" || status == "ACTIVE")
        if (status == "ENDED" || (!lastDialActive && wasActive)) {
            lastDialEndedAtMs = System.currentTimeMillis()
            clearRemoteIncomingNotification()
        }
        addLog("Remote dial status from ${session.peerName}: $status")
        notifyDialUi()
        notifyUi()
    }

    private fun handleIncomingDialEnd(session: PeerSession, frame: ProtocolFrame) {
        val senderId = frame.senderDeviceId.ifBlank { session.peerDeviceId }
        if (!DeviceRegistry.isTrusted(this, senderId) || !ClipBridgePrefs.isRemoteDialHostEnabled(this)) return
        val status = endSimCallStatus()
        if (status == "ENDED") {
            lastDialActive = false
            lastDialStatus = "Call ended"
            lastDialEndedAtMs = System.currentTimeMillis()
            clearRemoteIncomingNotification()
            notifyDialUi()
            emitCallStateToTrustedPeers("ENDED")
        }
        sendDialStatus(session, frame.transferId, status)
    }

    private fun placeSimCall(number: String): Boolean = placeSimCallFromContext(this, number)

    private fun showRemoteCallFallbackNotification(number: String, peerName: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val callPending = PendingIntent.getActivity(this, 49, callIntent, pendingFlags())
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_RECEIVED)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        builder
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle("Call requested by $peerName")
            .setContentText("Tap to place call")
            .setCategory(Notification.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(callPending)
            .setFullScreenIntent(callPending, true)
        try {
            nm.notify(NOTIF_ID_REMOTE_PLACE_FALLBACK, builder.build())
        } catch (_: Throwable) {}
    }

    private fun handleRemoteIncomingCall(session: PeerSession, frame: ProtocolFrame) {
        val senderId = frame.senderDeviceId.ifBlank { session.peerDeviceId }
        if (!DeviceRegistry.isTrusted(this, senderId)) return
        when (frame.ackStatus) {
            "RINGING" -> {
                val caller = frame.deviceName.ifBlank { frame.payload.ifBlank { "Unknown Caller" } }
                val sub = if (frame.deviceName.isNotBlank() && frame.payload.isNotBlank()) {
                    SmartClassifier.formatDisplay(frame.payload, ContentType.PHONE)
                } else ""
                showRemoteIncomingNotification(session.peerDeviceId, session.peerName, caller, sub)
                addLog("Remote incoming call alert from ${session.peerName}")
            }
            "ACTIVE" -> {
                clearRemoteIncomingNotification()
                lastDialActive = true
                lastDialStatus = "Call active on ${session.peerName}"
                notifyDialUi()
                notifyUi()
            }
            "ENDED" -> {
                clearRemoteIncomingNotification()
                lastDialActive = false
                lastDialStatus = "Call ended on ${session.peerName}"
                lastDialEndedAtMs = System.currentTimeMillis()
                notifyDialUi()
                notifyUi()
            }
        }
    }

    private fun handleRemoteCallAction(session: PeerSession, frame: ProtocolFrame) {
        val senderId = frame.senderDeviceId.ifBlank { session.peerDeviceId }
        if (!DeviceRegistry.isTrusted(this, senderId) || !ClipBridgePrefs.isRemoteDialHostEnabled(this)) return
        when (frame.ackStatus) {
            "ANSWER" -> {
                if (ClipBridgeInCallService.hasActiveLocalCall()) {
                    ClipBridgeInCallService.answerCall()
                } else if (Build.VERSION.SDK_INT >= 26 &&
                    checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) == android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    try {
                        val tm = getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
                        @Suppress("DEPRECATION")
                        tm?.acceptRingingCall()
                    } catch (_: Throwable) {}
                }
            }
            "DECLINE" -> endSimCallStatus()
        }
    }

    private fun showRemoteIncomingNotification(peerDeviceId: String, peerName: String, caller: String, sub: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ansPending = PendingIntent.getBroadcast(
            this, 41,
            Intent(this, InCallActionReceiver::class.java).apply {
                action = InCallActionReceiver.ACTION_REMOTE_ANSWER
                putExtra(EXTRA_PEER_ID, peerDeviceId)
            },
            pendingFlags(),
        )
        val decPending = PendingIntent.getBroadcast(
            this, 42,
            Intent(this, InCallActionReceiver::class.java).apply {
                action = InCallActionReceiver.ACTION_REMOTE_DECLINE
                putExtra(EXTRA_PEER_ID, peerDeviceId)
            },
            pendingFlags(),
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_RECEIVED)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        builder
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle("Incoming on $peerName")
            .setContentText(if (sub.isNotBlank()) "$caller · $sub" else caller)
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Decline", decPending).build())
            .addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Answer", ansPending).build())
        try {
            nm.notify(NOTIF_ID_REMOTE_CALL, builder.build())
        } catch (_: Throwable) {}
    }

    private fun clearRemoteIncomingNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID_REMOTE_CALL)
        } catch (_: Throwable) {}
    }

    private fun endSimCallStatus(): String {
        // Path 1: Disconnect cleanly through our own InCallService when Clipy is Default Phone app
        if (ClipBridgeInCallService.hasActiveLocalCall()) {
            ClipBridgeInCallService.rejectOrDisconnect()
            return "ENDED"
        }
        // Path 2: TelecomManager.endCall() (API 28+, requires ANSWER_PHONE_CALLS)
        if (Build.VERSION.SDK_INT >= 28) {
            if (checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return "END_NO_PERM"
            }
            try {
                val tm = getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
                @Suppress("DEPRECATION")
                if (tm?.endCall() == true) return "ENDED"
            } catch (_: Throwable) {}
        }
        // Path 3: If phone is already IDLE, report ENDED instead of a false error!
        try {
            if (Build.VERSION.SDK_INT < 23 ||
                checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                val telMgr = getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                @Suppress("DEPRECATION")
                if (telMgr?.callState == android.telephony.TelephonyManager.CALL_STATE_IDLE) {
                    return "ENDED"
                }
            }
        } catch (_: Throwable) {}
        // Honest Android 14-17 / Vivo OEM restriction: non-default dialers cannot terminate calls
        return "END_OEM_BLOCKED"
    }

    private fun flushPendingQueue(session: PeerSession) {
        if (!ModePolicy.canAutoSendOutbound(ClipBridgePrefs.getDeviceMode(this))) {
            return
        }
        val now = System.currentTimeMillis()
        pendingQueue.removeAll { (now - it.createdAt) > 10 * 60_000L } // expire after 10 min
        val toSend = pendingQueue.filter { it.targets.isNullOrEmpty() || session.peerDeviceId in it.targets }
        toSend.forEach { q ->
            pendingQueue.remove(q)
            sendToSession(session, q.text, q.type, q.eventId)
        }
    }

    private fun enqueueSend(text: String, type: String, targetDeviceIds: List<String>?, eventId: String) {
        val utf8Len = text.toByteArray(Charsets.UTF_8).size
        if (utf8Len > BridgeProtocol.MAX_PLAINTEXT_BYTES) {
            addLog("Rejected oversized send (len=$utf8Len bytes)")
            mainHandler.post { Toast.makeText(this, "Text exceeds 256 KB limit", Toast.LENGTH_SHORT).show() }
            return
        }
        val now = System.currentTimeMillis()
        val hash = CryptoEngine.sha256Hex(text)
        if (hash == lastSentHash && (now - lastSentTs) < 2500L) return

        val matched = sessions.values.filter { s ->
            targetDeviceIds.isNullOrEmpty() || s.peerDeviceId in targetDeviceIds || s.btAddress in targetDeviceIds
        }
        if (matched.isEmpty()) {
            pendingQueue.add(QueuedTransfer(text, type, eventId, targetDeviceIds))
            RecentClipStore.updateStatusByEventId(eventId, "Queued")
            addLog("No active peer — queued transfer (len=$utf8Len)")
            return
        }
        lastSentHash = hash
        lastSentTs = now
        matched.forEach { session ->
            sendToSession(session, text, type, eventId)
        }
    }

    private fun sendToSession(session: PeerSession, text: String, type: String, eventId: String) {
        val me = DeviceIdentity.get(this)
        val seq = conflictResolver.nextLocalSeq()
        conflictResolver.markLocalApplied(seq, System.currentTimeMillis(), me.deviceId)
        val transferId = UUID.randomUUID().toString()
        transferToEventId[transferId] = eventId

        sendExecutor.execute {
            try {
                if (session.protocolVersion >= 2) {
                    val frame = BridgeProtocol.buildClipFrame(
                        senderDeviceId = me.deviceId,
                        recipientDeviceId = session.peerDeviceId,
                        plaintext = text,
                        seq = seq,
                        hintType = type,
                        sessionKey = session.sessionKey,
                        transferId = transferId,
                        eventId = eventId,
                    )
                    val encoded = BridgeProtocol.encodeFrame(frame)
                    session.writer.println(encoded)
                    session.writer.flush()
                    if (session.writer.checkError()) throw IllegalStateException("stream closed")
                    try {
                        LocalDatabase.get(this).upsertTransfer(
                            TransferRecord(
                                transferId = transferId,
                                eventId = eventId,
                                sourceDeviceId = me.deviceId,
                                destinationDeviceId = session.peerDeviceId,
                                transport = "BLUETOOTH_CLASSIC",
                                status = "Sent",
                                retryCount = 0,
                                createdAt = frame.createdAt,
                                completedAt = null,
                            ),
                        )
                    } catch (_: Throwable) {}
                } else {
                    val encoded = BridgeProtocol.encode(BridgeMessage(type, text, System.currentTimeMillis()))
                    session.writer.println(encoded)
                    session.writer.flush()
                }
                RecentClipStore.updateStatusByEventId(eventId, "Sent")
                val cls = SmartClassifier.classify(text, type)
                addLog("Sent (${SmartClassifier.safeMetadataSummary(cls.contentType, text.length, cls.sensitivity)} → ${session.peerName})")
                mainHandler.post {
                    Toast.makeText(this, "Sent to ${session.peerName}", Toast.LENGTH_SHORT).show()
                    DropAnimationActivity.launch(this, text, "sent", session.peerName, cls.contentType == ContentType.PHONE)
                }
            } catch (e: Exception) {
                RecentClipStore.updateStatusByEventId(eventId, "Queued")
                pendingQueue.add(QueuedTransfer(text, type, eventId, listOf(session.peerDeviceId)))
                addLog("Send failed; queued for retry")
            }
        }
    }

    private fun sendFrameRaw(session: PeerSession, frame: ProtocolFrame) {
        sendExecutor.execute {
            try {
                val encoded = BridgeProtocol.encodeFrame(frame)
                session.writer.println(encoded)
                session.writer.flush()
            } catch (_: Exception) {
                closeSession(session, "Write error")
            }
        }
    }

    private fun showReceivedNotification(text: String, contentType: ContentType, sensitivity: Sensitivity) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val id = NOTIF_ID_RECEIVED_BASE + (receivedNotifCounter++ % 5)
        val copyIntent = Intent(this, CopyActionActivity::class.java).apply {
            putExtra(CopyActionActivity.EXTRA_COPY_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val copyPending = PendingIntent.getActivity(this, id * 10 + 1, copyIntent, pendingFlags())
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_RECEIVED)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }

        val masked = SmartClassifier.maskIfSensitive(text, sensitivity, maskEnabled = true)
        val displayStr = if (contentType == ContentType.PHONE) SmartClassifier.formatDisplay(text, contentType) else masked
        val title = when (contentType) {
            ContentType.PHONE -> "ClipBridge · Phone number"
            ContentType.OTP -> "ClipBridge · One-time code"
            ContentType.URL -> "ClipBridge · Link received"
            ContentType.EMAIL -> "ClipBridge · Email received"
            ContentType.WIFI_PASSWORD -> "ClipBridge · Sensitive item"
            ContentType.BANK_ACCOUNT, ContentType.UPI -> "ClipBridge · Payment detail"
            else -> "ClipBridge · Clipboard received"
        }
        builder
            .setSmallIcon(
                when (contentType) {
                    ContentType.PHONE -> R.drawable.ic_phone
                    ContentType.OTP, ContentType.WIFI_PASSWORD, ContentType.BANK_ACCOUNT -> R.drawable.ic_shield
                    ContentType.URL -> R.drawable.ic_share_nav
                    else -> R.drawable.ic_copy
                },
            )
            .setContentTitle(title)
            .setContentText(displayStr)
            .setAutoCancel(true)
            .setContentIntent(copyPending)
            .addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Copy", copyPending).build())

        if (contentType == ContentType.PHONE) {
            val dialNum = SmartClassifier.normalizePhoneNumber(text)
            val dialPending = PendingIntent.getActivity(
                this,
                id * 10 + 2,
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(dialNum)}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
                pendingFlags(),
            )
            builder.addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Dial", dialPending).build())
        } else if (contentType == ContentType.URL) {
            val openPending = PendingIntent.getActivity(
                this,
                id * 10 + 3,
                Intent(Intent.ACTION_VIEW, Uri.parse(text.trim())).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
                pendingFlags(),
            )
            builder.addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Open", openPending).build())
        }
        nm.notify(id, builder.build())
    }

    private fun readClipboard(): String = try {
        if (clipboard.hasPrimaryClip()) clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "" else ""
    } catch (_: Exception) { "" }

    private fun putClipboard(value: String) {
        try {
            handlingIncoming = true
            clipboard.setPrimaryClip(ClipData.newPlainText("ClipBridge", value))
        } catch (_: Exception) {
        } finally {
            handlingIncoming = false
        }
    }

    private fun safeName(device: BluetoothDevice): String = try {
        device.name ?: device.address
    } catch (_: SecurityException) {
        "paired device"
    }

    private fun closeSession(session: PeerSession, reason: String?) {
        if (sessions.remove(session.btAddress, session)) {
            try { session.socket.close() } catch (_: Exception) {}
            if (reason != null) addLog(reason)
            refreshAggregateState()
        } else {
            try { session.socket.close() } catch (_: Exception) {}
        }
    }

    private fun closeAllConnections(clearIntent: Boolean) {
        if (clearIntent) {
            hostMode = false
            wantReconnectAddress = null
            try { bleAdvertiser?.stopAdvertising() } catch (_: Throwable) {}
        }
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        isHostListening = false
        sessions.values.toList().forEach { s ->
            try { s.socket.close() } catch (_: Exception) {}
        }
        sessions.clear()
        refreshAggregateState("Not connected")
    }
}
