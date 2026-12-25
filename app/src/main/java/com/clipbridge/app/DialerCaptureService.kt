package com.clipbridge.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Optional fallback for Google Dialer (com.google.android.dialer):
 * Tracks the digits shown in Google Dialer's dialpad and forwards them to the
 * connected Vivo X300 when the user taps the Call button — even if Android
 * suppresses NEW_OUTGOING_CALL (e.g. no SIM / Android 10+).
 */
class DialerCaptureService : AccessibilityService() {

    private var lastTypedDigits: String = ""
    private var lastTypedTs: Long = 0L

    private val supportedExactPackages = setOf(
        "com.android.contacts", // Vivo OriginOS/Funtouch dialer (BBKTwelveKeyDialer) & AOSP Contacts/Dialer
        "com.vivo.contacts",
        "com.coloros.contacts",
        "com.oneplus.dialer",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.android.incallui",
        "com.android.server.telecomui",
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!ClipBridgePrefs.isAutoCaptureCalls(this)) return
        if (ClipBridgePrefs.isReceiveMode(this)) return

        val pkg = event.packageName?.toString()?.lowercase() ?: return
        if (!pkg.contains("dialer") &&
            !pkg.contains("telecom") &&
            !pkg.contains("incallui") &&
            pkg !in supportedExactPackages
        ) {
            return
        }

        val combinedText = buildString {
            event.text.forEach { append(it).append(' ') }
            event.contentDescription?.let { append(it).append(' ') }
        }.trim()

        // Track phone number typed into the dialpad EditText / digits display (including spaces/dashes like "98765 43210").
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            val phoneMatch = Regex("\\+?[0-9][0-9\\s\\-().*#]{3,20}[0-9]").find(combinedText)?.value
            if (phoneMatch != null && BridgeProtocol.looksLikePhoneNumber(phoneMatch)) {
                val norm = BridgeProtocol.normalizePhoneNumber(phoneMatch)
                if (norm.count { it.isDigit() } >= 5) {
                    lastTypedDigits = norm
                    lastTypedTs = System.currentTimeMillis()
                }
            }
        }

        // Send when the user taps a Call button while recent digits are present.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            val desc = combinedText.lowercase()
            val isCallClick = desc.contains("dial") || desc.contains("call")
            val fresh = (System.currentTimeMillis() - lastTypedTs) < 20_000L
            if (isCallClick && lastTypedDigits.length >= 5 && fresh) {
                RecentClipStore.record(lastTypedDigits, BridgeProtocol.TYPE_CALL, "dialer")
                ClipBridgeService.addLog("Dialer accessibility captured (type=PHONE len=${lastTypedDigits.length})")
                ClipBridgeService.sendPayload(this, lastTypedDigits, BridgeProtocol.TYPE_CALL)
                lastTypedDigits = ""
            }
        }
    }

    override fun onInterrupt() {}
}
