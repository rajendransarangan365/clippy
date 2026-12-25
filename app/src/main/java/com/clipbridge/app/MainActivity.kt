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
import android.graphics.drawable.GradientDrawable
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
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.DeviceAvatar
import com.clipbridge.app.core.DeviceIdentity
import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.IncomingClipboardPolicy
import com.clipbridge.app.core.Sensitivity
import com.clipbridge.app.core.SmartClassifier
import com.clipbridge.app.ui.AddDeviceActivity
import com.clipbridge.app.ui.AmbientBackdropView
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
import com.clipbridge.app.ui.SuperLinkStageView
import com.clipbridge.app.ui.TransferItemUi
import com.clipbridge.app.ui.TrustedDevicesActivity
import com.clipbridge.app.ui.applyElevation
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

/**
 * ClipBridge v4.3 — Luminous Apple/HarmonyOS-inspired cross-device clipboard UI.
 * Features:
 *   - Soft silk-gradient ambient backdrop (Light & Dark)
 *   - Top bar with History button, centered ClipBridge logo & title, and More menu
 *   - Segmented Send | Receive pill
 *   - Dual-device floating glass orb stage with animated glowing link wave
 *   - Frosted Clipboard card with smart detection chip, Copy & blue-indigo gradient Send to Device
 *   - 4-tile Quick Action dock (Tap to Share NFC, Scan to Connect QR, Find Nearby, My QR)
 *   - Full History & Settings sub-screens accessible via the top buttons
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

    // Layers
    private lateinit var backdrop: AmbientBackdropView
    private lateinit var homeView: LinearLayout
    private lateinit var historyView: LinearLayout
    private lateinit var settingsView: LinearLayout

    // Home widgets
    private lateinit var sendSegBtn: LinearLayout
    private lateinit var sendSegIcon: ImageView
    private lateinit var sendSegLbl: TextView
    private lateinit var recvSegBtn: LinearLayout
    private lateinit var recvSegIcon: ImageView
    private lateinit var recvSegLbl: TextView
    private lateinit var stageView: SuperLinkStageView
    private lateinit var heroTitle: TextView
    private lateinit var heroSub: TextView
    private lateinit var clipTypeIcon: ImageView
    private lateinit var clipPreviewText: TextView
    private lateinit var detectedPill: TextView
    private lateinit var sendBtn: LinearLayout
    private lateinit var sendBtnIcon: ImageView
    private lateinit var sendBtnLabel: TextView
    private lateinit var pendingBannerWrap: LinearLayout

    // History widgets
    private lateinit var historyListContainer: LinearLayout
    private lateinit var historySubtitle: TextView
    private lateinit var historyFilterChips: Map<HistoryFilter, TextView>

    // Settings widgets
    private lateinit var settingsReceiveModeSwitch: Switch
    private lateinit var settingsAutoSyncSwitch: Switch
    private lateinit var settingsSensitiveSwitch: Switch
    private lateinit var settingsCallsSwitch: Switch
    private lateinit var settingsDialerSwitch: Switch
    private lateinit var settingsReconnectSwitch: Switch
    private lateinit var settingsNfcSwitch: Switch
    private lateinit var settingsRemoteInterceptSwitch: Switch
    private lateinit var remoteInterceptTitleView: TextView
    private lateinit var remoteTargetSub: TextView
    private lateinit var settingsRemoteInstantSwitch: Switch
    private lateinit var settingsRemoteHostSwitch: Switch
    private lateinit var remoteSimSlotSub: TextView
    private lateinit var incomingPolicySub: TextView
    private lateinit var retentionRowSub: TextView
    private lateinit var themeRowSub: TextView
    private lateinit var identityRowSub: TextView
    private lateinit var transportsContainer: LinearLayout
    private lateinit var nfcModeRowSub: TextView
    private lateinit var overlayRowSub: TextView
    private lateinit var permsRowSub: TextView
    private lateinit var batteryRowSub: TextView
    private lateinit var logView: TextView

    private var suppressSwitchCallback = false
    private var lastRenderedSendTick = 0L

    private val resetSendBtnRunnable = Runnable {
        if (::sendBtn.isInitialized && ::sendBtnLabel.isInitialized) {
            sendBtn.background = sendGradientBg()
            sendBtnLabel.text = "Send to Device"
            sendBtnIcon.setImageResource(R.drawable.ic_send)
            sendBtnIcon.setColorFilter(Color.WHITE)
        }
    }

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
            RecentClipStore.record(clip, if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "clipboard", status = "Copied")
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
            if (target != null && !ClipBridgePrefs.isReceiveMode(this) && ClipBridgePrefs.isRemoteDialHostEnabled(this).not()) {
                ClipBridgeService.connectTo(this, target.btAddress!!)
            } else if (trusted.isNotEmpty() && ClipBridgePrefs.isRemoteDialInterceptEnabled(this)) {
                val first = trusted.first()
                ClipBridgeService.connectToPeerByIdentity(this, first.deviceId, first.deviceName, first.btAddress.orEmpty())
            } else if (target == null && trusted.isNotEmpty() && ClipBridgePrefs.isRemoteDialHostEnabled(this).not()) {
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
        mainHandler.removeCallbacks(resetSendBtnRunnable)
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
                @Suppress("DEPRECATION") window.statusBarColor = Color.TRANSPARENT
                @Suppress("DEPRECATION") window.navigationBarColor = Color.TRANSPARENT
            } catch (_: Throwable) {}
        }

        val root = FrameLayout(this)
        backdrop = AmbientBackdropView(this).apply { setDark(colors.isDark) }
        root.addView(backdrop, FrameLayout.LayoutParams(-1, -1))

        val stageHost = FrameLayout(this)
        homeView = buildHomeScreen()
        historyView = buildHistoryScreen()
        settingsView = buildSettingsScreen()
        stageHost.addView(homeView, FrameLayout.LayoutParams(-1, -1))
        stageHost.addView(historyView, FrameLayout.LayoutParams(-1, -1))
        stageHost.addView(settingsView, FrameLayout.LayoutParams(-1, -1))
        root.addView(stageHost, FrameLayout.LayoutParams(-1, -1))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom, left, right) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                listOf(sb.top, maxOf(sb.bottom, ime), sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            stageHost.setPadding(left, top, right, bottom)
            insets
        }

        setContentView(root)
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

    private fun buildHomeScreen(): LinearLayout {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(metrics.screenPadH), dp(if (metrics.isCompact) 6 else 10), dp(metrics.screenPadH), dp(if (metrics.isCompact) 10 else 16))
        }

        // 1. Top Header (History button | centered logo + title | More menu)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val leftCircle = glassCircleButton(R.drawable.ic_history, 38) {
            viewModel.selectTab(MainTab.HISTORY)
        }
        val centerBrand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        centerBrand.addView(
            ImageView(this).apply { setImageResource(R.drawable.ic_launcher_legacy) },
            LinearLayout.LayoutParams(dp(if (metrics.isCompact) 26 else 30), dp(if (metrics.isCompact) 26 else 30)),
        )
        centerBrand.addView(
            TextView(this).apply {
                text = "ClipBridge"
                textSize = if (metrics.isCompact) 18.5f else 21f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.textPrimary)
                setPadding(dp(8), 0, 0, 0)
            },
        )
        val rightCircle = glassCircleButton(R.drawable.ic_more_horiz, 38) {
            showMoreMenu()
        }
        header.addView(leftCircle, LinearLayout.LayoutParams(dp(38), dp(38)))
        header.addView(centerBrand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(rightCircle, LinearLayout.LayoutParams(dp(38), dp(38)))
        body.addView(header, LinearLayout.LayoutParams(-1, -2))

        body.addView(TextView(this).apply {
            text = "Share clipboard across your devices"
            textSize = if (metrics.isCompact) 11.5f else 12.5f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, dp(if (metrics.isCompact) 8 else 14))
        })

        // 2. Pending pairing approval banner (only shown when unknown device requests trust!)
        pendingBannerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        body.addView(pendingBannerWrap, LinearLayout.LayoutParams(-1, -2))

        // 3. Sleek Segmented Control: Send | Receive
        val segOuter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = roundedRect(
                fillColor = if (colors.isDark) Color.parseColor("#66242C3D") else Color.parseColor("#99DCE5F7"),
                radiusPx = dpF(99f),
                strokeColor = if (colors.isDark) Color.parseColor("#26FFFFFF") else Color.parseColor("#B0FFFFFF"),
                strokeWidthPx = 1,
            )
        }
        sendSegIcon = ImageView(this).apply { setImageResource(R.drawable.ic_send) }
        sendSegLbl = TextView(this).apply { text = "Send"; textSize = 13.5f; typeface = AppleUiComponents.MEDIUM; setPadding(dp(6), 0, 0, 0) }
        sendSegBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(if (metrics.isCompact) 7 else 9), dp(14), dp(if (metrics.isCompact) 7 else 9))
            setOnClickListener {
                ClipBridgePrefs.setDeviceMode(this@MainActivity, DeviceMode.SEND)
                styleSegment()
                toast("Send Mode — ready to share outbound")
                refreshViewModel()
            }
            addView(sendSegIcon, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(sendSegLbl)
        }

        recvSegIcon = ImageView(this).apply { setImageResource(R.drawable.ic_download_tray) }
        recvSegLbl = TextView(this).apply { text = "Receive"; textSize = 13.5f; typeface = AppleUiComponents.MEDIUM; setPadding(dp(6), 0, 0, 0) }
        recvSegBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(if (metrics.isCompact) 7 else 9), dp(14), dp(if (metrics.isCompact) 7 else 9))
            setOnClickListener {
                ClipBridgePrefs.setDeviceMode(this@MainActivity, DeviceMode.RECEIVE)
                styleSegment()
                toast("Receive Mode — outgoing sharing & NFC HCE paused")
                ensureBtAndNotify { ClipBridgeService.startHost(this@MainActivity) }
                refreshViewModel()
            }
            addView(recvSegIcon, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(recvSegLbl)
        }
        segOuter.addView(sendSegBtn, LinearLayout.LayoutParams(0, -2, 1f))
        segOuter.addView(recvSegBtn, LinearLayout.LayoutParams(0, -2, 1f))
        val segWidth = dp((metrics.widthDp - 56).coerceIn(240, 310))
        body.addView(segOuter, LinearLayout.LayoutParams(segWidth, -2))
        styleSegment()

        // 4. Hero Dual-Device Floating Glass Orb Stage
        val stageH = dp(if (metrics.heightDp <= 660) 172 else if (metrics.isCompact) 198 else 260)
        stageView = SuperLinkStageView(this).apply {
            onPeerOrbClicked = {
                val trusted = DeviceRegistry.getTrustedDevices(this@MainActivity)
                if (trusted.isNotEmpty()) {
                    startActivity(Intent(this@MainActivity, TrustedDevicesActivity::class.java))
                } else {
                    startActivity(Intent(this@MainActivity, AddDeviceActivity::class.java))
                }
            }
            onLocalOrbClicked = { showRenameDeviceDialog() }
        }
        body.addView(stageView, LinearLayout.LayoutParams(-1, stageH).apply {
            topMargin = dp(if (metrics.isCompact) 4 else 10)
        })

        // 5. Hero Headline + Subtitle
        heroTitle = TextView(this).apply {
            text = "Ready to Share"
            textSize = if (metrics.isCompact) 22f else 27f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        }
        heroSub = TextView(this).apply {
            text = "Your clipboard can be sent to nearby devices"
            textSize = if (metrics.isCompact) 12.5f else 13.5f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(dp(8), dp(2), dp(8), dp(if (metrics.isCompact) 10 else 16))
        }
        body.addView(heroTitle)
        body.addView(heroSub)

        // 6. Frosted White Clipboard Card
        val clipCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (metrics.isCompact) 13 else 16), dp(if (metrics.isCompact) 12 else 15), dp(if (metrics.isCompact) 13 else 16), dp(if (metrics.isCompact) 12 else 15))
            background = frostedCardBg(dpF(if (metrics.isCompact) 20f else 24f))
            applyElevation(this, dpF(if (colors.isDark) 0f else 6f))
        }

        val clipHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        clipHead.addView(
            AppleUiComponents.iconBadge(this, R.drawable.ic_copy, colors.primary, if (colors.isDark) Color.parseColor("#2A3A5A") else Color.parseColor("#E6EEFF"), 28, 15),
        )
        clipHead.addView(
            TextView(this).apply {
                text = "Clipboard"
                textSize = if (metrics.isCompact) 15f else 16.5f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.textPrimary)
                setPadding(dp(9), 0, 0, 0)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        val useClipPill = TextView(this).apply {
            text = "Use Clipboard ⌄"
            textSize = 11.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(if (colors.isDark) Color.parseColor("#8CC4FF") else Color.parseColor("#1D5BD6"))
            setPadding(dp(11), dp(5), dp(11), dp(5))
            background = roundedRect(if (colors.isDark) Color.parseColor("#2A3956") else Color.parseColor("#DDE8FF"), dpF(99f))
            attachSoftPress()
            setOnClickListener { showUseClipboardMenu() }
        }
        clipHead.addView(useClipPill)
        clipCard.addView(clipHead)

        // Inner preview box
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(if (metrics.isCompact) 10 else 13), dp(12), dp(if (metrics.isCompact) 10 else 13))
            background = roundedRect(
                fillColor = if (colors.isDark) Color.parseColor("#262D3D") else Color.parseColor("#F5F7FC"),
                radiusPx = dpF(14f),
                strokeColor = if (colors.isDark) Color.parseColor("#22FFFFFF") else Color.parseColor("#E6ECF7"),
                strokeWidthPx = 1,
            )
            attachSoftPress()
            setOnClickListener { showEditClipDialog() }
        }
        clipTypeIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_phone)
            setColorFilter(colors.textSecondary)
        }
        val prevCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        clipPreviewText = TextView(this).apply {
            text = "Tap to paste or type"
            textSize = if (metrics.isCompact) 18f else 21f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        }
        detectedPill = TextView(this).apply {
            text = "Detected: Text"
            textSize = 10.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = roundedRect(if (colors.isDark) Color.parseColor("#33415C") else Color.parseColor("#E6EBF5"), dpF(6f))
            visibility = View.GONE
        }
        prevCol.addView(clipPreviewText)
        prevCol.addView(detectedPill, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        previewBox.addView(clipTypeIcon, LinearLayout.LayoutParams(dp(20), dp(20)))
        previewBox.addView(prevCol, LinearLayout.LayoutParams(0, -2, 1f))
        clipCard.addView(previewBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (metrics.isCompact) 9 else 12) })

        // Action Buttons: Copy | Gradient Send to Device
        val btnH = dp(if (metrics.isCompact) 42 else 48)
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copyBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedRect(if (colors.isDark) Color.parseColor("#2A354D") else Color.parseColor("#EBF0FF"), dpF(99f))
            isClickable = true
            isFocusable = true
            attachSoftPress()
            addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_copy); setColorFilter(colors.primary) }, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(TextView(this@MainActivity).apply {
                text = "Copy"
                textSize = if (metrics.isCompact) 13.5f else 14.5f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(if (colors.isDark) Color.WHITE else Color.parseColor("#1D1D1F"))
                setPadding(dp(7), 0, 0, 0)
            })
            setOnClickListener {
                val t = viewModel.uiState.value.clipboardText
                if (t.isBlank()) toast("Nothing to copy yet")
                else { copyText(t); toast("Copied") }
            }
        }
        sendBtnIcon = ImageView(this).apply { setImageResource(R.drawable.ic_send); setColorFilter(Color.WHITE) }
        sendBtnLabel = TextView(this).apply {
            text = "Send to Device"
            textSize = if (metrics.isCompact) 13.5f else 14.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
            setPadding(dp(7), 0, 0, 0)
        }
        sendBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = sendGradientBg()
            isClickable = true
            isFocusable = true
            attachSoftPress()
            applyElevation(this, dpF(3f))
            addView(sendBtnIcon, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(sendBtnLabel)
            setOnClickListener { onSendClicked() }
        }
        btnRow.addView(copyBtn, LinearLayout.LayoutParams(0, btnH, 0.38f).apply { rightMargin = dp(8) })
        btnRow.addView(sendBtn, LinearLayout.LayoutParams(0, btnH, 0.62f))
        clipCard.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (metrics.isCompact) 10 else 13) })

        body.addView(clipCard, LinearLayout.LayoutParams(-1, -2))

        // Flexible spacer pushes the 4-tile dock gracefully to the bottom on tall phones
        body.addView(View(this).apply { minimumHeight = dp(if (metrics.isCompact) 10 else 16) }, LinearLayout.LayoutParams(1, 0, 1f))

        // 7. 4-Tile Quick Action Dock (exact match to target layout!)
        val dock = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dock.addView(quickTile(R.drawable.ic_nfc, "#1E78FF", "#E5F0FF", "Tap to Share", "(NFC)") {
            NfcTapActivity.launch(this, mode = if (isReceiveMode) "receive" else "send")
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })

        dock.addView(quickTile(R.drawable.ic_qr, "#9C42F4", "#F2E6FF", "Scan QR", "(Connect)") {
            startActivity(Intent(this, AddDeviceActivity::class.java).putExtra(AddDeviceActivity.EXTRA_AUTO_ACTION, "scan"))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })

        dock.addView(quickTile(R.drawable.ic_radar, "#10B981", "#DFF8EF", "Find Nearby", "Devices") {
            startActivity(Intent(this, AddDeviceActivity::class.java).putExtra(AddDeviceActivity.EXTRA_AUTO_ACTION, "nearby"))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })

        dock.addView(quickTile(R.drawable.ic_qr, "#5B6F8E", "#EBF0F6", "My QR", "(Receive)") {
            startActivity(Intent(this, AddDeviceActivity::class.java).putExtra(AddDeviceActivity.EXTRA_AUTO_ACTION, "show_qr"))
        }, LinearLayout.LayoutParams(0, -2, 1f))

        body.addView(dock, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(body)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return outer
    }

    private fun quickTile(
        iconRes: Int,
        tintHex: String,
        bgHex: String,
        line1: String,
        line2: String,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(if (metrics.isCompact) 8 else 12), dp(4), dp(if (metrics.isCompact) 7 else 11))
        background = frostedCardBg(dpF(18f))
        if (!colors.isDark) applyElevation(this, dpF(2.5f))
        isClickable = true
        isFocusable = true
        attachSoftPress()
        val iconTint = Color.parseColor(tintHex)
        val haloColor = if (colors.isDark) Color.argb(42, Color.red(iconTint), Color.green(iconTint), Color.blue(iconTint))
        else Color.parseColor(bgHex)
        addView(
            AppleUiComponents.iconBadge(this@MainActivity, iconRes, iconTint, haloColor, if (metrics.isCompact) 32 else 36, if (metrics.isCompact) 18 else 20),
        )
        addView(TextView(this@MainActivity).apply {
            text = line1
            textSize = if (metrics.isCompact) 9.8f else 10.5f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(0, dp(5), 0, 0)
        })
        addView(TextView(this@MainActivity).apply {
            text = line2
            textSize = if (metrics.isCompact) 9f else 9.5f
            gravity = Gravity.CENTER
            maxLines = 1
            setTextColor(colors.textSecondary)
        })
        setOnClickListener { onClick() }
    }

    private fun glassCircleButton(iconRes: Int, sizeDp: Int, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        background = ovalDrawable(
            fillColor = if (colors.isDark) Color.parseColor("#88232B3B") else Color.parseColor("#C8FFFFFF"),
            strokeColor = if (colors.isDark) Color.parseColor("#33FFFFFF") else Color.parseColor("#E6FFFFFF"),
            strokeWidthPx = 1,
        )
        if (!colors.isDark) applyElevation(this, dpF(2f))
        isClickable = true
        isFocusable = true
        attachSoftPress()
        addView(ImageView(this@MainActivity).apply {
            setImageResource(iconRes)
            setColorFilter(colors.textPrimary)
        }, LinearLayout.LayoutParams(dp(19), dp(19)))
        setOnClickListener { onClick() }
    }

    private fun frostedCardBg(radiusPx: Float) = roundedRect(
        fillColor = if (colors.isDark) Color.parseColor("#EB1C2230") else Color.parseColor("#F5FFFFFF"),
        radiusPx = radiusPx,
        strokeColor = if (colors.isDark) Color.parseColor("#2EFFFFFF") else Color.parseColor("#E6FFFFFF"),
        strokeWidthPx = 1,
    )

    private fun sendGradientBg() = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(Color.parseColor("#1485FF"), Color.parseColor("#5856D6")),
    ).apply { cornerRadius = dpF(99f) }

    private fun styleSegment() {
        val sendOn = !isReceiveMode
        sendSegBtn.background = if (sendOn) roundedRect(if (colors.isDark) Color.parseColor("#2A354D") else Color.WHITE, dpF(99f)) else null
        if (sendOn && !colors.isDark) applyElevation(sendSegBtn, dpF(2f)) else applyElevation(sendSegBtn, 0f)
        sendSegIcon.setColorFilter(if (sendOn) colors.primary else colors.textSecondary)
        sendSegLbl.setTextColor(if (sendOn) colors.primary else colors.textSecondary)

        recvSegBtn.background = if (!sendOn) roundedRect(if (colors.isDark) Color.parseColor("#2A354D") else Color.WHITE, dpF(99f)) else null
        if (!sendOn && !colors.isDark) applyElevation(recvSegBtn, dpF(2f)) else applyElevation(recvSegBtn, 0f)
        recvSegIcon.setColorFilter(if (!sendOn) colors.primary else colors.textSecondary)
        recvSegLbl.setTextColor(if (!sendOn) colors.primary else colors.textSecondary)
    }

    private fun showMoreMenu() {
        val autoLabel = if (ClipBridgePrefs.isAutoSendClip(this)) "Turn Off Auto Sync" else "Turn On Auto Sync"
        val items = arrayOf("Remote Dialer", "History", "Trusted Devices", "Settings", autoLabel, "Edge Sidebar", "Theme")
        AlertDialog.Builder(this)
            .setTitle("ClipBridge")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> startActivity(Intent(this, CallBridgeDialerActivity::class.java))
                    1 -> viewModel.selectTab(MainTab.HISTORY)
                    2 -> startActivity(Intent(this, TrustedDevicesActivity::class.java))
                    3 -> viewModel.selectTab(MainTab.SETTINGS)
                    4 -> {
                        val next = !ClipBridgePrefs.isAutoSendClip(this)
                        ClipBridgePrefs.setAutoSendClip(this, next)
                        toast(if (next) "Auto Sync ON" else "Auto Sync OFF")
                        refreshViewModel()
                    }
                    5 -> toggleFloatingSidebar()
                    6 -> showThemePicker()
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
        recent.forEach { options.add(it.take(36)) }

        AlertDialog.Builder(this)
            .setTitle("Choose clipboard item")
            .setItems(options.toTypedArray()) { _, idx ->
                var cursor = 0
                if (live.isNotBlank()) {
                    if (idx == 0) {
                        val cls = SmartClassifier.classify(live)
                        RecentClipStore.record(live, if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "clipboard", status = "Staged")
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
                    refreshViewModel()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- History Screen ---
    private fun buildHistoryScreen(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(10), dp(metrics.screenPadH), dp(8))
        }
        top.addView(TextView(this).apply {
            text = "‹ Back"; textSize = 16f; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.primary)
            setPadding(dp(4), dp(6), dp(12), dp(6)); attachSoftPress()
            setOnClickListener { viewModel.selectTab(MainTab.CONNECT) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(TextView(this).apply {
            text = "Clear"; textSize = 14f; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.danger)
            setPadding(dp(10), dp(6), dp(4), dp(6)); attachSoftPress()
            setOnClickListener { confirmClearHistory() }
        })
        root.addView(top)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(2), dp(metrics.screenPadH), dp(24))
        }
        content.addView(TextView(this).apply { text = "History"; textSize = metrics.titleSp + 5f; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.textPrimary) })
        historySubtitle = TextView(this).apply { text = "In memory only"; textSize = metrics.captionSp; setTextColor(colors.textSecondary); setPadding(0, dp(2), 0, dp(10)) }
        content.addView(historySubtitle)

        val searchBox = EditText(this).apply {
            hint = "Search clips, phone numbers, links…"
            inputType = InputType.TYPE_CLASS_TEXT; textSize = 14f; maxLines = 1
            setTextColor(colors.textPrimary); setHintTextColor(colors.textTertiary)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = frostedCardBg(dpF(12f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { viewModel.setHistoryQuery(s?.toString().orEmpty()) }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        content.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val filterScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipMap = mutableMapOf<HistoryFilter, TextView>()
        for (filter in HistoryFilter.values()) {
            val tv = TextView(this).apply {
                text = filter.label; textSize = 12f; typeface = AppleUiComponents.MEDIUM
                setPadding(dp(12), dp(6), dp(12), dp(6)); attachSoftPress()
                setOnClickListener { viewModel.setHistoryFilter(filter) }
            }
            chipMap[filter] = tv
            chipRow.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        }
        historyFilterChips = chipMap
        filterScroll.addView(chipRow)
        content.addView(filterScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        historyListContainer = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)
        content.addView(historyListContainer)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    // --- Settings Screen ---
    private fun buildSettingsScreen(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(10), dp(metrics.screenPadH), dp(8))
        }
        top.addView(TextView(this).apply {
            text = "‹ Back"; textSize = 16f; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.primary)
            setPadding(dp(4), dp(6), dp(12), dp(6)); attachSoftPress()
            setOnClickListener { viewModel.selectTab(MainTab.CONNECT) }
        })
        root.addView(top)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(2), dp(metrics.screenPadH), dp(28))
        }
        content.addView(TextView(this).apply { text = "Settings"; textSize = metrics.titleSp + 5f; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.textPrimary); setPadding(0, 0, 0, dp(10)) })

        content.addView(AppleUiComponents.sectionLabel(this, "Privacy & Sync", colors, metrics))
        val syncCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val rMode = AppleUiComponents.settingsToggleRow(
            this,
            "Receive-only mode",
            "Pause outgoing BT & NFC HCE; accept from Sender",
            ClipBridgePrefs.isReceiveMode(this),
            colors,
            metrics,
        ) { checked ->
            if (!suppressSwitchCallback) {
                val target = if (checked) DeviceMode.RECEIVE else DeviceMode.SEND
                ClipBridgePrefs.setDeviceMode(this, target)
                if (checked) ensureBtAndNotify { ClipBridgeService.startHost(this@MainActivity) }
                styleSegment()
                refreshViewModel()
            }
        }
        settingsReceiveModeSwitch = rMode.toggle
        val r1 = AppleUiComponents.settingsToggleRow(this, "Automatic clipboard sync", "Send eligible changes to trusted devices", ClipBridgePrefs.isAutoSendClip(this), colors, metrics) {
            if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoSendClip(this, it); refreshViewModel() }
        }
        settingsAutoSyncSwitch = r1.toggle
        val rSens = AppleUiComponents.settingsToggleRow(this, "Protect sensitive content", "Hold OTP, Wi-Fi & bank data locally", ClipBridgePrefs.isBlockSensitiveAutoSync(this), colors, metrics) {
            if (!suppressSwitchCallback) { ClipBridgePrefs.setBlockSensitiveAutoSync(this, it); refreshViewModel() }
        }
        settingsSensitiveSwitch = rSens.toggle
        val policyRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_shield, colors.warningTint, colors.warning, "Incoming clipboard policy", "Ask before applying", colors, metrics) { showIncomingPolicyPicker() }
        incomingPolicySub = policyRow.subtitleView
        val rCalls = AppleUiComponents.settingsToggleRow(this, "Capture Google Dialer calls", "Share dialed numbers automatically", ClipBridgePrefs.isAutoCaptureCalls(this), colors, metrics) {
            if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoCaptureCalls(this, it); refreshViewModel() }
        }
        settingsCallsSwitch = rCalls.toggle
        val rDial = AppleUiComponents.settingsToggleRow(this, "Auto-open dialer on receive", "Off by default (never dials automatically)", ClipBridgePrefs.isAutoOpenDialer(this), colors, metrics) {
            if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoOpenDialer(this, it); refreshViewModel() }
        }
        settingsDialerSwitch = rDial.toggle
        val rRec = AppleUiComponents.settingsToggleRow(this, "Auto-reconnect devices", "Restore authorized links", ClipBridgePrefs.isAutoReconnect(this), colors, metrics) {
            if (!suppressSwitchCallback) { ClipBridgePrefs.setAutoReconnect(this, it); refreshViewModel() }
        }
        settingsReconnectSwitch = rRec.toggle
        listOf(rMode.root, r1.root, rSens.root, policyRow.root, rCalls.root, rDial.root, rRec.root).forEachIndexed { i, v ->
            syncCard.addView(v)
            if (i < 6) syncCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(syncCard)

        content.addView(AppleUiComponents.sectionLabel(this, "Storage & Appearance", colors, metrics), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val storCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val retRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_history, colors.primaryTint, colors.primary, "History retention", "Memory only", colors, metrics) { showRetentionPicker() }
        retentionRowSub = retRow.subtitleView
        val themeRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_settings, colors.surfaceSecondary, colors.textPrimary, "Theme", "System", colors, metrics) { showThemePicker() }
        themeRowSub = themeRow.subtitleView
        storCard.addView(retRow.root); storCard.addView(AppleUiComponents.divider(this, colors, 42)); storCard.addView(themeRow.root)
        content.addView(storCard)

        content.addView(AppleUiComponents.sectionLabel(this, "Identity & Transports", colors, metrics), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val idCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val idRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_shield, colors.successTint, colors.success, "This device", "Tap to rename", colors, metrics) { showRenameDeviceDialog() }
        identityRowSub = idRow.subtitleView
        idCard.addView(idRow.root); idCard.addView(AppleUiComponents.divider(this, colors))
        transportsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        idCard.addView(transportsContainer)
        content.addView(idCard)

        content.addView(AppleUiComponents.sectionLabel(this, "Remote SIM Calling (Watch Mode)", colors, metrics), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val callCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val rIntercept = AppleUiComponents.settingsToggleRow(
            this,
            "Transfer call to ${currentCallTargetName()}",
            "Dial from this phone → ring out on ${currentCallTargetName()}'s SIM",
            ClipBridgePrefs.isRemoteDialInterceptEnabled(this),
            colors,
            metrics,
        ) { checked ->
            if (!suppressSwitchCallback) {
                ClipBridgePrefs.setRemoteDialInterceptEnabled(this, checked)
                if (checked && Build.VERSION.SDK_INT in 23..28 &&
                    checkSelfPermission(Manifest.permission.PROCESS_OUTGOING_CALLS) != PackageManager.PERMISSION_GRANTED
                ) {
                    @Suppress("DEPRECATION")
                    requestPermissions(arrayOf(Manifest.permission.PROCESS_OUTGOING_CALLS), REQUEST_PERMS)
                }
                toast(if (checked) "Transfer call to ${currentCallTargetName()} ON" else "Call transfer OFF")
            }
        }
        settingsRemoteInterceptSwitch = rIntercept.toggle
        remoteInterceptTitleView = rIntercept.titleView
        val targetRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_bt_connected, colors.primaryTint, colors.primary,
            "Call target phone", currentCallTargetName(), colors, metrics,
        ) {
            showCallTargetPicker()
        }
        remoteTargetSub = targetRow.subtitleView
        val rInstant = AppleUiComponents.settingsToggleRow(
            this,
            "Instant call transfer",
            "Skip 1-second cancel countdown when riding",
            ClipBridgePrefs.isRemoteDialInstant(this),
            colors,
            metrics,
        ) { checked ->
            if (!suppressSwitchCallback) ClipBridgePrefs.setRemoteDialInstant(this, checked)
        }
        settingsRemoteInstantSwitch = rInstant.toggle
        val rHost = AppleUiComponents.settingsToggleRow(
            this,
            "Allow Remote SIM Calls",
            "Let trusted paired devices place calls using this phone's SIM",
            ClipBridgePrefs.isRemoteDialHostEnabled(this),
            colors,
            metrics,
        ) { checked ->
            if (!suppressSwitchCallback) {
                ClipBridgePrefs.setRemoteDialHostEnabled(this, checked)
                if (checked && Build.VERSION.SDK_INT >= 23) {
                    val req = mutableListOf<String>()
                    if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) req.add(Manifest.permission.CALL_PHONE)
                    if (Build.VERSION.SDK_INT >= 26 && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) req.add(Manifest.permission.ANSWER_PHONE_CALLS)
                    if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) req.add(Manifest.permission.READ_PHONE_STATE)
                    if (req.isNotEmpty()) requestPermissions(req.toTypedArray(), REQUEST_PERMS)
                }
                toast(if (checked) "This phone can now place remote SIM calls" else "Remote SIM calling disabled")
            }
        }
        settingsRemoteHostSwitch = rHost.toggle
        val simSlotRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_phone, colors.successTint, colors.success,
            "Preferred SIM slot", simSlotLabel(ClipBridgePrefs.getRemoteDialSimSlot(this)), colors, metrics,
        ) {
            showSimSlotPicker()
        }
        remoteSimSlotSub = simSlotRow.subtitleView
        val openDialerRow = AppleUiComponents.settingsActionRow(
            this, R.drawable.ic_phone, colors.primaryTint, colors.primary,
            "Open Remote Dialer", "Keypad, Recents, Contacts & Default Dialer", colors, metrics,
        ) {
            startActivity(Intent(this, CallBridgeDialerActivity::class.java))
        }
        listOf(rIntercept.root, targetRow.root, rInstant.root, rHost.root, simSlotRow.root, openDialerRow.root).forEachIndexed { i, v ->
            callCard.addView(v)
            if (i < 5) callCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(callCard)
        content.addView(TextView(this).apply {
            text = "Works between any authorized paired phones. You can keep your stock dialer on any device — share/copy a number or open Clipy Dialer anytime."
            textSize = 11f
            setTextColor(colors.textTertiary)
            setPadding(dp(4), dp(5), dp(4), 0)
        })

        content.addView(AppleUiComponents.sectionLabel(this, "NFC & System", colors, metrics), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val sysCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 2)
        val rn = AppleUiComponents.settingsToggleRow(this, "NFC tap sharing (HCE)", "Share staged item by tapping backs", ClipBridgePrefs.isNfcShareEnabled(this), colors, metrics) {
            if (!suppressSwitchCallback) { ClipBridgePrefs.setNfcShareEnabled(this, it); refreshViewModel() }
        }
        settingsNfcSwitch = rn.toggle
        val modeRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_nfc, colors.primaryTint, colors.primary, "NFC payload mode", "Copy text", colors, metrics) {
            val next = if (ClipBridgePrefs.getNfcPayloadMode(this) == ClipBridgePrefs.NFC_MODE_TEL) ClipBridgePrefs.NFC_MODE_TEXT else ClipBridgePrefs.NFC_MODE_TEL
            ClipBridgePrefs.setNfcPayloadMode(this, next); refreshViewModel()
        }
        nfcModeRowSub = modeRow.subtitleView
        val oRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_bubble, colors.primaryTint, colors.primary, "Edge sidebar overlay", "Off", colors, metrics) { toggleFloatingSidebar() }
        overlayRowSub = oRow.subtitleView
        val pRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_check_circle, colors.successTint, colors.success, "Permissions", "Bluetooth, Calls & Notifications", colors, metrics) { requestAllNeededPermissions() }
        permsRowSub = pRow.subtitleView
        val bRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_battery, colors.warningTint, colors.warning, "Battery optimization", "Keep Bluetooth connected", colors, metrics) { requestIgnoreBatteryOptimization() }
        batteryRowSub = bRow.subtitleView
        val aRow = AppleUiComponents.settingsActionRow(this, R.drawable.ic_phone, colors.surfaceSecondary, colors.textSecondary, "Dialer Accessibility", "Optional capture across Android dialers", colors, metrics) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        listOf(rn.root, modeRow.root, oRow.root, pRow.root, bRow.root, aRow.root).forEachIndexed { i, v ->
            sysCard.addView(v)
            if (i < 5) sysCard.addView(AppleUiComponents.divider(this, colors))
        }
        content.addView(sysCard)

        content.addView(AppleUiComponents.sectionLabel(this, "Activity Log (Metadata Only)", colors, metrics), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val logCard = AppleUiComponents.groupedCard(this, colors, metrics)
        logView = TextView(this).apply { text = "Ready — no clipboard content is ever logged."; textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE; setTextColor(colors.textSecondary) }
        logCard.addView(logView)
        content.addView(logCard)

        content.addView(TextView(this).apply { text = "ClipBridge v4.9.3 · Your Clipboard. Everywhere."; textSize = 11.5f; gravity = Gravity.CENTER; setTextColor(colors.textTertiary); setPadding(0, dp(14), 0, dp(8)) })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun render(state: ClipBridgeUiState) {
        if (!::homeView.isInitialized) return

        homeView.visibility = if (state.activeTab == MainTab.CONNECT) View.VISIBLE else View.GONE
        historyView.visibility = if (state.activeTab == MainTab.HISTORY) View.VISIBLE else View.GONE
        settingsView.visibility = if (state.activeTab == MainTab.SETTINGS) View.VISIBLE else View.GONE

        val firstTrusted = state.trustedDevices.firstOrNull()
        val connected = state.connectionPhase == ConnectionPhase.CONNECTED
        val pendingPeer = state.connectedPeers.firstOrNull { it.trustStatus == com.clipbridge.app.core.TrustStatus.PENDING }
        val discovering = state.connectionPhase == ConnectionPhase.HOSTING || state.connectionPhase == ConnectionPhase.CONNECTING
        val peerLabel = when {
            connected -> state.peerName ?: "Connected"
            firstTrusted != null -> firstTrusted.deviceName
            else -> "Add Device"
        }
        val peerBadge = when {
            pendingPeer != null -> "Approve"
            connected -> "Connected"
            discovering -> "Searching"
            firstTrusted != null -> "Nearby"
            else -> "Tap to pair"
        }
        val recv = state.deviceMode == DeviceMode.RECEIVE
        styleSegment()
        val localAvatar = try { DeviceIdentity.get(this).avatarKey } catch (_: Throwable) { "blue" }
        val activePeerId = state.connectedPeers.firstOrNull()?.deviceId ?: firstTrusted?.deviceId
        val peerAvatar = state.connectedPeers.firstOrNull()?.avatar?.takeIf { it.isNotBlank() }
            ?: ClipBridgePrefs.getPeerAvatar(this, activePeerId)
            ?: "lavender"
        stageView.updateState(
            dark = colors.isDark,
            localDeviceName = state.localDeviceName,
            peerDeviceName = peerLabel,
            peerBadgeLabel = peerBadge,
            isConnected = connected && pendingPeer == null,
            isDiscovering = discovering || pendingPeer != null,
            isReceiveMode = recv,
            localAvatar = localAvatar,
            peerAvatar = peerAvatar,
        )

        heroTitle.text = when {
            state.connectionPhase == ConnectionPhase.BT_OFF -> "Bluetooth Is Off"
            pendingPeer != null -> "Approval Needed"
            connected && recv -> "Receive Mode Active"
            connected -> "Send Mode Active"
            recv -> "Waiting to Receive"
            discovering -> "Connecting…"
            else -> "Ready to Share"
        }
        heroSub.text = when {
            state.connectionPhase == ConnectionPhase.BT_OFF -> "Turn on Bluetooth to connect your devices"
            pendingPeer != null -> "Tap Trust above to approve ${pendingPeer.deviceName}"
            recv -> "Receive only · outgoing BT & NFC sending paused"
            connected -> state.statusDetail
            else -> "Sender only · tap Send or NFC to share out"
        }
        if (state.sendSuccessTick <= lastRenderedSendTick || state.sendSuccessTick == 0L) {
            if (recv) {
                sendBtn.background = roundedRect(colors.surfaceSecondary, dpF(99f))
                sendBtnLabel.text = "Switch to Send"
                sendBtnLabel.setTextColor(colors.primary)
                sendBtnIcon.setImageResource(R.drawable.ic_send)
                sendBtnIcon.setColorFilter(colors.primary)
            } else {
                sendBtn.background = sendGradientBg()
                sendBtnLabel.text = "Send to Device"
                sendBtnLabel.setTextColor(Color.WHITE)
                sendBtnIcon.setImageResource(R.drawable.ic_send)
                sendBtnIcon.setColorFilter(Color.WHITE)
            }
        }

        // Clipboard card
        if (state.clipboardDisplay.isBlank()) {
            clipPreviewText.text = "Tap to paste or type"
            clipPreviewText.setTextColor(colors.textTertiary)
            clipTypeIcon.setImageResource(R.drawable.ic_copy)
            clipTypeIcon.setColorFilter(colors.textTertiary)
            detectedPill.visibility = View.GONE
        } else {
            val isSens = state.clipboardSensitivity != Sensitivity.NORMAL
            clipPreviewText.text = if (isSens) SmartClassifier.maskIfSensitive(state.clipboardDisplay, state.clipboardSensitivity, true) else state.clipboardDisplay
            clipPreviewText.setTextColor(colors.textPrimary)
            val iconRes = when (state.clipboardContentType) {
                ContentType.PHONE -> R.drawable.ic_phone
                ContentType.URL -> R.drawable.ic_share_nav
                ContentType.OTP, ContentType.WIFI_PASSWORD, ContentType.BANK_ACCOUNT -> R.drawable.ic_shield
                else -> R.drawable.ic_copy
            }
            clipTypeIcon.setImageResource(iconRes)
            clipTypeIcon.setColorFilter(if (isSens) colors.warning else colors.textSecondary)
            val niceType = state.clipboardContentType.name.lowercase().replace("_", " ").replaceFirstChar { it.uppercase() }
            detectedPill.text = "Detected: $niceType"
            detectedPill.setTextColor(if (isSens) colors.warning else colors.textSecondary)
            detectedPill.visibility = View.VISIBLE
        }

        if (state.sendSuccessTick > lastRenderedSendTick && state.sendSuccessTick != 0L) {
            lastRenderedSendTick = state.sendSuccessTick
            mainHandler.removeCallbacks(resetSendBtnRunnable)
            sendBtn.background = roundedRect(colors.success, dpF(99f))
            sendBtnLabel.text = "Sent"
            sendBtnIcon.setImageResource(R.drawable.ic_check_circle)
            mainHandler.postDelayed(resetSendBtnRunnable, 1400L)
        }

        // Pending approvals banner
        pendingBannerWrap.removeAllViews()
        if (state.pendingApprovals.isNotEmpty()) {
            pendingBannerWrap.visibility = View.VISIBLE
            state.pendingApprovals.forEach { req ->
                val c = AppleUiComponents.groupedCard(this, colors, metrics)
                c.addView(TextView(this).apply { text = "Approve ${req.deviceName}?"; textSize = 14.5f; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.textPrimary) })
                c.addView(TextView(this).apply { text = "ID: ${req.fingerprint}"; textSize = 11.5f; setTextColor(colors.textSecondary) })
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(AppleUiComponents.primaryButton(this, "Trust", colors, metrics, heightDp = 36) {
                    DeviceRegistry.trustDevice(this, req)
                    ClipBridgeService.markPeerTrusted(this, req.deviceId)
                    toast("Approved ${req.deviceName}")
                    refreshViewModel()
                }, LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(8) })
                row.addView(AppleUiComponents.secondaryButton(this, "Reject", colors, metrics, heightDp = 36, tintColor = colors.danger, bgColor = colors.dangerTint) { DeviceRegistry.revokeDevice(this, req.deviceId); refreshViewModel() }, LinearLayout.LayoutParams(0, dp(36), 1f))
                c.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                pendingBannerWrap.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        } else pendingBannerWrap.visibility = View.GONE

        // History list & filters
        historyFilterChips.forEach { (f, tv) ->
            val sel = f == state.historyFilter
            tv.setTextColor(if (sel) colors.onPrimary else colors.textSecondary)
            tv.background = roundedRect(if (sel) colors.primary else colors.surfaceSecondary, dpF(99f))
        }
        historySubtitle.text = "${state.historyRetention.label} · ${state.filteredHistory.size} items"
        populateHistory(state.filteredHistory)

        // Settings sync
        suppressSwitchCallback = true
        settingsReceiveModeSwitch.isChecked = state.deviceMode == DeviceMode.RECEIVE
        settingsAutoSyncSwitch.isChecked = state.autoSyncClipboard
        settingsSensitiveSwitch.isChecked = state.blockSensitiveAutoSync
        settingsCallsSwitch.isChecked = state.autoCaptureCalls
        settingsDialerSwitch.isChecked = state.autoOpenDialer
        settingsReconnectSwitch.isChecked = state.autoReconnect
        settingsNfcSwitch.isChecked = state.nfcShareEnabled
        settingsRemoteInterceptSwitch.isChecked = ClipBridgePrefs.isRemoteDialInterceptEnabled(this)
        val tName = currentCallTargetName()
        remoteInterceptTitleView.text = "Transfer call to $tName"
        remoteTargetSub.text = tName
        settingsRemoteInstantSwitch.isChecked = ClipBridgePrefs.isRemoteDialInstant(this)
        settingsRemoteHostSwitch.isChecked = ClipBridgePrefs.isRemoteDialHostEnabled(this)
        remoteSimSlotSub.text = simSlotLabel(ClipBridgePrefs.getRemoteDialSimSlot(this))
        suppressSwitchCallback = false

        incomingPolicySub.text = when (state.incomingPolicy) {
            IncomingClipboardPolicy.AUTO_APPLY -> "Apply automatically"
            IncomingClipboardPolicy.HISTORY_ONLY -> "Save to history only"
            IncomingClipboardPolicy.ASK_BEFORE_APPLY -> "Ask before applying"
        }
        retentionRowSub.text = state.historyRetention.label
        themeRowSub.text = state.themeMode.name.lowercase().replaceFirstChar { it.uppercase() }
        identityRowSub.text = "${state.localDeviceName} · fp ${state.localFingerprint.ifBlank { "—" }}"
        nfcModeRowSub.text = if (state.nfcTelMode) "tel: Dial (with ClipBridge MIME)" else "Copy text (ClipBridge MIME)"
        overlayRowSub.text = when { !state.canDrawOverlay -> "Permission required"; state.overlayRunning -> "Active"; else -> "Off" }
        permsRowSub.text = if (state.hasRuntimePerms) "All required permissions granted" else "Tap to grant permissions"
        batteryRowSub.text = if (state.ignoringBattery) "Unrestricted (protected)" else "Tap to disable optimization"
        if (state.logLines.isNotEmpty()) logView.text = state.logLines.joinToString("\n")

        transportsContainer.removeAllViews()
        state.transports.forEachIndexed { idx, t ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, dp(7)) }
            row.addView(View(this).apply { background = ovalDrawable(if (t.available) colors.success else colors.textTertiary) }, LinearLayout.LayoutParams(dp(8), dp(8)))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
            col.addView(TextView(this).apply { text = t.displayName; textSize = 13f; setTextColor(colors.textPrimary) })
            col.addView(TextView(this).apply { text = t.statusNote; textSize = 11f; setTextColor(colors.textSecondary) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            transportsContainer.addView(row)
            if (idx < state.transports.lastIndex) transportsContainer.addView(AppleUiComponents.divider(this, colors, 18))
        }
    }

    private fun populateHistory(items: List<TransferItemUi>) {
        historyListContainer.removeAllViews()
        if (items.isEmpty()) {
            historyListContainer.addView(TextView(this).apply {
                text = "No matching items"; textSize = 13.5f; gravity = Gravity.CENTER; setTextColor(colors.textSecondary); setPadding(dp(8), dp(24), dp(8), dp(24))
            })
            return
        }
        items.forEachIndexed { idx, ui ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(10), dp(2), dp(10))
                isClickable = true; attachSoftPress()
                setOnClickListener { copyText(ui.raw.text); RecentClipStore.selectedForNfc = ui.raw; toast("Copied"); refreshViewModel() }
            }
            val isSens = ui.sensitivity != Sensitivity.NORMAL
            val (iconRes, tint, bg) = when {
                isSens -> Triple(R.drawable.ic_shield, colors.warning, colors.warningTint)
                ui.isIncoming -> Triple(R.drawable.ic_copy, colors.success, colors.successTint)
                else -> Triple(R.drawable.ic_send, colors.primary, colors.primaryTint)
            }
            row.addView(AppleUiComponents.iconBadge(this, iconRes, tint, bg, 32, 16))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(8), 0) }
            col.addView(TextView(this).apply { text = ui.displayText; textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; typeface = AppleUiComponents.MEDIUM; setTextColor(colors.textPrimary) })
            col.addView(TextView(this).apply { text = "${if (ui.isIncoming) "↓" else "↑"} ${ui.statusLabel} · ${ui.timeLabel}"; textSize = 11.5f; setTextColor(colors.textSecondary) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(AppleUiComponents.compactIconCircle(this, R.drawable.ic_send, colors.primary, colors.primaryTint, 30) {
                sendWithDestinationChoice(ui.raw.text, ui.raw.type, ui.raw.eventId)
            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(4) })
            row.addView(TextView(this).apply {
                text = "✕"; textSize = 12f; gravity = Gravity.CENTER; setTextColor(colors.danger); background = ovalDrawable(colors.dangerTint); attachSoftPress()
                setOnClickListener { RecentClipStore.deleteItem(ui.raw); refreshViewModel() }
            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(5) })
            historyListContainer.addView(row)
            if (idx < items.lastIndex) historyListContainer.addView(AppleUiComponents.divider(this, colors, 42))
        }
    }

    private fun onSendClicked() {
        if (isReceiveMode) {
            val payload = viewModel.uiState.value.clipboardText
            AlertDialog.Builder(this)
                .setTitle("Receive Mode is ON")
                .setMessage("This phone will only receive right now so NFC & Bluetooth don't collide. Switch to Send Mode?")
                .setPositiveButton(if (payload.isNotBlank()) "Switch & Send" else "Switch to Send") { _, _ ->
                    ClipBridgePrefs.setDeviceMode(this, DeviceMode.SEND)
                    styleSegment()
                    refreshViewModel()
                    if (payload.isNotBlank()) onSendClicked()
                }
                .setNegativeButton("Stay Receiving", null)
                .show()
            return
        }
        val payload = viewModel.uiState.value.clipboardText
        if (payload.isBlank()) {
            showEditClipDialog()
            return
        }
        val cls = SmartClassifier.classify(payload)
        val clean = if (cls.contentType == ContentType.PHONE) SmartClassifier.normalizePhoneNumber(payload) else payload
        val type = if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
        val entry = RecentClipStore.record(clean, type, "manual", status = if (ClipBridgeService.isConnected) "Sent" else "Queued")
        sendWithDestinationChoice(clean, type, entry?.eventId ?: java.util.UUID.randomUUID().toString())
    }

    private fun sendWithDestinationChoice(text: String, type: String, eventId: String) {
        if (isReceiveMode) {
            AlertDialog.Builder(this)
                .setTitle("Receive Mode is ON")
                .setMessage("Switch to Send Mode to resend this item?")
                .setPositiveButton("Switch & Send") { _, _ ->
                    ClipBridgePrefs.setDeviceMode(this, DeviceMode.SEND)
                    styleSegment()
                    refreshViewModel()
                    sendWithDestinationChoice(text, type, eventId)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val peers = ClipBridgeService.connectedPeers.values.toList()
        if (peers.isEmpty()) {
            val trusted = DeviceRegistry.getTrustedDevices(this)
            if (trusted.isEmpty()) {
                startActivity(Intent(this, AddDeviceActivity::class.java))
                toast("Connect a device first")
                return
            }
            ClipBridgeService.sendPayload(this, text, type, null, eventId)
            trusted.firstOrNull()?.let { ClipBridgeService.connectToPeerByIdentity(this, it.deviceId, it.deviceName, it.btAddress.orEmpty()) }
            viewModel.markSendSuccess("Queued")
            toast("Queued — reconnecting…")
            refreshViewModel()
            return
        }
        if (peers.size == 1) {
            ClipBridgeService.sendPayload(this, text, type, listOf(peers.first().deviceId), eventId)
            viewModel.markSendSuccess("Sent")
            refreshViewModel()
            return
        }
        val labels = (listOf("All connected (${peers.size} devices)") + peers.map { it.deviceName }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Send to")
            .setItems(labels) { _, which ->
                val targets = if (which == 0) null else listOf(peers[which - 1].deviceId)
                ClipBridgeService.sendPayload(this, text, type, targets, eventId)
                viewModel.markSendSuccess("Sent")
                refreshViewModel()
            }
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
            toast("Pair and trust a phone first")
            startActivity(Intent(this, AddDeviceActivity::class.java))
            return
        }
        val names = trusted.map { "${DeviceAvatar.peerDefault(ClipBridgePrefs.getPeerAvatar(this, it.deviceId)).glyph}  ${it.deviceName}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Transfer calls to")
            .setItems(names) { _, i ->
                val chosen = trusted[i]
                ClipBridgePrefs.setRemoteDialTarget(this, chosen.deviceId, chosen.deviceName)
                ClipBridgePrefs.setRemoteDialInterceptEnabled(this, true)
                toast("Calls will transfer to ${chosen.deviceName}")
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
            .setTitle("SIM card for remote calls")
            .setItems(labels) { _, i ->
                ClipBridgePrefs.setRemoteDialSimSlot(this, slots[i])
                remoteSimSlotSub.text = simSlotLabel(slots[i])
            }
            .show()
    }

    private fun showIncomingPolicyPicker() {
        val vals = arrayOf(IncomingClipboardPolicy.ASK_BEFORE_APPLY, IncomingClipboardPolicy.AUTO_APPLY, IncomingClipboardPolicy.HISTORY_ONLY)
        AlertDialog.Builder(this)
            .setTitle("Incoming clipboard policy")
            .setItems(arrayOf("Ask before applying", "Apply automatically", "Save to history only")) { _, i ->
                ClipBridgePrefs.setIncomingPolicy(this, vals[i]); refreshViewModel()
            }.show()
    }

    private fun showRetentionPicker() {
        val modes = HistoryRetention.values()
        AlertDialog.Builder(this).setTitle("History retention").setItems(modes.map { it.label }.toTypedArray()) { _, i ->
            RecentClipStore.applyRetention(this, modes[i]); refreshViewModel()
        }.show()
    }

    private fun showThemePicker() {
        val modes = ThemeMode.values()
        AlertDialog.Builder(this).setTitle("Appearance").setItems(arrayOf("System default", "Light", "Dark")) { _, i ->
            ClipBridgePrefs.setThemeMode(this, modes[i]); buildScreen(); render(viewModel.uiState.value); refreshViewModel()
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
            hint = "Device name (e.g. Work Phone, My Tablet)"
            setText(me.deviceName)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedRect(colors.surfaceSecondary, dpF(12f))
        }
        wrap.addView(input, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        wrap.addView(TextView(this).apply {
            text = "Choose avatar"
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
                    textSize = 22f
                    gravity = Gravity.CENTER
                    isClickable = true
                    attachSoftPress()
                    setOnClickListener {
                        pickedAvatar = preset.key
                        styleCells()
                    }
                }
                cellViews.add(preset.key to cell)
                row.addView(cell, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(dp(7), dp(5), dp(7), dp(5)) })
            }
            wrap.addView(row)
        }
        styleCells()

        AlertDialog.Builder(this)
            .setTitle("Device Name & Avatar")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                DeviceIdentity.setDeviceName(this, input.text.toString())
                DeviceIdentity.setAvatarKey(this, pickedAvatar)
                ClipBridgeService.broadcastProfileUpdate(this)
                toast("Profile updated")
                refreshViewModel()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this).setTitle("Clear all history?").setMessage("Removes all saved clipboard items from this device.")
            .setPositiveButton("Clear") { _, _ -> RecentClipStore.clear(); refreshViewModel(); toast("History cleared") }
            .setNegativeButton("Cancel", null).show()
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
            if (!viewModel.uiState.value.ignoringBattery) startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:$packageName") })
            else toast("Already unrestricted")
        } catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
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
            val trace = f.readText(); f.delete()
            AlertDialog.Builder(this).setTitle("Previous Crash Report").setMessage(trace.take(1500))
                .setPositiveButton("Copy") { _, _ -> copyText(trace) }.setNegativeButton("Close", null).show()
        } catch (_: Throwable) {}
    }

    private fun requestAllNeededPermissions() {
        if (Build.VERSION.SDK_INT < 23) return
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT < 29) { @Suppress("DEPRECATION") perms.add(Manifest.permission.PROCESS_OUTGOING_CALLS) }
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) toast("All required permissions granted") else requestPermissions(missing.toTypedArray(), REQUEST_PERMS)
    }

    private fun ensureBtAndNotify(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestAllNeededPermissions(); toast("Grant Nearby devices permission first"); return
        }
        if (bluetooth?.isEnabled != true) { toast("Turn Bluetooth ON first"); return }
        action()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults); refreshViewModel()
    }

    private fun copyText(text: String) { try { clipboard.setPrimaryClip(ClipData.newPlainText("ClipBridge", text)) } catch (_: Exception) {} }
    private fun readClipboard(): String = try { if (clipboard.hasPrimaryClip()) clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "" else "" } catch (_: Exception) { "" }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
