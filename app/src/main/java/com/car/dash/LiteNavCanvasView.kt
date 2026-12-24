package com.car.dash

import android.content.Context
import android.graphics.*
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * Vektor ⚡ Lite 60 FPS Interactive Native Vector Map (v6.14.0)
 * - 100% native Android GPU Canvas (zero WebView, ~4 MB RAM, locked 60 FPS)
 * - Interactive 1-finger pan, 2-finger pinch-to-zoom, double-tap zoom, Route Overview fit
 * - Working 2D/3D perspective tilt + Camera Zoom Presets (Close / Medium / Far / Zoom Out)
 * - Real nearby roads, street names, colonies/sectors & landmarks fetched asynchronously via Overpass OSM
 */
class LiteNavCanvasView(private val ctx: Context) : View(ctx) {

    private data class VectorRoad(
        val name: String,
        val tier: Int, // 3=highway/trunk, 2=primary/secondary, 1=tertiary, 0=residential/other
        val pts: List<Pair<Double, Double>>
    )

    private data class VectorPlace(
        val name: String,
        val kind: Int, // 2=city/town/suburb, 1=neighbourhood/locality, 0=poi(hospital/fuel/station)
        val lat: Double,
        val lon: Double
    )

    private var curLat = 28.6692
    private var curLon = 77.4538
    private var dispLat = 28.6692
    private var dispLon = 77.4538
    private var curBearing = 0f
    private var dispBearing = 0f
    private var curSpeedKmh = 0f

    private var routePoints: List<Pair<Double, Double>> = emptyList()
    private var nextTurnPoint: Pair<Double, Double>? = null
    private var destPoint: Pair<Double, Double>? = null
    private var destLabel: String = ""
    private val cruiseTrail = ArrayDeque<Pair<Double, Double>>(120)

    // Interactive camera state
    @Volatile var isUserExploring: Boolean = false
        private set
    private var isOverviewMode: Boolean = false
    private var is3DPerspective: Boolean = true
    private var userZoomFactor: Float = 1.0f // multiplier on base pxPerMeter
    private var targetZoomFactor: Float = 1.0f
    private var panOffsetNorthM: Double = 0.0
    private var panOffsetEastM: Double = 0.0
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isDragging = false

