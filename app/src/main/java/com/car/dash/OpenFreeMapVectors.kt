package com.car.dash

import android.content.Context
import android.util.Log
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.math.*

data class LiteVectorRoad(
    val name: String,
    val tier: Int, // 3=highway/trunk, 2=primary/secondary, 1=tertiary, 0=residential/other
    val pts: List<Pair<Double, Double>>,
    val hash: Int
)

data class LiteVectorPlace(
    val name: String,
    val kind: Int, // 2=city/town/suburb, 1=neighbourhood/locality, 0=poi
    val lat: Double,
    val lon: Double
)

/**
 * Fast, zero-dependency OpenFreeMap (Cloudflare CDN) Mapbox Vector Tile (.pbf) fetcher & decoder.
 * Replaces flaky public Overpass endpoints for highway/city roads & place labels.
 */
object OpenFreeMapVectors {
    private const val TAG = "VektorMap"
    private const val TILEJSON_URL = "https://tiles.openfreemap.org/planet"
    private const val FALLBACK_TILE_TEMPLATE = "https://tiles.openfreemap.org/planet/20261220_080001_pt/{z}/{x}/{y}.pbf"
    private const val MAX_DISK_TILES = 72

    @Volatile private var tileTemplate: String? = null
    @Volatile private var tileJsonFetchedMs: Long = 0L

    private fun resolveTileTemplate(): String {
        val cached = tileTemplate
        val now = System.currentTimeMillis()
        if (!cached.isNullOrBlank() && (now - tileJsonFetchedMs) < 3_600_000L) return cached
        try {
            val req = Request.Builder()
                .url(TILEJSON_URL)
                .header("User-Agent", "VektorCarDash/10.5")
                .build()
            TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (!body.isNullOrBlank()) {
                        val tiles = JSONObject(body).optJSONArray("tiles")
                        val tpl = tiles?.optString(0)?.trim()
                        if (!tpl.isNullOrBlank() && tpl.contains("{z}")) {
                            tileTemplate = tpl
                            tileJsonFetchedMs = now
                            return tpl
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "OFM TileJSON fallback: ${e.message}")
        }
        return cached ?: FALLBACK_TILE_TEMPLATE
    }

    private fun latLonToTile(lat: Double, lon: Double, z: Int): Pair<Int, Int> {
        val n = (1 shl z).toDouble()
        val x = floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, (1 shl z) - 1)
        val latRad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt().coerceIn(0, (1 shl z) - 1)
        return x to y
    }

    private fun tilePixelToLatLon(z: Int, tx: Int, ty: Int, px: Int, py: Int, extent: Int): Pair<Double, Double> {
        val n = (1 shl z).toDouble()
        val fx = tx.toDouble() + px.toDouble() / extent.toDouble()
        val fy = ty.toDouble() + py.toDouble() / extent.toDouble()
        val lon = fx / n * 360.0 - 180.0
        val latRad = atan(sinh(PI * (1.0 - 2.0 * fy / n)))
        val lat = Math.toDegrees(latRad)
        return lat to lon
    }

    private fun tileCacheDir(ctx: Context): File =
        File(ctx.cacheDir, "ofm_mvt_v1").apply { if (!exists()) mkdirs() }

    private fun pruneDiskCache(dir: File) {
        try {
            val files = dir.listFiles() ?: return
            if (files.size <= MAX_DISK_TILES) return
            files.sortBy { it.lastModified() }
            val drop = files.size - MAX_DISK_TILES
            for (i in 0 until drop) {
                runCatching { files[i].delete() }
            }
        } catch (_: Exception) {}
    }

