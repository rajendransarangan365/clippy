package com.clipbridge.app

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Android Quick Settings tile ("Clipy") in the notification pull-down shade (API 24+).
 * Tap anytime to toggle the slim Clipy Edge Sidebar without opening the app.
 */
@TargetApi(Build.VERSION_CODES.N)
class ClipyTileService : TileService() {

    companion object {
        fun requestUpdate(ctx: Context) {
            if (Build.VERSION.SDK_INT < 24) return
            try {
                requestListeningState(ctx, ComponentName(ctx, ClipyTileService::class.java))
            } catch (_: Throwable) {}
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!OverlayService.canDraw(this)) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                val pi = PendingIntent.getActivity(
                    this,
                    901,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                startActivityAndCollapse(pi)
            } else {
                openActivityLegacy(intent)
            }
            return
        }
        if (OverlayService.isRunning) {
            OverlayService.stop(this)
        } else {
            OverlayService.start(this)
        }
        refreshTile()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openActivityLegacy(intent: Intent) {
        startActivityAndCollapse(intent)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = OverlayService.isRunning
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (ClipBridgeService.isConnected) {
            "Clipy • On"
        } else {
            "Clipy"
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                ClipBridgeService.isConnected -> ClipBridgeService.peerName ?: "Connected"
                ClipBridgeService.isHostListening -> "Hosting…"
                active -> "Sidebar ON"
                else -> "Tap to show"
            }
        }
        tile.updateTile()
    }
}
