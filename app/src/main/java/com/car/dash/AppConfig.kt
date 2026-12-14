package com.car.dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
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
    LIQUID_GLASS(1, "Liquid Glass");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: MATERIAL_YOU
    }
}

enum class MapProvider(val id: Int, val label: String) {
    GOOGLE_TRAFFIC(2, "Google Road"),
    GOOGLE_SATELLITE(3, "Google Satellite"),
    OPEN_FREE_MAP(4, "OpenFreeMap 3D");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: GOOGLE_TRAFFIC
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

/**
 * Shared holder for the live downscaled + blurred backdrop bitmap behind Liquid Glass overlays.
 */
class GlassBackdropState {
    @Volatile var blurredBitmap: Bitmap? = null
    @Volatile var sourceWidth: Int = 1
    @Volatile var sourceHeight: Int = 1
    @Volatile var anchorScreenX: Int = 0
    @Volatile var anchorScreenY: Int = 0
}

/**
 * Real optical frosted Liquid Glass Drawable:
 * Crops & draws the live blurred backdrop directly behind the host view (works on API 28..34!),
 * then overlays the translucent frosted tint, specular rim border, and top glass sheen.
 */
class FrostedGlassDrawable(
    private val hostView: View,
    private val backdrop: GlassBackdropState,
    private val tintDrawable: Drawable,
    private val radiusPx: Float
) : Drawable() {

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clipPath = Path()
    private val dstRectF = RectF()
    private val srcRect = Rect()
    private val viewLoc = IntArray(2)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return

        val bmp = backdrop.blurredBitmap
        if (bmp != null && !bmp.isRecycled && backdrop.sourceWidth > 0 && backdrop.sourceHeight > 0) {
            hostView.getLocationInWindow(viewLoc)
            val relX = (viewLoc[0] - backdrop.anchorScreenX).toFloat()
            val relY = (viewLoc[1] - backdrop.anchorScreenY).toFloat()
            val sx = bmp.width.toFloat() / backdrop.sourceWidth.toFloat()
            val sy = bmp.height.toFloat() / backdrop.sourceHeight.toFloat()

            val left = (relX * sx).toInt().coerceIn(0, bmp.width - 1)
            val top = (relY * sy).toInt().coerceIn(0, bmp.height - 1)
            val right = ((relX + b.width()) * sx).roundToInt().coerceIn(left + 1, bmp.width)
            val bottom = ((relY + b.height()) * sy).roundToInt().coerceIn(top + 1, bmp.height)

            srcRect.set(left, top, right, bottom)
            dstRectF.set(b)

            val save = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(dstRectF, radiusPx, radiusPx, Path.Direction.CW)
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, srcRect, b, bmpPaint)
            canvas.restoreToCount(save)
        }

        tintDrawable.bounds = b
        tintDrawable.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        bmpPaint.alpha = alpha
        tintDrawable.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        tintDrawable.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

object AppConfig {
    const val APP_NAME = "Vektor"
    const val APP_VERSION = "3.5.0"
    const val CURRENT_CHANGELOG =
        "• Kino TV-Grade Posters & Episodes: Official Season posters, real Episode titles & stills, Wikipedia/Wikidata IMDb bridge, Story-Themed fallbacks & clean duration-only cards\n" +
        "• Per-Tab Scroll Memory: Music, YouTube & Kino restore your exact scroll spot & open Season when switching tabs\n" +
        "• 3-Layer India Speed Camera Detector: Ghaziabad + Delhi-NCR/Expressways pack + live OSM cameras + 1-tap Pin Cam with 500m HUD & voice alerts\n" +
        "• 1-Tap Nearby CNG Finder: Instantly locate & route to nearest CNG stations from the map\n" +
        "• Kino Up Next Capsule (Last 15s) & Long-Press Remove from Continue Watching\n" +
        "• Mini Resettable Trip Meter (km / avg speed / time) & optional Auto-Resume Last Media toggle"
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

    fun isMapZoomButtonsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("map_zoom_btns", false)
    fun setMapZoomButtonsEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_zoom_btns", enabled).apply()

