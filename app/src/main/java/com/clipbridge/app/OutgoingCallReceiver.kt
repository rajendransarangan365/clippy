package com.clipbridge.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.clipbridge.app.core.RemoteCallPolicy
import com.clipbridge.app.ui.CallBridgeDialerActivity

/**
 * Captures the phone number dialed in Google Dialer on Android 9 (Moto Z2 Force).
 *   - If Remote Call Intercept is ON & a trusted peer (e.g. Vivo X300) is connected,
 *     cancels the local dial (`resultData = null`) and places the call on the peer's SIM card!
 *   - Otherwise preserves ClipBridge's normal clipboard/call capture (only in Send Mode).
 */
class OutgoingCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_NEW_OUTGOING_CALL) return

        @Suppress("DEPRECATION")
        val rawNumber = intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER) ?: return
        val cleaned = RemoteCallPolicy.sanitizeDialNumber(rawNumber)
            ?: BridgeProtocol.normalizePhoneNumber(rawNumber)
        if (cleaned.length < 3) return

        // CRITICAL LOOP FIX: If our paired peer just requested THIS device to place this call,
        // let THIS device's SIM place it instead of echoing it back to the caller device!
        if (ClipBridgeService.isRecentlyRemotePlaced(cleaned)) {
            ClipBridgeService.addLog("Allowing remote-requested SIM call (loop guard)")
            return
        }

        // Remote SIM Call Handoff (A -> B or B -> A)
        if (RemoteCallPolicy.shouldInterceptOutgoingCall(
                interceptEnabled = ClipBridgePrefs.isRemoteDialInterceptEnabled(context),
                isConnected = ClipBridgeService.isConnected,
                hasTrustedConnectedPeer = ClipBridgeService.hasTrustedConnectedPeer(),
            )
        ) {
            // Abort local Google Dialer call on Moto Z2 Force!
            resultData = null
            ClipBridgeService.sendRemoteDial(context, cleaned)
            try {
                context.startActivity(
                    Intent(context, CallBridgeDialerActivity::class.java).apply {
                        putExtra(CallBridgeDialerActivity.EXTRA_REMOTE_STARTED_NUMBER, cleaned)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                )
            } catch (_: Throwable) {}
            return
        }

        if (!ClipBridgePrefs.isAutoCaptureCalls(context)) return
        if (ClipBridgePrefs.isReceiveMode(context)) return

        RecentClipStore.record(cleaned, BridgeProtocol.TYPE_CALL, "dialer")
        ClipBridgeService.addLog("Dialer call captured (type=PHONE len=${cleaned.length})")
        ClipBridgeService.sendPayload(context, cleaned, BridgeProtocol.TYPE_CALL)
    }
}
