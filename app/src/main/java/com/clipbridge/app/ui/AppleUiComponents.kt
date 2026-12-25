package com.clipbridge.app.ui

import android.content.Context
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
 * Reusable ClipBridge design-system components.
 * Restrained styling: 8dp grid, 16–20dp radii, hairline dividers, accessible touch targets.
 */
object AppleUiComponents {

    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    fun sectionLabel(ctx: Context, text: String, colors: AppColors, m: LayoutMetrics): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = if (m.isCompact) 15f else 17f
            typeface = MEDIUM
            setTextColor(colors.textPrimary)
            setPadding(ctx.dp(2), 0, ctx.dp(2), ctx.dp(8))
        }

    fun sectionHeaderRow(
        ctx: Context,
        title: String,
        actionLabel: String?,
        colors: AppColors,
        m: LayoutMetrics,
        onAction: (() -> Unit)? = null,
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(2), 0, ctx.dp(2), ctx.dp(8))
        addView(
            TextView(ctx).apply {
                text = title
                textSize = if (m.isCompact) 16f else 18f
                typeface = MEDIUM
                setTextColor(colors.textPrimary)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            addView(
                TextView(ctx).apply {
                    text = actionLabel
                    textSize = 13.5f
                    typeface = MEDIUM
                    setTextColor(colors.primary)
                    setPadding(ctx.dp(8), ctx.dp(4), ctx.dp(2), ctx.dp(4))
                    isClickable = true
                    isFocusable = true
                    attachSoftPress()
                    setOnClickListener { onAction() }
                },
            )
        }
    }

    fun groupedCard(
        ctx: Context,
        colors: AppColors,
        m: LayoutMetrics,
        padH: Int = m.cardPadH,
        padV: Int = m.cardPadV,
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(padH), ctx.dp(padV), ctx.dp(padH), ctx.dp(padV))
        background = roundedRect(
            fillColor = colors.surface,
            radiusPx = ctx.dpF(m.cardRadius.toFloat()),
            strokeColor = if (colors.isDark) colors.divider else colors.divider,
            strokeWidthPx = 1,
        )
        if (!colors.isDark) applyElevation(this, ctx.dpF(0.4f))
    }

    fun divider(ctx: Context, colors: AppColors, insetStartDp: Int = 0): View =
        View(ctx).apply {
            setBackgroundColor(colors.divider)
            layoutParams = LinearLayout.LayoutParams(-1, 1).apply {
                if (insetStartDp > 0) leftMargin = ctx.dp(insetStartDp)
            }
        }

    fun statusPill(
        ctx: Context,
        label: String,
        dotColor: Int,
        bgColor: Int,
        textColor: Int = dotColor,
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedRect(bgColor, ctx.dpF(99f))
        setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
        contentDescription = label
        addView(
            View(ctx).apply { background = ovalDrawable(dotColor) },
            LinearLayout.LayoutParams(ctx.dp(7), ctx.dp(7)).apply { rightMargin = ctx.dp(6) },
        )
        addView(
            TextView(ctx).apply {
                text = label
                textSize = 12f
                typeface = MEDIUM
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(textColor)
            },
        )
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
        contentDescription = label
        setPadding(ctx.dp(16), 0, ctx.dp(16), 0)
        background = roundedRect(fillColor, ctx.dpF(14f))
        layoutParams = LinearLayout.LayoutParams(-1, ctx.dp(heightDp))
        if (iconRes != null) {
            addView(
                ImageView(ctx).apply {
                    setImageResource(iconRes)
                    setColorFilter(textColor)
                },
                LinearLayout.LayoutParams(ctx.dp(17), ctx.dp(17)).apply { rightMargin = ctx.dp(7) },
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
        bgColor: Int = colors.surfaceSecondary,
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
        val ctx = sw.context
        if (Build.VERSION.SDK_INT >= 21) {
            sw.splitTrack = false
        }
        sw.thumbTextPadding = 0
        sw.switchMinWidth = ctx.dp(48)
        val track = android.graphics.drawable.StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_checked),
                roundedRect(colors.primary, ctx.dpF(14f)).apply {
                    setSize(ctx.dp(48), ctx.dp(28))
                },
            )
            addState(
                intArrayOf(),
                roundedRect(
                    if (colors.isDark) colors.divider else android.graphics.Color.parseColor("#CBD4E1"),
                    ctx.dpF(14f),
                ).apply {
                    setSize(ctx.dp(48), ctx.dp(28))
                },
            )
        }
        val thumb = ctx.getDrawable(com.clipbridge.app.R.drawable.cb_switch_thumb)
        sw.trackDrawable = track
        if (thumb != null) sw.thumbDrawable = thumb
        if (Build.VERSION.SDK_INT >= 23) {
            sw.trackTintList = null
            sw.thumbTintList = null
        }
        sw.setTextColor(colors.textPrimary)
    }

    fun iconBadge(
        ctx: Context,
        iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        sizeDp: Int = 34,
        iconDp: Int = 18,
    ): LinearLayout = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = roundedRect(bgColor, ctx.dpF(10f))
        addView(
            ImageView(ctx).apply {
                setImageResource(iconRes)
                setColorFilter(tintColor)
            },
            LinearLayout.LayoutParams(ctx.dp(iconDp), ctx.dp(iconDp)),
        )
    }

    fun emptyState(
        ctx: Context,
        title: String,
        subtitle: String,
        colors: AppColors,
        m: LayoutMetrics,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(ctx.dp(16), ctx.dp(24), ctx.dp(16), ctx.dp(24))
        addView(TextView(ctx).apply {
            text = title
            textSize = 15.5f
            typeface = MEDIUM
            gravity = Gravity.CENTER
            setTextColor(colors.textPrimary)
        })
        addView(TextView(ctx).apply {
            text = subtitle
            textSize = m.captionSp + 0.5f
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            setPadding(0, ctx.dp(4), 0, if (actionLabel != null) ctx.dp(14) else 0)
        })
        if (actionLabel != null && onAction != null) {
            addView(
                secondaryButton(ctx, actionLabel, colors, m, heightDp = 40, onClick = onAction),
                LinearLayout.LayoutParams(-2, ctx.dp(40)),
            )
        }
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
            minimumHeight = ctx.dp(52)
            setPadding(0, ctx.dp(10), 0, ctx.dp(10))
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
                setPadding(0, ctx.dp(2), 0, 0)
            })
        }
        val sw = Switch(ctx).apply {
            isChecked = checked
            showText = false
            contentDescription = title
            styleSwitch(this, colors)
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = ctx.dp(12) })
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
            minimumHeight = ctx.dp(52)
            setPadding(0, ctx.dp(10), 0, ctx.dp(10))
            isClickable = true
            isFocusable = true
            contentDescription = "$title. $subtitle"
            attachSoftPress()
            setOnClickListener { onClick() }
        }
        val badge = iconBadge(ctx, iconRes, iconTint, iconBg, sizeDp = 34, iconDp = 17)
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
            setPadding(0, ctx.dp(1), 0, 0)
        }
        col.addView(sub)
        val chevron = TextView(ctx).apply {
            text = "›"
            textSize = 20f
            setTextColor(colors.textTertiary)
        }
        row.addView(badge, LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(34)))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(chevron)
        return SettingsActionRow(row, sub)
    }

    fun compactIconCircle(
        ctx: Context,
        iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        sizeDp: Int = 36,
        contentDesc: String? = null,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = roundedRect(bgColor, ctx.dpF(10f))
        isClickable = true
        isFocusable = true
        if (contentDesc != null) contentDescription = contentDesc
        addView(
            ImageView(ctx).apply {
                setImageResource(iconRes)
                setColorFilter(tintColor)
            },
            LinearLayout.LayoutParams(ctx.dp(18), ctx.dp(18)),
        )
        attachSoftPress()
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(sizeDp))
    }
}
