package com.clipbridge.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.clipbridge.app.ui.AppColors
import com.clipbridge.app.ui.AppleUiComponents
import com.clipbridge.app.ui.BluetoothDeviceView
import com.clipbridge.app.ui.ConnectionPhase
import com.clipbridge.app.ui.applyElevation
import com.clipbridge.app.ui.attachSoftPress
import com.clipbridge.app.ui.dp
import com.clipbridge.app.ui.dpF
import com.clipbridge.app.ui.ovalDrawable
import com.clipbridge.app.ui.roundedRect

/**
 * Refined, Apple AirDrop / Continuity-inspired translucent transfer sheet.
 * Adapts to system Light/Dark theme and compact 16:9 screens.
 * Supports swipe-down-to-dismiss, subtle haptic pulse, and Copy / Call / Open Link actions.
 */
class DropAnimationActivity : Activity() {

    companion object {
        const val EXTRA_TEXT = "drop_text"
        const val EXTRA_MODE = "drop_mode" // "sent" | "received" | "nfc_sent" | "nfc_received"
        const val EXTRA_PEER = "drop_peer"
        const val EXTRA_IS_PHONE = "drop_is_phone"

        fun launch(ctx: Context, text: String, mode: String, peer: String?, isPhone: Boolean) {
            try {
                ctx.startActivity(
                    Intent(ctx, DropAnimationActivity::class.java).apply {
                        putExtra(EXTRA_TEXT, text)
                        putExtra(EXTRA_MODE, mode)
                        putExtra(EXTRA_PEER, peer ?: "Paired Device")
                        putExtra(EXTRA_IS_PHONE, isPhone)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    },
                )
            } catch (_: Exception) {}
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismiss = Runnable { dismissSmooth() }
    private lateinit var rootOverlay: FrameLayout
    private lateinit var sheet: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rawText = intent.getStringExtra(EXTRA_TEXT) ?: run { finish(); return }
        val mode = intent.getStringExtra(EXTRA_MODE) ?: "received"
        val peer = intent.getStringExtra(EXTRA_PEER) ?: "Paired Device"
        val kind = BridgeProtocol.classify(rawText, if (intent.getBooleanExtra(EXTRA_IS_PHONE, false)) BridgeProtocol.TYPE_CALL else null)

        val isSending = mode == "sent" || mode == "nfc_sent"
        val isNfc = mode == "nfc_sent" || mode == "nfc_received"
        val colors = AppColors.of(this)
        val accent = if (isSending) colors.primary else colors.success
        val accentTint = if (isSending) colors.primaryTint else colors.successTint

        triggerHaptic()

        rootOverlay = FrameLayout(this).apply {
            setBackgroundColor(if (colors.isDark) Color.parseColor("#B3000000") else Color.parseColor("#59000000"))
            alpha = 0f
            setOnClickListener { dismissSmooth() }
        }

        val screenW = resources.configuration.screenWidthDp
        val screenH = resources.configuration.screenHeightDp
        val isCompact = screenH <= 680
        val cardW = dp((screenW - 36).coerceIn(280, 380))

        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(12), dp(22), dp(if (isCompact) 18 else 22))
            background = roundedRect(
                fillColor = colors.surface,
                radiusPx = dpF(24f),
                strokeColor = if (colors.isDark) colors.divider else null,
                strokeWidthPx = if (colors.isDark) 1 else 0,
            )
            applyElevation(this, dpF(16f))
            isClickable = true
            translationY = dp(48).toFloat()
            scaleX = 0.96f
            scaleY = 0.96f
            alpha = 0f
        }

        // Subtle drag handle
        sheet.addView(
            View(this).apply {
                background = roundedRect(colors.divider, dpF(99f))
            },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply { bottomMargin = dp(if (isCompact) 12 else 16) },
        )

        // Minimal AirDrop-inspired emblem
        val emblemSize = if (isCompact) 76 else 92
        val emblem = BluetoothDeviceView(this).apply {
            applyTheme(colors)
            setPhase(if (isSending) ConnectionPhase.CONNECTING else ConnectionPhase.CONNECTED)
        }
        sheet.addView(emblem, LinearLayout.LayoutParams(dp(emblemSize), dp(emblemSize)))