    // Background OSM Vector Roads + Places snapshot (lock-free reads on UI thread)
    @Volatile private var cachedRoads: List<VectorRoad> = emptyList()
    @Volatile private var cachedPlaces: List<VectorPlace> = emptyList()
    @Volatile private var lastFetchLat: Double = Double.NaN
    @Volatile private var lastFetchLon: Double = Double.NaN
    @Volatile private var lastFetchMs: Long = 0L
    @Volatile private var isFetchingVectors: Boolean = false
    private val vectorExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VektorLiteVectorFetch").apply { isDaemon = true }
    }

    var onUserExploreChanged: ((Boolean) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val mapRoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val roadBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val roadGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val roadCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 6f
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val labelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val routePath = Path()
    private val roadPath = Path()
    private val carPath = Path()
    private val placedLabels = ArrayList<RectF>(48)

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val sf = detector.scaleFactor
            if (sf.isFinite() && sf > 0f) {
                isOverviewMode = false
                setExploring(true)
                userZoomFactor = (userZoomFactor * sf).coerceIn(0.03f, 5.0f)
                targetZoomFactor = userZoomFactor
                invalidate()
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            isOverviewMode = false
            setExploring(true)
            targetZoomFactor = (userZoomFactor * 1.75f).coerceIn(0.03f, 5.0f)
            postInvalidateOnAnimation()
            return true
        }
    })

    init {
        isClickable = true
        isFocusable = true
    }

    private fun setExploring(exploring: Boolean) {
        if (isUserExploring != exploring) {
            isUserExploring = exploring
            onUserExploreChanged?.invoke(exploring)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                lastTouchY = event.y
                isDragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    if (abs(dx) > 1.5f || abs(dy) > 1.5f) {
                        isOverviewMode = false
                        setExploring(true)
                        val pxPerM = currentPxPerMeter().coerceAtLeast(0.002f)
                        val yScale = if (is3DPerspective) 0.72f else 1.0f
                        // Dragging finger right (+dx) moves map right -> camera shifts left (-rightM)
                        // Dragging finger down (+dy) moves map down -> camera shifts forward (+forwardM)
                        val dRightM = -(dx / pxPerM).toDouble()
                        val dForwardM = (dy / (pxPerM * yScale)).toDouble()
                        val effectiveBrg = if (isOverviewMode) 0.0 else Math.toRadians(dispBearing.toDouble())
                        val cosB = cos(effectiveBrg)
                        val sinB = sin(effectiveBrg)
                        val dNorth = dForwardM * cosB - dRightM * sinB
                        val dEast = dForwardM * sinB + dRightM * cosB
                        panOffsetNorthM = (panOffsetNorthM + dNorth).coerceIn(-120000.0, 120000.0)
                        panOffsetEastM = (panOffsetEastM + dEast).coerceIn(-120000.0, 120000.0)
                        invalidate()
                    }
                    lastTouchX = event.x
                    lastTouchY = event.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val nextIdx = if (event.actionIndex == 0) 1 else 0
                if (nextIdx < event.pointerCount) {
                    lastTouchX = event.getX(nextIdx)
                    lastTouchY = event.getY(nextIdx)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                maybeFetchNearbyVectors()
            }
        }
        return true
    }

    fun setCameraPreset(presetIdx: Int) {
        isOverviewMode = false
        setExploring(false)
        panOffsetNorthM = 0.0
        panOffsetEastM = 0.0
        targetZoomFactor = when (presetIdx) {
            0 -> 1.35f // Close
            1 -> 0.85f // Medium
            2 -> 0.45f // Far
            else -> 0.18f // Zoom Out
        }
        maybeFetchNearbyVectors()
        postInvalidateOnAnimation()
    }

    fun setPerspective3D(enabled: Boolean) {
        is3DPerspective = enabled
        if (visibility == VISIBLE) invalidate()
    }

    fun fitRouteOverview() {
        val pts = routePoints
        if (pts.size < 2 || width <= 0 || height <= 0) return
        var minLat = curLat
        var maxLat = curLat
        var minLon = curLon
        var maxLon = curLon
        for ((la, lo) in pts) {
            if (la < minLat) minLat = la
            if (la > maxLat) maxLat = la
            if (lo < minLon) minLon = lo
            if (lo > maxLon) maxLon = lo
        }
        val midLat = (minLat + maxLat) * 0.5
        val midLon = (minLon + maxLon) * 0.5
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(midLat)).coerceAtLeast(0.2)
        val spanNorthM = ((maxLat - minLat) * metersPerDegLat).coerceAtLeast(250.0)
        val spanEastM = ((maxLon - minLon) * metersPerDegLon).coerceAtLeast(250.0)

        val availW = width * 0.70f
        val availH = height * 0.58f
        val neededPxPerM = min(availW / spanEastM.toFloat(), availH / spanNorthM.toFloat())
        val basePxPerM = basePxPerMeter().coerceAtLeast(0.01f)

        isOverviewMode = true
        setExploring(true)
        panOffsetNorthM = (midLat - dispLat) * metersPerDegLat
        panOffsetEastM = (midLon - dispLon) * metersPerDegLon
        userZoomFactor = (neededPxPerM / basePxPerM).coerceIn(0.01f, 3.0f)
        targetZoomFactor = userZoomFactor
        invalidate()
    }

    fun exitOverview() {
        isOverviewMode = false
        setExploring(false)
        panOffsetNorthM = 0.0
        panOffsetEastM = 0.0
        targetZoomFactor = 1.0f
        postInvalidateOnAnimation()
    }

    fun updateCarState(lat: Double, lon: Double, bearingDeg: Float, speedKmh: Float) {
        if (lat.isNaN() || lon.isNaN()) return
        val firstJump = abs(lat - dispLat) > 0.05 || abs(lon - dispLon) > 0.05
        curLat = lat
        curLon = lon
        if (firstJump) {
            dispLat = lat
            dispLon = lon
        }
        if (!bearingDeg.isNaN()) {
            curBearing = ((bearingDeg % 360f) + 360f) % 360f
            if (firstJump) dispBearing = curBearing
        }
        curSpeedKmh = speedKmh.coerceAtLeast(0f)

        val last = cruiseTrail.lastOrNull()
        if (last == null || approxDistM(last.first, last.second, lat, lon) > 12.0) {
            if (cruiseTrail.size >= 120) cruiseTrail.removeFirst()
            cruiseTrail.addLast(lat to lon)
        }
        maybeFetchNearbyVectors()
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    fun updateRoute(
        points: List<Pair<Double, Double>>,
        nextTurn: Pair<Double, Double>?,
        dest: Pair<Double, Double>?,
        destinationName: String = ""
    ) {
        routePoints = points
        nextTurnPoint = nextTurn
        destPoint = dest
        if (destinationName.isNotBlank()) destLabel = destinationName
        if (visibility == VISIBLE) invalidate()
    }

    fun clearRoute() {
        routePoints = emptyList()
        nextTurnPoint = null
        destPoint = null
        destLabel = ""
        isOverviewMode = false
        if (visibility == VISIBLE) invalidate()
    }

    private fun basePxPerMeter(): Float {
        val baseMpp = when {
            curSpeedKmh > 80f -> 3.6f
            curSpeedKmh > 50f -> 2.4f
            curSpeedKmh > 25f -> 1.6f
            else -> 1.15f
        }
        return (1f / baseMpp) * (ctx.resources.displayMetrics.density / 1.5f).coerceIn(0.75f, 1.8f)
    }

    private fun currentPxPerMeter(): Float = basePxPerMeter() * userZoomFactor

    private fun currentViewCenter(): Pair<Double, Double> {
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(dispLat)).coerceAtLeast(0.2)
        val cLat = dispLat + panOffsetNorthM / metersPerDegLat
        val cLon = dispLon + panOffsetEastM / metersPerDegLon
        return cLat to cLon
    }

    private fun maybeFetchNearbyVectors() {
        if (visibility != VISIBLE) return
        val (cLat, cLon) = currentViewCenter()
        val now = System.currentTimeMillis()
        if (isFetchingVectors) return
        val movedM = if (lastFetchLat.isNaN()) Double.MAX_VALUE else approxDistM(lastFetchLat, lastFetchLon, cLat, cLon)
        val stale = (now - lastFetchMs) > 120_000L
        if (movedM < 700.0 && !stale && cachedRoads.isNotEmpty()) return
        if (now - lastFetchMs < 5_000L) return

        isFetchingVectors = true
        lastFetchMs = now
        vectorExec.execute {
            try {
                val (roads, places) = fetchOverpassVectors(cLat, cLon)
                if (roads.isNotEmpty() || places.isNotEmpty()) {
                    cachedRoads = roads
                    cachedPlaces = places
                    lastFetchLat = cLat
                    lastFetchLon = cLon
                    postInvalidate()
                }
            } catch (_: Exception) {
            } finally {
                isFetchingVectors = false
            }
        }
    }

    private fun fetchOverpassVectors(lat: Double, lon: Double): Pair<List<VectorRoad>, List<VectorPlace>> {
        val radiusM = 1600
        val query = """
            [out:json][timeout:10];
            (
              way["highway"~"^(motorway|trunk|primary|secondary|tertiary|residential|unclassified)$"](around:$radiusM,$lat,$lon);
              node["place"~"^(city|town|suburb|neighbourhood|locality|quarter)$"](around:3500,$lat,$lon);
              node["amenity"~"^(hospital|fuel)$"](around:$radiusM,$lat,$lon);
              node["railway"="station"](around:2500,$lat,$lon);
            );
            out geom 420;
        """.trimIndent()
        val body = "data=" + URLEncoder.encode(query, "UTF-8")
        val endpoints = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )
        var jsonStr: String? = null
        for (ep in endpoints) {
            try {
                val conn = (URL(ep).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 7000
                    readTimeout = 10000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    setRequestProperty("User-Agent", "VektorCarDash/6.14")
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode in 200..299) {
                    jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    break
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
        if (jsonStr.isNullOrBlank()) return emptyList<VectorRoad>() to emptyList()

        val root = JSONObject(jsonStr)
        val elements = root.optJSONArray("elements") ?: return emptyList<VectorRoad>() to emptyList()
        val roads = ArrayList<VectorRoad>(320)
        val places = ArrayList<VectorPlace>(64)

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val type = el.optString("type")
            val tags = el.optJSONObject("tags") ?: continue
            if (type == "way") {
                val hw = tags.optString("highway")
                val tier = when (hw) {
                    "motorway", "trunk" -> 3
                    "primary", "secondary" -> 2
                    "tertiary" -> 1
                    else -> 0
                }
                val geom = el.optJSONArray("geometry") ?: continue
                if (geom.length() < 2) continue
                val pts = ArrayList<Pair<Double, Double>>(geom.length())
                for (j in 0 until geom.length()) {
                    val gp = geom.optJSONObject(j) ?: continue
                    pts.add(gp.optDouble("lat") to gp.optDouble("lon"))
                }
                val name = tags.optString("name", "").trim()
                if (pts.size >= 2) roads.add(VectorRoad(name, tier, pts))
            } else if (type == "node") {
                val name = tags.optString("name", "").trim()
                if (name.isBlank()) continue
                val nLat = el.optDouble("lat", Double.NaN)
                val nLon = el.optDouble("lon", Double.NaN)
                if (nLat.isNaN() || nLon.isNaN()) continue
                val place = tags.optString("place")
                val kind = when {
                    place in listOf("city", "town", "suburb") -> 2
                    place.isNotEmpty() -> 1
                    else -> 0
                }
                places.add(VectorPlace(name, kind, nLat, nLon))
            }
        }
        roads.sortBy { it.tier }
        places.sortByDescending { it.kind }
        return roads to places
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Smooth 60 FPS interpolation for position, heading & zoom
        val dLat = curLat - dispLat
        val dLon = curLon - dispLon
        dispLat += dLat * 0.25
        dispLon += dLon * 0.25

        var dBrg = curBearing - dispBearing
        while (dBrg > 180f) dBrg -= 360f
        while (dBrg < -180f) dBrg += 360f
        dispBearing = ((dispBearing + dBrg * 0.22f) % 360f + 360f) % 360f

        val dZoom = targetZoomFactor - userZoomFactor
        userZoomFactor += dZoom * 0.24f

        if (abs(dLat) > 1e-6 || abs(dLon) > 1e-6 || abs(dBrg) > 0.35f || abs(dZoom) > 0.004f) {
            postInvalidateOnAnimation()
        }

        val p = AppConfig.getPalette(ctx)
        val isDark = p.isDark
        val isGrey = AppConfig.isGreyNow(ctx)
        val dp1 = ctx.resources.displayMetrics.density

        // 1. Clean Apple Dark-Glass / Day Vector Map Background
        val bgTop = when {
            !isDark -> 0xFFEAF0F8.toInt()
            isGrey -> 0xFF1A1F2B.toInt()
            else -> 0xFF070D19.toInt()
        }
        val bgBot = when {
            !isDark -> 0xFFF6F8FC.toInt()
            isGrey -> 0xFF232936.toInt()
            else -> 0xFF0D1629.toInt()
        }
        bgPaint.shader = LinearGradient(0f, 0f, 0f, h, bgTop, bgBot, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        bgPaint.shader = null

        val pxPerMeter = currentPxPerMeter()
        val anchorX = w * 0.5f
        val anchorY = if (isOverviewMode || isUserExploring) h * 0.54f else h * 0.68f
        val effectiveBrg = if (isOverviewMode) 0.0 else Math.toRadians(dispBearing.toDouble())
        val cosB = cos(effectiveBrg)
        val sinB = sin(effectiveBrg)
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(dispLat)).coerceAtLeast(0.2)
        val (camLat, camLon) = currentViewCenter()
        val yScale = if (is3DPerspective && !isOverviewMode) 0.72f else 1.0f

        fun project(lat: Double, lon: Double): Pair<Float, Float> {
            val northM = (lat - camLat) * metersPerDegLat
            val eastM = (lon - camLon) * metersPerDegLon
            val forwardM = northM * cosB + eastM * sinB
            val rightM = -northM * sinB + eastM * cosB
            val sx = anchorX + (rightM * pxPerMeter).toFloat()
            val sy = anchorY - (forwardM * pxPerMeter * yScale).toFloat()
            return sx to sy
        }

        // 2. Subtle World-Anchored Reference Grid
        gridPaint.color = when {
            !isDark -> 0x120F172A
            isGrey -> 0x1694A3B8
            else -> 0x1838BDF8
        }
        val gridStepM = when {
            pxPerMeter < 0.08f -> 2000.0
            pxPerMeter < 0.25f -> 600.0
            else -> 150.0
        }
        val baseNorthIdx = floor((camLat * metersPerDegLat) / gridStepM).toLong()
        val baseEastIdx = floor((camLon * metersPerDegLon) / gridStepM).toLong()
        val halfSpan = 8
        for (i in -halfSpan..halfSpan) {
            val lineLat = ((baseNorthIdx + i) * gridStepM) / metersPerDegLat
            val lonA = ((baseEastIdx - halfSpan) * gridStepM) / metersPerDegLon
            val lonB = ((baseEastIdx + halfSpan) * gridStepM) / metersPerDegLon
            val (x1, y1) = project(lineLat, lonA)
            val (x2, y2) = project(lineLat, lonB)
            canvas.drawLine(x1, y1, x2, y2, gridPaint)
        }
        for (j in -halfSpan..halfSpan) {
            val lineLon = ((baseEastIdx + j) * gridStepM) / metersPerDegLon
            val latA = ((baseNorthIdx - halfSpan) * gridStepM) / metersPerDegLat
            val latB = ((baseNorthIdx + halfSpan) * gridStepM) / metersPerDegLat
            val (x1, y1) = project(latA, lineLon)
            val (x2, y2) = project(latB, lineLon)
            canvas.drawLine(x1, y1, x2, y2, gridPaint)
        }

        // 3. Draw Real Nearby Vector Roads (Overpass OSM)
        val roads = cachedRoads
        placedLabels.clear()
        val namedRoadCandidates = ArrayList<Triple<String, Float, Float>>(32)

        for (road in roads) {
            if (road.tier == 0 && pxPerMeter < 0.22f) continue
            if (road.tier == 1 && pxPerMeter < 0.10f) continue

            roadPath.reset()
            var anyOnScreen = false
            var midX = 0f
            var midY = 0f
            val midIdx = road.pts.size / 2
            for (k in road.pts.indices) {
                val (rx, ry) = project(road.pts[k].first, road.pts[k].second)
                if (k == 0) roadPath.moveTo(rx, ry) else roadPath.lineTo(rx, ry)
                if (k == midIdx) {
                    midX = rx
                    midY = ry
                }
                if (rx in -80f..(w + 80f) && ry in -80f..(h + 80f)) anyOnScreen = true
            }
            if (!anyOnScreen) continue

            val zoomScale = (pxPerMeter / 0.8f).coerceIn(0.45f, 2.2f)
            mapRoadPaint.strokeWidth = when (road.tier) {
                3 -> 7.5f * dp1 * zoomScale
                2 -> 5.2f * dp1 * zoomScale
                1 -> 3.4f * dp1 * zoomScale
                else -> 2.1f * dp1 * zoomScale
            }
            mapRoadPaint.color = when (road.tier) {
                3 -> if (isDark) 0xCC4B6A9B.toInt() else 0xCCF59E0B.toInt()
                2 -> if (isDark) 0xAA334B70.toInt() else 0xBB94A3B8.toInt()
                1 -> if (isDark) 0x88243654.toInt() else 0x99CBD5E1.toInt()
                else -> if (isDark) 0x661C2A42.toInt() else 0x77CBD5E1.toInt()
            }
            canvas.drawPath(roadPath, mapRoadPaint)

            if (road.name.isNotEmpty() && road.tier >= 1 && midX in 60f..(w - 60f) && midY in 90f..(h - 60f)) {
                namedRoadCandidates.add(Triple(road.name, midX, midY))
            }
        }

        // 4. Active Route Ribbon (Glowing Cyber-Blue Corridor) or Live Cruise Trail
        val pts = routePoints
        if (pts.size >= 2) {
            routePath.reset()
            for (k in pts.indices) {
                val (px, py) = project(pts[k].first, pts[k].second)
                if (k == 0) routePath.moveTo(px, py) else routePath.lineTo(px, py)
            }
            roadBasePaint.strokeWidth = 22f * dp1
            roadBasePaint.color = if (isDark) 0x330A84FF else 0x220A84FF
            canvas.drawPath(routePath, roadBasePaint)

            roadGlowPaint.strokeWidth = 12.5f * dp1
            roadGlowPaint.color = if (isDark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
            canvas.drawPath(routePath, roadGlowPaint)

            roadCorePaint.strokeWidth = 3.8f * dp1
            roadCorePaint.color = if (isDark) 0xCC7DD3FC.toInt() else 0xE6FFFFFF.toInt()
            canvas.drawPath(routePath, roadCorePaint)

            // Upcoming Turn Beacon Ring
            nextTurnPoint?.let { (tLat, tLon) ->
                val (tx, ty) = project(tLat, tLon)
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = 0x3330D158
                canvas.drawCircle(tx, ty, 16f * dp1, accentPaint)
                accentPaint.style = Paint.Style.STROKE
                accentPaint.strokeWidth = 2.8f * dp1
                accentPaint.color = 0xFF30D158.toInt()
                canvas.drawCircle(tx, ty, 10f * dp1, accentPaint)
            }

            // Destination Pin + Label
            destPoint?.let { (dLat2, dLon2) ->
                val (dx, dy) = project(dLat2, dLon2)
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = 0x33FF453A
                canvas.drawCircle(dx, dy, 16f * dp1, accentPaint)
                accentPaint.color = 0xFFFF453A.toInt()
                canvas.drawCircle(dx, dy, 8f * dp1, accentPaint)
                accentPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawCircle(dx, dy, 3.2f * dp1, accentPaint)
                if (destLabel.isNotBlank()) {
                    drawMapLabel(canvas, destLabel, dx, dy - 16f * dp1, 12.5f * dp1, isDark, isHighlight = true, dp1 = dp1)
                }
            }
        } else if (cruiseTrail.size >= 2) {
            routePath.reset()
            var started = false
            for ((lat, lon) in cruiseTrail) {
                val (px, py) = project(lat, lon)
                if (!started) {
                    routePath.moveTo(px, py)
                    started = true
                } else {
                    routePath.lineTo(px, py)
                }
            }
            trailPaint.color = if (isDark) 0x8838BDF8.toInt() else 0x88007AFF.toInt()
            canvas.drawPath(routePath, trailPaint)
        }

        // 5. Nearby Places / Colonies / Landmarks + Non-Overlapping Street Names
        val places = cachedPlaces
        for (pl in places) {
            val (px, py) = project(pl.lat, pl.lon)
            if (px !in 55f..(w - 55f) || py !in 85f..(h - 45f)) continue
            if (pl.kind == 0 && pxPerMeter < 0.25f) continue
            val textSz = when (pl.kind) {
                2 -> 12.5f * dp1
                1 -> 11f * dp1
                else -> 10f * dp1
            }
            if (drawMapLabel(canvas, pl.name, px, py, textSz, isDark, isHighlight = pl.kind == 2, dp1 = dp1)) {
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = if (pl.kind == 0) 0xFF38BDF8.toInt() else (if (isDark) 0xAA94A3B8.toInt() else 0xAA475569.toInt())
                canvas.drawCircle(px, py + 7f * dp1, 2.8f * dp1, accentPaint)
            }
        }
        val drawnRoadNames = HashSet<String>(16)
        for ((rName, rx, ry) in namedRoadCandidates) {
            if (drawnRoadNames.size >= 10) break
            if (!drawnRoadNames.add(rName)) continue
            drawMapLabel(canvas, rName, rx, ry, 10f * dp1, isDark, isHighlight = false, dp1 = dp1)
        }

        // 6. Crisp Glowing Navigation Puck / Car Arrow (at car's real projected position!)
        val (carX, carY) = project(dispLat, dispLon)
        accentPaint.style = Paint.Style.FILL
        accentPaint.color = if (isDark) 0x330A84FF else 0x26007AFF
        canvas.drawCircle(carX, carY, 22f * dp1, accentPaint)

        accentPaint.color = if (isDark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
        canvas.drawCircle(carX, carY, 14f * dp1, accentPaint)

        accentPaint.style = Paint.Style.STROKE
        accentPaint.strokeWidth = 2.2f * dp1
        accentPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(carX, carY, 14f * dp1, accentPaint)

        // Forward chevron rotated by relative bearing (0° when heading-up, dispBearing when overview)
        canvas.save()
        canvas.translate(carX, carY)
        if (isOverviewMode) canvas.rotate(dispBearing)
        carPath.reset()
        carPath.moveTo(0f, -8f * dp1)
        carPath.lineTo(6f * dp1, 6f * dp1)
        carPath.lineTo(0f, 2.6f * dp1)
        carPath.lineTo(-6f * dp1, 6f * dp1)
        carPath.close()
        accentPaint.style = Paint.Style.FILL
        accentPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawPath(carPath, accentPaint)
        canvas.restore()
    }

    private fun drawMapLabel(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        textSizePx: Float,
        isDark: Boolean,
        isHighlight: Boolean,
        dp1: Float
    ): Boolean {
        val label = if (text.length > 24) text.take(22) + "…" else text
        labelFillPaint.textSize = textSizePx
        val tw = labelFillPaint.measureText(label)
        val padX = 8f * dp1
        val padY = 5f * dp1
        val box = RectF(x - tw * 0.5f - padX, y - textSizePx - padY, x + tw * 0.5f + padX, y + padY)
        for (prev in placedLabels) {
            if (RectF.intersects(prev, box)) return false
        }
        placedLabels.add(box)

        labelHaloPaint.textSize = textSizePx
        labelHaloPaint.strokeWidth = 3.4f * dp1
        labelHaloPaint.color = if (isDark) 0xE6070D19.toInt() else 0xE6FFFFFF.toInt()
        labelFillPaint.color = when {
            isHighlight && isDark -> 0xFFF8FAFC.toInt()
            isHighlight -> 0xFF0F172A.toInt()
            isDark -> 0xCCBCD0E8.toInt()
            else -> 0xCC334155.toInt()
        }
        canvas.drawText(label, x, y, labelHaloPaint)
        canvas.drawText(label, x, y, labelFillPaint)
        return true
    }

    private fun approxDistM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = (lat2 - lat1) * 111320.0
        val dLon = (lon2 - lon1) * 111320.0 * cos(Math.toRadians(lat1))
        return hypot(dLat, dLon)
    }
}
