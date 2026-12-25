package com.clipbridge.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * Reusable Apple-inspired UI builders:
 * inset-grouped cards, hairline dividers, primary/secondary pill buttons with soft press feedback,
 * monochrome icon badges, and iOS-Settings-style rows.
 */
object AppleUiComponents {

    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    fun sectionLabel(ctx: Context, text: String, colors: AppColors, m: LayoutMetrics): TextView =
        TextView(ctx).apply {
            this.text = text.uppercase()
            textSize = m.sectionHeaderSp
            typeface = MEDIUM
            if (Build.VERSION.SDK_INT >= 21) letterSpacing = 0.06f
            setTextColor(colors.textSecondary)
            setPadding(ctx.dp(12), 0, ctx.dp(12), ctx.dp(if (m.isCompact) 4 else 6))
        }

    fun groupedCard(ctx: Context, colors: AppColors, m: LayoutMetrics, padH: Int = m.cardPadH, padV: Int = m.cardPadV): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(padH), ctx.dp(padV), ctx.dp(padH), ctx.dp(padV))
            background = roundedRect(
                fillColor = colors.surface,
                radiusPx = ctx.dpF(m.cardRadius.toFloat()),
                strokeColor = if (colors.isDark) colors.divider else null,
                strokeWidthPx = if (colors.isDark) 1 else 0,
            )
            if (!colors.isDark) applyElevation(this, ctx.dpF(0.6f))
        }

    fun divider(ctx: Context, colors: AppColors, insetStartDp: Int = 0): View =
        View(ctx).apply {
            setBackgroundColor(colors.divider)
            layoutParams = LinearLayout.LayoutParams(-1, 1).apply {
                if (insetStartDp > 0) leftMargin = ctx.dp(insetStartDp)
            }
        }

    fun primaryButton(
        ctx: Context,
        label: String,
        colors: AppColors,
        m: LayoutMetrics,
        fillColor: Int = colors.primary,
        textColor: Int = colors.onPrimary,
        iconRes: Int? = null,
        heightDp: Int = m.buttonHeight,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
        background = roundedRect(fillColor, ctx.dpF(12f))
        layoutParams = LinearLayout.LayoutParams(-1, ctx.dp(heightDp))
        if (iconRes != null) {
            addView(
                ImageView(ctx).apply {
                    setImageResource(iconRes)
                    setColorFilter(textColor)
                },
                LinearLayout.LayoutParams(ctx.dp(17), ctx.dp(17)).apply { rightMargin = ctx.dp(6) },
            )
        }
        addView(
            TextView(ctx).apply {
                text = label
                textSize = m.bodySp
                typeface = MEDIUM
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(textColor)
            },
        )
        attachSoftPress()
        setOnClickListener { onClick() }
    }

    fun secondaryButton(
        ctx: Context,
        label: String,
        colors: AppColors,
        m: LayoutMetrics,
        iconRes: Int? = null,
        heightDp: Int = m.buttonHeight,
        tintColor: Int = colors.primary,
        bgColor: Int = colors.primaryTint,
        onClick: () -> Unit,
    ): LinearLayout = primaryButton(
        ctx = ctx,
        label = label,
        colors = colors,
        m = m,
        fillColor = bgColor,
        textColor = tintColor,
        iconRes = iconRes,
        heightDp = heightDp,
        onClick = onClick,
    )

    fun styleSwitch(sw: Switch, colors: AppColors) {
        if (Build.VERSION.SDK_INT >= 23) {
            val states = arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked),
            )
            sw.trackTintList = ColorStateList(states, intArrayOf(colors.success, colors.switchOffTrack))
            sw.thumbTintList = ColorStateList(states, intArrayOf(colors.switchThumb, colors.switchThumb))
        }
        sw.setTextColor(colors.textPrimary)
    }

    fun iconBadge(
        ctx: Context,
        iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        sizeDp: Int = 30,
        iconDp: Int = 16,
    ): LinearLayout = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = roundedRect(bgColor, ctx.dpF(sizeDp * 0.28f))
        addView(
            ImageView(ctx).apply {
                setImageResource(iconRes)
                setColorFilter(tintColor)
            },
            LinearLayout.LayoutParams(ctx.dp(iconDp), ctx.dp(iconDp)),
        )
    }

    data class SettingsToggleRow(val root: LinearLayout, val toggle: Switch, val titleView: TextView)

    fun settingsToggleRow(
        ctx: Context,
        title: String,
        subtitle: String?,
        checked: Boolean,
        colors: AppColors,
        m: LayoutMetrics,
        onChanged: (Boolean) -> Unit,
    ): SettingsToggleRow {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ctx.dp(if (m.isCompact) 8 else 11), 0, ctx.dp(if (m.isCompact) 8 else 11))
        }
        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tvTitle = TextView(ctx).apply {
            text = title
            textSize = m.bodySp
            typeface = REGULAR
            setTextColor(colors.textPrimary)
        }
        textCol.addView(tvTitle)
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(TextView(ctx).apply {
                text = subtitle
                textSize = m.captionSp
                setTextColor(colors.textSecondary)
                setPadding(0, ctx.dp(1), 0, 0)
            })
        }
        val sw = Switch(ctx).apply {
            isChecked = checked
            showText = false
            styleSwitch(this, colors)
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = ctx.dp(10) })
        row.addView(sw, LinearLayout.LayoutParams(-2, -2))
        row.setOnClickListener { sw.toggle() }
        return SettingsToggleRow(row, sw, tvTitle)
    }

    data class SettingsActionRow(val root: LinearLayout, val subtitleView: TextView)

    fun settingsActionRow(
        ctx: Context,
        iconRes: Int,
        iconBg: Int,
        iconTint: Int,
        title: String,
        subtitle: String,
        colors: AppColors,
        m: LayoutMetrics,
        onClick: () -> Unit,
    ): SettingsActionRow {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ctx.dp(if (m.isCompact) 9 else 12), 0, ctx.dp(if (m.isCompact) 9 else 12))
            isClickable = true
            isFocusable = true
            attachSoftPress()
            setOnClickListener { onClick() }
        }
        val badge = iconBadge(ctx, iconRes, iconTint, iconBg, sizeDp = 30, iconDp = 16)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(12), 0, ctx.dp(8), 0)
        }
        col.addView(TextView(ctx).apply {
            text = title
            textSize = m.bodySp
            setTextColor(colors.textPrimary)
        })
        val sub = TextView(ctx).apply {
            text = subtitle
            textSize = m.captionSp
            setTextColor(colors.textSecondary)
        }
        col.addView(sub)
        val chevron = TextView(ctx).apply {
            text = "›"
            textSize = 20f
            setTextColor(colors.textTertiary)
        }
        row.addView(badge, LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30)))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(chevron)
        return SettingsActionRow(row, sub)
    }

    fun compactIconCircle(
        ctx: Context,
        iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        sizeDp: Int = 32,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = ovalDrawable(bgColor)
        isClickable = true
        isFocusable = true
        addView(
            ImageView(ctx).apply {
                setImageResource(iconRes)
                setColorFilter(tintColor)
            },
            LinearLayout.LayoutParams(ctx.dp(16), ctx.dp(16)),
        )
        attachSoftPress()
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(sizeDp))
    }
}
