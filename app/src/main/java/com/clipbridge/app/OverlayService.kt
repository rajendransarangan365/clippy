package com.clipbridge.app

import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.clipbridge.app.ui.AppColors
import com.clipbridge.app.ui.AppleUiComponents
import com.clipbridge.app.ui.applyElevation
import com.clipbridge.app.ui.attachSoftPress
import com.clipbridge.app.ui.dp
import com.clipbridge.app.ui.dpF
import com.clipbridge.app.ui.ovalDrawable
import com.clipbridge.app.ui.roundedRect
import kotlin.math.abs

/**
 * Responsive 3-state Clipy Edge Sidebar (styled to match system Light/Dark Apple-inspired palette):
 *   1. COLLAPSED — slim translucent edge handle flush with left/right screen edge
 *   2. EXPANDED  — compact 42dp floating Clipy icon with live BT status dot
 *   3. POPOVER   — Clean inset-grouped "Last 5" card with Copy / Send / NFC / Call / Open Link
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.clipbridge.app.OVERLAY_SHOW"
        const val ACTION_HIDE = "com.clipbridge.app.OVERLAY_HIDE"
        private const val AUTO_COLLAPSE_MS = 5000L

        @Volatile var isRunning: Boolean = false
            private set

        @Volatile private var instance: OverlayService? = null

        fun refreshIfRunning() {
            val svc = instance ?: return
            svc.handler.post { svc.updateStatusDot() }
        }

        fun canDraw(ctx: Context): Boolean = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

        fun start(ctx: Context) {
            ctx.startService(Intent(ctx, OverlayService::class.java).apply { action = ACTION_SHOW })
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, OverlayService::class.java))
        }
    }

    private enum class EdgeState { COLLAPSED, EXPANDED }

    private lateinit var wm: WindowManager
    private lateinit var clipboard: ClipboardManager
    private val handler = Handler(Looper.getMainLooper())

    private var edgeView: View? = null
    private var edgeParams: WindowManager.LayoutParams? = null
    private var statusDotView: View? = null
    private var edgeState = EdgeState.COLLAPSED

    private var panelView: View? = null
    private var panelOpen = false

    private val autoCollapseRunnable = Runnable {
        if (!panelOpen && edgeState == EdgeState.EXPANDED) {
            setEdgeState(EdgeState.COLLAPSED)
        }
    }

    private val windowType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        isRunning = true
        instance = this
        ClipyTileService.requestUpdate(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!canDraw(this)) {
            Toast.makeText(this, "Allow 'Display over other apps' first", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }
        showEdge(EdgeState.COLLAPSED)
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (panelOpen) showPanel()
        showEdge(edgeState)
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoCollapseRunnable)
        removePanel()
        removeEdge()
        if (instance === this) instance = null
        isRunning = false
        ClipyTileService.requestUpdate(this)
        super.onDestroy()
    }

    private fun screenW(): Int = resources.displayMetrics.widthPixels
    private fun screenH(): Int = resources.displayMetrics.heightPixels

    private fun clampY(y: Int, viewH: Int): Int {
        val minY = (screenH() * 0.10f).toInt()
        val maxY = (screenH() * 0.85f).toInt() - viewH
        return y.coerceIn(minY, maxY.coerceAtLeast(minY))
    }

    private fun setEdgeState(target: EdgeState) {
        handler.removeCallbacks(autoCollapseRunnable)
        showEdge(target)
        if (target == EdgeState.EXPANDED && !panelOpen) {
            handler.postDelayed(autoCollapseRunnable, AUTO_COLLAPSE_MS)
        }
    }

    private fun showEdge(state: EdgeState) {
        removeEdge()
        edgeState = state
        val colors = AppColors.of(this)
        val onLeft = ClipBridgePrefs.isOverlayOnLeft(this)
        val yFrac = ClipBridgePrefs.getOverlayYFraction(this)

        val view: View
        val viewW: Int
        val viewH: Int
        val xPos: Int

        if (state == EdgeState.COLLAPSED) {
            val touchW = dp(28)
            viewH = dp(72)
            viewW = touchW
            val container = FrameLayout(this)
            val bar = View(this).apply {
                background = roundedRect(
                    fillColor = Color.argb(215, Color.red(colors.primary), Color.green(colors.primary), Color.blue(colors.primary)),
                    radiusPx = dpF(99f),
                    strokeColor = Color.argb(180, 255, 255, 255),
                    strokeWidthPx = dp(1).coerceAtLeast(1),
                )
                applyElevation(this, dpF(3f))
            }
            val barLp = FrameLayout.LayoutParams(
                dp(5),
                dp(54),
                (if (onLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL,
            ).apply {
                if (onLeft) leftMargin = dp(2) else rightMargin = dp(2)
            }
            container.addView(bar, barLp)
            view = container
            xPos = if (onLeft) 0 else screenW() - viewW
        } else {
            viewW = dp(46)
            viewH = dp(46)
            val wrap = FrameLayout(this)
            val circle = FrameLayout(this).apply {
                background = ovalDrawable(
                    fillColor = colors.surfaceTranslucent,
                    strokeColor = colors.divider,
                    strokeWidthPx = dp(1).coerceAtLeast(1),
                )
                applyElevation(this, dpF(8f))
                addView(
                    ImageView(this@OverlayService).apply {
                        setImageResource(R.drawable.ic_sync)
                        setColorFilter(colors.primary)
                    },
                    FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER),
                )
            }
            val statusDot = View(this).apply { background = statusDotBg(colors) }
            statusDotView = statusDot
            wrap.addView(circle, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
            wrap.addView(statusDot, FrameLayout.LayoutParams(dp(11), dp(11), Gravity.END or Gravity.TOP))
            view = wrap
            xPos = if (onLeft) dp(10) else screenW() - viewW - dp(10)
        }

        val yPos = clampY((screenH() * yFrac).toInt(), viewH)
        val params = WindowManager.LayoutParams(
            viewW,
            viewH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xPos
            y = yPos
        }

        attachEdgeTouchListener(view, params, viewW, viewH, onLeft)

        if (Build.VERSION.SDK_INT >= 29) {
            view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
                }
            }
        }

        try {
            wm.addView(view, params)
            edgeView = view
            edgeParams = params
            if (state == EdgeState.EXPANDED) {
                view.scaleX = 0.72f
                view.scaleY = 0.72f
                view.alpha = 0f
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(200L)
                    .setInterpolator(OvershootInterpolator(1.05f))
                    .start()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Overlay error: ${e.message}", Toast.LENGTH_SHORT).show()
            stopSelf()
        }
    }

    private fun attachEdgeTouchListener(
        view: View,
        params: WindowManager.LayoutParams,
        viewW: Int,
        viewH: Int,
        startedOnLeft: Boolean,
    ) {
        view.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f
            private var dragged = false
            private val slop = dp(8)
            private val swipeTrigger = dp(24)

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        handler.removeCallbacks(autoCollapseRunnable)
                        startX = params.x
                        startY = params.y
                        downRawX = event.rawX
                        downRawY = event.rawY
                        dragged = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (abs(dx) > slop || abs(dy) > slop) {
                            dragged = true
                            params.x = (startX + dx).toInt().coerceIn(0, screenW() - viewW)
                            params.y = clampY((startY + dy).toInt(), viewH)
                            try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (!dragged) {
                            if (edgeState == EdgeState.COLLAPSED) {
                                setEdgeState(EdgeState.EXPANDED)
                            } else {
                                togglePanel()
                            }
                            v.performClick()
                        } else {
                            val inward = if (startedOnLeft) dx > swipeTrigger else dx < -swipeTrigger
                            val outward = if (startedOnLeft) dx < -swipeTrigger else dx > swipeTrigger
                            val mostlyHorizontal = abs(dx) > abs(dy) * 1.2f

                            if (mostlyHorizontal && edgeState == EdgeState.COLLAPSED && inward) {
                                setEdgeState(EdgeState.EXPANDED)
                            } else if (mostlyHorizontal && edgeState == EdgeState.EXPANDED && outward) {
                                setEdgeState(EdgeState.COLLAPSED)
                            } else {
                                val snapLeft = (params.x + viewW / 2) < (screenW() / 2)
                                ClipBridgePrefs.setOverlayOnLeft(this@OverlayService, snapLeft)
                                ClipBridgePrefs.setOverlayYFraction(
                                    this@OverlayService,
                                    params.y.toFloat() / screenH().toFloat(),
                                )
                                setEdgeState(edgeState)
                            }
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun togglePanel() {
        if (panelOpen) {
            removePanel()
            setEdgeState(EdgeState.COLLAPSED)
        } else {
            showPanel()
        }
    }

    private fun showPanel() {
        removePanel()
        handler.removeCallbacks(autoCollapseRunnable)
        val colors = AppColors.of(this)

        val currentClip = readClipboard()
        if (currentClip.isNotBlank() && RecentClipStore.items.none { it.text == currentClip }) {
            val type = if (BridgeProtocol.looksLikePhoneNumber(currentClip)) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
            RecentClipStore.record(currentClip, type, "clipboard", status = "Copied")
        }

        val widthPx = (screenW() * 0.88f).toInt().coerceIn(dp(260), dp(370))
        val maxPanelH = (screenH() * 0.65f).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = roundedRect(
                fillColor = colors.surface,
                radiusPx = dpF(22f),
                strokeColor = colors.divider,
                strokeWidthPx = 1,
            )
            applyElevation(this, dpF(16f))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_sync)
            setColorFilter(colors.primary)
        }
        val title = TextView(this).apply {
            text = "Clipboard · Last 5"
            textSize = 15f
            typeface = AppleUiComponents.MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(dp(8), 0, 0, 0)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            background = ovalDrawable(colors.surfaceSecondary)
            attachSoftPress()
            setOnClickListener {
                removePanel()
                setEdgeState(EdgeState.COLLAPSED)
            }
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(18), dp(18)))
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(28), dp(28)))
        container.addView(header)
        container.addView(AppleUiComponents.divider(this, colors))

        val itemsWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val last5 = RecentClipStore.items.take(5)
        val stagedText = RecentClipStore.getNfcItem()?.text
        if (last5.isEmpty()) {
            itemsWrap.addView(
                TextView(this).apply {
                    text = "No recent transfers yet.\nCopy or dial any number to share over Bluetooth or NFC."
                    textSize = 13f
                    setTextColor(colors.textSecondary)
                    setPadding(dp(4), dp(16), dp(4), dp(16))
                },
            )
        } else {
            last5.forEachIndexed { idx, item ->
                val isStaged = item.text == stagedText
                val kind = BridgeProtocol.classify(item.text, item.type)
                val displayStr = if (kind == ClipKind.PHONE) BridgeProtocol.formatDisplay(item.text) else item.text
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(9), dp(2), dp(9))
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setOnClickListener {
                        copyText(item.text)
                        RecentClipStore.selectedForNfc = item
                        toast("Copied: $displayStr")
                        removePanel()
                        setEdgeState(EdgeState.COLLAPSED)
                    }
                }
                textCol.addView(TextView(this).apply {
                    text = displayStr
                    textSize = 13.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = AppleUiComponents.MEDIUM
                    setTextColor(if (isStaged) colors.primary else colors.textPrimary)
                })
                val meta = when {
                    kind == ClipKind.OTP -> "One-time code"
                    kind == ClipKind.URL -> "Web link"
                    isStaged -> "NFC staged · ${item.status}"
                    else -> item.status
                }
                textCol.addView(TextView(this).apply {
                    text = meta
                    textSize = 11f
                    setTextColor(colors.textSecondary)
                })
                row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(
                    iconCircle(R.drawable.ic_send, colors.primaryTint, colors.primary) {
                        if (ClipBridgePrefs.isReceiveMode(this@OverlayService)) {
                            toast("Receive Mode is ON — switch to Send in ClipBridge")
                            return@iconCircle
                        }
                        RecentClipStore.selectedForNfc = item
                        ClipBridgeService.sendPayload(this@OverlayService, item.text, item.type)
                        toast("Sent: $displayStr")
                        removePanel()
                        setEdgeState(EdgeState.COLLAPSED)
                    },
                    LinearLayout.LayoutParams(dp(32), dp(32)).apply { leftMargin = dp(6) },
                )
                row.addView(
                    iconCircle(R.drawable.ic_nfc, colors.surfaceSecondary, colors.primary) {
                        if (ClipBridgePrefs.isReceiveMode(this@OverlayService)) {
                            toast("Receive Mode is ON — switch to Send for NFC share")
                            return@iconCircle
                        }
                        RecentClipStore.selectedForNfc = item
                        toast("NFC staged: $displayStr")
                        showPanel()
                    },
                    LinearLayout.LayoutParams(dp(32), dp(32)).apply { leftMargin = dp(5) },
                )
                if (kind == ClipKind.PHONE) {
                    row.addView(
                        iconCircle(R.drawable.ic_phone, colors.successTint, colors.success) {
                            val dialNum = BridgeProtocol.normalizePhoneNumber(item.text)
                            try {
                                startActivity(
                                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(dialNum)}")).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    },
                                )
                            } catch (_: Exception) {}
                            removePanel()
                            setEdgeState(EdgeState.COLLAPSED)
                        },
                        LinearLayout.LayoutParams(dp(32), dp(32)).apply { leftMargin = dp(5) },
                    )
                } else if (kind == ClipKind.URL) {
                    row.addView(
                        iconCircle(R.drawable.ic_share_nav, colors.primaryTint, colors.primary) {
                            try {
                                startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(item.text.trim())).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    },
                                )
                            } catch (_: Exception) {}
                            removePanel()
                            setEdgeState(EdgeState.COLLAPSED)
                        },
                        LinearLayout.LayoutParams(dp(32), dp(32)).apply { leftMargin = dp(5) },
                    )
                }
                itemsWrap.addView(row)
                if (idx < last5.lastIndex) {
                    itemsWrap.addView(AppleUiComponents.divider(this, colors))
                }
            }
        }

        val scroll = ScrollView(this).apply { addView(itemsWrap) }
        container.addView(
            scroll,
            LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (last5.size >= 5) height = (maxPanelH - dp(126)).coerceAtLeast(dp(180))
            },
        )

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        footer.addView(
            chipBtn("Grab Clip", colors.surfaceSecondary, colors.textPrimary) {
                val t = readClipboard()
                if (t.isBlank()) toast("Clipboard is empty")
                else {
                    val type = if (BridgeProtocol.looksLikePhoneNumber(t)) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP
                    RecentClipStore.record(t, type, "clipboard", status = "Copied")
                    toast("Added: ${t.take(28)}")
                    showPanel()
                }
            },
            LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(6) },
        )
        footer.addView(
            chipBtn("Open App", colors.primary, colors.onPrimary) {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                )
                removePanel()
                setEdgeState(EdgeState.COLLAPSED)
            },
            LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(6) },
        )
        footer.addView(
            chipBtn("Hide", colors.dangerTint, colors.danger) { stopSelf() },
            LinearLayout.LayoutParams(dp(58), dp(36)),
        )
        container.addView(footer)

        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }

        try {
            wm.addView(container, params)
            panelView = container
            panelOpen = true
            container.scaleX = 0.94f
            container.scaleY = 0.94f
            container.alpha = 0f
            container.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not show popup: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun iconCircle(resId: Int, bgColor: Int, tintColor: Int, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = ovalDrawable(bgColor)
            addView(
                ImageView(this@OverlayService).apply {
                    setImageResource(resId)
                    setColorFilter(tintColor)
                },
                LinearLayout.LayoutParams(dp(16), dp(16)),
            )
            attachSoftPress()
            setOnClickListener { onClick() }
        }

    private fun chipBtn(label: String, bgColor: Int, fgColor: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        typeface = AppleUiComponents.MEDIUM
        setTextColor(fgColor)
        background = roundedRect(bgColor, dpF(10f))
        attachSoftPress()
        setOnClickListener { onClick() }
    }

    private fun copyText(text: String) {
        try { clipboard.setPrimaryClip(ClipData.newPlainText("Clipy", text)) } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startActivity(
                    Intent(this, CopyActionActivity::class.java).apply {
                        putExtra(CopyActionActivity.EXTRA_COPY_TEXT, text)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                )
            } catch (_: Exception) {}
        }
    }

    private fun readClipboard(): String = try {
        if (clipboard.hasPrimaryClip()) clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "" else ""
    } catch (_: Exception) { "" }

    private fun removePanel() {
        panelView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panelView = null
        panelOpen = false
    }

    private fun removeEdge() {
        edgeView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        edgeView = null
        edgeParams = null
        statusDotView = null
    }

    private fun statusDotBg(colors: AppColors = AppColors.of(this)): GradientDrawable {
        val dotColor = when {
            ClipBridgeService.isConnected -> colors.success
            ClipBridgeService.isHostListening -> colors.primary
            else -> colors.warning
        }
        return ovalDrawable(dotColor, colors.surface, dp(1).coerceAtLeast(1))
    }

    private fun updateStatusDot() {
        statusDotView?.background = statusDotBg()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
