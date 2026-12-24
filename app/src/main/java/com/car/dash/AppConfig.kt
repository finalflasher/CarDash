package com.car.dash

import java.util.Locale

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.Window
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.roundToInt

enum class ThemeMode(val id: Int, val label: String) {
    AUTO(0, "Auto"),
    DARK(1, "Dark"),
    LIGHT(2, "Light"),
    GREY(3, "Grey");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class HeadlightBeamMode(val id: Int, val label: String) {
    AUTO(0, "Auto"),
    OFF(1, "Off"),
    LOW(2, "Low Beam"),
    HIGH(3, "High Beam");

    companion object {
        fun fromId(id: Int): HeadlightBeamMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class VoiceGuidanceMode(val id: Int, val label: String) {
    FULL(0, "Full Voice"),
    ALERTS_ONLY(1, "Alerts Only"),
    MUTED(2, "Muted");

    companion object {
        fun fromId(id: Int): VoiceGuidanceMode = entries.firstOrNull { it.id == id } ?: FULL
    }
}

enum class UiStyle(val id: Int, val label: String, val tagline: String) {
    VEKTOR_MINIMAL(0, "Vektor Minimal", "Clean frosted automotive UI"),
    MATERIAL_YOU(1, "Android Material", "Rounded pills & tonal surfaces"),
    WINDOWS_METRO(2, "Windows 8 Metro", "Sharp flat geometric tiles"),
    IOS_LIQUID_GLASS(3, "iOS Liquid Glass", "Translucent specular glass"),
    OEM_SPORT(4, "OEM Sport", "Tight chamfered GT cluster");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: VEKTOR_MINIMAL
    }
}

enum class ColorPalette(val id: Int, val label: String, val swatchHex: Int) {
    COBALT_BLUE(0, "Cobalt Blue", 0xFF3B82F6.toInt()),
    EMERALD_MINT(1, "Emerald Mint", 0xFF10B981.toInt()),
    SUNSET_AMBER(2, "Sunset Amber", 0xFFF59E0B.toInt()),
    CRIMSON_GT(3, "Crimson GT", 0xFFEF4444.toInt()),
    VIOLET_DUSK(4, "Violet Dusk", 0xFF8B5CF6.toInt()),
    OCEAN_CYAN(6, "Ocean Cyan", 0xFF06B6D4.toInt()),
    NEON_ROSE(7, "Neon Rose", 0xFFEC4899.toInt()),
    OLED_MONO(5, "OLED Mono", 0xFFE2E8F0.toInt());

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: COBALT_BLUE
    }
}

enum class CarAvatarStyle(val id: Int, val label: String, val assetFile: String?) {
    HYUNDAI_I20(15, "Hyundai Elite i20", "i20.glb"),
    ARROW(4, "3D Arrow", null);

    companion object {
        fun fromId(id: Int) = if (id == ARROW.id) ARROW else HYUNDAI_I20
    }
}

enum class CarPaintColor(val id: Int, val label: String, val hex: Int, val accentHex: Int, val isStock: Boolean = false) {
    STOCK_ORIGINAL(8, "Original Livery", 0xFF64748B.toInt(), 0xFF38BDF8.toInt(), isStock = true),
    CRIMSON_RED(0, "Crimson Red", 0xFFE53935.toInt(), 0xFFFF8A80.toInt()),
    ELECTRIC_CYAN(1, "Electric Cyan", 0xFF06B6D4.toInt(), 0xFF67E8F9.toInt()),
    COBALT_BLUE(2, "Cobalt Blue", 0xFF2563EB.toInt(), 0xFF60A5FA.toInt()),
    SLEEK_SILVER(9, "Sleek Silver", 0xFFCBD5E1.toInt(), 0xFF38BDF8.toInt()),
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
    const val APP_VERSION = "7.0.0"
    const val CURRENT_CHANGELOG =
        "• Google Maps Nearby Places & POIs Overlay: Colonies, sectors, local shops, hospitals & landmarks now render directly over the 3D map with zero API key\n" +
        "• Baked-In Liquid Frosted Glass + Low-Priority Album-Art Tint: Soft corner specular glow in Day, Grey & Night modes with subtle background-computed music album-art tinting (neutral grey when idle or watching video)\n" +
        "• Crisp Map Search Bar Fix: Fixed vertical text clipping and clean circular frosted Voice & Search buttons\n" +
        "• Apple Borderless Frosted Glass UI: Zero harsh wireframe borders, high-opacity matte frosted surfaces, zero transparency overlap, and Grey theme by default\n" +
        "• Unified Media Player Controls: Crisp SF-style vector icons for Dislike, Prev, Play/Pause, Next & Like, with Shuffle & Synced Lyrics in the header + auto-minimize on playlist tap\n" +
        "• Interactive Indian Holidays Calendar: Tap the top-left clock pill (now uniform height with Search) to browse months with marked Indian festivals & holidays\n" +
        "• Cleaner Navigation & Brighter Night i20: Yellow traffic delay banner OFF by default (toggle in Settings), simplified green nav card, zoomed-out default camera, and brighter silver i20 at night\n" +
        "• Zero-Stutter Audio During Panel Resize: Deferred heavy WebGL map resize until drag settle, throttled drag relayout, and stopped ExoPlayer track re-selection while playing music\n" +
        "• Hardened Audio Pipeline: Expanded Media3 audio buffer + back-buffer, network wake lock, and audio-becoming-noisy handling for glitch-free playback\n" +
        "• Full-App Speed Engine: In-memory caching for Typeface, Palette, UI scales, and 60s IPv4 DNS TTL cache for instant responsiveness\n" +
        "• 6–8x Lighter Thumbnails & Smooth Scrolling: 2-pass BitmapFactory inSampleSize downsampling, URL deduplication, and RecyclerView drawable reuse\n" +
        "• Lean GPS & Map Pipeline: Throttled GPS preference writes, eliminated per-tick GradientDrawable allocations, and skipped idle map IPC calls"
    const val GITHUB_REPO = "finalflasher/CarDash"
    const val DEFAULT_KINO_ALBUM =
        "https://photos.google.com/share/AF1QipMwBUd4z3t7gWplifhWrxanx1QCvXqELRn0Yfil_y43bRnAqIBTKtf3Ia2EOEnS6A?key=dEZxT3ZsWmRkYTZzc0hFZGM2TnU2UzVCcjBjMHZn"

    private const val PREF_NAME = "cardash_prefs"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    // Hot-path volatile memory caches (eliminates repeated SharedPreferences, JNI Typeface.create, Calendar & Color.parseColor overhead)
    @Volatile private var cachedUiScale: Float = -1f
    @Volatile private var cachedFontScale: Float = -1f
    @Volatile private var cachedIconScale: Float = -1f
    @Volatile private var cachedFontWeight: Int = -1
    @Volatile private var cachedThemeMode: ThemeMode? = null
    @Volatile private var cachedColorPalette: ColorPalette? = null
    @Volatile private var cachedUiStyle: UiStyle? = null
    @Volatile private var cachedNightAutoMs: Long = 0L
    @Volatile private var cachedNightAutoVal: Boolean = true
    const val DEFAULT_OLA_MAPS_API_KEY = "ZQl54_KVq6tJIn3nxBxStgfKmUysTPr"

    fun getOlaMapsApiKey(ctx: Context): String =
        prefs(ctx).getString("ola_maps_api_key", DEFAULT_OLA_MAPS_API_KEY).orEmpty().trim().ifBlank { DEFAULT_OLA_MAPS_API_KEY }

    fun setOlaMapsApiKey(ctx: Context, key: String) =
        prefs(ctx).edit().putString("ola_maps_api_key", key.trim()).apply()

    // AES-256-GCM Encrypted Google Maps Platform Vault (zero plaintext key in source)
    private const val GM_VAULT_IV = "SIJG5VfRRF2ix5Fo"
    private const val GM_VAULT_CT = "2/HNfe0hVgIWw9fGSnZPCrkuboXyABKteviChLJoOrdO5ZtbKUlNWcdG5ZeNuA2JmsHwI1uWkQ=="
    @Volatile private var cachedGoogleMapsKey: String? = null

