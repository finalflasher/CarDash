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

data class LiteVectorPoly(
    val kind: Int, // 0=landuse/sector block, 1=park/green, 2=water, 3=2D building footprint
    val pts: List<Pair<Double, Double>>
)

data class OfmVectorBundle(
    val roads: List<LiteVectorRoad>,
    val places: List<LiteVectorPlace>,
    val polys: List<LiteVectorPoly>
)

/**
 * Fast, zero-dependency OpenFreeMap (Cloudflare CDN) Mapbox Vector Tile (.pbf) fetcher & decoder.
 * Decodes distance-prioritized roads, flat 2D building/landuse/park/water blocks, and place labels.
 */
object OpenFreeMapVectors {
    private const val TAG = "VektorMap"
    private const val TILEJSON_URL = "https://tiles.openfreemap.org/planet"
    private const val FALLBACK_TILE_TEMPLATE = "https://tiles.openfreemap.org/planet/20261220_080001_pt/{z}/{x}/{y}.pbf"
    private const val MAX_DISK_TILES = 96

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
        File(ctx.cacheDir, "ofm_mvt_v2").apply { if (!exists()) mkdirs() }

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

    private fun sqDistDeg(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLat = aLat - bLat
        val dLon = aLon - bLon
        return dLat * dLat + dLon * dLon
    }

