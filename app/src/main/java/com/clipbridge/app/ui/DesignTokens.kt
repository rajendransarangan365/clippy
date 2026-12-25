package com.clipbridge.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * ClipBridge unified Light/Dark semantic design tokens.
 *
 * Dark theme:
 *   Primary background:  #090E1B
 *   Secondary background:#111827
 *   Card background:     #172235
 *   Elevated surface:    #202D43
 *   Primary accent:      #3987F6
 *   Secondary accent:    #61A5FF
 *   Primary text:        #F5F7FB
 *   Secondary text:      #9BA9BD
 *   Success:             #20C997
 *   Warning:             #F5B942
 *   Error:               #EF5350
 *   Divider:             #29364A
 *
 * Light theme:
 *   Background:          #F5F7FB
 *   Surface:             #FFFFFF
 *   Elevated surface:    #EDF2F9
 *   Primary accent:      #1769D2
 *   Primary text:        #172033
 *   Secondary text:      #68768A
 */
data class AppColors(
    val isDark: Boolean,
    val background: Int,
    val backgroundSecondary: Int,
    val surface: Int,
    val surfaceSecondary: Int,
    val surfaceTranslucent: Int,
    val primary: Int,
    val secondaryAccent: Int,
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
            background = Color.parseColor("#F5F7FB"),
            backgroundSecondary = Color.parseColor("#EDF2F9"),
            surface = Color.parseColor("#FFFFFF"),
            surfaceSecondary = Color.parseColor("#EDF2F9"),
            surfaceTranslucent = Color.parseColor("#F5FFFFFF"),
            primary = Color.parseColor("#1769D2"),
            secondaryAccent = Color.parseColor("#3987F6"),
            primaryTint = Color.parseColor("#171769D2"),
            onPrimary = Color.WHITE,
            textPrimary = Color.parseColor("#172033"),
            textSecondary = Color.parseColor("#68768A"),
            textTertiary = Color.parseColor("#93A0B2"),
            divider = Color.parseColor("#E2E8F2"),
            success = Color.parseColor("#12A67A"),
            successTint = Color.parseColor("#1A12A67A"),
            warning = Color.parseColor("#C98A12"),
            warningTint = Color.parseColor("#1AC98A12"),
            danger = Color.parseColor("#D93E3B"),
            dangerTint = Color.parseColor("#1AD93E3B"),
            switchOffTrack = Color.parseColor("#D5DCE6"),
            switchThumb = Color.WHITE,
            rippleRing = Color.parseColor("#1769D2"),
        )

        fun dark() = AppColors(
            isDark = true,
            background = Color.parseColor("#090E1B"),
            backgroundSecondary = Color.parseColor("#111827"),
            surface = Color.parseColor("#172235"),
            surfaceSecondary = Color.parseColor("#202D43"),
            surfaceTranslucent = Color.parseColor("#F2111827"),
            primary = Color.parseColor("#3987F6"),
            secondaryAccent = Color.parseColor("#61A5FF"),
            primaryTint = Color.parseColor("#243987F6"),
            onPrimary = Color.WHITE,
            textPrimary = Color.parseColor("#F5F7FB"),
            textSecondary = Color.parseColor("#9BA9BD"),
            textTertiary = Color.parseColor("#6B7B93"),
            divider = Color.parseColor("#29364A"),
            success = Color.parseColor("#20C997"),
            successTint = Color.parseColor("#2420C997"),
            warning = Color.parseColor("#F5B942"),
            warningTint = Color.parseColor("#24F5B942"),
            danger = Color.parseColor("#EF5350"),
            dangerTint = Color.parseColor("#24EF5350"),
            switchOffTrack = Color.parseColor("#29364A"),
            switchThumb = Color.parseColor("#F5F7FB"),
            rippleRing = Color.parseColor("#3987F6"),
        )
    }
}

enum class HeightClass { ULTRA_COMPACT, COMPACT, EXPANDED }

/**
 * Responsive 8dp-grid spacing, 16–20dp corner radii, and restrained typography scale.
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
                    screenPadH = 16,
                    screenPadV = 8,
                    sectionGap = 16,
                    cardPadH = 16,
                    cardPadV = 12,
                    cardRadius = 16,
                    buttonHeight = 44,
                    smallButtonHeight = 36,
                    headerHeight = 52,
                    bottomNavHeight = 60,
                    heroArtSize = 56,
                    previewMaxLines = 3,
                    titleSp = 24f,
                    deviceNameSp = 16f,
                    sectionHeaderSp = 13f,
                    bodySp = 14f,
                    captionSp = 12f,
                    useHorizontalHero = true,
                    maxContentWidthDp = if (isLandscape) 920 else 560,
                )
                HeightClass.COMPACT -> LayoutMetrics(
                    widthDp = widthDp,
                    heightDp = heightDp,
                    isLandscape = isLandscape,
                    heightClass = heightClass,
                    screenPadH = 16,
                    screenPadV = 8,
                    sectionGap = 16,
                    cardPadH = 16,
                    cardPadV = 14,
                    cardRadius = 18,
                    buttonHeight = 44,
                    smallButtonHeight = 36,
                    headerHeight = 56,
                    bottomNavHeight = 64,
                    heroArtSize = 64,
                    previewMaxLines = 3,
                    titleSp = 26f,
                    deviceNameSp = 16f,
                    sectionHeaderSp = 13f,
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
                    screenPadH = 20,
                    screenPadV = 12,
                    sectionGap = 20,
                    cardPadH = 16,
                    cardPadV = 16,
                    cardRadius = 20,
                    buttonHeight = 48,
                    smallButtonHeight = 40,
                    headerHeight = 60,
                    bottomNavHeight = 68,
                    heroArtSize = 72,
                    previewMaxLines = 4,
                    titleSp = 28f,
                    deviceNameSp = 16f,
                    sectionHeaderSp = 13f,
                    bodySp = 15f,
                    captionSp = 12.5f,
                    useHorizontalHero = false,
                    maxContentWidthDp = 620,
                )
            }
        }
    }
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

fun Context.isReducedMotion(): Boolean = try {
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Throwable) {
    false
}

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

/** Subtle, reduced-motion-aware press feedback (scale 0.985 + slight fade). */
fun View.attachSoftPress() {
    setOnTouchListener { v, event ->
        if (v.context.isReducedMotion()) return@setOnTouchListener false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate()
                    .scaleX(0.985f)
                    .scaleY(0.985f)
                    .alpha(0.88f)
                    .setDuration(75L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(130L)
                    .setInterpolator(DecelerateInterpolator())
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
