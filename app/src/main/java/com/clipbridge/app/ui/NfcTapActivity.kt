package com.clipbridge.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.Ndef
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.BridgeProtocol
import com.clipbridge.app.ClipBridgePrefs
import com.clipbridge.app.ClipBridgeService
import com.clipbridge.app.NfcHceService
import com.clipbridge.app.R
import com.clipbridge.app.RecentClipStore
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.ModePolicy
import com.clipbridge.app.core.SmartClassifier

/**
 * HarmonyOS "Super Device"-inspired interactive NFC Tap & Share screen.
 * Two clear modes:
 *   - SEND (HCE preferred service): broadcasts latest copied number/clip cleanly over NFC!
 *   - RECEIVE (Reader Mode with NO_PLATFORM_SOUNDS): reads incoming tap directly, bypassing
 *     Android 9's broken system TAG_DISCOVERED chooser (fixes Moto Z2 Force Rapido crash too!).
 *
 * Also launched automatically when another phone taps ClipBridge via `application/vnd.clipbridge.clip`!
 */
class NfcTapActivity : Activity(), NfcAdapter.ReaderCallback {

    companion object {
        const val EXTRA_INITIAL_MODE = "nfc_initial_mode" // "send" | "receive"
        const val EXTRA_RESULT_TEXT = "nfc_result_text"
        const val EXTRA_RESULT_SENT = "nfc_result_sent"
        const val EXTRA_RESULT_PHONE = "nfc_result_phone"

        fun launch(ctx: Context, mode: String = "send") {
            ctx.startActivity(
                Intent(ctx, NfcTapActivity::class.java).apply {
                    putExtra(EXTRA_INITIAL_MODE, mode)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
            )
        }

        fun launchResult(ctx: Context, text: String, isSent: Boolean, isPhone: Boolean) {
            ctx.startActivity(
                Intent(ctx, NfcTapActivity::class.java).apply {
                    putExtra(EXTRA_RESULT_TEXT, text)
                    putExtra(EXTRA_RESULT_SENT, isSent)
                    putExtra(EXTRA_RESULT_PHONE, isPhone)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
            )
        }
    }

    private enum class Mode { SEND, RECEIVE }

    private lateinit var colors: AppColors
    private lateinit var metrics: LayoutMetrics
    private lateinit var clipboard: ClipboardManager
    private var nfcAdapter: NfcAdapter? = null
    private var cardEmulation: CardEmulation? = null
    private val handler = Handler(Looper.getMainLooper())

    private var mode = Mode.SEND
    private var currentClip: String = ""
    private var showingResult = false

    private lateinit var blobView: FluidBlobView
    private lateinit var sendTabBtn: TextView
    private lateinit var receiveTabBtn: TextView
    private lateinit var headlineText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var clipCardText: TextView
    private lateinit var pasteChip: TextView
    private lateinit var resultActionsRow: LinearLayout
    private lateinit var secondaryActionBtn: LinearLayout
    private lateinit var nextTapHint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Clipy)
        super.onCreate(savedInstanceState)
        // Keep screen awake while tapping so Android 9 HCE discovery never shuts off mid-tap!
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        colors = AppColors.of(this)
        metrics = LayoutMetrics.of(this)
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        nfcAdapter = try { NfcAdapter.getDefaultAdapter(this) } catch (_: Throwable) { null }
        cardEmulation = try { nfcAdapter?.let { CardEmulation.getInstance(it) } } catch (_: Throwable) { null }

        val extraMode = intent?.getStringExtra(EXTRA_INITIAL_MODE)
        mode = when (extraMode) {
            "receive" -> {
                ClipBridgePrefs.setDeviceMode(this, DeviceMode.RECEIVE)
                Mode.RECEIVE
            }
            "send" -> {
                ClipBridgePrefs.setDeviceMode(this, DeviceMode.SEND)
                Mode.SEND
            }
            else -> if (ClipBridgePrefs.isReceiveMode(this)) Mode.RECEIVE else Mode.SEND
        }
        buildUi()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        NfcHceService.onTagReadListener = { sentText ->
            runOnUiThread {
                if (mode == Mode.SEND) onTransferSuccess(sentText, isSent = true)
            }
        }
        mode = if (ClipBridgePrefs.isReceiveMode(this)) Mode.RECEIVE else Mode.SEND
        styleSegmentedControl()
        if (mode == Mode.SEND) syncLiveClipboard()
        applyNfcMode()
    }

