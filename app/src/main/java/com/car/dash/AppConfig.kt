package com.car.dash

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import org.json.JSONArray
import org.json.JSONObject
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
    LIQUID_GLASS(1, "Frosted Liquid Glass");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: MATERIAL_YOU
    }
}

enum class MapProvider(val id: Int, val label: String) {
    OSM_STANDARD(0, "OSM Free"),
    OPEN_TOPO(1, "OpenTopo"),
    GOOGLE_TRAFFIC(2, "Google Maps + Live Traffic (Fast)"),
    GOOGLE_SATELLITE(3, "Google Satellite + Traffic"),
    OPEN_FREE_MAP(4, "OpenFreeMap 3D");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: GOOGLE_TRAFFIC
    }
}

enum class CarAvatarStyle(val id: Int, val label: String) {
    HATCHBACK(0, "Hatchback (3D)"),
    SPORTS_COUPE(1, "Sports Coupe (3D)"),
    SEDAN(2, "Sedan (3D)"),
    SUV(3, "SUV (3D)"),
    ARROW(4, "Classic Arrow");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: HATCHBACK
    }
}

data class RecentPlace(
    val name: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double
)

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
    val outline: Int,
    val highlight: Int
)

object AppConfig {
    const val APP_NAME = "Vektor"
    const val APP_VERSION = "2.0.0"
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

    fun getDividerWidthDp(ctx: Context): Int = prefs(ctx).getInt("divider_dp", 16).coerceIn(8, 40)
    fun setDividerWidthDp(ctx: Context, dpVal: Int) = prefs(ctx).edit().putInt("divider_dp", dpVal.coerceIn(8, 40)).apply()

