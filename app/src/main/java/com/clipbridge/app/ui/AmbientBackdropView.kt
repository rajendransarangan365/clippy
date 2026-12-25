package com.clipbridge.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View

/**
 * Soft atmospheric silk-gradient backdrop matching the ClipBridge luminous Light & Dark aesthetic:
 *   Light: crisp pearl blue-white (#F6F8FF) -> soft ice blue (#E4EEFF) -> airy lavender (#ECE7FF)
 *   Dark:  deep obsidian (#070B14) -> subtle midnight navy (#0E172A) -> soft indigo (#16132B)
 */
class AmbientBackdropView(context: Context) : View(context) {

    private var isDark: Boolean = AppColors.of(context).isDark
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wavePath = Path()

    fun setDark(dark: Boolean) {
        isDark = dark
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bgPaint.shader = LinearGradient(
            0f, 0f, w * 0.7f, h,
            if (isDark) intArrayOf(Color.parseColor("#090D16"), Color.parseColor("#0D1526"), Color.parseColor("#131026"))
            else intArrayOf(Color.parseColor("#F7F9FF"), Color.parseColor("#E9F0FF"), Color.parseColor("#EDE8FF")),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Soft glowing radial aura behind hero stage
        orbPaint.shader = RadialGradient(
            w * 0.50f, h * 0.31f, w * 0.68f,
            if (isDark) intArrayOf(Color.parseColor("#441E5AFF"), Color.parseColor("#000A1428"))
            else intArrayOf(Color.parseColor("#CCBFD8FF"), Color.parseColor("#00FFFFFF")),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(w * 0.50f, h * 0.31f, w * 0.68f, orbPaint)

        // Subtle lavender silk wave across lower-right
        wavePath.reset()
        wavePath.moveTo(0f, h * 0.52f)
        wavePath.cubicTo(w * 0.30f, h * 0.42f, w * 0.65f, h * 0.62f, w, h * 0.46f)
        wavePath.lineTo(w, h)
        wavePath.lineTo(0f, h)
        wavePath.close()
        wavePaint.shader = LinearGradient(
            0f, h * 0.45f, w, h,
            if (isDark) intArrayOf(Color.parseColor("#1A5E5CE6"), Color.parseColor("#00000000"))
            else intArrayOf(Color.parseColor("#44D9D0FF"), Color.parseColor("#22E8F2FF")),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(wavePath, wavePaint)
    }
}