    /**
     * Fetches distance-prioritized OpenFreeMap MVT tiles around (lat, lon):
     * - bucket 2 (Zoom Out / Overview): z=11 3x3 -> highways/arterials + all cities/towns/suburbs + water/parks
     * - bucket 1 (Far): z=12 3x3 -> arterials/tertiary + suburbs/sectors + landuse/parks/water
     * - bucket 0 (Close / Medium): z=14 3x3 -> ALL local streets + flat 2D building footprints + parks/water + z=13 center places
     */
    fun fetchVectors(ctx: Context, lat: Double, lon: Double, zoomBucket: Int): OfmVectorBundle {
        val z = when (zoomBucket) {
            2 -> 11
            1 -> 12
            else -> 14
        }
        val tpl = resolveTileTemplate()
        val (cx, cy) = latLonToTile(lat, lon, z)
        val maxTile = (1 shl z) - 1
        val jobs = ArrayList<Triple<Int, Int, Int>>(10)
        for (dy in -1..1) {
            for (dx in -1..1) {
                val tx = (cx + dx).coerceIn(0, maxTile)
                val ty = (cy + dy).coerceAtMost(maxTile).coerceAtLeast(0)
                jobs.add(Triple(z, tx, ty))
            }
        }
        // For bucket 0 (z=14), also pull center z=12 tile for broader surrounding locality labels
        if (zoomBucket == 0) {
            val (px, py) = latLonToTile(lat, lon, 12)
            jobs.add(Triple(12, px, py))
        }

        val allRoads = ArrayList<LiteVectorRoad>(2000)
        val allPlaces = ArrayList<LiteVectorPlace>(260)
        val allPolys = ArrayList<LiteVectorPoly>(600)
        val seenPlaces = HashSet<String>(260)
        val lock = Any()
        val latch = CountDownLatch(jobs.size)

        for ((tz, tx, ty) in jobs) {
            Thread {
                try {
                    val bytes = fetchTileBytes(ctx, tpl, tz, tx, ty)
                    if (bytes != null) {
                        val placesOnly = (zoomBucket == 0 && tz == 12)
                        val bundle = decodeMvtTile(bytes, tz, tx, ty, zoomBucket, placesOnly)
                        synchronized(lock) {
                            if (!placesOnly) {
                                allRoads.addAll(bundle.roads)
                                allPolys.addAll(bundle.polys)
                            }
                            for (pl in bundle.places) {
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
            latch.await(7000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}

        // Distance-prioritize roads around (lat, lon) so nearby streets NEVER get dropped by distant tiles!
        val maxRoadDegSq = when (zoomBucket) {
            2 -> 0.35 * 0.35
            1 -> 0.14 * 0.14
            else -> 0.038 * 0.038
        }
        val roadCap = when (zoomBucket) { 2 -> 750; 1 -> 900; else -> 1150 }
        val scoredRoads = ArrayList<Pair<Double, LiteVectorRoad>>(allRoads.size)
        for (rd in allRoads) {
            val mid = rd.pts[rd.pts.size / 2]
            val d2 = sqDistDeg(lat, lon, mid.first, mid.second)
            if (d2 <= maxRoadDegSq) {
                // Give highways/arterials a priority boost while staying anchored near (lat, lon)
                val weight = when (rd.tier) {
                    3 -> d2 * 0.25
                    2 -> d2 * 0.55
                    1 -> d2 * 0.85
                    else -> d2
                }
                scoredRoads.add(weight to rd)
            }
        }
        scoredRoads.sortBy { it.first }
        val finalRoads = ArrayList<LiteVectorRoad>(minOf(roadCap, scoredRoads.size))
        for (i in 0 until minOf(roadCap, scoredRoads.size)) {
            finalRoads.add(scoredRoads[i].second)
        }
        // Draw lower-tier streets first, highways cleanly on top
        finalRoads.sortBy { it.tier }

        // Distance-prioritize 2D building/landuse/park/water blocks around (lat, lon)
        val polyCap = when (zoomBucket) { 2 -> 240; 1 -> 320; else -> 450 }
        val maxPolyDegSq = when (zoomBucket) {
            2 -> 0.30 * 0.30
            1 -> 0.12 * 0.12
            else -> 0.028 * 0.028
        }
        val scoredPolys = ArrayList<Pair<Double, LiteVectorPoly>>(allPolys.size)
        for (pl in allPolys) {
            val p0 = pl.pts[0]
            val d2 = sqDistDeg(lat, lon, p0.first, p0.second)
            if (d2 <= maxPolyDegSq) {
                scoredPolys.add(d2 to pl)
            }
        }
        scoredPolys.sortBy { it.first }
        val finalPolys = ArrayList<LiteVectorPoly>(minOf(polyCap, scoredPolys.size))
        for (i in 0 until minOf(polyCap, scoredPolys.size)) {
            finalPolys.add(scoredPolys[i].second)
        }
        // Draw landuse (0) -> parks (1) -> water (2) -> 2D buildings (3) on top
        finalPolys.sortBy { it.kind }

        allPlaces.sortByDescending { it.kind }
        Log.d(TAG, "OFM z=$z b=$zoomBucket -> roads=${finalRoads.size}/${allRoads.size}, polys=${finalPolys.size}/${allPolys.size}, places=${allPlaces.size}")
        return OfmVectorBundle(finalRoads, allPlaces, finalPolys)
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
        zoomBucket: Int,
        placesOnly: Boolean
    ): OfmVectorBundle {
        val roads = ArrayList<LiteVectorRoad>(256)
        val places = ArrayList<LiteVectorPlace>(48)
        val polys = ArrayList<LiteVectorPoly>(128)
        val root = PbReader(data)

        while (root.hasMore()) {
            val tag = root.readVarint().toInt()
            val field = tag ushr 3
            val wt = tag and 7
            if (field == 3 && wt == 2) {
                val (ls, le) = root.readBytesSlice()
                decodeLayer(data, ls, le, z, tx, ty, zoomBucket, placesOnly, roads, places, polys)
            } else {
                root.skip(wt)
            }
        }
        return OfmVectorBundle(roads, places, polys)
    }

    private fun decodeLayer(
        buf: ByteArray,
        start: Int,
        end: Int,
        z: Int,
        tx: Int,
        ty: Int,
        zoomBucket: Int,
        placesOnly: Boolean,
        outRoads: MutableList<LiteVectorRoad>,
        outPlaces: MutableList<LiteVectorPlace>,
        outPolys: MutableList<LiteVectorPoly>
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
        val isPoi = !placesOnly && zoomBucket == 0 && layerName == "poi"
        val isRoad = !placesOnly && (layerName == "transportation" || layerName == "transportation_name")
        val isPoly = !placesOnly && (layerName == "building" || layerName == "landuse" || layerName == "landcover" || layerName == "park" || layerName == "water")
        if (!isPlace && !isPoi && !isRoad && !isPoly) return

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

            if (isPoi && geomType == 1) {
                val label = when {
                    nameEn.isNotBlank() -> nameEn
                    nameLatin.isNotBlank() -> nameLatin
                    nameInt.isNotBlank() -> nameInt
                    else -> nameRaw
                }.trim()
                if (label.length in 2..30) {
                    val pt = decodeFirstPoint(buf, gs.first, gs.second, z, tx, ty, extent)
                    if (pt != null) outPlaces.add(LiteVectorPlace(label, 0, pt.first, pt.second))
                }
            } else if (isPlace && geomType == 1) {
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
            } else if (isPoly && geomType == 3) {
                val polyKind = when (layerName) {
                    "building" -> if (zoomBucket == 0) 3 else continue
                    "water" -> 2
                    "park" -> 1
                    "landcover" -> if (cls == "grass" || cls == "wood" || cls == "wetland") 1 else continue
                    "landuse" -> when (cls) {
                        "park", "cemetery", "stadium", "pitch", "village_green", "recreation_ground", "garden", "golf_course" -> 1
                        "residential", "commercial", "retail", "industrial", "hospital", "school", "university", "neighbourhood", "suburb", "quarter", "railway", "military", "construction" -> 0
                        else -> continue
                    }
                    else -> continue
                }
                val rings = decodePolygons(buf, gs.first, gs.second, z, tx, ty, extent, maxRings = if (polyKind == 3) 260 else 48)
                for (pts in rings) {
                    outPolys.add(LiteVectorPoly(polyKind, pts))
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
        val lines = ArrayList<List<Pair<Double, Double>>>(4)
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

    private fun decodePolygons(
        buf: ByteArray,
        start: Int,
        end: Int,
        z: Int,
        tx: Int,
        ty: Int,
        extent: Int,
        maxRings: Int
    ): List<List<Pair<Double, Double>>> {
        val gr = PbReader(buf, start, end)
        val rings = ArrayList<List<Pair<Double, Double>>>(8)
        var cur: ArrayList<Pair<Double, Double>>? = null
        var cx = 0
        var cy = 0

        while (gr.hasMore() && rings.size < maxRings) {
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
                    cur?.let {
                        if (it.size >= 3) rings.add(it)
                    }
                    cur = null
                }
                else -> break
            }
        }
        return rings
    }
}
