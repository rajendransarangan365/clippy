package com.clipbridge.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telecom.Call
import android.text.TextUtils
import android.view.Gravity
import android.view.View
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

/**
 * Full Google-Dialer-inspired In-Call UI when Clipy Dialer is Default Phone App:
 *   - 2x3 Control Grid: Mute | Keypad (DTMF IVR) | Speaker↔Earpiece  /  Hold | Add Call | Merge (Conference)
 *   - Slide-in real carrier DTMF Keypad (for 190 / 198 / bank IVR menus) with typed-digit strip
 *   - 2-call Swap banner when a second call is active/held
 *   - Proper icons (Mic/Mic-Off, Loudspeaker/Earpiece, Dialpad, Pause, Add Call, Merge, Person, End Call)
 *   - Auto-clears heads-up notification while visible; persistent ongoing bar when minimized!
 */
class InCallActivity : Activity() {

    companion object {
        const val EXTRA_OPEN_KEYPAD = "open_keypad"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var keypadOpen = false
    private val dtmfDigits = StringBuilder()

    // Header / caller info
    private lateinit var secondaryBanner: LinearLayout
    private lateinit var secondaryText: TextView
    private lateinit var avatarWrap: FrameLayout
    private lateinit var avatarInitial: TextView
    private lateinit var avatarIcon: ImageView
    private lateinit var nameText: TextView
    private lateinit var subText: TextView
    private lateinit var stateText: TextView
    private lateinit var voiceBadgesRow: LinearLayout

    // Controls / keypad switcher
    private lateinit var controlsGrid: LinearLayout
    private lateinit var dtmfPanel: LinearLayout
    private lateinit var dtmfDigitsView: TextView
    private lateinit var incomingRow: LinearLayout
    private lateinit var endActiveBtn: LinearLayout

    // Control buttons
    private lateinit var muteBtn: CircleButton
    private lateinit var keypadBtn: CircleButton
    private lateinit var speakerBtn: CircleButton
    private lateinit var holdBtn: CircleButton
    private lateinit var addCallBtn: CircleButton
    private lateinit var mergeBtn: CircleButton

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
        // NOTE: Proximity WakeLock is owned by ClipBridgeInCallService so screen-off doesn't release while at ear!
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun buildUi() {
        val compact = resources.configuration.screenHeightDp <= 660
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#0B1020"))
            setPadding(dp(20), dp(if (compact) 28 else 48), dp(20), dp(if (compact) 24 else 40))
        }

        // Secondary Call / Swap Banner (shown only when 2+ calls are present)
        secondaryBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(Color.parseColor("#1D2740"), dpF(14f), Color.parseColor("#33FFFFFF"), 1)
            setPadding(dp(14), dp(9), dp(12), dp(9))
            visibility = View.GONE
        }
        secondaryText = TextView(this).apply {
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        secondaryBanner.addView(secondaryText, LinearLayout.LayoutParams(0, -2, 1f))
        secondaryBanner.addView(TextView(this).apply {
            text = "Swap"
            textSize = 12f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.parseColor("#7CE2FF"))
            background = roundedRect(Color.parseColor("#337CE2FF"), dpF(99f))
            setPadding(dp(12), dp(5), dp(12), dp(5))
            attachSoftPress()
            setOnClickListener { ClipBridgeInCallService.swapCalls() }
        })
        root.addView(secondaryBanner, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // Caller avatar
        val avSize = if (compact) 76 else 96
        avatarWrap = FrameLayout(this).apply {
            background = ovalDrawable(Color.parseColor("#2A3A5E"), Color.parseColor("#44FFFFFF"), 2)
        }
        avatarInitial = TextView(this).apply {
            textSize = if (compact) 30f else 38f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
        }
        avatarIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_person)
            setColorFilter(Color.parseColor("#DCE6FF"))
            visibility = View.GONE
        }
        avatarWrap.addView(avatarInitial, FrameLayout.LayoutParams(-1, -1))
        avatarWrap.addView(avatarIcon, FrameLayout.LayoutParams(dp(if (compact) 38 else 48), dp(if (compact) 38 else 48), Gravity.CENTER))
        root.addView(avatarWrap, LinearLayout.LayoutParams(dp(avSize), dp(avSize)))

        nameText = TextView(this).apply {
            text = "Incoming Call"
            textSize = if (compact) 22f else 26f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
            setPadding(0, dp(if (compact) 12 else 18), 0, dp(2))
        }
        subText = TextView(this).apply {
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#B0BACF"))
        }
        stateText = TextView(this).apply {
            text = "Ringing…"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7CE2FF"))
            setPadding(0, dp(4), 0, dp(4))
        }
        voiceBadgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(2), 0, dp(if (compact) 8 else 14))
        }
        root.addView(nameText)
        root.addView(subText)
        root.addView(stateText)
        root.addView(voiceBadgesRow)

        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        // 2x3 Google Dialer Controls Grid
        controlsGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(if (compact) 14 else 24))
        }
        val btnCircleDp = if (compact) 56 else 64
        val colWidthDp = if (compact) 94 else 104

        muteBtn = actionCircle(R.drawable.ic_mic, "Mute", Color.parseColor("#2C354A"), btnCircleDp) {
            ClipBridgeInCallService.toggleMute()
        }
        keypadBtn = actionCircle(R.drawable.ic_dialpad, "Keypad", Color.parseColor("#2C354A"), btnCircleDp) {
            keypadOpen = !keypadOpen
            render()
        }
        speakerBtn = actionCircle(R.drawable.ic_volume_up, "Speaker", Color.parseColor("#2C354A"), btnCircleDp) {
            ClipBridgeInCallService.toggleSpeaker()
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row1.addView(muteBtn.root, LinearLayout.LayoutParams(dp(colWidthDp), -2))
        row1.addView(keypadBtn.root, LinearLayout.LayoutParams(dp(colWidthDp), -2))
        row1.addView(speakerBtn.root, LinearLayout.LayoutParams(dp(colWidthDp), -2))

        holdBtn = actionCircle(R.drawable.ic_pause, "Hold", Color.parseColor("#2C354A"), btnCircleDp) {
            ClipBridgeInCallService.toggleHold()
        }
        addCallBtn = actionCircle(R.drawable.ic_add_call, "Add call", Color.parseColor("#2C354A"), btnCircleDp) {
            try {
                startActivity(
                    Intent(this, CallBridgeDialerActivity::class.java).apply {
                        putExtra(CallBridgeDialerActivity.EXTRA_ADD_CALL, true)
                    },
                )
            } catch (_: Throwable) {}
        }
        mergeBtn = actionCircle(R.drawable.ic_merge, "Merge", Color.parseColor("#2C354A"), btnCircleDp) {
            if (ClipBridgeInCallService.canMergeCalls()) {
                val ok = ClipBridgeInCallService.mergeCalls()
                if (!ok) Toast.makeText(this, "Carrier could not merge calls", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Tap 'Add call' first to start a conference call", Toast.LENGTH_SHORT).show()
            }
        }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(if (compact) 12 else 18), 0, 0)
        }
        row2.addView(holdBtn.root, LinearLayout.LayoutParams(dp(colWidthDp), -2))
        row2.addView(addCallBtn.root, LinearLayout.LayoutParams(dp(colWidthDp), -2))
        row2.addView(mergeBtn.root, LinearLayout.LayoutParams(dp(colWidthDp), -2))

        controlsGrid.addView(row1)
        controlsGrid.addView(row2)
        root.addView(controlsGrid)

        // Slide-in DTMF IVR Keypad (for 190 / 198 / banking IVRs!)
        dtmfPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(if (compact) 10 else 18))
        }
        dtmfDigitsView = TextView(this).apply {
            hint = "Enter IVR digits"
            textSize = if (compact) 20f else 24f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6D7891"))
            setPadding(dp(12), dp(2), dp(12), dp(if (compact) 6 else 10))
        }
        dtmfPanel.addView(dtmfDigitsView, LinearLayout.LayoutParams(-1, -2))

        val kDp = if (compact) 52 else 62
        val gapH = if (compact) 16 else 22
        val gapV = if (compact) 7 else 10
        val keys = listOf(
            listOf("1" to " ", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to " ", "0" to "+", "#" to " "),
        )
        keys.forEach { rowItems ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            rowItems.forEachIndexed { idx, (digit, sub) ->
                val btn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = ovalDrawable(Color.parseColor("#1E283D"), Color.parseColor("#2AFFFFFF"), 1)
                    isClickable = true
                    isFocusable = true
                    attachSoftPress()
                    addView(TextView(this@InCallActivity).apply {
                        text = digit; textSize = if (compact) 20f else 24f; includeFontPadding = false
                        typeface = AppleUiComponents.MEDIUM; setTextColor(Color.WHITE)
                    })
                    addView(TextView(this@InCallActivity).apply {
                        text = sub; textSize = 8.5f; includeFontPadding = false
                        setTextColor(Color.parseColor("#90A0BF"))
                    })
                    setOnClickListener {
                        ClipBridgeInCallService.playDtmf(digit[0])
                        dtmfDigits.append(digit)
                        dtmfDigitsView.text = dtmfDigits.toString()
                    }
                }
                r.addView(btn, LinearLayout.LayoutParams(dp(kDp), dp(kDp)).apply {
                    leftMargin = if (idx == 0) 0 else dp(gapH)
                })
            }
            dtmfPanel.addView(r, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(gapV) })
        }
        dtmfPanel.addView(TextView(this).apply {
            text = "Hide Keypad"
            textSize = 12.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.parseColor("#7CE2FF"))
            setPadding(dp(16), dp(5), dp(16), dp(5))
            background = roundedRect(Color.parseColor("#267CE2FF"), dpF(99f))
            attachSoftPress()
            setOnClickListener {
                keypadOpen = false
                render()
            }
        })
        root.addView(dtmfPanel)

        // Incoming Answer / Decline Row
        incomingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        incomingRow.addView(
            actionCircle(R.drawable.ic_call_end, "Decline", Color.parseColor("#FF3B30"), 68) {
                ClipBridgeInCallService.rejectOrDisconnect()
            }.root,
            LinearLayout.LayoutParams(dp(110), -2).apply { rightMargin = dp(48) },
        )
        incomingRow.addView(
            actionCircle(R.drawable.ic_phone, "Answer", Color.parseColor("#30D158"), 68) {
                ClipBridgeInCallService.answerCall()
            }.root,
            LinearLayout.LayoutParams(dp(110), -2),
        )
        root.addView(incomingRow)

        // Active End Call Button
        endActiveBtn = actionCircle(R.drawable.ic_call_end, "End Call", Color.parseColor("#FF3B30"), if (compact) 60 else 68) {
            ClipBridgeInCallService.rejectOrDisconnect()
        }.root.apply { visibility = View.GONE }
        root.addView(endActiveBtn, LinearLayout.LayoutParams(dp(110), -2))

        setContentView(root)
    }

    private data class CircleButton(
        val root: LinearLayout,
        val circle: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    private fun actionCircle(iconRes: Int, label: String, bgColor: Int, sizeDp: Int, onClick: () -> Unit): CircleButton {
        val iconView = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(Color.WHITE)
        }
        val circle = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = ovalDrawable(bgColor)
            addView(iconView, LinearLayout.LayoutParams(dp((sizeDp * 0.42f).toInt()), dp((sizeDp * 0.42f).toInt())))
        }
        val labelView = TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            setTextColor(Color.WHITE)
            setPadding(0, dp(6), 0, 0)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            attachSoftPress()
            addView(circle, LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
            addView(labelView)
            setOnClickListener { onClick() }
        }
        return CircleButton(container, circle, iconView, labelView)
    }

    private fun render() {
        val call = ClipBridgeInCallService.currentCall
        if (call == null) {
            finish()
            return
        }

        // Secondary call / Swap bar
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
            subText.text = "$confCount participants"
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

        // Compact avatar while IVR keypad is open so all 4 keypad rows fit comfortably on 16:9!
        avatarWrap.visibility = if (keypadOpen) View.GONE else View.VISIBLE

        val state = if (Build.VERSION.SDK_INT >= 23) call.state else Call.STATE_RINGING
        when (state) {
            Call.STATE_RINGING -> {
                stateText.text = "Incoming Call…"
                incomingRow.visibility = View.VISIBLE
                controlsGrid.visibility = View.GONE
                dtmfPanel.visibility = View.GONE
                endActiveBtn.visibility = View.GONE
            }
            Call.STATE_HOLDING -> {
                stateText.text = "On Hold"
                incomingRow.visibility = View.GONE
                controlsGrid.visibility = if (keypadOpen) View.GONE else View.VISIBLE
                dtmfPanel.visibility = if (keypadOpen) View.VISIBLE else View.GONE
                endActiveBtn.visibility = View.VISIBLE
            }
            Call.STATE_ACTIVE -> {
                val secs = if (ClipBridgeInCallService.callConnectedAtMs > 0L) {
                    ((System.currentTimeMillis() - ClipBridgeInCallService.callConnectedAtMs) / 1000L).coerceAtLeast(0L)
                } else 0L
                stateText.text = "%02d:%02d".format(secs / 60, secs % 60)
                incomingRow.visibility = View.GONE
                controlsGrid.visibility = if (keypadOpen) View.GONE else View.VISIBLE
                dtmfPanel.visibility = if (keypadOpen) View.VISIBLE else View.GONE
                endActiveBtn.visibility = View.VISIBLE
            }
            Call.STATE_DISCONNECTED -> {
                stateText.text = "Call Ended"
                finish()
            }
            else -> {
                stateText.text = "Calling…"
                incomingRow.visibility = View.GONE
                controlsGrid.visibility = if (keypadOpen) View.GONE else View.VISIBLE
                dtmfPanel.visibility = if (keypadOpen) View.VISIBLE else View.GONE
                endActiveBtn.visibility = View.VISIBLE
            }
        }

        val muted = ClipBridgeInCallService.isMuted
        muteBtn.circle.background = ovalDrawable(Color.parseColor(if (muted) "#0A84FF" else "#2C354A"))
        muteBtn.icon.setImageResource(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        muteBtn.label.text = if (muted) "Muted" else "Mute"

        keypadBtn.circle.background = ovalDrawable(Color.parseColor(if (keypadOpen) "#0A84FF" else "#2C354A"))

        val spk = ClipBridgeInCallService.isSpeakerOn
        speakerBtn.circle.background = ovalDrawable(Color.parseColor(if (spk) "#0A84FF" else "#2C354A"))
        speakerBtn.icon.setImageResource(if (spk) R.drawable.ic_earpiece else R.drawable.ic_volume_up)
        speakerBtn.label.text = if (spk) "Earpiece" else "Speaker"

        // Live HD / VoNR / VoLTE / Wi-Fi / 3G / 2G voice technology pills
        val badges = ClipBridgeInCallService.getVoiceTechBadges(this, call)
        voiceBadgesRow.removeAllViews()
        if (badges.isNotEmpty() && state != Call.STATE_DISCONNECTED) {
            badges.forEachIndexed { idx, tag ->
                val (bgHex, fgHex) = when (tag) {
                    "VoNR" -> "#3330D158" to "#7CE89A"
                    "VoLTE" -> "#330A84FF" to "#7CC2FF"
                    "Wi-Fi" -> "#3364D2FF" to "#8AE4FF"
                    "HD" -> "#33FFD60A" to "#FFE26A"
                    else -> "#2EFFFFFF" to "#DCE3F5"
                }
                voiceBadgesRow.addView(
                    TextView(this).apply {
                        text = tag
                        textSize = 10.5f
                        typeface = AppleUiComponents.MEDIUM
                        setTextColor(Color.parseColor(fgHex))
                        background = roundedRect(Color.parseColor(bgHex), dpF(99f), Color.parseColor(fgHex), 0)
                        setPadding(dp(9), dp(2), dp(9), dp(2))
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { if (idx > 0) leftMargin = dp(6) },
                )
            }
            voiceBadgesRow.visibility = View.VISIBLE
        } else {
            voiceBadgesRow.visibility = View.GONE
        }

        // Proximity sensor screen-off is safely managed by ClipBridgeInCallService
        ClipBridgeInCallService.updateProximityForCall(this)

        val held = ClipBridgeInCallService.isCallOnHold()
        holdBtn.circle.background = ovalDrawable(Color.parseColor(if (held) "#0A84FF" else "#2C354A"))
        holdBtn.label.text = if (held) "Resume" else "Hold"

        val canMerge = ClipBridgeInCallService.canMergeCalls()
        mergeBtn.root.alpha = if (canMerge) 1f else 0.45f
        mergeBtn.circle.background = ovalDrawable(Color.parseColor(if (canMerge) "#30D158" else "#2C354A"))
    }
}
