package com.clipbridge.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.DeviceAvatar
import com.clipbridge.app.core.DeviceIdentity
import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.DeviceRecord
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.IncomingClipboardPolicy
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.core.SmartClassifier
import com.clipbridge.app.core.TrustStatus
import com.clipbridge.app.ui.AddDeviceActivity
import com.clipbridge.app.ui.AppColors
import com.clipbridge.app.ui.AppleUiComponents
import com.clipbridge.app.ui.CallBridgeDialerActivity
import com.clipbridge.app.ui.ClipBridgeUiState
import com.clipbridge.app.ui.ClipBridgeViewModel
import com.clipbridge.app.ui.ConnectionPhase
import com.clipbridge.app.ui.HistoryFilter
import com.clipbridge.app.ui.LayoutMetrics
import com.clipbridge.app.ui.MainTab
import com.clipbridge.app.ui.NfcTapActivity
import com.clipbridge.app.ui.TransferItemUi
import com.clipbridge.app.ui.TrustedDevicesActivity
import com.clipbridge.app.ui.attachSoftPress
import com.clipbridge.app.ui.dp
import com.clipbridge.app.ui.dpF
import com.clipbridge.app.ui.ovalDrawable
import com.clipbridge.app.ui.roundedRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * ClipBridge redesigned primary Activity:
 *   - 3-destination Bottom Navigation: Connect | History | Settings
 *   - Minimal, offline-first design system (dark #090E1B / light #F5F7FB)
 *   - Dedicated ACK-verified Send workflow sheet
 *   - Calm Receive mode status card with honest Android clipboard notice
 *   - Compact device cards (no oversized orbs or decorative clutter)
 *   - Preserves 100% of Bluetooth, NFC, QR, Security, and Remote SIM Calling features
 */
class MainActivity : Activity() {

    companion object {
        private const val REQUEST_PERMS = 501
    }

    private lateinit var viewModel: ClipBridgeViewModel
    private var uiScope: CoroutineScope? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bluetooth: BluetoothAdapter? = null
    private lateinit var clipboard: ClipboardManager
    private var nfcAdapter: NfcAdapter? = null

    private lateinit var colors: AppColors
    private lateinit var metrics: LayoutMetrics
    private val isReceiveMode: Boolean
        get() = ClipBridgePrefs.isReceiveMode(this)

    private var revealSensitivePreview = false
    private var activeSendDialog: AlertDialog? = null
    private var awaitingSendEventId: String? = null
    private var sendTimeoutRunnable: Runnable? = null

    // Layers
    private lateinit var connectView: LinearLayout
    private lateinit var historyView: LinearLayout
    private lateinit var settingsView: LinearLayout
    private lateinit var navButtons: Map<MainTab, LinearLayout>

    // Connect widgets
    private lateinit var headerStatusPillWrap: LinearLayout
    private lateinit var pendingBannerWrap: LinearLayout
    private lateinit var sendSegBtn: TextView
    private lateinit var recvSegBtn: TextView
    private lateinit var devicesContainer: LinearLayout
    private lateinit var receiveStatusContainer: LinearLayout
    private lateinit var clipTypeIcon: ImageView
    private lateinit var clipTypeLabel: TextView
    private lateinit var clipRevealBtn: TextView
    private lateinit var clipPreviewText: TextView
    private lateinit var clipSensitiveNote: TextView
    private lateinit var sendBtn: LinearLayout
    private lateinit var sendBtnLabel: TextView
    private lateinit var recentActivityContainer: LinearLayout

    // History widgets
    private lateinit var historyListContainer: LinearLayout
    private lateinit var historySubtitle: TextView
    private lateinit var historyFilterChips: Map<HistoryFilter, TextView>

    // Settings widgets
    private lateinit var settingsThemeSub: TextView
    private lateinit var settingsDeviceNameSub: TextView
    private lateinit var settingsDefaultModeSub: TextView
    private lateinit var settingsReceiveModeSwitch: Switch
    private lateinit var settingsAutoSyncSwitch: Switch
    private lateinit var settingsSensitiveSwitch: Switch
    private lateinit var settingsCallsSwitch: Switch
    private lateinit var settingsDialerSwitch: Switch
    private lateinit var settingsReconnectSwitch: Switch
    private lateinit var settingsNfcSwitch: Switch
    private lateinit var settingsRemoteDialSub: TextView
    private lateinit var incomingPolicySub: TextView
    private lateinit var retentionRowSub: TextView
    private lateinit var fingerprintRowSub: TextView
    private lateinit var nfcModeRowSub: TextView
    private lateinit var overlayRowSub: TextView
    private lateinit var permsRowSub: TextView
    private lateinit var batteryRowSub: TextView
    private lateinit var logView: TextView

    private var suppressSwitchCallback = false

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Clipy)
        super.onCreate(savedInstanceState)

        DeviceRegistry.init(this)
        viewModel = (lastNonConfigurationInstance as? ClipBridgeViewModel) ?: ClipBridgeViewModel()

        bluetooth = try { (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter } catch (_: Throwable) { null }
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        nfcAdapter = try { NfcAdapter.getDefaultAdapter(this) } catch (_: Throwable) { null }

        buildScreen()
        observeState()
        showLastCrashIfAny()
        handleIncomingNfcIntent(intent)

        if (!viewModel.hasRequiredRuntimePermissions(this)) {
            try { requestAllNeededPermissions() } catch (_: Throwable) {}
        }
    }

    override fun onRetainNonConfigurationInstance(): Any = viewModel

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        buildScreen()
        render(viewModel.uiState.value)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIncomingNfcIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        ClipBridgeService.setUiListener { refreshViewModel() }
        val clip = readClipboard()
        if (clip.isNotBlank() && RecentClipStore.items.none { it.text == clip }) {
            val cls = SmartClassifier.classify(clip)
            RecentClipStore.record(
                clip,
                if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP,
                "clipboard",
                status = "Copied",
            )
        }
        refreshViewModel()
        maybeAutoStartBridge()
    }

    private fun maybeAutoStartBridge() {
        if (ClipBridgeService.isConnected) return
        if (!ClipBridgePrefs.isAutoReconnect(this)) return
        if (bluetooth?.isEnabled != true) return
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            ClipBridgeService.startHost(this)
            val trusted = DeviceRegistry.getTrustedDevices(this)
            val target = trusted.firstOrNull { !it.btAddress.isNullOrBlank() && it.btAddress != "02:00:00:00:00:00" }
            if (target != null && !ClipBridgePrefs.isReceiveMode(this) && !ClipBridgePrefs.isRemoteDialHostEnabled(this)) {
                ClipBridgeService.connectTo(this, target.btAddress!!)
            } else if (trusted.isNotEmpty() && ClipBridgePrefs.isRemoteDialInterceptEnabled(this)) {
                val first = trusted.first()
                ClipBridgeService.connectToPeerByIdentity(this, first.deviceId, first.deviceName, first.btAddress.orEmpty())
            } else if (target == null && trusted.isNotEmpty() && !ClipBridgePrefs.isRemoteDialHostEnabled(this)) {
                val first = trusted.first()
                ClipBridgeService.connectToPeerByIdentity(this, first.deviceId, first.deviceName, first.btAddress.orEmpty())
            }
        } catch (_: Throwable) {}
    }

    override fun onPause() {
        ClipBridgeService.setUiListener(null)
        super.onPause()
    }

    override fun onBackPressed() {
        if (viewModel.uiState.value.activeTab != MainTab.CONNECT) {
            viewModel.selectTab(MainTab.CONNECT)
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        sendTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        ClipBridgeService.setTransferAckListener(null)
        activeSendDialog?.dismiss()
        uiScope?.cancel()
        uiScope = null
        super.onDestroy()
    }

    private fun observeState() {
        uiScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        uiScope = scope
        scope.launch {
            viewModel.uiState.collectLatest { state -> render(state) }
        }
    }

    private fun refreshViewModel() {
        viewModel.refresh(this, bluetooth, nfcAdapter, readClipboard())
    }

    private fun buildScreen() {
        colors = AppColors.of(this)
        metrics = LayoutMetrics.of(this)

        if (Build.VERSION.SDK_INT < 30) {
            try {
                @Suppress("DEPRECATION") window.statusBarColor = colors.background
                @Suppress("DEPRECATION") window.navigationBarColor = colors.backgroundSecondary
            } catch (_: Throwable) {}
        }

        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        val contentHost = FrameLayout(this)
        connectView = buildConnectScreen()
        historyView = buildHistoryScreen()
        settingsView = buildSettingsScreen()
        contentHost.addView(connectView, FrameLayout.LayoutParams(-1, -1))
        contentHost.addView(historyView, FrameLayout.LayoutParams(-1, -1))
        contentHost.addView(settingsView, FrameLayout.LayoutParams(-1, -1))
        shell.addView(contentHost, LinearLayout.LayoutParams(-1, 0, 1f))

        // Hairline divider + 3-destination Bottom Navigation (Connect | History | Settings)
        val navDivider = View(this).apply { setBackgroundColor(colors.divider) }
        shell.addView(navDivider, LinearLayout.LayoutParams(-1, 1))

        val navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(colors.backgroundSecondary)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val map = mutableMapOf<MainTab, LinearLayout>()
        listOf(
            Triple(MainTab.CONNECT, R.drawable.ic_link_chain, "Connect"),
            Triple(MainTab.HISTORY, R.drawable.ic_history, "History"),
            Triple(MainTab.SETTINGS, R.drawable.ic_settings, "Settings"),
        ).forEach { (tab, iconRes, label) ->
            val btn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                minimumHeight = dp(52)
                contentDescription = label
                setPadding(dp(8), dp(6), dp(8), dp(6))
                addView(
                    LinearLayout(this@MainActivity).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(16), dp(4), dp(16), dp(4))
                        addView(
                            ImageView(this@MainActivity).apply { setImageResource(iconRes) },
                            LinearLayout.LayoutParams(dp(20), dp(20)),
                        )
                    },
                )
                addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 11.5f
                    typeface = AppleUiComponents.MEDIUM
                    gravity = Gravity.CENTER
                    setPadding(0, dp(3), 0, 0)
                })
                setOnClickListener { viewModel.selectTab(tab) }
            }
            map[tab] = btn
            navBar.addView(btn, LinearLayout.LayoutParams(0, -2, 1f))
        }
        navButtons = map
        shell.addView(navBar)

        shell.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom, left, right) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                listOf(sb.top, maxOf(sb.bottom, ime), sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            contentHost.setPadding(left, top, right, 0)
            navBar.setPadding(dp(8) + left, dp(6), dp(8) + right, bottom + dp(8))
            insets
        }

        setContentView(shell)
        applySystemBarAppearance()
    }

    private fun applySystemBarAppearance() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (!colors.isDark) mask else 0, mask)
            } catch (_: Throwable) {}
        } else if (Build.VERSION.SDK_INT >= 23) {
            try {
                @Suppress("DEPRECATION")
                var vis = window.decorView.systemUiVisibility
                @Suppress("DEPRECATION")
                vis = if (!colors.isDark) vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                if (Build.VERSION.SDK_INT >= 26) {
                    @Suppress("DEPRECATION")
                    vis = if (!colors.isDark) vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else vis and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                }
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = vis
            } catch (_: Throwable) {}
        }
    }

    // -------------------------------------------------------------------------
    // CONNECT DASHBOARD
    // -------------------------------------------------------------------------

    private fun buildConnectScreen(): LinearLayout {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(14), dp(metrics.screenPadH), dp(24))
        }

        // Header: ClipBridge + Subtitle | Status pill | Settings icon
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "ClipBridge"
            textSize = metrics.titleSp
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        titleCol.addView(TextView(this).apply {
            text = "Your devices, connected."
            textSize = 13f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        headerStatusPillWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(headerStatusPillWrap, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        header.addView(
            AppleUiComponents.compactIconCircle(
                this, R.drawable.ic_settings, colors.textPrimary, colors.surfaceSecondary, 38, "Settings",
            ) { viewModel.selectTab(MainTab.SETTINGS) },
        )
        body.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // Pending pairing approval banner (only shown when unknown device requests trust)
        pendingBannerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        body.addView(pendingBannerWrap, LinearLayout.LayoutParams(-1, -2))

        // Compact Send | Receive mode switcher
        val segWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = roundedRect(colors.surfaceSecondary, dpF(14f), colors.divider, 1)
        }
        sendSegBtn = TextView(this).apply {
            text = "Send"
            textSize = 13.5f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            minimumHeight = dp(38)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                ClipBridgePrefs.setDeviceMode(this@MainActivity, DeviceMode.SEND)
                refreshViewModel()
                toast("Send mode active")
            }
        }
        recvSegBtn = TextView(this).apply {
            text = "Receive"
            textSize = 13.5f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            minimumHeight = dp(38)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                ClipBridgePrefs.setDeviceMode(this@MainActivity, DeviceMode.RECEIVE)
                ensureBtAndNotify { ClipBridgeService.startHost(this@MainActivity) }
                refreshViewModel()
                toast("Receive mode active")
            }
        }
        segWrap.addView(sendSegBtn, LinearLayout.LayoutParams(0, -2, 1f))
        segWrap.addView(recvSegBtn, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(segWrap, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // Section: Your Devices + "+ Add Device"
        body.addView(
            AppleUiComponents.sectionHeaderRow(this, "Your Devices", "+ Add Device", colors, metrics) {
                startActivity(Intent(this, AddDeviceActivity::class.java))
            },
        )
        devicesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(devicesContainer, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // Receive mode status card (shown when Receive mode is active)
        receiveStatusContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        body.addView(receiveStatusContainer, LinearLayout.LayoutParams(-1, -2))

        // Section: Clipboard
        body.addView(
            AppleUiComponents.sectionHeaderRow(this, "Clipboard", "Use Clipboard", colors, metrics) {
                showUseClipboardMenu()
            },
        )
        val clipCard = AppleUiComponents.groupedCard(this, colors, metrics)
        val clipMetaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        clipTypeIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_copy)
            setColorFilter(colors.primary)
        }
        clipTypeLabel = TextView(this).apply {
            text = "Plain text"
            textSize = 12.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(dp(7), 0, 0, 0)
        }
        clipRevealBtn = TextView(this).apply {
            text = "Show"
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = roundedRect(colors.primaryTint, dpF(8f))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                revealSensitivePreview = !revealSensitivePreview
                render(viewModel.uiState.value)
            }
        }
        clipMetaRow.addView(clipTypeIcon, LinearLayout.LayoutParams(dp(16), dp(16)))
        clipMetaRow.addView(clipTypeLabel, LinearLayout.LayoutParams(0, -2, 1f))
        clipMetaRow.addView(clipRevealBtn)
        clipCard.addView(clipMetaRow)

        val previewWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(colors.surfaceSecondary, dpF(12f))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            attachSoftPress()
            setOnClickListener { showEditClipDialog() }
        }
        clipPreviewText = TextView(this).apply {
            text = "Nothing in clipboard yet"
            textSize = 15.5f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dpF(2f), 1f)
            setTextColor(colors.textPrimary)
        }
        clipSensitiveNote = TextView(this).apply {
            text = "Sensitive content detected — auto-send is paused for privacy."
            textSize = 11.5f
            setTextColor(colors.warning)
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        previewWrap.addView(clipPreviewText)
        previewWrap.addView(clipSensitiveNote)
        clipCard.addView(previewWrap, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val clipActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val copyBtn = AppleUiComponents.secondaryButton(
            this, "Copy", colors, metrics, iconRes = R.drawable.ic_copy, heightDp = 44,
        ) {
            val t = viewModel.uiState.value.clipboardText
            if (t.isBlank()) toast("Nothing to copy") else { copyText(t); toast("Copied") }
        }
        sendBtnLabel = TextView(this).apply {
            text = "Send to device"
            textSize = 14f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.onPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        sendBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedRect(colors.primary, dpF(14f))
            isClickable = true
            isFocusable = true
            contentDescription = "Send to device"
            setPadding(dp(14), 0, dp(14), 0)
            attachSoftPress()
            addView(
                ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_send)
                    setColorFilter(colors.onPrimary)
                },
                LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(7) },
            )
            addView(sendBtnLabel)
            setOnClickListener { onSendClicked() }
        }
        val moreBtn = AppleUiComponents.compactIconCircle(
            this, R.drawable.ic_more_horiz, colors.textPrimary, colors.surfaceSecondary, 44, "More clipboard options",
        ) { showClipboardMoreMenu() }
        clipActions.addView(copyBtn, LinearLayout.LayoutParams(0, dp(44), 0.36f).apply { rightMargin = dp(8) })
        clipActions.addView(sendBtn, LinearLayout.LayoutParams(0, dp(44), 0.64f).apply { rightMargin = dp(8) })
        clipActions.addView(moreBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        clipCard.addView(clipActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        body.addView(clipCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // Section: Recent Activity (last 3 transfers + View All)
        body.addView(
            AppleUiComponents.sectionHeaderRow(this, "Recent Activity", "View All", colors, metrics) {
                viewModel.selectTab(MainTab.HISTORY)
            },
        )
        recentActivityContainer = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)
        body.addView(recentActivityContainer, LinearLayout.LayoutParams(-1, -2))

        scroll.addView(body)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return outer
    }

    // -------------------------------------------------------------------------
    // HISTORY SCREEN
    // -------------------------------------------------------------------------

    private fun buildHistoryScreen(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(14), dp(metrics.screenPadH), dp(24))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "History"
            textSize = metrics.titleSp
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        historySubtitle = TextView(this).apply {
            text = "Stored locally"
            textSize = 12.5f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(historySubtitle)
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "Clear"
            textSize = 13.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.danger)
            setPadding(dp(12), dp(8), dp(4), dp(8))
            isClickable = true
            isFocusable = true
            attachSoftPress()
            setOnClickListener { confirmClearHistory() }
        })
        content.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        val searchBox = EditText(this).apply {
            hint = "Search transfers…"
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 14f
            maxLines = 1
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = roundedRect(colors.surface, dpF(14f), colors.divider, 1)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    viewModel.setHistoryQuery(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        content.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val filterScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipMap = mutableMapOf<HistoryFilter, TextView>()
        for (filter in HistoryFilter.values()) {
            val tv = TextView(this).apply {
                text = filter.label
                textSize = 12.5f
                typeface = AppleUiComponents.MEDIUM
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isClickable = true
                isFocusable = true
                attachSoftPress()
                setOnClickListener { viewModel.setHistoryFilter(filter) }
            }
            chipMap[filter] = tv
            chipRow.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        }
        historyFilterChips = chipMap
        filterScroll.addView(chipRow)
        content.addView(filterScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        historyListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(historyListContainer, LinearLayout.LayoutParams(-1, -2))

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return root
    }

    // -------------------------------------------------------------------------
    // SETTINGS SCREEN
    // -------------------------------------------------------------------------

    private fun buildSettingsScreen(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(14), dp(metrics.screenPadH), dp(28))
        }

        content.addView(TextView(this).apply {
            text = "Settings"
            textSize = metrics.titleSp
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(0, 0, 0, dp(16))
        })

        // General
        content.addView(AppleUiComponents.sectionLabel(this, "General", colors, metrics))
        val genCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val themeRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_settings, colors.primaryTint, colors.primary,
            "App theme", "System default", colors, metrics,
        ) { showThemePicker() }
        settingsThemeSub = themeRow.subtitleView
        val devNameRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_person, colors.surfaceSecondary, colors.textPrimary,
            "Device name", "This device", colors, metrics,
        ) { showRenameDeviceDialog() }
        settingsDeviceNameSub = devNameRow.subtitleView
        val defModeRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_sync, colors.primaryTint, colors.primary,
            "Default mode", "Send", colors, metrics,
        ) { showModePicker() }
        settingsDefaultModeSub = defModeRow.subtitleView
        val receiveToggle = AppleUiComponents.settingsToggleRow(
            this, "Receive-only mode", "Pause outgoing Bluetooth & NFC sharing",
            ClipBridgePrefs.isReceiveMode(this), colors, metrics,
        ) { checked ->
            if (!suppressSwitchCallback) {
                ClipBridgePrefs.setDeviceMode(this, if (checked) DeviceMode.RECEIVE else DeviceMode.SEND)
                if (checked) ensureBtAndNotify { ClipBridgeService.startHost(this) }
                refreshViewModel()
            }
        }
        settingsReceiveModeSwitch = receiveToggle.toggle
        listOf(themeRow.root, devNameRow.root, defModeRow.root, receiveToggle.root).forEachIndexed { i, v ->
            genCard.addView(v)
            if (i < 3) genCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(genCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // Connection
        content.addView(AppleUiComponents.sectionLabel(this, "Connection", colors, metrics))
        val connCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val rRec = AppleUiComponents.settingsToggleRow(
            this, "Auto-reconnect devices", "Restore authorized Bluetooth links automatically",
            ClipBridgePrefs.isAutoReconnect(this), colors, metrics,
        ) { if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoReconnect(this, it); refreshViewModel() } }
        settingsReconnectSwitch = rRec.toggle
        val pairedRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_bt_connected, colors.primaryTint, colors.primary,
            "Paired devices", "Manage trusted ClipBridge devices", colors, metrics,
        ) { startActivity(Intent(this, TrustedDevicesActivity::class.java)) }
        val addDevRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_radar, colors.successTint, colors.success,
            "Add a device", "Discover nearby or pair with QR code", colors, metrics,
        ) { startActivity(Intent(this, AddDeviceActivity::class.java)) }
        val remoteDialRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_phone, colors.surfaceSecondary, colors.textPrimary,
            "Phone Call Sharing", "Use your other phone's SIM for calls", colors, metrics,
        ) { showRemoteCallSettingsDialog() }
        settingsRemoteDialSub = remoteDialRow.subtitleView
        listOf(rRec.root, pairedRow.root, addDevRow.root, remoteDialRow.root).forEachIndexed { i, v ->
            connCard.addView(v)
            if (i < 3) connCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(connCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // Clipboard
        content.addView(AppleUiComponents.sectionLabel(this, "Clipboard", colors, metrics))
        val clipSetCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val rAuto = AppleUiComponents.settingsToggleRow(
            this, "Auto-sync clipboard", "Forward eligible changes to trusted devices",
            ClipBridgePrefs.isAutoSendClip(this), colors, metrics,
        ) { if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoSendClip(this, it); refreshViewModel() } }
        settingsAutoSyncSwitch = rAuto.toggle
        val policyRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_copy, colors.primaryTint, colors.primary,
            "Auto-copy received content", "Ask before applying", colors, metrics,
        ) { showIncomingPolicyPicker() }
        incomingPolicySub = policyRow.subtitleView
        val rSens = AppleUiComponents.settingsToggleRow(
            this, "Protect sensitive content", "Mask & hold OTPs, Wi-Fi passwords and bank info",
            ClipBridgePrefs.isBlockSensitiveAutoSync(this), colors, metrics,
        ) { if (!suppressSwitchCallback) { ClipBridgePrefs.setBlockSensitiveAutoSync(this, it); refreshViewModel() } }
        settingsSensitiveSwitch = rSens.toggle
        val rCalls = AppleUiComponents.settingsToggleRow(
            this, "Capture dialer numbers", "Detect numbers dialed in Android dialers",
            ClipBridgePrefs.isAutoCaptureCalls(this), colors, metrics,
        ) { if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoCaptureCalls(this, it); refreshViewModel() } }
        settingsCallsSwitch = rCalls.toggle
        val rDial = AppleUiComponents.settingsToggleRow(
            this, "Auto-open dialer on receive", "Off by default (never places calls automatically)",
            ClipBridgePrefs.isAutoOpenDialer(this), colors, metrics,
        ) { if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoOpenDialer(this, it); refreshViewModel() } }
        settingsDialerSwitch = rDial.toggle
        val rNfc = AppleUiComponents.settingsToggleRow(
            this, "NFC tap sharing", "Share staged item by tapping phone backs",
            ClipBridgePrefs.isNfcShareEnabled(this), colors, metrics,
        ) { if (!suppressSwitchCallback) { ClipBridgePrefs.setNfcShareEnabled(this, it); refreshViewModel() } }
        settingsNfcSwitch = rNfc.toggle
        val nfcModeRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_nfc, colors.surfaceSecondary, colors.textPrimary,
            "NFC payload format", "Copy text", colors, metrics,
        ) {
            val next = if (ClipBridgePrefs.getNfcPayloadMode(this) == ClipBridgePrefs.NFC_MODE_TEL)
                ClipBridgePrefs.NFC_MODE_TEXT else ClipBridgePrefs.NFC_MODE_TEL
            ClipBridgePrefs.setNfcPayloadMode(this, next)
            refreshViewModel()
        }
        nfcModeRowSub = nfcModeRow.subtitleView
        listOf(rAuto.root, policyRow.root, rSens.root, rCalls.root, rDial.root, rNfc.root, nfcModeRow.root).forEachIndexed { i, v ->
            clipSetCard.addView(v)
            if (i < 6) clipSetCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(clipSetCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // Privacy & Security
        content.addView(AppleUiComponents.sectionLabel(this, "Privacy & Security", colors, metrics))
        val privCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val fpRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_shield, colors.successTint, colors.success,
            "Pairing verification", "Local identity fingerprint", colors, metrics,
        ) {
            val me = DeviceIdentity.get(this)
            AlertDialog.Builder(this)
                .setTitle("Identity Fingerprint")
                .setMessage("Device: ${me.deviceName}\nFingerprint: ${me.fingerprint}\n\nCompare this with paired devices during verification.")
                .setPositiveButton("Close", null)
                .show()
        }
        fingerprintRowSub = fpRow.subtitleView
        val retRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_history, colors.primaryTint, colors.primary,
            "History retention", "Memory only", colors, metrics,
        ) { showRetentionPicker() }
        retentionRowSub = retRow.subtitleView
        val pRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_check_circle, colors.successTint, colors.success,
            "Permissions", "Bluetooth, Calls & Notifications", colors, metrics,
        ) { requestAllNeededPermissions() }
        permsRowSub = pRow.subtitleView
        val bRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_battery, colors.warningTint, colors.warning,
            "Battery optimization", "Keep Bluetooth connected in background", colors, metrics,
        ) { requestIgnoreBatteryOptimization() }
        batteryRowSub = bRow.subtitleView
        val oRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_bubble, colors.surfaceSecondary, colors.textPrimary,
            "Edge sidebar overlay", "Off", colors, metrics,
        ) { toggleFloatingSidebar() }
        overlayRowSub = oRow.subtitleView
        val clearHistRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_history, colors.dangerTint, colors.danger,
            "Clear transfer history", "Delete all locally saved clipboard history", colors, metrics,
        ) { confirmClearHistory() }
        val forgetAllRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_shield, colors.dangerTint, colors.danger,
            "Forget all devices", "Disconnect and revoke all paired devices", colors, metrics,
        ) { confirmForgetAllDevices() }
        listOf(fpRow.root, retRow.root, pRow.root, bRow.root, oRow.root, clearHistRow.root, forgetAllRow.root).forEachIndexed { i, v ->
            privCard.addView(v)
            if (i < 6) privCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(privCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })

        // About
        content.addView(AppleUiComponents.sectionLabel(this, "About", colors, metrics))
        val aboutCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 12)
        aboutCard.addView(TextView(this).apply {
            text = "ClipBridge v4.9.3 (build 36)"
            textSize = 14.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        aboutCard.addView(TextView(this).apply {
            text = "Offline-first · Protocol v2 (ECDH P-256 + AES-256-GCM)\nZero INTERNET permission · No cloud servers or accounts."
            textSize = 12f
            setLineSpacing(dpF(2f), 1f)
            setTextColor(colors.textSecondary)
            setPadding(0, dp(4), 0, dp(10))
        })
        aboutCard.addView(AppleUiComponents.divider(this, colors))
        aboutCard.addView(TextView(this).apply {
            text = "Diagnostics (metadata only)"
            textSize = 12.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(0, dp(10), 0, dp(6))
        })
        logView = TextView(this).apply {
            text = "Ready — clipboard contents are never logged."
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(colors.textSecondary)
        }
        aboutCard.addView(logView)
        content.addView(aboutCard)

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return root
    }

    // -------------------------------------------------------------------------
    // RENDER
    // -------------------------------------------------------------------------

    private fun render(state: ClipBridgeUiState) {
        if (!::connectView.isInitialized) return

        connectView.visibility = if (state.activeTab == MainTab.CONNECT) View.VISIBLE else View.GONE
        historyView.visibility = if (state.activeTab == MainTab.HISTORY) View.VISIBLE else View.GONE
        settingsView.visibility = if (state.activeTab == MainTab.SETTINGS) View.VISIBLE else View.GONE

        navButtons.forEach { (tab, btn) ->
            val selected = tab == state.activeTab
            val iconWrap = btn.getChildAt(0) as? LinearLayout
            val iconView = iconWrap?.getChildAt(0) as? ImageView
            val labelView = btn.getChildAt(1) as? TextView
            iconWrap?.background = if (selected) roundedRect(colors.primaryTint, dpF(99f)) else null
            iconView?.setColorFilter(if (selected) colors.primary else colors.textSecondary)
            labelView?.setTextColor(if (selected) colors.primary else colors.textSecondary)
        }

        // Header live connection status pill
        headerStatusPillWrap.removeAllViews()
        val (pillLabel, dotColor, pillBg) = when (state.connectionPhase) {
            ConnectionPhase.CONNECTED -> Triple("Connected", colors.success, colors.successTint)
            ConnectionPhase.CONNECTING -> Triple("Connecting", colors.warning, colors.warningTint)
            ConnectionPhase.HOSTING -> Triple("Searching", colors.primary, colors.primaryTint)
            ConnectionPhase.BT_OFF -> Triple("BT Off", colors.danger, colors.dangerTint)
            ConnectionPhase.DISCONNECTED -> Triple("Offline", colors.textSecondary, colors.surfaceSecondary)
        }
        headerStatusPillWrap.addView(AppleUiComponents.statusPill(this, pillLabel, dotColor, pillBg, dotColor))

        // Send | Receive mode switcher
        val recv = state.deviceMode == DeviceMode.RECEIVE
        sendSegBtn.background = if (!recv) roundedRect(colors.surface, dpF(10f), colors.divider, 1) else null
        sendSegBtn.setTextColor(if (!recv) colors.textPrimary else colors.textSecondary)
        recvSegBtn.background = if (recv) roundedRect(colors.surface, dpF(10f), colors.divider, 1) else null
        recvSegBtn.setTextColor(if (recv) colors.textPrimary else colors.textSecondary)

        // Pending approvals
        renderPendingApprovals(state)

        // Your Devices section
        renderDevices(state)

        // Receive status card (when Receive mode active)
        renderReceiveStatus(state)

        // Clipboard card
        renderClipboardCard(state)

        // Recent Activity (last 3 transfers)
        renderRecentActivity(state)

        // History screen
        historyFilterChips.forEach { (f, tv) ->
            val sel = f == state.historyFilter
            tv.setTextColor(if (sel) colors.onPrimary else colors.textSecondary)
            tv.background = roundedRect(if (sel) colors.primary else colors.surfaceSecondary, dpF(99f))
        }
        historySubtitle.text = "${state.historyRetention.label} · ${state.filteredHistory.size} items"
        renderHistoryList(state.filteredHistory)

        // Settings sync
        suppressSwitchCallback = true
        settingsReceiveModeSwitch.isChecked = state.deviceMode == DeviceMode.RECEIVE
        settingsAutoSyncSwitch.isChecked = state.autoSyncClipboard
        settingsSensitiveSwitch.isChecked = state.blockSensitiveAutoSync
        settingsCallsSwitch.isChecked = state.autoCaptureCalls
        settingsDialerSwitch.isChecked = state.autoOpenDialer
        settingsReconnectSwitch.isChecked = state.autoReconnect
        settingsNfcSwitch.isChecked = state.nfcShareEnabled
        suppressSwitchCallback = false

        settingsThemeSub.text = when (state.themeMode) {
            ThemeMode.SYSTEM -> "System default"
            ThemeMode.LIGHT -> "Light"
            ThemeMode.DARK -> "Dark"
        }
        settingsDeviceNameSub.text = state.localDeviceName
        settingsDefaultModeSub.text = if (recv) "Receive" else "Send"
        val callHostOn = ClipBridgePrefs.isRemoteDialHostEnabled(this)
        val callIntOn = ClipBridgePrefs.isRemoteDialInterceptEnabled(this)
        settingsRemoteDialSub.text = when {
            callHostOn && callIntOn -> "Both directions active"
            callHostOn -> "Making calls from this phone's SIM"
            callIntOn -> "Calling via ${currentCallTargetName()}"
            else -> "Use your other phone's SIM for calls"
        }
        incomingPolicySub.text = when (state.incomingPolicy) {
            IncomingClipboardPolicy.AUTO_APPLY -> "Apply automatically"
            IncomingClipboardPolicy.HISTORY_ONLY -> "Save to history only"
            IncomingClipboardPolicy.ASK_BEFORE_APPLY -> "Ask before applying"
        }
        retentionRowSub.text = state.historyRetention.label
        fingerprintRowSub.text = "ID: ${state.localFingerprint.ifBlank { "—" }}"
        nfcModeRowSub.text = if (state.nfcTelMode) "tel: Dial + ClipBridge MIME" else "Copy text + ClipBridge MIME"
        overlayRowSub.text = when {
            !state.canDrawOverlay -> "Permission required"
            state.overlayRunning -> "Active"
            else -> "Off"
        }
        permsRowSub.text = if (state.hasRuntimePerms) "All required permissions granted" else "Tap to grant permissions"
        batteryRowSub.text = if (state.ignoringBattery) "Unrestricted" else "Tap to disable optimization"
        if (state.logLines.isNotEmpty()) logView.text = state.logLines.joinToString("\n")
    }

    private fun renderPendingApprovals(state: ClipBridgeUiState) {
        pendingBannerWrap.removeAllViews()
        if (state.pendingApprovals.isEmpty()) {
            pendingBannerWrap.visibility = View.GONE
            return
        }
        pendingBannerWrap.visibility = View.VISIBLE
        state.pendingApprovals.forEach { req ->
            val card = AppleUiComponents.groupedCard(this, colors, metrics)
            card.addView(TextView(this).apply {
                text = "Approve ${req.deviceName}?"
                textSize = 15.5f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.warning)
            })
            card.addView(TextView(this).apply {
                text = "Verification ID: ${req.fingerprint}"
                textSize = 12f
                setTextColor(colors.textSecondary)
                setPadding(0, dp(3), 0, dp(10))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(
                AppleUiComponents.primaryButton(this, "Trust", colors, metrics, heightDp = 40) {
                    DeviceRegistry.trustDevice(this, req)
                    ClipBridgeService.markPeerTrusted(this, req.deviceId)
                    toast("Approved ${req.deviceName}")
                    refreshViewModel()
                },
                LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) },
            )
            row.addView(
                AppleUiComponents.secondaryButton(
                    this, "Reject", colors, metrics, heightDp = 40, tintColor = colors.danger, bgColor = colors.dangerTint,
                ) {
                    DeviceRegistry.revokeDevice(this, req.deviceId)
                    refreshViewModel()
                },
                LinearLayout.LayoutParams(0, dp(40), 1f),
            )
            card.addView(row)
            pendingBannerWrap.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        }
    }

    private fun renderDevices(state: ClipBridgeUiState) {
        devicesContainer.removeAllViews()

        // 1. This device card
        val meCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 12)
        val meRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        meRow.addView(AppleUiComponents.iconBadge(this, R.drawable.ic_phone, colors.primary, colors.primaryTint, 40, 20))
        val meCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        meCol.addView(TextView(this).apply {
            text = state.localDeviceName.ifBlank { "This device" }
            textSize = 15.5f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textPrimary)
        })
        meCol.addView(TextView(this).apply {
            text = "This device · ${if (state.deviceMode == DeviceMode.RECEIVE) "Receive mode" else "Send mode"}"
            textSize = 12.5f
            setTextColor(colors.textSecondary)
        })
        meRow.addView(meCol, LinearLayout.LayoutParams(0, -2, 1f))
        meRow.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_more_horiz, colors.textSecondary, colors.surfaceSecondary, 34, "Edit device name") {
                showRenameDeviceDialog()
            },
        )
        meCard.addView(meRow)
        devicesContainer.addView(meCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        // 2. Trusted / Connected peer cards
        val trusted = state.trustedDevices
        val peers = state.connectedPeers
        if (trusted.isEmpty() && peers.isEmpty()) {
            val emptyCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 16)
            emptyCard.addView(
                AppleUiComponents.emptyState(
                    this,
                    "No paired devices",
                    "Add an Android device to share your clipboard offline.",
                    colors,
                    metrics,
                    actionLabel = "+ Add Device",
                ) { startActivity(Intent(this, AddDeviceActivity::class.java)) },
            )
            devicesContainer.addView(emptyCard)
            return
        }

        val displayedIds = HashSet<String>()
        trusted.forEach { dev ->
            displayedIds.add(dev.deviceId)
            val peerInfo = peers.firstOrNull {
                it.deviceId == dev.deviceId || (dev.btAddress != null && it.btAddress == dev.btAddress)
            }
            val online = peerInfo != null
            val pendingTrust = peerInfo?.trustStatus == TrustStatus.PENDING
            val connecting = !online && state.connectionPhase == ConnectionPhase.CONNECTING
            val searching = !online && !connecting && state.connectionPhase == ConnectionPhase.HOSTING
            val statusLabel = when {
                pendingTrust -> "Approval needed"
                online -> "Connected"
                connecting -> "Connecting"
                searching -> "Searching"
                state.connectionPhase == ConnectionPhase.BT_OFF -> "Offline"
                else -> "Offline"
            }
            val statusColor = when {
                pendingTrust -> colors.warning
                online -> colors.success
                connecting -> colors.warning
                searching -> colors.primary
                else -> colors.textSecondary
            }
            val statusBg = when {
                pendingTrust -> colors.warningTint
                online -> colors.successTint
                connecting -> colors.warningTint
                searching -> colors.primaryTint
                else -> colors.surfaceSecondary
            }
            val lastSeen = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(dev.lastSeen))
            val subText = if (online) {
                if (peerInfo!!.encrypted) "Encrypted · Local" else "Connected"
            } else {
                "Paired · Last seen $lastSeen"
            }

            val card = buildDeviceCard(
                name = dev.deviceName,
                subtitle = subText,
                statusLabel = statusLabel,
                statusColor = statusColor,
                statusBg = statusBg,
                isConnected = online,
                onAction = {
                    if (online) {
                        ClipBridgeService.disconnectPeer(this, dev.deviceId)
                        toast("Disconnecting ${dev.deviceName}…")
                    } else {
                        ensureBtAndNotify {
                            ClipBridgeService.connectToPeerByIdentity(this, dev.deviceId, dev.deviceName, dev.btAddress.orEmpty())
                            toast("Connecting to ${dev.deviceName}…")
                        }
                    }
                    mainHandler.postDelayed({ refreshViewModel() }, 400L)
                },
                onMore = { showDeviceOptionsMenu(dev, online, lastSeen) },
            )
            devicesContainer.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }

        // Also show any connected peer not yet in trusted list
        peers.filter { it.deviceId !in displayedIds }.forEach { p ->
            val card = buildDeviceCard(
                name = p.deviceName,
                subtitle = if (p.trustStatus == TrustStatus.PENDING) "Tap Trust above to approve" else "Connected",
                statusLabel = if (p.trustStatus == TrustStatus.PENDING) "Pending" else "Connected",
                statusColor = if (p.trustStatus == TrustStatus.PENDING) colors.warning else colors.success,
                statusBg = if (p.trustStatus == TrustStatus.PENDING) colors.warningTint else colors.successTint,
                isConnected = true,
                onAction = { ClipBridgeService.disconnectPeer(this, p.deviceId) },
                onMore = { startActivity(Intent(this, TrustedDevicesActivity::class.java)) },
            )
            devicesContainer.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }

    private fun buildDeviceCard(
        name: String,
        subtitle: String,
        statusLabel: String,
        statusColor: Int,
        statusBg: Int,
        isConnected: Boolean,
        onAction: () -> Unit,
        onMore: () -> Unit,
    ): LinearLayout {
        val card = AppleUiComponents.groupedCard(this, colors, metrics, padV = 12)
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            AppleUiComponents.iconBadge(
                this,
                if (isConnected) R.drawable.ic_bt_connected else R.drawable.ic_phone,
                statusColor,
                statusBg,
                40,
                20,
            ),
        )
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        col.addView(TextView(this).apply {
            text = name
            textSize = 15.5f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textPrimary)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textSecondary)
            setPadding(0, dp(1), 0, 0)
        })
        topRow.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        topRow.addView(AppleUiComponents.statusPill(this, statusLabel, statusColor, statusBg, statusColor))
        card.addView(topRow)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actionRow.addView(
            AppleUiComponents.secondaryButton(
                this,
                if (isConnected) "Disconnect" else "Connect",
                colors,
                metrics,
                heightDp = 36,
                tintColor = if (isConnected) colors.textPrimary else colors.primary,
                bgColor = if (isConnected) colors.surfaceSecondary else colors.primaryTint,
                onClick = onAction,
            ),
            LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(8) },
        )
        if (isConnected) {
            actionRow.addView(
                AppleUiComponents.secondaryButton(
                    this,
                    "Calls",
                    colors,
                    metrics,
                    iconRes = R.drawable.ic_phone,
                    heightDp = 36,
                    tintColor = colors.primary,
                    bgColor = colors.primaryTint,
                ) { showRemoteCallSettingsDialog() },
                LinearLayout.LayoutParams(-2, dp(36)).apply { rightMargin = dp(8) },
            )
        }
        actionRow.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_more_horiz, colors.textSecondary, colors.surfaceSecondary, 36, "Device options", onMore),
        )
        card.addView(actionRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        return card
    }

    private fun renderReceiveStatus(state: ClipBridgeUiState) {
        receiveStatusContainer.removeAllViews()
        if (state.deviceMode != DeviceMode.RECEIVE) {
            receiveStatusContainer.visibility = View.GONE
            return
        }
        receiveStatusContainer.visibility = View.VISIBLE
        val connected = state.connectionPhase == ConnectionPhase.CONNECTED
        val card = AppleUiComponents.groupedCard(this, colors, metrics)
        val headline = when {
            state.connectionPhase == ConnectionPhase.BT_OFF -> "Bluetooth is off."
            connected -> "Receiving is active."
            state.trustedDevices.isEmpty() -> "No connected devices."
            else -> "Ready to receive."
        }
        val detail = when {
            state.connectionPhase == ConnectionPhase.BT_OFF ->
                "Turn on Bluetooth to accept incoming transfers from paired devices."
            connected ->
                "Incoming items from ${state.peerName ?: "connected devices"} are handled per your policy. Outgoing sharing is paused."
            state.trustedDevices.isEmpty() ->
                "Pair a device first to start receiving clipboard transfers."
            else ->
                "Waiting for a paired device to connect. Note: Android restricts silent background clipboard reading; incoming transfers work over the active Bluetooth link."
        }
        card.addView(TextView(this).apply {
            text = headline
            textSize = 15.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(if (connected) colors.success else colors.textPrimary)
        })
        card.addView(TextView(this).apply {
            text = detail
            textSize = 12.5f
            setLineSpacing(dpF(2f), 1f)
            setTextColor(colors.textSecondary)
            setPadding(0, dp(4), 0, dp(10))
        })
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (!connected) {
            btnRow.addView(
                AppleUiComponents.primaryButton(this, "Connect Device", colors, metrics, heightDp = 40) {
                    startActivity(Intent(this, AddDeviceActivity::class.java))
                },
                LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) },
            )
        }
        btnRow.addView(
            AppleUiComponents.secondaryButton(this, "View History", colors, metrics, heightDp = 40) {
                viewModel.selectTab(MainTab.HISTORY)
            },
            LinearLayout.LayoutParams(0, dp(40), 1f),
        )
        card.addView(btnRow)
        receiveStatusContainer.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })
    }

    private fun renderClipboardCard(state: ClipBridgeUiState) {
        val text = state.clipboardDisplay
        val isSensitive = state.clipboardSensitivity != Sensitivity.NORMAL
        if (text.isBlank()) {
            clipTypeIcon.setImageResource(R.drawable.ic_copy)
            clipTypeIcon.setColorFilter(colors.textTertiary)
            clipTypeLabel.text = "Clipboard empty"
            clipPreviewText.text = "Copy text or tap here to type something to share."
            clipPreviewText.setTextColor(colors.textTertiary)
            clipRevealBtn.visibility = View.GONE
            clipSensitiveNote.visibility = View.GONE
        } else {
            val (iconRes, label) = contentTypeMeta(state.clipboardContentType)
            clipTypeIcon.setImageResource(iconRes)
            clipTypeIcon.setColorFilter(if (isSensitive) colors.warning else colors.primary)
            clipTypeLabel.text = label
            clipTypeLabel.setTextColor(if (isSensitive) colors.warning else colors.textSecondary)
            clipPreviewText.text = if (isSensitive && !revealSensitivePreview) {
                SmartClassifier.maskIfSensitive(text, state.clipboardSensitivity, true)
            } else {
                text
            }
            clipPreviewText.setTextColor(colors.textPrimary)
            clipRevealBtn.visibility = if (isSensitive) View.VISIBLE else View.GONE
            clipRevealBtn.text = if (revealSensitivePreview) "Hide" else "Show"
            clipSensitiveNote.visibility = if (isSensitive) View.VISIBLE else View.GONE
        }

        if (state.deviceMode == DeviceMode.RECEIVE) {
            sendBtn.background = roundedRect(colors.surfaceSecondary, dpF(14f))
            sendBtnLabel.text = "Switch to Send"
            sendBtnLabel.setTextColor(colors.primary)
            (sendBtn.getChildAt(0) as? ImageView)?.setColorFilter(colors.primary)
        } else {
            sendBtn.background = roundedRect(colors.primary, dpF(14f))
            sendBtnLabel.text = "Send to device"
            sendBtnLabel.setTextColor(colors.onPrimary)
            (sendBtn.getChildAt(0) as? ImageView)?.setColorFilter(colors.onPrimary)
        }
    }

    private fun renderRecentActivity(state: ClipBridgeUiState) {
        recentActivityContainer.removeAllViews()
        val top3 = state.recentTransfers.take(3)
        if (top3.isEmpty()) {
            recentActivityContainer.addView(
                AppleUiComponents.emptyState(
                    this,
                    "No recent transfers",
                    "Sent and received clipboard items will appear here.",
                    colors,
                    metrics,
                ),
            )
            return
        }
        top3.forEachIndexed { idx, ui ->
            recentActivityContainer.addView(buildTransferRow(ui))
            if (idx < top3.lastIndex) recentActivityContainer.addView(AppleUiComponents.divider(this, colors, 46))
        }
    }

    private fun renderHistoryList(items: List<TransferItemUi>) {
        historyListContainer.removeAllViews()
        if (items.isEmpty()) {
            val emptyCard = AppleUiComponents.groupedCard(this, colors, metrics)
            emptyCard.addView(
                AppleUiComponents.emptyState(
                    this,
                    "No matching transfers",
                    "Try a different filter or share something from the Connect tab.",
                    colors,
                    metrics,
                ),
            )
            historyListContainer.addView(emptyCard)
            return
        }

        val groupOrder = listOf("Today", "Yesterday", "Previous days")
        val grouped = items.groupBy { it.dateGroup }
        groupOrder.forEach { groupName ->
            val groupItems = grouped[groupName] ?: return@forEach
            historyListContainer.addView(
                AppleUiComponents.sectionLabel(this, groupName, colors, metrics),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) },
            )
            val card = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)
            groupItems.forEachIndexed { idx, ui ->
                card.addView(buildTransferRow(ui))
                if (idx < groupItems.lastIndex) card.addView(AppleUiComponents.divider(this, colors, 46))
            }
            historyListContainer.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        }
    }

    private fun buildTransferRow(ui: TransferItemUi): LinearLayout {
        val isSensitive = ui.sensitivity != Sensitivity.NORMAL
        val (iconRes, typeName) = contentTypeMeta(ui.contentType)
        val tint = when {
            ui.isFailed -> colors.danger
            isSensitive -> colors.warning
            ui.isIncoming -> colors.success
            else -> colors.primary
        }
        val bg = when {
            ui.isFailed -> colors.dangerTint
            isSensitive -> colors.warningTint
            ui.isIncoming -> colors.successTint
            else -> colors.primaryTint
        }
        val directionLabel = when {
            ui.isIncoming -> "Received"
            ui.isOutgoing -> "Sent"
            else -> "Local"
        }
        val preview = if (isSensitive) {
            SmartClassifier.maskIfSensitive(ui.displayText, ui.sensitivity, true)
        } else {
            ui.displayText
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(2), dp(10), dp(2), dp(10))
            isClickable = true
            isFocusable = true
            attachSoftPress()
            setOnClickListener { showTransferDetailDialog(ui, typeName) }
        }
        row.addView(AppleUiComponents.iconBadge(this, iconRes, tint, bg, 36, 18))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        col.addView(TextView(this).apply {
            text = preview
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        col.addView(TextView(this).apply {
            text = "$typeName · $directionLabel · ${ui.statusLabel} · ${ui.timeLabel}"
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textSecondary)
            setPadding(0, dp(1), 0, 0)
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_more_horiz, colors.textTertiary, Color.TRANSPARENT, 34, "Transfer options") {
                showTransferDetailDialog(ui, typeName)
            },
        )
        return row
    }

    // -------------------------------------------------------------------------
    // SEND EXPERIENCE (ACK-VERIFIED WORKFLOW)
    // -------------------------------------------------------------------------

    private fun onSendClicked() {
        if (isReceiveMode) {
            AlertDialog.Builder(this)
                .setTitle("Receive mode is active")
                .setMessage("Switch to Send mode to share clipboard content with paired devices.")
                .setPositiveButton("Switch to Send") { _, _ ->
                    ClipBridgePrefs.setDeviceMode(this, DeviceMode.SEND)
                    refreshViewModel()
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val payload = viewModel.uiState.value.clipboardText
        if (payload.isBlank()) {
            showEditClipDialog()
            return
        }
        openSendWorkflowDialog(payload)
    }

    private fun openSendWorkflowDialog(rawText: String) {
        val cls = SmartClassifier.classify(rawText)
        val clean = if (cls.contentType == ContentType.PHONE) SmartClassifier.normalizePhoneNumber(rawText) else rawText
        val type = if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
        val isSensitive = cls.sensitivity != Sensitivity.NORMAL
        val peers = ClipBridgeService.connectedPeers.values.filter { it.trustStatus == TrustStatus.TRUSTED }
        if (peers.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No connected devices")
                .setMessage("Connect a paired device before sending so delivery can be confirmed.")
                .setPositiveButton("Add / Connect") { _, _ ->
                    startActivity(Intent(this, AddDeviceActivity::class.java))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val (_, typeName) = contentTypeMeta(cls.contentType)
        val preview = if (isSensitive) SmartClassifier.maskIfSensitive(clean, cls.sensitivity, true) else clean
        val options = if (peers.size > 1) {
            listOf("All connected (${peers.size} devices)") + peers.map { it.deviceName }
        } else {
            peers.map { it.deviceName }
        }
        var selectedIdx = 0

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(6))
        }
        val prevCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(colors.surfaceSecondary, dpF(12f))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        prevCard.addView(TextView(this).apply {
            text = typeName
            textSize = 11.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(if (isSensitive) colors.warning else colors.primary)
        })
        prevCard.addView(TextView(this).apply {
            text = preview
            textSize = 14.5f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textPrimary)
            setPadding(0, dp(4), 0, 0)
        })
        wrap.addView(prevCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        if (isSensitive) {
            wrap.addView(TextView(this).apply {
                text = "This looks like sensitive content. Only send if you trust the destination device."
                textSize = 12f
                setTextColor(colors.warning)
                setPadding(0, 0, 0, dp(10))
            })
        }

        val targetLabel = TextView(this).apply {
            text = "Destination: ${options[0]}"
            textSize = 13.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            background = roundedRect(colors.surfaceSecondary, dpF(10f))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            if (options.size > 1) {
                isClickable = true
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Choose destination")
                        .setItems(options.toTypedArray()) { _, i ->
                            selectedIdx = i
                            text = "Destination: ${options[i]}"
                        }
                        .show()
                }
            }
        }
        wrap.addView(targetLabel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        val spinner = ProgressBar(this).apply { isIndeterminate = true }
        val statusText = TextView(this).apply {
            text = "Sending…"
            textSize = 13.5f
            setTextColor(colors.textSecondary)
            setPadding(dp(10), 0, 0, 0)
        }
        statusRow.addView(spinner, LinearLayout.LayoutParams(dp(20), dp(20)))
        statusRow.addView(statusText, LinearLayout.LayoutParams(0, -2, 1f))
        wrap.addView(statusRow)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Send Clipboard")
            .setView(wrap)
            .setPositiveButton("Send", null)
            .setNegativeButton("Cancel") { _, _ ->
                sendTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                awaitingSendEventId = null
                ClipBridgeService.setTransferAckListener(null)
            }
            .create()

        dialog.setOnShowListener {
            val sendActionBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            sendActionBtn.setOnClickListener {
                val targetIds = if (peers.size > 1 && selectedIdx == 0) {
                    null
                } else {
                    val peerIdx = if (peers.size > 1) selectedIdx - 1 else 0
                    listOf(peers[peerIdx].deviceId)
                }
                val targetPeer = if (targetIds == null) peers.firstOrNull() else peers.firstOrNull { it.deviceId in targetIds }
                val eventId = UUID.randomUUID().toString()
                awaitingSendEventId = eventId
                sendActionBtn.isEnabled = false
                targetLabel.isEnabled = false
                statusRow.visibility = View.VISIBLE
                spinner.visibility = View.VISIBLE
                statusText.text = "Sending and waiting for acknowledgement…"
                statusText.setTextColor(colors.textSecondary)

                RecentClipStore.record(clean, type, "sent", status = "Sending", eventId = eventId)
                ClipBridgeService.setTransferAckListener { ackEventId, ackStatus ->
                    if (ackEventId != awaitingSendEventId) return@setTransferAckListener
                    sendTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                    awaitingSendEventId = null
                    ClipBridgeService.setTransferAckListener(null)
                    spinner.visibility = View.GONE
                    val ok = ackStatus == "APPLIED" || ackStatus == "HISTORY_ONLY" || ackStatus == "DUPLICATE" || ackStatus == "OK"
                    if (ok) {
                        statusText.text = "Successfully sent."
                        statusText.setTextColor(colors.success)
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text = "Done"
                        viewModel.markSendSuccess("Delivered")
                        refreshViewModel()
                    } else {
                        val reason = when (ackStatus) {
                            "SEND_MODE_ONLY" -> "The other device is in Send mode. Switch it to Receive mode and try again."
                            "UNAUTHORIZED" -> "This device is not trusted on the destination yet."
                            else -> "Unable to send. Check the device connection and try again."
                        }
                        statusText.text = reason
                        statusText.setTextColor(colors.danger)
                        sendActionBtn.isEnabled = true
                        targetLabel.isEnabled = true
                        refreshViewModel()
                    }
                }

                // Wait for real ACK up to 6s (never fake success!)
                val timeout = Runnable {
                    if (awaitingSendEventId == eventId) {
                        awaitingSendEventId = null
                        ClipBridgeService.setTransferAckListener(null)
                        spinner.visibility = View.GONE
                        if (targetPeer?.protocolVersion == BridgeProtocol.PROTOCOL_VERSION_V1) {
                            statusText.text = "Sent to legacy peer (no receipt confirmation)."
                            statusText.setTextColor(colors.warning)
                            RecentClipStore.updateStatusByEventId(eventId, "Sent")
                        } else {
                            statusText.text = "Unable to send. Check the device connection and try again."
                            statusText.setTextColor(colors.danger)
                            RecentClipStore.updateStatusByEventId(eventId, "Failed")
                            sendActionBtn.isEnabled = true
                            targetLabel.isEnabled = true
                        }
                        refreshViewModel()
                    }
                }
                sendTimeoutRunnable = timeout
                mainHandler.postDelayed(timeout, 6_000L)

                ClipBridgeService.sendPayload(this, clean, type, targetIds, eventId)
            }
        }
        activeSendDialog = dialog
        dialog.show()
    }

    // -------------------------------------------------------------------------
    // DIALOGS & ACTIONS
    // -------------------------------------------------------------------------

    private fun showDeviceOptionsMenu(dev: DeviceRecord, online: Boolean, lastSeen: String) {
        val actions = mutableListOf<String>()
        if (online) actions.add("Disconnect") else actions.add("Connect")
        actions.add("Phone Call Sharing")
        actions.add("Rename device")
        actions.add("Device details")
        actions.add("Forget device")

        AlertDialog.Builder(this)
            .setTitle(dev.deviceName)
            .setItems(actions.toTypedArray()) { _, idx ->
                when (actions[idx]) {
                    "Connect" -> ensureBtAndNotify {
                        ClipBridgeService.connectToPeerByIdentity(this, dev.deviceId, dev.deviceName, dev.btAddress.orEmpty())
                        toast("Connecting to ${dev.deviceName}…")
                    }
                    "Disconnect" -> {
                        ClipBridgeService.disconnectPeer(this, dev.deviceId)
                        toast("Disconnected ${dev.deviceName}")
                    }
                    "Phone Call Sharing" -> showRemoteCallSettingsDialog()
                    "Rename device" -> {
                        val input = EditText(this).apply {
                            setText(dev.deviceName)
                            setPadding(dp(16), dp(12), dp(16), dp(12))
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Rename device")
                            .setView(input)
                            .setPositiveButton("Save") { _, _ ->
                                val cleaned = input.text.toString().trim().take(48)
                                if (cleaned.isNotBlank()) {
                                    DeviceRegistry.trustDevice(this, dev.copy(deviceName = cleaned))
                                    refreshViewModel()
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    "Device details" -> {
                        AlertDialog.Builder(this)
                            .setTitle(dev.deviceName)
                            .setMessage(
                                "Platform: ${dev.platform}\n" +
                                    "Status: ${if (online) "Connected" else "Offline"}\n" +
                                    "Trust: ${dev.trustedStatus.name.lowercase().replaceFirstChar { it.uppercase() }}\n" +
                                    "Last seen: $lastSeen\n" +
                                    "Fingerprint: ${dev.fingerprint}",
                            )
                            .setPositiveButton("Close", null)
                            .show()
                    }
                    "Forget device" -> {
                        AlertDialog.Builder(this)
                            .setTitle("Forget ${dev.deviceName}?")
                            .setMessage("This device will be disconnected and removed from your trusted list.")
                            .setPositiveButton("Forget") { _, _ ->
                                ClipBridgeService.disconnectPeer(this, dev.deviceId)
                                DeviceRegistry.removeDevice(this, dev.deviceId)
                                toast("Removed ${dev.deviceName}")
                                refreshViewModel()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun showTransferDetailDialog(ui: TransferItemUi, typeName: String) {
        val isSensitive = ui.sensitivity != Sensitivity.NORMAL
        val time = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(Date(ui.raw.timestamp))
        val msg = "$typeName · ${ui.statusLabel}\n$time\n\n" +
            if (isSensitive) SmartClassifier.maskIfSensitive(ui.displayText, ui.sensitivity, true) else ui.displayText

        val actions = mutableListOf("Copy again", "Resend", "Delete")
        if (isSensitive) actions.add(0, "Reveal full text")

        AlertDialog.Builder(this)
            .setTitle(typeName)
            .setMessage(msg)
            .setItems(actions.toTypedArray()) { _, i ->
                when (actions[i]) {
                    "Reveal full text" -> AlertDialog.Builder(this)
                        .setTitle(typeName)
                        .setMessage(ui.raw.text)
                        .setPositiveButton("Copy") { _, _ -> copyText(ui.raw.text); toast("Copied") }
                        .setNegativeButton("Close", null)
                        .show()
                    "Copy again" -> {
                        copyText(ui.raw.text)
                        RecentClipStore.selectedForNfc = ui.raw
                        toast("Copied")
                        refreshViewModel()
                    }
                    "Resend" -> openSendWorkflowDialog(ui.raw.text)
                    "Delete" -> {
                        RecentClipStore.deleteItem(ui.raw)
                        refreshViewModel()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showClipboardMoreMenu() {
        val items = arrayOf("Paste current clipboard", "Edit text", "Tap to Share (NFC)", "Clear preview")
        AlertDialog.Builder(this)
            .setTitle("Clipboard options")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> {
                        val live = readClipboard()
                        if (live.isBlank()) toast("Clipboard is empty")
                        else {
                            val cls = SmartClassifier.classify(live)
                            RecentClipStore.record(live, if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "clipboard", status = "Staged")
                            revealSensitivePreview = false
                            refreshViewModel()
                        }
                    }
                    1 -> showEditClipDialog()
                    2 -> NfcTapActivity.launch(this, mode = if (isReceiveMode) "receive" else "send")
                    3 -> {
                        RecentClipStore.selectedForNfc = null
                        revealSensitivePreview = false
                        refreshViewModel()
                    }
                }
            }
            .show()
    }

    private fun showUseClipboardMenu() {
        val live = readClipboard()
        val recent = RecentClipStore.items.take(4).map { it.text }
        val options = mutableListOf<String>()
        if (live.isNotBlank()) options.add("Paste current clipboard")
        options.add("Type or edit text…")
        recent.forEach { txt ->
            val cls = SmartClassifier.classify(txt)
            val label = if (cls.sensitivity != Sensitivity.NORMAL) {
                "${contentTypeMeta(cls.contentType).second} (${SmartClassifier.maskIfSensitive(txt, cls.sensitivity, true)})"
            } else {
                txt.take(38)
            }
            options.add(label)
        }

        AlertDialog.Builder(this)
            .setTitle("Choose clipboard item")
            .setItems(options.toTypedArray()) { _, idx ->
                var cursor = 0
                if (live.isNotBlank()) {
                    if (idx == 0) {
                        val cls = SmartClassifier.classify(live)
                        RecentClipStore.record(live, if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "clipboard", status = "Staged")
                        revealSensitivePreview = false
                        refreshViewModel()
                        return@setItems
                    }
                    cursor = 1
                }
                if (idx == cursor) {
                    showEditClipDialog()
                    return@setItems
                }
                val chosen = recent.getOrNull(idx - cursor - 1) ?: return@setItems
                val cls = SmartClassifier.classify(chosen)
                RecentClipStore.record(chosen, if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "clipboard", status = "Staged")
                copyText(chosen)
                revealSensitivePreview = false
                refreshViewModel()
            }
            .show()
    }

    private fun showEditClipDialog() {
        val input = EditText(this).apply {
            hint = "Enter phone number, link, or text"
            setText(viewModel.uiState.value.clipboardText)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        AlertDialog.Builder(this)
            .setTitle("Clipboard text")
            .setView(input)
            .setPositiveButton("Use") { _, _ ->
                val txt = input.text.toString()
                if (txt.isNotBlank()) {
                    val cls = SmartClassifier.classify(txt)
                    RecentClipStore.record(txt, if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "manual", status = "Staged")
                    copyText(txt)
                    revealSensitivePreview = false
                    refreshViewModel()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRemoteCallSettingsDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
        }
        val tName = currentCallTargetName()
        val shortTarget = DeviceAvatar.shortDisplayName(tName, maxChars = 16)

        val guideCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(colors.surfaceSecondary, dpF(12f))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        guideCard.addView(TextView(this).apply {
            text = "How it works"
            textSize = 12.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
        })
        guideCard.addView(TextView(this).apply {
            text = "• Phone with your app: turn ON \"Call using $shortTarget\"\n" +
                "• Phone with your SIM: turn ON \"Make calls from this phone\"\n" +
                "• Works even when the SIM phone is locked."
            textSize = 12f
            setLineSpacing(dpF(2f), 1f)
            setTextColor(colors.textSecondary)
            setPadding(0, dp(3), 0, 0)
        })
        wrap.addView(guideCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        wrap.addView(
            AppleUiComponents.settingsToggleRow(
                this,
                "Make calls from this phone",
                "Let your paired phone dial using this phone's SIM (works while locked)",
                ClipBridgePrefs.isRemoteDialHostEnabled(this),
                colors,
                metrics,
            ) { checked ->
                ClipBridgePrefs.setRemoteDialHostEnabled(this, checked)
                if (checked && Build.VERSION.SDK_INT >= 23) {
                    val req = mutableListOf<String>()
                    if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) req.add(Manifest.permission.CALL_PHONE)
                    if (Build.VERSION.SDK_INT >= 26 && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) req.add(Manifest.permission.ANSWER_PHONE_CALLS)
                    if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) req.add(Manifest.permission.READ_PHONE_STATE)
                    if (req.isNotEmpty()) requestPermissions(req.toTypedArray(), REQUEST_PERMS)
                }
                refreshViewModel()
            }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsToggleRow(
                this,
                "Call using $shortTarget",
                "When you tap Call here, dial from $shortTarget's SIM instead",
                ClipBridgePrefs.isRemoteDialInterceptEnabled(this),
                colors,
                metrics,
            ) { checked ->
                ClipBridgePrefs.setRemoteDialInterceptEnabled(this, checked)
                if (checked && Build.VERSION.SDK_INT in 23..28 &&
                    checkSelfPermission(Manifest.permission.PROCESS_OUTGOING_CALLS) != PackageManager.PERMISSION_GRANTED
                ) {
                    @Suppress("DEPRECATION")
                    requestPermissions(arrayOf(Manifest.permission.PROCESS_OUTGOING_CALLS), REQUEST_PERMS)
                }
                refreshViewModel()
            }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsToggleRow(
                this,
                "Dial immediately",
                "Don't wait 1 second before placing the call",
                ClipBridgePrefs.isRemoteDialInstant(this),
                colors,
                metrics,
            ) { ClipBridgePrefs.setRemoteDialInstant(this, it) }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_bt_connected, colors.primaryTint, colors.primary,
                "Which phone to call from", tName, colors, metrics,
            ) { showCallTargetPicker() }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_phone, colors.successTint, colors.success,
                "Which SIM to use", simSlotLabel(ClipBridgePrefs.getRemoteDialSimSlot(this)), colors, metrics,
            ) { showSimSlotPicker() }.root,
        )

        val scroll = ScrollView(this).apply { addView(wrap) }
        AlertDialog.Builder(this)
            .setTitle("Phone Call Sharing")
            .setView(scroll)
            .setPositiveButton("Open Dialer") { _, _ ->
                startActivity(Intent(this, CallBridgeDialerActivity::class.java))
            }
            .setNegativeButton("Done", null)
            .show()
    }

    private fun currentCallTargetName(): String {
        val savedId = ClipBridgePrefs.getRemoteDialTargetId(this)
        val trusted = DeviceRegistry.getTrustedDevices(this)
        val byId = savedId?.let { id -> trusted.firstOrNull { it.deviceId == id }?.deviceName }
        return byId
            ?: ClipBridgePrefs.getRemoteDialTargetName(this)
            ?: ClipBridgeService.peerName
            ?: trusted.firstOrNull()?.deviceName
            ?: "paired phone"
    }

    private fun showCallTargetPicker() {
        val trusted = DeviceRegistry.getTrustedDevices(this)
        if (trusted.isEmpty()) {
            toast("Pair a phone first")
            startActivity(Intent(this, AddDeviceActivity::class.java))
            return
        }
        val names = trusted.map { it.deviceName }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which phone to call from")
            .setItems(names) { _, i ->
                val chosen = trusted[i]
                ClipBridgePrefs.setRemoteDialTarget(this, chosen.deviceId, chosen.deviceName)
                ClipBridgePrefs.setRemoteDialInterceptEnabled(this, true)
                toast("Calls will dial from ${chosen.deviceName}")
                refreshViewModel()
            }
            .show()
    }

    private fun simSlotLabel(slot: Int): String = when (slot) {
        0 -> "SIM 1"
        1 -> "SIM 2"
        else -> "Default SIM"
    }

    private fun showSimSlotPicker() {
        val labels = arrayOf("Default SIM", "SIM 1", "SIM 2")
        val slots = intArrayOf(-1, 0, 1)
        AlertDialog.Builder(this)
            .setTitle("Which SIM to use")
            .setItems(labels) { _, i ->
                ClipBridgePrefs.setRemoteDialSimSlot(this, slots[i])
                toast("Updated: ${labels[i]}")
            }
            .show()
    }

    private fun showModePicker() {
        val labels = arrayOf("Send mode (share outbound)", "Receive mode (accept incoming only)")
        AlertDialog.Builder(this)
            .setTitle("Default mode")
            .setItems(labels) { _, i ->
                val mode = if (i == 1) DeviceMode.RECEIVE else DeviceMode.SEND
                ClipBridgePrefs.setDeviceMode(this, mode)
                if (mode == DeviceMode.RECEIVE) ensureBtAndNotify { ClipBridgeService.startHost(this) }
                refreshViewModel()
            }
            .show()
    }

    private fun showIncomingPolicyPicker() {
        val vals = arrayOf(IncomingClipboardPolicy.ASK_BEFORE_APPLY, IncomingClipboardPolicy.AUTO_APPLY, IncomingClipboardPolicy.HISTORY_ONLY)
        AlertDialog.Builder(this)
            .setTitle("Incoming clipboard policy")
            .setItems(arrayOf("Ask before applying", "Apply automatically", "Save to history only")) { _, i ->
                ClipBridgePrefs.setIncomingPolicy(this, vals[i])
                refreshViewModel()
            }.show()
    }

    private fun showRetentionPicker() {
        val modes = HistoryRetention.values()
        AlertDialog.Builder(this)
            .setTitle("History retention")
            .setItems(modes.map { it.label }.toTypedArray()) { _, i ->
                RecentClipStore.applyRetention(this, modes[i])
                refreshViewModel()
            }.show()
    }

    private fun showThemePicker() {
        val modes = ThemeMode.values()
        AlertDialog.Builder(this)
            .setTitle("App theme")
            .setItems(arrayOf("System default", "Light", "Dark")) { _, i ->
                ClipBridgePrefs.setThemeMode(this, modes[i])
                buildScreen()
                render(viewModel.uiState.value)
                refreshViewModel()
            }.show()
    }

    private fun showRenameDeviceDialog() {
        val me = DeviceIdentity.get(this)
        var pickedAvatar = me.avatarKey
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
        }
        val input = EditText(this).apply {
            hint = "Device name"
            setText(me.deviceName)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedRect(colors.surfaceSecondary, dpF(12f))
        }
        wrap.addView(input, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        wrap.addView(TextView(this).apply {
            text = "Device badge"
            textSize = 12.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(dp(2), 0, 0, dp(8))
        })

        val cellViews = mutableListOf<Pair<String, TextView>>()
        fun styleCells() {
            cellViews.forEach { (key, tv) ->
                val preset = DeviceAvatar.byKey(key)
                val selected = key == pickedAvatar
                tv.background = ovalDrawable(
                    fillColor = Color.parseColor(preset.botHex),
                    strokeColor = if (selected) colors.primary else Color.TRANSPARENT,
                    strokeWidthPx = if (selected) dp(3) else 0,
                )
                tv.alpha = if (selected) 1f else 0.72f
            }
        }
        DeviceAvatar.PRESETS.chunked(4).forEach { rowPresets ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowPresets.forEach { preset ->
                val cell = TextView(this).apply {
                    text = preset.glyph
                    textSize = 20f
                    gravity = Gravity.CENTER
                    isClickable = true
                    attachSoftPress()
                    setOnClickListener {
                        pickedAvatar = preset.key
                        styleCells()
                    }
                }
                cellViews.add(preset.key to cell)
                row.addView(cell, LinearLayout.LayoutParams(dp(46), dp(46)).apply { setMargins(dp(6), dp(4), dp(6), dp(4)) })
            }
            wrap.addView(row)
        }
        styleCells()

        AlertDialog.Builder(this)
            .setTitle("Device Name")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                DeviceIdentity.setDeviceName(this, input.text.toString())
                DeviceIdentity.setAvatarKey(this, pickedAvatar)
                ClipBridgeService.broadcastProfileUpdate(this)
                toast("Device updated")
                refreshViewModel()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle("Clear transfer history?")
            .setMessage("Removes all locally saved clipboard items from this device.")
            .setPositiveButton("Clear") { _, _ ->
                RecentClipStore.clear()
                refreshViewModel()
                toast("History cleared")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmForgetAllDevices() {
        AlertDialog.Builder(this)
            .setTitle("Forget all devices?")
            .setMessage("Disconnects and removes every paired device from ClipBridge. You will need to pair again to reconnect.")
            .setPositiveButton("Forget All") { _, _ ->
                ClipBridgeService.disconnect(this)
                DeviceRegistry.getAllDevices(this).forEach { dev ->
                    DeviceRegistry.removeDevice(this, dev.deviceId)
                }
                refreshViewModel()
                toast("All devices removed")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun contentTypeMeta(type: ContentType): Pair<Int, String> = when (type) {
        ContentType.PHONE -> R.drawable.ic_phone to "Phone number"
        ContentType.URL -> R.drawable.ic_link_chain to "URL"
        ContentType.EMAIL -> R.drawable.ic_copy to "Email address"
        ContentType.OTP -> R.drawable.ic_shield to "OTP code"
        ContentType.UPI -> R.drawable.ic_shield to "UPI ID"
        ContentType.BANK_ACCOUNT -> R.drawable.ic_shield to "Bank account"
        ContentType.WIFI_PASSWORD -> R.drawable.ic_shield to "Wi-Fi password"
        ContentType.TRACKING -> R.drawable.ic_copy to "Tracking number"
        ContentType.CODE -> R.drawable.ic_copy to "Code snippet"
        ContentType.JSON -> R.drawable.ic_copy to "JSON"
        ContentType.TEXT -> R.drawable.ic_copy to "Plain text"
    }

    private fun toggleFloatingSidebar() {
        if (!OverlayService.canDraw(this)) {
            if (Build.VERSION.SDK_INT >= 23) startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (OverlayService.isRunning) OverlayService.stop(this) else OverlayService.start(this)
        mainHandler.postDelayed({ refreshViewModel() }, 200)
    }

    private fun requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            if (!viewModel.uiState.value.ignoringBattery) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:$packageName") })
            } else {
                toast("Already unrestricted")
            }
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun handleIncomingNfcIntent(intent: Intent?) {
        if (intent?.action != NfcAdapter.ACTION_NDEF_DISCOVERED) return
        @Suppress("DEPRECATION") val raw = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES) ?: return
        val msg = raw.firstOrNull() as? NdefMessage ?: return
        val txt = NfcHceService.extractClipFromNdef(msg) ?: return
        NfcTapActivity.launchResult(this, txt, isSent = false, isPhone = SmartClassifier.classify(txt).contentType == ContentType.PHONE)
    }

    private fun showLastCrashIfAny() {
        try {
            val f = File(filesDir, ClipyApp.CRASH_FILE)
            if (!f.exists()) return
            val trace = f.readText()
            f.delete()
            AlertDialog.Builder(this)
                .setTitle("Previous Crash Report")
                .setMessage(trace.take(1500))
                .setPositiveButton("Copy") { _, _ -> copyText(trace) }
                .setNegativeButton("Close", null)
                .show()
        } catch (_: Throwable) {}
    }

    private fun requestAllNeededPermissions() {
        if (Build.VERSION.SDK_INT < 23) return
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT < 29) {
            @Suppress("DEPRECATION") perms.add(Manifest.permission.PROCESS_OUTGOING_CALLS)
        }
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) toast("All required permissions granted")
        else requestPermissions(missing.toTypedArray(), REQUEST_PERMS)
    }

    private fun ensureBtAndNotify(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestAllNeededPermissions()
            toast("Grant Nearby devices permission first")
            return
        }
        if (bluetooth?.isEnabled != true) {
            toast("Turn Bluetooth ON first")
            return
        }
        action()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshViewModel()
    }

    private fun readClipboard(): String = try {
        if (clipboard.hasPrimaryClip()) clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "" else ""
    } catch (_: Exception) { "" }

    private fun copyText(value: String) {
        try { clipboard.setPrimaryClip(ClipData.newPlainText("ClipBridge", value)) } catch (_: Exception) {}
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
