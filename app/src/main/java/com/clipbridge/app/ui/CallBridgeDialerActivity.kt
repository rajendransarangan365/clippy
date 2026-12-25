package com.clipbridge.app.ui

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
 * Full-featured, pixel-aligned Clipy Remote & Local Phone Dialer:
 *   - Qualifies as Android Default Phone App (with ClipBridgeInCallService + InCallActivity
 *     handling incoming & active local calls when set as default on Moto Z2 Force!).
 *   - 3 clean tabs: Keypad | Recents | Contacts.
 *   - Save new contacts directly via Android's ContactsContract Insert sheet (zero WRITE_CONTACTS needed!).
 *   - Symmetrical square circular keypad (fixes non-circular oval distortion & vertical digit shift).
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
    private var allContacts: List<ContactEntry> = emptyList()
    private var contactQuery: String = ""

    // Chrome
    private lateinit var defaultBtn: TextView
    private lateinit var statusPill: TextView
    private lateinit var liveCard: LinearLayout
    private lateinit var liveHeadline: TextView
    private lateinit var liveDetail: TextView
    private lateinit var liveEndBtn: LinearLayout

    // Tabs
    private lateinit var keypadPane: LinearLayout
    private lateinit var recentsPane: LinearLayout
    private lateinit var contactsPane: LinearLayout
    private lateinit var tabButtons: Map<DialerTab, LinearLayout>

    // Keypad widgets
    private lateinit var numberDisplay: TextView
    private lateinit var addContactChip: TextView
    private lateinit var primaryCallBtn: LinearLayout
    private lateinit var primaryCallBtnLabel: TextView
    private lateinit var targetChip: TextView

    // Recents & Contacts widgets
    private lateinit var recentsWrap: LinearLayout
    private lateinit var contactsWrap: LinearLayout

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
        renderDefaultDialerBadge()
        renderStatus()
        renderRecents()
        if (activeTab == DialerTab.CONTACTS) loadContactsAsync()
    }

    override fun onPause() {
        ClipBridgeService.setDialUiListener(null)
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoDispatch()
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        addCallMode = intent.getBooleanExtra(EXTRA_ADD_CALL, false)
        if (addCallMode) {
            selectTab(DialerTab.KEYPAD)
            showLiveCard("Add Call (Conference)", "Dial a 2nd number to merge with your active call", showEnd = false)
            return
        }
        val alreadyStarted = intent.getStringExtra(EXTRA_REMOTE_STARTED_NUMBER)
        if (!alreadyStarted.isNullOrBlank()) {
            digits.clear()
            digits.append(alreadyStarted)
            updateNumberDisplay()
            selectTab(DialerTab.KEYPAD)
            showLiveCard("Call Transferred", ClipBridgeService.lastDialStatus.ifBlank { "Dialing on paired phone…" }, showEnd = true)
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
                        "Peer Not Connected",
                        "Connect your SIM phone in ClipBridge to transfer calls, or tap Local below.",
                        showEnd = false,
                    )
                }
            }
        }
    }

    private fun scheduleRemoteTransfer(cleanNumber: String) {
        cancelAutoDispatch()
        val peer = ClipBridgeService.peerName ?: "SIM phone"
        if (ClipBridgePrefs.isRemoteDialInstant(this)) {
            ClipBridgeService.sendRemoteDial(this, cleanNumber)
            showLiveCard("Calling via $peer…", "Encrypted call request sent", showEnd = true)
            return
        }
        showLiveCard("Calling via $peer in 1s…", "Tap Cancel / Local to abort", showEnd = false)
        val r = Runnable {
            ClipBridgeService.sendRemoteDial(this, cleanNumber)
            showLiveCard("Calling via $peer…", "Waiting for SIM phone…", showEnd = true)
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

        // Top Bar: ‹ Back | Default Dialer Pill | Live Connection Pill
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(8), dp(metrics.screenPadH), dp(6))
        }
        topBar.addView(TextView(this).apply {
            text = "‹ Back"
            textSize = 15.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(2), dp(6), dp(8), dp(6))
            attachSoftPress()
            setOnClickListener { finish() }
        })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        defaultBtn = TextView(this).apply {
            text = "Set Default"
            textSize = 11f
            typeface = AppleUiComponents.MEDIUM
            setPadding(dp(10), dp(5), dp(10), dp(5))
            attachSoftPress()
            setOnClickListener { requestDefaultDialer() }
        }
        topBar.addView(defaultBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        statusPill = TextView(this).apply {
            textSize = 11f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        topBar.addView(statusPill)
        topBar.addView(
            AppleUiComponents.compactIconCircle(this, R.drawable.ic_settings, colors.textPrimary, colors.surfaceSecondary, 30) {
                showCallSettingsSheet()
            },
            LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(6) },
        )
        shell.addView(topBar)

        // Shared Live Remote Call Card (appears only when transferring / active)
        val liveHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), 0, dp(metrics.screenPadH), 0)
        }
        liveCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 10).apply { visibility = View.GONE }
        liveHeadline = TextView(this).apply {
            textSize = 14.5f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setTextColor(colors.textPrimary)
        }
        liveDetail = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, dp(8))
        }
        val liveBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        liveEndBtn = AppleUiComponents.primaryButton(this, "End Call", colors, metrics, fillColor = colors.danger, heightDp = 36) {
            cancelAutoDispatch()
            ClipBridgeService.endRemoteDial(this)
        }
        liveBtns.addView(liveEndBtn, LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(8) })
        liveBtns.addView(
            AppleUiComponents.secondaryButton(this, "Dismiss", colors, metrics, heightDp = 34) {
                cancelAutoDispatch()
                liveCard.visibility = View.GONE
            },
            LinearLayout.LayoutParams(0, dp(34), 1f),
        )
        liveCard.addView(liveHeadline)
        liveCard.addView(liveDetail)
        liveCard.addView(liveBtns)
        liveHost.addView(liveCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        shell.addView(liveHost)

        // Tab content host
        val paneHost = FrameLayout(this)
        keypadPane = buildKeypadPane()
        recentsPane = buildRecentsPane()
        contactsPane = buildContactsPane()
        paneHost.addView(keypadPane, FrameLayout.LayoutParams(-1, -1))
        paneHost.addView(recentsPane, FrameLayout.LayoutParams(-1, -1))
        paneHost.addView(contactsPane, FrameLayout.LayoutParams(-1, -1))
        shell.addView(paneHost, LinearLayout.LayoutParams(-1, 0, 1f))

        // Clean 3-tab bottom bar (Keypad | Recents | Contacts)
        val bottomDivider = View(this).apply { setBackgroundColor(colors.divider) }
        shell.addView(bottomDivider, LinearLayout.LayoutParams(-1, 1))
        val navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(colors.surfaceTranslucent)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val map = mutableMapOf<DialerTab, LinearLayout>()
        listOf(
            Triple(DialerTab.KEYPAD, R.drawable.ic_phone, "Keypad"),
            Triple(DialerTab.RECENTS, R.drawable.ic_history, "Recents"),
            Triple(DialerTab.CONTACTS, R.drawable.ic_copy, "Contacts"),
        ).forEach { (tab, icon, lbl) ->
            val btn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(4), dp(4), dp(4), dp(4))
                addView(ImageView(this@CallBridgeDialerActivity).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(20), dp(20)))
                addView(TextView(this@CallBridgeDialerActivity).apply {
                    text = lbl
                    textSize = 11f
                    typeface = AppleUiComponents.MEDIUM
                    gravity = Gravity.CENTER
                    setPadding(0, dp(2), 0, 0)
                })
                setOnClickListener { selectTab(tab) }
            }
            map[tab] = btn
            navBar.addView(btn, LinearLayout.LayoutParams(0, -2, 1f))
        }
        tabButtons = map
        shell.addView(navBar)

        shell.setOnApplyWindowInsetsListener { _, insets ->
            val (topPad, botPad, leftPad, rightPad) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                listOf(sb.top, maxOf(sb.bottom, ime), sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            topBar.setPadding(dp(metrics.screenPadH) + leftPad, topPad + dp(6), dp(metrics.screenPadH) + rightPad, dp(6))
            navBar.setPadding(dp(8) + leftPad, dp(6), dp(8) + rightPad, botPad + dp(6))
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
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(metrics.screenPadH), dp(if (metrics.isCompact) 4 else 12), dp(metrics.screenPadH), dp(12))
        }

        // Number display + Save Contact pill
        val dispWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumHeight = dp(if (metrics.isCompact) 66 else 84)
            setPadding(dp(8), dp(4), dp(8), dp(6))
        }
        val dispRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        numberDisplay = TextView(this).apply {
            hint = "Enter number"
            textSize = if (metrics.isCompact) 26f else 31f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
        }
        dispRow.addView(numberDisplay, LinearLayout.LayoutParams(0, -2, 1f))
        dispRow.addView(TextView(this).apply {
            text = "⌫"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(dp(10), dp(4), dp(6), dp(4))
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
        })
        dispWrap.addView(dispRow, LinearLayout.LayoutParams(-1, -2))

        addContactChip = TextView(this).apply {
            text = "+ Save to Contacts"
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = roundedRect(colors.primaryTint, dpF(99f))
            visibility = View.INVISIBLE
            attachSoftPress()
            setOnClickListener {
                val raw = RemoteCallPolicy.sanitizeDialNumber(digits.toString()) ?: return@setOnClickListener
                openSaveContactSheet(raw)
            }
        }
        dispWrap.addView(addContactChip, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        body.addView(dispWrap, LinearLayout.LayoutParams(-1, -2))

        targetChip = TextView(this).apply {
            textSize = 11.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = roundedRect(colors.surfaceSecondary, dpF(99f))
            attachSoftPress()
            setOnClickListener { showTargetPicker() }
        }
        body.addView(targetChip, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })

        body.addView(View(this), LinearLayout.LayoutParams(1, 0, 0.35f))

        // Pixel-perfect SQUARE circular 3x4 keypad (tightened on 16:9 so Call buttons never clip!)
        val keyDp = when {
            metrics.heightDp <= 660 -> 54
            metrics.isCompact -> 62
            else -> 74
        }
        val gapH = if (metrics.isCompact) 14 else 18
        val gapV = if (metrics.isCompact) 7 else 12
        val rows = listOf(
            listOf("1" to " ", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to " ", "0" to "+", "#" to " "),
        )
        rows.forEach { rowItems ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowItems.forEachIndexed { colIdx, (main, sub) ->
                val circle = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = ovalDrawable(colors.surface, colors.divider, 1)
                    if (!colors.isDark) applyElevation(this, dpF(2f))
                    isClickable = true
                    isFocusable = true
                    attachSoftPress()
                    addView(TextView(this@CallBridgeDialerActivity).apply {
                        text = main
                        textSize = if (metrics.isCompact) 24f else 27f
                        includeFontPadding = false
                        gravity = Gravity.CENTER
                        typeface = AppleUiComponents.MEDIUM
                        setTextColor(colors.textPrimary)
                    })
                    // Keep sub-label view present on EVERY key so 1, *, # never shift vertically!
                    addView(TextView(this@CallBridgeDialerActivity).apply {
                        text = sub
                        textSize = 9.5f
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
                r.addView(
                    circle,
                    LinearLayout.LayoutParams(dp(keyDp), dp(keyDp)).apply {
                        leftMargin = if (colIdx == 0) 0 else dp(gapH)
                    },
                )
            }
            body.addView(r, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(gapV) })
        }

        // Sleek capsule pill Call Row (never boxy, never clips icon/text, Local ALWAYS uses THIS device's SIM!)
        val rowWidth = dp(keyDp * 3 + gapH * 2)
        val callRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val localBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(10), 0, dp(10), 0)
            background = roundedRect(colors.primaryTint, dpF(99f), colors.primary, 0)
            attachSoftPress()
            addView(
                ImageView(this@CallBridgeDialerActivity).apply {
                    setImageResource(R.drawable.ic_phone)
                    setColorFilter(colors.primary)
                },
                LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(5) },
            )
            addView(
                TextView(this@CallBridgeDialerActivity).apply {
                    text = "Local"
                    textSize = 13f
                    typeface = AppleUiComponents.MEDIUM
                    maxLines = 1
                    setTextColor(colors.primary)
                },
            )
            setOnClickListener {
                val clean = RemoteCallPolicy.sanitizeDialNumber(digits.toString())
                if (clean == null) toast("Enter a valid number") else dialLocally(clean)
            }
        }
        primaryCallBtnLabel = TextView(this).apply {
            text = if (addCallMode) "Add to Call" else "Call ${targetPhoneName()}"
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colors.onPrimary)
        }
        primaryCallBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(12), 0, dp(12), 0)
            background = roundedRect(colors.success, dpF(99f))
            if (!colors.isDark) applyElevation(this, dpF(2f))
            attachSoftPress()
            addView(
                ImageView(this@CallBridgeDialerActivity).apply {
                    setImageResource(R.drawable.ic_phone)
                    setColorFilter(colors.onPrimary)
                },
                LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(6) },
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
                ClipBridgeService.sendRemoteDial(this@CallBridgeDialerActivity, clean, ClipBridgePrefs.getRemoteDialTargetId(this@CallBridgeDialerActivity))
                showLiveCard("Dialing via ${targetPhoneName()}…", "Encrypted call request sent", showEnd = true)
            }
        }
        callRow.addView(localBtn, LinearLayout.LayoutParams(0, dp(40), 0.36f).apply { rightMargin = dp(10) })
        callRow.addView(primaryCallBtn, LinearLayout.LayoutParams(0, dp(40), 0.64f))
        body.addView(callRow, LinearLayout.LayoutParams(rowWidth, -2).apply { topMargin = dp(6) })

        body.addView(View(this), LinearLayout.LayoutParams(1, 0, 0.5f))
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        return root
    }

    private fun buildRecentsPane(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(8), dp(metrics.screenPadH), dp(18))
        }
        content.addView(TextView(this).apply {
            text = "Recents"
            textSize = 24f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(0, 0, 0, dp(10))
        })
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
            setPadding(dp(metrics.screenPadH), dp(8), dp(metrics.screenPadH), dp(18))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        head.addView(TextView(this).apply {
            text = "Contacts"
            textSize = 24f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(
            TextView(this).apply {
                text = "+ New"
                textSize = 13.5f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.onPrimary)
                background = roundedRect(colors.primary, dpF(99f))
                setPadding(dp(14), dp(6), dp(14), dp(6))
                attachSoftPress()
                setOnClickListener { openSaveContactSheet("") }
            },
        )
        content.addView(head)

        val searchBox = EditText(this).apply {
            hint = "Search contacts or numbers…"
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
            textSize = 14f
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = roundedRect(colors.surface, dpF(12f), colors.divider, 1)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    contactQuery = s?.toString().orEmpty()
                    renderContactsList()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        content.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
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
        tabButtons.forEach { (t, btn) ->
            val on = t == tab
            (btn.getChildAt(0) as? ImageView)?.setColorFilter(if (on) colors.primary else colors.textTertiary)
            (btn.getChildAt(1) as? TextView)?.setTextColor(if (on) colors.primary else colors.textTertiary)
        }
        if (tab == DialerTab.RECENTS) renderRecents()
        if (tab == DialerTab.CONTACTS) loadContactsAsync()
    }

    private fun updateNumberDisplay() {
        numberDisplay.text = digits.toString()
        addContactChip.visibility = if (RemoteCallPolicy.sanitizeDialNumber(digits.toString()) != null) View.VISIBLE else View.INVISIBLE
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
            ?: "Paired Device"
        return DeviceAvatar.shortDisplayName(raw, maxChars = 13)
    }

    private fun showCallSettingsSheet() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(6))
        }
        val hostRow = AppleUiComponents.settingsToggleRow(
            this,
            "Allow Remote SIM Calls",
            "Let trusted paired devices place calls using this phone's SIM",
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
            toast(if (checked) "Remote SIM Calls allowed on this device" else "Remote SIM Calls turned off")
        }
        val interceptRow = AppleUiComponents.settingsToggleRow(
            this,
            "Transfer call to ${targetPhoneName()}",
            "Route outbound calls from this device to ${targetPhoneName()}'s SIM",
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
            toast(if (checked) "Call transfer enabled" else "Call transfer off")
        }
        val instantRow = AppleUiComponents.settingsToggleRow(
            this,
            "Instant call transfer",
            "Skip the 1-second cancel countdown before dialing",
            ClipBridgePrefs.isRemoteDialInstant(this),
            colors,
            metrics,
        ) { checked ->
            ClipBridgePrefs.setRemoteDialInstant(this, checked)
        }
        wrap.addView(hostRow.root)
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(interceptRow.root)
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(instantRow.root)
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_bt_connected, colors.primaryTint, colors.primary,
                "Call target device", targetPhoneName(), colors, metrics,
            ) { showTargetPicker() }.root,
        )
        wrap.addView(AppleUiComponents.divider(this, colors))
        wrap.addView(
            AppleUiComponents.settingsActionRow(
                this, R.drawable.ic_phone, colors.successTint, colors.success,
                "Preferred SIM slot", when (ClipBridgePrefs.getRemoteDialSimSlot(this)) {
                    0 -> "SIM 1"
                    1 -> "SIM 2"
                    else -> "Default SIM"
                }, colors, metrics,
            ) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("SIM card for remote calls")
                    .setItems(arrayOf("Default SIM", "SIM 1", "SIM 2")) { _, i ->
                        val slot = when (i) { 1 -> 0; 2 -> 1; else -> -1 }
                        ClipBridgePrefs.setRemoteDialSimSlot(this, slot)
                        toast("SIM preference updated")
                    }
                    .show()
            }.root,
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("Remote Calling Settings")
            .setView(wrap)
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
            .setTitle("Transfer calls to")
            .setItems(names) { _, i ->
                val chosen = trusted[i]
                ClipBridgePrefs.setRemoteDialTarget(this, chosen.deviceId, chosen.deviceName)
                renderStatus()
                toast("Call target: ${chosen.deviceName}")
            }
            .show()
    }

    private fun renderStatus() {
        val tName = targetPhoneName()
        if (::primaryCallBtnLabel.isInitialized) {
            primaryCallBtnLabel.text = if (addCallMode) "Add to Call" else "Call $tName"
        }
        if (::targetChip.isInitialized) {
            targetChip.text = "Transfer call to: $tName ⌄"
        }
        val connected = ClipBridgeService.isConnected && ClipBridgeService.hasTrustedConnectedPeer()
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
            showLiveCard(
                if (ClipBridgeService.lastDialActive) "Remote Call Active" else "Remote Call",
                ClipBridgeService.lastDialStatus,
                showEnd = ClipBridgeService.lastDialActive,
            )
        }
    }

    private fun renderDefaultDialerBadge() {
        val isDefault = isDefaultDialer()
        if (isDefault) {
            defaultBtn.text = "✓ Default"
            defaultBtn.setTextColor(colors.success)
            defaultBtn.background = roundedRect(colors.successTint, dpF(99f))
        } else {
            defaultBtn.text = "Set Default"
            defaultBtn.setTextColor(colors.primary)
            defaultBtn.background = roundedRect(colors.primaryTint, dpF(99f))
        }
    }

    private fun isDefaultDialer(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return false
        return try {
            val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            tm?.defaultDialerPackage == packageName
        } catch (_: Throwable) {
            false
        }
    }

    private fun requestDefaultDialer() {
        if (isDefaultDialer()) {
            toast("Clipy Dialer is already your default Phone app")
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
            toast("Open Settings → Apps → Default apps → Phone app to select Clipy Dialer")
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
            toast("No Contacts app available to save contact")
        }
    }

    private fun renderRecents() {
        recentsWrap.removeAllViews()
        val phones = RecentClipStore.items
            .filter { SmartClassifier.looksLikePhoneNumber(it.text) }
            .distinctBy { SmartClassifier.normalizePhoneNumber(it.text) }
            .take(25)
        if (phones.isEmpty()) {
            recentsWrap.addView(TextView(this).apply {
                text = "No recent calls or numbers yet"
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(colors.textSecondary)
                setPadding(dp(8), dp(24), dp(8), dp(24))
            })
            return
        }
        phones.forEachIndexed { idx, item ->
            val norm = SmartClassifier.normalizePhoneNumber(item.text)
            val (title, sub) = ClipBridgeInCallService.resolveCallerDisplay(this, norm)
            val formatted = SmartClassifier.formatDisplay(norm, ContentType.PHONE)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(9), dp(2), dp(9))
                isClickable = true
                attachSoftPress()
                setOnClickListener {
                    digits.clear(); digits.append(norm); updateNumberDisplay()
                    selectTab(DialerTab.KEYPAD)
                }
            }
            row.addView(AppleUiComponents.iconBadge(this, R.drawable.ic_phone, colors.success, colors.successTint, 32, 16))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(6), 0) }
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
                textSize = 11.5f
                setTextColor(colors.textSecondary)
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(
                TextView(this).apply {
                    text = "+"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(colors.primary)
                    background = ovalDrawable(colors.primaryTint); attachSoftPress()
                    setOnClickListener { openSaveContactSheet(norm) }
                },
                LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(6) },
            )
            row.addView(AppleUiComponents.compactIconCircle(this, R.drawable.ic_phone, colors.onPrimary, colors.success, 30) {
                digits.clear(); digits.append(norm); updateNumberDisplay()
                ClipBridgeService.sendRemoteDial(this, norm)
                showLiveCard("Dialing via ${ClipBridgeService.peerName ?: "SIM phone"}…", "Encrypted call request sent", showEnd = true)
                selectTab(DialerTab.KEYPAD)
            })
            recentsWrap.addView(row)
            if (idx < phones.lastIndex) recentsWrap.addView(AppleUiComponents.divider(this, colors, 42))
        }
    }

    private fun loadContactsAsync() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            contactsWrap.removeAllViews()
            contactsWrap.addView(TextView(this).apply {
                text = "Allow Contacts access to search and dial saved contacts."
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(colors.textSecondary)
                setPadding(dp(12), dp(18), dp(12), dp(10))
            })
            contactsWrap.addView(
                AppleUiComponents.primaryButton(this, "Allow Contacts", colors, metrics, heightDp = 40) {
                    requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS)
                },
                LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(dp(12), 0, dp(12), dp(14)) },
            )
            return
        }
        thread(name = "cb-contacts") {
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
            allContacts = loaded.values.toList()
            runOnUiThread { renderContactsList() }
        }
    }

    private fun renderContactsList() {
        contactsWrap.removeAllViews()
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val q = contactQuery.trim().lowercase()
        val list = if (q.isEmpty()) allContacts else allContacts.filter {
            it.name.lowercase().contains(q) || it.number.contains(q)
        }
        if (list.isEmpty()) {
            contactsWrap.addView(TextView(this).apply {
                text = if (q.isEmpty()) "No saved contacts found" else "No matches for \"$contactQuery\""
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(colors.textSecondary)
                setPadding(dp(8), dp(22), dp(8), dp(22))
            })
            return
        }
        list.take(100).forEachIndexed { idx, entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(9), dp(2), dp(9))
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
            row.addView(initial, LinearLayout.LayoutParams(dp(34), dp(34)))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(6), 0) }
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
                textSize = 11.5f
                setTextColor(colors.textSecondary)
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(AppleUiComponents.compactIconCircle(this, R.drawable.ic_phone, colors.onPrimary, colors.success, 30) {
                digits.clear(); digits.append(entry.number); updateNumberDisplay()
                ClipBridgeService.sendRemoteDial(this, entry.number)
                showLiveCard("Dialing ${entry.name}…", "Sent to ${ClipBridgeService.peerName ?: "SIM phone"}", showEnd = true)
                selectTab(DialerTab.KEYPAD)
            })
            contactsWrap.addView(row)
            if (idx < minOf(list.size, 100) - 1) contactsWrap.addView(AppleUiComponents.divider(this, colors, 44))
        }
    }

    private fun placeLocalCallDirectly(number: String) {
        val clean = RemoteCallPolicy.sanitizeDialNumber(number) ?: number
        // CRITICAL: Mark as local/direct so OutgoingCallReceiver NEVER bounces this call to paired device!
        ClipBridgeService.markRemotePlacedCall(clean)
        val uri = Uri.parse("tel:${Uri.encode(clean)}")
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_CALL_PERMS)
            toast("Grant Phone Call permission to dial from this SIM")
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
                toast("Could not place call on this SIM")
            }
        }
    }

    /** Strictly calls from THIS device's own SIM card — never routes back through remote transfer! */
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
        if (requestCode == REQ_DEFAULT_DIALER) {
            renderDefaultDialerBadge()
            if (isDefaultDialer()) toast("Clipy Dialer set as Default Phone app!")
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
