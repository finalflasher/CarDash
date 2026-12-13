package com.car.dash

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import java.util.Calendar
import kotlin.math.roundToInt

enum class ThemeMode(val id: Int, val label: String) {
    AUTO(0, "Auto"),
    DARK(1, "Dark"),
    LIGHT(2, "Light");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class VisualStyle(val id: Int, val label: String) {
    MATERIAL_YOU(0, "Material You"),
    LIQUID_GLASS(1, "Liquid Glass");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: MATERIAL_YOU
    }
}

enum class MapProvider(val id: Int, val label: String) {
    OSM_STANDARD(0, "OSM Standard"),
    CARTO_VOYAGER(1, "Carto Clean"),
    ESRI_STREET(2, "ESRI Street"),
    OPEN_TOPO(3, "OpenTopoMap");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: OSM_STANDARD
    }
}

data class Palette(
    val isDark: Boolean,
    val isGlass: Boolean,
    val bgRoot: Int,
    val surface: Int,
    val surfaceContainer: Int,
    val primary: Int,
    val onPrimary: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val outline: Int
)

object AppConfig {
    const val APP_VERSION = "1.3.0"
    const val GITHUB_REPO = "finalflasher/CarDash"
    const val DEFAULT_KINO_ALBUM =
        "https://photos.google.com/share/AF1QipMwBUd4z3t7gWplifhWrxanx1QCvXqELRn0Yfil_y43bRnAqIBTKtf3Ia2EOEnS6A?key=dEZxT3ZsWmRkYTZzc0hFZGM2TnU2UzVCcjBjMHZn"

    private const val PREF_NAME = "cardash_prefs"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getUiScale(ctx: Context): Float = prefs(ctx).getFloat("ui_scale", 1.0f).coerceIn(0.75f, 1.40f)
    fun setUiScale(ctx: Context, v: Float) = prefs(ctx).edit().putFloat("ui_scale", v.coerceIn(0.75f, 1.40f)).apply()

    fun getFontScale(ctx: Context): Float = prefs(ctx).getFloat("font_scale", 1.0f).coerceIn(0.80f, 1.50f)
    fun setFontScale(ctx: Context, v: Float) = prefs(ctx).edit().putFloat("font_scale", v.coerceIn(0.80f, 1.50f)).apply()

    fun getFontWeightLevel(ctx: Context): Int = prefs(ctx).getInt("font_weight", 1).coerceIn(0, 2)
    fun setFontWeightLevel(ctx: Context, level: Int) = prefs(ctx).edit().putInt("font_weight", level.coerceIn(0, 2)).apply()

    fun getDividerWidthDp(ctx: Context): Int = prefs(ctx).getInt("divider_dp", 18).coerceIn(8, 40)
    fun setDividerWidthDp(ctx: Context, dpVal: Int) = prefs(ctx).edit().putInt("divider_dp", dpVal.coerceIn(8, 40)).apply()

