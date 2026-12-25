package com.clipbridge.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * Apple-inspired Light/Dark semantic color tokens (system-controlled via UI_MODE_NIGHT_MASK).
 * Matches exact specification:
 *   Light: bg #F5F5F7, surface #FFFFFF, primary #007AFF, text #1D1D1F, sec #86868B, div #E5E5EA
 *   Dark:  bg #000000, surface #1C1C1E, secSurf #2C2C2E, primary #0A84FF, text #FFFFFF, sec #98989D, div #38383A
 */
data class AppColors(
    val isDark: Boolean,
    val background: Int,
    val surface: Int,
    val surfaceSecondary: Int,
    val surfaceTranslucent: Int,
    val primary: Int,
    val primaryTint: Int,
    val onPrimary: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textTertiary: Int,
    val divider: Int,
    val success: Int,
    val successTint: Int,
    val warning: Int,
    val warningTint: Int,
    val danger: Int,
    val dangerTint: Int,
    val switchOffTrack: Int,
    val switchThumb: Int,
    val rippleRing: Int,
) {
    companion object {
        fun of(ctx: Context): AppColors {
            val mode = try {
                com.clipbridge.app.ClipBridgePrefs.getThemeMode(ctx)
            } catch (_: Throwable) {
                com.clipbridge.app.ThemeMode.SYSTEM
            }
            val isDark = when (mode) {
                com.clipbridge.app.ThemeMode.LIGHT -> false
                com.clipbridge.app.ThemeMode.DARK -> true
                com.clipbridge.app.ThemeMode.SYSTEM -> {
                    (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                }
            }
            return if (isDark) dark() else light()
        }

        fun light() = AppColors(
            isDark = false,
            background = Color.parseColor("#F5F5F7"),
            surface = Color.parseColor("#FFFFFF"),
            surfaceSecondary = Color.parseColor("#EFEFF4"),
            surfaceTranslucent = Color.parseColor("#EBFFFFFF"),
            primary = Color.parseColor("#007AFF"),
            primaryTint = Color.parseColor("#18007AFF"),
            onPrimary = Color.WHITE,
            textPrimary = Color.parseColor("#1D1D1F"),
            textSecondary = Color.parseColor("#86868B"),
            textTertiary = Color.parseColor("#AEAEB2"),
            divider = Color.parseColor("#E5E5EA"),
            success = Color.parseColor("#28CD41"),
            successTint = Color.parseColor("#1A28CD41"),
            warning = Color.parseColor("#FF9500"),
            warningTint = Color.parseColor("#1AFF9500"),
            danger = Color.parseColor("#FF3B30"),
            dangerTint = Color.parseColor("#1AFF3B30"),
            switchOffTrack = Color.parseColor("#E9E9EA"),
            switchThumb = Color.WHITE,
            rippleRing = Color.parseColor("#007AFF"),
        )

        fun dark() = AppColors(
            isDark = true,
            background = Color.parseColor("#000000"),
            surface = Color.parseColor("#1C1C1E"),
            surfaceSecondary = Color.parseColor("#2C2C2E"),
            surfaceTranslucent = Color.parseColor("#E01C1C1E"),
            primary = Color.parseColor("#0A84FF"),
            primaryTint = Color.parseColor("#290A84FF"),
            onPrimary = Color.WHITE,
            textPrimary = Color.parseColor("#FFFFFF"),
            textSecondary = Color.parseColor("#98989D"),
            textTertiary = Color.parseColor("#636366"),
            divider = Color.parseColor("#38383A"),
            success = Color.parseColor("#30D158"),
            successTint = Color.parseColor("#2630D158"),
            warning = Color.parseColor("#FF9F0A"),
            warningTint = Color.parseColor("#26FF9F0A"),
            danger = Color.parseColor("#FF453A"),
            dangerTint = Color.parseColor("#26FF453A"),
            switchOffTrack = Color.parseColor("#39393D"),
            switchThumb = Color.WHITE,
            rippleRing = Color.parseColor("#0A84FF"),
        )
    }
}

enum class HeightClass { ULTRA_COMPACT, COMPACT, EXPANDED }

/**
 * Adaptive spacing, corner radii, typography, and component sizes derived strictly
 * from the live window configuration (zero hardcoded screen heights).
 * Targets: 320x568, 360x640 (Moto Z2 Force 16:9), 411x731, 393x852, 450x978 (Vivo X300), 480x960.
 */
data class LayoutMetrics(
    val widthDp: Int,
    val heightDp: Int,
    val isLandscape: Boolean,
    val heightClass: HeightClass,
    val screenPadH: Int,
    val screenPadV: Int,
    val sectionGap: Int,
    val cardPadH: Int,
    val cardPadV: Int,
    val cardRadius: Int,
    val buttonHeight: Int,
    val smallButtonHeight: Int,
    val headerHeight: Int,
    val bottomNavHeight: Int,
    val heroArtSize: Int,
    val previewMaxLines: Int,
    val titleSp: Float,
    val deviceNameSp: Float,
    val sectionHeaderSp: Float,
    val bodySp: Float,
    val captionSp: Float,
    val useHorizontalHero: Boolean,
    val maxContentWidthDp: Int,
) {
    val isCompact: Boolean get() = heightClass != HeightClass.EXPANDED

    companion object {
        fun of(ctx: Context): LayoutMetrics {
            val cfg = ctx.resources.configuration
            val widthDp = cfg.screenWidthDp.coerceAtLeast(300)
            val heightDp = cfg.screenHeightDp.coerceAtLeast(320)
            val isLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE || widthDp > heightDp
            val heightClass = when {
                isLandscape || heightDp <= 590 -> HeightClass.ULTRA_COMPACT
                heightDp <= 740 -> HeightClass.COMPACT
                else -> HeightClass.EXPANDED
            }
            return when (heightClass) {
                HeightClass.ULTRA_COMPACT -> LayoutMetrics(
                    widthDp = widthDp,
                    heightDp = heightDp,
                    isLandscape = isLandscape,
                    heightClass = heightClass,
                    screenPadH = if (widthDp <= 340) 10 else 12,
                    screenPadV = 6,
                    sectionGap = 8,
                    cardPadH = 12,
                    cardPadV = 10,
                    cardRadius = 14,
                    buttonHeight = 38,
                    smallButtonHeight = 32,
                    headerHeight = 46,
                    bottomNavHeight = 52,
                    heroArtSize = 62,
                    previewMaxLines = 2,
                    titleSp = 17f,
                    deviceNameSp = 15.5f,
                    sectionHeaderSp = 11.5f,
                    bodySp = 13.5f,
                    captionSp = 11.5f,
                    useHorizontalHero = true,
                    maxContentWidthDp = if (isLandscape) 920 else 560,
                )
                HeightClass.COMPACT -> LayoutMetrics(
                    widthDp = widthDp,
                    heightDp = heightDp,
                    isLandscape = isLandscape,
                    heightClass = heightClass,
                    screenPadH = if (widthDp <= 340) 12 else 14,
                    screenPadV = 8,
                    sectionGap = 10,
                    cardPadH = 14,
                    cardPadV = 12,
                    cardRadius = 16,
                    buttonHeight = 42,
                    smallButtonHeight = 34,
                    headerHeight = 50,
                    bottomNavHeight = 56,
                    heroArtSize = 72,
                    previewMaxLines = 2,
                    titleSp = 18.5f,
                    deviceNameSp = 16.5f,
                    sectionHeaderSp = 12f,
                    bodySp = 14f,
                    captionSp = 12f,
                    useHorizontalHero = true,
                    maxContentWidthDp = 580,
                )
                HeightClass.EXPANDED -> LayoutMetrics(
                    widthDp = widthDp,
                    heightDp = heightDp,
                    isLandscape = isLandscape,
                    heightClass = heightClass,
                    screenPadH = 18,
                    screenPadV = 12,
                    sectionGap = 14,
                    cardPadH = 18,
                    cardPadV = 16,
                    cardRadius = 20,
                    buttonHeight = 48,
                    smallButtonHeight = 38,
                    headerHeight = 56,
                    bottomNavHeight = 62,
                    heroArtSize = 112,
                    previewMaxLines = 3,
                    titleSp = 21f,
                    deviceNameSp = 18.5f,
                    sectionHeaderSp = 12.5f,
                    bodySp = 15f,
                    captionSp = 12.5f,
                    useHorizontalHero = false,
                    maxContentWidthDp = 600,
                )
            }
        }
    }
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

fun roundedRect(
    fillColor: Int,
    radiusPx: Float,
    strokeColor: Int? = null,
    strokeWidthPx: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    setColor(fillColor)
    cornerRadius = radiusPx
    if (strokeColor != null && strokeWidthPx > 0) {
        setStroke(strokeWidthPx, strokeColor)
    }
}

fun ovalDrawable(
    fillColor: Int,
    strokeColor: Int? = null,
    strokeWidthPx: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(fillColor)
    if (strokeColor != null && strokeWidthPx > 0) {
        setStroke(strokeWidthPx, strokeColor)
    }
}

/** Soft Apple-like press feedback (scale down to 0.97 + slight fade) without harsh bounce. */
fun View.attachSoftPress() {
    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate()
                    .scaleX(0.97f)
                    .scaleY(0.97f)
                    .alpha(0.86f)
                    .setDuration(90L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(160L)
                    .setInterpolator(OvershootInterpolator(0.8f))
                    .start()
            }
        }
        false
    }
}

fun applyElevation(view: View, px: Float) {
    if (Build.VERSION.SDK_INT >= 21) {
        view.elevation = px
    }
}
