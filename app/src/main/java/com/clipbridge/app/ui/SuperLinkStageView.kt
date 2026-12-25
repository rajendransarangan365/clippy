package com.clipbridge.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Dual-device floating glass orb stage inspired by the luminous ClipBridge mockup:
 *   - Concentric soft halo rings around center
 *   - Left white glass circle: blue mini-phone silhouette + local device name + "This device" pill
 *   - Center glowing cyan/blue link orb + animated flowing energy wave connecting both phones
 *   - Right white glass circle: lavender mini-phone silhouette + peer name + "● Connected / Nearby / Add"
 *   - Interactive tap callbacks on left & right device orbs!
 */
class SuperLinkStageView(context: Context) : View(context) {

    var onPeerOrbClicked: (() -> Unit)? = null
    var onLocalOrbClicked: (() -> Unit)? = null

    private var isDark = AppColors.of(context).isDark
    private var localName = "This phone"
    private var peerName = "Add Device"
    private var peerStatus = "Tap to pair"
    private var localAvatarKey = "blue"
    private var peerAvatarKey = "lavender"
    private var connected = false
    private var discovering = false
    private var receiveMode = false

    private var phase = 0f
    private var animator: ValueAnimator? = null

    private var leftCx = 0f; private var leftCy = 0f; private var orbRadius = 0f
    private var rightCx = 0f; private var rightCy = 0f

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val phoneRect = RectF()
    private val pillRect = RectF()
    private val wavePath = Path()
    private val linkPath = Path()

    fun updateState(
        dark: Boolean,
        localDeviceName: String,
        peerDeviceName: String,
        peerBadgeLabel: String,
        isConnected: Boolean,
        isDiscovering: Boolean,
        isReceiveMode: Boolean,
        localAvatar: String = "blue",
        peerAvatar: String = "lavender",
    ) {
        isDark = dark
        localName = shortenLabel(localDeviceName)
        peerName = shortenLabel(peerDeviceName)
        peerStatus = peerBadgeLabel
        localAvatarKey = localAvatar
        peerAvatarKey = peerAvatar
        connected = isConnected
        discovering = isDiscovering
        receiveMode = isReceiveMode
        invalidate()
    }

