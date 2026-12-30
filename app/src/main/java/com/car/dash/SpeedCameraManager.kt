package com.car.dash

import android.content.Context
import android.location.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

enum class RoadHazardType(
    val code: String,
    val label: String,
    val badge: String,
    val colorHex: String,
    val defaultTriggerM: Float,
    val priority: Int
) {
    SPEED_CAM("SPEED_CAM", "Speed Camera", "CAM", "#dc2626", 520f, 100),
    RLVD("RLVD", "Red-Light Camera (RLVD)", "RL", "#ec4899", 300f, 90),
    CHECKPOST("CHECKPOST", "Traffic Checkpost", "CP", "#6366f1", 320f, 85),
    RAILWAY("RAILWAY", "Railway Crossing", "RX", "#eab308", 280f, 80),
    SPEED_BREAKER("SPEED_BREAKER", "Speed Breaker", "SB", "#f59e0b", 180f, 75),
    TOLL("TOLL", "Toll Plaza", "T", "#0ea5e9", 1800f, 60),
    EXIT("EXIT", "Expressway Exit", "EX", "#10b981", 1600f, 55);

    companion object {
        fun fromCode(code: String): RoadHazardType =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SPEED_BREAKER
    }
}

data class SpeedCamera(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val speedLimitKmh: Int,
    val source: String // "NCR_PACK", "OSM", "CUSTOM"
)

data class SpeedCameraAlert(
    val camera: SpeedCamera,
    val distanceMeters: Float,
    val isOverspeeding: Boolean
)

data class RoadHazard(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val type: RoadHazardType,
    val speedLimitKmh: Int = 0,
    val source: String = "NCR_PACK"
)

data class RoadHazardAlert(
    val hazard: RoadHazard,
    val distanceMeters: Float,
    val isUrgent: Boolean
)

data class AvgSpeedZone(
    val id: String,
    val name: String,
    val limitKmh: Int,
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
    val corridorRadiusMeters: Float = 280f
)

/**
 * Unified 3-Layer India / Ghaziabad-NCR Road Radar & Section Control Engine:
 * 1. Built-in NCR packs: Speed Cameras (37), RLVD & Traffic Checkposts (16), Toll Plazas & Expressway Exits (14),
 *    known Railway Crossings & Speed Breakers, plus 8 Expressway Average-Speed (Section Control) corridors.
 * 2. Live OpenStreetMap Overpass API sync for speed cameras, speed breakers, railway crossings, tolls, exits & RLVD.
 * 3. User-pinned 1-tap custom markers persisted on-device.
 */
object SpeedCameraManager {

    private var cachedCustom: MutableList<SpeedCamera>? = null
    private var cachedOsm: MutableList<SpeedCamera>? = null
    private var cachedCustomHazards: MutableList<RoadHazard>? = null
    private var cachedOsmHazards: MutableList<RoadHazard>? = null

    private var lastOsmFetchLat: Double = Double.NaN
    private var lastOsmFetchLon: Double = Double.NaN
    private var lastOsmFetchMs: Long = 0L

    private var lastHazardOsmLat: Double = Double.NaN
    private var lastHazardOsmLon: Double = Double.NaN
    private var lastHazardOsmMs: Long = 0L