    // Auto-hide Left Dock: OFF by default as requested
    fun isDockAutoHide(ctx: Context): Boolean = prefs(ctx).getBoolean("dock_auto_hide", false)
    fun setDockAutoHide(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("dock_auto_hide", enabled).apply()

    // Smooth Animations toggle: ON by default
    fun isSmoothAnimations(ctx: Context): Boolean = prefs(ctx).getBoolean("smooth_anim", true)
    fun setSmoothAnimations(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("smooth_anim", enabled).apply()

    // Visual Style: Material You / Liquid Glass
    fun getVisualStyle(ctx: Context): VisualStyle = VisualStyle.fromId(prefs(ctx).getInt("visual_style", 0))
    fun setVisualStyle(ctx: Context, style: VisualStyle) = prefs(ctx).edit().putInt("visual_style", style.id).apply()

    // Map Provider Engine
    fun getMapProvider(ctx: Context): MapProvider = MapProvider.fromId(prefs(ctx).getInt("map_provider", 0))
    fun setMapProvider(ctx: Context, provider: MapProvider) = prefs(ctx).edit().putInt("map_provider", provider.id).apply()

    // Hotspot Phone GPS Bridge
    fun isHotspotGpsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("hotspot_gps", false)
    fun setHotspotGpsEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("hotspot_gps", enabled).apply()

    fun getHotspotGpsEndpoint(ctx: Context): String =
        prefs(ctx).getString("hotspot_gps_host", "192.168.43.1:11123").orEmpty().ifBlank { "192.168.43.1:11123" }

    fun setHotspotGpsEndpoint(ctx: Context, ep: String) =
        prefs(ctx).edit().putString("hotspot_gps_host", ep.trim().ifBlank { "192.168.43.1:11123" }).apply()

    // Google Account Cookies for YouTube / YT Music
    fun getGoogleCookies(ctx: Context): String = prefs(ctx).getString("google_cookies", "").orEmpty()
    fun setGoogleCookies(ctx: Context, cookies: String) = prefs(ctx).edit().putString("google_cookies", cookies).apply()

    fun getTypeface(ctx: Context, extraBold: Boolean = false): Typeface {
        val weight = when (getFontWeightLevel(ctx)) {
            0 -> if (extraBold) 500 else 400
            1 -> if (extraBold) 700 else 500
            else -> if (extraBold) 800 else 700
        }
        return Typeface.create(Typeface.DEFAULT, weight, false)
    }

    fun getThemeMode(ctx: Context): ThemeMode = ThemeMode.fromId(prefs(ctx).getInt("theme_mode", 0))
    fun setThemeMode(ctx: Context, mode: ThemeMode) = prefs(ctx).edit().putInt("theme_mode", mode.id).apply()

    fun isNightNow(ctx: Context): Boolean {
        return when (getThemeMode(ctx)) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> {
                val cal = Calendar.getInstance()
                val minutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                minutes >= 1110 || minutes < 360
            }
        }
    }

    fun getPalette(ctx: Context): Palette {
        val dark = isNightNow(ctx)
        val glass = getVisualStyle(ctx) == VisualStyle.LIQUID_GLASS
        return when {
            glass && dark -> Palette(
                isDark = true,
                isGlass = true,
                bgRoot = Color.parseColor("#080D18"),
                surface = Color.parseColor("#661A263C"),
                surfaceContainer = Color.parseColor("#55283854"),
                primary = Color.parseColor("#8AB4F8"),
                onPrimary = Color.parseColor("#062E6F"),
                textPrimary = Color.parseColor("#F1F5F9"),
                textSecondary = Color.parseColor("#B4C2D6"),
                outline = Color.parseColor("#55FFFFFF")
            )
            glass && !dark -> Palette(
                isDark = false,
                isGlass = true,
                bgRoot = Color.parseColor("#DCE6F5"),
                surface = Color.parseColor("#B8FFFFFF"),
                surfaceContainer = Color.parseColor("#99E4ECF8"),
                primary = Color.parseColor("#1A73E8"),
                onPrimary = Color.parseColor("#FFFFFF"),
                textPrimary = Color.parseColor("#0F172A"),
                textSecondary = Color.parseColor("#475569"),
                outline = Color.parseColor("#99FFFFFF")
            )
            dark -> Palette(
                isDark = true,
                isGlass = false,
                bgRoot = Color.parseColor("#0F131A"),
                surface = Color.parseColor("#181D26"),
                surfaceContainer = Color.parseColor("#242B38"),
                primary = Color.parseColor("#A8C7FA"),
                onPrimary = Color.parseColor("#062E6F"),
                textPrimary = Color.parseColor("#E3E8F1"),
                textSecondary = Color.parseColor("#9AA5B8"),
                outline = Color.parseColor("#3B4558")
            )
            else -> Palette(
                isDark = false,
                isGlass = false,
                bgRoot = Color.parseColor("#EDF2FA"),
                surface = Color.parseColor("#FFFFFF"),
                surfaceContainer = Color.parseColor("#E1E8F5"),
                primary = Color.parseColor("#1A73E8"),
                onPrimary = Color.parseColor("#FFFFFF"),
                textPrimary = Color.parseColor("#111827"),
                textSecondary = Color.parseColor("#526075"),
                outline = Color.parseColor("#CBD5E1")
            )
        }
    }

    fun roundedBg(ctx: Context, color: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = dp(ctx, radiusDp, applyUiScale = false).toFloat()
            if (strokeColor != 0) setStroke(dp(ctx, 1, false), strokeColor)
        }
    }

    fun surfaceBg(ctx: Context, p: Palette, radiusDp: Int = 22): GradientDrawable {
        return if (p.isGlass) {
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(p.surface, p.surfaceContainer)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, radiusDp, applyUiScale = false).toFloat()
                setStroke(dp(ctx, 1, false), p.outline)
            }
        } else {
            roundedBg(ctx, p.surface, radiusDp)
        }
    }

    fun getSplitWeight(ctx: Context): Float = prefs(ctx).getFloat("split_weight", 55f).coerceIn(25f, 75f)
    fun setSplitWeight(ctx: Context, w: Float) = prefs(ctx).edit().putFloat("split_weight", w.coerceIn(25f, 75f)).apply()

    fun isSwapped(ctx: Context): Boolean = prefs(ctx).getBoolean("is_swapped", false)
    fun setSwapped(ctx: Context, swapped: Boolean) = prefs(ctx).edit().putBoolean("is_swapped", swapped).apply()

    fun getKinoAlbumUrl(ctx: Context): String =
        prefs(ctx).getString("kino_album_url", DEFAULT_KINO_ALBUM).orEmpty().ifBlank { DEFAULT_KINO_ALBUM }

    fun setKinoAlbumUrl(ctx: Context, url: String) =
        prefs(ctx).edit().putString("kino_album_url", url.trim().ifBlank { DEFAULT_KINO_ALBUM }).apply()

    fun getSavedPlace(ctx: Context, key: String, fallback: String): String =
        prefs(ctx).getString("place_$key", fallback).orEmpty().ifBlank { fallback }

    fun getResumePosition(ctx: Context, url: String): Long =
        prefs(ctx).getLong("resume_${url.hashCode()}", 0L)

    fun saveResumePosition(ctx: Context, url: String, posMs: Long) {
        if (posMs > 5000L) {
            prefs(ctx).edit().putLong("resume_${url.hashCode()}", posMs).apply()
        }
    }

    fun dp(ctx: Context, dpVal: Int, applyUiScale: Boolean = true): Int {
        val density = ctx.resources.displayMetrics.density
        val scale = if (applyUiScale) getUiScale(ctx) else 1f
        return (dpVal * density * scale).roundToInt()
    }

    fun sp(ctx: Context, baseSp: Float): Float = baseSp * getFontScale(ctx)
}