    private fun shortenLabel(raw: String): String {
        val s = raw.trim()
        val cleaned = when {
            s.startsWith("Motorola Moto", ignoreCase = true) -> s.removeRange(0, 9).trim()
            s.startsWith("Samsung Galaxy", ignoreCase = true) -> s.removeRange(0, 8).trim()
            s.startsWith("Google Pixel", ignoreCase = true) -> s.removeRange(0, 7).trim()
            else -> s
        }
        return if (cleaned.length <= 13) cleaned else cleaned.take(12).trimEnd() + "…"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (hypot(event.x - rightCx, event.y - rightCy) <= orbRadius * 1.15f) {
                onPeerOrbClicked?.invoke()
                performClick()
                return true
            }
            if (hypot(event.x - leftCx, event.y - leftCy) <= orbRadius * 1.15f) {
                onLocalOrbClicked?.invoke()
                performClick()
                return true
            }
        } else if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (hypot(event.x - rightCx, event.y - rightCy) <= orbRadius * 1.15f ||
                hypot(event.x - leftCx, event.y - leftCy) <= orbRadius * 1.15f
            ) return true
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)
        val tAngle = phase * 2f * PI.toFloat()

        // Concentric soft luminous halo rings
        val ringRadii = floatArrayOf(0.24f, 0.36f, 0.49f)
        ringRadii.forEachIndexed { i, frac ->
            val pulse = if (discovering || connected) sin(tAngle - i * 0.9f) * 3f * d else 0f
            val r = minDim * frac + pulse
            fillPaint.shader = null
            fillPaint.color = if (isDark) Color.argb(14 + (2 - i) * 6, 80, 145, 255)
            else Color.argb(46 + (2 - i) * 18, 255, 255, 255)
            canvas.drawCircle(cx, cy, r, fillPaint)
            ringPaint.strokeWidth = 1.2f * d
            ringPaint.color = if (isDark) Color.argb(38, 100, 170, 255)
            else Color.argb(95, 255, 255, 255)
            canvas.drawCircle(cx, cy, r, ringPaint)
        }

        // Orb coordinates — keep clear breathing room around center link badge even on 360dp 16:9 phones
        orbRadius = minOf(w * 0.168f, h * 0.35f)
        val drift = sin(tAngle) * 2.0f * d
        val horizOffset = minOf(w * 0.312f, orbRadius * 1.96f)
        leftCx = cx - horizOffset
        leftCy = cy - orbRadius * 0.12f + drift
        rightCx = cx + horizOffset
        rightCy = cy + orbRadius * 0.12f - drift

        // Flowing luminous energy wave connecting both orbs through center
        wavePath.reset()
        val waveAmp = 5.5f * d
        val steps = 28
        for (i in 0..steps) {
            val f = i.toFloat() / steps
            val px = leftCx + (rightCx - leftCx) * f
            val py = leftCy + (rightCy - leftCy) * f +
                sin(f * 2.5f * PI.toFloat() - tAngle * (if (receiveMode) -1f else 1f)) * waveAmp * sin(f * PI.toFloat())
            if (i == 0) wavePath.moveTo(px, py) else wavePath.lineTo(px, py)
        }
        val glowAlpha = if (connected) 150 else 80
        wavePaint.strokeWidth = 7f * d
        wavePaint.color = Color.argb(glowAlpha / 2, 70, 185, 255)
        canvas.drawPath(wavePath, wavePaint)
        wavePaint.strokeWidth = 2.4f * d
        wavePaint.color = if (connected) Color.parseColor("#64D2FF") else Color.parseColor("#8CC8FF")
        canvas.drawPath(wavePath, wavePaint)

        // Subtle traveling energy bead along the wave
        val beadF = if (receiveMode) (1f - phase) else phase
        val beadX = leftCx + (rightCx - leftCx) * beadF
        val beadY = leftCy + (rightCy - leftCy) * beadF +
            sin(beadF * 2.5f * PI.toFloat() - tAngle * (if (receiveMode) -1f else 1f)) * waveAmp * sin(beadF * PI.toFloat())
        fillPaint.shader = null
        fillPaint.color = Color.argb(if (connected) 235 else 150, 255, 255, 255)
        canvas.drawCircle(beadX, beadY, 3.2f * d, fillPaint)

        // Center glowing link badge
        val midR = (orbRadius * 0.34f).coerceIn(16f * d, 26f * d)
        fillPaint.shader = RadialGradient(
            cx, cy, midR * 1.9f,
            intArrayOf(
                Color.argb(if (connected) 170 else 115, 70, 175, 255),
                Color.argb(0, 70, 175, 255),
            ),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, midR * 1.9f, fillPaint)
        fillPaint.shader = LinearGradient(
            cx - midR, cy - midR, cx + midR, cy + midR,
            intArrayOf(Color.parseColor("#7CE2FF"), Color.parseColor("#2A8CFF")),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, midR, fillPaint)
        ringPaint.strokeWidth = 1.6f * d
        ringPaint.color = Color.argb(200, 255, 255, 255)
        canvas.drawCircle(cx, cy, midR, ringPaint)

        // Clean diagonal chain-link icon inside center orb
        drawLinkIcon(canvas, cx, cy, midR * 0.48f, d)

        // Draw LEFT glass device orb (This device — custom avatar tint & glyph)
        val localPreset = com.clipbridge.app.core.DeviceAvatar.byKey(localAvatarKey)
        drawDeviceOrb(
            canvas = canvas,
            cx = leftCx,
            cy = leftCy,
            r = orbRadius,
            title = localName,
            badgeText = "This device",
            isLocal = true,
            dotColor = null,
            screenTop = localPreset.topHex,
            screenBot = localPreset.botHex,
            glyph = localPreset.glyph,
            d = d,
        )

        // Draw RIGHT glass device orb (Peer device — synced avatar tint & glyph)
        val peerPreset = com.clipbridge.app.core.DeviceAvatar.peerDefault(peerAvatarKey)
        val dot = when {
            connected -> Color.parseColor("#30D158")
            discovering -> Color.parseColor("#0A84FF")
            else -> Color.parseColor("#FF9F0A")
        }
        drawDeviceOrb(
            canvas = canvas,
            cx = rightCx,
            cy = rightCy,
            r = orbRadius,
            title = peerName,
            badgeText = peerStatus,
            isLocal = false,
            dotColor = dot,
            screenTop = peerPreset.topHex,
            screenBot = peerPreset.botHex,
            glyph = peerPreset.glyph,
            d = d,
        )
    }

    private fun drawDeviceOrb(
        canvas: Canvas,
        cx: Float, cy: Float, r: Float,
        title: String,
        badgeText: String,
        isLocal: Boolean,
        dotColor: Int?,
        screenTop: String,
        screenBot: String,
        glyph: String,
        d: Float,
    ) {
        // Soft drop shadow halo
        fillPaint.shader = RadialGradient(
            cx, cy + r * 0.14f, r * 1.24f,
            intArrayOf(
                if (isDark) Color.argb(90, 0, 0, 0) else Color.argb(40, 80, 115, 190),
                Color.TRANSPARENT,
            ),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy + r * 0.14f, r * 1.24f, fillPaint)

        // Translucent white/dark glass orb fill
        fillPaint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            if (isDark) intArrayOf(Color.parseColor("#F0242A3B"), Color.parseColor("#EE161A26"))
            else intArrayOf(Color.parseColor("#FCFFFFFF"), Color.parseColor("#F2F5FBFF")),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, r, fillPaint)
        ringPaint.strokeWidth = 1.4f * d
        ringPaint.color = if (isDark) Color.argb(55, 255, 255, 255) else Color.argb(230, 255, 255, 255)
        canvas.drawCircle(cx, cy, r, ringPaint)

        // Mini modern smartphone illustration
        val phW = r * 0.48f
        val phH = r * 0.78f
        val phLeft = cx - phW / 2f
        val phTop = cy - r * 0.66f
        phoneRect.set(phLeft, phTop, phLeft + phW, phTop + phH)
        fillPaint.shader = LinearGradient(
            phLeft, phTop, phLeft + phW, phTop + phH,
            intArrayOf(Color.parseColor(screenTop), Color.parseColor(screenBot)),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(phoneRect, phW * 0.18f, phW * 0.18f, fillPaint)
        ringPaint.strokeWidth = (1.8f * d).coerceAtLeast(1.5f)
        ringPaint.color = if (isDark) Color.parseColor("#DCE3F5") else Color.parseColor("#2B3140")
        canvas.drawRoundRect(phoneRect, phW * 0.18f, phW * 0.18f, ringPaint)
        // Tiny speaker notch dot
        fillPaint.shader = null
        fillPaint.color = if (isDark) Color.parseColor("#DCE3F5") else Color.parseColor("#2B3140")
        canvas.drawCircle(cx, phTop + phH * 0.10f, phW * 0.06f, fillPaint)
        // Custom avatar glyph centered inside mini phone screen
        if (glyph.isNotBlank() && glyph != "📱") {
            textPaint.textSize = (phW * 0.56f).coerceIn(10f * d, 18f * d)
            canvas.drawText(glyph, cx, phTop + phH * 0.62f, textPaint)
        }

        // Device name
        textPaint.color = if (isDark) Color.WHITE else Color.parseColor("#1D1D1F")
        textPaint.textSize = (r * 0.215f).coerceIn(11f * d, 15f * d)
        canvas.drawText(title, cx, cy + r * 0.40f, textPaint)

        // Status pill / dot
        pillTextPaint.textSize = (r * 0.155f).coerceIn(9f * d, 11.5f * d)
        val txtW = pillTextPaint.measureText(badgeText)
        if (isLocal) {
            val pw = txtW + 14f * d
            val ph = (r * 0.28f).coerceIn(15f * d, 21f * d)
            val py = cy + r * 0.50f
            pillRect.set(cx - pw / 2f, py, cx + pw / 2f, py + ph)
            fillPaint.shader = null
            fillPaint.color = if (isDark) Color.parseColor("#330A84FF") else Color.parseColor("#DBE8FF")
            canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, fillPaint)
            pillTextPaint.color = if (isDark) Color.parseColor("#70B7FF") else Color.parseColor("#1F6BFF")
            canvas.drawText(badgeText, cx, py + ph * 0.72f, pillTextPaint)
        } else {
            val dotR = 3.2f * d
            val totalW = (if (dotColor != null) dotR * 2 + 4.5f * d else 0f) + txtW
            val startX = cx - totalW / 2f
            val baseY = cy + r * 0.65f
            if (dotColor != null) {
                fillPaint.shader = null
                fillPaint.color = dotColor
                canvas.drawCircle(startX + dotR, baseY - dotR * 0.9f, dotR, fillPaint)
            }
            pillTextPaint.color = if (isDark) Color.parseColor("#AEB4C2") else Color.parseColor("#6E7484")
            canvas.drawText(badgeText, startX + (if (dotColor != null) dotR * 2 + 4.5f * d else 0f) + txtW / 2f, baseY, pillTextPaint)
        }
    }

    private fun drawLinkIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, d: Float) {
        canvas.save()
        canvas.rotate(-45f, cx, cy)
        wavePaint.color = Color.WHITE
        wavePaint.strokeWidth = (2.2f * d).coerceAtLeast(2f)
        phoneRect.set(cx - s * 1.1f, cy - s * 0.42f, cx + s * 0.15f, cy + s * 0.42f)
        canvas.drawRoundRect(phoneRect, s * 0.4f, s * 0.4f, wavePaint)
        phoneRect.set(cx - s * 0.15f, cy - s * 0.42f, cx + s * 1.1f, cy + s * 0.42f)
        canvas.drawRoundRect(phoneRect, s * 0.4f, s * 0.4f, wavePaint)
        canvas.restore()
    }
}