    // Verified Ghaziabad (16 overspeeding camera zones) + Delhi-NCR & Expressways ANPR/OSVD Pack
    val BUILT_IN_NCR_CAMERAS: List<SpeedCamera> = listOf(
        // --- Ghaziabad 16 Fixed Overspeeding Camera Zones (Light Vehicle Limits) ---
        SpeedCamera("gzb_duhai", "Duhai, Meerut Road", 28.7386, 77.4685, 50, "NCR_PACK"),
        SpeedCamera("gzb_indergarhi", "Indergarhi, Hapur Road", 28.6902, 77.4926, 50, "NCR_PACK"),
        SpeedCamera("gzb_lalkuan", "Lal Kuan, GT Road", 28.6347, 77.4677, 50, "NCR_PACK"),
        SpeedCamera("gzb_shahberi", "Shahberi, Noida Road", 28.6226, 77.4292, 50, "NCR_PACK"),
        SpeedCamera("gzb_tigri", "Tigri Golchakkar", 28.6311, 77.4192, 50, "NCR_PACK"),
        SpeedCamera("gzb_kaushambi_av", "Kaushambi – Anand Vihar", 28.6456, 77.3210, 50, "NCR_PACK"),
        SpeedCamera("gzb_kaushambi_gzp", "Kaushambi – Ghazipur", 28.6365, 77.3264, 30, "NCR_PACK"),
        SpeedCamera("gzb_cisf", "CISF Road, Indirapuram", 28.6415, 77.3638, 50, "NCR_PACK"),
        SpeedCamera("gzb_suryanagar", "Surya Nagar", 28.6656, 77.3238, 30, "NCR_PACK"),
        SpeedCamera("gzb_vivekvihar", "Vivek Vihar Border", 28.6716, 77.3216, 40, "NCR_PACK"),
        SpeedCamera("gzb_apsara", "Apsara Border", 28.6798, 77.3232, 50, "NCR_PACK"),
        SpeedCamera("gzb_mohannagar", "150-Futa Rd, Mohan Nagar", 28.6788, 77.3869, 50, "NCR_PACK"),
        SpeedCamera("gzb_dlf", "DLF Road, Dilshad Extn", 28.6938, 77.3452, 50, "NCR_PACK"),
        SpeedCamera("gzb_loni_tila", "Loni – Tila Mod Road", 28.7235, 77.3251, 50, "NCR_PACK"),
        SpeedCamera("gzb_upgate_elev", "UP Gate Elevated Road", 28.6327, 77.3340, 50, "NCR_PACK"),
        SpeedCamera("gzb_wazirabad", "Wazirabad Road, Ghaziabad", 28.7042, 77.3396, 50, "NCR_PACK"),

        // --- Delhi-Meerut Expressway (DME) & NH-9 ANPR Stretches ---
        SpeedCamera("dme_akshardham", "DME Akshardham Stretch", 28.6164, 77.2772, 60, "NCR_PACK"),
        SpeedCamera("dme_gazipur", "DME UP Gate Entry ANPR", 28.6258, 77.3348, 70, "NCR_PACK"),
        SpeedCamera("dme_indirapuram", "DME Indirapuram / Shipra", 28.6345, 77.3728, 100, "NCR_PACK"),
        SpeedCamera("dme_abes", "DME Vijay Nagar / ABES", 28.6342, 77.4455, 100, "NCR_PACK"),
        SpeedCamera("dme_dasna", "DME Dasna Interchange", 28.6776, 77.5218, 100, "NCR_PACK"),
        SpeedCamera("dme_bhojpur", "DME Bhojpur Stretch", 28.7965, 77.6192, 100, "NCR_PACK"),

        // --- Delhi Ring Road / Outer Ring Road / DND / NH-44 / NH-48 OSVD ---
        SpeedCamera("dl_dnd", "DND Flyway OSVD", 28.5735, 77.2848, 70, "NCR_PACK"),
        SpeedCamera("dl_geetacolony", "Geeta Colony ORR", 28.6512, 77.2662, 60, "NCR_PACK"),
        SpeedCamera("dl_sarai_ashram", "Sarai Kale Khan – Ashram", 28.5831, 77.2564, 60, "NCR_PACK"),
        SpeedCamera("dl_barapulla", "Barapulla Elevated Road", 28.5824, 77.2341, 60, "NCR_PACK"),
        SpeedCamera("dl_motibagh", "Ring Rd Moti Bagh – Dhaula Kuan", 28.5844, 77.1712, 60, "NCR_PACK"),
        SpeedCamera("dl_iitgate", "ORR IIT Gate OSVD", 28.5456, 77.1965, 60, "NCR_PACK"),
        SpeedCamera("dl_wazirabad_orr", "ORR Wazirabad / Burari", 28.7248, 77.2248, 60, "NCR_PACK"),
        SpeedCamera("dl_mukarba", "NH-44 Mukarba Chowk", 28.7383, 77.1558, 70, "NCR_PACK"),
        SpeedCamera("dl_nh48_airport", "NH-48 Mahipalpur / Airport", 28.5452, 77.1215, 70, "NCR_PACK"),
        SpeedCamera("dl_salimgarh", "Salimgarh Bypass ITO–ISBT", 28.6458, 77.2468, 60, "NCR_PACK"),

        // --- Noida / Greater Noida / Yamuna / EPE ---
        SpeedCamera("noida_mahamaya", "Noida Expwy Mahamaya", 28.5540, 77.3266, 100, "NCR_PACK"),
        SpeedCamera("noida_sec93", "Noida–Gr. Noida Expwy Sec 93", 28.5142, 77.3812, 100, "NCR_PACK"),
        SpeedCamera("noida_parichowk", "Greater Noida Pari Chowk", 28.4666, 77.5082, 80, "NCR_PACK"),
        SpeedCamera("yamuna_zero", "Yamuna Expressway Zero Point", 28.4425, 77.5238, 100, "NCR_PACK"),
        SpeedCamera("epe_duhai", "Eastern Peripheral Expwy Duhai", 28.7586, 77.4955, 120, "NCR_PACK")
    )

