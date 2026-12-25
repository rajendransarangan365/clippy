package com.clipbridge.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles Answer / Decline / Hang Up actions from the incoming-call notification. */
class InCallActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_ANSWER = "com.clipbridge.app.INCALL_ANSWER"
        const val ACTION_END = "com.clipbridge.app.INCALL_END"
        const val ACTION_REPOST = "com.clipbridge.app.INCALL_REPOST"
        const val ACTION_REMOTE_ANSWER = "com.clipbridge.app.REMOTE_INCALL_ANSWER"
        const val ACTION_REMOTE_DECLINE = "com.clipbridge.app.REMOTE_INCALL_DECLINE"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_ANSWER -> ClipBridgeInCallService.answerCall()
            ACTION_END -> ClipBridgeInCallService.rejectOrDisconnect()
            ACTION_REPOST -> ClipBridgeInCallService.repostNotificationIfActive()
            ACTION_REMOTE_ANSWER -> ClipBridgeService.sendRemoteCallAction(
                context, "ANSWER", intent.getStringExtra(ClipBridgeService.EXTRA_PEER_ID),
            )
            ACTION_REMOTE_DECLINE -> ClipBridgeService.sendRemoteCallAction(
                context, "DECLINE", intent.getStringExtra(ClipBridgeService.EXTRA_PEER_ID),
            )
        }
    }
}
