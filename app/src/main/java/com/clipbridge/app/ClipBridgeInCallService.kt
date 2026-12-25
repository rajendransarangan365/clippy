package com.clipbridge.app

import android.Manifest
import android.annotation.TargetApi
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile
import com.clipbridge.app.ui.InCallActivity
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Full Android Telecom InCallService so ClipBridge / Clipy Dialer qualifies as the
 * Default Phone App (ROLE_DIALER / ACTION_CHANGE_DEFAULT_DIALER) on Android 9+!
 * Handles incoming, dialing, active, holding, and disconnected local calls safely.
 */
@TargetApi(23)
class ClipBridgeInCallService : InCallService() {

    companion object {
        const val CHANNEL_RINGING = "clipbridge_incall_ring_v3"
        const val CHANNEL_ONGOING = "clipbridge_incall_ongoing_v3"
        const val NOTIF_ID_INCALL = 3001

        @Volatile private var instance: ClipBridgeInCallService? = null
        @Volatile var currentCall: Call? = null
            private set
        val allCalls = CopyOnWriteArrayList<Call>()
        @Volatile var isMuted: Boolean = false
            private set
        @Volatile var isSpeakerOn: Boolean = false
            private set
        @Volatile var callConnectedAtMs: Long = 0L
            private set
        @Volatile var isInCallUiVisible: Boolean = false
            private set
        private val dtmfHandler = Handler(Looper.getMainLooper())
        private val mainHandler = Handler(Looper.getMainLooper())
        private var proximityLock: PowerManager.WakeLock? = null

        fun updateProximityForCall(ctx: Context) {
            if (Build.VERSION.SDK_INT < 21) return
            val call = currentCall
            val state = if (call != null && Build.VERSION.SDK_INT >= 23) call.state else Call.STATE_DISCONNECTED
            val shouldHold = call != null && !isSpeakerOn &&
                (state == Call.STATE_ACTIVE || state == Call.STATE_DIALING || state == Call.STATE_CONNECTING)
            try {
                if (shouldHold) {
                    if (proximityLock?.isHeld == true) return
                    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                    if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
                    val wl = proximityLock ?: pm.newWakeLock(
                        PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                        "clipbridge:proximity_call",
                    ).also {
                        it.setReferenceCounted(false)
                        proximityLock = it
                    }
                    wl.acquire(4L * 60L * 60L * 1000L)
                } else {
                    val wl = proximityLock ?: return
                    if (wl.isHeld) wl.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
                }
            } catch (_: Throwable) {}
        }

        fun releaseProximity() {
            try {
                val wl = proximityLock ?: return
                if (wl.isHeld) {
                    if (Build.VERSION.SDK_INT >= 21) wl.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
                    else wl.release()
                }
            } catch (_: Throwable) {}
        }

        private var uiListener: (() -> Unit)? = null
        fun setUiListener(listener: (() -> Unit)?) {
            uiListener = listener
        }

        fun setInCallUiVisible(visible: Boolean) {
            isInCallUiVisible = visible
            // Post notification transitions asynchronously so Activity pause/resume finishes cleanly!
            mainHandler.post {
                try {
                    val svc = instance ?: return@post
                    val call = currentCall
                    if (call == null || (Build.VERSION.SDK_INT >= 23 && call.state == Call.STATE_DISCONNECTED)) {
                        svc.clearInCallNotification()
                        return@post
                    }
                    if (isInCallUiVisible) {
                        svc.clearInCallNotification()
                    } else {
                        svc.postInCallNotification(call)
                    }
                } catch (_: Throwable) {}
            }
        }

        fun repostNotificationIfActive() {
            val svc = instance ?: return
            val call = currentCall ?: return
            if (Build.VERSION.SDK_INT >= 23 && call.state != Call.STATE_DISCONNECTED) {
                svc.postInCallNotification(call)
            }
        }

        private fun notifyUi() {
            uiListener?.invoke()
        }

        fun answerCall() {
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    currentCall?.answer(VideoProfile.STATE_AUDIO_ONLY)
                }
            } catch (_: Throwable) {}
        }

        fun rejectOrDisconnect() {
            val c = currentCall ?: return
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    if (c.state == Call.STATE_RINGING) {
                        c.reject(false, null)
                    } else {
                        c.disconnect()
                    }
                }
            } catch (_: Throwable) {}
        }

        fun toggleMute() {
            val svc = instance ?: return
            isMuted = !isMuted
            try {
                svc.setMuted(isMuted)
            } catch (_: Throwable) {}
            notifyUi()
        }

        fun toggleSpeaker() {
            val svc = instance ?: return
            isSpeakerOn = !isSpeakerOn
            try {
                val route = if (isSpeakerOn) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE
                svc.setAudioRoute(route)
            } catch (_: Throwable) {}
            updateProximityForCall(svc)
            notifyUi()
        }

        /** Sends a real carrier DTMF tone (for 190 / 198 / bank IVR menus). */
        fun playDtmf(digit: Char) {
            val call = currentCall ?: return
            if (Build.VERSION.SDK_INT < 23) return
            if (digit !in "0123456789*#") return
            try {
                call.stopDtmfTone()
                call.playDtmfTone(digit)
                dtmfHandler.postDelayed({
                    try { call.stopDtmfTone() } catch (_: Throwable) {}
                }, 180L)
            } catch (_: Throwable) {}
        }

        fun isCallOnHold(): Boolean {
            val c = currentCall ?: return false
            return Build.VERSION.SDK_INT >= 23 && c.state == Call.STATE_HOLDING
        }

        fun toggleHold() {
            val c = currentCall ?: return
            if (Build.VERSION.SDK_INT < 23) return
            try {
                if (c.state == Call.STATE_HOLDING) c.unhold() else c.hold()
            } catch (_: Throwable) {}
            notifyUi()
        }

        fun getSecondaryCall(): Call? = allCalls.firstOrNull { it !== currentCall }

        fun canMergeCalls(): Boolean = allCalls.size >= 2

        fun swapCalls() {
            if (Build.VERSION.SDK_INT < 23) return
            val other = getSecondaryCall() ?: return
            try {
                if (other.state == Call.STATE_HOLDING) {
                    other.unhold()
                } else {
                    currentCall?.hold()
                }
                currentCall = other
            } catch (_: Throwable) {}
            notifyUi()
        }

        /** Merges active + held calls into a real carrier conference call! */
        fun mergeCalls(): Boolean {
            if (Build.VERSION.SDK_INT < 23 || allCalls.size < 2) return false
            val first = currentCall ?: allCalls.firstOrNull() ?: return false
            val second = allCalls.firstOrNull { it !== first } ?: return false
            return try {
                first.conference(second)
                notifyUi()
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun getConferenceCount(call: Call): Int =
            if (Build.VERSION.SDK_INT >= 23) call.children?.size ?: 0 else 0

        /**
         * Reads real Android call properties & voice radio type (HD / VoNR / VoLTE / Wi-Fi / 3G / 2G)
         * without fabricating labels when hardware or permissions don't expose them.
         */
        fun getVoiceTechBadges(ctx: Context, call: Call): List<String> {
            val badges = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 23) {
                val props = try { call.details?.callProperties ?: 0 } catch (_: Throwable) { 0 }
                if (Build.VERSION.SDK_INT >= 25 && (props and Call.Details.PROPERTY_WIFI) != 0) {
                    badges.add("Wi-Fi")
                }
                if ((props and Call.Details.PROPERTY_HIGH_DEF_AUDIO) != 0) {
                    badges.add("HD")
                }
            }
            if (!badges.contains("Wi-Fi")) {
                try {
                    val hasPerm = Build.VERSION.SDK_INT < 23 ||
                        ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                    if (hasPerm) {
                        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                        val netType = if (Build.VERSION.SDK_INT >= 24) {
                            tm?.voiceNetworkType ?: android.telephony.TelephonyManager.NETWORK_TYPE_UNKNOWN
                        } else {
                            @Suppress("DEPRECATION")
                            tm?.networkType ?: android.telephony.TelephonyManager.NETWORK_TYPE_UNKNOWN
                        }
                        when (netType) {
                            20 /* TelephonyManager.NETWORK_TYPE_NR (API 29+) */ -> badges.add("VoNR")
                            android.telephony.TelephonyManager.NETWORK_TYPE_LTE -> badges.add("VoLTE")
                            android.telephony.TelephonyManager.NETWORK_TYPE_UMTS,
                            android.telephony.TelephonyManager.NETWORK_TYPE_HSDPA,
                            android.telephony.TelephonyManager.NETWORK_TYPE_HSUPA,
                            android.telephony.TelephonyManager.NETWORK_TYPE_HSPA,
                            android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP -> badges.add("3G")
                            android.telephony.TelephonyManager.NETWORK_TYPE_GSM,
                            android.telephony.TelephonyManager.NETWORK_TYPE_GPRS,
                            android.telephony.TelephonyManager.NETWORK_TYPE_EDGE -> badges.add("2G")
                        }
                    }
                } catch (_: Throwable) {}
            }
            return badges
        }

        /** Allows remote DIAL_END to disconnect cleanly via InCallService when Clipy is Default Phone app! */
        fun hasActiveLocalCall(): Boolean = currentCall != null

        fun resolveCallerDisplay(ctx: Context, number: String): Pair<String, String> {
            val clean = number.ifBlank { "Unknown" }
            if (clean == "Unknown") return "Unknown Caller" to ""
            if (Build.VERSION.SDK_INT >= 23 &&
                ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
            ) {
                return clean to ""
            }
            return try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(clean))
                ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val name = cursor.getString(0).orEmpty()
                            if (name.isNotBlank()) return name to clean
                        }
                    }
                clean to ""
            } catch (_: Throwable) {
                clean to ""
            }
        }
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            if (state == Call.STATE_ACTIVE && callConnectedAtMs == 0L) {
                callConnectedAtMs = System.currentTimeMillis()
            }
            if (state == Call.STATE_DISCONNECTED) {
                ClipBridgeService.broadcastIncomingCallState(this@ClipBridgeInCallService, "ENDED", "", "")
                allCalls.remove(call)
                val next = allCalls.firstOrNull()
                if (currentCall === call) currentCall = next
                if (next == null) {
                    clearInCallNotification()
                    releaseProximity()
                    callConnectedAtMs = 0L
                    isMuted = false
                    isSpeakerOn = false
                } else if (!isInCallUiVisible) {
                    postInCallNotification(next)
                    updateProximityForCall(this@ClipBridgeInCallService)
                }
            } else if (state == Call.STATE_ACTIVE) {
                ClipBridgeService.broadcastIncomingCallState(this@ClipBridgeInCallService, "ACTIVE", "", "")
                currentCall = call
                updateProximityForCall(this@ClipBridgeInCallService)
                // Call picked up: clear ringing heads-up immediately! Show quiet ongoing bar only if UI minimized.
                if (isInCallUiVisible) {
                    clearInCallNotification()
                } else {
                    postInCallNotification(call)
                }
            } else {
                updateProximityForCall(this@ClipBridgeInCallService)
                if (!isInCallUiVisible) {
                    postInCallNotification(call)
                }
            }
            notifyUi()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel()
    }

    override fun onDestroy() {
        releaseProximity()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Called by Android Telecom when user taps the ongoing-call indicator chip or returns to a call! */
    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        try {
            startActivity(
                Intent(this, InCallActivity::class.java).apply {
                    putExtra(InCallActivity.EXTRA_OPEN_KEYPAD, showDialpad)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                },
            )
        } catch (_: Throwable) {}
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (!allCalls.contains(call)) allCalls.add(call)
        currentCall = call
        if (allCalls.size == 1) {
            callConnectedAtMs = 0L
            isMuted = false
            isSpeakerOn = false
        }
        call.registerCallback(callCallback)
        if (Build.VERSION.SDK_INT >= 23 && call.state == Call.STATE_ACTIVE) {
            callConnectedAtMs = System.currentTimeMillis()
        }
        postInCallNotification(call)
        // Mirror incoming call alert to connected trusted peers (Bluetooth watch concept, A <-> B!)
        if (Build.VERSION.SDK_INT >= 23 && call.state == Call.STATE_RINGING) {
            val num = call.details?.handle?.schemeSpecificPart.orEmpty()
            val (displayName, _) = resolveCallerDisplay(this, num)
            ClipBridgeService.broadcastIncomingCallState(this, "RINGING", num, displayName)
        }
        // Bring up full-screen InCallActivity cleanly for incoming & active local calls
        try {
            startActivity(
                Intent(this, InCallActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
            )
        } catch (_: Throwable) {}
        notifyUi()
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        call.unregisterCallback(callCallback)
        allCalls.remove(call)
        val next = allCalls.firstOrNull()
        if (currentCall === call) {
            currentCall = next
        }
        if (next == null) {
            callConnectedAtMs = 0L
            isMuted = false
            isSpeakerOn = false
            releaseProximity()
            clearInCallNotification()
        } else if (!isInCallUiVisible) {
            postInCallNotification(next)
        }
        notifyUi()
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        if (audioState != null) {
            isMuted = audioState.isMuted
            isSpeakerOn = audioState.route == CallAudioState.ROUTE_SPEAKER
            notifyUi()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RINGING, "Incoming Calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Full-screen alert for incoming calls (ringtone handled by system Phone settings)"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ONGOING, "Ongoing Call", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Persistent status bar entry while a call is active (never pops over full-screen UI)"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun pendingFlags(): Int = if (Build.VERSION.SDK_INT >= 23) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    } else PendingIntent.FLAG_UPDATE_CURRENT

    private fun postInCallNotification(call: Call) {
        if (Build.VERSION.SDK_INT < 23) return
        val number = call.details?.handle?.schemeSpecificPart.orEmpty()
        val (title, sub) = resolveCallerDisplay(this, number)
        val isRinging = call.state == Call.STATE_RINGING
        val showHeadsUp = isRinging && !isInCallUiVisible
        val channelId = if (showHeadsUp) CHANNEL_RINGING else CHANNEL_ONGOING

        val fullScreenIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, InCallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
            pendingFlags(),
        )
        val endPending = PendingIntent.getBroadcast(
            this, 1,
            Intent(this, InCallActionReceiver::class.java).apply { action = InCallActionReceiver.ACTION_END },
            pendingFlags(),
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        builder
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle(title)
            .setContentText(
                when {
                    isRinging -> "Incoming call${if (sub.isNotBlank()) " · $sub" else ""}"
                    call.state == Call.STATE_ACTIVE -> "Call active · Tap to return"
                    else -> "Calling… · Tap to return"
                },
            )
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenIntent)
        if (showHeadsUp) {
            builder.setFullScreenIntent(fullScreenIntent, true)
        }

        if (isRinging) {
            val answerPending = PendingIntent.getBroadcast(
                this, 2,
                Intent(this, InCallActionReceiver::class.java).apply { action = InCallActionReceiver.ACTION_ANSWER },
                pendingFlags(),
            )
            builder.addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Decline", endPending).build())
            builder.addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Answer", answerPending).build())
        } else {
            builder.addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Hang Up", endPending).build())
        }
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID_INCALL, builder.build())
        } catch (_: Throwable) {}
    }

    private fun clearInCallNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID_INCALL)
        } catch (_: Throwable) {}
    }
}