    // Built-in Ghaziabad / Delhi-NCR Red-Light Violation (RLVD) Cameras & Frequent Checkposts
    val BUILT_IN_RLVD_CHECKPOSTS: List<RoadHazard> = listOf(
        RoadHazard("cp_upgate", "UP Gate / Ghazipur Border Checkpost", 28.6263, 77.3324, RoadHazardType.CHECKPOST),
        RoadHazard("rl_vaishali4", "Vaishali Sector 4 Metro Crossing", 28.6494, 77.3396, RoadHazardType.RLVD),
        RoadHazard("rl_mohannagar", "Mohan Nagar Chowk RLVD", 28.6780, 77.3863, RoadHazardType.RLVD),
        RoadHazard("rl_alt_gzb", "ALT / Raj Nagar Extn Crossing", 28.6939, 77.4468, RoadHazardType.RLVD),
        RoadHazard("rl_kalapatthar", "Indirapuram Kala Patthar Chowk", 28.6378, 77.3722, RoadHazardType.RLVD),
        RoadHazard("cp_noida62", "Noida Sec 62 / Model Town Border", 28.6289, 77.3694, RoadHazardType.CHECKPOST),
        RoadHazard("cp_dnd_border", "DND Flyway Delhi–Noida Border", 28.5738, 77.2974, RoadHazardType.CHECKPOST),
        RoadHazard("rl_mayurvihar", "Mayur Vihar Phase 1 Crossing", 28.6048, 77.2946, RoadHazardType.RLVD),
        RoadHazard("rl_akshardham", "Akshardham NH-24 Intersection", 28.6182, 77.2793, RoadHazardType.RLVD),
        RoadHazard("rl_ito", "ITO Junction RLVD", 28.6284, 77.2412, RoadHazardType.RLVD),
        RoadHazard("rl_ashram", "Ashram Chowk RLVD", 28.5712, 77.2591, RoadHazardType.RLVD),
        RoadHazard("rl_aiims", "AIIMS Crossing RLVD", 28.5689, 77.2078, RoadHazardType.RLVD),
        RoadHazard("rl_dhaulakuan", "Dhaula Kuan Intersection RLVD", 28.5919, 77.1618, RoadHazardType.RLVD),
        RoadHazard("rl_cp_outer", "Connaught Place Outer Circle RLVD", 28.6328, 77.2197, RoadHazardType.RLVD),
        RoadHazard("rl_isbt", "Kashmere Gate ISBT RLVD", 28.6675, 77.2286, RoadHazardType.RLVD),
        RoadHazard("cp_sirhaul", "Delhi–Gurugram Sirhaul Border", 28.5048, 77.0894, RoadHazardType.CHECKPOST)
    )

    // Built-in NCR Toll Plazas & Major Expressway Interchanges / Exits
    val BUILT_IN_TOLLS_EXITS: List<RoadHazard> = listOf(
        RoadHazard("toll_chhijarsi", "Chhijarsi Toll Plaza (NH-9)", 28.6989, 77.6194, RoadHazardType.TOLL),
        RoadHazard("toll_kashi_dme", "Kashi Toll Plaza (DME Meerut)", 28.9182, 77.6694, RoadHazardType.TOLL),
        RoadHazard("exit_dme_dasna", "DME–EPE Dasna Interchange Exit", 28.6788, 77.5262, RoadHazardType.EXIT),
        RoadHazard("exit_dme_indirapuram", "DME Indirapuram / Noida 62 Exit", 28.6334, 77.3672, RoadHazardType.EXIT),
        RoadHazard("toll_epe_duhai", "EPE Duhai Toll & Interchange", 28.7604, 77.4926, RoadHazardType.TOLL),
        RoadHazard("toll_epe_dasna", "EPE Dasna Toll Plaza", 28.6852, 77.5305, RoadHazardType.TOLL),
        RoadHazard("toll_epe_palwal", "EPE Palwal Interchange Toll", 28.1835, 77.3358, RoadHazardType.TOLL),
        RoadHazard("toll_yamuna_jewar", "Yamuna Expressway Jewar Toll", 28.1281, 77.5621, RoadHazardType.TOLL),
        RoadHazard("toll_yamuna_mathura", "Yamuna Expressway Mathura Toll", 27.6248, 77.7720, RoadHazardType.TOLL),
        RoadHazard("toll_yamuna_agra", "Yamuna Expressway Agra Toll", 27.2698, 78.0812, RoadHazardType.TOLL),
        RoadHazard("exit_noida_mahamaya", "Mahamaya Flyover / DND Exit", 28.5562, 77.3228, RoadHazardType.EXIT),
        RoadHazard("toll_kmp_kundli", "KMP Kundli Border Toll", 28.8825, 77.1258, RoadHazardType.TOLL),
        RoadHazard("toll_nh48_kherki", "Kherki Daula Toll Plaza (NH-48)", 28.3958, 76.9822, RoadHazardType.TOLL),
        RoadHazard("toll_nh44_murthal", "Murthal / Bhigan Toll (NH-44)", 29.0642, 77.0812, RoadHazardType.TOLL)
    )

    // Known Ghaziabad / NCR Railway Crossings & Major Speed Breakers (supplemented live by OSM Overpass)
    val BUILT_IN_BREAKERS_RAILWAY: List<RoadHazard> = listOf(
        RoadHazard("rx_kavinagar", "Kavi Nagar / Shastri Nagar Crossing", 28.6651, 77.4614, RoadHazardType.RAILWAY),
        RoadHazard("rx_sanjaynagar", "Sanjay Nagar Railway Crossing", 28.6868, 77.4572, RoadHazardType.RAILWAY),
        RoadHazard("rx_mehrauli_gzb", "Mehrauli / Wave City Crossing", 28.6448, 77.4986, RoadHazardType.RAILWAY),
        RoadHazard("rx_dadri", "Dadri GT Road Railway Crossing", 28.5542, 77.5476, RoadHazardType.RAILWAY)
    )

