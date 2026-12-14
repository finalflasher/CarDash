package com.car.dash

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Window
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

enum class ColorPalette(val id: Int, val label: String, val swatchHex: Int) {
    COBALT_BLUE(0, "Cobalt Blue", 0xFF3B82F6.toInt()),
    EMERALD_MINT(1, "Emerald Mint", 0xFF10B981.toInt()),
    SUNSET_AMBER(2, "Sunset Amber", 0xFFF59E0B.toInt()),
    CRIMSON_GT(3, "Crimson GT", 0xFFEF4444.toInt()),
    VIOLET_DUSK(4, "Violet Dusk", 0xFF8B5CF6.toInt()),
    OLED_MONO(5, "OLED Mono", 0xFFE2E8F0.toInt());

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: COBALT_BLUE
    }
}

enum class CarAvatarStyle(val id: Int, val label: String, val assetFile: String?) {
    SUPER_CAR(1, "Super Car", "super_car.vmesh"),
    GTR_R35(5, "Sports Coupe", "gtr_r35.vmesh"),
    HATCHBACK(0, "Hatchback", "hatchback.vmesh"),
    SEDAN(2, "Sedan", "sedan.vmesh"),
    G_WAGON(3, "SUV", "g_wagon.vmesh"),
    CYBERTRUCK(7, "Cybertruck", "cybertruck.vmesh"),
    STEALTH_VAN(13, "Van", "van.vmesh"),
    POLICE_INTERCEPTOR(10, "Police", "police_modern.vmesh"),
    ARROW(4, "3D Arrow", null);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: SUPER_CAR
    }
}

enum class CarPaintColor(val id: Int, val label: String, val hex: Int, val accentHex: Int, val isStock: Boolean = false) {
    STOCK_ORIGINAL(8, "Original Livery", 0xFF64748B.toInt(), 0xFF38BDF8.toInt(), isStock = true),
    CRIMSON_RED(0, "Crimson Red", 0xFFE53935.toInt(), 0xFFFF8A80.toInt()),
    ELECTRIC_CYAN(1, "Electric Cyan", 0xFF06B6D4.toInt(), 0xFF67E8F9.toInt()),
    COBALT_BLUE(2, "Cobalt Blue", 0xFF2563EB.toInt(), 0xFF60A5FA.toInt()),
    PEARL_WHITE(3, "Pearl White", 0xFFE2E8F0.toInt(), 0xFF38BDF8.toInt()),
    OBSIDIAN_MATTE(4, "Obsidian Matte", 0xFF334155.toInt(), 0xFF38BDF8.toInt()),
    SOLAR_YELLOW(5, "Solar Yellow", 0xFFFACC15.toInt(), 0xFFFEF08A.toInt()),
    EMERALD_GREEN(6, "Emerald Green", 0xFF10B981.toInt(), 0xFF6EE7B7.toInt()),
    SUNSET_ORANGE(7, "Sunset Orange", 0xFFF97316.toInt(), 0xFFFDBA74.toInt());

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: STOCK_ORIGINAL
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
    const val APP_NAME = "Vektor"
    const val APP_VERSION = "3.8.0"
    const val CURRENT_CHANGELOG =
        "• Music Tab Active Video Playback Fix: Active YouTube or Kino videos stay playing live inside the video window when switching to the Music tab (no frozen music thumbnail), and switch cleanly back to the Music player card the moment you pick or search a song\n" +
        "• Media Panel Dim-to-Black Theatre Mode (>50% Split Swipe): Dragging the split divider past half screen smoothly fades all surrounding media UI and video controls to pure black and vertically centers the video while the Map keeps running normally beside it"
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

    fun getSwipeAnimDurationMs(ctx: Context): Long =
        prefs(ctx).getInt("swipe_anim_ms", 440).coerceIn(180, 850).toLong()
    fun setSwipeAnimDurationMs(ctx: Context, ms: Int) =
        prefs(ctx).edit().putInt("swipe_anim_ms", ms.coerceIn(180, 850)).apply()

    fun isNavBannerAtBottom(ctx: Context): Boolean = prefs(ctx).getBoolean("nav_banner_bottom", false)
    fun setNavBannerAtBottom(ctx: Context, bottom: Boolean) = prefs(ctx).edit().putBoolean("nav_banner_bottom", bottom).apply()

    fun getColorPalette(ctx: Context): ColorPalette =
        ColorPalette.fromId(prefs(ctx).getInt("color_palette_v1", ColorPalette.COBALT_BLUE.id))

    fun setColorPalette(ctx: Context, palette: ColorPalette) =
        prefs(ctx).edit().putInt("color_palette_v1", palette.id).apply()

