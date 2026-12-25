package com.clipbridge.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.ClipBridgeService
import com.clipbridge.app.R
import com.clipbridge.app.core.DeviceRecord
import com.clipbridge.app.core.DeviceRegistry
import com.clipbridge.app.core.TrustStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Trusted Devices management screen (Section 3):
 * Displays name, platform, device type, connection status, last connected time, transports, trust status.
 * Never displays raw Bluetooth MAC addresses in the main list!
 */
class TrustedDevicesActivity : Activity() {

    private lateinit var colors: AppColors
    private lateinit var metrics: LayoutMetrics
    private lateinit var listCard: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Clipy)
        super.onCreate(savedInstanceState)
        colors = AppColors.of(this)
        metrics = LayoutMetrics.of(this)
        DeviceRegistry.init(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        renderDevices()
    }

    private fun buildUi() {
        if (Build.VERSION.SDK_INT < 30) {
            try {
                @Suppress("DEPRECATION") window.statusBarColor = colors.background
                @Suppress("DEPRECATION") window.navigationBarColor = colors.background
            } catch (_: Throwable) {}
        }

        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(metrics.screenPadH), dp(10), dp(metrics.screenPadH), dp(8))
        }
        header.addView(TextView(this).apply {
            text = "‹ Back"
            textSize = 16f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(4), dp(6), dp(12), dp(6))
            attachSoftPress()
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "+ Add Device"
            textSize = 14.5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.primary)
            setPadding(dp(10), dp(6), dp(4), dp(6))
            attachSoftPress()
            setOnClickListener { startActivity(Intent(this@TrustedDevicesActivity, AddDeviceActivity::class.java)) }
        })
        shell.addView(header)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(metrics.screenPadH), dp(4), dp(metrics.screenPadH), dp(24))
        }
        content.addView(TextView(this).apply {
            text = "Trusted Devices"
            textSize = metrics.titleSp + 5f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
        })
        content.addView(TextView(this).apply {
            text = "Authorized ClipBridge devices that can exchange clipboard content securely."
            textSize = metrics.bodySp - 0.5f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(3), 0, dp(14))
        })

        listCard = AppleUiComponents.groupedCard(this, colors, metrics, padV = 4)
        content.addView(listCard)
        scroll.addView(content)
        shell.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        shell.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom, left, right) = if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                listOf(sb.top, sb.bottom, sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            header.setPadding(dp(metrics.screenPadH) + left, top + dp(8), dp(metrics.screenPadH) + right, dp(6))
            scroll.setPadding(left, 0, right, bottom)
            insets
        }
        setContentView(shell)
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (!colors.isDark) mask else 0, mask)
            } catch (_: Throwable) {}
        }
    }

    private fun renderDevices() {
        listCard.removeAllViews()
        val devices = DeviceRegistry.getAllDevices(this)
        if (devices.isEmpty()) {
            listCard.addView(TextView(this).apply {
                text = "No ClipBridge devices added yet.\nTap + Add Device to scan a QR code or discover nearby devices."
                textSize = metrics.bodySp - 0.5f
                gravity = Gravity.CENTER
                setTextColor(colors.textSecondary)
                setPadding(dp(12), dp(26), dp(12), dp(26))
            })
            return
        }

        val onlinePeers = ClipBridgeService.connectedPeers.values.toList()
        devices.forEachIndexed { idx, dev ->
            val online = onlinePeers.any { it.deviceId == dev.deviceId || (dev.btAddress != null && it.btAddress == dev.btAddress) }
            val lastSeen = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(dev.lastSeen))
            val trustText = when (dev.trustedStatus) {
                TrustStatus.TRUSTED -> "Trusted"
                TrustStatus.PENDING -> "Pending"
                TrustStatus.REVOKED -> "Revoked"
                TrustStatus.ONE_TIME -> "One-time"
            }
            val transportsLabel = dev.supportedTransports.joinToString(" · ") {
                when (it) {
                    "BLUETOOTH_CLASSIC" -> "Bluetooth"
                    "NFC_HCE" -> "NFC"
                    else -> it
                }
            }.ifBlank { "Bluetooth" }

            val peerAvatar = com.clipbridge.app.core.DeviceAvatar.peerDefault(
                com.clipbridge.app.ClipBridgePrefs.getPeerAvatar(this, dev.deviceId),
            )
            val row = AppleUiComponents.settingsActionRow(
                this,
                if (online) R.drawable.ic_bt_connected else R.drawable.ic_phone,
                if (online) colors.successTint else if (dev.trustedStatus == TrustStatus.REVOKED) colors.dangerTint else colors.surfaceSecondary,
                if (online) colors.success else if (dev.trustedStatus == TrustStatus.REVOKED) colors.danger else colors.textSecondary,
                "${peerAvatar.glyph}  ${dev.deviceName}",
                "${if (online) "Connected" else "Offline"} · ${dev.platform} · $trustText · $transportsLabel\nLast seen: $lastSeen",
                colors,
                metrics,
            ) {
                showDeviceActions(dev, online, lastSeen, transportsLabel, trustText)
            }
            listCard.addView(row.root)
            if (idx < devices.lastIndex) listCard.addView(AppleUiComponents.divider(this, colors, insetStartDp = 42))
        }
    }

    private fun showDeviceActions(
        dev: DeviceRecord,
        online: Boolean,
        lastSeen: String,
        transportsLabel: String,
        trustText: String,
    ) {
        val actions = mutableListOf<String>()
        if (!online && dev.trustedStatus == TrustStatus.TRUSTED && dev.btAddress != null) actions.add("Connect")
        if (online) actions.add("Disconnect")
        actions.add("Rename")
        actions.add("View device details")
        if (dev.trustedStatus != TrustStatus.REVOKED) actions.add("Revoke trust")
        actions.add("Remove device")

        AlertDialog.Builder(this)
            .setTitle(dev.deviceName)
            .setItems(actions.toTypedArray()) { _, i ->
                when (actions[i]) {
                    "Connect" -> dev.btAddress?.let {
                        ClipBridgeService.connectTo(this, it)
                        Toast.makeText(this, "Connecting to ${dev.deviceName}…", Toast.LENGTH_SHORT).show()
                    }
                    "Disconnect" -> ClipBridgeService.disconnectPeer(this, dev.deviceId)
                    "Rename" -> showRename(dev)
                    "View device details" -> AlertDialog.Builder(this)
                        .setTitle(dev.deviceName)
                        .setMessage(
                            "Platform: ${dev.platform}\n" +
                                "Type: ${dev.capabilities}\n" +
                                "Trust status: $trustText\n" +
                                "Transports: $transportsLabel\n" +
                                "Auto Sync: ${if (dev.autoSyncEnabled) "Enabled" else "Manual only"}\n" +
                                "Last connected: $lastSeen\n" +
                                "Identity fingerprint: ${dev.fingerprint}",
                        )
                        .setPositiveButton("Close", null)
                        .show()
                    "Revoke trust" -> {
                        DeviceRegistry.revokeDevice(this, dev.deviceId)
                        ClipBridgeService.disconnectPeer(this, dev.deviceId)
                        Toast.makeText(this, "Trust revoked for ${dev.deviceName}", Toast.LENGTH_SHORT).show()
                    }
                    "Remove device" -> {
                        DeviceRegistry.removeDevice(this, dev.deviceId)
                        ClipBridgeService.disconnectPeer(this, dev.deviceId)
                        Toast.makeText(this, "Removed ${dev.deviceName}", Toast.LENGTH_SHORT).show()
                    }
                }
                renderDevices()
            }
            .show()
    }

    private fun showRename(dev: DeviceRecord) {
        val input = EditText(this).apply {
            setText(dev.deviceName)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Rename device")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val cleaned = input.text.toString().trim().take(48)
                if (cleaned.isNotBlank()) {
                    DeviceRegistry.trustDevice(this, dev.copy(deviceName = cleaned))
                    renderDevices()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