    // Average Speed Camera / Section Control Expressway Corridors
    val BUILT_IN_AVG_SPEED_ZONES: List<AvgSpeedZone> = listOf(
        AvgSpeedZone("zone_dme_1", "DME • UP Gate ↔ Dasna", 100, 28.6265, 77.3380, 28.6776, 77.5218, 320f),
        AvgSpeedZone("zone_dme_2", "DME • Dasna ↔ Meerut", 100, 28.6776, 77.5218, 28.9182, 77.6694, 380f),
        AvgSpeedZone("zone_yamuna_1", "Yamuna Expwy • Gr. Noida ↔ Jewar", 100, 28.4425, 77.5238, 28.1281, 77.5621, 450f),
        AvgSpeedZone("zone_yamuna_2", "Yamuna Expwy • Jewar ↔ Mathura", 100, 28.1281, 77.5621, 27.6248, 77.7720, 500f),
        AvgSpeedZone("zone_epe_1", "EPE • Duhai ↔ Dasna", 120, 28.7586, 77.4955, 28.6788, 77.5262, 350f),
        AvgSpeedZone("zone_epe_2", "EPE • Dasna ↔ Dadri/Palwal", 120, 28.6788, 77.5262, 28.4580, 77.6040, 420f),
        AvgSpeedZone("zone_noida", "Noida–Gr. Noida Expwy", 100, 28.5540, 77.3266, 28.4666, 77.5082, 300f),
        AvgSpeedZone("zone_dwarka", "Dwarka Expressway", 80, 28.5450, 77.0480, 28.4480, 76.9820, 320f)
    )

    // ==================== SPEED CAMERAS (EXISTING API PRESERVED) ====================

    @Synchronized
    fun getCustomCameras(ctx: Context): List<SpeedCamera> {
        cachedCustom?.let { return it.toList() }
        val loaded = parseJsonList(AppConfig.getCustomSpeedCamerasJson(ctx), "CUSTOM")
        cachedCustom = loaded
        return loaded.toList()
    }

    @Synchronized
    fun getOsmCameras(ctx: Context): List<SpeedCamera> {
        cachedOsm?.let { return it.toList() }
        val loaded = parseJsonList(AppConfig.getOsmSpeedCamerasJson(ctx), "OSM")
        cachedOsm = loaded
        return loaded.toList()
    }

    fun getAllCameras(ctx: Context): List<SpeedCamera> {
        val out = ArrayList<SpeedCamera>(BUILT_IN_NCR_CAMERAS.size + 40)
        out.addAll(getCustomCameras(ctx))
        out.addAll(BUILT_IN_NCR_CAMERAS)
        out.addAll(getOsmCameras(ctx))
        return out
    }

    @Synchronized
    fun addCustomCamera(ctx: Context, lat: Double, lon: Double, speedLimitKmh: Int, label: String = ""): SpeedCamera {
        val list = getCustomCameras(ctx).toMutableList()
        val cam = SpeedCamera(
            id = "usr_${System.currentTimeMillis()}",
            name = label.ifBlank { "My Speed Camera" },
            lat = lat,
            lon = lon,
            speedLimitKmh = speedLimitKmh.coerceIn(20, 140),
            source = "CUSTOM"
        )
        list.add(0, cam)
        val trimmed = list.take(120).toMutableList()
        cachedCustom = trimmed
        AppConfig.saveCustomSpeedCamerasJson(ctx, toJsonString(trimmed))
        return cam
    }

    @Synchronized
    fun removeNearestCustomCamera(ctx: Context, lat: Double, lon: Double, maxMeters: Float = 600f): SpeedCamera? {
        val list = getCustomCameras(ctx).toMutableList()
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        val res = FloatArray(1)
        list.forEachIndexed { i, cam ->
            Location.distanceBetween(lat, lon, cam.lat, cam.lon, res)
            if (res[0] < bestDist && res[0] <= maxMeters) {
                bestDist = res[0]
                bestIdx = i
            }
        }
        if (bestIdx < 0) return null
        val removed = list.removeAt(bestIdx)
        cachedCustom = list
        AppConfig.saveCustomSpeedCamerasJson(ctx, toJsonString(list))
        return removed
    }

    // ==================== UNIFIED ROAD HAZARDS (BREAKERS, RLVD, TOLLS, EXITS) ====================

    @Synchronized
    fun getCustomHazards(ctx: Context): List<RoadHazard> {
        cachedCustomHazards?.let { return it.toList() }
        val loaded = parseHazardJsonList(AppConfig.getCustomHazardsJson(ctx), "CUSTOM")
        cachedCustomHazards = loaded
        return loaded.toList()
    }

    @Synchronized
    fun getOsmHazards(ctx: Context): List<RoadHazard> {
        cachedOsmHazards?.let { return it.toList() }
        val loaded = parseHazardJsonList(AppConfig.getOsmHazardsJson(ctx), "OSM")
        cachedOsmHazards = loaded
        return loaded.toList()
    }