    private fun decryptGoogleMapsVault(): String {
        cachedGoogleMapsKey?.let { return it }
        return try {
            val keyBytes = java.security.MessageDigest.getInstance("SHA-256")
                .digest("com.car.dash:vektor_gm_vault_2026_v1".toByteArray(Charsets.UTF_8))
            val ivBytes = android.util.Base64.decode(GM_VAULT_IV, android.util.Base64.DEFAULT)
            val ctBytes = android.util.Base64.decode(GM_VAULT_CT, android.util.Base64.DEFAULT)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                javax.crypto.spec.GCMParameterSpec(128, ivBytes)
            )
            val plain = String(cipher.doFinal(ctBytes), Charsets.UTF_8).trim()
            cachedGoogleMapsKey = plain
            plain
        } catch (_: Exception) {
            ""
        }
    }

    fun getGoogleMapsApiKey(ctx: Context): String {
        val custom = prefs(ctx).getString("google_maps_api_key_custom", "").orEmpty().trim()
        return if (custom.isNotBlank()) custom else decryptGoogleMapsVault()
    }

    fun setGoogleMapsApiKey(ctx: Context, key: String) {
        prefs(ctx).edit().putString("google_maps_api_key_custom", key.trim()).apply()
    }

    // Map Search & Routing Provider: "google" (default), "ola", "osm"
    fun getNavApiProvider(ctx: Context): String =
        prefs(ctx).getString("nav_api_provider", "google").orEmpty().ifBlank { "google" }

    fun setNavApiProvider(ctx: Context, provider: String) =
        prefs(ctx).edit().putString("nav_api_provider", provider).apply()

    // Ultra-Fast 100% Native 60 FPS Lite Map Mode (pauses heavy WebView)
    fun isLiteNavMapEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("lite_nav_map_mode", true)

    fun setLiteNavMapEnabled(ctx: Context, enabled: Boolean) =
        prefs(ctx).edit().putBoolean("lite_nav_map_mode", enabled).apply()

