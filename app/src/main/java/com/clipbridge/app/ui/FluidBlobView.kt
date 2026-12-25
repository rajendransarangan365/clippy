package com.clipbridge.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HarmonyOS "Super Device" / AirDrop-inspired interactive liquid metaball canvas.
 * Two organic blobs orbit/breathe near the top NFC zone, stretch with a smooth Bezier liquid
 * bridge when a tap is detected, fuse into a single radiant sphere, emit a shockwave ripple,
 * and morph into a crisp checkmark! Supports touch-drag magnetic pull with haptic callbacks.
 */
class FluidBlobView(context: Context) : View(context) {

    enum class State {
        READY_SEND,
        READY_RECEIVE,
        MERGING,
        COMPLETE_SENT,
        COMPLETE_RECEIVED,
        RETRY,
    }

    var onMagneticPullThreshold: (() -> Unit)? = null

    private var state: State = State.READY_SEND
    private var colors: AppColors = AppColors.of(context)

    private var phase = 0f
    private var mergeProgress = 0f // 0 = separated, 1 = fully merged
    private var rippleProgress = 1f
    private var checkProgress = 0f

    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var dragging = false
    private var pullTriggered = false

    private var idleAnim: ValueAnimator? = null
    private var mergeAnim: ValueAnimator? = null
    private var rippleAnim: ValueAnimator? = null

    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val bridgePath = Path()
    private val checkPath = Path()

    fun applyTheme(newColors: AppColors) {
        colors = newColors
        invalidate()
    }

    fun setState(newState: State) {
        if (state == newState && newState != State.MERGING) return
        state = newState
        when (newState) {
            State.READY_SEND, State.READY_RECEIVE, State.RETRY -> {
                animateMergeTo(0f, 380L)
                checkProgress = 0f
            }
            State.MERGING -> {
                triggerRipple()
                animateMergeTo(1f, 520L)
            }
            State.COMPLETE_SENT, State.COMPLETE_RECEIVED -> {
                triggerRipple()
                animateMergeTo(1f, 320L)
                checkProgress = 1f
            }
        }
        invalidate()
    }

