package com.clipbridge.app.pairing

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Generates ultra-sharp, chunky, fast-scanning offline QR code bitmaps (EC Level L,
 * generous quiet zone, zero blurry bilinear scaling when drawn on phone screens!).
 */
object QrCodec {
    fun generateBitmap(content: String, sizePx: Int, fgColor: Int = Color.BLACK, bgColor: Int = Color.WHITE): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        // Generate at native integer module size first so edges stay 100% razor-sharp!
        val rawMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        val mw = rawMatrix.width
        val mh = rawMatrix.height
        val scale = (sizePx / maxOf(mw, mh)).coerceAtLeast(1)
        val outW = mw * scale
        val outH = mh * scale
        val pixels = IntArray(outW * outH)
        for (my in 0 until mh) {
            for (mx in 0 until mw) {
                val color = if (rawMatrix.get(mx, my)) fgColor else bgColor
                val baseY = my * scale
                val baseX = mx * scale
                for (dy in 0 until scale) {
                    val rowOff = (baseY + dy) * outW + baseX
                    for (dx in 0 until scale) {
                        pixels[rowOff + dx] = color
                    }
                }
            }
        }
        return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, outW, 0, 0, outW, outH)
        }
    }
}
