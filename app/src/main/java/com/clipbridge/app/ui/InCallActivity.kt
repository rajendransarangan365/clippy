package com.clipbridge.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.ClipBridgeInCallService
import com.clipbridge.app.R
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.SmartClassifier
import kotlin.math.abs

/**
 * Calm, reference-inspired In-Call UI (supports Light, Dark & System themes seamlessly).
 *   - Incoming call: soft backdrop, clean circular avatar, caller info + badge,
 *     and a Swipe-or-Tap Answer / Decline capsule bar.
 *   - Active call: clean caller header + timer, single rounded frosted 2x3 controls card
 *     (Mute, Keypad, Speaker, Hold, Add call, Merge), borderless DTMF keypad,
 *     and a soft red End Call capsule button.
 */
class InCallActivity : Activity() {

    companion object {
        const val EXTRA_OPEN_KEYPAD = "open_keypad"
    }

    private lateinit var colors: AppColors
    private val handler = Handler(Looper.getMainLooper())
    private var keypadOpen = false
    private val dtmfDigits = StringBuilder()

    // Header / caller info
    private lateinit var topBar: LinearLayout
    private lateinit var incomingStatusWrap: LinearLayout
    private lateinit var secondaryBanner: LinearLayout
    private lateinit var secondaryText: TextView
    private lateinit var avatarWrap: FrameLayout
    private lateinit var avatarInitial: TextView
    private lateinit var avatarIcon: ImageView
    private lateinit var nameText: TextView
    private lateinit var subText: TextView
    private lateinit var stateText: TextView
    private lateinit var voiceBadgesRow: LinearLayout

    // Active controls card / keypad switcher
    private lateinit var controlsCard: LinearLayout
    private lateinit var dtmfCard: LinearLayout
    private lateinit var dtmfDigitsView: TextView
    private lateinit var incomingSwipeWrap: FrameLayout
    private lateinit var endActiveBtn: LinearLayout

    // Control buttons
    private lateinit var muteBtn: GridControl
    private lateinit var keypadBtn: GridControl
    private lateinit var speakerBtn: GridControl
    private lateinit var holdBtn: GridControl
    private lateinit var addCallBtn: GridControl
    private lateinit var mergeBtn: GridControl