    fun triggerRipple() {
        rippleAnim?.cancel()
        rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 920L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                rippleProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateMergeTo(target: Float, durationMs: Long) {
        mergeAnim?.cancel()
        mergeAnim = ValueAnimator.ofFloat(mergeProgress, target).apply {
            duration = durationMs
            if (target > 0.5f) {
                interpolator = OvershootInterpolator(1.1f)
            } else {
                interpolator = AccelerateDecelerateInterpolator()
            }
            addUpdateListener {
                mergeProgress = (it.animatedValue as Float).coerceIn(0f, 1.08f)
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        idleAnim?.cancel()
        idleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3600L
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
        idleAnim?.cancel()
        mergeAnim?.cancel()
        rippleAnim?.cancel()
        idleAnim = null
        mergeAnim = null
        rippleAnim = null
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (state == State.COMPLETE_SENT || state == State.COMPLETE_RECEIVED) return false
        val maxPull = minOf(width, height) * 0.22f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                pullTriggered = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    val dx = event.x - width / 2f
                    val dy = event.y - height / 2f
                    val dist = hypot(dx, dy).coerceAtLeast(1f)
                    val clamped = dist.coerceAtMost(maxPull)
                    dragOffsetX = dx / dist * clamped * 0.48f
                    dragOffsetY = dy / dist * clamped * 0.48f
                    if (!pullTriggered && dy < -maxPull * 0.55f) {
                        pullTriggered = true
                        onMagneticPullThreshold?.invoke()
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                pullTriggered = false
                ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = 340L
                    interpolator = OvershootInterpolator(1.4f)
                    val sx = dragOffsetX
                    val sy = dragOffsetY
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        dragOffsetX = sx * f
                        dragOffsetY = sy * f
                        invalidate()
                    }
                    start()
                }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val minDim = minOf(w, h)
        if (minDim <= 0f) return
        val d = resources.displayMetrics.density
        val cx = w / 2f
        val cy = h / 2f
        val tAngle = phase * 2f * PI.toFloat()

        // Palette shifts smoothly by state (Apple/HarmonyOS electric blue -> cyan -> emerald)
        val (primary, secondary) = when (state) {
            State.READY_SEND -> colors.primary to Color.parseColor("#5AC8FA")
            State.READY_RECEIVE -> Color.parseColor("#007AFF") to Color.parseColor("#64D2FF")
            State.MERGING -> Color.parseColor("#0A84FF") to colors.success
            State.COMPLETE_SENT, State.COMPLETE_RECEIVED -> colors.success to Color.parseColor("#5AC8FA")
            State.RETRY -> colors.warning to Color.parseColor("#FFD60A")
        }

        // Ambient attraction rings (magnetic pulse near NFC zone)
        val ringCount = if (state == State.READY_RECEIVE || state == State.READY_SEND) 3 else 2
        for (i in 0 until ringCount) {
            val rawT = (phase + i.toFloat() / ringCount) % 1f
            val rt = if (state == State.READY_RECEIVE) (1f - rawT) else rawT // inward pull for receive!
            val rr = minDim * (0.19f + 0.29f * rt)
            val ra = ((1f - abs(rawT * 2f - 1f)) * (if (colors.isDark) 85f else 62f)).toInt().coerceIn(0, 255)
            ringPaint.color = Color.argb(ra, Color.red(primary), Color.green(primary), Color.blue(primary))
            ringPaint.strokeWidth = 1.6f * d
            canvas.drawCircle(cx, cy, rr, ringPaint)
        }

        // Transfer shockwave ripple on tap found / merge
        if (rippleProgress < 1f) {
            val sr = minDim * (0.20f + 0.30f * rippleProgress)
            val sa = ((1f - rippleProgress) * 190f).toInt().coerceIn(0, 255)
            ringPaint.color = Color.argb(sa, Color.red(secondary), Color.green(secondary), Color.blue(secondary))
            ringPaint.strokeWidth = (4.5f * (1f - rippleProgress * 0.65f)) * d
            canvas.drawCircle(cx, cy, sr, ringPaint)
        }

        // Blob geometry (two fluid orbs breathing and magnetically pulling together!)
        val m = mergeProgress.coerceIn(0f, 1f)
        val baseDist = minDim * 0.20f * (1f - m)
        val breathe = sin(tAngle) * minDim * 0.018f * (1f - m)
        val swayX = sin(tAngle * 0.5f) * minDim * 0.016f * (1f - m)

        // Upper blob = peer device / NFC antenna zone; Lower blob = this phone
        val c1x = cx - swayX - dragOffsetX * 0.25f
        val c1y = cy - baseDist - breathe
        val c2x = cx + swayX + dragOffsetX
        val c2y = cy + baseDist + breathe + dragOffsetY

        val r1 = minDim * (0.125f + 0.010f * sin(tAngle + 1.2f) + 0.075f * m)
        val r2 = minDim * (0.145f + 0.010f * cos(tAngle) + 0.055f * m)

        // Soft ambient glow behind merged center
        val glowR = minDim * (0.34f + 0.06f * m)
        glowPaint.shader = RadialGradient(
            cx, cy, glowR,
            intArrayOf(
                Color.argb(if (colors.isDark) 110 else 78, Color.red(secondary), Color.green(secondary), Color.blue(secondary)),
                Color.argb(0, Color.red(primary), Color.green(primary), Color.blue(primary)),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, glowR, glowPaint)

        // Draw organic liquid metaball bridge connecting the two blobs!
        val dist = hypot(c2x - c1x, c2y - c1y)
        val maxBridgeDist = (r1 + r2) * 2.15f
        if (dist > 0.01f && dist < maxBridgeDist && m < 0.96f) {
            drawMetaballBridge(canvas, c1x, c1y, r1, c2x, c2y, r2, dist, primary, secondary)
        }

        // Draw Blob 1 (Upper NFC / Peer Orb)
        blobPaint.shader = RadialGradient(
            c1x - r1 * 0.28f, c1y - r1 * 0.28f, r1 * 1.35f,
            intArrayOf(secondary, primary),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(c1x, c1y, r1, blobPaint)

        // Draw Blob 2 (Main Phone Orb)
        blobPaint.shader = RadialGradient(
            c2x - r2 * 0.28f, c2y - r2 * 0.28f, r2 * 1.35f,
            intArrayOf(secondary, primary),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(c2x, c2y, r2, blobPaint)

        // Subtle crisp white inner highlight on merged orb
        if (m > 0.45f) {
            val hAlpha = (((m - 0.45f) / 0.55f) * 70f).toInt().coerceIn(0, 70)
            blobPaint.shader = null
            blobPaint.color = Color.argb(hAlpha, 255, 255, 255)
            canvas.drawCircle(cx - r2 * 0.22f, cy - r2 * 0.24f, r2 * 0.42f, blobPaint)
        }

        // Checkmark icon when transfer completes!
        if (checkProgress > 0.05f) {
            val cs = minDim * 0.095f * checkProgress
            checkPaint.strokeWidth = (4.2f * d).coerceAtLeast(3f)
            checkPath.reset()
            checkPath.moveTo(cx - cs * 0.85f, cy + cs * 0.05f)
            checkPath.lineTo(cx - cs * 0.18f, cy + cs * 0.72f)
            checkPath.lineTo(cx + cs * 0.92f, cy - cs * 0.58f)
            canvas.drawPath(checkPath, checkPaint)
        }
    }

    /**
     * Smooth Bezier liquid neck between two circles (HarmonyOS / metaball feel).
     */
    private fun drawMetaballBridge(
        canvas: Canvas,
        x1: Float, y1: Float, r1: Float,
        x2: Float, y2: Float, r2: Float,
        d: Float,
        cStart: Int,
        cEnd: Int,
    ) {
        val v = 0.58f
        val angleBetween = atan2(y2 - y1, x2 - x1)
        val u1 = if (d < r1 + r2) kotlin.math.acos(((r1 * r1 + d * d - r2 * r2) / (2 * r1 * d)).coerceIn(-1f, 1f)) else 0f
        val u2 = if (d < r1 + r2) kotlin.math.acos(((r2 * r2 + d * d - r1 * r1) / (2 * r2 * d)).coerceIn(-1f, 1f)) else 0f
        val angleSpread = kotlin.math.acos(((r1 - r2) / d).coerceIn(-1f, 1f))

        val a1a = angleBetween + u1 + (angleSpread - u1) * v
        val a1b = angleBetween - u1 - (angleSpread - u1) * v
        val a2a = angleBetween + PI.toFloat() - u2 - (PI.toFloat() - u2 - angleSpread) * v
        val a2b = angleBetween - PI.toFloat() + u2 + (PI.toFloat() - u2 - angleSpread) * v

        val p1ax = x1 + r1 * cos(a1a); val p1ay = y1 + r1 * sin(a1a)
        val p1bx = x1 + r1 * cos(a1b); val p1by = y1 + r1 * sin(a1b)
        val p2ax = x2 + r2 * cos(a2a); val p2ay = y2 + r2 * sin(a2a)
        val p2bx = x2 + r2 * cos(a2b); val p2by = y2 + r2 * sin(a2b)

        val totalR = r1 + r2
        val d2 = minOf(v * 2.1f, hypot(p1ax - p2ax, p1ay - p2ay) / totalR) *
            minOf(1f, (d * 2f) / totalR)
        val h1 = r1 * d2 * 0.55f
        val h2 = r2 * d2 * 0.55f

        bridgePath.reset()
        bridgePath.moveTo(p1ax, p1ay)
        bridgePath.cubicTo(
            p1ax + h1 * cos(a1a - PI.toFloat() / 2f), p1ay + h1 * sin(a1a - PI.toFloat() / 2f),
            p2ax + h2 * cos(a2a + PI.toFloat() / 2f), p2ay + h2 * sin(a2a + PI.toFloat() / 2f),
            p2ax, p2ay,
        )
        bridgePath.lineTo(p2bx, p2by)
        bridgePath.cubicTo(
            p2bx + h2 * cos(a2b - PI.toFloat() / 2f), p2by + h2 * sin(a2b - PI.toFloat() / 2f),
            p1bx + h1 * cos(a1b + PI.toFloat() / 2f), p1by + h1 * sin(a1b + PI.toFloat() / 2f),
            p1bx, p1by,
        )
        bridgePath.close()

        blobPaint.shader = RadialGradient(
            (x1 + x2) / 2f, (y1 + y2) / 2f, sqrt(totalR * d).coerceAtLeast(10f),
            intArrayOf(cEnd, cStart),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(bridgePath, blobPaint)
    }
}
