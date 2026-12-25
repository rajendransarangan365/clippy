package com.clipbridge.app.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.ClipBridgeService
import com.clipbridge.app.R
import com.clipbridge.app.core.CryptoEngine
import com.clipbridge.app.core.DeviceIdentity
import com.clipbridge.app.core.DeviceRecord
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.TrustStatus
import com.clipbridge.app.pairing.ActivePairingSession
import com.clipbridge.app.pairing.PairingBootstrap
import com.clipbridge.app.pairing.PairingHub
import com.clipbridge.app.pairing.PairingResult
import com.clipbridge.app.pairing.QrCodec
import com.clipbridge.app.transport.BleDiscovery
import com.clipbridge.app.transport.NearbyClipBridgeDevice

/**
 * Dedicated universal pairing screen ("Connect a Device"):
 *   - Method A (Primary): QR Code (Show My QR with countdown + offline Scan QR)
 *   - Method B: ClipBridge-only Nearby Device Discovery (strict BLE Service UUID filter — ZERO headphones/TVs!)
 *   - Method C: Enter / Share short-lived 6-digit Pairing Code (rate-limited)
 *   - Method D (Optional): Tap with NFC (gracefully hidden/fallback when hardware absent)
 *
 * NEVER displays the raw Android system paired Bluetooth device list or MAC addresses!
 */
class AddDeviceActivity : Activity(), NfcAdapter.ReaderCallback {

    companion object {
        const val EXTRA_AUTO_ACTION = "auto_action" // "scan" | "show_qr" | "nearby"
        private const val REQ_CAMERA = 701
        private const val REQ_DISCOVERY_PERMS = 702
        private const val REQ_QR_SCAN = 703
    }

    private lateinit var colors: AppColors
    private lateinit var metrics: LayoutMetrics
    private lateinit var bleDiscovery: BleDiscovery
    private var nfcAdapter: NfcAdapter? = null
    private val handler = Handler(Looper.getMainLooper())

    private var activeSession: ActivePairingSession? = null
    private var qrPanel: LinearLayout? = null
    private var qrImage: ImageView? = null
    private var qrCountdown: TextView? = null
    private var qrCodeLabel: TextView? = null
    private var nearbyPanel: LinearLayout? = null
    private var nearbyStatusText: TextView? = null
    private var nearbyListContainer: LinearLayout? = null
    private var codePanel: LinearLayout? = null
    private var codeInput: EditText? = null
    private var codeStatusLabel: TextView? = null
    private var linkingBanner: LinearLayout? = null
    private var linkingTitle: TextView? = null
    private var linkingDetail: TextView? = null
    private var linkingActions: LinearLayout? = null
    private var awaitingPeerName: String? = null
    private var awaitingPeerAddr: String? = null
    private var approvedDialogShownFor: String? = null
    private var autoFinishScheduled = false

    private val linkUiListener: () -> Unit = {
        runOnUiThread { updateLinkingStatus() }
    }