    private val ticker = object : Runnable {
        override fun run() {
            render()
            if (!isFinishing && ClipBridgeInCallService.currentCall != null) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Clipy)
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        colors = AppColors.of(this)
        if (intent?.getBooleanExtra(EXTRA_OPEN_KEYPAD, false) == true) keypadOpen = true
        buildUi()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_OPEN_KEYPAD, false) == true) {
            keypadOpen = true
            try { render() } catch (_: Throwable) {}
        }
    }

    override fun onResume() {
        super.onResume()
        ClipBridgeInCallService.setUiListener { runOnUiThread { try { render() } catch (_: Throwable) {} } }
        ClipBridgeInCallService.setInCallUiVisible(true)
        ClipBridgeInCallService.updateProximityForCall(this)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        ClipBridgeInCallService.setUiListener(null)
        ClipBridgeInCallService.setInCallUiVisible(false)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun buildUi() {
        val compact = resources.configuration.screenHeightDp <= 660
        if (Build.VERSION.SDK_INT < 30) {
            try {
                @Suppress("DEPRECATION") window.statusBarColor = Color.TRANSPARENT
                @Suppress("DEPRECATION") window.navigationBarColor = Color.TRANSPARENT
            } catch (_: Throwable) {}
        }

        val bgGradient = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (colors.isDark) {
                intArrayOf(Color.parseColor("#0F1526"), Color.parseColor("#090E1B"), Color.parseColor("#131C30"))
            } else {
                intArrayOf(Color.parseColor("#F5F7FB"), Color.parseColor("#FFFFFF"), Color.parseColor("#EEF3FA"))
            },
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = bgGradient
            setPadding(dp(20), dp(if (compact) 14 else 24), dp(20), dp(if (compact) 24 else 36))
        }

        // Top minimal chrome (minimize + more)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        val minBtn = AppleUiComponents.compactIconCircle(
            this, R.drawable.ic_link_chain, colors.textSecondary, Color.TRANSPARENT, 38, "Return to ClipBridge",
        ) {
            try {
                startActivity(Intent(this, com.clipbridge.app.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                })
            } catch (_: Throwable) {}
        }
        topBar.addView(minBtn)
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(
            AppleUiComponents.compactIconCircle(
                this, R.drawable.ic_more_horiz, colors.textSecondary, Color.TRANSPARENT, 38, "Call options",
            ) {
                try {
                    startActivity(Intent(this, CallBridgeDialerActivity::class.java).apply {
                        putExtra(CallBridgeDialerActivity.EXTRA_ADD_CALL, true)
                    })
                } catch (_: Throwable) {}
            },
        )
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // Incoming status dot + caption
        incomingStatusWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(if (compact) 4 else 12), 0, dp(if (compact) 8 else 14))
        }
        incomingStatusWrap.addView(
            View(this).apply { background = ovalDrawable(colors.primary) },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { bottomMargin = dp(8) },
        )
        incomingStatusWrap.addView(TextView(this).apply {
            text = "Incoming call"
            textSize = 14f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
        })
        root.addView(incomingStatusWrap)

        // Secondary Call / Swap Banner
        secondaryBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(colors.surface, dpF(16f), colors.divider, 1)
            setPadding(dp(14), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        secondaryText = TextView(this).apply {
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        secondaryBanner.addView(secondaryText, LinearLayout.LayoutParams(0, -2, 1f))
        secondaryBanner.addView(TextView(this).apply {
            text = "Swap"
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            background = roundedRect(colors.primaryTint, dpF(99f))
            setPadding(dp(12), dp(5), dp(12), dp(5))
            attachSoftPress()
            setOnClickListener { ClipBridgeInCallService.swapCalls() }
        })
        root.addView(secondaryBanner, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // Clean circular caller avatar
        val avSize = if (compact) 88 else 112
        avatarWrap = FrameLayout(this).apply {
            background = ovalDrawable(colors.surfaceSecondary, colors.divider, dp(2))
            if (!colors.isDark) applyElevation(this, dpF(3f))
        }
        avatarInitial = TextView(this).apply {
            textSize = if (compact) 34f else 42f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
        }
        avatarIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_person)
            setColorFilter(colors.primary)
            visibility = View.GONE
        }
        avatarWrap.addView(avatarInitial, FrameLayout.LayoutParams(-1, -1))
        avatarWrap.addView(avatarIcon, FrameLayout.LayoutParams(dp(if (compact) 42 else 52), dp(if (compact) 42 else 52), Gravity.CENTER))
        root.addView(avatarWrap, LinearLayout.LayoutParams(dp(avSize), dp(avSize)).apply {
            topMargin = dp(if (compact) 6 else 14)
        })

        nameText = TextView(this).apply {
            text = "Calling…"
            textSize = if (compact) 23f else 26f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(0, dp(if (compact) 14 else 20), 0, dp(4))
        }
        subText = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
        }
        stateText = TextView(this).apply {
            text = "00:00"
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(0, dp(6), 0, dp(4))
        }
        voiceBadgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(if (compact) 6 else 12))
        }
        root.addView(nameText)
        root.addView(subText)
        root.addView(stateText)
        root.addView(voiceBadgesRow)

        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        // Rounded Frosted 2x3 Active Call Controls Card (reference screen 2!)
        controlsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            background = roundedRect(
                fillColor = if (colors.isDark) Color.parseColor("#E6172235") else Color.parseColor("#F5FFFFFF"),
                radiusPx = dpF(24f),
                strokeColor = colors.divider,
                strokeWidthPx = 1,
            )
            if (!colors.isDark) applyElevation(this, dpF(2f))
            setPadding(dp(if (compact) 12 else 18), dp(if (compact) 18 else 24), dp(if (compact) 12 else 18), dp(if (compact) 18 else 24))
        }
        val iconWrapDp = if (compact) 48 else 54

        muteBtn = gridControl(R.drawable.ic_mic, "Mute", iconWrapDp) { ClipBridgeInCallService.toggleMute() }
        keypadBtn = gridControl(R.drawable.ic_dialpad, "Keypad", iconWrapDp) { keypadOpen = !keypadOpen; render() }
        speakerBtn = gridControl(R.drawable.ic_volume_up, "Speaker", iconWrapDp) { ClipBridgeInCallService.toggleSpeaker() }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row1.addView(muteBtn.root, LinearLayout.LayoutParams(0, -2, 1f))
        row1.addView(keypadBtn.root, LinearLayout.LayoutParams(0, -2, 1f))
        row1.addView(speakerBtn.root, LinearLayout.LayoutParams(0, -2, 1f))

        holdBtn = gridControl(R.drawable.ic_pause, "Hold", iconWrapDp) { ClipBridgeInCallService.toggleHold() }
        addCallBtn = gridControl(R.drawable.ic_add_call, "Add call", iconWrapDp) {
            try {
                startActivity(
                    Intent(this, CallBridgeDialerActivity::class.java).apply {
                        putExtra(CallBridgeDialerActivity.EXTRA_ADD_CALL, true)
                    },
                )
            } catch (_: Throwable) {}
        }
        mergeBtn = gridControl(R.drawable.ic_merge, "Merge", iconWrapDp) {
            if (ClipBridgeInCallService.canMergeCalls()) {
                val ok = ClipBridgeInCallService.mergeCalls()
                if (!ok) Toast.makeText(this, "Could not merge calls on this carrier", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Tap 'Add call' first to merge calls", Toast.LENGTH_SHORT).show()
            }
        }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(if (compact) 16 else 22), 0, 0)
        }
        row2.addView(holdBtn.root, LinearLayout.LayoutParams(0, -2, 1f))
        row2.addView(addCallBtn.root, LinearLayout.LayoutParams(0, -2, 1f))
        row2.addView(mergeBtn.root, LinearLayout.LayoutParams(0, -2, 1f))

        controlsCard.addView(row1, LinearLayout.LayoutParams(-1, -2))
        controlsCard.addView(row2, LinearLayout.LayoutParams(-1, -2))
        root.addView(controlsCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (compact) 20 else 28) })

        // Clean borderless DTMF Keypad card (matches reference screen 3!)
        dtmfCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            background = roundedRect(
                fillColor = if (colors.isDark) Color.parseColor("#E6172235") else Color.parseColor("#F5FFFFFF"),
                radiusPx = dpF(24f),
                strokeColor = colors.divider,
                strokeWidthPx = 1,
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        dtmfDigitsView = TextView(this).apply {
            hint = "Enter digits"
            textSize = if (compact) 22f else 26f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textTertiary)
            setPadding(dp(12), dp(2), dp(12), dp(8))
        }
        dtmfCard.addView(dtmfDigitsView, LinearLayout.LayoutParams(-1, -2))

        val keys = listOf(
            listOf("1" to " ", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to " ", "0" to "+", "#" to " "),
        )
        keys.forEach { rowItems ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            rowItems.forEach { (digit, sub) ->
                val btn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    minimumHeight = dp(if (compact) 48 else 58)
                    attachSoftPress()
                    addView(TextView(this@InCallActivity).apply {
                        text = digit; textSize = if (compact) 22f else 26f; includeFontPadding = false
                        typeface = AppleUiComponents.REGULAR; setTextColor(colors.textPrimary)
                    })
                    addView(TextView(this@InCallActivity).apply {
                        text = sub; textSize = 9.5f; includeFontPadding = false
                        setTextColor(colors.textSecondary)
                    })
                    setOnClickListener {
                        ClipBridgeInCallService.playDtmf(digit[0])
                        dtmfDigits.append(digit)
                        dtmfDigitsView.text = dtmfDigits.toString()
                    }
                }
                r.addView(btn, LinearLayout.LayoutParams(0, -2, 1f))
            }
            dtmfCard.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }
        dtmfCard.addView(TextView(this).apply {
            text = "Hide Keypad"
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(16), dp(7), dp(16), dp(7))
            background = roundedRect(colors.primaryTint, dpF(99f))
            attachSoftPress()
            setOnClickListener { keypadOpen = false; render() }
        })
        root.addView(dtmfCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (compact) 16 else 22) })

        // Incoming Swipe-or-Tap Answer / Decline Capsule Bar (reference screens 1 & 4!)
        incomingSwipeWrap = buildSwipeAnswerBar()
        root.addView(incomingSwipeWrap, LinearLayout.LayoutParams(-1, dp(74)).apply { bottomMargin = dp(8) })

        // Active End Call Capsule Button (reference screen 2!)
        endActiveBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedRect(colors.danger, dpF(99f))
            isClickable = true
            isFocusable = true
            contentDescription = "End call"
            visibility = View.GONE
            attachSoftPress()
            addView(
                ImageView(this@InCallActivity).apply {
                    setImageResource(R.drawable.ic_call_end)
                    setColorFilter(Color.WHITE)
                },
                LinearLayout.LayoutParams(dp(26), dp(26)),
            )
            setOnClickListener { ClipBridgeInCallService.rejectOrDisconnect() }
        }
        root.addView(endActiveBtn, LinearLayout.LayoutParams(dp(78), dp(54)).apply { bottomMargin = dp(8) })

        root.setOnApplyWindowInsetsListener { _, insets ->
            val (topPad, botPad, leftPad, rightPad) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                listOf(sb.top, sb.bottom, sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            root.setPadding(dp(20) + leftPad, topPad + dp(if (compact) 10 else 16), dp(20) + rightPad, botPad + dp(if (compact) 18 else 28))
            insets
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (!colors.isDark) mask else 0, mask)
            } catch (_: Throwable) {}
        }
    }

    private fun buildSwipeAnswerBar(): FrameLayout {
        val bar = FrameLayout(this).apply {
            background = roundedRect(
                fillColor = if (colors.isDark) Color.parseColor("#CC1B2436") else Color.parseColor("#E6FFFFFF"),
                radiusPx = dpF(99f),
                strokeColor = colors.divider,
                strokeWidthPx = 1,
            )
            if (!colors.isDark) applyElevation(this, dpF(3f))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        val hintText = TextView(this).apply {
            text = "Swipe to answer"
            textSize = 14.5f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textSecondary)
        }
        bar.addView(hintText, FrameLayout.LayoutParams(-1, -1))

        val ansBtn = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = ovalDrawable(colors.success)
            contentDescription = "Answer call"
            addView(ImageView(this@InCallActivity).apply {
                setImageResource(R.drawable.ic_phone)
                setColorFilter(Color.WHITE)
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
        }
        val decBtn = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = ovalDrawable(colors.danger)
            contentDescription = "Decline call"
            addView(ImageView(this@InCallActivity).apply {
                setImageResource(R.drawable.ic_call_end)
                setColorFilter(Color.WHITE)
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
        }

        // Supports BOTH effortless swipe AND instant tap!
        attachHorizontalAction(ansBtn, triggerRight = true, hintText, "Release to answer") {
            ClipBridgeInCallService.answerCall()
        }
        attachHorizontalAction(decBtn, triggerRight = false, hintText, "Release to decline") {
            ClipBridgeInCallService.rejectOrDisconnect()
        }

        bar.addView(ansBtn, FrameLayout.LayoutParams(dp(54), dp(54), Gravity.START or Gravity.CENTER_VERTICAL))
        bar.addView(decBtn, FrameLayout.LayoutParams(dp(54), dp(54), Gravity.END or Gravity.CENTER_VERTICAL))
        return bar
    }

    private fun attachHorizontalAction(
        view: View,
        triggerRight: Boolean,
        hintText: TextView,
        activeHint: String,
        onTrigger: () -> Unit,
    ) {
        var downX = 0f
        var moved = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val clamped = if (triggerRight) dx.coerceIn(0f, dpF(110f)) else dx.coerceIn(-dpF(110f), 0f)
                    if (abs(dx) > dpF(8f)) moved = true
                    v.translationX = clamped
                    hintText.text = if (abs(clamped) > dpF(60f)) activeHint else "Swipe to answer"
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - downX
                    val triggered = !moved || (triggerRight && dx > dpF(58f)) || (!triggerRight && dx < -dpF(58f))
                    v.animate().translationX(0f).setDuration(140L).start()
                    hintText.text = "Swipe to answer"
                    if (triggered) onTrigger()
                    true
                }
                else -> false
            }
        }
    }

    private data class GridControl(
        val root: LinearLayout,
        val circle: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    private fun gridControl(iconRes: Int, label: String, sizeDp: Int, onClick: () -> Unit): GridControl {
        val iconView = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(colors.textPrimary)
        }
        val circle = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = ovalDrawable(Color.TRANSPARENT)
            addView(iconView, LinearLayout.LayoutParams(dp(24), dp(24)))
        }
        val labelView = TextView(this).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            maxLines = 1
            typeface = AppleUiComponents.REGULAR
            setTextColor(colors.textSecondary)
            setPadding(0, dp(4), 0, 0)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = label
            attachSoftPress()
            addView(circle, LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
            addView(labelView)
            setOnClickListener { onClick() }
        }
        return GridControl(container, circle, iconView, labelView)
    }

    private fun render() {
        val call = ClipBridgeInCallService.currentCall
        if (call == null) {
            finish()
            return
        }

        val other = ClipBridgeInCallService.getSecondaryCall()
        if (other != null && Build.VERSION.SDK_INT >= 23) {
            val otherNum = other.details?.handle?.schemeSpecificPart.orEmpty()
            val (oName, _) = ClipBridgeInCallService.resolveCallerDisplay(this, otherNum)
            val oState = if (other.state == Call.STATE_HOLDING) "On hold" else "Active"
            secondaryText.text = "$oName · $oState"
            secondaryBanner.visibility = View.VISIBLE
        } else {
            secondaryBanner.visibility = View.GONE
        }

        val confCount = ClipBridgeInCallService.getConferenceCount(call)
        if (confCount > 1) {
            nameText.text = "Conference Call"
            subText.text = "$confCount people"
            avatarInitial.text = "$confCount"
            avatarInitial.visibility = View.VISIBLE
            avatarIcon.visibility = View.GONE
        } else {
            val num = if (Build.VERSION.SDK_INT >= 23) call.details?.handle?.schemeSpecificPart.orEmpty() else ""
            val (display, sub) = ClipBridgeInCallService.resolveCallerDisplay(this, num)
            val hasLetters = display.any { it.isLetter() }
            if (hasLetters) {
                nameText.text = display
                subText.text = if (sub.isNotBlank()) SmartClassifier.formatDisplay(sub, ContentType.PHONE) else ""
                avatarInitial.text = display.firstOrNull { it.isLetter() }?.uppercase() ?: ""
                avatarInitial.visibility = View.VISIBLE
                avatarIcon.visibility = View.GONE
            } else {
                nameText.text = SmartClassifier.formatDisplay(display, ContentType.PHONE)
                subText.text = ""
                avatarInitial.visibility = View.GONE
                avatarIcon.visibility = View.VISIBLE
            }
        }

        val state = if (Build.VERSION.SDK_INT >= 23) call.state else Call.STATE_RINGING
        avatarWrap.visibility = if (keypadOpen && state != Call.STATE_RINGING) View.GONE else View.VISIBLE

        when (state) {
            Call.STATE_RINGING -> {
                incomingStatusWrap.visibility = View.VISIBLE
                topBar.visibility = View.GONE
                stateText.visibility = View.GONE
                incomingSwipeWrap.visibility = View.VISIBLE
                controlsCard.visibility = View.GONE
                dtmfCard.visibility = View.GONE
                endActiveBtn.visibility = View.GONE
            }
            Call.STATE_HOLDING -> {
                incomingStatusWrap.visibility = View.GONE
                topBar.visibility = View.VISIBLE
                stateText.visibility = View.VISIBLE
                stateText.text = "On hold"
                incomingSwipeWrap.visibility = View.GONE
                controlsCard.visibility = if (keypadOpen) View.GONE else View.VISIBLE
                dtmfCard.visibility = if (keypadOpen) View.VISIBLE else View.GONE
                endActiveBtn.visibility = View.VISIBLE
            }
            Call.STATE_ACTIVE -> {
                incomingStatusWrap.visibility = View.GONE
                topBar.visibility = View.VISIBLE
                stateText.visibility = View.VISIBLE
                val secs = if (ClipBridgeInCallService.callConnectedAtMs > 0L) {
                    ((System.currentTimeMillis() - ClipBridgeInCallService.callConnectedAtMs) / 1000L).coerceAtLeast(0L)
                } else 0L
                stateText.text = "%02d:%02d".format(secs / 60, secs % 60)
                incomingSwipeWrap.visibility = View.GONE
                controlsCard.visibility = if (keypadOpen) View.GONE else View.VISIBLE
                dtmfCard.visibility = if (keypadOpen) View.VISIBLE else View.GONE
                endActiveBtn.visibility = View.VISIBLE
            }
            Call.STATE_DISCONNECTED -> {
                stateText.text = "Call ended"
                finish()
            }
            else -> {
                incomingStatusWrap.visibility = View.GONE
                topBar.visibility = View.VISIBLE
                stateText.visibility = View.VISIBLE
                stateText.text = "Calling…"
                incomingSwipeWrap.visibility = View.GONE
                controlsCard.visibility = if (keypadOpen) View.GONE else View.VISIBLE
                dtmfCard.visibility = if (keypadOpen) View.VISIBLE else View.GONE
                endActiveBtn.visibility = View.VISIBLE
            }
        }

        val muted = ClipBridgeInCallService.isMuted
        muteBtn.circle.background = ovalDrawable(if (muted) colors.primaryTint else Color.TRANSPARENT)
        muteBtn.icon.setImageResource(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        muteBtn.icon.setColorFilter(if (muted) colors.primary else colors.textPrimary)
        muteBtn.label.text = if (muted) "Muted" else "Mute"
        muteBtn.label.setTextColor(if (muted) colors.primary else colors.textSecondary)

        keypadBtn.circle.background = ovalDrawable(if (keypadOpen) colors.primaryTint else Color.TRANSPARENT)
        keypadBtn.icon.setColorFilter(if (keypadOpen) colors.primary else colors.textPrimary)
        keypadBtn.label.setTextColor(if (keypadOpen) colors.primary else colors.textSecondary)

        val spk = ClipBridgeInCallService.isSpeakerOn
        speakerBtn.circle.background = ovalDrawable(if (spk) colors.primaryTint else Color.TRANSPARENT)
        speakerBtn.icon.setImageResource(if (spk) R.drawable.ic_earpiece else R.drawable.ic_volume_up)
        speakerBtn.icon.setColorFilter(if (spk) colors.primary else colors.textPrimary)
        speakerBtn.label.text = if (spk) "Earpiece" else "Speaker"
        speakerBtn.label.setTextColor(if (spk) colors.primary else colors.textSecondary)

        val held = ClipBridgeInCallService.isCallOnHold()
        holdBtn.circle.background = ovalDrawable(if (held) colors.primaryTint else Color.TRANSPARENT)
        holdBtn.icon.setColorFilter(if (held) colors.primary else colors.textPrimary)
        holdBtn.label.text = if (held) "Resume" else "Hold"
        holdBtn.label.setTextColor(if (held) colors.primary else colors.textSecondary)

        val canMerge = ClipBridgeInCallService.canMergeCalls()
        mergeBtn.root.alpha = if (canMerge) 1f else 0.45f
        mergeBtn.circle.background = ovalDrawable(if (canMerge) colors.successTint else Color.TRANSPARENT)
        mergeBtn.icon.setColorFilter(if (canMerge) colors.success else colors.textPrimary)

        val badges = ClipBridgeInCallService.getVoiceTechBadges(this, call)
        voiceBadgesRow.removeAllViews()
        if (badges.isNotEmpty() && state != Call.STATE_DISCONNECTED) {
            badges.forEachIndexed { idx, tag ->
                voiceBadgesRow.addView(
                    TextView(this).apply {
                        text = tag
                        textSize = 11.5f
                        typeface = AppleUiComponents.MEDIUM
                        setTextColor(colors.textSecondary)
                        background = roundedRect(colors.surfaceSecondary, dpF(99f))
                        setPadding(dp(11), dp(3), dp(11), dp(3))
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { if (idx > 0) leftMargin = dp(6) },
                )
            }
            voiceBadgesRow.visibility = View.VISIBLE
        } else {
            voiceBadgesRow.visibility = View.GONE
        }

        ClipBridgeInCallService.updateProximityForCall(this)
    }
}
