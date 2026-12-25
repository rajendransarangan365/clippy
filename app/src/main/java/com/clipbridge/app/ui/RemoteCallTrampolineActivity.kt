package com.clipbridge.app.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.clipbridge.app.ClipBridgeService

/**
 * Minimal over-lockscreen trampoline used when a trusted paired device requests a SIM call
 * while this phone is locked or has its screen off (fixes Android 14–17 / Vivo OriginOS
 * background-activity & lockscreen call blocks without weakening pairing security).
 */
class RemoteCallTrampolineActivity : Activity() {

    companion object {
        const val EXTRA_NUMBER = "remote_call_number"
        const val EXTRA_TRANSFER_ID = "remote_call_transfer_id"
        const val EXTRA_PEER_ADDR = "remote_call_peer_addr"
        const val EXTRA_PEER_NAME = "remote_call_peer_name"

        fun launch(
            ctx: Context,
            number: String,
            transferId: String,
            peerAddr: String,
            peerName: String,
        ) {
            ctx.startActivity(
                Intent(ctx, RemoteCallTrampolineActivity::class.java).apply {
                    putExtra(EXTRA_NUMBER, number)
                    putExtra(EXTRA_TRANSFER_ID, transferId)
                    putExtra(EXTRA_PEER_ADDR, peerAddr)
                    putExtra(EXTRA_PEER_NAME, peerName)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                    )
                },
            )
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var dispatched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val colors = AppColors.of(this)
        val peerName = intent?.getStringExtra(EXTRA_PEER_NAME).orEmpty().ifBlank { "paired device" }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(colors.background)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            addView(TextView(this@RemoteCallTrampolineActivity).apply {
                text = "Placing call"
                textSize = 22f
                typeface = AppleUiComponents.MEDIUM
                setTextColor(colors.textPrimary)
                gravity = Gravity.CENTER
            })
            addView(TextView(this@RemoteCallTrampolineActivity).apply {
                text = "Requested by $peerName"
                textSize = 14f
                setTextColor(colors.textSecondary)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
        }
        setContentView(root)

        val number = intent?.getStringExtra(EXTRA_NUMBER).orEmpty()
        val transferId = intent?.getStringExtra(EXTRA_TRANSFER_ID).orEmpty()
        val peerAddr = intent?.getStringExtra(EXTRA_PEER_ADDR).orEmpty()

        if (number.isBlank()) {
            finish()
            return
        }

        // Wait briefly for window focus / screen-on so TelecomManager allows the call from lockscreen.
        handler.postDelayed({
            if (dispatched || isFinishing) return@postDelayed
            dispatched = true
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    if (km != null && km.isKeyguardLocked) {
                        // Still attempt placement immediately even if device has secure PIN/biometric.
                        val ok = ClipBridgeService.placeSimCallFromContext(this, number)
                        ClipBridgeService.reportTrampolineCallResult(this, peerAddr, transferId, ok)
                        finishAfterDelay()
                        return@postDelayed
                    }
                }
            } catch (_: Throwable) {}
            val ok = ClipBridgeService.placeSimCallFromContext(this, number)
            ClipBridgeService.reportTrampolineCallResult(this, peerAddr, transferId, ok)
            finishAfterDelay()
        }, 180L)
    }

    private fun finishAfterDelay() {
        handler.postDelayed({ if (!isFinishing) finish() }, 600L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