    // Performance Mode (Default ON = 2D flat top-down map with zero tilt; OFF = 3D chase camera + 3D buildings)
    fun isMapPerformanceMode(ctx: Context): Boolean = prefs(ctx).getBoolean("map_perf_mode_2d", true)
    fun setMapPerformanceMode(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_perf_mode_2d", enabled).apply()

    // 3D Vehicle Model + Paint Color
    fun getCarAvatarStyle(ctx: Context): CarAvatarStyle =
        CarAvatarStyle.fromId(prefs(ctx).getInt("car_avatar_style", CarAvatarStyle.SUPER_CAR.id))

    fun setCarAvatarStyle(ctx: Context, style: CarAvatarStyle) =
        prefs(ctx).edit().putInt("car_avatar_style", style.id).apply()

    fun getCarPaintColor(ctx: Context): CarPaintColor =
        CarPaintColor.fromId(prefs(ctx).getInt("car_paint_color", CarPaintColor.STOCK_ORIGINAL.id))

    fun setCarPaintColor(ctx: Context, color: CarPaintColor) =
        prefs(ctx).edit().putInt("car_paint_color", color.id).apply()

    fun isTrafficLayerEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("map_traffic_layer", true)
    fun setTrafficLayerEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_traffic_layer", enabled).apply()

    fun isVoiceNavEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("voice_nav_tts", true)
    fun setVoiceNavEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("voice_nav_tts", enabled).apply()

    // AI-Generated Music Blocker (Default ON — filters Suno, Udio, AI Covers & synthetic music slop)
    fun isBlockAiMusicEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("block_ai_music", true)
    fun setBlockAiMusicEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("block_ai_music", enabled).apply()

    fun getSpeedLimitKmh(ctx: Context): Int = prefs(ctx).getInt("speed_limit_mode_v2", -1)
    fun setSpeedLimitKmh(ctx: Context, limit: Int) = prefs(ctx).edit().putInt("speed_limit_mode_v2", limit.coerceIn(-1, 140)).apply()

    // Phone NMEA GPS Bridge (real satellite NMEA stream — strictly overrides headunit GPS when active)
    fun isHotspotGpsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("hotspot_nmea_bridge_v2", false)
    fun setHotspotGpsEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("hotspot_nmea_bridge_v2", enabled).apply()

    fun getHotspotGpsPort(ctx: Context): Int = prefs(ctx).getInt("hotspot_gps_port", 11123)
    fun setHotspotGpsPort(ctx: Context, port: Int) = prefs(ctx).edit().putInt("hotspot_gps_port", port).apply()

    // Google Account Session (1-time Cookie SAPISIDHASH for real YouTube & Music Playlists + Feed)
    fun getMicroGOAuthToken(ctx: Context): String = prefs(ctx).getString("microg_oauth_token", "").orEmpty()
    fun setMicroGOAuthToken(ctx: Context, token: String) = prefs(ctx).edit().putString("microg_oauth_token", token).apply()

    fun getGoogleAccountName(ctx: Context): String = prefs(ctx).getString("google_account_name", "").orEmpty()
    fun setGoogleAccountName(ctx: Context, name: String) = prefs(ctx).edit().putString("google_account_name", name).apply()

    fun getGoogleAccountType(ctx: Context): String = prefs(ctx).getString("google_account_type", "com.google").orEmpty()
    fun setGoogleAccountType(ctx: Context, type: String) = prefs(ctx).edit().putString("google_account_type", type).apply()

    fun getGoogleCookies(ctx: Context): String = prefs(ctx).getString("google_cookies", "").orEmpty()
    fun setGoogleCookies(ctx: Context, cookies: String) = prefs(ctx).edit().putString("google_cookies", cookies).apply()

    fun getGoogleMapsCookies(ctx: Context): String = prefs(ctx).getString("google_maps_cookies", "").orEmpty()

    fun getGoogleSapisid(ctx: Context): String {
        val raw = getGoogleCookies(ctx)
        if (raw.isBlank()) return ""
        val map = LinkedHashMap<String, String>()
        raw.split(";").forEach { part ->
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
        }
        return map["SAPISID"] ?: map["__Secure-3PAPISID"] ?: map["__Secure-1PAPISID"] ?: ""
    }

    fun hasYouTubeCookieAuth(ctx: Context): Boolean = getGoogleSapisid(ctx).isNotBlank()

    fun isGoogleAuthVerified(ctx: Context): Boolean =
        hasYouTubeCookieAuth(ctx) && prefs(ctx).getBoolean("google_auth_verified", false)

    fun setGoogleAuthVerified(ctx: Context, verified: Boolean) {
        prefs(ctx).edit().putBoolean("google_auth_verified", verified).apply()
    }

    fun isGoogleLoggedIn(ctx: Context): Boolean {
        return hasYouTubeCookieAuth(ctx) || getMicroGOAuthToken(ctx).isNotBlank() || getGoogleAccountName(ctx).isNotBlank()
    }

    fun clearGoogleSession(ctx: Context) {
        prefs(ctx).edit()
            .remove("microg_oauth_token")
            .remove("google_account_name")
            .remove("google_account_type")
            .remove("google_cookies")
            .remove("google_maps_cookies")
            .remove("google_auth_verified")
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
        val src = prefs(ctx).getString("last_loc_src", "GPS Waiting").orEmpty().ifBlank { "GPS Waiting" }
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

    // Kino Fast Disk Cache (instant 0ms library, title, and HD movie poster cache)
    fun getKinoCachedTitle(ctx: Context, baseUrl: String): String? {
        val v = prefs(ctx).getString("kino_title_${baseUrl.hashCode()}", null)
        return v?.takeIf { it.isNotBlank() }
    }

    fun saveKinoCachedTitle(ctx: Context, baseUrl: String, title: String) {
        if (title.isNotBlank()) {
            prefs(ctx).edit().putString("kino_title_${baseUrl.hashCode()}", title).apply()
        }
    }

    fun getKinoCachedPoster(ctx: Context, cleanKey: String): String? {
        val v = prefs(ctx).getString("kino_poster_${cleanKey.lowercase().hashCode()}", null)
        return v?.takeIf { it.isNotBlank() }
    }

    fun saveKinoCachedPoster(ctx: Context, cleanKey: String, posterUrl: String) {
        if (cleanKey.isNotBlank() && posterUrl.isNotBlank()) {
            prefs(ctx).edit().putString("kino_poster_${cleanKey.lowercase().hashCode()}", posterUrl).apply()
        }
    }

    fun getKinoCachedSize(ctx: Context, baseUrl: String): String {
        return prefs(ctx).getString("kino_size_${baseUrl.hashCode()}", "").orEmpty()
    }

    fun saveKinoCachedSize(ctx: Context, baseUrl: String, sizeLabel: String) {
        if (baseUrl.isNotBlank() && sizeLabel.isNotBlank()) {
            prefs(ctx).edit().putString("kino_size_${baseUrl.hashCode()}", sizeLabel).apply()
        }
    }

    fun getKinoCachedDurationMs(ctx: Context, baseUrl: String): Long {
        if (baseUrl.isBlank()) return 0L
        return prefs(ctx).getLong("kino_dur_${baseUrl.hashCode()}", 0L)
    }

    fun saveKinoCachedDurationMs(ctx: Context, baseUrl: String, durMs: Long) {
        if (baseUrl.isNotBlank() && durMs >= 30_000L) {
            prefs(ctx).edit().putLong("kino_dur_${baseUrl.hashCode()}", durMs).apply()
        }
    }

    fun getKinoCachedLibraryJson(ctx: Context, albumUrl: String): String {
        return prefs(ctx).getString("kino_lib_${albumUrl.hashCode()}", "").orEmpty()
    }

    fun saveKinoCachedLibraryJson(ctx: Context, albumUrl: String, json: String) {
        prefs(ctx).edit().putString("kino_lib_${albumUrl.hashCode()}", json).apply()
    }

    fun clearKinoCache(ctx: Context) {
        val p = prefs(ctx)
        val ed = p.edit()
        p.all.keys.filter {
            it.startsWith("kino_lib_") || it.startsWith("kino_title_") || it.startsWith("kino_poster_") || it.startsWith("kino_size_")
        }.forEach { ed.remove(it) }
        ed.apply()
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
        val cp = getColorPalette(ctx)
        return if (dark) {
            when (cp) {
                ColorPalette.EMERALD_MINT -> Palette(
                    isDark = true,
                    bgRoot = Color.parseColor("#08100D"),
                    surface = Color.parseColor("#111B17"),
                    surfaceContainer = Color.parseColor("#1A2822"),
                    primary = Color.parseColor("#34D399"),
                    onPrimary = Color.parseColor("#042F22"),
                    textPrimary = Color.parseColor("#ECFDF5"),
                    textSecondary = Color.parseColor("#8FAEA1"),
                    outline = Color.parseColor("#283E35")
                )
                ColorPalette.SUNSET_AMBER -> Palette(
                    isDark = true,
                    bgRoot = Color.parseColor("#110D0A"),
                    surface = Color.parseColor("#1B1510"),
                    surfaceContainer = Color.parseColor("#271F18"),
                    primary = Color.parseColor("#FBBF24"),
                    onPrimary = Color.parseColor("#3B2102"),
                    textPrimary = Color.parseColor("#FEF8EE"),
                    textSecondary = Color.parseColor("#B5A492"),
                    outline = Color.parseColor("#3D3126")
                )
                ColorPalette.CRIMSON_GT -> Palette(
                    isDark = true,
                    bgRoot = Color.parseColor("#110A0C"),
                    surface = Color.parseColor("#1B1215"),
                    surfaceContainer = Color.parseColor("#281A1F"),
                    primary = Color.parseColor("#F87171"),
                    onPrimary = Color.parseColor("#3D080A"),
                    textPrimary = Color.parseColor("#FBF0F2"),
                    textSecondary = Color.parseColor("#B598A0"),
                    outline = Color.parseColor("#3E2930")
                )
                ColorPalette.VIOLET_DUSK -> Palette(
                    isDark = true,
                    bgRoot = Color.parseColor("#0C0B14"),
                    surface = Color.parseColor("#161423"),
                    surfaceContainer = Color.parseColor("#211E33"),
                    primary = Color.parseColor("#A78BFA"),
                    onPrimary = Color.parseColor("#200F4C"),
                    textPrimary = Color.parseColor("#F3F1FC"),
                    textSecondary = Color.parseColor("#9E98BA"),
                    outline = Color.parseColor("#342F4D")
                )
                ColorPalette.OLED_MONO -> Palette(
                    isDark = true,
                    bgRoot = Color.parseColor("#000000"),
                    surface = Color.parseColor("#111214"),
                    surfaceContainer = Color.parseColor("#1C1E22"),
                    primary = Color.parseColor("#F8FAFC"),
                    onPrimary = Color.parseColor("#090B0E"),
                    textPrimary = Color.parseColor("#F8FAFC"),
                    textSecondary = Color.parseColor("#94A3B8"),
                    outline = Color.parseColor("#2B2F36")
                )
                else -> Palette(
                    isDark = true,
                    bgRoot = Color.parseColor("#0B0F17"),
                    surface = Color.parseColor("#131A26"),
                    surfaceContainer = Color.parseColor("#1E283A"),
                    primary = Color.parseColor("#60A5FA"),
                    onPrimary = Color.parseColor("#07224A"),
                    textPrimary = Color.parseColor("#F1F5F9"),
                    textSecondary = Color.parseColor("#94A3B8"),
                    outline = Color.parseColor("#2B384F")
                )
            }
        } else {
            when (cp) {
                ColorPalette.EMERALD_MINT -> Palette(
                    isDark = false,
                    bgRoot = Color.parseColor("#EEF6F2"),
                    surface = Color.parseColor("#FFFFFF"),
                    surfaceContainer = Color.parseColor("#E1EFE8"),
                    primary = Color.parseColor("#059669"),
                    onPrimary = Color.WHITE,
                    textPrimary = Color.parseColor("#0F1F18"),
                    textSecondary = Color.parseColor("#4B6358"),
                    outline = Color.parseColor("#C4DCD0")
                )
                ColorPalette.SUNSET_AMBER -> Palette(
                    isDark = false,
                    bgRoot = Color.parseColor("#F7F3EC"),
                    surface = Color.parseColor("#FFFFFF"),
                    surfaceContainer = Color.parseColor("#EFE6D8"),
                    primary = Color.parseColor("#D97706"),
                    onPrimary = Color.WHITE,
                    textPrimary = Color.parseColor("#1F1810"),
                    textSecondary = Color.parseColor("#665645"),
                    outline = Color.parseColor("#DFD1BD")
                )
                ColorPalette.CRIMSON_GT -> Palette(
                    isDark = false,
                    bgRoot = Color.parseColor("#F7EFF1"),
                    surface = Color.parseColor("#FFFFFF"),
                    surfaceContainer = Color.parseColor("#F0E1E5"),
                    primary = Color.parseColor("#DC2626"),
                    onPrimary = Color.WHITE,
                    textPrimary = Color.parseColor("#1F1014"),
                    textSecondary = Color.parseColor("#694E55"),
                    outline = Color.parseColor("#E0C8CE")
                )
                ColorPalette.VIOLET_DUSK -> Palette(
                    isDark = false,
                    bgRoot = Color.parseColor("#F2F0FA"),
                    surface = Color.parseColor("#FFFFFF"),
                    surfaceContainer = Color.parseColor("#E6E1F5"),
                    primary = Color.parseColor("#7C3AED"),
                    onPrimary = Color.WHITE,
                    textPrimary = Color.parseColor("#171326"),
                    textSecondary = Color.parseColor("#575070"),
                    outline = Color.parseColor("#D0C8E8")
                )
                ColorPalette.OLED_MONO -> Palette(
                    isDark = false,
                    bgRoot = Color.parseColor("#F3F4F6"),
                    surface = Color.parseColor("#FFFFFF"),
                    surfaceContainer = Color.parseColor("#E5E7EB"),
                    primary = Color.parseColor("#111827"),
                    onPrimary = Color.WHITE,
                    textPrimary = Color.parseColor("#0F172A"),
                    textSecondary = Color.parseColor("#4B5563"),
                    outline = Color.parseColor("#D1D5DB")
                )
                else -> Palette(
                    isDark = false,
                    bgRoot = Color.parseColor("#EFF3F9"),
                    surface = Color.parseColor("#FFFFFF"),
                    surfaceContainer = Color.parseColor("#E2E9F4"),
                    primary = Color.parseColor("#2563EB"),
                    onPrimary = Color.WHITE,
                    textPrimary = Color.parseColor("#0F172A"),
                    textSecondary = Color.parseColor("#526075"),
                    outline = Color.parseColor("#CBD5E1")
                )
            }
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

    fun surfaceBg(ctx: Context, p: Palette, radiusDp: Int = 20): Drawable =
        roundedBg(ctx, p.surface, radiusDp, p.outline)

    fun floatingSurfaceBg(ctx: Context, p: Palette, radiusDp: Int = 18): Drawable {
        val alpha = if (p.isDark) 0xEB else 0xF5
        val col = Color.argb(alpha, Color.red(p.surface), Color.green(p.surface), Color.blue(p.surface))
        return roundedBg(ctx, col, radiusDp, p.outline)
    }

    fun styleDialogWindow(window: Window?) {
        window?.setDimAmount(0.42f)
    }

    fun isPanelsSwapped(ctx: Context): Boolean = prefs(ctx).getBoolean("panels_swapped", false)
    fun setPanelsSwapped(ctx: Context, swapped: Boolean) = prefs(ctx).edit().putBoolean("panels_swapped", swapped).apply()

    fun getSplitWeight(ctx: Context): Float = prefs(ctx).getFloat("split_weight", 55f).coerceIn(25f, 75f)
    fun setSplitWeight(ctx: Context, w: Float) = prefs(ctx).edit().putFloat("split_weight", w.coerceIn(25f, 75f)).apply()

    fun getKinoAlbumUrl(ctx: Context): String =
        prefs(ctx).getString("kino_album_url", DEFAULT_KINO_ALBUM).orEmpty().ifBlank { DEFAULT_KINO_ALBUM }

    fun setKinoAlbumUrl(ctx: Context, url: String) =
        prefs(ctx).edit().putString("kino_album_url", url.trim().ifBlank { DEFAULT_KINO_ALBUM }).apply()

    fun getMediaHistory(ctx: Context, isMusic: Boolean): List<MediaEntry> {
        val key = if (isMusic) "history_music_json" else "history_yt_json"
        val raw = prefs(ctx).getString(key, "[]") ?: "[]"
        val out = mutableListOf<MediaEntry>()
        val st = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url")
                val title = o.optString("title")
                if (url.isNotBlank() && title.isNotBlank()) {
                    out.add(
                        MediaEntry(
                            title = title,
                            subtitle = o.optString("sub", if (isMusic) "Previously Played" else "Watched"),
                            url = url,
                            sourceType = st,
                            thumbUrl = o.optString("thumb", ""),
                            durationMs = o.optLong("durMs", 0L),
                            durationLabel = o.optString("durLbl", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun addMediaHistory(ctx: Context, entry: MediaEntry) {
        if (entry.sourceType == MediaSourceType.KINO || entry.url.isBlank()) return
        val isMusic = entry.sourceType == MediaSourceType.YT_MUSIC
        val key = if (isMusic) "history_music_json" else "history_yt_json"
        val current = getMediaHistory(ctx, isMusic).toMutableList()
        current.removeAll { it.url == entry.url }
        current.add(0, entry)
        val trimmed = current.take(12)
        val arr = JSONArray()
        for (e in trimmed) {
            arr.put(JSONObject().apply {
                put("title", e.title)
                put("sub", e.subtitle)
                put("url", e.url)
                put("thumb", e.thumbUrl)
                put("durMs", e.durationMs)
                put("durLbl", e.durationLabel)
            })
        }
        prefs(ctx).edit().putString(key, arr.toString()).apply()
    }

    fun getResumePosition(ctx: Context, url: String): Long =
        prefs(ctx).getLong("resume_${url.hashCode()}", 0L)

    fun getResumeDuration(ctx: Context, url: String): Long =
        prefs(ctx).getLong("resume_dur_${url.hashCode()}", 0L)

    fun saveResumePosition(ctx: Context, url: String, posMs: Long, durMs: Long = 0L) {
        if (posMs > 5000L) {
            val ed = prefs(ctx).edit().putLong("resume_${url.hashCode()}", posMs)
            if (durMs > 10_000L) ed.putLong("resume_dur_${url.hashCode()}", durMs)
            ed.apply()
        }
    }

    // Shared Multi-Version Kino Resume Progress (syncs exact timestamp across all formats/copies of a movie!)
    fun getSharedResumePosition(ctx: Context, groupKey: String, urls: List<String>): Long {
        val p = prefs(ctx)
        var best = if (groupKey.isNotBlank()) p.getLong("resume_grp_${groupKey.hashCode()}", 0L) else 0L
        for (u in urls) {
            if (u.isBlank()) continue
            val v = p.getLong("resume_${u.hashCode()}", 0L)
            if (v > best) best = v
        }
        return best
    }

    fun getSharedResumeDuration(ctx: Context, groupKey: String, urls: List<String>): Long {
        val p = prefs(ctx)
        var best = if (groupKey.isNotBlank()) p.getLong("resume_grp_dur_${groupKey.hashCode()}", 0L) else 0L
        for (u in urls) {
            if (u.isBlank()) continue
            val v = p.getLong("resume_dur_${u.hashCode()}", 0L)
            if (v > best) best = v
        }
        return best
    }

    fun saveSharedResumePosition(ctx: Context, groupKey: String, urls: List<String>, posMs: Long, durMs: Long = 0L) {
        if (posMs <= 5000L) return
        val ed = prefs(ctx).edit()
        if (groupKey.isNotBlank()) {
            ed.putLong("resume_grp_${groupKey.hashCode()}", posMs)
            if (durMs > 10_000L) ed.putLong("resume_grp_dur_${groupKey.hashCode()}", durMs)
        }
        for (u in urls) {
            if (u.isBlank()) continue
            ed.putLong("resume_${u.hashCode()}", posMs)
            if (durMs > 10_000L) ed.putLong("resume_dur_${u.hashCode()}", durMs)
        }
        ed.apply()
    }

    fun clearSharedResumePosition(ctx: Context, groupKey: String, urls: List<String>) {
        val ed = prefs(ctx).edit()
        if (groupKey.isNotBlank()) {
            ed.remove("resume_grp_${groupKey.hashCode()}")
            ed.remove("resume_grp_dur_${groupKey.hashCode()}")
        }
        for (u in urls) {
            if (u.isBlank()) continue
            ed.remove("resume_${u.hashCode()}")
            ed.remove("resume_dur_${u.hashCode()}")
        }
        ed.apply()
    }

    // Kino Series Metadata Disk Cache (TVMaze Season Posters + Official Episode Titles & Stills)
    fun getKinoSeriesMetaJson(ctx: Context, cleanShowTitle: String): String? {
        val norm = cleanShowTitle.lowercase().replace(Regex("[^a-z0-9]+"), "").trim()
        if (norm.isBlank()) return null
        return prefs(ctx).getString("kino_series_meta_$norm", null)
    }

    fun saveKinoSeriesMetaJson(ctx: Context, cleanShowTitle: String, json: String) {
        val norm = cleanShowTitle.lowercase().replace(Regex("[^a-z0-9]+"), "").trim()
        if (norm.isBlank()) return
        prefs(ctx).edit().putString("kino_series_meta_$norm", json).apply()
    }

    // Speed Camera Detector Settings & Storage
    fun isSpeedCamAlertsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("speed_cam_alerts", true)

    fun setSpeedCamAlertsEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("speed_cam_alerts", on).apply()

    fun isSpeedCamVoiceEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("speed_cam_voice", true)

    fun setSpeedCamVoiceEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("speed_cam_voice", on).apply()

    fun getCustomSpeedCamerasJson(ctx: Context): String =
        prefs(ctx).getString("custom_speed_cams_json", "[]") ?: "[]"

    fun saveCustomSpeedCamerasJson(ctx: Context, json: String) =
        prefs(ctx).edit().putString("custom_speed_cams_json", json).apply()

    fun getOsmSpeedCamerasJson(ctx: Context): String =
        prefs(ctx).getString("osm_speed_cams_json", "[]") ?: "[]"

    fun saveOsmSpeedCamerasJson(ctx: Context, json: String) =
        prefs(ctx).edit().putString("osm_speed_cams_json", json).apply()

    // Expanded Road Radar Settings (Speed Breakers, RLVD/Checkposts, Toll/Exits, Avg Speed Zones)
    fun isSpeedBreakerAlertsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("hazard_speed_breaker_alerts", true)

    fun setSpeedBreakerAlertsEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("hazard_speed_breaker_alerts", on).apply()

    fun isRlvdAlertsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("hazard_rlvd_alerts", true)

    fun setRlvdAlertsEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("hazard_rlvd_alerts", on).apply()

    fun isTollExitAlertsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("hazard_toll_exit_alerts", true)

    fun setTollExitAlertsEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("hazard_toll_exit_alerts", on).apply()

    fun isAvgSpeedZoneEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("avg_speed_zone_enabled", true)

    fun setAvgSpeedZoneEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("avg_speed_zone_enabled", on).apply()

    fun getCustomHazardsJson(ctx: Context): String =
        prefs(ctx).getString("custom_road_hazards_json", "[]") ?: "[]"

    fun saveCustomHazardsJson(ctx: Context, json: String) =
        prefs(ctx).edit().putString("custom_road_hazards_json", json).apply()

    fun getOsmHazardsJson(ctx: Context): String =
        prefs(ctx).getString("osm_road_hazards_json", "[]") ?: "[]"

    fun saveOsmHazardsJson(ctx: Context, json: String) =
        prefs(ctx).edit().putString("osm_road_hazards_json", json).apply()

    // Smart CNG Range Bar & Refill Tracker
    fun isCngRangeBarEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("cng_range_bar_enabled", true)

    fun setCngRangeBarEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("cng_range_bar_enabled", on).apply()

    fun getCngFullRangeKm(ctx: Context): Float =
        prefs(ctx).getFloat("cng_full_range_km", 180f).coerceIn(80f, 400f)

    fun setCngFullRangeKm(ctx: Context, km: Float) =
        prefs(ctx).edit().putFloat("cng_full_range_km", km.coerceIn(80f, 400f)).apply()

    fun getCngLowAlertKm(ctx: Context): Int =
        prefs(ctx).getInt("cng_low_alert_km", 35).coerceIn(10, 100)

    fun setCngLowAlertKm(ctx: Context, km: Int) =
        prefs(ctx).edit().putInt("cng_low_alert_km", km.coerceIn(10, 100)).apply()

    fun getCngTankDrivenMeters(ctx: Context): Float =
        prefs(ctx).getFloat("cng_tank_driven_m", 0f).coerceAtLeast(0f)

    fun setCngTankDrivenMeters(ctx: Context, meters: Float) =
        prefs(ctx).edit().putFloat("cng_tank_driven_m", meters.coerceAtLeast(0f)).apply()

    fun isCngLowAlertFired(ctx: Context): Boolean =
        prefs(ctx).getBoolean("cng_low_alert_fired", false)

    fun setCngLowAlertFired(ctx: Context, fired: Boolean) =
        prefs(ctx).edit().putBoolean("cng_low_alert_fired", fired).apply()

    fun getCngLastMileageKmPerKg(ctx: Context): Float =
        prefs(ctx).getFloat("cng_last_mileage", 0f)

    fun getCngAvgMileageKmPerKg(ctx: Context): Float =
        prefs(ctx).getFloat("cng_avg_mileage", 0f)

    fun getCngRefillCount(ctx: Context): Int =
        prefs(ctx).getInt("cng_refill_count", 0)

    fun recordCngRefill(ctx: Context, kgFilled: Float): Float {
        val drivenKm = getCngTankDrivenMeters(ctx) / 1000f
        var computed = 0f
        val ed = prefs(ctx).edit()
        if (kgFilled >= 0.5f && drivenKm >= 8f) {
            computed = (drivenKm / kgFilled).coerceIn(5f, 45f)
            val prevAvg = getCngAvgMileageKmPerKg(ctx)
            val prevCount = getCngRefillCount(ctx)
            val newCount = prevCount + 1
            val newAvg = if (prevCount <= 0 || prevAvg <= 0f) computed else ((prevAvg * prevCount) + computed) / newCount
            ed.putFloat("cng_last_mileage", computed)
            ed.putFloat("cng_avg_mileage", newAvg)
            ed.putInt("cng_refill_count", newCount)
        }
        ed.putFloat("cng_tank_driven_m", 0f)
        ed.putBoolean("cng_low_alert_fired", false)
        ed.apply()
        return computed
    }

    // Speed-Sensitive Volume (Auto GALA)
    fun isAutoGalaEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("auto_gala_enabled", true)

    fun setAutoGalaEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("auto_gala_enabled", on).apply()

    // 0 = Gentle (+2 max), 1 = Medium (+3 max), 2 = Strong (+4 max)
    fun getAutoGalaStrength(ctx: Context): Int =
        prefs(ctx).getInt("auto_gala_strength", 1).coerceIn(0, 2)

    fun setAutoGalaStrength(ctx: Context, strength: Int) =
        prefs(ctx).edit().putInt("auto_gala_strength", strength.coerceIn(0, 2)).apply()

    // OBD-II Bluetooth ELM327 Settings
    fun isObdEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("obd2_enabled", false)

    fun setObdEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("obd2_enabled", on).apply()

    fun getObdDeviceAddress(ctx: Context): String =
        prefs(ctx).getString("obd2_device_mac", "") ?: ""

    fun setObdDeviceAddress(ctx: Context, mac: String) =
        prefs(ctx).edit().putString("obd2_device_mac", mac).apply()

    fun getObdDeviceName(ctx: Context): String =
        prefs(ctx).getString("obd2_device_name", "") ?: ""

    fun setObdDeviceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString("obd2_device_name", name).apply()

    fun getObdOverheatTempC(ctx: Context): Int =
        prefs(ctx).getInt("obd2_overheat_c", 102).coerceIn(90, 120)

    fun setObdOverheatTempC(ctx: Context, tempC: Int) =
        prefs(ctx).edit().putInt("obd2_overheat_c", tempC.coerceIn(90, 120)).apply()

    // Mini Trip Meter Settings & Persisted Counters (for CNG Mileage & Drive Tracking)
    fun isTripMeterEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("trip_meter_enabled", true)

    fun setTripMeterEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("trip_meter_enabled", on).apply()

    fun getTripDistanceMeters(ctx: Context): Float =
        prefs(ctx).getFloat("trip_dist_m", 0f)

    fun getTripActiveMs(ctx: Context): Long =
        prefs(ctx).getLong("trip_active_ms", 0L)

    fun getTripMaxSpeedKmh(ctx: Context): Int =
        prefs(ctx).getInt("trip_max_kmh", 0)

    fun saveTripStats(ctx: Context, distMeters: Float, activeMs: Long, maxKmh: Int) {
        prefs(ctx).edit()
            .putFloat("trip_dist_m", distMeters.coerceAtLeast(0f))
            .putLong("trip_active_ms", activeMs.coerceAtLeast(0L))
            .putInt("trip_max_kmh", maxKmh.coerceAtLeast(0))
            .apply()
    }

    fun resetTripStats(ctx: Context) {
        prefs(ctx).edit()
            .putFloat("trip_dist_m", 0f)
            .putLong("trip_active_ms", 0L)
            .putInt("trip_max_kmh", 0)
            .apply()
    }

    // Auto-Resume Last Media on App Launch (Optional)
    fun isAutoResumeEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("auto_resume_last_media", false)

    fun setAutoResumeEnabled(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("auto_resume_last_media", on).apply()

    fun saveLastPlayedMedia(ctx: Context, entry: MediaEntry) {
        if (entry.url.isBlank() || entry.title.isBlank()) return
        val o = JSONObject().apply {
            put("title", entry.title)
            put("sub", entry.subtitle)
            put("url", entry.url)
            put("src", entry.sourceType.name)
            put("thumb", entry.thumbUrl)
            put("base", entry.baseMediaUrl)
            put("gk", entry.groupKey)
            put("durMs", entry.durationMs)
            put("durLbl", entry.durationLabel)
            put("s", entry.seasonNum)
            put("e", entry.episodeNum)
        }
        prefs(ctx).edit().putString("last_played_media_json", o.toString()).apply()
    }

    fun getLastPlayedMedia(ctx: Context): MediaEntry? {
        val raw = prefs(ctx).getString("last_played_media_json", null) ?: return null
        return try {
            val o = JSONObject(raw)
            val url = o.optString("url")
            val title = o.optString("title")
            if (url.isBlank() || title.isBlank()) return null
            val st = try { MediaSourceType.valueOf(o.optString("src", "YT_MUSIC")) } catch (_: Exception) { MediaSourceType.YT_MUSIC }
            MediaEntry(
                title = title,
                subtitle = o.optString("sub", ""),
                url = url,
                sourceType = st,
                thumbUrl = o.optString("thumb", ""),
                baseMediaUrl = o.optString("base", ""),
                groupKey = o.optString("gk", ""),
                durationMs = o.optLong("durMs", 0L),
                durationLabel = o.optString("durLbl", ""),
                seasonNum = o.optInt("s", 0),
                episodeNum = o.optInt("e", 0)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun dp(ctx: Context, dpVal: Int, applyUiScale: Boolean = true): Int {
        val density = ctx.resources.displayMetrics.density
        val scale = if (applyUiScale) getUiScale(ctx) else 1f
        return (dpVal * density * scale).roundToInt()
    }

    fun sp(ctx: Context, baseSp: Float): Float = baseSp * getFontScale(ctx)
}