    @Synchronized
    fun addCustomHazard(ctx: Context, lat: Double, lon: Double, type: RoadHazardType, label: String = ""): RoadHazard {
        val list = getCustomHazards(ctx).toMutableList()
        val hz = RoadHazard(
            id = "uhz_${System.currentTimeMillis()}",
            name = label.ifBlank { type.label },
            lat = lat,
            lon = lon,
            type = type,
            speedLimitKmh = 0,
            source = "CUSTOM"
        )
        list.add(0, hz)
        val trimmed = list.take(200).toMutableList()
        cachedCustomHazards = trimmed
        AppConfig.saveCustomHazardsJson(ctx, hazardsToJsonString(trimmed))
        return hz
    }

    /**
     * Removes whichever custom user pin (Speed Camera or Road Hazard) is closest within maxMeters.
     */
    @Synchronized
    fun removeNearestCustomPin(ctx: Context, lat: Double, lon: Double, maxMeters: Float = 600f): String? {
        val cams = getCustomCameras(ctx)
        val hzs = getCustomHazards(ctx)
        val res = FloatArray(1)
        var bestCamDist = Float.MAX_VALUE
        var bestCamIdx = -1
        cams.forEachIndexed { i, c ->
            Location.distanceBetween(lat, lon, c.lat, c.lon, res)
            if (res[0] <= maxMeters && res[0] < bestCamDist) {
                bestCamDist = res[0]
                bestCamIdx = i
            }
        }
        var bestHzDist = Float.MAX_VALUE
        var bestHzIdx = -1
        hzs.forEachIndexed { i, h ->
            Location.distanceBetween(lat, lon, h.lat, h.lon, res)
            if (res[0] <= maxMeters && res[0] < bestHzDist) {
                bestHzDist = res[0]
                bestHzIdx = i
            }
        }
        if (bestCamIdx < 0 && bestHzIdx < 0) return null
        return if (bestCamDist <= bestHzDist && bestCamIdx >= 0) {
            val mut = cams.toMutableList()
            val removed = mut.removeAt(bestCamIdx)
            cachedCustom = mut
            AppConfig.saveCustomSpeedCamerasJson(ctx, toJsonString(mut))
            removed.name
        } else {
            val mut = hzs.toMutableList()
            val removed = mut.removeAt(bestHzIdx)
            cachedCustomHazards = mut
            AppConfig.saveCustomHazardsJson(ctx, hazardsToJsonString(mut))
            removed.name
        }
    }

    fun getAllActiveHazards(ctx: Context): List<RoadHazard> {
        val out = ArrayList<RoadHazard>(140)
        if (AppConfig.isSpeedCamAlertsEnabled(ctx)) {
            for (c in getAllCameras(ctx)) {
                out.add(RoadHazard(c.id, c.name, c.lat, c.lon, RoadHazardType.SPEED_CAM, c.speedLimitKmh, c.source))
            }
        }
        val wantBreakers = AppConfig.isSpeedBreakerAlertsEnabled(ctx)
        val wantRlvd = AppConfig.isRlvdAlertsEnabled(ctx)
        val wantTollExit = AppConfig.isTollExitAlertsEnabled(ctx)

        if (wantRlvd) out.addAll(BUILT_IN_RLVD_CHECKPOSTS)
        if (wantTollExit) out.addAll(BUILT_IN_TOLLS_EXITS)
        if (wantBreakers) out.addAll(BUILT_IN_BREAKERS_RAILWAY)

        fun includeType(t: RoadHazardType): Boolean = when (t) {
            RoadHazardType.SPEED_CAM -> AppConfig.isSpeedCamAlertsEnabled(ctx)
            RoadHazardType.SPEED_BREAKER, RoadHazardType.RAILWAY -> wantBreakers
            RoadHazardType.RLVD, RoadHazardType.CHECKPOST -> wantRlvd
            RoadHazardType.TOLL, RoadHazardType.EXIT -> wantTollExit
        }

        for (h in getCustomHazards(ctx)) {
            if (includeType(h.type)) out.add(h)
        }
        for (h in getOsmHazards(ctx)) {
            if (includeType(h.type)) out.add(h)
        }
        return out
    }

    // ==================== OVERPASS OSM LIVE SYNC ====================

