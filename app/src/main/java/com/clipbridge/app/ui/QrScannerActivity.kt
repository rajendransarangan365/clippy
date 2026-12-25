package com.clipbridge.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory

/**
 * Custom portrait-locked, Apple-inspired full-screen QR scanner:
 *   - Fixes ZXing's sideways `sensorLandscape` default!
 *   - Removes the ugly red laser line & black letterbox bars!
 *   - Crisp rounded blue reticle overlay, Torch toggle, and Close button.
 */
class QrScannerActivity : Activity() {

    companion object {
        const val EXTRA_SCAN_RESULT = "qr_scan_result"
    }

    private lateinit var barcodeView: DecoratedBarcodeView
    private var torchOn = false
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        barcodeView = DecoratedBarcodeView(this).apply {
            barcodeView.decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            statusView.visibility = View.GONE
            viewFinder.visibility = View.GONE // We draw our own sleek Apple-style reticle!
        }
        root.addView(barcodeView, FrameLayout.LayoutParams(-1, -1))

        // Crisp translucent dark mask with centered rounded square cutout + blue corner brackets
        root.addView(ReticleOverlayView(this), FrameLayout.LayoutParams(-1, -1))

        // Top floating bar (Close + Torch)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = ovalDrawable(Color.parseColor("#66000000"))
            attachSoftPress()
            setOnClickListener { setResult(RESULT_CANCELED); finish() }
        }
        val title = TextView(this).apply {
            text = "Scan ClipBridge QR"
            textSize = 17f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
        }
        val torchBtn = TextView(this).apply {
            text = "Flash"
            textSize = 13f
            gravity = Gravity.CENTER
            typeface = AppleUiComponents.MEDIUM
            setTextColor(Color.WHITE)
            background = roundedRect(Color.parseColor("#66000000"), dpF(99f))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            attachSoftPress()
            setOnClickListener {
                torchOn = !torchOn
                if (torchOn) barcodeView.setTorchOn() else barcodeView.setTorchOff()
                text = if (torchOn) "Flash On" else "Flash"
                background = roundedRect(Color.parseColor(if (torchOn) "#CC0A84FF" else "#66000000"), dpF(99f))
            }
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(dp(40), dp(40)))
        topBar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(torchBtn, LinearLayout.LayoutParams(-2, dp(38)))
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Bottom caption
        val hint = TextView(this).apply {
            text = "Align the QR code from the other phone inside the frame"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E5FFFFFF"))
            setPadding(dp(24), dp(10), dp(24), dp(28))
        }
        root.addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                sb.top to sb.bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            topBar.setPadding(dp(18), top + dp(10), dp(18), dp(10))
            hint.setPadding(dp(24), dp(10), dp(24), bottom + dp(24))
            insets
        }

        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                window.insetsController?.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
            } catch (_: Throwable) {}
        }

        barcodeView.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) {
                val txt = result?.text?.trim().orEmpty()
                if (txt.isEmpty() || handled) return
                handled = true
                barcodeView.pause()
                setResult(RESULT_OK, Intent().putExtra(EXTRA_SCAN_RESULT, txt))
                finish()
            }

            override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        handled = false
        barcodeView.resume()
    }

    override fun onPause() {
        barcodeView.pause()
        super.onPause()
    }

    private class ReticleOverlayView(context: android.content.Context) : View(context) {
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#88000000") }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.parseColor("#3987F6")
        }
        private val frameRect = RectF()
        private val holePath = Path()
        private val outerPath = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density
            val box = minOf(w, h) * 0.68f
            val left = (w - box) / 2f
            val top = (h - box) / 2f
            val rad = 24f * d
            frameRect.set(left, top, left + box, top + box)

            outerPath.reset()
            outerPath.addRect(0f, 0f, w, h, Path.Direction.CW)
            holePath.reset()
            holePath.addRoundRect(frameRect, rad, rad, Path.Direction.CW)
            outerPath.op(holePath, Path.Op.DIFFERENCE)
            canvas.drawPath(outerPath, dimPaint)

            // Crisp corner accents
            strokePaint.strokeWidth = 4.2f * d
            val arm = 30f * d
            val r = rad
            // Top-left
            canvas.drawArc(left, top, left + r * 2, top + r * 2, 180f, 90f, false, strokePaint)
            canvas.drawLine(left + r, top, left + arm, top, strokePaint)
            canvas.drawLine(left, top + r, left, top + arm, strokePaint)
            // Top-right
            canvas.drawArc(left + box - r * 2, top, left + box, top + r * 2, 270f, 90f, false, strokePaint)
            canvas.drawLine(left + box - arm, top, left + box - r, top, strokePaint)
            canvas.drawLine(left + box, top + r, left + box, top + arm, strokePaint)
            // Bottom-left
            canvas.drawArc(left, top + box - r * 2, left + r * 2, top + box, 90f, 90f, false, strokePaint)
            canvas.drawLine(left, top + box - arm, left, top + box - r, strokePaint)
            canvas.drawLine(left + r, top + box, left + arm, top + box, strokePaint)
            // Bottom-right
            canvas.drawArc(left + box - r * 2, top + box - r * 2, left + box, top + box, 0f, 90f, false, strokePaint)
            canvas.drawLine(left + box, top + box - arm, left + box, top + box - r, strokePaint)
            canvas.drawLine(left + box - arm, top + box, left + box - r, top + box, strokePaint)
        }
    }
}