    private fun fetchTileBytes(ctx: Context, tpl: String, z: Int, x: Int, y: Int): ByteArray? {
        val dir = tileCacheDir(ctx)
        val cacheFile = File(dir, "${z}_${x}_${y}.pbf")
        if (cacheFile.exists() && cacheFile.length() > 64L) {
            return try { cacheFile.readBytes() } catch (_: Exception) { null }
        }
        val url = tpl
            .replace("{z}", z.toString())
            .replace("{x}", x.toString())
            .replace("{y}", y.toString())
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "VektorCarDash/10.5")
                .build()
            TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.bytes() ?: return null
                if (raw.size < 32) return null
                val data = if (raw.size >= 2 && (raw[0].toInt() and 0xFF) == 0x1F && (raw[1].toInt() and 0xFF) == 0x8B) {
                    GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
                } else {
                    raw
                }
                try {
                    cacheFile.writeBytes(data)
                    pruneDiskCache(dir)
                } catch (_: Exception) {}
                data
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches a 3x3 OpenFreeMap MVT tile grid around (lat, lon) for the given zoomBucket:
     * - bucket 2 (Zoom Out / Overview): z=11 (~55 km span) -> highways + all cities/towns/suburbs
     * - bucket 1 (Far): z=12 (~28 km span) -> arterials + suburbs/sectors
     * - bucket 0 (Close / Medium): z=13 (~14 km span) -> all local streets + colonies/sectors
     */
    fun fetchVectors(ctx: Context, lat: Double, lon: Double, zoomBucket: Int): Pair<List<LiteVectorRoad>, List<LiteVectorPlace>> {
        val z = when (zoomBucket) {
            2 -> 11
            1 -> 12
            else -> 13
        }
        val tpl = resolveTileTemplate()
        val (cx, cy) = latLonToTile(lat, lon, z)
        val maxTile = (1 shl z) - 1
        val coords = ArrayList<Pair<Int, Int>>(9)
        for (dy in -1..1) {
            for (dx in -1..1) {
                val tx = (cx + dx).coerceIn(0, maxTile)
                val ty = (cy + dy).coerceIn(0, maxTile)
                coords.add(tx to ty)
            }
        }

        val allRoads = ArrayList<LiteVectorRoad>(600)
        val allPlaces = ArrayList<LiteVectorPlace>(240)
        val seenPlaces = HashSet<String>(240)
        val lock = Any()
        val latch = CountDownLatch(coords.size)

        for ((tx, ty) in coords) {
            Thread {
                try {
                    val bytes = fetchTileBytes(ctx, tpl, z, tx, ty)
                    if (bytes != null) {
                        val (r, p) = decodeMvtTile(bytes, z, tx, ty, zoomBucket)
                        synchronized(lock) {
                            allRoads.addAll(r)
                            for (pl in p) {
                                val k = pl.name.trim().lowercase()
                                if (k.isNotEmpty() && seenPlaces.add(k)) {
                                    allPlaces.add(pl)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }.start()
        }

        try {
            latch.await(6500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}

        allRoads.sortBy { it.tier }
        allPlaces.sortByDescending { it.kind }
        // Cap roads so Canvas stays locked at 60 FPS on Android 9 headunits
        val roadCap = when (zoomBucket) { 2 -> 420; 1 -> 520; else -> 680 }
        val finalRoads = if (allRoads.size > roadCap) allRoads.takeLast(roadCap) else allRoads
        Log.d(TAG, "OFM z=$z b=$zoomBucket -> roads=${finalRoads.size}, places=${allPlaces.size}")
        return finalRoads to allPlaces
    }

    // ---- Lightweight Pure-Kotlin MVT v2 Protobuf Decoder ----

    private class PbReader(val buf: ByteArray, var pos: Int = 0, val end: Int = buf.size) {
        fun hasMore(): Boolean = pos < end

        fun readVarint(): Long {
            var res = 0L
            var shift = 0
            while (pos < end) {
                val b = buf[pos++].toInt() and 0xFF
                res = res or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return res
                shift += 7
                if (shift > 63) break
            }
            return res
        }

        fun readBytesSlice(): Pair<Int, Int> {
            val len = readVarint().toInt().coerceAtLeast(0)
            val start = pos
            pos = (pos + len).coerceAtMost(end)
            return start to pos
        }

        fun readString(): String {
            val (s, e) = readBytesSlice()
            return String(buf, s, (e - s).coerceAtLeast(0), Charsets.UTF_8)
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(end)
                2 -> readBytesSlice()
                5 -> pos = (pos + 4).coerceAtMost(end)
                else -> pos = end
            }
        }
    }

    private fun zigzag(v: Int): Int = (v ushr 1) xor -(v and 1)

    private fun decodeMvtTile(
        data: ByteArray,
        z: Int,
        tx: Int,
        ty: Int,
        zoomBucket: Int
    ): Pair<List<LiteVectorRoad>, List<LiteVectorPlace>> {
        val roads = ArrayList<LiteVectorRoad>(128)
        val places = ArrayList<LiteVectorPlace>(48)
        val root = PbReader(data)

        while (root.hasMore()) {
            val tag = root.readVarint().toInt()
            val field = tag ushr 3
            val wt = tag and 7
            if (field == 3 && wt == 2) {
                val (ls, le) = root.readBytesSlice()
                decodeLayer(data, ls, le, z, tx, ty, zoomBucket, roads, places)
            } else {
                root.skip(wt)
            }
        }
        return roads to places
    }

    private fun decodeLayer(
        buf: ByteArray,
        start: Int,
        end: Int,
        z: Int,
        tx: Int,
        ty: Int,
        zoomBucket: Int,
        outRoads: MutableList<LiteVectorRoad>,
        outPlaces: MutableList<LiteVectorPlace>
    ) {
        val r = PbReader(buf, start, end)
        var layerName = ""
        var extent = 4096
        val keys = ArrayList<String>(32)
        val vals = ArrayList<String>(64)
        val featureSlices = ArrayList<Pair<Int, Int>>(64)

        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            val field = tag ushr 3
            val wt = tag and 7
            when {
                field == 1 && wt == 2 -> layerName = r.readString()
                field == 2 && wt == 2 -> featureSlices.add(r.readBytesSlice())
                field == 3 && wt == 2 -> keys.add(r.readString())
                field == 4 && wt == 2 -> {
                    val (vs, ve) = r.readBytesSlice()
                    val vr = PbReader(buf, vs, ve)
                    var sval = ""
                    while (vr.hasMore()) {
                        val vt = vr.readVarint().toInt()
                        val vf = vt ushr 3
                        val vwt = vt and 7
                        when {
                            vf == 1 && vwt == 2 -> sval = vr.readString()
                            (vf == 4 || vf == 5) && vwt == 0 -> sval = vr.readVarint().toString()
                            else -> vr.skip(vwt)
                        }
                    }
                    vals.add(sval)
                }
                field == 5 && wt == 0 -> extent = r.readVarint().toInt().coerceAtLeast(256)
                else -> r.skip(wt)
            }
        }

        val isPlace = layerName == "place"
        val isRoad = layerName == "transportation" || layerName == "transportation_name"
        if (!isPlace && !isRoad) return

        // Pre-index useful key IDs for O(1) lookup
        val kNameEn = keys.indexOf("name:en")
        val kNameLatin = keys.indexOf("name:latin")
        val kNameInt = keys.indexOf("name_int")
        val kName = keys.indexOf("name")
        val kClass = keys.indexOf("class")
        val kRef = keys.indexOf("ref")

        for (idx in featureSlices.indices) {
            val (fs, fe) = featureSlices[idx]
            val fr = PbReader(buf, fs, fe)
            var geomType = 0
            var tagsSlice: Pair<Int, Int>? = null
            var geomSlice: Pair<Int, Int>? = null
            var featId = idx.toLong()

            while (fr.hasMore()) {
                val tag = fr.readVarint().toInt()
                val field = tag ushr 3
                val wt = tag and 7
                when {
                    field == 1 && wt == 0 -> featId = fr.readVarint()
                    field == 2 && wt == 2 -> tagsSlice = fr.readBytesSlice()
                    field == 3 && wt == 0 -> geomType = fr.readVarint().toInt()
                    field == 4 && wt == 2 -> geomSlice = fr.readBytesSlice()
                    else -> fr.skip(wt)
                }
            }
            val gs = geomSlice ?: continue

            var nameEn = ""
            var nameLatin = ""
            var nameInt = ""
            var nameRaw = ""
            var cls = ""
            var refStr = ""

            if (tagsSlice != null) {
                val tr = PbReader(buf, tagsSlice.first, tagsSlice.second)
                while (tr.hasMore()) {
                    val ki = tr.readVarint().toInt()
                    if (!tr.hasMore()) break
                    val vi = tr.readVarint().toInt()
                    val v = if (vi in vals.indices) vals[vi] else ""
                    when (ki) {
                        kNameEn -> nameEn = v
                        kNameLatin -> nameLatin = v
                        kNameInt -> nameInt = v
                        kName -> nameRaw = v
                        kClass -> cls = v
                        kRef -> refStr = v
                    }
                }
            }

            if (isPlace && geomType == 1) {
                val label = when {
                    nameEn.isNotBlank() -> nameEn
                    nameLatin.isNotBlank() -> nameLatin
                    nameInt.isNotBlank() -> nameInt
                    else -> nameRaw
                }.trim()
                if (label.isBlank() || label.length > 36) continue
                val kind = when (cls) {
                    "city", "town", "suburb", "state" -> 2
                    "quarter", "neighbourhood", "village", "hamlet", "isolated_dwelling" -> 1
                    else -> if (zoomBucket == 2) continue else 1
                }
                val pt = decodeFirstPoint(buf, gs.first, gs.second, z, tx, ty, extent) ?: continue
                outPlaces.add(LiteVectorPlace(label, kind, pt.first, pt.second))
            } else if (isRoad && geomType == 2) {
                val tier = when (cls) {
                    "motorway", "trunk" -> 3
                    "primary", "secondary" -> 2
                    "tertiary" -> 1
                    "minor", "service", "track", "street" -> 0
                    else -> continue
                }
                if (zoomBucket == 2 && tier < 2) continue
                if (zoomBucket == 1 && tier < 1) continue
                val rName = when {
                    nameEn.isNotBlank() -> nameEn
                    nameLatin.isNotBlank() -> nameLatin
                    nameRaw.isNotBlank() -> nameRaw
                    refStr.isNotBlank() -> refStr
                    else -> ""
                }.trim()
                val lines = decodeLineStrings(buf, gs.first, gs.second, z, tx, ty, extent)
                for (pts in lines) {
                    if (pts.size >= 2) {
                        outRoads.add(LiteVectorRoad(rName, tier, pts, (featId xor (tx.toLong() shl 16) xor ty.toLong()).hashCode()))
                    }
                }
            }
        }
    }

    private fun decodeFirstPoint(
        buf: ByteArray,
        start: Int,
        end: Int,
        z: Int,
        tx: Int,
        ty: Int,
        extent: Int
    ): Pair<Double, Double>? {
        val gr = PbReader(buf, start, end)
        if (!gr.hasMore()) return null
        val cmdInt = gr.readVarint().toInt()
        val cmd = cmdInt and 0x7
        val count = cmdInt ushr 3
        if (cmd != 1 || count < 1 || !gr.hasMore()) return null
        val dx = zigzag(gr.readVarint().toInt())
        if (!gr.hasMore()) return null
        val dy = zigzag(gr.readVarint().toInt())
        return tilePixelToLatLon(z, tx, ty, dx, dy, extent)
    }

    private fun decodeLineStrings(
        buf: ByteArray,
        start: Int,
        end: Int,
        z: Int,
        tx: Int,
        ty: Int,
        extent: Int
    ): List<List<Pair<Double, Double>>> {
        val gr = PbReader(buf, start, end)
        val lines = ArrayList<List<Pair<Double, Double>>>(2)
        var cur: ArrayList<Pair<Double, Double>>? = null
        var cx = 0
        var cy = 0

        while (gr.hasMore()) {
            val cmdInt = gr.readVarint().toInt()
            val cmd = cmdInt and 0x7
            val count = cmdInt ushr 3
            when (cmd) {
                1 -> { // MoveTo
                    for (i in 0 until count) {
                        if (!gr.hasMore()) break
                        cx += zigzag(gr.readVarint().toInt())
                        if (!gr.hasMore()) break
                        cy += zigzag(gr.readVarint().toInt())
                        cur?.let { if (it.size >= 2) lines.add(it) }
                        cur = ArrayList<Pair<Double, Double>>(8).apply {
                            add(tilePixelToLatLon(z, tx, ty, cx, cy, extent))
                        }
                    }
                }
                2 -> { // LineTo
                    for (i in 0 until count) {
                        if (!gr.hasMore()) break
                        cx += zigzag(gr.readVarint().toInt())
                        if (!gr.hasMore()) break
                        cy += zigzag(gr.readVarint().toInt())
                        cur?.add(tilePixelToLatLon(z, tx, ty, cx, cy, extent))
                    }
                }
                7 -> { // ClosePath
                    cur?.firstOrNull()?.let { cur?.add(it) }
                }
                else -> break
            }
        }
        cur?.let { if (it.size >= 2) lines.add(it) }
        return lines
    }
}