        // Status pill
        val statusLabel = when (mode) {
            "sent" -> "Sent to $peer"
            "nfc_sent" -> "Ready for NFC Tap"
            "nfc_received" -> "Received via NFC"
            else -> "From $peer"
        }
        sheet.addView(
            TextView(this).apply {
                text = if (isNfc) "NFC · $statusLabel" else statusLabel
                textSize = 12f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(accent)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = roundedRect(accentTint, dpF(99f))
            },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(if (isCompact) 6 else 10) },
        )

        if (kind == ClipKind.OTP || kind == ClipKind.URL) {
            sheet.addView(
                TextView(this).apply {
                    text = if (kind == ClipKind.OTP) "ONE-TIME CODE" else "WEB LINK"
                    textSize = 10.5f
                    typeface = AppleUiComponents.MEDIUM
                    setTextColor(colors.textSecondary)
                },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) },
            )
        }

        // Content text
        val formatted = if (kind == ClipKind.PHONE) BridgeProtocol.formatDisplay(rawText) else rawText
        sheet.addView(
            TextView(this).apply {
                text = formatted
                textSize = when (kind) {
                    ClipKind.OTP -> if (isCompact) 24f else 28f
                    ClipKind.PHONE -> if (isCompact) 20f else 23f
                    else -> if (isCompact) 14.5f else 15.5f
                }
                if (kind == ClipKind.OTP && Build.VERSION.SDK_INT >= 21) letterSpacing = 0.14f
                gravity = Gravity.CENTER
                maxLines = if (isCompact) 3 else 4
                typeface = if (kind == ClipKind.PHONE || kind == ClipKind.OTP) AppleUiComponents.MEDIUM else AppleUiComponents.REGULAR
                setTextColor(colors.textPrimary)
                setPadding(0, dp(if (isCompact) 10 else 12), 0, dp(if (isCompact) 14 else 18))
            },
        )

        // Action row (Copy + Call / Open Link / Done)
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copyLabelRef = arrayOfNulls<TextView>(1)
        val copyBtn = pillBtn(R.drawable.ic_copy, "Copy", colors.surfaceSecondary, colors.textPrimary, copyLabelRef) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Clipy", rawText))
                copyLabelRef[0]?.text = "Copied"
                copyLabelRef[0]?.setTextColor(colors.success)
                handler.removeCallbacks(autoDismiss)
                handler.postDelayed({ dismissSmooth() }, 450L)
            } catch (_: Exception) {
                dismissSmooth()
            }
        }
        btnRow.addView(copyBtn, LinearLayout.LayoutParams(0, dp(if (isCompact) 42 else 46), 1f).apply { rightMargin = dp(8) })

        when (kind) {
            ClipKind.PHONE -> btnRow.addView(
                pillBtn(R.drawable.ic_phone, "Call", colors.primary, colors.onPrimary) {
                    val norm = BridgeProtocol.normalizePhoneNumber(rawText)
                    try { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(norm)}"))) } catch (_: Exception) {}
                    dismissSmooth()
                },
                LinearLayout.LayoutParams(0, dp(if (isCompact) 42 else 46), 1f),
            )
            ClipKind.URL -> btnRow.addView(
                pillBtn(R.drawable.ic_share_nav, "Open Link", colors.primary, colors.onPrimary) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rawText.trim()))) } catch (_: Exception) {}
                    dismissSmooth()
                },
                LinearLayout.LayoutParams(0, dp(if (isCompact) 42 else 46), 1f),
            )
            else -> btnRow.addView(
                pillBtn(R.drawable.ic_check_circle, "Done", colors.primary, colors.onPrimary) {
                    dismissSmooth()
                },
                LinearLayout.LayoutParams(0, dp(if (isCompact) 42 else 46), 1f),
            )
        }
        sheet.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        // Dismiss hint
        sheet.addView(
            TextView(this).apply {
                text = "Swipe down to dismiss"
                textSize = 11.5f
                setTextColor(colors.textTertiary)
                setPadding(0, dp(10), 0, 0)
            },
        )

        attachSwipeDownDismiss(sheet)
        rootOverlay.addView(sheet, FrameLayout.LayoutParams(cardW, -2, Gravity.CENTER))
        setContentView(rootOverlay)

        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val flags = if (!colors.isDark) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0
                window.insetsController?.setSystemBarsAppearance(flags, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
            } catch (_: Throwable) {}
        }

        rootOverlay.animate().alpha(1f).setDuration(180L).start()
        sheet.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        handler.postDelayed(autoDismiss, 5500L)
    }

    private fun pillBtn(
        iconRes: Int,
        label: String,
        bgColor: Int,
        fgColor: Int,
        labelOut: Array<TextView?>? = null,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = roundedRect(bgColor, dpF(12f))
        isClickable = true
        isFocusable = true
        addView(
            ImageView(this@DropAnimationActivity).apply {
                setImageResource(iconRes)
                setColorFilter(fgColor)
            },
            LinearLayout.LayoutParams(dp(16), dp(16)),
        )
        val lbl = TextView(this@DropAnimationActivity).apply {
            text = label
            textSize = 14f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(fgColor)
            setPadding(dp(7), 0, 0, 0)
        }
        if (labelOut != null) labelOut[0] = lbl
        addView(lbl)
        attachSoftPress()
        setOnClickListener { onClick() }
    }

    private fun attachSwipeDownDismiss(target: View) {
        target.setOnTouchListener(object : View.OnTouchListener {
            private var startY = 0f
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        handler.removeCallbacks(autoDismiss)
                        startY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = (event.rawY - startY).coerceAtLeast(0f)
                        v.translationY = dy
                        rootOverlay.alpha = (1f - dy / dp(240)).coerceIn(0.25f, 1f)
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val dy = event.rawY - startY
                        if (dy > dp(72)) {
                            dismissSmooth()
                        } else {
                            v.animate().translationY(0f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
                            rootOverlay.animate().alpha(1f).setDuration(180L).start()
                            handler.postDelayed(autoDismiss, 5500L)
                        }
                        v.performClick()
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun triggerHaptic() {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(24, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(24)
            }
        } catch (_: Throwable) {}
    }

    private fun dismissSmooth() {
        handler.removeCallbacks(autoDismiss)
        sheet.animate()
            .translationY(dp(42).toFloat())
            .scaleX(0.96f)
            .scaleY(0.96f)
            .alpha(0f)
            .setDuration(170L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        rootOverlay.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            .start()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoDismiss)
        super.onDestroy()
    }
}