    fun isDockAutoHide(ctx: Context): Boolean = prefs(ctx).getBoolean("dock_auto_hide", false)
    fun setDockAutoHide(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("dock_auto_hide", enabled).apply()

    fun isSmoothAnimations(ctx: Context): Boolean = prefs(ctx).getBoolean("smooth_anim", true)
    fun setSmoothAnimations(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("smooth_anim", enabled).apply()

    fun isMapZoomButtonsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("map_zoom_btns", false)
    fun setMapZoomButtonsEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_zoom_btns", enabled).apply()

    fun isAutoUnloadPreviousMap(ctx: Context): Boolean = prefs(ctx).getBoolean("auto_unload_map", true)
    fun setAutoUnloadPreviousMap(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("auto_unload_map", enabled).apply()

    fun getVisualStyle(ctx: Context): VisualStyle = VisualStyle.fromId(prefs(ctx).getInt("visual_style", 0))
    fun setVisualStyle(ctx: Context, style: VisualStyle) = prefs(ctx).edit().putInt("visual_style", style.id).apply()

    fun getMapProvider(ctx: Context): MapProvider = MapProvider.fromId(prefs(ctx).getInt("map_provider", MapProvider.GOOGLE_TRAFFIC.id))
    fun setMapProvider(ctx: Context, provider: MapProvider) = prefs(ctx).edit().putInt("map_provider", provider.id).apply()

    fun getCarAvatarStyle(ctx: Context): CarAvatarStyle =
        CarAvatarStyle.fromId(prefs(ctx).getInt("car_avatar_style", CarAvatarStyle.HATCHBACK.id))

    fun setCarAvatarStyle(ctx: Context, style: CarAvatarStyle) =
        prefs(ctx).edit().putInt("car_avatar_style", style.id).apply()

    fun isTrafficLayerEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("map_traffic_layer", true)
    fun setTrafficLayerEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_traffic_layer", enabled).apply()

    fun isVoiceNavEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("voice_nav_tts", true)
    fun setVoiceNavEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("voice_nav_tts", enabled).apply()

    /**
     * Road Speed Warning setting:
     * -1 = Auto (Live Road Speed Limit via OSM Overpass + MoRTH India fallback) [DEFAULT]
     *  0 = OFF
     * >0 = Manual fixed override (40..140 km/h)
     */
    fun getSpeedLimitKmh(ctx: Context): Int = prefs(ctx).getInt("speed_limit_mode_v2", -1)
    fun setSpeedLimitKmh(ctx: Context, limit: Int) = prefs(ctx).edit().putInt("speed_limit_mode_v2", limit.coerceIn(-1, 140)).apply()

    fun isHotspotGpsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("hotspot_gps", true)
    fun setHotspotGpsEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("hotspot_gps", enabled).apply()

    fun getHotspotGpsPort(ctx: Context): Int = prefs(ctx).getInt("hotspot_gps_port", 11123)
    fun setHotspotGpsPort(ctx: Context, port: Int) = prefs(ctx).edit().putInt("hotspot_gps_port", port).apply()

    // Native microG OAuth2 Session
    fun getMicroGOAuthToken(ctx: Context): String = prefs(ctx).getString("microg_oauth_token", "").orEmpty()
    fun setMicroGOAuthToken(ctx: Context, token: String) = prefs(ctx).edit().putString("microg_oauth_token", token).apply()

    fun getGoogleAccountName(ctx: Context): String = prefs(ctx).getString("google_account_name", "").orEmpty()
    fun setGoogleAccountName(ctx: Context, name: String) = prefs(ctx).edit().putString("google_account_name", name).apply()

    fun getGoogleAccountType(ctx: Context): String = prefs(ctx).getString("google_account_type", "com.google").orEmpty()
    fun setGoogleAccountType(ctx: Context, type: String) = prefs(ctx).edit().putString("google_account_type", type).apply()

    fun getGoogleCookies(ctx: Context): String = prefs(ctx).getString("google_cookies", "").orEmpty()
    fun setGoogleCookies(ctx: Context, cookies: String) = prefs(ctx).edit().putString("google_cookies", cookies).apply()

    fun getGoogleMapsCookies(ctx: Context): String = prefs(ctx).getString("google_maps_cookies", "").orEmpty()

    fun isGoogleLoggedIn(ctx: Context): Boolean {
        return getMicroGOAuthToken(ctx).isNotBlank() || getGoogleAccountName(ctx).isNotBlank()
    }

    fun clearGoogleSession(ctx: Context) {
        prefs(ctx).edit()
            .remove("microg_oauth_token")
            .remove("google_account_name")
            .remove("google_account_type")
            .remove("google_cookies")
            .remove("google_maps_cookies")
            .apply()
    }

    fun saveLastLocation(ctx: Context, lat: Double, lon: Double, source: String) {
        prefs(ctx).edit()
            .putString("last_lat", lat.toString())
            .putString("last_lon", lon.toString())
            .putString("last_loc_src", source)
            .apply()
    }

    fun getLastLocation(ctx: Context): Triple<Double, Double, String> {
        val lat = prefs(ctx).getString("last_lat", null)?.toDoubleOrNull() ?: 28.6096
        val lon = prefs(ctx).getString("last_lon", null)?.toDoubleOrNull() ?: 77.4290
        val src = prefs(ctx).getString("last_loc_src", "Default").orEmpty().ifBlank { "Default" }
        return Triple(lat, lon, src)
    }

    fun getSavedPlace(ctx: Context, key: String, fallback: String): String =
        prefs(ctx).getString("place_$key", fallback).orEmpty().ifBlank { fallback }

    fun setSavedPlace(ctx: Context, key: String, value: String) =
        prefs(ctx).edit().putString("place_$key", value.trim()).apply()

    fun getRecentPlaces(ctx: Context): List<RecentPlace> {
        val raw = prefs(ctx).getString("recent_places_json", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<RecentPlace>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(RecentPlace(o.optString("n"), o.optString("s"), o.optDouble("lat"), o.optDouble("lon")))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addRecentPlace(ctx: Context, place: RecentPlace) {
        val current = getRecentPlaces(ctx)
            .filterNot { it.name.equals(place.name, ignoreCase = true) }
            .toMutableList()
        current.add(0, place)
        val arr = JSONArray()
        current.take(5).forEach { p ->
            arr.put(JSONObject().apply {
                put("n", p.name)
                put("s", p.subtitle)
                put("lat", p.lat)
                put("lon", p.lon)
            })
        }
        prefs(ctx).edit().putString("recent_places_json", arr.toString()).apply()
    }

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
                isDark = true, isGlass = true,
                bgRoot = Color.parseColor("#090E1A"),
                surface = Color.parseColor("#D91A2438"),
                surfaceContainer = Color.parseColor("#CC24324B"),
                primary = Color.parseColor("#8AB4F8"),
                onPrimary = Color.parseColor("#062E6F"),
                textPrimary = Color.parseColor("#F4F7FB"),
                textSecondary = Color.parseColor("#B5C4DA"),
                outline = Color.parseColor("#44FFFFFF"),
                highlight = Color.parseColor("#2AFFFFFF")
            )
            glass && !dark -> Palette(
                isDark = false, isGlass = true,
                bgRoot = Color.parseColor("#D8E3F2"),
                surface = Color.parseColor("#E6F4F8FF"),
                surfaceContainer = Color.parseColor("#DCE6EFFC"),
                primary = Color.parseColor("#1A73E8"),
                onPrimary = Color.parseColor("#FFFFFF"),
                textPrimary = Color.parseColor("#0F172A"),
                textSecondary = Color.parseColor("#475569"),
                outline = Color.parseColor("#CCFFFFFF"),
                highlight = Color.parseColor("#88FFFFFF")
            )
            dark -> Palette(
                isDark = true, isGlass = false,
                bgRoot = Color.parseColor("#0F131A"),
                surface = Color.parseColor("#181D26"),
                surfaceContainer = Color.parseColor("#242B38"),
                primary = Color.parseColor("#A8C7FA"),
                onPrimary = Color.parseColor("#062E6F"),
                textPrimary = Color.parseColor("#E3E8F1"),
                textSecondary = Color.parseColor("#9AA5B8"),
                outline = Color.parseColor("#3B4558"),
                highlight = Color.TRANSPARENT
            )
            else -> Palette(
                isDark = false, isGlass = false,
                bgRoot = Color.parseColor("#EDF2FA"),
                surface = Color.parseColor("#FFFFFF"),
                surfaceContainer = Color.parseColor("#E1E8F5"),
                primary = Color.parseColor("#1A73E8"),
                onPrimary = Color.WHITE,
                textPrimary = Color.parseColor("#111827"),
                textSecondary = Color.parseColor("#526075"),
                outline = Color.parseColor("#CBD5E1"),
                highlight = Color.TRANSPARENT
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

    fun surfaceBg(ctx: Context, p: Palette, radiusDp: Int = 22): Drawable {
        val r = dp(ctx, radiusDp, applyUiScale = false).toFloat()
        if (!p.isGlass) return roundedBg(ctx, p.surface, radiusDp)
        val base = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p.surface, p.surfaceContainer, p.surface)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setStroke(dp(ctx, 1, false), p.outline)
        }
        val specular = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(p.highlight, Color.TRANSPARENT, Color.TRANSPARENT)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
        }
        return LayerDrawable(arrayOf(base, specular))
    }

    fun getSplitWeight(ctx: Context): Float = prefs(ctx).getFloat("split_weight", 55f).coerceIn(25f, 75f)
    fun setSplitWeight(ctx: Context, w: Float) = prefs(ctx).edit().putFloat("split_weight", w.coerceIn(25f, 75f)).apply()

    fun getKinoAlbumUrl(ctx: Context): String =
        prefs(ctx).getString("kino_album_url", DEFAULT_KINO_ALBUM).orEmpty().ifBlank { DEFAULT_KINO_ALBUM }

    fun setKinoAlbumUrl(ctx: Context, url: String) =
        prefs(ctx).edit().putString("kino_album_url", url.trim().ifBlank { DEFAULT_KINO_ALBUM }).apply()

    fun getResumePosition(ctx: Context, url: String): Long =
        prefs(ctx).getLong("resume_${url.hashCode()}", 0L)

    fun saveResumePosition(ctx: Context, url: String, posMs: Long) {
        if (posMs > 5000L) prefs(ctx).edit().putLong("resume_${url.hashCode()}", posMs).apply()
    }

    fun dp(ctx: Context, dpVal: Int, applyUiScale: Boolean = true): Int {
        val density = ctx.resources.displayMetrics.density
        val scale = if (applyUiScale) getUiScale(ctx) else 1f
        return (dpVal * density * scale).roundToInt()
    }

    fun sp(ctx: Context, baseSp: Float): Float = baseSp * getFontScale(ctx)
}