    // Lowest-priority music/video thumbnail accent tint for frosted glass (0 = neutral grey when idle)
    @Volatile var activeMusicTintColor: Int = 0
    @Volatile var activeMusicSecondaryAccent: Int = 0
    fun invalidatePaletteCache() {
        cachedPaletteKey = -1
        cachedPaletteVal = null
    }
    fun invalidateFrostedTree(view: android.view.View?) {
        if (view == null || view.visibility != android.view.View.VISIBLE) return
        if (view.background is FrostedGlassDrawable) view.invalidate()
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) invalidateFrostedTree(view.getChildAt(i))
        }
    }

    fun hudBackdropDrawable(ctx: Context, p: Palette): Drawable {
        val isDark = p.isDark
        val isGrey = isGreyNow(ctx)
        val tint = activeMusicTintColor
        val topBase = when {
            !isDark -> 0xFFEAF0F8.toInt()
            isGrey -> 0xFF181E2B.toInt()
            else -> 0xFF060B16.toInt()
        }
        val botBase = when {
            !isDark -> 0xFFF5F8FC.toInt()
            isGrey -> 0xFF222A3B.toInt()
            else -> 0xFF0C1528.toInt()
        }
        val topCol = if (tint != 0) blendColors(topBase, tint, if (isDark) 0.14f else 0.08f) else topBase
        val botCol = if (tint != 0) blendColors(botBase, tint, if (isDark) 0.10f else 0.06f) else botBase
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topCol, botCol))
    }

    fun stripHeavyElevations(view: android.view.View?) {
        if (view == null) return
        if (view.elevation > 0f) view.elevation = 0f
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) stripHeavyElevations(view.getChildAt(i))
        }
    }
    @Volatile private var cachedPaletteKey: Int = -1
    @Volatile private var cachedPaletteVal: Palette? = null
    private val typefaceCache = arrayOfNulls<Typeface>(6)

    fun getUiScale(ctx: Context): Float {
        val c = cachedUiScale
        if (c > 0f) return c
        return prefs(ctx).getFloat("ui_scale", 1.0f).coerceIn(0.75f, 1.55f).also { cachedUiScale = it }
    }
    fun setUiScale(ctx: Context, v: Float) {
        val cl = v.coerceIn(0.75f, 1.55f)
        cachedUiScale = cl
        prefs(ctx).edit().putFloat("ui_scale", cl).apply()
    }

    fun getFontScale(ctx: Context): Float {
        val c = cachedFontScale
        if (c > 0f) return c
        return prefs(ctx).getFloat("font_scale", 1.0f).coerceIn(0.75f, 1.60f).also { cachedFontScale = it }
    }
    fun setFontScale(ctx: Context, v: Float) {
        val cl = v.coerceIn(0.75f, 1.60f)
        cachedFontScale = cl
        prefs(ctx).edit().putFloat("font_scale", cl).apply()
    }

    fun getIconScale(ctx: Context): Float {
        val c = cachedIconScale
        if (c > 0f) return c
        return prefs(ctx).getFloat("icon_scale", 1.0f).coerceIn(0.75f, 1.55f).also { cachedIconScale = it }
    }

    fun setIconScale(ctx: Context, v: Float) {
        val cl = v.coerceIn(0.75f, 1.55f)
        cachedIconScale = cl
        prefs(ctx).edit().putFloat("icon_scale", cl).apply()
    }

    fun getFontWeightLevel(ctx: Context): Int {
        val c = cachedFontWeight
        if (c >= 0) return c
        return prefs(ctx).getInt("font_weight", 1).coerceIn(0, 2).also { cachedFontWeight = it }
    }
    fun setFontWeightLevel(ctx: Context, level: Int) {
        val cl = level.coerceIn(0, 2)
        cachedFontWeight = cl
        prefs(ctx).edit().putInt("font_weight", cl).apply()
    }

    fun getDividerWidthDp(ctx: Context): Int = prefs(ctx).getInt("divider_dp", 16).coerceIn(8, 40)
    fun setDividerWidthDp(ctx: Context, dpVal: Int) = prefs(ctx).edit().putInt("divider_dp", dpVal.coerceIn(8, 40)).apply()

    fun getDockWidthDp(ctx: Context): Int = prefs(ctx).getInt("dock_width_dp", 72).coerceIn(48, 96)
    fun setDockWidthDp(ctx: Context, dpVal: Int) = prefs(ctx).edit().putInt("dock_width_dp", dpVal.coerceIn(48, 96)).apply()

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

    fun getColorPalette(ctx: Context): ColorPalette {
        cachedColorPalette?.let { return it }
        return ColorPalette.fromId(prefs(ctx).getInt("color_palette_v1", ColorPalette.COBALT_BLUE.id)).also {
            cachedColorPalette = it
        }
    }

    fun setColorPalette(ctx: Context, palette: ColorPalette) {
        cachedColorPalette = palette
        cachedPaletteKey = -1
        prefs(ctx).edit().putInt("color_palette_v1", palette.id).apply()
    }

    fun getUiStyle(ctx: Context): UiStyle {
        cachedUiStyle?.let { return it }
        return UiStyle.fromId(prefs(ctx).getInt("ui_style_v1", UiStyle.VEKTOR_MINIMAL.id)).also {
            cachedUiStyle = it
        }
    }

    fun setUiStyle(ctx: Context, style: UiStyle) {
        cachedUiStyle = style
        cachedPaletteKey = -1
        prefs(ctx).edit().putInt("ui_style_v1", style.id).apply()
    }

    @Volatile private var cachedIconFamily: IconFamily? = null

    fun getIconFamily(ctx: Context): IconFamily {
        cachedIconFamily?.let { return it }
        return IconFamily.fromId(prefs(ctx).getInt("icon_family_v1", IconFamily.MINIMAL_LINE.id)).also {
            cachedIconFamily = it
        }
    }

    fun setIconFamily(ctx: Context, family: IconFamily) {
        cachedIconFamily = family
        prefs(ctx).edit().putInt("icon_family_v1", family.id).apply()
    }

    fun effectiveRadiusDp(ctx: Context, baseRadiusDp: Int): Int {
        if (baseRadiusDp <= 0) return 0
        return when (getUiStyle(ctx)) {
            UiStyle.WINDOWS_METRO -> 0
            UiStyle.OEM_SPORT -> (baseRadiusDp * 0.45f).roundToInt().coerceIn(3, 8)
            UiStyle.MATERIAL_YOU -> (baseRadiusDp * 1.38f).roundToInt().coerceAtMost(maxOf(baseRadiusDp, 28))
            UiStyle.IOS_LIQUID_GLASS -> (baseRadiusDp * 1.28f).roundToInt().coerceAtMost(maxOf(baseRadiusDp, 26))
            UiStyle.VEKTOR_MINIMAL -> baseRadiusDp
        }
    }

    fun blendColors(base: Int, tint: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        val inv = 1f - r
        val a = Color.alpha(base)
        val red = (Color.red(base) * inv + Color.red(tint) * r).roundToInt().coerceIn(0, 255)
        val grn = (Color.green(base) * inv + Color.green(tint) * r).roundToInt().coerceIn(0, 255)
        val blu = (Color.blue(base) * inv + Color.blue(tint) * r).roundToInt().coerceIn(0, 255)
        return Color.argb(a, red, grn, blu)
    }

    // Performance Mode (Default ON = 2D flat top-down map with zero tilt; OFF = 3D chase camera + 3D buildings)
    fun isMapPerformanceMode(ctx: Context): Boolean = prefs(ctx).getBoolean("map_perf_mode_2d", true)
    fun setMapPerformanceMode(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_perf_mode_2d", enabled).apply()

    // 3D Vehicle Model + Paint Color
    fun getCarAvatarStyle(ctx: Context): CarAvatarStyle =
        CarAvatarStyle.fromId(prefs(ctx).getInt("car_avatar_style", CarAvatarStyle.HYUNDAI_I20.id))

    fun setCarAvatarStyle(ctx: Context, style: CarAvatarStyle) =
        prefs(ctx).edit().putInt("car_avatar_style", style.id).apply()

    fun getCarPaintColor(ctx: Context): CarPaintColor =
        CarPaintColor.fromId(prefs(ctx).getInt("car_paint_color", CarPaintColor.STOCK_ORIGINAL.id))

    fun setCarPaintColor(ctx: Context, color: CarPaintColor) =
        prefs(ctx).edit().putInt("car_paint_color", color.id).apply()

    fun isTrafficLayerEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("map_traffic_layer", true)
    fun setTrafficLayerEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("map_traffic_layer", enabled).apply()

    // Live Traffic Refresh Interval (10s .. 120s, default 10s)
    fun getTrafficRefreshSec(ctx: Context): Int = prefs(ctx).getInt("traffic_refresh_sec", 10).coerceIn(10, 120)
    fun setTrafficRefreshSec(ctx: Context, sec: Int) = prefs(ctx).edit().putInt("traffic_refresh_sec", sec.coerceIn(10, 120)).apply()

    // Speed-Dynamic Chase Camera Auto Zoom-Out Intensity (0.0 .. 3.0 zoom levels, default 1.5) & Top Speed Range (50 .. 140 km/h, default 100)
    fun getSpeedZoomIntensity(ctx: Context): Float = prefs(ctx).getFloat("speed_zoom_intensity", 1.5f).coerceIn(0f, 3.0f)
    fun setSpeedZoomIntensity(ctx: Context, v: Float) = prefs(ctx).edit().putFloat("speed_zoom_intensity", v.coerceIn(0f, 3.0f)).apply()

    fun getSpeedZoomMaxKmh(ctx: Context): Int = prefs(ctx).getInt("speed_zoom_max_kmh", 100).coerceIn(50, 140)
    fun setSpeedZoomMaxKmh(ctx: Context, kmh: Int) = prefs(ctx).edit().putInt("speed_zoom_max_kmh", kmh.coerceIn(50, 140)).apply()

    // Apple CarPlay Minimal UI Toggles (default ON for uncluttered look)
    fun isCarPlaySimpleMap(ctx: Context): Boolean = prefs(ctx).getBoolean("carplay_simple_map", true)
    fun setCarPlaySimpleMap(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("carplay_simple_map", enabled).apply()
    fun isCarPlaySimpleMedia(ctx: Context): Boolean = prefs(ctx).getBoolean("carplay_simple_media", true)
    fun setCarPlaySimpleMedia(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("carplay_simple_media", enabled).apply()
    // Yellow traffic delay pill above green nav banner (default OFF for cleaner Apple Maps HUD)
    fun isTrafficDelayPillEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("traffic_delay_pill_enabled", false)
    fun setTrafficDelayPillEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("traffic_delay_pill_enabled", enabled).apply()
    // Song Like / Dislike memory (1 = liked, -1 = disliked, 0 = neutral)
    fun getTrackReaction(ctx: Context, key: String): Int = if (key.isBlank()) 0 else prefs(ctx).getInt("track_react_${key.hashCode()}", 0)
    fun setTrackReaction(ctx: Context, key: String, valInt: Int) { if (key.isNotBlank()) prefs(ctx).edit().putInt("track_react_${key.hashCode()}", valInt).apply() }

    // 3D Live Weather Overlay (active in 3D Normal Mode only; auto-off in 2D Performance Mode)
    fun isWeatherEffectsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("weather_3d_enabled", true)
    fun setWeatherEffectsEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean("weather_3d_enabled", enabled).apply()

    fun getWeatherIntensity(ctx: Context): Float = prefs(ctx).getFloat("weather_3d_intensity", 0.45f).coerceIn(0.15f, 0.85f)
    fun setWeatherIntensity(ctx: Context, v: Float) = prefs(ctx).edit().putFloat("weather_3d_intensity", v.coerceIn(0.15f, 0.85f)).apply()

    fun getWeatherPreviewMode(ctx: Context): WeatherEffectKind =
        WeatherEffectKind.fromId(prefs(ctx).getInt("weather_3d_preview", WeatherEffectKind.AUTO_LIVE.id))
    fun setWeatherPreviewMode(ctx: Context, kind: WeatherEffectKind) =
        prefs(ctx).edit().putInt("weather_3d_preview", kind.id).apply()

    fun getVoiceGuidanceMode(ctx: Context): VoiceGuidanceMode {
        val raw = prefs(ctx).getInt("voice_guidance_mode", -1)
        if (raw >= 0) return VoiceGuidanceMode.fromId(raw)
        return if (prefs(ctx).getBoolean("voice_nav_tts", true)) VoiceGuidanceMode.FULL else VoiceGuidanceMode.MUTED
    }

    fun setVoiceGuidanceMode(ctx: Context, mode: VoiceGuidanceMode) {
        prefs(ctx).edit()
            .putInt("voice_guidance_mode", mode.id)
            .putBoolean("voice_nav_tts", mode != VoiceGuidanceMode.MUTED)
            .apply()
    }

    fun isVoiceNavEnabled(ctx: Context): Boolean = getVoiceGuidanceMode(ctx) == VoiceGuidanceMode.FULL
    fun setVoiceNavEnabled(ctx: Context, enabled: Boolean) =
        setVoiceGuidanceMode(ctx, if (enabled) VoiceGuidanceMode.FULL else VoiceGuidanceMode.MUTED)

    fun saveParkedLocation(ctx: Context, lat: Double, lon: Double, label: String = "Parked Car") {
        prefs(ctx).edit()
            .putString("parked_lat", lat.toString())
            .putString("parked_lon", lon.toString())
            .putString("parked_label", label)
            .putLong("parked_ts", System.currentTimeMillis())
            .apply()
    }

    fun getParkedLocation(ctx: Context): Triple<Double, Double, Long>? {
        val lat = prefs(ctx).getString("parked_lat", null)?.toDoubleOrNull() ?: return null
        val lon = prefs(ctx).getString("parked_lon", null)?.toDoubleOrNull() ?: return null
        val ts = prefs(ctx).getLong("parked_ts", 0L)
        return Triple(lat, lon, ts)
    }

    fun isOfflineMixAutoEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("offline_mix_auto", true)
    fun setOfflineMixAutoEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("offline_mix_auto", on).apply()

    fun getOfflineMixSongCount(ctx: Context): Int = prefs(ctx).getInt("offline_mix_song_count", 25).coerceIn(10, 100)
    fun setOfflineMixSongCount(ctx: Context, count: Int) = prefs(ctx).edit().putInt("offline_mix_song_count", count.coerceIn(10, 100)).apply()

    fun getOfflineMixSelectedPlaylists(ctx: Context): Set<String> =
        prefs(ctx).getStringSet("offline_mix_playlists", setOf("__RECENT__", "__FOR_YOU__")) ?: setOf("__RECENT__", "__FOR_YOU__")
    fun setOfflineMixSelectedPlaylists(ctx: Context, ids: Set<String>) =
        prefs(ctx).edit().putStringSet("offline_mix_playlists", ids).apply()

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

    fun getLastBearing(ctx: Context): Float = prefs(ctx).getFloat("last_bearing_deg", 0f)
    fun saveLastBearing(ctx: Context, deg: Float) {
        if (deg.isFinite()) prefs(ctx).edit().putFloat("last_bearing_deg", ((deg % 360f) + 360f) % 360f).apply()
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
        val lvl = getFontWeightLevel(ctx)
        val slot = lvl * 2 + (if (extraBold) 1 else 0)
        typefaceCache[slot]?.let { return it }
        val weight = when (lvl) {
            0 -> if (extraBold) 500 else 400
            1 -> if (extraBold) 700 else 500
            else -> if (extraBold) 800 else 700
        }
        return Typeface.create(Typeface.DEFAULT, weight, false).also { typefaceCache[slot] = it }
    }

    fun getThemeMode(ctx: Context): ThemeMode {
        cachedThemeMode?.let { return it }
        return ThemeMode.fromId(prefs(ctx).getInt("theme_mode", ThemeMode.GREY.id)).also { cachedThemeMode = it }
    }
    fun setThemeMode(ctx: Context, mode: ThemeMode) {
        cachedThemeMode = mode
        cachedPaletteKey = -1
        cachedNightAutoMs = 0L
        prefs(ctx).edit().putInt("theme_mode", mode.id).apply()
    }


    // Live Topway ILL headlight signal (updated by HeadunitSensors)
    @Volatile var illHeadlightsActive: Boolean = false
        private set
    @Volatile var illExplicitOverride: Boolean = false
        private set

    fun setIllHeadlightsActive(active: Boolean, explicit: Boolean = false) {
        if (explicit) illExplicitOverride = true
        if (illHeadlightsActive != active || explicit) {
            illHeadlightsActive = active
            cachedPaletteKey = -1
            cachedNightAutoMs = 0L
        }
    }

    fun isHeadlightAutoNightEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("ill_auto_night", true)

    fun setHeadlightAutoNightEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("ill_auto_night", enabled).apply()
        cachedPaletteKey = -1
        cachedNightAutoMs = 0L
    }

    fun getHeadlightBeamMode(ctx: Context): HeadlightBeamMode =
        HeadlightBeamMode.fromId(prefs(ctx).getInt("headlight_beam_mode", 0))

    fun setHeadlightBeamMode(ctx: Context, mode: HeadlightBeamMode) {
        prefs(ctx).edit().putInt("headlight_beam_mode", mode.id).apply()
    }

    /** Returns 0 = OFF, 1 = LOW BEAM, 2 = HIGH BEAM */
    fun getEffectiveHeadlightBeam(ctx: Context): Int {
        return when (getHeadlightBeamMode(ctx)) {
            HeadlightBeamMode.OFF -> 0
            HeadlightBeamMode.LOW -> 1
            HeadlightBeamMode.HIGH -> 2
            HeadlightBeamMode.AUTO -> if (illExplicitOverride) { if (illHeadlightsActive) 1 else 0 } else if (illHeadlightsActive || isNightNow(ctx)) 1 else 0
        }
    }

    private const val TAG_BASE_TEXT_SP = 0x7F0A4001

    /**
     * Universally scales every TextView / Button / EditText inside [root] in the exact same ratio
     * whenever the user adjusts Appearance -> Text Size, preserving each view's original base sp.
     */
    fun applyLiveTextScale(root: android.view.View?, ctx: Context) {
        if (root == null) return
        val scale = getFontScale(ctx)
        val density = ctx.resources.displayMetrics.scaledDensity.coerceAtLeast(0.5f)
        fun walk(v: android.view.View) {
            if (v is android.widget.TextView) {
                var baseSp = v.getTag(TAG_BASE_TEXT_SP) as? Float
                if (baseSp == null) {
                    val curSp = v.textSize / density
                    baseSp = (curSp / scale.coerceAtLeast(0.5f)).coerceIn(7f, 64f)
                    v.setTag(TAG_BASE_TEXT_SP, baseSp)
                }
                v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp * scale)
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i))
                }
            }
        }
        walk(root)
    }

    fun isGreyNow(ctx: Context): Boolean = getThemeMode(ctx) == ThemeMode.GREY

    /**
     * Exact ping-pong cycle: Day -> Grey -> Night -> Grey -> Day
     */
    fun cycleDayGreyNight(ctx: Context): ThemeMode {
        val cur = getThemeMode(ctx)
        val dir = prefs(ctx).getInt("grey_cycle_dir", 1) // 1 = towards Night, -1 = towards Day
        val (next, nextDir) = when (cur) {
            ThemeMode.LIGHT -> ThemeMode.GREY to 1
            ThemeMode.DARK -> ThemeMode.GREY to -1
            ThemeMode.GREY -> if (dir >= 0) ThemeMode.DARK to -1 else ThemeMode.LIGHT to 1
            ThemeMode.AUTO -> if (isNightNow(ctx)) ThemeMode.GREY to -1 else ThemeMode.GREY to 1
        }
        prefs(ctx).edit().putInt("grey_cycle_dir", nextDir).apply()
        setThemeMode(ctx, next)
        return next
    }

    fun isNightNow(ctx: Context): Boolean {
        return when (getThemeMode(ctx)) {
            ThemeMode.DARK -> true
            ThemeMode.GREY -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> {
                if (illHeadlightsActive && isHeadlightAutoNightEnabled(ctx)) return true
                val now = System.currentTimeMillis()
                if (now - cachedNightAutoMs < 30_000L) return cachedNightAutoVal
                val cal = Calendar.getInstance()
                val minutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                (minutes >= 1110 || minutes < 360).also {
                    cachedNightAutoVal = it
                    cachedNightAutoMs = now
                }
            }
        }
    }

    fun getPalette(ctx: Context): Palette {
        val grey = isGreyNow(ctx)
        val dark = isNightNow(ctx)
        val cp = getColorPalette(ctx)
        val style = getUiStyle(ctx)
        val secAcc = activeMusicSecondaryAccent
        val key = ((if (grey) 2000 else if (dark) 1000 else 0) + style.id * 20 + cp.id) xor (secAcc shl 3)
        cachedPaletteVal?.let { if (cachedPaletteKey == key) return it }
        val built = if (grey) {
            val (primary, onPrimary) = when (cp) {
                ColorPalette.EMERALD_MINT -> 0xFF34D399.toInt() to 0xFF062519.toInt()
                ColorPalette.SUNSET_AMBER -> 0xFFFBBF24.toInt() to 0xFF261702.toInt()
                ColorPalette.CRIMSON_GT -> 0xFFF87171.toInt() to 0xFFFFFFFF.toInt()
                ColorPalette.VIOLET_DUSK -> 0xFFA78BFA.toInt() to 0xFFFFFFFF.toInt()
                ColorPalette.OCEAN_CYAN -> 0xFF22D3EE.toInt() to 0xFF06232B.toInt()
                ColorPalette.NEON_ROSE -> 0xFFF472B6.toInt() to 0xFFFFFFFF.toInt()
                ColorPalette.OLED_MONO -> 0xFFF1F5F9.toInt() to 0xFF0F172A.toInt()
                else -> 0xFF3B82F6.toInt() to 0xFFFFFFFF.toInt()
            }
            val bgRoot = when (style) {
                UiStyle.MATERIAL_YOU -> blendColors(0xFF222832.toInt(), primary, 0.08f)
                UiStyle.IOS_LIQUID_GLASS -> 0xFF202731.toInt()
                else -> 0xFF232933.toInt()
            }
            val surface = when (style) {
                UiStyle.MATERIAL_YOU -> blendColors(0xFF2D3542.toInt(), primary, 0.10f)
                UiStyle.IOS_LIQUID_GLASS -> 0xCC2C3544.toInt()
                else -> 0xFF2E3644.toInt()
            }
            val surfaceContainer = when (style) {
                UiStyle.MATERIAL_YOU -> blendColors(0xFF384252.toInt(), primary, 0.12f)
                UiStyle.IOS_LIQUID_GLASS -> 0xC4394456.toInt()
                else -> 0xFF3A4454.toInt()
            }
            Palette(
                isDark = true,
                bgRoot = bgRoot,
                surface = surface,
                surfaceContainer = surfaceContainer,
                primary = primary,
                onPrimary = onPrimary,
                textPrimary = 0xFFF8FAFC.toInt(),
                textSecondary = 0xFFCBD5E1.toInt(),
                outline = 0x38FFFFFF
            )
        } else if (dark) {
            val isOled = (cp == ColorPalette.OLED_MONO)
            val (primary, onPrimary) = when (cp) {
                ColorPalette.EMERALD_MINT -> 0xFF30D158.toInt() to 0xFF042312.toInt()
                ColorPalette.SUNSET_AMBER -> 0xFFFF9F0A.toInt() to 0xFF241502.toInt()
                ColorPalette.CRIMSON_GT -> 0xFFFF453A.toInt() to 0xFFFFFFFF.toInt()
                ColorPalette.VIOLET_DUSK -> 0xFFBF5AF2.toInt() to 0xFFFFFFFF.toInt()
                ColorPalette.OCEAN_CYAN -> 0xFF06B6D4.toInt() to 0xFF04222B.toInt()
                ColorPalette.NEON_ROSE -> 0xFFEC4899.toInt() to 0xFFFFFFFF.toInt()
                ColorPalette.OLED_MONO -> 0xFFFFFFFF.toInt() to 0xFF000000.toInt()
                else -> 0xFF0A84FF.toInt() to 0xFFFFFFFF.toInt()
            }
            val bgRoot = when (style) {
                UiStyle.WINDOWS_METRO -> 0xFF000000.toInt()
                UiStyle.MATERIAL_YOU -> blendColors(0xFF0E1117.toInt(), primary, 0.06f)
                UiStyle.IOS_LIQUID_GLASS -> 0xFF070B12.toInt()
                UiStyle.OEM_SPORT -> 0xFF06080C.toInt()
                UiStyle.VEKTOR_MINIMAL -> if (isOled) 0xFF000000.toInt() else 0xFF090B0E.toInt()
            }
            val surface = when (style) {
                UiStyle.WINDOWS_METRO -> 0xFF101010.toInt()
                UiStyle.MATERIAL_YOU -> blendColors(0xFF151922.toInt(), primary, 0.09f)
                UiStyle.IOS_LIQUID_GLASS -> 0xCC141B26.toInt()
                UiStyle.OEM_SPORT -> 0xFF10141C.toInt()
                UiStyle.VEKTOR_MINIMAL -> if (isOled) 0xFF0C0E12.toInt() else 0xFF12151B.toInt()
            }
            val surfaceContainer = when (style) {
                UiStyle.WINDOWS_METRO -> 0xFF1C1C1C.toInt()
                UiStyle.MATERIAL_YOU -> blendColors(0xFF1E2430.toInt(), primary, 0.13f)
                UiStyle.IOS_LIQUID_GLASS -> 0xBA1E2838.toInt()
                UiStyle.OEM_SPORT -> 0xFF181E2A.toInt()
                UiStyle.VEKTOR_MINIMAL -> if (isOled) 0xFF15181E.toInt() else 0xFF1B1F27.toInt()
            }
            val outline = when (style) {
                UiStyle.WINDOWS_METRO -> 0x3AFFFFFF
                UiStyle.MATERIAL_YOU -> blendColors(0x22FFFFFF, primary, 0.25f)
                UiStyle.IOS_LIQUID_GLASS -> 0x40FFFFFF
                UiStyle.OEM_SPORT -> blendColors(0x28FFFFFF, primary, 0.35f)
                UiStyle.VEKTOR_MINIMAL -> if (isOled) 0x1AFFFFFF else 0x1EFFFFFF
            }
            Palette(
                isDark = true,
                bgRoot = bgRoot,
                surface = surface,
                surfaceContainer = surfaceContainer,
                primary = primary,
                onPrimary = onPrimary,
                textPrimary = 0xFFF8FAFC.toInt(),
                textSecondary = 0xFF94A3B8.toInt(),
                outline = outline
            )
        } else {
            val primary = when (cp) {
                ColorPalette.EMERALD_MINT -> 0xFF16A34A.toInt()
                ColorPalette.SUNSET_AMBER -> 0xFFD97706.toInt()
                ColorPalette.CRIMSON_GT -> 0xFFDC2626.toInt()
                ColorPalette.VIOLET_DUSK -> 0xFF9333EA.toInt()
                ColorPalette.OCEAN_CYAN -> 0xFF0891B2.toInt()
                ColorPalette.NEON_ROSE -> 0xFFDB2777.toInt()
                ColorPalette.OLED_MONO -> 0xFF1C1C1E.toInt()
                else -> 0xFF007AFF.toInt()
            }
            val bgRoot = when (style) {
                UiStyle.WINDOWS_METRO -> 0xFFEEEEEE.toInt()
                UiStyle.MATERIAL_YOU -> blendColors(0xFFF4F6FA.toInt(), primary, 0.06f)
                UiStyle.IOS_LIQUID_GLASS -> 0xFFEAF0F8.toInt()
                UiStyle.OEM_SPORT -> 0xFFEDF0F5.toInt()
                UiStyle.VEKTOR_MINIMAL -> 0xFFF4F6F9.toInt()
            }
            val surface = when (style) {
                UiStyle.WINDOWS_METRO -> 0xFFFFFFFF.toInt()
                UiStyle.MATERIAL_YOU -> blendColors(0xFFFFFFFF.toInt(), primary, 0.04f)
                UiStyle.IOS_LIQUID_GLASS -> 0xDEFFFFFF.toInt()
                UiStyle.OEM_SPORT -> 0xFFF8FAFC.toInt()
                UiStyle.VEKTOR_MINIMAL -> 0xFFFFFFFF.toInt()
            }
            val surfaceContainer = when (style) {
                UiStyle.WINDOWS_METRO -> 0xFFE2E2E2.toInt()
                UiStyle.MATERIAL_YOU -> blendColors(0xFFEAEFF7.toInt(), primary, 0.11f)
                UiStyle.IOS_LIQUID_GLASS -> 0xCCE8EFFA.toInt()
                UiStyle.OEM_SPORT -> 0xFFE4E9F2.toInt()
                UiStyle.VEKTOR_MINIMAL -> 0xFFEBEFF5.toInt()
            }
            val outline = when (style) {
                UiStyle.WINDOWS_METRO -> 0x36000000
                UiStyle.MATERIAL_YOU -> blendColors(0x180F172A, primary, 0.25f)
                UiStyle.IOS_LIQUID_GLASS -> 0x55FFFFFF
                UiStyle.OEM_SPORT -> blendColors(0x220F172A, primary, 0.30f)
                UiStyle.VEKTOR_MINIMAL -> 0x160F172A
            }
            Palette(
                isDark = false,
                bgRoot = bgRoot,
                surface = surface,
                surfaceContainer = surfaceContainer,
                primary = primary,
                onPrimary = Color.WHITE,
                textPrimary = 0xFF0F172A.toInt(),
                textSecondary = 0xFF64748B.toInt(),
                outline = outline
            )
        }
        val finalBuilt = if (secAcc != 0) {
            val r = (secAcc ushr 16) and 0xFF
            val g = (secAcc ushr 8) and 0xFF
            val b = secAcc and 0xFF
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            val onPri = if (luma > 168f) 0xFF0B1220.toInt() else Color.WHITE
            built.copy(primary = (0xFF shl 24) or (secAcc and 0xFFFFFF), onPrimary = onPri)
        } else {
            built
        }
        cachedPaletteVal = finalBuilt
        cachedPaletteKey = key
        return finalBuilt
    }

    fun roundedBg(ctx: Context, color: Int, radiusDp: Int, strokeColor: Int = 0): Drawable {
        val style = getUiStyle(ctx)
        val effR = if (radiusDp >= 500) 999 else effectiveRadiusDp(ctx, radiusDp)
        if (style == UiStyle.WINDOWS_METRO || color == Color.TRANSPARENT) {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(color)
                cornerRadius = if (radiusDp >= 500) 999f else dp(ctx, effR, applyUiScale = false).toFloat()
                val effStroke = if (style == UiStyle.WINDOWS_METRO) (if (strokeColor != 0) strokeColor else 0x22FFFFFF) else 0
                if (effStroke != 0) setStroke(dp(ctx, 1, false).coerceAtLeast(1), effStroke)
            }
        }
        val p = getPalette(ctx)
        val a = (color ushr 24) and 0xFF
        // Neutral surface/container colors or low-alpha neutral overlays -> standard solid baked frosted glass (never solid blinding white)
        val rgb = color and 0xFFFFFF
        val isLowAlphaNeutral = a < 180 && (rgb == 0xFFFFFF || rgb == 0x000000 || rgb == 0x0F172A || rgb == 0x1E293B)
        if (color == p.surface || color == p.surfaceContainer || isLowAlphaNeutral) {
            return floatingSurfaceBg(ctx, p, effR)
        }
        // Colored / primary / status buttons -> tinted solid baked frosted glass with soft corner specular sheen
        val opaqueCol = if (a < 230) (0xFF shl 24) or rgb else color
        return tintedFrostedBg(ctx, opaqueCol, effR)
    }

    fun surfaceBg(ctx: Context, p: Palette, radiusDp: Int = 18): Drawable {
        val style = getUiStyle(ctx)
        val effR = effectiveRadiusDp(ctx, radiusDp)
        val strokePx = dp(ctx, if (style == UiStyle.WINDOWS_METRO || style == UiStyle.IOS_LIQUID_GLASS) 1 else 1, false).coerceAtLeast(1)
        if (style == UiStyle.WINDOWS_METRO) {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(p.surface)
                cornerRadius = 0f
                setStroke(strokePx, p.outline)
            }
        }
        val (topCol, botCol) = when (style) {
            UiStyle.IOS_LIQUID_GLASS -> if (p.isDark) 0xD41B2536.toInt() to 0xBC101622.toInt() else 0xECFFFFFF.toInt() to 0xD4E8F1FC.toInt()
            UiStyle.MATERIAL_YOU -> p.surface to blendColors(p.surface, p.primary, if (p.isDark) 0.06f else 0.04f)
            UiStyle.OEM_SPORT -> if (p.isDark) 0xFF141923.toInt() to 0xFF0C1017.toInt() else 0xFFFFFFFF.toInt() to 0xFFEEF2F7.toInt()
            else -> if (p.isDark) 0xFF171A21.toInt() to 0xFF12151B.toInt() else 0xFFFFFFFF.toInt() to 0xFFF8FAFC.toInt()
        }
        return FrostedGlassDrawable(
            isDark = p.isDark,
            isGrey = isGreyNow(ctx),
            radiusPx = dp(ctx, effR, applyUiScale = false).toFloat(),
            rimWidthPx = dp(ctx, 1, false).toFloat().coerceAtLeast(1.2f),
            isCard = true
        )
    }

    // Baked-in Liquid Frosted Glass (soft top-left & bottom-right specular edge glow, Day/Grey/Night + album-art tint, 0ms blur cost!)
    // Shared GPU Shader Pool: zero-allocation shader reuse across identical-size frosted buttons/cards
    private val frostedShaderPool = android.util.LruCache<Long, Pair<android.graphics.Shader, android.graphics.Shader>>(128)

    private class FrostedGlassDrawable(
        private val isDark: Boolean,
        private val isGrey: Boolean,
        private val radiusPx: Float,
        private val rimWidthPx: Float,
        private val isCard: Boolean = false,
        private val forcedAccentColor: Int = 0,
        private val rimOnly: Boolean = false
    ) : Drawable() {
        private val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
        }
        private val rimPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = rimWidthPx
        }
        private val rectF = android.graphics.RectF()
        private var cachedW = -1
        private var cachedH = -1
        private var cachedTint = Int.MIN_VALUE

        private fun mixRgb(base: Int, tint: Int, ratio: Float): Int {
            if (tint == 0 || ratio <= 0f) return base
            val a = (base ushr 24) and 0xFF
            val br = (base ushr 16) and 0xFF; val bg = (base ushr 8) and 0xFF; val bb = base and 0xFF
            val tr = (tint ushr 16) and 0xFF; val tg = (tint ushr 8) and 0xFF; val tb = tint and 0xFF
            val r = (br + (tr - br) * ratio).toInt().coerceIn(0, 255)
            val g = (bg + (tg - bg) * ratio).toInt().coerceIn(0, 255)
            val b = (bb + (tb - bb) * ratio).toInt().coerceIn(0, 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun ensureShaders(w: Int, h: Int, tint: Int) {
            val effTint = if (forcedAccentColor != 0) forcedAccentColor else tint
            val secTint = if (forcedAccentColor != 0) 0 else activeMusicSecondaryAccent
            val combinedKey = effTint xor (secTint * 31)
            if (w == cachedW && h == cachedH && combinedKey == cachedTint) return
            cachedW = w; cachedH = h; cachedTint = combinedKey
            val modeBits = (if (isDark) 1 else 0) or (if (isGrey) 2 else 0) or (if (isCard) 4 else 0) or (if (forcedAccentColor != 0) 8 else 0) or (if (rimOnly) 16 else 0)
            val poolKey = ((w.toLong() and 0xFFF) shl 44) or ((h.toLong() and 0xFFF) shl 32) or ((modeBits.toLong() and 0x1F) shl 24) or ((combinedKey.toLong()) and 0xFFFFFF)
            val hit = frostedShaderPool.get(poolKey)
            if (hit != null) {
                fillPaint.shader = hit.first
                rimPaint.shader = hit.second
                return
            }
            val baseTop: Int; val baseMid: Int; val baseBot: Int; val tr: Float
            if (forcedAccentColor != 0) {
                baseTop = mixRgb(forcedAccentColor, 0xFFFFFFFF.toInt(), 0.20f)
                baseMid = forcedAccentColor
                baseBot = mixRgb(forcedAccentColor, 0xFF000000.toInt(), 0.16f)
                tr = 0f
            } else if (!isDark) {
                baseTop = 0xFFF4F8FD.toInt(); baseMid = 0xFFEBF2FA.toInt(); baseBot = 0xFFE2EBF7.toInt(); tr = 0.20f
            } else if (isGrey) {
                baseTop = if (isCard) 0xFF1F283B.toInt() else 0xFF2A354C.toInt()
                baseMid = if (isCard) 0xFF192132.toInt() else 0xFF222C40.toInt()
                baseBot = if (isCard) 0xFF1E273A.toInt() else 0xFF283349.toInt()
                tr = 0.30f
            } else {
                baseTop = if (isCard) 0xFF0D172B.toInt() else 0xFF14223D.toInt()
                baseMid = if (isCard) 0xFF091121.toInt() else 0xFF0E1A30.toInt()
                baseBot = if (isCard) 0xFF0C1528.toInt() else 0xFF12203A.toInt()
                tr = 0.32f
            }
            val botTint = if (secTint != 0) secTint else effTint
            val c0 = mixRgb(baseTop, effTint, tr * 1.10f)
            val c1 = mixRgb(baseMid, effTint, tr * 0.78f)
            val c2 = mixRgb(baseBot, botTint, tr * 1.05f)
            val fShader = android.graphics.LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(c0, c1, c2), floatArrayOf(0f, 0.50f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            val hiBase = when {
                rimOnly -> 0x88FFFFFF.toInt()
                forcedAccentColor != 0 -> 0xB8FFFFFF.toInt()
                !isDark -> 0xD4FFFFFF.toInt()
                isGrey -> 0x9EFFFFFF.toInt()
                else -> 0x84FFFFFF.toInt()
            }
            val hi = if (secTint != 0) mixRgb(hiBase, secTint, 0.32f) else if (effTint != 0 && forcedAccentColor == 0) mixRgb(hiBase, effTint, 0.24f) else hiBase
            val lo = when {
                rimOnly -> 0x0AFFFFFF
                !isDark -> 0x24FFFFFF
                isGrey -> 0x16FFFFFF
                else -> 0x10FFFFFF
            }
            val rShader = android.graphics.SweepGradient(
                w * 0.5f, h * 0.5f,
                intArrayOf(lo, hi, lo, lo, hi, lo),
                floatArrayOf(0.0f, 0.13f, 0.34f, 0.50f, 0.63f, 1.0f)
            )
            frostedShaderPool.put(poolKey, fShader to rShader)
            fillPaint.shader = fShader
            rimPaint.shader = rShader
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            val w = b.width(); val h = b.height()
            if (w <= 0 || h <= 0) return
            ensureShaders(w, h, activeMusicTintColor)
            val r = minOf(radiusPx, minOf(w, h) * 0.5f)
            rectF.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            if (!rimOnly) canvas.drawRoundRect(rectF, r, r, fillPaint)
            val inset = rimWidthPx * 0.55f
            rectF.inset(inset, inset)
            canvas.drawRoundRect(rectF, (r - inset).coerceAtLeast(0f), (r - inset).coerceAtLeast(0f), rimPaint)
        }
        override fun setAlpha(alpha: Int) { fillPaint.alpha = alpha; rimPaint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { fillPaint.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = if (rimOnly) android.graphics.PixelFormat.TRANSLUCENT else android.graphics.PixelFormat.OPAQUE
    }

    fun tintedFrostedBg(ctx: Context, accentColor: Int, radiusDp: Int = 999): Drawable = FrostedGlassDrawable(
        isDark = true,
        isGrey = false,
        radiusPx = if (radiusDp >= 500) 999f else dp(ctx, effectiveRadiusDp(ctx, radiusDp), applyUiScale = false).toFloat(),
        rimWidthPx = dp(ctx, 1, false).toFloat().coerceAtLeast(1.4f),
        forcedAccentColor = accentColor
    )

    fun posterGlassRimDrawable(ctx: Context, radiusDp: Int = 14): Drawable = FrostedGlassDrawable(
        isDark = true,
        isGrey = false,
        radiusPx = dp(ctx, radiusDp, applyUiScale = false).toFloat(),
        rimWidthPx = dp(ctx, 1, false).toFloat().coerceAtLeast(1.3f),
        rimOnly = true
    )

    fun floatingSurfaceBg(ctx: Context, p: Palette, radiusDp: Int = 999): Drawable {
        val style = getUiStyle(ctx)
        val effR = if (radiusDp >= 500) 999 else effectiveRadiusDp(ctx, radiusDp)
        val strokePx = dp(ctx, 1, false).coerceAtLeast(1)
        if (style == UiStyle.WINDOWS_METRO) {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(if (p.isDark) 0xF2121212.toInt() else 0xF8FFFFFF.toInt())
                cornerRadius = 0f
                setStroke(strokePx, p.outline)
            }
        }
        return FrostedGlassDrawable(
            isDark = p.isDark,
            isGrey = isGreyNow(ctx),
            radiusPx = if (effR >= 500) 999f else dp(ctx, effR, applyUiScale = false).toFloat(),
            rimWidthPx = dp(ctx, 1, false).toFloat().coerceAtLeast(1.4f),
            isCard = false
        )
    }

    fun styleDialogWindow(window: Window?) {
        window?.setDimAmount(0.55f)
    }

    fun makeMinimalDialogBtn(
        ctx: Context,
        label: String,
        primary: Boolean = false,
        destructive: Boolean = false,
        onClick: () -> Unit
    ): Button {
        val p = getPalette(ctx)
        val bgColor = when {
            destructive -> 0xFFFF453A.toInt()
            primary -> p.primary
            else -> p.surfaceContainer
        }
        val fgColor = when {
            destructive -> Color.WHITE
            primary -> p.onPrimary
            else -> p.textPrimary
        }
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            typeface = getTypeface(ctx, extraBold = true)
            textSize = sp(ctx, 13f)
            setTextColor(fgColor)
            background = roundedBg(ctx, bgColor, 14, if (!primary && !destructive) p.outline else 0)
            minHeight = dp(ctx, 44, false)
            minimumHeight = dp(ctx, 44, false)
            setPadding(dp(ctx, 14, false), dp(ctx, 8, false), dp(ctx, 14, false), dp(ctx, 8, false))
            setOnClickListener { onClick() }
        }
    }

    fun showMinimalDialog(
        ctx: Context,
        title: String,
        subtitle: String? = null,
        widthFrac: Float = 0.56f,
        buildBody: (Dialog, LinearLayout) -> Unit
    ): Dialog {
        val p = getPalette(ctx)
        val tfBold = getTypeface(ctx, extraBold = true)
        val tf = getTypeface(ctx)
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = surfaceBg(ctx, p, 18)
            val pad = dp(ctx, 16, false)
            setPadding(pad, pad, pad, pad)
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(ctx).apply {
            text = title
            textSize = sp(ctx, 16.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(ctx).apply {
                text = subtitle
                textSize = sp(ctx, 11.5f)
                typeface = tf
                setTextColor(p.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        val btnClose = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_close)
            background = roundedBg(ctx, p.surfaceContainer, 12)
            setColorFilter(p.textSecondary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { dlg.dismiss() }
        }
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(ctx, 10, false) })
        header.addView(btnClose, LinearLayout.LayoutParams(dp(ctx, 34, false), dp(ctx, 34, false)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(ctx, 12, false) })

        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        buildBody(dlg, body)
        root.addView(body, LinearLayout.LayoutParams(-1, -2))

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            val maxW = (ctx.resources.displayMetrics.widthPixels * widthFrac).toInt().coerceIn(dp(ctx, 320, false), dp(ctx, 620, false))
            setLayout(maxW, LinearLayout.LayoutParams.WRAP_CONTENT)
            styleDialogWindow(this)
        }
        dlg.show()
        return dlg
    }

    fun showMinimalListDialog(
        ctx: Context,
        title: String,
        items: List<String>,
        subtitle: String? = null,
        onSelect: (Int) -> Unit
    ): Dialog {
        val p = getPalette(ctx)
        val tfBold = getTypeface(ctx, extraBold = true)
        return showMinimalDialog(ctx, title, subtitle, widthFrac = 0.52f) { dlg, body ->
            val listCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            items.forEachIndexed { idx, label ->
                val row = TextView(ctx).apply {
                    text = label
                    textSize = sp(ctx, 13.5f)
                    typeface = tfBold
                    setTextColor(p.textPrimary)
                    background = roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                    setPadding(dp(ctx, 14, false), dp(ctx, 11, false), dp(ctx, 14, false), dp(ctx, 11, false))
                    setOnClickListener {
                        dlg.dismiss()
                        onSelect(idx)
                    }
                }
                listCol.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                    if (idx > 0) topMargin = dp(ctx, 7, false)
                })
            }
            if (items.size > 6) {
                val sc = ScrollView(ctx).apply { addView(listCol) }
                body.addView(sc, LinearLayout.LayoutParams(-1, dp(ctx, 290, false)))
            } else {
                body.addView(listCol, LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    fun showMinimalConfirmDialog(
        ctx: Context,
        title: String,
        message: String,
        confirmText: String,
        destructive: Boolean = false,
        onConfirm: () -> Unit
    ): Dialog {
        val p = getPalette(ctx)
        val tf = getTypeface(ctx)
        return showMinimalDialog(ctx, title, null, widthFrac = 0.48f) { dlg, body ->
            body.addView(TextView(ctx).apply {
                text = message
                textSize = sp(ctx, 13f)
                typeface = tf
                setTextColor(p.textSecondary)
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(ctx, 14, false) })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnCancel = makeMinimalDialogBtn(ctx, "Cancel") { dlg.dismiss() }
            val btnOk = makeMinimalDialogBtn(ctx, confirmText, primary = !destructive, destructive = destructive) {
                dlg.dismiss()
                onConfirm()
            }
            row.addView(btnCancel, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(ctx, 8, false) })
            row.addView(btnOk, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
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

    fun iconDp(ctx: Context, dpVal: Int): Int {
        val density = ctx.resources.displayMetrics.density
        return (dpVal * density * getIconScale(ctx)).roundToInt()
    }

    fun sp(ctx: Context, baseSp: Float): Float = baseSp * getFontScale(ctx)

    fun isZlinkDisabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("disable_zlink_app", false)

    fun setZlinkDisabled(ctx: Context, disabled: Boolean) {
        prefs(ctx).edit().putBoolean("disable_zlink_app", disabled).apply()
    }

    fun isZlinkPackage(pkg: String, label: String = ""): Boolean {
        val p = pkg.lowercase(Locale.US)
        val l = label.lowercase(Locale.US)
        return p.contains("zlink") || p.contains("zjinnova") || p.contains("carletter") ||
            p.contains("tlink") || p.contains("carlink") || l.contains("zlink") || l.contains("tlink")
    }

    fun findInstalledZlinkPackages(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val known = listOf(
            "com.zjinnova.zlink",
            "com.zlink.android",
            "com.zjinnova.zlink5",
            "com.carletter.car",
            "cn.carbit.link"
        )
        val found = LinkedHashSet<String>()
        for (pkg in known) {
            try {
                pm.getPackageInfo(pkg, 0)
                found.add(pkg)
            } catch (_: Exception) {}
        }
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            }
            @Suppress("DEPRECATION")
            val infos = pm.queryIntentActivities(intent, 0)
            for (ri in infos) {
                val pkg = ri.activityInfo?.packageName ?: continue
                val lbl = ri.loadLabel(pm)?.toString().orEmpty()
                if (isZlinkPackage(pkg, lbl)) found.add(pkg)
            }
        } catch (_: Exception) {}
        return found.toList()
    }

    fun applyZlinkDisableState(ctx: Context, disable: Boolean): Pair<List<String>, Boolean> {
        val pkgs = findInstalledZlinkPackages(ctx)
        var systemApplied = false
        for (pkg in pkgs) {
            val cmd = if (disable) {
                "pm disable-user --user 0 $pkg; am force-stop $pkg"
            } else {
                "pm enable $pkg"
            }
            for (shellCmd in listOf(arrayOf("su", "-c", cmd), arrayOf("sh", "-c", cmd))) {
                try {
                    val proc = Runtime.getRuntime().exec(shellCmd)
                    val code = proc.waitFor()
                    if (code == 0) {
                        systemApplied = true
                        break
                    }
                } catch (_: Exception) {}
            }
        }
        return pkgs to systemApplied
    }


    fun isAutoVideoQualityByNetwork(ctx: Context): Boolean =
        prefs(ctx).getBoolean("auto_video_quality_net", true)

    fun setAutoVideoQualityByNetwork(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("auto_video_quality_net", enabled).apply()
    }

    fun getNetworkCapMaxHeight(ctx: Context): Int {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return 720
            val net = cm.activeNetwork ?: return 480
            val caps = cm.getNetworkCapabilities(net) ?: return 480
            val downKbps = caps.linkDownstreamBandwidthKbps
            val isUnmetered = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val isWifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            when {
                isWifi && isUnmetered && downKbps >= 15000 -> 2160
                (isWifi && isUnmetered) || downKbps >= 6000 -> 1080
                downKbps >= 2500 || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> 720
                else -> 480
            }
        } catch (_: Exception) {
            720
        }
    }


    fun isRealtimePanelResize(ctx: Context): Boolean =
        prefs(ctx).getBoolean("realtime_panel_resize", false)

    fun setRealtimePanelResize(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("realtime_panel_resize", enabled).apply()
    }


    // --- Dedicated Vektor Cockpit Settings (separate from main Settings) ---
    fun getCockpitTheme(ctx: Context): String =
        prefs(ctx).getString("cockpit_theme", "nline") ?: "nline"

    fun setCockpitTheme(ctx: Context, theme: String) {
        prefs(ctx).edit().putString("cockpit_theme", theme).apply()
    }

    fun getCockpitGaugeScale(ctx: Context): Float =
        prefs(ctx).getFloat("cockpit_gauge_scale", 0.86f).coerceIn(0.72f, 1.12f)

    fun setCockpitGaugeScale(ctx: Context, scale: Float) {
        prefs(ctx).edit().putFloat("cockpit_gauge_scale", scale.coerceIn(0.72f, 1.12f)).apply()
    }

    fun getCockpitAccent(ctx: Context): String =
        prefs(ctx).getString("cockpit_accent", "cyan") ?: "cyan"

    fun setCockpitAccent(ctx: Context, accent: String) {
        prefs(ctx).edit().putString("cockpit_accent", accent).apply()
    }

    fun getCockpitMidWidget(ctx: Context): String =
        prefs(ctx).getString("cockpit_mid_widget", "car3d") ?: "car3d"

    fun setCockpitMidWidget(ctx: Context, widget: String) {
        prefs(ctx).edit().putString("cockpit_mid_widget", widget).apply()
    }

    fun getCockpitShiftRpm(ctx: Context): Int =
        prefs(ctx).getInt("cockpit_shift_rpm", 5500).coerceIn(4000, 7000)

    fun setCockpitShiftRpm(ctx: Context, rpm: Int) {
        prefs(ctx).edit().putInt("cockpit_shift_rpm", rpm.coerceIn(4000, 7000)).apply()
    }

    fun getCockpitUiScale(ctx: Context): Float =
        prefs(ctx).getFloat("cockpit_ui_scale", 0.95f).coerceIn(0.75f, 1.25f)

    fun setCockpitUiScale(ctx: Context, scale: Float) {
        prefs(ctx).edit().putFloat("cockpit_ui_scale", scale.coerceIn(0.75f, 1.25f)).apply()
    }

    fun isCockpitCarAutoRotate(ctx: Context): Boolean =
        prefs(ctx).getBoolean("cockpit_car_auto_rotate", true)

    fun setCockpitCarAutoRotate(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("cockpit_car_auto_rotate", enabled).apply()
    }

    fun getCockpitBeamOffset(ctx: Context): Int =
        prefs(ctx).getInt("cockpit_beam_offset", 0).coerceIn(-15, 15)

    fun setCockpitBeamOffset(ctx: Context, offset: Int) {
        prefs(ctx).edit().putInt("cockpit_beam_offset", offset.coerceIn(-15, 15)).apply()
    }

    fun isCockpitGaugesTransparent(ctx: Context): Boolean =
        prefs(ctx).getBoolean("cockpit_gauges_transparent", true)

    fun setCockpitGaugesTransparent(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("cockpit_gauges_transparent", enabled).apply()
    }

    fun isExhaustSmokeEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("exhaust_smoke_enabled", true)

    fun setExhaustSmokeEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("exhaust_smoke_enabled", enabled).apply()
    }

    fun getCockpitTextScale(ctx: Context): Float =
        prefs(ctx).getFloat("cockpit_text_scale", 1.00f).coerceIn(0.75f, 1.35f)

    fun setCockpitTextScale(ctx: Context, scale: Float) {
        prefs(ctx).edit().putFloat("cockpit_text_scale", scale.coerceIn(0.75f, 1.35f)).apply()
    }

    fun isCockpitRedlineFlash(ctx: Context): Boolean =
        prefs(ctx).getBoolean("cockpit_redline_flash", true)

    fun setCockpitRedlineFlash(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("cockpit_redline_flash", enabled).apply()
    }

    // --- Smart Offline Auto-Fallback helper ---
    fun isNetworkOnline(ctx: Context): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

}
