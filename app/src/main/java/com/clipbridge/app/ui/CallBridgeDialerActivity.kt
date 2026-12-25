package com.clipbridge.app.ui

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.TelecomManager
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.ClipBridgeInCallService
import com.clipbridge.app.ClipBridgePrefs
import com.clipbridge.app.ClipBridgeService
import com.clipbridge.app.R
import com.clipbridge.app.RecentClipStore
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.DeviceAvatar
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.RemoteCallPolicy
import com.clipbridge.app.core.SmartClassifier
import kotlin.concurrent.thread

/**
 * Reference-inspired Phone Dialer for ClipBridge (Light, Dark & System themes).
 *   - Clean header ("Phone" + connection chip + Search + Settings menu)
 *   - Top pill tabs: Keypad | Recents | Contacts (airy, zero double-bar clutter)
 *   - Centered typed number + backspace + live Smart Suggestions card
 *   - Minimal borderless 3x4 keypad with generous whitespace
 *   - Plain-English "Calling via: [Device]" selector + prominent Call capsule
 *   - Instant fallback "This phone" button so user can dial locally anytime
 *   - Zero hardcoded device names; full Default Phone App support preserved
 */
class CallBridgeDialerActivity : Activity() {

    companion object {
        const val EXTRA_REMOTE_STARTED_NUMBER = "remote_started_number"
        const val EXTRA_ADD_CALL = "add_call_mode"
        private const val REQ_CONTACTS = 801
        private const val REQ_DEFAULT_DIALER = 802
        private const val REQ_CALL_PERMS = 803
    }

    private enum class DialerTab { KEYPAD, RECENTS, CONTACTS }

    private data class ContactEntry(val name: String, val number: String)

    private lateinit var colors: AppColors
    private lateinit var metrics: LayoutMetrics
    private val handler = Handler(Looper.getMainLooper())

    private var activeTab = DialerTab.KEYPAD
    private var digits = StringBuilder()
    private var addCallMode = false
    private var autoDispatchRunnable: Runnable? = null
    private var autoHideEndedRunnable: Runnable? = null
    private var allContacts: List<ContactEntry> = emptyList()
    private var contactQuery: String = ""

    // Chrome
    private lateinit var statusPill: TextView
    private lateinit var liveCard: LinearLayout
    private lateinit var liveHeadline: TextView
    private lateinit var liveDetail: TextView
    private lateinit var liveEndBtn: LinearLayout

    // Tabs
    private lateinit var keypadPane: LinearLayout
    private lateinit var recentsPane: LinearLayout
    private lateinit var contactsPane: LinearLayout
    private lateinit var tabPills: Map<DialerTab, TextView>

    // Keypad widgets
    private lateinit var numberDisplay: TextView
    private lateinit var backspaceBtn: TextView
    private lateinit var addContactChip: TextView
    private lateinit var suggestionSection: LinearLayout
    private lateinit var suggestionCard: LinearLayout
    private lateinit var suggestionInitial: TextView
    private lateinit var suggestionName: TextView
    private lateinit var suggestionNumber: TextView
    private lateinit var targetChip: TextView
    private lateinit var localCallBtn: TextView
    private lateinit var primaryCallBtn: LinearLayout
    private lateinit var primaryCallBtnLabel: TextView

    // Recents & Contacts widgets
    private lateinit var recentsWrap: LinearLayout
    private lateinit var contactsWrap: LinearLayout
    private var contactSearchBox: EditText? = null