    fun isAutoUnloadPreviousMap(ctx: Context): Boolean = prefs(ctx).getBoolean("auto_unload_map", true)
    fun setAutoUnloadPreviousMap(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("auto_unload_map", enabled).apply()

    fun getVisualStyle(ctx: Context): VisualStyle = VisualStyle.fromId(prefs(ctx).getInt("visual_style", 0))
    fun setVisualStyle(ctx: Context, style: VisualStyle) = prefs(ctx).edit().putInt("visual_style", style.id).apply()

    // Liquid Glass Blur Intensity (0..100, default 65%)
    fun getGlassBlurLevel(ctx: Context): Int = prefs(ctx).getInt("glass_blur_level", 65).coerceIn(0, 100)
    fun setGlassBlurLevel(ctx: Context, level: Int) = prefs(ctx).edit().putInt("glass_blur_level", level.coerceIn(0, 100)).apply()

    fun getMapProvider(ctx: Context): MapProvider = MapProvider.fromId(prefs(ctx).getInt("map_provider", MapProvider.GOOGLE_TRAFFIC.id))
    fun setMapProvider(ctx: Context, provider: MapProvider) = prefs(ctx).edit().putInt("map_provider", provider.id).apply()

    // 3D Vehicle Model + Paint Color + Tilt & Particle FX
    fun getCarAvatarStyle(ctx: Context): CarAvatarStyle =
        CarAvatarStyle.fromId(prefs(ctx).getInt("car_avatar_style", CarAvatarStyle.SUPER_CAR.id))

    fun setCarAvatarStyle(ctx: Context, style: CarAvatarStyle) =
        prefs(ctx).edit().putInt("car_avatar_style", style.id).apply()

    fun getCarPaintColor(ctx: Context): CarPaintColor =
        CarPaintColor.fromId(prefs(ctx).getInt("car_paint_color", CarPaintColor.STOCK_ORIGINAL.id))

    fun setCarPaintColor(ctx: Context, color: CarPaintColor) =
        prefs(ctx).edit().putInt("car_paint_color", color.id).apply()

    fun isNav3DTiltEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("nav_3d_tilt", true)
    fun setNav3DTiltEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("nav_3d_tilt", enabled).apply()

    fun isCarParticlesEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("car_particles_fx", true)
    fun setCarParticlesEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("car_particles_fx", enabled).apply()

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
        val glass = getVisualStyle(ctx) == VisualStyle.LIQUID_GLASS
        val blurFrac = getGlassBlurLevel(ctx) / 100f
        return when {
            glass && dark -> {
                // True frosted Liquid Glass: let blurred backdrop shine through while keeping crisp legibility
                val surfAlpha = (0x72 + (blurFrac * 0x46).roundToInt()).coerceIn(0x68, 0xCC)
                val contAlpha = (0x64 + (blurFrac * 0x44).roundToInt()).coerceIn(0x58, 0xC2)
                Palette(
                    isDark = true, isGlass = true,
                    bgRoot = Color.parseColor("#090E1A"),
                    surface = Color.argb(surfAlpha, 16, 26, 44),
                    surfaceContainer = Color.argb(contAlpha, 28, 42, 66),
                    primary = Color.parseColor("#8AB4F8"),
                    onPrimary = Color.parseColor("#062E6F"),
                    textPrimary = Color.parseColor("#F8FAFC"),
                    textSecondary = Color.parseColor("#CBD5E1"),
                    outline = Color.parseColor("#5CFFFFFF"),
                    highlight = Color.parseColor("#36FFFFFF")
                )
            }
            glass && !dark -> {
                val surfAlpha = (0x84 + (blurFrac * 0x48).roundToInt()).coerceIn(0x78, 0xDC)
                val contAlpha = (0x78 + (blurFrac * 0x44).roundToInt()).coerceIn(0x6E, 0xD2)
                Palette(
                    isDark = false, isGlass = true,
                    bgRoot = Color.parseColor("#D8E3F2"),
                    surface = Color.argb(surfAlpha, 244, 248, 255),
                    surfaceContainer = Color.argb(contAlpha, 226, 236, 252),
                    primary = Color.parseColor("#1A73E8"),
                    onPrimary = Color.parseColor("#FFFFFF"),
                    textPrimary = Color.parseColor("#0F172A"),
                    textSecondary = Color.parseColor("#334155"),
                    outline = Color.parseColor("#CCFFFFFF"),
                    highlight = Color.parseColor("#99FFFFFF")
                )
            }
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

    /**
     * Builds a real optical blurred Liquid Glass background when in Liquid Glass mode + blurLevel > 0,
     * falling back cleanly to standard surfaceBg in Material You or when blur == 0.
     */
    fun frostedOverlayBg(
        ctx: Context,
        hostView: View,
        backdrop: GlassBackdropState,
        p: Palette,
        radiusDp: Int = 22
    ): Drawable {
        val tint = surfaceBg(ctx, p, radiusDp)
        if (!p.isGlass || getGlassBlurLevel(ctx) <= 0) return tint
        val rPx = dp(ctx, radiusDp, applyUiScale = false).toFloat()
        return FrostedGlassDrawable(hostView, backdrop, tint, rPx)
    }

    /**
     * Applies native Android 12+ hardware window blur behind dialogs when Liquid Glass is active.
     */
    fun applyDialogGlassBlur(window: Window?, ctx: Context) {
        if (window == null) return
        val isGlass = getVisualStyle(ctx) == VisualStyle.LIQUID_GLASS
        val blurLevel = getGlassBlurLevel(ctx)
        if (Build.VERSION.SDK_INT >= 31) {
            val blurPx = if (isGlass && blurLevel > 0) (blurLevel * 0.78f).roundToInt().coerceIn(4, 78) else 0
            try {
                if (blurPx > 0) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    val attrs = window.attributes
                    attrs.blurBehindRadius = blurPx
                    window.attributes = attrs
                    window.setBackgroundBlurRadius(blurPx)
                    window.setDimAmount(0.16f)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    val attrs = window.attributes
                    attrs.blurBehindRadius = 0
                    window.attributes = attrs
                    window.setBackgroundBlurRadius(0)
                    window.setDimAmount(0.32f)
                }
            } catch (_: Exception) {
                window.setDimAmount(if (isGlass) 0.22f else 0.32f)
            }
        } else {
            window.setDimAmount(if (isGlass) 0.24f else 0.32f)
        }
    }

    /**
     * Ultra-fast 2-pass separable box blur in pure Kotlin (runs in < 1.2ms on 1/12th scale bitmaps).
     * Zero RenderScript deprecation, 100% API 28..34 compatible!
     */
    fun blurBitmapFast(src: Bitmap, radius: Int): Bitmap {
        val r = radius.coerceIn(1, 18)
        val w = src.width
        val h = src.height
        if (w <= 2 || h <= 2) return src

        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val div = r * 2 + 1

        repeat(2) {
            // Horizontal pass
            for (y in 0 until h) {
                val rowOff = y * w
                var sr = 0
                var sg = 0
                var sb = 0
                for (i in -r..r) {
                    val c = pix[rowOff + i.coerceIn(0, w - 1)]
                    sr += (c shr 16) and 0xFF
                    sg += (c shr 8) and 0xFF
                    sb += c and 0xFF
                }
                for (x in 0 until w) {
                    tmp[rowOff + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                    val cAdd = pix[rowOff + (x + r + 1).coerceAtMost(w - 1)]
                    val cSub = pix[rowOff + (x - r).coerceAtLeast(0)]
                    sr += ((cAdd shr 16) and 0xFF) - ((cSub shr 16) and 0xFF)
                    sg += ((cAdd shr 8) and 0xFF) - ((cSub shr 8) and 0xFF)
                    sb += (cAdd and 0xFF) - (cSub and 0xFF)
                }
            }
            // Vertical pass
            for (x in 0 until w) {
                var sr = 0
                var sg = 0
                var sb = 0
                for (i in -r..r) {
                    val c = tmp[i.coerceIn(0, h - 1) * w + x]
                    sr += (c shr 16) and 0xFF
                    sg += (c shr 8) and 0xFF
                    sb += c and 0xFF
                }
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                    val cAdd = tmp[(y + r + 1).coerceAtMost(h - 1) * w + x]
                    val cSub = tmp[(y - r).coerceAtLeast(0) * w + x]
                    sr += ((cAdd shr 16) and 0xFF) - ((cSub shr 16) and 0xFF)
                    sg += ((cAdd shr 8) and 0xFF) - ((cSub shr 8) and 0xFF)
                    sb += (cAdd and 0xFF) - (cSub and 0xFF)
                }
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pix, 0, w, 0, 0, w, h)
        return out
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
