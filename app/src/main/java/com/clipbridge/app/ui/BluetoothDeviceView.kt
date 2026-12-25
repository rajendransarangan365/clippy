package com.clipbridge.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * Refined AirDrop / Continuity-inspired Bluetooth device illustration.
 * Clean monochrome/blue rings with restrained motion — zero excessive glow or bounce.
 */
class BluetoothDeviceView(context: Context) : View(context) {

    private var colors: AppColors = AppColors.of(context)
    private var phase: ConnectionPhase = ConnectionPhase.DISCONNECTED
    private var animProgress = 0f
    private var pulseAnimator: ValueAnimator? = null
    private var transitionProgress = 1f
    private var transitionAnimator: ValueAnimator? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    fun applyTheme(newColors: AppColors) {
        colors = newColors
        invalidate()
    }

    fun setPhase(newPhase: ConnectionPhase) {
        if (phase == newPhase) return
        phase = newPhase
        transitionAnimator?.cancel()
        transitionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                transitionProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        updatePulseRunning()
        invalidate()
    }

    private fun updatePulseRunning() {
        val shouldAnimate = phase == ConnectionPhase.HOSTING || phase == ConnectionPhase.CONNECTING
        if (shouldAnimate) {
            if (pulseAnimator == null || !pulseAnimator!!.isRunning) {
                pulseAnimator?.cancel()
                pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 2600L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        phaseTick(it.animatedValue as Float)
                    }
                    start()
                }
            }
        } else {
            pulseAnimator?.cancel()
            pulseAnimator = null
            animProgress = 0f
        }
    }

    private fun phaseTick(v: Float) {
        animProgress = v
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulseRunning()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        transitionAnimator?.cancel()
        pulseAnimator = null
        transitionAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)
        val d = resources.displayMetrics.density

        val accentColor = when (phase) {
            ConnectionPhase.CONNECTED -> colors.success
            ConnectionPhase.BT_OFF -> colors.textTertiary
            else -> colors.primary
        }

        // Subtle concentric Continuity/AirDrop rings
        val r = Color.red(accentColor)
        val g = Color.green(accentColor)
        val b = Color.blue(accentColor)

        if (phase == ConnectionPhase.HOSTING || phase == ConnectionPhase.CONNECTING) {
            for (i in 0 until 2) {
                val t = (animProgress + i * 0.5f) % 1f
                val rad = minDim * (0.28f + 0.21f * t)
                val alpha = ((1f - t) * 90f).toInt().coerceIn(0, 255)
                ringPaint.color = Color.argb(alpha, r, g, b)
                ringPaint.strokeWidth = 1.4f * d
                canvas.drawCircle(cx, cy, rad, ringPaint)
            }
        } else {
            val baseRad1 = minDim * 0.36f
            val baseRad2 = minDim * 0.46f
            ringPaint.strokeWidth = 1.1f * d
            ringPaint.color = Color.argb(if (phase == ConnectionPhase.CONNECTED) 55 else 28, r, g, b)
            canvas.drawCircle(cx, cy, baseRad1, ringPaint)
            ringPaint.color = Color.argb(if (phase == ConnectionPhase.CONNECTED) 30 else 14, r, g, b)
            canvas.drawCircle(cx, cy, baseRad2, ringPaint)
        }

        // Soft center disc
        val discRad = minDim * 0.29f * (0.94f + 0.06f * transitionProgress)
        fillPaint.color = when (phase) {
            ConnectionPhase.CONNECTED -> colors.successTint
            ConnectionPhase.BT_OFF -> colors.surfaceSecondary
            else -> colors.primaryTint
        }
        canvas.drawCircle(cx, cy, discRad, fillPaint)

        // Subtle paired-phone silhouette inside disc (or Bluetooth rune when searching)
        val iconScale = discRad * 0.92f
        val gentleFloat = if (phase == ConnectionPhase.CONNECTING) {
            (sin(animProgress * 2f * Math.PI) * 1.4f * d).toFloat()
        } else 0f

        when (phase) {
            ConnectionPhase.CONNECTED -> {
                // Draw two neat minimal overlapping devices + check badge
                drawPhoneOutline(canvas, cx - iconScale * 0.28f, cy - iconScale * 0.05f, iconScale * 0.42f, iconScale * 0.68f, colors.success, d)
                drawPhoneOutline(canvas, cx + iconScale * 0.24f, cy + iconScale * 0.07f, iconScale * 0.42f, iconScale * 0.68f, colors.success, d, filledBg = colors.surface)
                // Small green link check
                val bx = cx
                val by = cy + iconScale * 0.01f
                fillPaint.color = colors.success
                canvas.drawCircle(bx, by, iconScale * 0.22f, fillPaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = (1.6f * d).coerceAtLeast(1.5f)
                path.reset()
                path.moveTo(bx - iconScale * 0.09f, by)
                path.lineTo(bx - iconScale * 0.02f, by + iconScale * 0.07f)
                path.lineTo(bx + iconScale * 0.10f, by - iconScale * 0.06f)
                canvas.drawPath(path, strokePaint)
            }
            else -> {
                // Clean monochrome Bluetooth mark centered inside the soft disc
                val btColor = if (phase == ConnectionPhase.BT_OFF) colors.textSecondary else accentColor
                strokePaint.color = btColor
                strokePaint.strokeWidth = (if (minDim < 80f * d) 1.7f else 2.2f) * d
                val s = iconScale * 0.48f
                val by = cy + gentleFloat
                path.reset()
                path.moveTo(cx - s * 0.55f, by - s * 0.48f)
                path.lineTo(cx + s * 0.55f, by + s * 0.48f)
                path.lineTo(cx, by + s * 0.98f)
                path.lineTo(cx, by - s * 0.98f)
                path.lineTo(cx + s * 0.55f, by - s * 0.48f)
                path.lineTo(cx - s * 0.55f, by + s * 0.48f)
                canvas.drawPath(path, strokePaint)
                if (phase == ConnectionPhase.BT_OFF) {
                    // Subtle diagonal off slash
                    strokePaint.color = colors.textTertiary
                    canvas.drawLine(cx - s * 0.85f, by - s * 0.78f, cx + s * 0.85f, by + s * 0.78f, strokePaint)
                }
            }
        }
    }

    private fun drawPhoneOutline(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        strokeColor: Int,
        density: Float,
        filledBg: Int? = null,
    ) {
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        val radius = w * 0.22f
        if (filledBg != null) {
            fillPaint.color = filledBg
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
        strokePaint.color = strokeColor
        strokePaint.strokeWidth = (1.5f * density).coerceAtLeast(1.5f)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }
}