    private val dialUiListener: () -> Unit = {
        runOnUiThread { renderStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Clipy)
        super.onCreate(savedInstanceState)
        colors = AppColors.of(this)
        metrics = LayoutMetrics.of(this)
        buildUi()
        handleIncomingIntent(intent)
        if (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            preloadContactsSilently()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        ClipBridgeService.setDialUiListener(dialUiListener)
        if (!ClipBridgeService.isConnected && ClipBridgePrefs.isAutoReconnect(this)) {
            try {
                ClipBridgeService.startHost(this)
                if (!ClipBridgePrefs.isRemoteDialHostEnabled(this)) {
                    val first = DeviceRegistry.getTrustedDevices(this).firstOrNull()
                    if (first != null) {
                        ClipBridgeService.connectToPeerByIdentity(this, first.deviceId, first.deviceName, first.btAddress.orEmpty())
                    }
                }
            } catch (_: Throwable) {}
        }
        renderStatus()
        updateSmartSuggestion()
        renderRecents()
        if (activeTab == DialerTab.CONTACTS) loadContactsAsync()
    }

    override fun onPause() {
        ClipBridgeService.setDialUiListener(null)
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoDispatch()
        autoHideEndedRunnable?.let { handler.removeCallbacks(it) }
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        addCallMode = intent.getBooleanExtra(EXTRA_ADD_CALL, false)
        if (addCallMode) {
            selectTab(DialerTab.KEYPAD)
            showLiveCard("Add a call", "Dial a 2nd number to merge with your active call", showEnd = false)
            return
        }
        val alreadyStarted = intent.getStringExtra(EXTRA_REMOTE_STARTED_NUMBER)
        if (!alreadyStarted.isNullOrBlank()) {
            digits.clear()
            digits.append(alreadyStarted)
            updateNumberDisplay()
            selectTab(DialerTab.KEYPAD)
            showLiveCard("Calling on ${targetPhoneName()}", ClipBridgeService.lastDialStatus.ifBlank { "Dialing on your paired phone…" }, showEnd = true)
            return
        }
        val uriData = intent.data
        if (uriData != null && uriData.scheme.equals("tel", ignoreCase = true)) {
            val clean = RemoteCallPolicy.sanitizeDialNumber(uriData.schemeSpecificPart.orEmpty())
            if (clean != null) {
                digits.clear()
                digits.append(clean)
                updateNumberDisplay()
                selectTab(DialerTab.KEYPAD)
                if (ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()) {
                    scheduleRemoteTransfer(clean)
                } else {
                    showLiveCard(
                        "Other phone not connected",
                        "Connect your paired phone in ClipBridge, or tap 'This phone' below.",
                        showEnd = false,
                    )
                }
            }
        }
    }

    private fun scheduleRemoteTransfer(cleanNumber: String) {
        cancelAutoDispatch()
        val peer = targetPhoneName()
        if (ClipBridgePrefs.isRemoteDialInstant(this)) {
            ClipBridgeService.sendRemoteDial(this, cleanNumber)
            showLiveCard("Calling on $peer…", "Sent securely over Bluetooth", showEnd = true)
            return
        }
        showLiveCard("Calling on $peer in 1s…", "Tap 'This phone' or Dismiss to cancel", showEnd = false)
        val r = Runnable {
            ClipBridgeService.sendRemoteDial(this, cleanNumber)
            showLiveCard("Calling on $peer…", "Waiting for phone to dial…", showEnd = true)
        }
        autoDispatchRunnable = r
        handler.postDelayed(r, 1100L)
    }

    private fun cancelAutoDispatch() {
        autoDispatchRunnable?.let { handler.removeCallbacks(it) }
        autoDispatchRunnable = null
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

        // Clean reference header: "Phone" + live status chip | Search | More menu
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(10), dp(metrics.screenPadH), dp(8))
        }
        topBar.addView(TextView(this).apply {
            text = "Phone"
            textSize = if (metrics.isCompact) 22f else 25f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        statusPill = TextView(this).apply {
            textSize = 11.5f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(4), dp(10), dp(4))
            isClickable = true
            isFocusable = true
            contentDescription = "Phone connection status"
            setOnClickListener { showConnectionSheet() }
        }
        topBar.addView(statusPill, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_link_chain, colors.textPrimary, Color.TRANSPARENT, 36, "Connect & paired devices") {
                showConnectionSheet()
            },
        )
        topBar.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_settings, colors.textPrimary, Color.TRANSPARENT, 36, "Phone Call Sharing") {
                showCallSettingsSheet()
            },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { leftMargin = dp(2) },
        )
        topBar.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_more_horiz, colors.textPrimary, Color.TRANSPARENT, 36, "More options") {
                showMoreDialerMenu()
            },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { leftMargin = dp(2) },
        )
        shell.addView(topBar)

        // Reference top pill tabs: Keypad | Recents | Contacts
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(2), dp(metrics.screenPadH), dp(10))
        }
        val map = mutableMapOf<DialerTab, TextView>()
        listOf(
            DialerTab.KEYPAD to "Keypad",
            DialerTab.RECENTS to "Recents",
            DialerTab.CONTACTS to "Contacts",
        ).forEach { (tab, label) ->
            val pill = TextView(this).apply {
                text = label
                textSize = 13.5f
                typeface = AppleUiComponents.MEDIUM
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                isClickable = true
                isFocusable = true
                attachSoftPress()
                setOnClickListener { selectTab(tab) }
            }
            map[tab] = pill
            tabRow.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        }
        tabPills = map
        shell.addView(tabRow)

        // Live call status card (appears only during active/transferring/ended calls)
        val liveHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), 0, dp(metrics.screenPadH), 0)
        }
        liveCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 12).apply { visibility = View.GONE }
        liveHeadline = TextView(this).apply {
            textSize = 15f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setTextColor(colors.textPrimary)
        }
        liveDetail = TextView(this).apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, dp(10))
        }
        val liveBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        liveEndBtn = AppleUiComponents.primaryButton(this, "End Call", colors, metrics, fillColor = colors.danger, heightDp = 38) {
            cancelAutoDispatch()
            ClipBridgeService.endRemoteDial(this)
        }
        liveBtns.addView(liveEndBtn, LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(8) })
        liveBtns.addView(
            AppleUiComponents.secondaryButton(this, "Dismiss", colors, metrics, heightDp = 38) {
                cancelAutoDispatch()
                liveCard.visibility = View.GONE
                ClipBridgeService.clearDialStatus()
            },
            LinearLayout.LayoutParams(0, dp(38), 1f),
        )
        liveCard.addView(liveHeadline)
        liveCard.addView(liveDetail)
        liveCard.addView(liveBtns)
        liveHost.addView(liveCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        shell.addView(liveHost)

        val paneHost = FrameLayout(this)
        keypadPane = buildKeypadPane()
        recentsPane = buildRecentsPane()
        contactsPane = buildContactsPane()
        paneHost.addView(keypadPane, FrameLayout.LayoutParams(-1, -1))
        paneHost.addView(recentsPane, FrameLayout.LayoutParams(-1, -1))
        paneHost.addView(contactsPane, FrameLayout.LayoutParams(-1, -1))
        shell.addView(paneHost, LinearLayout.LayoutParams(-1, 0, 1f))

        shell.setOnApplyWindowInsetsListener { _, insets ->
            val (topPad, botPad, leftPad, rightPad) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                listOf(sb.top, maxOf(sb.bottom, ime), sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            topBar.setPadding(dp(metrics.screenPadH) + leftPad, topPad + dp(8), dp(metrics.screenPadH) + rightPad, dp(6))
            tabRow.setPadding(dp(metrics.screenPadH) + leftPad, dp(2), dp(metrics.screenPadH) + rightPad, dp(8))
            paneHost.setPadding(leftPad, 0, rightPad, botPad)
            insets
        }
        setContentView(shell)
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (!colors.isDark) mask else 0, mask)
            } catch (_: Throwable) {}
        }
        selectTab(DialerTab.KEYPAD)
        updateNumberDisplay()
    }

    private fun buildKeypadPane(): LinearLayout {
        val compact = resources.configuration.screenHeightDp <= 660
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(metrics.screenPadH), dp(if (compact) 4 else 14), dp(metrics.screenPadH), dp(if (compact) 16 else 24))
        }

        // Dead-centered typed number display + end-aligned backspace icon
        val dispRow = FrameLayout(this).apply {
            minimumHeight = dp(if (compact) 52 else 68)
            setPadding(dp(8), dp(4), dp(4), dp(4))
        }
        numberDisplay = TextView(this).apply {
            hint = "Enter number"
            textSize = if (compact) 28f else 33f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            typeface = AppleUiComponents.REGULAR
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
            setPadding(dp(42), 0, dp(42), 0)
        }
        backspaceBtn = TextView(this).apply {
            text = "⌫"
            textSize = 21f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(dp(12), dp(8), dp(8), dp(8))
            visibility = View.INVISIBLE
            isClickable = true
            attachSoftPress()
            setOnClickListener {
                if (digits.isNotEmpty()) {
                    digits.deleteCharAt(digits.length - 1)
                    updateNumberDisplay()
                }
            }
            setOnLongClickListener {
                digits.clear()
                updateNumberDisplay()
                true
            }
        }
        dispRow.addView(numberDisplay, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        dispRow.addView(backspaceBtn, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        body.addView(dispRow, LinearLayout.LayoutParams(-1, -2))

        addContactChip = TextView(this).apply {
            text = "+ Save contact"
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = roundedRect(colors.primaryTint, dpF(99f))
            visibility = View.GONE
            attachSoftPress()
            setOnClickListener {
                val raw = RemoteCallPolicy.sanitizeDialNumber(digits.toString()) ?: return@setOnClickListener
                openSaveContactSheet(raw)
            }
        }
        body.addView(addContactChip, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })

        // Smart Suggestions card (matches reference screen 3!)
        suggestionSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(if (compact) 4 else 10), 0, dp(if (compact) 6 else 12))
        }
        suggestionSection.addView(TextView(this).apply {
            text = "Smart suggestion"
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(dp(4), 0, 0, dp(6))
        })
        suggestionCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(colors.surface, dpF(20f), colors.divider, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            attachSoftPress()
        }
        suggestionInitial = TextView(this).apply {
            textSize = 15f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setTextColor(colors.primary)
            background = ovalDrawable(colors.primaryTint)
        }
        val sugCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        suggestionName = TextView(this).apply {
            textSize = 14.5f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textPrimary)
        }
        suggestionNumber = TextView(this).apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.textSecondary)
        }
        sugCol.addView(suggestionName)
        sugCol.addView(suggestionNumber)
        suggestionCard.addView(suggestionInitial, LinearLayout.LayoutParams(dp(38), dp(38)))
        suggestionCard.addView(sugCol, LinearLayout.LayoutParams(0, -2, 1f))
        suggestionCard.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_phone)
                setColorFilter(colors.primary)
            },
            LinearLayout.LayoutParams(dp(18), dp(18)),
        )
        suggestionSection.addView(suggestionCard, LinearLayout.LayoutParams(-1, -2))
        body.addView(suggestionSection, LinearLayout.LayoutParams(-1, -2))

        body.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        // Airy borderless 3x4 keypad (matches reference screen 3!)
        val rows = listOf(
            listOf("1" to " ", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to " ", "0" to "+", "#" to " "),
        )
        val rowH = dp(if (compact) 54 else 68)
        rows.forEach { rowItems ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowItems.forEach { (main, sub) ->
                val keyView = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    attachSoftPress()
                    addView(TextView(this@CallBridgeDialerActivity).apply {
                        text = main
                        textSize = if (compact) 26f else 31f
                        includeFontPadding = false
                        gravity = Gravity.CENTER
                        typeface = AppleUiComponents.REGULAR
                        setTextColor(colors.textPrimary)
                    })
                    addView(TextView(this@CallBridgeDialerActivity).apply {
                        text = sub
                        textSize = 10f
                        includeFontPadding = false
                        gravity = Gravity.CENTER
                        setTextColor(colors.textSecondary)
                        setPadding(0, dp(2), 0, 0)
                    })
                    setOnClickListener {
                        if (digits.length < 24) {
                            digits.append(main)
                            updateNumberDisplay()
                        }
                    }
                    if (main == "0") {
                        setOnLongClickListener {
                            if (digits.isEmpty() || digits.last() != '+') {
                                digits.append('+')
                                updateNumberDisplay()
                            }
                            true
                        }
                    }
                }
                r.addView(keyView, LinearLayout.LayoutParams(0, rowH, 1f))
            }
            body.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (compact) 2 else 6) })
        }

        // Plain-English target chip
        targetChip = TextView(this).apply {
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            background = roundedRect(colors.surfaceSecondary, dpF(99f))
            attachSoftPress()
            setOnClickListener { showTargetPicker() }
        }
        body.addView(targetChip, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(if (compact) 4 else 8); bottomMargin = dp(if (compact) 10 else 14) })

        // Prominent rounded Call capsule (reference style) + clean "This phone" pill beside it
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        localCallBtn = TextView(this).apply {
            text = "This phone"
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setTextColor(colors.primary)
            background = roundedRect(colors.primaryTint, dpF(99f))
            setPadding(dp(16), 0, dp(16), 0)
            isClickable = true
            isFocusable = true
            attachSoftPress()
            setOnClickListener {
                val clean = RemoteCallPolicy.sanitizeDialNumber(digits.toString())
                if (clean == null) toast("Enter a valid number") else dialLocally(clean)
            }
        }
        primaryCallBtnLabel = TextView(this).apply {
            text = "Call"
            textSize = 15f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.onPrimary)
        }
        primaryCallBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedRect(colors.primary, dpF(99f))
            isClickable = true
            isFocusable = true
            setPadding(dp(22), 0, dp(22), 0)
            if (!colors.isDark) applyElevation(this, dpF(2f))
            attachSoftPress()
            addView(
                ImageView(this@CallBridgeDialerActivity).apply {
                    setImageResource(R.drawable.ic_phone)
                    setColorFilter(colors.onPrimary)
                },
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) },
            )
            addView(primaryCallBtnLabel)
            setOnClickListener {
                val clean = RemoteCallPolicy.sanitizeDialNumber(digits.toString())
                if (clean == null) {
                    toast("Enter a valid number")
                    return@setOnClickListener
                }
                if (addCallMode) {
                    placeLocalCallDirectly(clean)
                    finish()
                    return@setOnClickListener
                }
                if (ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()) {
                    ClipBridgeService.sendRemoteDial(
                        this@CallBridgeDialerActivity,
                        clean,
                        ClipBridgePrefs.getRemoteDialTargetId(this@CallBridgeDialerActivity),
                    )
                    showLiveCard("Calling on ${targetPhoneName()}…", "Sent securely over Bluetooth", showEnd = true)
                } else {
                    dialLocally(clean)
                }
            }
        }
        btnRow.addView(localCallBtn, LinearLayout.LayoutParams(-2, dp(50)).apply { rightMargin = dp(10) })
        btnRow.addView(primaryCallBtn, LinearLayout.LayoutParams(0, dp(50), 1f))
        body.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return root
    }

    private fun buildRecentsPane(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(4), dp(metrics.screenPadH), dp(24))
        }
        recentsWrap = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)
        content.addView(recentsWrap)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return root
    }

    private fun buildContactsPane(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(4), dp(metrics.screenPadH), dp(24))
        }
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val searchBox = EditText(this).apply {
            hint = "Search contacts or numbers…"
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
            textSize = 14f
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = roundedRect(colors.surface, dpF(14f), colors.divider, 1)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    contactQuery = s?.toString().orEmpty()
                    renderContactsList()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        contactSearchBox = searchBox
        searchRow.addView(searchBox, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        searchRow.addView(
            TextView(this).apply {
                text = "+ New"
                textSize = 13f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.onPrimary)
                background = roundedRect(colors.primary, dpF(14f))
                setPadding(dp(14), dp(11), dp(14), dp(11))
                attachSoftPress()
                setOnClickListener { openSaveContactSheet("") }
            },
        )
        content.addView(searchRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        contactsWrap = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)
        content.addView(contactsWrap)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return root
    }

    private fun selectTab(tab: DialerTab) {
        activeTab = tab
        keypadPane.visibility = if (tab == DialerTab.KEYPAD) View.VISIBLE else View.GONE
        recentsPane.visibility = if (tab == DialerTab.RECENTS) View.VISIBLE else View.GONE
        contactsPane.visibility = if (tab == DialerTab.CONTACTS) View.VISIBLE else View.GONE
        tabPills.forEach { (t, pill) ->
            val on = t == tab
            pill.setTextColor(if (on) colors.primary else colors.textSecondary)
            pill.background = roundedRect(if (on) colors.primaryTint else Color.TRANSPARENT, dpF(99f))
        }
        if (tab == DialerTab.RECENTS) renderRecents()
        if (tab == DialerTab.CONTACTS) loadContactsAsync()
    }

    private fun updateNumberDisplay() {
        val raw = digits.toString()
        numberDisplay.text = raw
        backspaceBtn.visibility = if (raw.isNotEmpty()) View.VISIBLE else View.INVISIBLE
        addContactChip.visibility = if (RemoteCallPolicy.sanitizeDialNumber(raw) != null) View.VISIBLE else View.GONE
        updateSmartSuggestion()
    }

    private fun updateSmartSuggestion() {
        val typed = digits.toString().filter { it.isDigit() }
        val match: ContactEntry? = when {
            typed.isNotEmpty() -> {
                allContacts.firstOrNull { it.number.filter { c -> c.isDigit() }.contains(typed) }
                    ?: RecentClipStore.items
                        .firstOrNull { SmartClassifier.looksLikePhoneNumber(it.text) && it.text.filter { c -> c.isDigit() }.contains(typed) }
                        ?.let { item ->
                            val norm = SmartClassifier.normalizePhoneNumber(item.text)
                            val (n, _) = ClipBridgeInCallService.resolveCallerDisplay(this, norm)
                            ContactEntry(n, norm)
                        }
            }
            else -> {
                RecentClipStore.items
                    .firstOrNull { SmartClassifier.looksLikePhoneNumber(it.text) }
                    ?.let { item ->
                        val norm = SmartClassifier.normalizePhoneNumber(item.text)
                        val (n, _) = ClipBridgeInCallService.resolveCallerDisplay(this, norm)
                        ContactEntry(n, norm)
                    }
            }
        }

        if (match == null) {
            suggestionSection.visibility = View.GONE
            return
        }
        suggestionSection.visibility = View.VISIBLE
        val formatted = SmartClassifier.formatDisplay(match.number, ContentType.PHONE)
        suggestionName.text = match.name
        suggestionNumber.text = formatted
        suggestionInitial.text = match.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"
        suggestionCard.setOnClickListener {
            digits.clear()
            digits.append(match.number)
            updateNumberDisplay()
        }
    }

    private fun showLiveCard(headline: String, detail: String, showEnd: Boolean) {
        liveCard.visibility = View.VISIBLE
        liveHeadline.text = headline
        liveDetail.text = detail
        liveEndBtn.visibility = if (showEnd) View.VISIBLE else View.GONE
    }

    private fun targetPhoneName(): String {
        val savedId = ClipBridgePrefs.getRemoteDialTargetId(this)
        val trusted = DeviceRegistry.getTrustedDevices(this)
        val byId = savedId?.let { id -> trusted.firstOrNull { it.deviceId == id }?.deviceName }
        val raw = byId
            ?: ClipBridgePrefs.getRemoteDialTargetName(this)
            ?: ClipBridgeService.peerName
            ?: trusted.firstOrNull()?.deviceName
            ?: "paired phone"
        return DeviceAvatar.shortDisplayName(raw, maxChars = 14)
    }

    private fun showConnectionSheet() {
        val connected = ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()
        val trusted = DeviceRegistry.getTrustedDevices(this)
        val peerLabel = ClipBridgeService.peerName ?: trusted.firstOrNull()?.deviceName

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(
                if (connected) colors.successTint else colors.surfaceSecondary,
                dpF(14f),
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        statusCard.addView(
            View(this).apply {
                background = ovalDrawable(if (connected) colors.success else colors.textSecondary)
            },
            LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(10) },
        )
        val statusCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusCol.addView(TextView(this).apply {
            text = when {
                connected -> "Connected to ${peerLabel ?: "paired phone"}"
                trusted.isNotEmpty() -> "Offline · ${peerLabel ?: "Paired phone"}"
                else -> "No phone connected"
            }
            textSize = 14.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(if (connected) colors.success else colors.textPrimary)
        })
        statusCol.addView(TextView(this).apply {
            text = when {
                connected -> "Encrypted local Bluetooth link is active"
                trusted.isNotEmpty() -> "Tap Connect below to link your paired phone"
                else -> "Pair your other phone to share calls & clipboard"
            }
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })
        statusCard.addView(statusCol, LinearLayout.LayoutParams(0, -2, 1f))
        wrap.addView(statusCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        if (connected) {
            wrap.addView(
                AppleUiComponents.secondaryButton(this, "Disconnect", colors, metrics, heightDp = 42, tintColor = colors.danger, bgColor = colors.dangerTint) {
                    ClipBridgeService.disconnect(this)
                    toast("Disconnected")
                    renderStatus()
                },
                LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(8) },
            )
        } else if (trusted.isNotEmpty()) {
            wrap.addView(
                AppleUiComponents.primaryButton(this, "Connect to ${DeviceAvatar.shortDisplayName(trusted.first().deviceName, 16)}", colors, metrics, heightDp = 42) {
                    val first = trusted.first()
                    ClipBridgeService.startHost(this)
                    ClipBridgeService.connectToPeerByIdentity(this, first.deviceId, first.deviceName, first.btAddress.orEmpty())
                    toast("Connecting to ${first.deviceName}…")
                },
                LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(8) },
            )
        }

        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_radar, colors.primaryTint, colors.primary,
                "Add / Pair a phone", "Find nearby over Bluetooth or scan QR", colors, metrics,
            ) { startActivity(Intent(this, AddDeviceActivity::class.java)) }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_bt_connected, colors.surfaceSecondary, colors.textPrimary,
                "Paired devices", "Connect, rename, or forget devices", colors, metrics,
            ) { startActivity(Intent(this, TrustedDevicesActivity::class.java)) }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_phone, colors.successTint, colors.success,
                "Phone Call Sharing", "Choose which phone & SIM makes calls", colors, metrics,
            ) { showCallSettingsSheet() }.root,
        )

        android.app.AlertDialog.Builder(this)
            .setTitle("Connection")
            .setView(wrap)
            .setPositiveButton("Open ClipBridge") { _, _ ->
                startActivity(Intent(this, com.clipbridge.app.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                })
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showMoreDialerMenu() {
        val defaultLabel = if (isDefaultDialer()) "Default Phone app (Active)" else "Set as default Phone app"
        val items = arrayOf("Connection & pairing", "Paired devices", "Phone Call Sharing", defaultLabel, "Open ClipBridge")
        android.app.AlertDialog.Builder(this)
            .setTitle("Phone")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> showConnectionSheet()
                    1 -> startActivity(Intent(this, TrustedDevicesActivity::class.java))
                    2 -> showCallSettingsSheet()
                    3 -> requestDefaultDialer()
                    4 -> {
                        startActivity(Intent(this, com.clipbridge.app.MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        })
                        finish()
                    }
                }
            }
            .show()
    }

    private fun showCallSettingsSheet() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(6))
        }
        val tName = targetPhoneName()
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
            text = "• Phone with your app: turn ON \"Call using $tName\"\n" +
                "• Phone with your SIM: turn ON \"Make calls from this phone\"\n" +
                "• Works even when the SIM phone is locked."
            textSize = 12f
            setLineSpacing(dpF(2f), 1f)
            setTextColor(colors.textSecondary)
            setPadding(0, dp(3), 0, 0)
        })
        wrap.addView(guideCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val hostRow = AppleUiComponents.settingsToggleRow(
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
                if (req.isNotEmpty()) requestPermissions(req.toTypedArray(), REQ_CALL_PERMS)
            }
            toast(if (checked) "This phone can now place shared calls" else "Shared calling turned off")
        }
        val interceptRow = AppleUiComponents.settingsToggleRow(
            this,
            "Call using $tName",
            "When you tap Call here, dial from $tName's SIM instead",
            ClipBridgePrefs.isRemoteDialInterceptEnabled(this),
            colors,
            metrics,
        ) { checked ->
            ClipBridgePrefs.setRemoteDialInterceptEnabled(this, checked)
            if (checked && Build.VERSION.SDK_INT in 23..28 &&
                checkSelfPermission(Manifest.permission.PROCESS_OUTGOING_CALLS) != PackageManager.PERMISSION_GRANTED
            ) {
                @Suppress("DEPRECATION")
                requestPermissions(arrayOf(Manifest.permission.PROCESS_OUTGOING_CALLS), REQ_CALL_PERMS)
            }
            toast(if (checked) "Calls will dial on $tName" else "Calls will dial on this phone")
        }
        val instantRow = AppleUiComponents.settingsToggleRow(
            this,
            "Dial immediately",
            "Don't wait 1 second before placing the call",
            ClipBridgePrefs.isRemoteDialInstant(this),
            colors,
            metrics,
        ) { checked -> ClipBridgePrefs.setRemoteDialInstant(this, checked) }

        wrap.addView(hostRow.root)
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(interceptRow.root)
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(instantRow.root)
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_bt_connected, colors.primaryTint, colors.primary,
                "Which phone to call from", tName, colors, metrics,
            ) { showTargetPicker() }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_phone, colors.successTint, colors.success,
                "Which SIM to use", when (ClipBridgePrefs.getRemoteDialSimSlot(this)) {
                    0 -> "SIM 1"
                    1 -> "SIM 2"
                    else -> "Default SIM"
                }, colors, metrics,
            ) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Which SIM to use")
                    .setItems(arrayOf("Default SIM", "SIM 1", "SIM 2")) { _, i ->
                        val slot = when (i) { 1 -> 0; 2 -> 1; else -> -1 }
                        ClipBridgePrefs.setRemoteDialSimSlot(this, slot)
                        toast("SIM preference updated")
                    }
                    .show()
            }.root,
        )
        val scroll = ScrollView(this).apply { addView(wrap) }
        android.app.AlertDialog.Builder(this)
            .setTitle("Phone Call Sharing")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showTargetPicker() {
        val trusted = DeviceRegistry.getTrustedDevices(this)
        if (trusted.isEmpty()) {
            toast("Pair a phone inside ClipBridge first")
            return
        }
        val names = trusted.map { it.deviceName }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Which phone to call from")
            .setItems(names) { _, i ->
                val chosen = trusted[i]
                ClipBridgePrefs.setRemoteDialTarget(this, chosen.deviceId, chosen.deviceName)
                renderStatus()
                toast("Calls will dial from ${chosen.deviceName}")
            }
            .show()
    }

    private fun renderStatus() {
        val connected = ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()
        val tName = targetPhoneName()
        if (::primaryCallBtnLabel.isInitialized) {
            primaryCallBtnLabel.text = when {
                addCallMode -> "Add to call"
                connected -> "Call on $tName"
                else -> "Call"
            }
        }
        if (::localCallBtn.isInitialized) {
            localCallBtn.visibility = if (connected && !addCallMode) View.VISIBLE else View.GONE
        }
        if (::targetChip.isInitialized) {
            if (connected && !addCallMode) {
                targetChip.visibility = View.VISIBLE
                targetChip.text = "Calling via: $tName ⌄"
            } else {
                targetChip.visibility = View.GONE
            }
        }
        if (connected) {
            val shortPeer = DeviceAvatar.shortDisplayName(ClipBridgeService.peerName ?: "Linked", maxChars = 11)
            statusPill.text = "● $shortPeer"
            statusPill.setTextColor(colors.success)
            statusPill.background = roundedRect(colors.successTint, dpF(99f))
        } else {
            statusPill.text = "● Offline"
            statusPill.setTextColor(colors.textSecondary)
            statusPill.background = roundedRect(colors.surfaceSecondary, dpF(99f))
        }
        if (ClipBridgeService.lastDialStatus.isNotBlank() && autoDispatchRunnable == null) {
            val ended = !ClipBridgeService.lastDialActive &&
                ClipBridgeService.lastDialStatus.contains("ended", ignoreCase = true)
            showLiveCard(
                when {
                    ClipBridgeService.lastDialActive -> "Calling on $tName"
                    ended -> "Call Ended"
                    else -> "Phone Call"
                },
                ClipBridgeService.lastDialStatus,
                showEnd = ClipBridgeService.lastDialActive,
            )
            autoHideEndedRunnable?.let { handler.removeCallbacks(it) }
            if (ended) {
                val r = Runnable {
                    if (!isFinishing && !ClipBridgeService.lastDialActive) {
                        liveCard.visibility = View.GONE
                        ClipBridgeService.clearDialStatus()
                    }
                }
                autoHideEndedRunnable = r
                handler.postDelayed(r, 2600L)
            }
        } else if (!ClipBridgeService.lastDialActive && autoDispatchRunnable == null) {
            liveCard.visibility = View.GONE
        }
    }

    private fun isDefaultDialer(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return false
        return try {
            val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            tm?.defaultDialerPackage == packageName
        } catch (_: Throwable) { false }
    }

    private fun requestDefaultDialer() {
        if (isDefaultDialer()) {
            toast("Already set as your default Phone app")
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQ_DEFAULT_DIALER)
                    return
                }
            }
            if (Build.VERSION.SDK_INT >= 23) {
                val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                    putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_DEFAULT_DIALER)
            }
        } catch (_: Throwable) {
            toast("Open Settings → Apps → Default apps → Phone app")
        }
    }

    private fun openSaveContactSheet(phoneNumber: String) {
        try {
            val i = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                if (phoneNumber.isNotBlank()) putExtra(ContactsContract.Intents.Insert.PHONE, phoneNumber)
            }
            startActivity(i)
        } catch (_: Throwable) {
            toast("No Contacts app available")
        }
    }

    private fun renderRecents() {
        recentsWrap.removeAllViews()
        val phones = RecentClipStore.items
            .filter { SmartClassifier.looksLikePhoneNumber(it.text) }
            .distinctBy { SmartClassifier.normalizePhoneNumber(it.text) }
            .take(25)
        if (phones.isEmpty()) {
            recentsWrap.addView(
                AppleUiComponents.emptyState(
                    this, "No recent calls", "Dialed and shared numbers will appear here.", colors, metrics,
                ),
            )
            return
        }
        phones.forEachIndexed { idx, item ->
            val norm = SmartClassifier.normalizePhoneNumber(item.text)
            val (title, sub) = ClipBridgeInCallService.resolveCallerDisplay(this, norm)
            val formatted = SmartClassifier.formatDisplay(norm, ContentType.PHONE)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(2), dp(8), dp(2), dp(8))
                isClickable = true
                attachSoftPress()
                setOnClickListener {
                    digits.clear(); digits.append(norm); updateNumberDisplay()
                    selectTab(DialerTab.KEYPAD)
                }
            }
            row.addView(AppleUiComponents.iconBadge(this, R.drawable.ic_phone, colors.success, colors.successTint, 36, 17))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
            col.addView(TextView(this).apply {
                text = if (sub.isNotBlank()) title else formatted
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.textPrimary)
            })
            col.addView(TextView(this).apply {
                text = if (sub.isNotBlank()) "$formatted · ${item.status}" else item.status
                textSize = 12f
                setTextColor(colors.textSecondary)
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(AppleUiComponents.compactIconCircle(this, R.drawable.ic_phone, colors.onPrimary, colors.primary, 36, "Call") {
                digits.clear(); digits.append(norm); updateNumberDisplay()
                if (ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()) {
                    ClipBridgeService.sendRemoteDial(this, norm)
                    showLiveCard("Calling on ${targetPhoneName()}…", "Sent securely over Bluetooth", showEnd = true)
                } else {
                    dialLocally(norm)
                }
                selectTab(DialerTab.KEYPAD)
            })
            recentsWrap.addView(row)
            if (idx < phones.lastIndex) recentsWrap.addView(AppleUiComponents.divider(this, colors, 48))
        }
    }

    private fun preloadContactsSilently() {
        thread(name = "cb-contacts-preload") {
            val loaded = queryContacts()
            allContacts = loaded
            runOnUiThread { updateSmartSuggestion() }
        }
    }

    private fun loadContactsAsync() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            contactsWrap.removeAllViews()
            contactsWrap.addView(
                AppleUiComponents.emptyState(
                    this, "Allow Contacts access", "Search and dial your saved contacts directly.", colors, metrics, "Allow Contacts",
                ) { requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS) },
            )
            return
        }
        thread(name = "cb-contacts") {
            allContacts = queryContacts()
            runOnUiThread {
                renderContactsList()
                updateSmartSuggestion()
            }
        }
    }

    private fun queryContacts(): List<ContactEntry> {
        val loaded = LinkedHashMap<String, ContactEntry>()
        try {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { c ->
                while (c.moveToNext() && loaded.size < 400) {
                    val name = c.getString(0)?.trim().orEmpty()
                    val raw = c.getString(1)?.trim().orEmpty()
                    val norm = RemoteCallPolicy.sanitizeDialNumber(raw) ?: continue
                    if (name.isBlank()) continue
                    val k = "$name|$norm"
                    if (!loaded.containsKey(k)) loaded[k] = ContactEntry(name, norm)
                }
            }
        } catch (_: Throwable) {}
        return loaded.values.toList()
    }

    private fun renderContactsList() {
        contactsWrap.removeAllViews()
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return
        val q = contactQuery.trim().lowercase()
        val list = if (q.isEmpty()) allContacts else allContacts.filter {
            it.name.lowercase().contains(q) || it.number.contains(q)
        }
        if (list.isEmpty()) {
            contactsWrap.addView(
                AppleUiComponents.emptyState(
                    this,
                    if (q.isEmpty()) "No contacts found" else "No matches",
                    if (q.isEmpty()) "Saved phone contacts will appear here." else "No contacts match \"$contactQuery\".",
                    colors,
                    metrics,
                ),
            )
            return
        }
        list.take(100).forEachIndexed { idx, entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(2), dp(8), dp(2), dp(8))
                isClickable = true
                attachSoftPress()
                setOnClickListener {
                    digits.clear(); digits.append(entry.number); updateNumberDisplay()
                    selectTab(DialerTab.KEYPAD)
                }
            }
            val initial = TextView(this).apply {
                text = entry.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"
                textSize = 14f
                typeface = AppleUiComponents.MEDIUM
                gravity = Gravity.CENTER
                setTextColor(colors.primary)
                background = ovalDrawable(colors.primaryTint)
            }
            row.addView(initial, LinearLayout.LayoutParams(dp(38), dp(38)))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
            col.addView(TextView(this).apply {
                text = entry.name
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.textPrimary)
            })
            col.addView(TextView(this).apply {
                text = SmartClassifier.formatDisplay(entry.number, ContentType.PHONE)
                textSize = 12f
                setTextColor(colors.textSecondary)
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(AppleUiComponents.compactIconCircle(this, R.drawable.ic_phone, colors.onPrimary, colors.primary, 36, "Call") {
                digits.clear(); digits.append(entry.number); updateNumberDisplay()
                if (ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()) {
                    ClipBridgeService.sendRemoteDial(this, entry.number)
                    showLiveCard("Calling ${entry.name}…", "On ${targetPhoneName()}", showEnd = true)
                } else {
                    dialLocally(entry.number)
                }
                selectTab(DialerTab.KEYPAD)
            })
            contactsWrap.addView(row)
            if (idx < minOf(list.size, 100) - 1) contactsWrap.addView(AppleUiComponents.divider(this, colors, 50))
        }
    }

    private fun placeLocalCallDirectly(number: String) {
        val clean = RemoteCallPolicy.sanitizeDialNumber(number) ?: number
        ClipBridgeService.markRemotePlacedCall(clean)
        val uri = Uri.parse("tel:${Uri.encode(clean)}")
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_CALL_PERMS)
            toast("Allow Phone permission to dial from this SIM")
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                if (tm != null) {
                    tm.placeCall(uri, android.os.Bundle())
                    return
                }
            }
            startActivity(Intent(Intent.ACTION_CALL, uri))
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Intent.ACTION_CALL, uri))
            } catch (_: Throwable) {
                toast("Could not place call on this phone")
            }
        }
    }

    private fun dialLocally(number: String) {
        cancelAutoDispatch()
        placeLocalCallDirectly(number)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CONTACTS && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            loadContactsAsync()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_DEFAULT_DIALER && isDefaultDialer()) {
            toast("Set as your default Phone app!")
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
