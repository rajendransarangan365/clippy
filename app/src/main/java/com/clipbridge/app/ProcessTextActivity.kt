package com.clipbridge.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.clipbridge.app.core.ModePolicy
import com.clipbridge.app.core.SmartClassifier

/**
 * Invisible handler registered for ACTION_PROCESS_TEXT (appears as "ClipBridge" inside the
 * Android text-selection toolbar next to Cut | Copy | Share) AND ACTION_SEND (Share sheet for
 * plain text AND contact vCards from Vivo/Samsung/Google Dialer & Contacts!).
 */
class ProcessTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val raw = extractSharedText(intent)?.trim()

        if (!raw.isNullOrBlank()) {
            val isPhone = BridgeProtocol.looksLikePhoneNumber(raw)
            val payload = if (isPhone) BridgeProtocol.normalizePhoneNumber(raw) else raw
            val type = if (isPhone) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP

            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ClipBridge", payload))
            } catch (_: Exception) {}

            val cls = SmartClassifier.classify(payload, type)
            RecentClipStore.record(payload, type, "clipy")
            ClipBridgeService.addLog("Toolbar/Share captured (${SmartClassifier.safeMetadataSummary(cls.contentType, payload.length, cls.sensitivity)})")

            if (ClipBridgePrefs.isReceiveMode(this)) {
                Toast.makeText(
                    this,
                    "Copied locally (Receive Mode ON) — switch to Send in ClipBridge to share",
                    Toast.LENGTH_LONG,
                ).show()
            } else if (ClipBridgeService.isConnected) {
                ClipBridgeService.sendPayload(this, payload, type)
                Toast.makeText(
                    this,
                    "Sent to ${ClipBridgeService.peerName ?: "phone"}: ${payload.take(32)}",
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                Toast.makeText(
                    this,
                    "Staged for NFC & Last 5: ${payload.take(32)} — BT not connected",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        // Preserve selected text in the source app (never replace/delete it).
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun extractSharedText(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND -> {
                intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                    ?: extractFromVcardStream(intent)
            }
            else -> null
        }
    }

    private fun extractFromVcardStream(intent: Intent): String? {
        val streamUri: Uri = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        } ?: return null
        return try {
            contentResolver.openInputStream(streamUri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val vcard = reader.readText().take(32_768)
                ModePolicy.extractPhoneFromVcard(vcard)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