    private val countdownTick = object : Runnable {
        override fun run() {
            val s = activeSession ?: return
            val remainMs = (s.bootstrap.expiresAt - System.currentTimeMillis()).coerceAtLeast(0L)
            if (remainMs <= 0L) {
                qrCountdown?.text = "Expired — tap Regenerate"
                qrCountdown?.setTextColor(colors.danger)
                qrImage?.alpha = 0.25f
                return
            }
            val secs = (remainMs / 1000L).toInt()
            val mm = secs / 60
            val ss = secs % 60
            qrCountdown?.text = "Expires in %d:%02d".format(mm, ss)
            qrCountdown?.setTextColor(if (secs < 20) colors.warning else colors.textSecondary)
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Clipy)
        super.onCreate(savedInstanceState)
        colors = AppColors.of(this)
        metrics = LayoutMetrics.of(this)
        bleDiscovery = BleDiscovery(this)
        nfcAdapter = try { NfcAdapter.getDefaultAdapter(this) } catch (_: Throwable) { null }
        buildUi()
        handleIncomingPairingIntent(intent)
        when (intent?.getStringExtra(EXTRA_AUTO_ACTION)) {
            "scan" -> window.decorView.post { startQrScan() }
            "show_qr" -> window.decorView.post { showMyQrSession() }
            "nearby" -> window.decorView.post { toggleNearbyDiscovery() }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIncomingPairingIntent(intent)
    }

    private fun handleIncomingPairingIntent(intent: Intent?) {
        val uri = intent?.data?.toString()
        if (!uri.isNullOrBlank() && (uri.startsWith("cb://p?", true) || uri.startsWith("clipbridge://pair?", true))) {
            handleScannedBootstrap(uri, "NFC / Link")
            return
        }
        if (intent?.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {
            @Suppress("DEPRECATION")
            val raw = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
            val msg = raw?.firstOrNull() as? NdefMessage
            val ndefUri = msg?.records?.firstOrNull()?.toUri()?.toString()
            if (!ndefUri.isNullOrBlank() && (ndefUri.startsWith("cb://p?", true) || ndefUri.startsWith("clipbridge://pair?", true))) {
                handleScannedBootstrap(ndefUri, "NFC")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ClipBridgeService.setUiListener(linkUiListener)
        updateLinkingStatus()
    }

    override fun onPause() {
        PairingHub.nfcPairingModeActive = false
        ClipBridgeService.setUiListener(null)
        super.onPause()
    }

    override fun onDestroy() {
        PairingHub.nfcPairingModeActive = false
        handler.removeCallbacks(countdownTick)
        bleDiscovery.stopScanning()
        bleDiscovery.stopAdvertising()
        try { nfcAdapter?.disableReaderMode(this) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildUi() {
        if (Build.VERSION.SDK_INT < 30) {
            try {
                @Suppress("DEPRECATION") window.statusBarColor = colors.background
                @Suppress("DEPRECATION") window.navigationBarColor = colors.background
            } catch (_: Throwable) {}
        }

        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        // Clean back header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(10), dp(metrics.screenPadH), dp(8))
        }
        val backBtn = TextView(this).apply {
            text = "‹ Back"
            textSize = 16f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(4), dp(6), dp(12), dp(6))
            attachSoftPress()
            setOnClickListener { finish() }
        }
        header.addView(backBtn)
        shell.addView(header)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(4), dp(metrics.screenPadH), dp(24))
        }

        // Title & Subtitle
        content.addView(TextView(this).apply {
            text = "Add Device"
            textSize = metrics.titleSp
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        content.addView(TextView(this).apply {
            text = "Discover nearby ClipBridge devices over Bluetooth, or pair with an optional QR code."
            textSize = metrics.bodySp - 0.5f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(4), 0, dp(16))
        })

        // Live Connection Progress & Approval Card (never closes silently while linking!)
        linkingBanner = AppleUiComponents.groupedCard(this, colors, metrics).apply {
            visibility = View.GONE
        }
        linkingTitle = TextView(this).apply {
            textSize = 15.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        }
        linkingDetail = TextView(this).apply {
            textSize = metrics.captionSp + 0.5f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(3), 0, dp(8))
        }
        linkingActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        linkingBanner!!.addView(linkingTitle)
        linkingBanner!!.addView(linkingDetail)
        linkingBanner!!.addView(linkingActions)
        content.addView(linkingBanner, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // METHOD A (PRIMARY): NEARBY BLUETOOTH DISCOVERY
        val btCard = AppleUiComponents.groupedCard(this, colors, metrics)
        val btHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        btHead.addView(AppleUiComponents.iconBadge(this, R.drawable.ic_bluetooth, colors.onPrimary, colors.primary, 38, 20))
        val btHeadCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        btHeadCol.addView(TextView(this).apply { text = "Nearby Devices"; textSize = metrics.deviceNameSp; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.textPrimary) })
        btHeadCol.addView(TextView(this).apply { text = "Primary · Local Bluetooth discovery (offline)"; textSize = metrics.captionSp; setTextColor(colors.textSecondary) })
        btHead.addView(btHeadCol, LinearLayout.LayoutParams(0, -2, 1f))
        btCard.addView(btHead)

        btCard.addView(
            AppleUiComponents.primaryButton(this, "Scan for Nearby Devices", colors, metrics, heightDp = metrics.buttonHeight) {
                toggleNearbyDiscovery()
            },
            LinearLayout.LayoutParams(-1, dp(metrics.buttonHeight)).apply { topMargin = dp(12) },
        )

        nearbyPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(10), 0, dp(4))
        }
        nearbyStatusText = TextView(this).apply {
            textSize = metrics.captionSp
            setTextColor(colors.textSecondary)
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        nearbyListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nearbyPanel!!.addView(nearbyStatusText)
        nearbyPanel!!.addView(nearbyListContainer)
        nearbyPanel!!.addView(
            AppleUiComponents.secondaryButton(this, "Stop Scanning", colors, metrics, heightDp = 36) {
                bleDiscovery.stopScanning()
                nearbyStatusText?.text = "Scanning stopped. Tap 'Scan for Nearby Devices' to search again."
            },
            LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(8) },
        )
        btCard.addView(nearbyPanel)
        content.addView(btCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // Optional Alternative Methods
        content.addView(AppleUiComponents.sectionLabel(this, "Optional Pairing Methods", colors, metrics))
        val qrCard = AppleUiComponents.groupedCard(this, colors, metrics)
        val qrHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        qrHead.addView(AppleUiComponents.iconBadge(this, R.drawable.ic_qr, colors.primary, colors.primaryTint, 38, 20))
        val qrHeadCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        qrHeadCol.addView(TextView(this).apply { text = "QR Code"; textSize = metrics.deviceNameSp; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.textPrimary) })
        qrHeadCol.addView(TextView(this).apply { text = "Quick offline setup with temporary token"; textSize = metrics.captionSp; setTextColor(colors.textSecondary) })
        qrHead.addView(qrHeadCol, LinearLayout.LayoutParams(0, -2, 1f))
        qrCard.addView(qrHead)

        val qrBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        qrBtnRow.addView(
            AppleUiComponents.secondaryButton(this, "Scan QR Code", colors, metrics, heightDp = metrics.buttonHeight) {
                startQrScan()
            },
            LinearLayout.LayoutParams(0, dp(metrics.buttonHeight), 1f).apply { rightMargin = dp(8) },
        )
        qrBtnRow.addView(
            AppleUiComponents.secondaryButton(this, "Show My QR", colors, metrics, heightDp = metrics.buttonHeight) {
                showMyQrSession()
            },
            LinearLayout.LayoutParams(0, dp(metrics.buttonHeight), 1f),
        )
        qrCard.addView(qrBtnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Expandable Show My QR view
        qrPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, dp(14), 0, dp(2))
        }
        qrImage = ImageView(this).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = roundedRect(Color.WHITE, dpF(18f), colors.divider, 1)
        }
        val qrSize = dp(if (metrics.isCompact) 208 else 244)
        qrPanel!!.addView(qrImage, LinearLayout.LayoutParams(qrSize, qrSize))

        qrCountdown = TextView(this).apply {
            textSize = metrics.captionSp + 0.5f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(0, dp(10), 0, 0)
        }
        qrPanel!!.addView(qrCountdown, LinearLayout.LayoutParams(-1, -2))

        qrCodeLabel = TextView(this).apply {
            textSize = 20f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= 21) letterSpacing = 0.16f
            setTextColor(colors.textPrimary)
            setPadding(0, dp(4), 0, dp(10))
        }
        qrPanel!!.addView(qrCodeLabel, LinearLayout.LayoutParams(-1, -2))
        qrPanel!!.addView(
            AppleUiComponents.secondaryButton(this, "Regenerate Code", colors, metrics, heightDp = 36) {
                showMyQrSession()
            },
            LinearLayout.LayoutParams(-2, dp(36)),
        )
        qrCard.addView(qrPanel)
        content.addView(qrCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        val otherCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)

        // METHOD C: Manual Pairing Code
        val codeRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_copy, colors.surfaceSecondary, colors.textPrimary,
            "Enter Pairing Code", "Type a 6-digit temporary code", colors, metrics,
        ) {
            codePanel?.visibility = if (codePanel?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        otherCard.addView(codeRow.root)

        codePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(10))
        }
        val enterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        codeInput = EditText(this).apply {
            hint = "6-digit code"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedRect(colors.surfaceSecondary, dpF(10f))
        }
        enterRow.addView(codeInput, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        enterRow.addView(
            AppleUiComponents.primaryButton(this, "Verify", colors, metrics, heightDp = 42) {
                verifyEnteredCode()
            },
            LinearLayout.LayoutParams(dp(96), dp(42)),
        )
        codeStatusLabel = TextView(this).apply {
            textSize = metrics.captionSp
            setTextColor(colors.textSecondary)
            setPadding(dp(4), dp(6), dp(4), 0)
        }
        codePanel!!.addView(enterRow)
        codePanel!!.addView(codeStatusLabel)
        otherCard.addView(codePanel)

        // METHOD D: Optional NFC Tap (gracefully handled when missing/off!)
        val hasNfc = nfcAdapter != null
        val nfcOn = nfcAdapter?.isEnabled == true
        if (hasNfc) {
            otherCard.addView(AppleUiComponents.divider(this, colors, insetStartDp = 42))
            val nfcRow = AppleUiComponents.settingsActionRow(
                this,
                R.drawable.ic_nfc,
                if (nfcOn) colors.primaryTint else colors.surfaceSecondary,
                if (nfcOn) colors.primary else colors.textTertiary,
                "Tap with NFC",
                if (nfcOn) "Optional · Exchange one-time setup token" else "NFC is turned off (QR code works anytime)",
                colors,
                metrics,
            ) {
                if (!nfcOn) {
                    toast("Turn on NFC in Settings, or use QR Code")
                    try { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) } catch (_: Exception) {}
                } else {
                    startNfcPairing()
                }
            }
            otherCard.addView(nfcRow.root)
        } else {
            otherCard.addView(AppleUiComponents.divider(this, colors, insetStartDp = 42))
            otherCard.addView(
                TextView(this).apply {
                    text = "NFC is not available on this device — use QR Code or Nearby Devices instead."
                    textSize = metrics.captionSp
                    setTextColor(colors.textSecondary)
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                },
            )
        }

        content.addView(otherCard)

        // Privacy note
        content.addView(TextView(this).apply {
            text = "Only verified ClipBridge devices are shown. Headphones, speakers, and TVs are automatically ignored. Pairing works offline."
            textSize = metrics.captionSp
            gravity = Gravity.CENTER
            setTextColor(colors.textTertiary)
            setPadding(dp(12), dp(16), dp(12), dp(8))
        })

        scroll.addView(content)
        shell.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        shell.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom, left, right) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                listOf(sb.top, maxOf(sb.bottom, ime), sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            header.setPadding(dp(metrics.screenPadH) + left, top + dp(8), dp(metrics.screenPadH) + right, dp(6))
            scroll.setPadding(left, 0, right, bottom)
            insets
        }
        setContentView(shell)
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (!colors.isDark) mask else 0, mask)
            } catch (_: Throwable) {}
        }
    }

    private fun showMyQrSession() {
        val me = DeviceIdentity.get(this)
        val btAddrHint = try {
            val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (Build.VERSION.SDK_INT < 23) adapter?.address.orEmpty() else ""
        } catch (_: Throwable) { "" }

        val session = PairingHub.manager.createSession(
            localDeviceId = me.deviceId,
            localDeviceName = me.deviceName,
            platform = me.platform,
            deviceType = "PHONE",
            btHint = btAddrHint,
        )
        activeSession = session
        qrImage?.alpha = 1f
        val bmp = QrCodec.generateBitmap(session.bootstrap.toUriString(), dp(260))
        qrImage?.setImageBitmap(bmp)
        qrCodeLabel?.text = "Code: ${session.manualCode.substring(0, 3)} ${session.manualCode.substring(3, 6)}"
        qrPanel?.visibility = View.VISIBLE

        handler.removeCallbacks(countdownTick)
        handler.post(countdownTick)

        // Start ClipBridge listener + BLE ClipBridge beacon so peer can connect seamlessly!
        try {
            ClipBridgeService.startHost(this)
            val hashBytes = CryptoEngine.sha256Hex(me.deviceId).take(8).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            bleDiscovery.startAdvertising(deviceTypeCode = 1, shortIdBytes = hashBytes)
        } catch (_: Throwable) {}
    }

    private fun startQrScan() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(this, QrScannerActivity::class.java), REQ_QR_SCAN)
        } catch (_: Throwable) {
            toast("Camera unavailable — use Enter Pairing Code instead")
        }
    }

    private fun toggleNearbyDiscovery() {
        if (nearbyPanel?.visibility == View.VISIBLE) {
            bleDiscovery.stopScanning()
            nearbyPanel?.visibility = View.GONE
            return
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val needed = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) {
                requestPermissions(needed.toTypedArray(), REQ_DISCOVERY_PERMS)
                return
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_DISCOVERY_PERMS)
                return
            }
        }
        nearbyPanel?.visibility = View.VISIBLE
        if (!bleDiscovery.isBluetoothReady()) {
            nearbyStatusText?.text = "Bluetooth is turned off. Turn it on to discover nearby ClipBridge devices."
            return
        }
        // Make THIS device discoverable (RFCOMM host + BLE beacon) while user searches!
        try {
            ClipBridgeService.startHost(this)
            val meId = DeviceIdentity.get(this).deviceId
            val hashBytes = CryptoEngine.sha256Hex(meId).take(8).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            bleDiscovery.startAdvertising(deviceTypeCode = 1, shortIdBytes = hashBytes)
        } catch (_: Throwable) {}

        // Immediately show paired compatible phones/computers by their REAL Bluetooth name (NO headphones/TVs/MACs!)
        val immediate = bleDiscovery.mergedList()
        renderNearbyList(immediate)
        if (immediate.isEmpty()) {
            nearbyStatusText?.text = "Searching for nearby ClipBridge devices…"
        }
        val started = bleDiscovery.startScanning { devices ->
            runOnUiThread { renderNearbyList(devices) }
        }
        if (!started && immediate.isEmpty()) {
            nearbyStatusText?.text = "No nearby devices found yet — pair phones in Bluetooth Settings or use QR Code."
        }
    }

    private fun renderNearbyList(devices: List<NearbyClipBridgeDevice>) {
        val list = nearbyListContainer ?: return
        list.removeAllViews()
        if (devices.isEmpty()) {
            nearbyStatusText?.text = "Searching for nearby ClipBridge devices…\nIf nothing appears: keep ClipBridge open on both devices, confirm Bluetooth is ON, or pair via QR Code below."
            return
        }
        nearbyStatusText?.text = "Found ${devices.size} compatible ClipBridge ${if (devices.size == 1) "device" else "devices"}"
        devices.forEachIndexed { idx, dev ->
            val row = AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_bt_connected, colors.primaryTint, colors.primary,
                dev.displayName,
                "${dev.platform} ${dev.deviceType} · ${dev.signalLabel()} signal · ${dev.connectionMethod}",
                colors, metrics,
            ) {
                promptNearbyPair(dev)
            }
            list.addView(row.root)
            if (idx < devices.lastIndex) list.addView(AppleUiComponents.divider(this, colors, insetStartDp = 42))
        }
    }

    private fun promptNearbyPair(dev: NearbyClipBridgeDevice) {
        val btAddr = dev.internalBtAddress
        val builder = AlertDialog.Builder(this)
            .setTitle("Connect to ${dev.displayName}?")
            .setMessage(
                if (!btAddr.isNullOrBlank())
                    "${dev.platform} ${dev.deviceType} • ${dev.connectionMethod}\nConnect directly over encrypted offline Bluetooth? (You can confirm Trust on the next prompt.)"
                else
                    "${dev.platform} ${dev.deviceType} • ${dev.connectionMethod}\nAsk the other device to show its QR Code or 6-digit Pairing Code to confirm.",
            )
            .setNeutralButton("Scan QR") { _, _ -> startQrScan() }
            .setNegativeButton("Cancel", null)

        if (!btAddr.isNullOrBlank()) {
            builder.setPositiveButton("Connect Now") { _, _ ->
                beginLiveLink(dev.displayName, btAddr)
                ClipBridgeService.connectTo(this, btAddr, allowRepair = true)
            }
        } else {
            builder.setPositiveButton("Enter Code") { _, _ ->
                codePanel?.visibility = View.VISIBLE
                codeInput?.requestFocus()
            }
        }
        builder.show()
    }

    private fun verifyEnteredCode() {
        val entered = codeInput?.text?.toString().orEmpty()
        when (val res = PairingHub.manager.verifyManualCode(entered)) {
            is PairingResult.Success -> {
                codeStatusLabel?.setTextColor(colors.success)
                codeStatusLabel?.text = "Code verified! Waiting for device handshake…"
                toast("Pairing code verified")
                codeInput?.setText("")
            }
            is PairingResult.Failure -> {
                val left = PairingHub.manager.remainingAttempts()
                codeStatusLabel?.setTextColor(colors.danger)
                codeStatusLabel?.text = if (res.retryAfterMs > 0L) res.message else "${res.message} ($left attempts left)"
            }
        }
    }

    private fun startNfcPairing() {
        if (activeSession == null || activeSession!!.bootstrap.isExpired()) {
            showMyQrSession()
        }
        PairingHub.nfcPairingModeActive = true
        try {
            nfcAdapter?.enableReaderMode(this, this, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B, null)
            toast("Hold the backs of both phones together to pair")
        } catch (_: Throwable) {
            toast("Could not start NFC — use QR Code instead")
        }
    }

    override fun onTagDiscovered(tag: Tag?) {
        if (tag == null) return
        val ndef = Ndef.get(tag) ?: return
        try {
            ndef.connect()
            val msg = ndef.ndefMessage ?: ndef.cachedNdefMessage
            ndef.close()
            val uri = msg?.records?.firstOrNull()?.toUri()?.toString() ?: return
            if (uri.startsWith("cb://p?", ignoreCase = true) || uri.startsWith("clipbridge://pair?", ignoreCase = true)) {
                runOnUiThread { handleScannedBootstrap(uri, "NFC") }
            }
        } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_QR_SCAN) {
            val content = if (resultCode == RESULT_OK) data?.getStringExtra(QrScannerActivity.EXTRA_SCAN_RESULT) else null
            if (!content.isNullOrBlank()) {
                handleScannedBootstrap(content, "QR Code")
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun handleScannedBootstrap(rawUri: String, method: String) {
        val me = DeviceIdentity.get(this)
        when (val res = PairingHub.manager.validateIncomingBootstrap(rawUri, me.deviceId)) {
            is PairingResult.Failure -> {
                AlertDialog.Builder(this)
                    .setTitle("Could not pair")
                    .setMessage(res.message)
                    .setPositiveButton("OK", null)
                    .show()
            }
            is PairingResult.Success -> {
                val boot = res.value
                val peerPub = CryptoEngine.decodePublicKey(boot.ephemeralPublicKey)
                val myEph = CryptoEngine.generateIdentityKeyPair()
                val secret = PairingHub.manager.computeSharedSecret(myEph, peerPub)
                val sas = PairingHub.manager.deriveVerificationSas(me.deviceId, boot.deviceId, secret, boot.nonce)
                confirmMutualVerification(boot, sas, method)
            }
        }
    }

    private fun confirmMutualVerification(boot: PairingBootstrap, sas: String, method: String) {
        AlertDialog.Builder(this)
            .setTitle("Confirm ${boot.deviceName}")
            .setMessage("Paired via $method.\nVerify this code matches on both devices:\n\n        $sas")
            .setPositiveButton("Codes Match — Trust") { _, _ ->
                val fp = runCatching {
                    CryptoEngine.publicKeyFingerprint(CryptoEngine.decodePublicKey(boot.ephemeralPublicKey).encoded)
                }.getOrDefault("VERIFIED")
                DeviceRegistry.trustDevice(
                    this,
                    DeviceRecord(
                        deviceId = boot.deviceId,
                        deviceName = boot.deviceName,
                        platform = boot.platform,
                        publicKey = boot.ephemeralPublicKey,
                        fingerprint = fp,
                        btAddress = boot.btHint.takeIf { it.isNotBlank() },
                        trustedStatus = TrustStatus.TRUSTED,
                        autoSyncEnabled = true,
                        lastSeen = System.currentTimeMillis(),
                        supportedTransports = listOf("BLUETOOTH_CLASSIC", "NFC_HCE"),
                        capabilities = boot.deviceType,
                    ),
                )
                beginLiveLink(boot.deviceName, boot.btHint.takeIf { it.isNotBlank() })
                ClipBridgeService.connectToPeerByIdentity(this, boot.deviceId, boot.deviceName, boot.btHint)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun beginLiveLink(name: String, btAddr: String?) {
        awaitingPeerName = name
        awaitingPeerAddr = btAddr
        approvedDialogShownFor = null
        autoFinishScheduled = false
        nearbyPanel?.visibility = View.GONE
        linkingBanner?.visibility = View.VISIBLE
        linkingTitle?.text = "Connecting to $name…"
        linkingTitle?.setTextColor(colors.textPrimary)
        linkingDetail?.text = "Keep ClipBridge open on both phones while linking."
        linkingActions?.removeAllViews()
        linkingActions?.visibility = View.GONE
        ClipBridgeService.setUiListener(linkUiListener)
        handler.postDelayed({ updateLinkingStatus() }, 350L)
    }

    private fun updateLinkingStatus() {
        val banner = linkingBanner ?: return
        val peers = ClipBridgeService.connectedPeers.values.toList()
        val pending = DeviceRegistry.getPendingDevices(this)

        // If a connected peer is PENDING approval, show Trust / Reject right here!
        val needApproval = pending.firstOrNull { p ->
            peers.any { it.deviceId == p.deviceId || it.deviceName.equals(p.deviceName, ignoreCase = true) }
        } ?: pending.firstOrNull { awaitingPeerName != null && it.deviceName.contains(awaitingPeerName!!, ignoreCase = true) }

        if (needApproval != null) {
            banner.visibility = View.VISIBLE
            linkingTitle?.text = "Approve ${needApproval.deviceName}?"
            linkingTitle?.setTextColor(colors.warning)
            linkingDetail?.text = "Security ID: ${needApproval.fingerprint}\nTap Trust to finish encrypted connection."
            linkingActions?.removeAllViews()
            linkingActions?.addView(
                AppleUiComponents.primaryButton(this, "Trust & Connect", colors, metrics, heightDp = 38) {
                    DeviceRegistry.trustDevice(this, needApproval)
                    ClipBridgeService.markPeerTrusted(this, needApproval.deviceId)
                    toast("Connected to ${needApproval.deviceName}!")
                    updateLinkingStatus()
                },
                LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(8) },
            )
            linkingActions?.addView(
                AppleUiComponents.secondaryButton(this, "Reject", colors, metrics, heightDp = 38, tintColor = colors.danger, bgColor = colors.dangerTint) {
                    DeviceRegistry.revokeDevice(this, needApproval.deviceId)
                    banner.visibility = View.GONE
                },
                LinearLayout.LayoutParams(0, dp(38), 1f),
            )
            linkingActions?.visibility = View.VISIBLE
            return
        }

        // If we are actively waiting on a device and it's connected & TRUSTED!
        val activeTrusted = peers.firstOrNull { it.trustStatus == TrustStatus.TRUSTED }
        if (activeTrusted != null && awaitingPeerName != null) {
            banner.visibility = View.VISIBLE
            linkingTitle?.text = "Connected to ${activeTrusted.deviceName}"
            linkingTitle?.setTextColor(colors.success)
            linkingDetail?.text = if (activeTrusted.encrypted) "Encrypted offline link is active." else "Offline link is active."
            linkingActions?.removeAllViews()
            linkingActions?.addView(
                AppleUiComponents.primaryButton(this, "Done", colors, metrics, fillColor = colors.success, heightDp = 38) { finish() },
                LinearLayout.LayoutParams(-1, dp(38)),
            )
            linkingActions?.visibility = View.VISIBLE
            if (!autoFinishScheduled) {
                autoFinishScheduled = true
                handler.postDelayed({ if (!isFinishing) finish() }, 1200L)
            }
            return
        }

        // Still connecting or retrying — display honest live status + Retry button!
        val target = awaitingPeerName ?: return
        banner.visibility = View.VISIBLE
        linkingTitle?.text = "Connecting to $target…"
        linkingTitle?.setTextColor(colors.textPrimary)
        linkingDetail?.text = ClipBridgeService.statusText
        val retryAddr = awaitingPeerAddr
        if (!retryAddr.isNullOrBlank()) {
            linkingActions?.removeAllViews()
            linkingActions?.addView(
                AppleUiComponents.secondaryButton(this, "Retry", colors, metrics, heightDp = 36) {
                    ClipBridgeService.connectTo(this, retryAddr, allowRepair = true)
                },
                LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(8) },
            )
            linkingActions?.addView(
                AppleUiComponents.secondaryButton(this, "Go Back", colors, metrics, heightDp = 36) { finish() },
                LinearLayout.LayoutParams(0, dp(36), 1f),
            )
            linkingActions?.visibility = View.VISIBLE
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_CAMERA -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    startQrScan()
                } else {
                    toast("Camera permission denied — use Enter Pairing Code or Show My QR")
                }
            }
            REQ_DISCOVERY_PERMS -> {
                if (bleDiscovery.hasScanPermission()) {
                    toggleNearbyDiscovery()
                } else {
                    toast("Nearby permission denied — use QR Code pairing instead")
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
