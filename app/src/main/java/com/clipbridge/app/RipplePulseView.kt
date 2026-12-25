package com.clipbridge.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Hardware-accelerated NameDrop-style aurora glow, staggered sonar rings,
 * rotating shimmer arc, and orbiting signal dots (60/120fps on Android 5.0–17).
 */
class RipplePulseView(context: Context) : View(context) {

    enum class Mood { IDLE, LISTENING, CONNECTED, SENDING, RECEIVED }

    private var phase = 0f
    private var mood = Mood.IDLE
    private var burstProgress = 1f
    private var animator: ValueAnimator? = null
    private var burstAnimator: ValueAnimator? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arcRect = RectF()

    private fun moodColors(): Pair<Int, Int> = when (mood) {
        Mood.IDLE -> Color.parseColor("#3B82F6") to Color.parseColor("#38BDF8")
        Mood.LISTENING -> Color.parseColor("#0EA5E9") to Color.parseColor("#7DD3FC")
        Mood.CONNECTED -> Color.parseColor("#10B981") to Color.parseColor("#6EE7B7")
        Mood.SENDING -> Color.parseColor("#60A5FA") to Color.parseColor("#A5F3FC")
        Mood.RECEIVED -> Color.parseColor("#22C55E") to Color.parseColor("#86EFAC")
    }

    fun setMood(newMood: Mood) {
        if (mood == newMood) return
        mood = newMood
        invalidate()
    }

    fun triggerBurst(newMood: Mood = Mood.SENDING) {
        mood = newMood
        burstAnimator?.cancel()
        burstAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 880L
            addUpdateListener {
                burstProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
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
        burstAnimator?.cancel()
        animator = null
        burstAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = minOf(width, height) * 0.49f
        if (maxR <= 0f) return

        val (primary, secondary) = moodColors()
        val r = Color.red(primary)
        val g = Color.green(primary)
        val b = Color.blue(primary)
        val r2 = Color.red(secondary)
        val g2 = Color.green(secondary)
        val b2 = Color.blue(secondary)

        // Breathing dual-tone aurora radial glow
        val pulseScale = 0.74f + 0.14f * sin(phase * 2f * Math.PI).toFloat()
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            maxR * pulseScale,
            intArrayOf(
                Color.argb(120, r2, g2, b2),
                Color.argb(55, r, g, b),
                Color.argb(0, r, g, b),
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, maxR * pulseScale, glowPaint)

        // 3 staggered concentric sonar rings
        val ringCount = 3
        for (i in 0 until ringCount) {
            val t = (phase + i.toFloat() / ringCount) % 1f
            val radius = maxR * (0.28f + 0.70f * t)
            val alpha = ((1f - t) * (1f - t) * 195f).toInt().coerceIn(0, 255)
            ringPaint.color = Color.argb(alpha, r2, g2, b2)
            ringPaint.strokeWidth = (3.8f * (1f - t * 0.45f)) * resources.displayMetrics.density * 0.45f
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }

        // Rotating luminous sweep arc (NameDrop ring shimmer!)
        val arcR = maxR * 0.56f
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        val angle = phase * 360f
        arcPaint.color = Color.argb(150, r2, g2, b2)
        arcPaint.strokeWidth = 2.6f * resources.displayMetrics.density * 0.55f
        canvas.drawArc(arcRect, angle, 75f, false, arcPaint)
        arcPaint.color = Color.argb(90, r, g, b)
        canvas.drawArc(arcRect, angle + 180f, 65f, false, arcPaint)

        // Orbiting micro signal dot
        val rad = Math.toRadians(angle.toDouble())
        val dx = cx + (arcR * cos(rad)).toFloat()
        val dy = cy + (arcR * sin(rad)).toFloat()
        dotPaint.color = Color.argb(230, 255, 255, 255)
        canvas.drawCircle(dx, dy, 2.8f * resources.displayMetrics.density * 0.55f, dotPaint)

        // Burst shockwave when sending / receiving / NFC tap
        if (burstProgress < 1f) {
            val bRadius = maxR * (0.22f + 0.94f * burstProgress)
            val bAlpha = ((1f - burstProgress) * 235f).toInt().coerceIn(0, 255)
            ringPaint.color = Color.argb(bAlpha, 255, 255, 255)
            ringPaint.strokeWidth = 6.5f * (1f - burstProgress * 0.7f)
            canvas.drawCircle(cx, cy, bRadius, ringPaint)
        }

        // Crisp inner halo
        corePaint.color = Color.argb(56, r2, g2, b2)
        canvas.drawCircle(cx, cy, maxR * 0.31f, corePaint)
    }
}
