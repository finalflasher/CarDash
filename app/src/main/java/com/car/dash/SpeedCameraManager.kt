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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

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

/**
 * 3-Layer Hybrid India / Ghaziabad-NCR Speed Camera Engine:
 * 1. Built-in verified Ghaziabad (16 roads) + Delhi-Meerut Expressway / NH-9 + Delhi Ring/ORR/DND + Noida/Yamuna/EPE pack.
 * 2. Live OpenStreetMap Overpass API (`highway=speed_camera`) synced & cached locally around current GPS.
 * 3. User-pinned 1-tap custom cameras persisted on-device.
 */
object SpeedCameraManager {

    private var cachedCustom: MutableList<SpeedCamera>? = null
    private var cachedOsm: MutableList<SpeedCamera>? = null
    private var lastOsmFetchLat: Double = Double.NaN
    private var lastOsmFetchLon: Double = Double.NaN
    private var lastOsmFetchMs: Long = 0L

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
            .header("User-Agent", "VektorCarDash/3.5")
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
                    val spd = Regex("(\\d{2,3})").find(maxSpdRaw)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 60
                    val name = tags?.optString("name").orEmpty().ifBlank { "OSM Speed Camera" }
                    // Skip if already within 45m of a built-in camera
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
     * Finds the closest speed camera ahead of the vehicle within 520m.
     * Heading-aware when moving > 6 km/h so cameras behind you don't spam alerts.
     */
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
            // Fast bounding-box reject (~0.008 deg ≈ 880m)
            if (abs(cam.lat - lat) > 0.008 || abs(cam.lon - lon) > 0.008) continue
            Location.distanceBetween(lat, lon, cam.lat, cam.lon, res)
            val dist = res[0]
            if (dist > maxTriggerDist) continue

            if (speedKmh >= 6 && dist > 95f) {
                val bearingToCam = ((res[1] + 360f) % 360f)
                val carBrg = ((bearingDeg % 360f) + 360f) % 360f
                val diff = angleDiffDeg(carBrg, bearingToCam)
                if (diff > 68f) continue // behind or perpendicular side road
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

    fun toGeoJsonString(ctx: Context, centerLat: Double, centerLon: Double): String {
        val features = JSONArray()
        val all = getAllCameras(ctx)
        for (cam in all) {
            if (abs(cam.lat - centerLat) > 0.45 || abs(cam.lon - centerLon) > 0.45) continue
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(cam.lon).put(cam.lat))
                    })
                    put("properties", JSONObject().apply {
                        put("name", cam.name)
                        put("limit", cam.speedLimitKmh)
                        put("source", cam.source)
                    })
                }
            )
        }
        return JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }.toString()
    }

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
}
