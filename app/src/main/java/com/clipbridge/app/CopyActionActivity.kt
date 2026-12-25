package com.clipbridge.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast

/**
 * Tiny transparent activity launched from the notification's "Copy" button
 * so Android 10+ (Vivo X300) grants foreground clipboard write permission reliably.
 */
class CopyActionActivity : Activity() {
    companion object {
        const val EXTRA_COPY_TEXT = "copy_text"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(EXTRA_COPY_TEXT)
        if (!text.isNullOrBlank()) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ClipBridge", text))
            Toast.makeText(this, "Copied: $text", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
