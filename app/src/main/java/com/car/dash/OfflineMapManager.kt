package com.car.dash

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

data class OfflineRegion(
    val id: String,
    val name: String,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
    val tileCount: Int,
    val sizeBytes: Long
)

object OfflineMapManager {
    private fun tilesRoot(ctx: Context): File =
        File(ctx.filesDir, "offline_tiles").apply { if (!exists()) mkdirs() }

    private fun regionsFile(ctx: Context): File =
        File(tilesRoot(ctx), "regions.json")

    private fun cachedRoutesFile(ctx: Context): File =
        File(tilesRoot(ctx), "cached_routes.json")

    fun tileFile(ctx: Context, z: Int, x: Int, y: Int): File =
        File(File(File(tilesRoot(ctx), "$z"), "$x"), "$y.png")

    fun getFreeBytes(ctx: Context): Long =
        try { StatFs(ctx.filesDir.absolutePath).availableBytes } catch (_: Exception) { 0L }

    fun getTotalTilesBytes(ctx: Context): Long {
        var total = 0L
        tilesRoot(ctx).walkTopDown().forEach { if (it.isFile && it.name.endsWith(".png")) total += it.length() }
        return total
    }

    fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(Locale.US, "%.1f MB", mb)
    }

    fun lonToTileX(lon: Double, z: Int): Int {
        val n = (1 shl z).toDouble()
        return floor(((lon + 180.0) / 360.0) * n).toInt().coerceIn(0, (1 shl z) - 1)
    }

    fun latToTileY(lat: Double, z: Int): Int {
        val n = (1 shl z).toDouble()
        val rad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return floor((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n).toInt().coerceIn(0, (1 shl z) - 1)
    }

    fun estimateTileCount(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, minZ: Int = 11, maxZ: Int = 15): Int {
        var total = 0
        for (z in minZ..maxZ) {
            val x1 = lonToTileX(minLon, z)
            val x2 = lonToTileX(maxLon, z)
            val y1 = latToTileY(maxLat, z)
            val y2 = latToTileY(minLat, z)
            total += ((kotlin.math.abs(x2 - x1) + 1) * (kotlin.math.abs(y2 - y1) + 1))
        }
        return total
    }

    fun estimateBytes(tileCount: Int): Long = tileCount.toLong() * 24_576L // ~24 KB avg per OSM tile

    suspend fun downloadRegion(
        ctx: Context,
        name: String,
        minLat: Double,
        minLon: Double,
        maxLat: Double,
        maxLon: Double,
        minZ: Int = 11,
        maxZ: Int = 15,
        onProgress: (done: Int, total: Int) -> Unit
    ): OfflineRegion? = withContext(Dispatchers.IO) {
        val coords = ArrayList<Triple<Int, Int, Int>>()
        for (z in minZ..maxZ) {
            val x1 = minOf(lonToTileX(minLon, z), lonToTileX(maxLon, z))
            val x2 = maxOf(lonToTileX(minLon, z), lonToTileX(maxLon, z))
            val y1 = minOf(latToTileY(maxLat, z), latToTileY(minLat, z))
            val y2 = maxOf(latToTileY(maxLat, z), latToTileY(minLat, z))
            for (x in x1..x2) {
                for (y in y1..y2) {
                    coords.add(Triple(z, x, y))
                    if (coords.size >= 1600) break
                }
                if (coords.size >= 1600) break
            }
            if (coords.size >= 1600) break
        }
        val total = coords.size
        if (total == 0) return@withContext null
        var done = 0
        var bytesSaved = 0L
        for ((z, x, y) in coords) {
            if (!coroutineContext.isActive) break
            val f = tileFile(ctx, z, x, y)
            if (f.exists() && f.length() > 512L) {
                bytesSaved += f.length()
                done++
                if (done % 10 == 0 || done == total) onProgress(done, total)
                continue
            }
            try {
                f.parentFile?.mkdirs()
                val url = "https://tile.openstreetmap.org/$z/$x/$y.png"
                val req = Request.Builder().url(url).header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)").build()
                TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val b = resp.body?.bytes()
                        if (b != null && b.size > 512) {
                            f.writeBytes(b)
                            bytesSaved += b.size
                        }
                    }
                }
            } catch (_: Exception) {}
            done++
            if (done % 6 == 0 || done == total) onProgress(done, total)
        }
        val reg = OfflineRegion(
            id = "reg_${System.currentTimeMillis()}",
            name = name,
            minLat = minLat,
            minLon = minLon,
            maxLat = maxLat,
            maxLon = maxLon,
            tileCount = done,
            sizeBytes = bytesSaved
        )
        saveRegionMeta(ctx, reg)
        reg
    }

    @Synchronized
    fun listRegions(ctx: Context): List<OfflineRegion> {
        val f = regionsFile(ctx)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                OfflineRegion(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    minLat = o.optDouble("minLat"),
                    minLon = o.optDouble("minLon"),
                    maxLat = o.optDouble("maxLat"),
                    maxLon = o.optDouble("maxLon"),
                    tileCount = o.optInt("tileCount"),
                    sizeBytes = o.optLong("sizeBytes")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun saveRegionMeta(ctx: Context, reg: OfflineRegion) {
        val f = regionsFile(ctx)
        val arr = try { if (f.exists()) JSONArray(f.readText()) else JSONArray() } catch (_: Exception) { JSONArray() }
        arr.put(JSONObject().apply {
            put("id", reg.id)
            put("name", reg.name)
            put("minLat", reg.minLat)
            put("minLon", reg.minLon)
            put("maxLat", reg.maxLat)
            put("maxLon", reg.maxLon)
            put("tileCount", reg.tileCount)
            put("sizeBytes", reg.sizeBytes)
        })
        f.writeText(arr.toString())
    }

    @Synchronized
    fun clearAllOfflineMaps(ctx: Context) {
        tilesRoot(ctx).deleteRecursively()
        tilesRoot(ctx)
    }

    // Cache fetched road routes so navigation continues offline even when signal drops
    @Synchronized
    fun cacheRouteJson(ctx: Context, originLat: Double, originLon: Double, destLat: Double, destLon: Double, destName: String, distKm: Double, durMin: Int, summary: String, pts: List<Pair<Double, Double>>) {
        if (pts.size < 3) return
        try {
            val f = cachedRoutesFile(ctx)
            val arr = try { if (f.exists()) JSONArray(f.readText()) else JSONArray() } catch (_: Exception) { JSONArray() }
            val step = (pts.size / 160).coerceAtLeast(1)
            val ptsArr = JSONArray()
            for (i in pts.indices step step) {
                ptsArr.put(JSONArray().apply { put(pts[i].first); put(pts[i].second) })
            }
            ptsArr.put(JSONArray().apply { put(pts.last().first); put(pts.last().second) })
            val newArr = JSONArray()
            newArr.put(JSONObject().apply {
                put("oLat", originLat); put("oLon", originLon)
                put("dLat", destLat); put("dLon", destLon)
                put("destName", destName); put("distKm", distKm)
                put("durMin", durMin); put("summary", summary)
                put("pts", ptsArr)
            })
            for (i in 0 until minOf(arr.length(), 24)) newArr.put(arr.get(i))
            f.writeText(newArr.toString())
        } catch (_: Exception) {}
    }

    @Synchronized
    fun findCachedOfflineRoute(ctx: Context, originLat: Double, originLon: Double, destLat: Double, destLon: Double): JSONObject? {
        val f = cachedRoutesFile(ctx)
        if (!f.exists()) return null
        return try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val dO = kotlin.math.hypot(o.optDouble("oLat") - originLat, o.optDouble("oLon") - originLon)
                val dD = kotlin.math.hypot(o.optDouble("dLat") - destLat, o.optDouble("dLon") - destLon)
                if (dO < 0.045 && dD < 0.045) return o // ~5 km tolerance
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
