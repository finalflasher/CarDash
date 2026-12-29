package com.car.dash

import android.content.Context
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Shared UI sizing & style tokens so Map, Media, Kino, and Chrome stay
 * pixel-consistent across 1280×720 head-units and short landscape phones.
 */
object VektorTokens {
    const val BAR_HEIGHT_DP = 32
    const val SEARCH_ICON_DP = 24
    const val SEARCH_ICON_PAD_DP = 5
    const val SEARCH_ICON_GAP_DP = 3
    const val SEARCH_BAR_PAD_START_DP = 12
    const val SEARCH_BAR_PAD_END_DP = 4
    const val PILL_RADIUS = 999
    const val CARD_RADIUS = 14
    const val PANEL_RADIUS = 16

    fun barHeightPx(ctx: Context): Int = AppConfig.dp(ctx, BAR_HEIGHT_DP, true)

    fun applySearchBarChrome(bar: LinearLayout, ctx: Context, p: Palette) {
        bar.background = AppConfig.floatingSurfaceBg(ctx, p, PILL_RADIUS)
        bar.setPadding(
            AppConfig.dp(ctx, SEARCH_BAR_PAD_START_DP, true),
            0,
            AppConfig.dp(ctx, SEARCH_BAR_PAD_END_DP, true),
            0
        )
        (bar.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.height = barHeightPx(ctx)
            bar.layoutParams = lp
        }
    }

    fun styleSearchIconBtn(btn: ImageButton, ctx: Context, p: Palette) {
        val sz = AppConfig.dp(ctx, SEARCH_ICON_DP, true)
        val pad = AppConfig.dp(ctx, SEARCH_ICON_PAD_DP, true)
        btn.scaleType = ImageView.ScaleType.CENTER_INSIDE
        btn.background = AppConfig.floatingSurfaceBg(ctx, p, PILL_RADIUS)
        btn.setColorFilter(p.textPrimary)
        btn.setPadding(pad, pad, pad, pad)
        btn.minimumWidth = sz
        btn.minimumHeight = sz
        (btn.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.width = sz
            lp.height = sz
            btn.layoutParams = lp
        }
    }

    fun applyTabularDigits(tv: TextView) {
        tv.fontFeatureSettings = "tnum"
    }
}