    override fun onPause() {
        NfcHceService.onTagReadListener = null
        disableReader()
        clearPreferredHce()
        super.onPause()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // Launched directly from HCE sent notification
        val resultText = intent.getStringExtra(EXTRA_RESULT_TEXT)
        if (!resultText.isNullOrBlank()) {
            val isSent = intent.getBooleanExtra(EXTRA_RESULT_SENT, false)
            onTransferSuccess(resultText, isSent)
            return
        }
        // Launched automatically via NFC NDEF_DISCOVERED (`application/vnd.clipbridge.clip` or `text/plain`)
        if (intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {
            @Suppress("DEPRECATION")
            val raw = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
            val msg = raw?.firstOrNull() as? NdefMessage
            val extracted = msg?.let { NfcHceService.extractClipFromNdef(it) }
            if (!extracted.isNullOrBlank()) {
                onTransferSuccess(extracted, isSent = false)
            }
        }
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

        // Top close + mode segmented pill
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(10), dp(metrics.screenPadH), dp(8))
        }
        topBar.addView(TextView(this).apply {
            text = "‹ Back"
            textSize = 16f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(4), dp(6), dp(10), dp(6))
            attachSoftPress()
            setOnClickListener { finish() }
        })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        val segWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = roundedRect(colors.surfaceSecondary, dpF(99f))
        }
        sendTabBtn = TextView(this).apply {
            text = "Send"
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(6), dp(18), dp(6))
            setOnClickListener { switchMode(Mode.SEND) }
        }
        receiveTabBtn = TextView(this).apply {
            text = "Receive"
            textSize = 13f
            typeface = AppleUiComponents.MEDIUM
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(6), dp(18), dp(6))
            setOnClickListener { switchMode(Mode.RECEIVE) }
        }
        segWrap.addView(sendTabBtn)
        segWrap.addView(receiveTabBtn)
        topBar.addView(segWrap)
        shell.addView(topBar)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(metrics.screenPadH), dp(8), dp(metrics.screenPadH), dp(22))
        }

        // HarmonyOS fluid metaball canvas
        val blobSize = dp(if (metrics.isCompact) 210 else 280)
        blobView = FluidBlobView(this).apply {
            applyTheme(colors)
            onMagneticPullThreshold = {
                hapticTick()
                triggerRipple()
            }
        }
        body.addView(blobView, LinearLayout.LayoutParams(blobSize, blobSize))

        headlineText = TextView(this).apply {
            text = "Ready to Tap"
            textSize = if (metrics.isCompact) 21f else 25f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        }
        subtitleText = TextView(this).apply {
            text = "Hold the backs of both phones together"
            textSize = metrics.bodySp - 0.5f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(dp(12), dp(4), dp(12), dp(14))
        }
        body.addView(headlineText)
        body.addView(subtitleText)

        // Staged / Received clipboard card
        val clipCard = AppleUiComponents.groupedCard(this, colors, metrics)
        val cardHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cardHead.addView(
            TextView(this).apply {
                text = "CLIPBOARD"
                textSize = metrics.sectionHeaderSp
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.textSecondary)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        pasteChip = TextView(this).apply {
            text = "Use Clipboard"
            textSize = metrics.captionSp
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = roundedRect(colors.primaryTint, dpF(99f))
            attachSoftPress()
            setOnClickListener {
                syncLiveClipboard(showEmptyToast = true)
                hapticTick()
                blobView.triggerRipple()
            }
        }
        cardHead.addView(pasteChip)
        clipCard.addView(cardHead)

        clipCardText = TextView(this).apply {
            text = "Nothing copied yet"
            textSize = if (metrics.isCompact) 18f else 21f
            gravity = Gravity.CENTER
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        clipCard.addView(clipCardText)

        resultActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        resultActionsRow.addView(
            AppleUiComponents.primaryButton(this, "Copy", colors, metrics, iconRes = R.drawable.ic_copy, heightDp = 42) {
                if (currentClip.isNotBlank()) {
                    copyToClipboard(currentClip)
                    hapticTick()
                    toast("Copied to clipboard")
                }
            },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) },
        )
        secondaryActionBtn = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        resultActionsRow.addView(secondaryActionBtn, LinearLayout.LayoutParams(0, dp(42), 1f))
        clipCard.addView(resultActionsRow)

        nextTapHint = TextView(this).apply {
            text = "Tap here to wait for another transfer"
            textSize = metrics.captionSp
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(8), dp(10), dp(8), dp(2))
            visibility = View.GONE
            attachSoftPress()
            setOnClickListener {
                showingResult = false
                resultActionsRow.visibility = View.GONE
                nextTapHint.visibility = View.GONE
                applyNfcMode()
            }
        }
        clipCard.addView(nextTapHint)

        body.addView(clipCard, LinearLayout.LayoutParams(-1, -2))

        // Helpful note when NFC hardware is off or absent
        val adapter = nfcAdapter
        if (adapter == null) {
            body.addView(TextView(this).apply {
                text = "NFC is not available on this phone. Use Bluetooth or QR pairing instead."
                textSize = metrics.captionSp
                gravity = Gravity.CENTER
                setTextColor(colors.warning)
                setPadding(dp(12), dp(14), dp(12), 0)
            })
        } else if (!adapter.isEnabled) {
            body.addView(
                AppleUiComponents.secondaryButton(this, "Turn On NFC in Settings", colors, metrics, heightDp = 40, tintColor = colors.warning, bgColor = colors.warningTint) {
                    try { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) } catch (_: Exception) {}
                },
                LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(12) },
            )
        }

        scroll.addView(body)
        shell.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        shell.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom, left, right) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                listOf(sb.top, sb.bottom, sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            topBar.setPadding(dp(metrics.screenPadH) + left, top + dp(8), dp(metrics.screenPadH) + right, dp(6))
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
        styleSegmentedControl()
    }

    private fun switchMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        showingResult = false
        resultActionsRow.visibility = View.GONE
        nextTapHint.visibility = View.GONE
        ClipBridgePrefs.setDeviceMode(
            this,
            if (newMode == Mode.RECEIVE) DeviceMode.RECEIVE else DeviceMode.SEND,
        )
        resultActionsRow.visibility = View.GONE
        hapticTick()
        styleSegmentedControl()
        if (mode == Mode.SEND) syncLiveClipboard()
        applyNfcMode()
    }

    private fun styleSegmentedControl() {
        val sendOn = mode == Mode.SEND
        sendTabBtn.background = if (sendOn) roundedRect(colors.surface, dpF(99f)) else null
        sendTabBtn.setTextColor(if (sendOn) colors.textPrimary else colors.textSecondary)
        receiveTabBtn.background = if (!sendOn) roundedRect(colors.surface, dpF(99f)) else null
        receiveTabBtn.setTextColor(if (!sendOn) colors.textPrimary else colors.textSecondary)
    }

    private fun applyNfcMode() {
        val adapter = nfcAdapter
        if (adapter == null || !adapter.isEnabled) {
            headlineText.text = "NFC Unavailable"
            subtitleText.text = if (adapter == null) "This phone has no NFC hardware" else "Turn NFC on in Settings to tap"
            blobView.setState(FluidBlobView.State.RETRY)
            return
        }
        val deviceMode = if (mode == Mode.RECEIVE) DeviceMode.RECEIVE else DeviceMode.SEND
        if (!ModePolicy.shouldEnableNfcReader(deviceMode)) {
            // SEND mode: HCE ONLY — never enable Reader Mode so sender cannot accidentally read receiver!
            disableReader()
            enablePreferredHce()
            if (!showingResult) {
                headlineText.text = "Ready to Send"
                subtitleText.text = "Sender only · Hold back to a phone in Receive Mode"
                blobView.setState(FluidBlobView.State.READY_SEND)
                pasteChip.visibility = View.VISIBLE
                resultActionsRow.visibility = View.GONE
                nextTapHint.visibility = View.GONE
            }
        } else {
            // RECEIVE mode: Reader ONLY — HCE politely declines so receiver NEVER sends its clipboard!
            clearPreferredHce()
            enableReader()
            if (!showingResult) {
                headlineText.text = "Listening for Tap"
                subtitleText.text = "Receiver only · Hold back to a phone in Send Mode"
                blobView.setState(FluidBlobView.State.READY_RECEIVE)
                pasteChip.visibility = View.GONE
                clipCardText.text = "Waiting for sender…"
                clipCardText.setTextColor(colors.textTertiary)
                resultActionsRow.visibility = View.GONE
                nextTapHint.visibility = View.GONE
            }
        }
    }

    private fun syncLiveClipboard(showEmptyToast: Boolean = false) {
        if (mode != Mode.SEND) return
        val live = try {
            if (clipboard.hasPrimaryClip()) clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() else null
        } catch (_: Throwable) { null }
        val chosen = live?.takeIf { it.isNotBlank() } ?: RecentClipStore.getNfcItem()?.text.orEmpty()
        if (chosen.isNotBlank()) {
            currentClip = chosen
            val cls = SmartClassifier.classify(chosen)
            val type = if (cls.contentType == ContentType.PHONE) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
            RecentClipStore.record(chosen, type, "clipboard", status = "Staged")
            ClipBridgePrefs.setNfcStagedClip(this, chosen, type)
            clipCardText.text = if (cls.contentType == ContentType.PHONE) SmartClassifier.formatDisplay(chosen, cls.contentType) else chosen
            clipCardText.setTextColor(colors.textPrimary)
        } else {
            clipCardText.text = "Nothing copied yet"
            clipCardText.setTextColor(colors.textTertiary)
            if (showEmptyToast) toast("Clipboard is empty")
        }
    }

    private fun enablePreferredHce() {
        try {
            cardEmulation?.setPreferredService(this, ComponentName(this, NfcHceService::class.java))
        } catch (_: Throwable) {}
    }

    private fun clearPreferredHce() {
        try { cardEmulation?.unsetPreferredService(this) } catch (_: Throwable) {}
    }

    private fun enableReader() {
        try {
            // FLAG_READER_NO_PLATFORM_SOUNDS lets us drive crisp custom HarmonyOS haptics instead!
            nfcAdapter?.enableReaderMode(
                this,
                this,
                NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                null,
            )
        } catch (_: Throwable) {}
    }

    private fun disableReader() {
        try { nfcAdapter?.disableReaderMode(this) } catch (_: Throwable) {}
    }

    override fun onTagDiscovered(tag: Tag?) {
        if (tag == null || mode != Mode.RECEIVE) return
        val ndef = Ndef.get(tag)
        if (ndef == null) {
            runOnUiThread { onRetryHint("Hold both phones together for 1 second") }
            return
        }
        runOnUiThread {
            hapticTapDetected()
            headlineText.text = "Connecting…"
            blobView.setState(FluidBlobView.State.MERGING)
        }
        try {
            ndef.connect()
            val msg = ndef.ndefMessage ?: ndef.cachedNdefMessage
            ndef.close()
            val extracted = msg?.let { NfcHceService.extractClipFromNdef(it) }
            if (!extracted.isNullOrBlank()) {
                if (extracted.startsWith("cb://p?", true) || extracted.startsWith("clipbridge://pair?", true)) {
                    runOnUiThread {
                        startActivity(Intent(this, AddDeviceActivity::class.java).apply { data = Uri.parse(extracted) })
                        finish()
                    }
                } else {
                    runOnUiThread { onTransferSuccess(extracted, isSent = false) }
                }
            } else {
                runOnUiThread { onRetryHint("No clipboard text found on other phone") }
            }
        } catch (_: Exception) {
            runOnUiThread { onRetryHint("Hold steady for 1 second and try again") }
        }
    }

    private fun onRetryHint(msg: String) {
        blobView.setState(FluidBlobView.State.RETRY)
        headlineText.text = "Try Again"
        subtitleText.text = msg
        handler.postDelayed({
            if (!isFinishing && mode == Mode.RECEIVE) {
                blobView.setState(FluidBlobView.State.READY_RECEIVE)
                headlineText.text = "Listening for Tap"
                subtitleText.text = "Hold the sender's phone back to yours"
            }
        }, 1600L)
    }

    private fun onTransferSuccess(text: String, isSent: Boolean) {
        currentClip = text
        showingResult = true
        val cls = SmartClassifier.classify(text)
        val isPhone = cls.contentType == ContentType.PHONE
        val isUrl = cls.contentType == ContentType.URL
        val display = if (isPhone) SmartClassifier.formatDisplay(text, cls.contentType) else text

        if (!isSent) {
            copyToClipboard(text)
            RecentClipStore.record(text, if (isPhone) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP, "nfc", status = "Received")
            ClipBridgeService.addLog("NFC received (len=${text.length})")
        } else {
            RecentClipStore.updateStatus(text, "Sent")
        }

        hapticSuccess()
        blobView.setState(if (isSent) FluidBlobView.State.COMPLETE_SENT else FluidBlobView.State.COMPLETE_RECEIVED)
        headlineText.text = if (isSent) "Shared!" else "Copied!"
        subtitleText.text = if (isSent) "Sent instantly over NFC" else "Saved straight to your clipboard"
        clipCardText.text = display
        clipCardText.setTextColor(colors.textPrimary)

        secondaryActionBtn.removeAllViews()
        when {
            isPhone -> secondaryActionBtn.addView(
                AppleUiComponents.primaryButton(this, "Call", colors, metrics, fillColor = colors.success, iconRes = R.drawable.ic_phone, heightDp = 42) {
                    val norm = SmartClassifier.normalizePhoneNumber(text)
                    try { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(norm)}"))) } catch (_: Exception) {}
                },
                LinearLayout.LayoutParams(-1, dp(42)),
            )
            isUrl -> secondaryActionBtn.addView(
                AppleUiComponents.primaryButton(this, "Open", colors, metrics, fillColor = colors.primary, iconRes = R.drawable.ic_share_nav, heightDp = 42) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text.trim()))) } catch (_: Exception) {}
                },
                LinearLayout.LayoutParams(-1, dp(42)),
            )
            else -> secondaryActionBtn.addView(
                AppleUiComponents.secondaryButton(this, "Done", colors, metrics, heightDp = 42) { finish() },
                LinearLayout.LayoutParams(-1, dp(42)),
            )
        }
        resultActionsRow.visibility = View.VISIBLE
        nextTapHint.visibility = View.VISIBLE
    }

    private fun copyToClipboard(text: String) {
        try { clipboard.setPrimaryClip(ClipData.newPlainText("ClipBridge", text)) } catch (_: Exception) {}
    }

    private fun getVibrator(): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (_: Throwable) { null }

    private fun hapticTick() {
        val v = getVibrator() ?: return
        if (Build.VERSION.SDK_INT >= 29) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        else if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(14, 100))
        else @Suppress("DEPRECATION") v.vibrate(14)
    }

    private fun hapticTapDetected() {
        val v = getVibrator() ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(26, VibrationEffect.DEFAULT_AMPLITUDE))
        else @Suppress("DEPRECATION") v.vibrate(26)
    }

    private fun hapticSuccess() {
        val v = getVibrator() ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 30, 45, 55), intArrayOf(0, 140, 0, 230), -1))
        else @Suppress("DEPRECATION") v.vibrate(longArrayOf(0, 30, 45, 55), -1)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
