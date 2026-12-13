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

data class Palette(
    val isDark: Boolean,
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
    const val APP_VERSION = "1.2.0"
    const val GITHUB_REPO = "finalflasher/CarDash"
    const val DEFAULT_KINO_ALBUM =
        "https://photos.google.com/share/AF1QipMwBUd4z3t7gWplifhWrxanx1QCvXqELRn0Yfil_y43bRnAqIBTKtf3Ia2EOEnS6A?key=dEZxT3ZsWmRkYTZzc0hFZGM2TnU2UzVCcjBjMHZn"

    private const val PREF_NAME = "cardash_prefs"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getUiScale(ctx: Context): Float = prefs(ctx).getFloat("ui_scale", 1.0f).coerceIn(0.75f, 1.40f)
    fun setUiScale(ctx: Context, v: Float) = prefs(ctx).edit().putFloat("ui_scale", v.coerceIn(0.75f, 1.40f)).apply()

    fun getFontScale(ctx: Context): Float = prefs(ctx).getFloat("font_scale", 1.0f).coerceIn(0.80f, 1.50f)
    fun setFontScale(ctx: Context, v: Float) = prefs(ctx).edit().putFloat("font_scale", v.coerceIn(0.80f, 1.50f)).apply()

    // 0 = Regular (400), 1 = Medium (500), 2 = Bold (700)
    fun getFontWeightLevel(ctx: Context): Int = prefs(ctx).getInt("font_weight", 1).coerceIn(0, 2)
    fun setFontWeightLevel(ctx: Context, level: Int) = prefs(ctx).edit().putInt("font_weight", level.coerceIn(0, 2)).apply()

    // Divider width in dp (8dp to 40dp)
    fun getDividerWidthDp(ctx: Context): Int = prefs(ctx).getInt("divider_dp", 18).coerceIn(8, 40)
    fun setDividerWidthDp(ctx: Context, dpVal: Int) = prefs(ctx).edit().putInt("divider_dp", dpVal.coerceIn(8, 40)).apply()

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
                minutes >= 1110 || minutes < 360 // 6:30 PM - 6:00 AM
            }
        }
    }

    // Material You (Material 3) Tonal Palette
    fun getPalette(ctx: Context): Palette {
        return if (isNightNow(ctx)) {
            Palette(
                isDark = true,
                bgRoot = Color.parseColor("#0F131A"),
                surface = Color.parseColor("#181D26"),
                surfaceContainer = Color.parseColor("#242B38"),
                primary = Color.parseColor("#A8C7FA"),
                onPrimary = Color.parseColor("#062E6F"),
                textPrimary = Color.parseColor("#E3E8F1"),
                textSecondary = Color.parseColor("#9AA5B8"),
                outline = Color.parseColor("#3B4558")
            )
        } else {
            Palette(
                isDark = false,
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