    suspend fun refreshOsmCamerasIfNeeded(ctx: Context, lat: Double, lon: Double): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!lastOsmFetchLat.isNaN() && !lastOsmFetchLon.isNaN()) {
            val d = FloatArray(1)
            Location.distanceBetween(lastOsmFetchLat, lastOsmFetchLon, lat, lon, d)
            if (d[0] < 6_000f && (now - lastOsmFetchMs) < 30 * 60_000L) return@withContext false
        }
        lastOsmFetchLat = lat
        lastOsmFetchLon = lon
        lastOsmFetchMs = now

        val query = String.format(
            Locale.US,
            "[out:json][timeout:10];node[\"highway\"=\"speed_camera\"](around:15000,%.5f,%.5f);out body;",
            lat, lon
        )
        val body = FormBody.Builder().add("data", query).build()
        val req = Request.Builder()
            .url("https://overpass-api.de/api/interpreter")
            .header("User-Agent", "VektorCarDash/3.7")
            .post(body)
            .build()

        try {
            TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val raw = resp.body?.string().orEmpty()
                val els = JSONObject(raw).optJSONArray("elements") ?: return@withContext false
                val fresh = mutableListOf<SpeedCamera>()
                val d = FloatArray(1)
                for (i in 0 until els.length()) {
                    val o = els.optJSONObject(i) ?: continue
                    val clat = o.optDouble("lat", Double.NaN)
                    val clon = o.optDouble("lon", Double.NaN)
                    if (clat.isNaN() || clon.isNaN()) continue
                    val tags = o.optJSONObject("tags")
                    val maxSpdRaw = tags?.optString("maxspeed").orEmpty()
                    val spdMatch = Regex("(\\d{1,3})\\s*(mph)?", RegexOption.IGNORE_CASE).find(maxSpdRaw)
                    val spd = spdMatch?.let { m ->
                        val v = m.groupValues[1].toIntOrNull() ?: 60
                        if (m.groupValues[2].isNotEmpty()) kotlin.math.round(v * 1.60934).toInt() else v
                    } ?: 60
                    val name = tags?.optString("name").orEmpty().ifBlank { "OSM Speed Camera" }
                    val dupBuiltIn = BUILT_IN_NCR_CAMERAS.any { b ->
                        Location.distanceBetween(clat, clon, b.lat, b.lon, d)
                        d[0] < 45f
                    }
                    if (!dupBuiltIn) {
                        fresh.add(
                            SpeedCamera(
                                id = "osm_${o.optLong("id", i.toLong())}",
                                name = name,
                                lat = clat,
                                lon = clon,
                                speedLimitKmh = spd.coerceIn(20, 140),
                                source = "OSM"
                            )
                        )
                    }
                }
                synchronized(this@SpeedCameraManager) {
                    cachedOsm = fresh
                    AppConfig.saveOsmSpeedCamerasJson(ctx, toJsonString(fresh))
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Syncs local OSM speed breakers (`traffic_calming`), railway crossings, toll booths,
     * motorway junctions (exits), and RLVD cameras within 8 km around current GPS.
     */
    suspend fun refreshOsmHazardsIfNeeded(ctx: Context, lat: Double, lon: Double): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!lastHazardOsmLat.isNaN() && !lastHazardOsmLon.isNaN()) {
            val d = FloatArray(1)
            Location.distanceBetween(lastHazardOsmLat, lastHazardOsmLon, lat, lon, d)
            if (d[0] < 4_500f && (now - lastHazardOsmMs) < 30 * 60_000L) return@withContext false
        }
        lastHazardOsmLat = lat
        lastHazardOsmLon = lon
        lastHazardOsmMs = now

        val query = String.format(
            Locale.US,
            "[out:json][timeout:10];(" +
                "node[\"traffic_calming\"~\"bump|hump|table|rumble_strip\"](around:6000,%.5f,%.5f);" +
                "node[\"railway\"=\"level_crossing\"](around:10000,%.5f,%.5f);" +
                "node[\"barrier\"=\"toll_booth\"](around:15000,%.5f,%.5f);" +
                "node[\"highway\"=\"motorway_junction\"](around:15000,%.5f,%.5f);" +
                "node[\"enforcement\"=\"traffic_signals\"](around:10000,%.5f,%.5f);" +
                ");out body 160;",
            lat, lon, lat, lon, lat, lon, lat, lon, lat, lon
        )
        val body = FormBody.Builder().add("data", query).build()
        val req = Request.Builder()
            .url("https://overpass-api.de/api/interpreter")
            .header("User-Agent", "VektorCarDash/3.7")
            .post(body)
            .build()

        try {
            TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val raw = resp.body?.string().orEmpty()
                val els = JSONObject(raw).optJSONArray("elements") ?: return@withContext false
                val fresh = mutableListOf<RoadHazard>()
                val d = FloatArray(1)
                for (i in 0 until els.length()) {
                    val o = els.optJSONObject(i) ?: continue
                    val hlat = o.optDouble("lat", Double.NaN)
                    val hlon = o.optDouble("lon", Double.NaN)
                    if (hlat.isNaN() || hlon.isNaN()) continue
                    val tags = o.optJSONObject("tags") ?: continue
                    val type = when {
                        tags.has("barrier") && tags.optString("barrier") == "toll_booth" -> RoadHazardType.TOLL
                        tags.optString("railway") == "level_crossing" -> RoadHazardType.RAILWAY
                        tags.optString("enforcement") == "traffic_signals" -> RoadHazardType.RLVD
                        tags.optString("highway") == "motorway_junction" -> RoadHazardType.EXIT
                        tags.has("traffic_calming") -> RoadHazardType.SPEED_BREAKER
                        else -> continue
                    }
                    val rawName = tags.optString("name").orEmpty()
                        .ifBlank { tags.optString("exit_to").orEmpty() }
                        .ifBlank { tags.optString("ref").orEmpty().let { if (it.isNotBlank()) "Exit $it" else "" } }
                        .ifBlank { type.label }

                    // Deduplicate nearby identical hazards (within 55m)
                    val dup = fresh.any { ex ->
                        ex.type == type && run {
                            Location.distanceBetween(hlat, hlon, ex.lat, ex.lon, d)
                            d[0] < 55f
                        }
                    }
                    if (!dup) {
                        fresh.add(
                            RoadHazard(
                                id = "ohz_${type.code}_${o.optLong("id", i.toLong())}",
                                name = rawName,
                                lat = hlat,
                                lon = hlon,
                                type = type,
                                speedLimitKmh = 0,
                                source = "OSM"
                            )
                        )
                    }
                }
                synchronized(this@SpeedCameraManager) {
                    cachedOsmHazards = fresh
                    AppConfig.saveOsmHazardsJson(ctx, hazardsToJsonString(fresh))
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    // ==================== HEADING-AWARE APPROACHING ALERT EVALUATION ====================

    fun findApproachingCamera(
        ctx: Context,
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        speedKmh: Int
    ): SpeedCameraAlert? {
        if (!AppConfig.isSpeedCamAlertsEnabled(ctx)) return null
        val all = getAllCameras(ctx)
        if (all.isEmpty()) return null

        val res = FloatArray(2)
        var bestCam: SpeedCamera? = null
        var bestDist = Float.MAX_VALUE
        val maxTriggerDist = if (speedKmh >= 70) 600f else 480f

        for (cam in all) {
            if (abs(cam.lat - lat) > 0.008 || abs(cam.lon - lon) > 0.008) continue
            Location.distanceBetween(lat, lon, cam.lat, cam.lon, res)
            val dist = res[0]
            if (dist > maxTriggerDist) continue

            if (speedKmh >= 6 && dist > 95f) {
                val bearingToCam = ((res[1] + 360f) % 360f)
                val carBrg = ((bearingDeg % 360f) + 360f) % 360f
                if (angleDiffDeg(carBrg, bearingToCam) > 68f) continue
            }

            if (dist < bestDist) {
                bestDist = dist
                bestCam = cam
            }
        }

        val chosen = bestCam ?: return null
        val over = speedKmh > (chosen.speedLimitKmh + 2)
        return SpeedCameraAlert(chosen, bestDist, over)
    }

    /**
     * Evaluates ALL enabled road radar layers (Speed Cams, RLVD, Checkposts, Speed Breakers,
     * Railway Crossings, Toll Plazas & Expressway Exits) and returns the highest-priority approaching alert.
     */
    fun findApproachingRoadAlert(
        ctx: Context,
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        speedKmh: Int
    ): RoadHazardAlert? {
        val all = getAllActiveHazards(ctx)
        if (all.isEmpty()) return null

        val res = FloatArray(2)
        var best: RoadHazardAlert? = null
        var bestScore = Int.MIN_VALUE

        for (hz in all) {
            val triggerDist = when (hz.type) {
                RoadHazardType.SPEED_CAM -> if (speedKmh >= 70) 600f else 480f
                RoadHazardType.TOLL -> if (speedKmh >= 60) 1900f else 1200f
                RoadHazardType.EXIT -> if (speedKmh >= 60) 1700f else 900f
                RoadHazardType.RLVD, RoadHazardType.CHECKPOST -> 320f
                RoadHazardType.RAILWAY -> 280f
                RoadHazardType.SPEED_BREAKER -> if (speedKmh >= 50) 210f else 155f
            }
            val bboxDeg = (triggerDist / 90_000.0).coerceAtLeast(0.004)
            if (abs(hz.lat - lat) > bboxDeg || abs(hz.lon - lon) > bboxDeg) continue

            Location.distanceBetween(lat, lon, hz.lat, hz.lon, res)
            val dist = res[0]
            if (dist > triggerDist) continue

            // Heading-aware filter when moving so behind/parallel side-road pins never spam
            val minDirectDist = when (hz.type) {
                RoadHazardType.SPEED_BREAKER -> 35f
                RoadHazardType.TOLL, RoadHazardType.EXIT -> 120f
                else -> 80f
            }
            if (speedKmh >= 6 && dist > minDirectDist) {
                val bearingToHz = ((res[1] + 360f) % 360f)
                val carBrg = ((bearingDeg % 360f) + 360f) % 360f
                val maxAngle = if (hz.type == RoadHazardType.TOLL || hz.type == RoadHazardType.EXIT) 55f else 66f
                if (angleDiffDeg(carBrg, bearingToHz) > maxAngle) continue
            }

            // Skip expressway exits when creeping in city traffic (< 35 km/h)
            if (hz.type == RoadHazardType.EXIT && speedKmh < 35) continue

            val urgent = when (hz.type) {
                RoadHazardType.SPEED_CAM -> speedKmh > (hz.speedLimitKmh + 2)
                RoadHazardType.SPEED_BREAKER -> speedKmh >= 35
                RoadHazardType.RLVD -> dist < 160f
                else -> false
            }
            val score = hz.type.priority * 10 + (if (urgent) 400 else 0) - (dist / 10f).toInt()
            if (score > bestScore) {
                bestScore = score
                best = RoadHazardAlert(hz, dist, urgent)
            }
        }
        return best
    }

    // ==================== AVERAGE SPEED ZONE (SECTION CONTROL) ====================

    fun findActiveAvgSpeedZone(lat: Double, lon: Double): AvgSpeedZone? {
        var best: AvgSpeedZone? = null
        var bestDist = Float.MAX_VALUE
        for (z in BUILT_IN_AVG_SPEED_ZONES) {
            val d = pointToSegmentMeters(lat, lon, z.startLat, z.startLon, z.endLat, z.endLon)
            if (d <= z.corridorRadiusMeters && d < bestDist) {
                bestDist = d
                best = z
            }
        }
        return best
    }

    private fun pointToSegmentMeters(
        pLat: Double, pLon: Double,
        aLat: Double, aLon: Double,
        bLat: Double, bLon: Double
    ): Float {
        val cosLat = cos(Math.toRadians((aLat + bLat) * 0.5))
        val mPerDegLat = 111_132.0
        val mPerDegLon = 111_320.0 * cosLat
        val px = (pLon - aLon) * mPerDegLon
        val py = (pLat - aLat) * mPerDegLat
        val bx = (bLon - aLon) * mPerDegLon
        val by = (bLat - aLat) * mPerDegLat
        val lenSq = bx * bx + by * by
        val t = if (lenSq <= 1e-6) 0.0 else ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
        val cx = t * bx
        val cy = t * by
        return hypot(px - cx, py - cy).toFloat()
    }

    // ==================== GEOJSON FOR MAPLIBRE GL ====================

    fun toGeoJsonString(ctx: Context, centerLat: Double, centerLon: Double): String =
        toAllRadarGeoJsonString(ctx, centerLat, centerLon)

    fun toAllRadarGeoJsonString(ctx: Context, centerLat: Double, centerLon: Double): String {
        val features = JSONArray()
        val all = getAllActiveHazards(ctx)
        for (hz in all) {
            if (abs(hz.lat - centerLat) > 0.45 || abs(hz.lon - centerLon) > 0.45) continue
            val color = if (hz.source == "CUSTOM" && hz.type == RoadHazardType.SPEED_CAM) {
                "#0ea5e9"
            } else {
                hz.type.colorHex
            }
            val badge = if (hz.type == RoadHazardType.SPEED_CAM && hz.speedLimitKmh > 0) {
                hz.speedLimitKmh.toString()
            } else {
                hz.type.badge
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(hz.lon).put(hz.lat))
                    })
                    put("properties", JSONObject().apply {
                        put("name", hz.name)
                        put("limit", hz.speedLimitKmh)
                        put("source", hz.source)
                        put("kind", hz.type.code)
                        put("badge", badge)
                        put("color", color)
                    })
                }
            )
        }
        return JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }.toString()
    }

    // ==================== SERIALIZATION HELPERS ====================

    private fun angleDiffDeg(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }

    private fun parseJsonList(raw: String, defaultSource: String): MutableList<SpeedCamera> {
        val out = mutableListOf<SpeedCamera>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val lat = o.optDouble("lat", Double.NaN)
                val lon = o.optDouble("lon", Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue
                out.add(
                    SpeedCamera(
                        id = o.optString("id", "${defaultSource}_$i"),
                        name = o.optString("name", "Speed Camera"),
                        lat = lat,
                        lon = lon,
                        speedLimitKmh = o.optInt("limit", 50),
                        source = o.optString("src", defaultSource)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun toJsonString(list: List<SpeedCamera>): String {
        val arr = JSONArray()
        for (c in list) {
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("lat", c.lat)
                put("lon", c.lon)
                put("limit", c.speedLimitKmh)
                put("src", c.source)
            })
        }
        return arr.toString()
    }

    private fun parseHazardJsonList(raw: String, defaultSource: String): MutableList<RoadHazard> {
        val out = mutableListOf<RoadHazard>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val lat = o.optDouble("lat", Double.NaN)
                val lon = o.optDouble("lon", Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue
                out.add(
                    RoadHazard(
                        id = o.optString("id", "${defaultSource}_h_$i"),
                        name = o.optString("name", "Road Hazard"),
                        lat = lat,
                        lon = lon,
                        type = RoadHazardType.fromCode(o.optString("type", "SPEED_BREAKER")),
                        speedLimitKmh = o.optInt("limit", 0),
                        source = o.optString("src", defaultSource)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun hazardsToJsonString(list: List<RoadHazard>): String {
        val arr = JSONArray()
        for (h in list) {
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("name", h.name)
                put("lat", h.lat)
                put("lon", h.lon)
                put("type", h.type.code)
                put("limit", h.speedLimitKmh)
                put("src", h.source)
            })
        }
        return arr.toString()
    }
}
