package com.car.dash

import android.content.Context
import android.graphics.*
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import org.json.JSONObject
import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * Vektor ⚡ Lite 60 FPS Interactive Native Vector Map (v6.15.0)
 * - 100% native Android GPU Canvas (zero WebView, ~4 MB RAM, locked 60 FPS)
 * - 1-finger pan, 2-finger pinch-to-zoom, 2-finger twist rotation, double-tap zoom
 * - True projective 3D driving tilt (deep horizon foreshortening) vs flat 2D top-down
 * - Live traffic-colored active route segments + dimmed surrounding arterial traffic view
 * - Real nearby roads, street names, colonies/sectors & landmarks fetched asynchronously via Overpass OSM
 */
class LiteNavCanvasView(private val ctx: Context) : View(ctx) {

    private class VectorRoad(
        val name: String,
        val tier: Int, // 3=highway/trunk, 2=primary/secondary, 1=tertiary, 0=residential/other
        val pts: DoubleArray,
        val hash: Int
    )

    private class VectorPlace(
        val name: String,
        val kind: Int, // 2=city/town/suburb, 1=neighbourhood/locality, 0=poi(hospital/fuel/station)
        val lat: Double,
        val lon: Double,
        val normName: String = name.trim().lowercase()
    )

    private var curLat = 28.6692
    private var curLon = 77.4538
    private var dispLat = 28.6692
    private var dispLon = 77.4538
    private var curBearing = 0f
    private var dispBearing = 0f
    private var curSpeedKmh = 0f

    private var routePoints: List<Pair<Double, Double>> = emptyList()
    private var altRoutePolylines: List<List<Pair<Double, Double>>> = emptyList()
    private var overviewBottomInsetFraction: Float = 0.24f
    private var trafficRouteSegments: List<Pair<List<Pair<Double, Double>>, Int>> = emptyList()
    private var nextTurnPoint: Pair<Double, Double>? = null
    private var destPoint: Pair<Double, Double>? = null
    private var destLabel: String = ""
    private val cruiseTrail = ArrayDeque<Pair<Double, Double>>(120)

    // Interactive camera state
    @Volatile var isUserExploring: Boolean = false
        private set
    private var isOverviewMode: Boolean = false
    private var isNavigatingMode: Boolean = false
    private var hasCustomRouteOrigin: Boolean = false

    fun setCustomRouteOrigin(isCustom: Boolean) {
        if (hasCustomRouteOrigin != isCustom) {
            hasCustomRouteOrigin = isCustom
            invalidate()
        }
    }
    private var autoRecenterBlocked: Boolean = false
    private val autoRecenterRunnable = Runnable {
        if (!isOverviewMode && !autoRecenterBlocked && isUserExploring) {
            exitOverview()
        }
    }
    fun cancelAutoRecenter() {
        removeCallbacks(autoRecenterRunnable)
    }
    fun setAutoRecenterBlocked(blocked: Boolean) {
        autoRecenterBlocked = blocked
        if (blocked) cancelAutoRecenter()
    }
    private fun scheduleAutoRecenter() {
        removeCallbacks(autoRecenterRunnable)
        if (!isOverviewMode && !autoRecenterBlocked && isUserExploring) {
            postDelayed(autoRecenterRunnable, 5_000L)
        }
    }
    private val retryVectorFetchRunnable = Runnable {
        if (isAttachedToWindow) maybeFetchNearbyVectors()
    }
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(autoRecenterRunnable)
        removeCallbacks(retryVectorFetchRunnable)
    }
    private var overviewCenterLat: Double = Double.NaN
    private var overviewCenterLon: Double = Double.NaN
    private var overviewBearingOffsetDeg: Float = 0f
    private var targetOverviewBearingOffsetDeg: Float = 0f
    private var isOverviewFreePan: Boolean = false
    private var camCenterLat: Double = Double.NaN
    private var camCenterLon: Double = Double.NaN
    private var overviewTopPx: Float = -1f
    private var overviewBottomPx: Float = -1f
    private var overviewLeftPx: Float = -1f
    private var overviewRightPx: Float = -1f
    private var is3DPerspective: Boolean = true
    private var tiltFactor: Float = 0.78f       // 0.0 = flat 2D (0°), 1.0 = max 3D tilt (72°)
    private var targetTiltFactor: Float = 0.78f
    private var lastTiltTouchMs: Long = 0L
    private var isTrafficVisible: Boolean = true
    private var userZoomFactor: Float = 2.25f
    private var targetZoomFactor: Float = 2.25f
    private var userBearingOffsetDeg: Float = 0f
    private var targetBearingOffsetDeg: Float = 0f
    private var panOffsetNorthM: Double = 0.0
    private var panOffsetEastM: Double = 0.0
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isDragging = false
    private var isRotating = false
    private var lastTwistAngleDeg = 0f
    private var lastTwoFingerMidY = 0f
    private var lastTwoFingerSpan = 0f

    // Background OSM Vector Roads + Places snapshot (lock-free reads on UI thread)
    @Volatile private var cachedRoads: List<VectorRoad> = emptyList()
    @Volatile private var cachedPlaces: List<VectorPlace> = emptyList()
    @Volatile private var bundledOfflinePlaces: List<VectorPlace> = emptyList()
    @Volatile private var cachedPolys: List<LiteVectorPoly> = emptyList()
    private val polyZoneCache = object : LinkedHashMap<String, List<LiteVectorPoly>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LiteVectorPoly>>?): Boolean = size > 12
    }
    private val polyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val polyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.0f }
    private val polyPath = Path()
    private val batchPolyPaths = Array(4) { Path() }
    private val batchRoadPaths = Array(4) { Path() }
    private val batchTrafficPaths = Array(3) { Path() } // 0=red, 1=amber, 2=green
    private val gridPath = Path()
    @Volatile private var lastFetchLat: Double = Double.NaN
    @Volatile private var lastFetchLon: Double = Double.NaN
    @Volatile private var lastFetchMs: Long = 0L
    @Volatile private var isFetchingVectors: Boolean = false
    private val vectorExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VektorLiteVectorFetch").apply { isDaemon = true }
    }
    private val vectorSubExec = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "VektorOverpassSub").apply { isDaemon = true }
    }
    private val textWidthCache = HashMap<Long, Float>(128)

    var onUserExploreChanged: ((Boolean) -> Unit)? = null
    var onOverviewFreePanChanged: ((Boolean) -> Unit)? = null

    fun isOverviewFreePanned(): Boolean = isOverviewMode && isOverviewFreePan

    private fun lockCamCenterIfNeeded() {
        if (camCenterLat.isNaN() || camCenterLon.isNaN()) {
            val (cLat, cLon) = currentViewCenter()
            camCenterLat = cLat
            camCenterLon = cLon
        }
    }

    private fun markOverviewFreePanned() {
        if (isOverviewMode && !isOverviewFreePan) {
            isOverviewFreePan = true
            onOverviewFreePanChanged?.invoke(true)
        }
    }

    private fun shiftCamCenterMeters(dNorthM: Double, dEastM: Double) {
        lockCamCenterIfNeeded()
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(camCenterLat)).coerceAtLeast(0.2)
        camCenterLat = (camCenterLat + dNorthM / metersPerDegLat).coerceIn(-82.0, 82.0)
        var nextLon = camCenterLon + dEastM / metersPerDegLon
        while (nextLon > 180.0) nextLon -= 360.0
        while (nextLon < -180.0) nextLon += 360.0
        camCenterLon = nextLon
        if (isOverviewMode) {
            overviewCenterLat = camCenterLat
            overviewCenterLon = camCenterLon
        }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
    }
    private val mapRoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dimTrafficPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
        typeface = AppConfig.getTypeface(ctx, extraBold = true)
    }
    private val labelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
        typeface = AppConfig.getTypeface(ctx, extraBold = true)
    }
    private val routePath = Path()
    private val roadPath = Path()
    private val carPath = Path()
    private val arrowSidePath = Path()
    private val arrowTopX = FloatArray(4)
    private val arrowTopY = FloatArray(4)
    private val arrowBotX = FloatArray(4)
    private val arrowBotY = FloatArray(4)
    private val arrowEdgeOrder = intArrayOf(0, 1, 2, 3)
    private val arrowEdgeDepth = FloatArray(4)
    private val arrowRectF = RectF()
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val spriteDst = RectF()
    @Volatile private var i20SpritesLoading = false
    @Volatile private var i20Bmp2D: Bitmap? = null
    private val i20Bmps3D = arrayOfNulls<Bitmap>(12)
    private val i20Bmps3DMid = arrayOfNulls<Bitmap>(12)
    private var activeCamPresetIdx: Int = 1
    private val drawnPlaceNamesPool = HashSet<String>(64)
    @Volatile private var diskCacheLoaded = false
    private val namedRoadCandidatesPool = ArrayList<Triple<String, Float, Float>>(32)
    private val drawnRoadNamesPool = HashSet<String>(16)
    private val labelRectPool = Array(96) { RectF() }
    private var placedLabelCount = 0

    private fun ensureI20Sprites() {
        if (i20SpritesLoading) return
        i20SpritesLoading = true
        vectorExec.execute {
            fun loadAsset(path: String): Bitmap? = try {
                ctx.assets.open(path).use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) { null }
            i20Bmp2D = loadAsset("cars/i20_2d.png")
            for (i in 0 until 12) {
                i20Bmps3D[i] = loadAsset("cars/i20_3d_${i}.png")
                i20Bmps3DMid[i] = loadAsset("cars/i20_3d_mid_${i}.png")
            }
            postInvalidate()
        }
    }

    private fun loadDiskVectorCacheAsync() {
        if (diskCacheLoaded) return
        diskCacheLoaded = true
        vectorExec.execute {
            try {
                val rawPlaces = ctx.assets.open("places_india.json").bufferedReader().use { it.readText() }
                val arr = org.json.JSONArray(rawPlaces)
                val loaded = ArrayList<VectorPlace>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val n = o.optString("n", "").trim()
                    if (n.isNotEmpty()) {
                        loaded.add(VectorPlace(n, o.optInt("k", 1), o.optDouble("a"), o.optDouble("o")))
                    }
                }
                if (loaded.isNotEmpty()) {
                    bundledOfflinePlaces = loaded
                    postInvalidate()
                }
            } catch (_: Exception) {
            }
            try {
                val f = File(ctx.cacheDir, "lite_roads_cache.json")
                if (!f.exists() || f.length() < 32L) return@execute
                val raw = f.readText(Charsets.UTF_8)
                val (roads, places) = parseOverpassJson(raw)
                if (cachedRoads.isEmpty() && (roads.isNotEmpty() || places.isNotEmpty())) {
                    cachedRoads = if (roads.isNotEmpty()) roads else cachedRoads
                    cachedPlaces = mergePlacesKeepingExisting(places, cachedPlaces)
                    postInvalidate()
                }
            } catch (_: Exception) {
            }
        }
    }
    private val placedLabels = ArrayList<RectF>(48)

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val sf = detector.scaleFactor
            if (sf.isFinite() && sf > 0f && abs(sf - 1f) > 0.002f) {
                lockCamCenterIfNeeded()
                if (isOverviewMode) {
                    // Stay in flat 2D Overview anchor so pinching never teleports/rotates/tilts the map!
                    markOverviewFreePanned()
                    cancelAutoRecenter()
                } else {
                    setExploring(true)
                }
                // Continuous wide zoom range: street-level (6.0f) all the way out to regional/country (0.0008f)!
                userZoomFactor = (userZoomFactor * sf).coerceIn(0.0008f, 6.0f)
                targetZoomFactor = userZoomFactor
                invalidate()
                maybeFetchNearbyVectors()
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            lockCamCenterIfNeeded()
            if (isOverviewMode) {
                markOverviewFreePanned()
                cancelAutoRecenter()
            } else {
                setExploring(true)
            }
            targetZoomFactor = (userZoomFactor * 1.75f).coerceIn(0.0008f, 6.0f)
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
        if (exploring && !isOverviewMode && !isDragging && !isRotating && !scaleDetector.isInProgress) {
            scheduleAutoRecenter()
        } else {
            cancelAutoRecenter()
        }
    }

    private fun pointerAngleDeg(event: MotionEvent): Float {
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)
        return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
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
                isRotating = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    isRotating = true
                    isDragging = false
                    lastTwistAngleDeg = pointerAngleDeg(event)
                    lastTwoFingerMidY = (event.getY(0) + event.getY(1)) * 0.5f
                    lastTwoFingerSpan = hypot((event.getX(1) - event.getX(0)).toDouble(), (event.getY(1) - event.getY(0)).toDouble()).toFloat()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && isRotating) {
                    val ang = pointerAngleDeg(event)
                    var delta = ang - lastTwistAngleDeg
                    while (delta > 180f) delta -= 360f
                    while (delta < -180f) delta += 360f

                    val midY = (event.getY(0) + event.getY(1)) * 0.5f
                    val span = hypot((event.getX(1) - event.getX(0)).toDouble(), (event.getY(1) - event.getY(0)).toDouble()).toFloat()
                    val dMidY = midY - lastTwoFingerMidY
                    val dSpan = abs(span - lastTwoFingerSpan)

                    var changed = false
                    // 2-Finger vertical swipe tilt (only outside Overview so Overview stays flat 2D!)
                    if (!isOverviewMode && abs(dMidY) > 1.4f && abs(dMidY) > dSpan * 0.42f && abs(delta) < 9.0f) {
                        val sensitivity = (height.coerceAtLeast(300) * 0.32f)
                        tiltFactor = (tiltFactor - dMidY / sensitivity).coerceIn(0f, 1f)
                        targetTiltFactor = tiltFactor
                        is3DPerspective = tiltFactor > 0.08f
                        lastTiltTouchMs = System.currentTimeMillis()
                        changed = true
                    }
                    // 2-Finger twist rotation (stays flat 2D in Overview with zero teleport!)
                    if (abs(delta) > 0.45f && abs(delta) < 45f) {
                        lockCamCenterIfNeeded()
                        if (isOverviewMode) {
                            markOverviewFreePanned()
                            cancelAutoRecenter()
                            overviewBearingOffsetDeg = ((overviewBearingOffsetDeg - delta) % 360f + 360f) % 360f
                            targetOverviewBearingOffsetDeg = overviewBearingOffsetDeg
                        } else {
                            setExploring(true)
                            userBearingOffsetDeg = ((userBearingOffsetDeg - delta) % 360f + 360f) % 360f
                            targetBearingOffsetDeg = userBearingOffsetDeg
                        }
                        changed = true
                    }
                    lastTwistAngleDeg = ang
                    lastTwoFingerMidY = midY
                    lastTwoFingerSpan = span
                    if (changed) invalidate()
                } else if (isDragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    if (abs(dx) > 1.5f || abs(dy) > 1.5f) {
                        // Lock exact current world center on first pixel of drag — NEVER jump to dispLat/Mountain View!
                        lockCamCenterIfNeeded()
                        if (isOverviewMode) {
                            markOverviewFreePanned()
                            cancelAutoRecenter()
                        } else {
                            setExploring(true)
                        }
                        val effTiltNow = if (isOverviewMode) 0f else tiltFactor.coerceIn(0f, 1f)
                        val pxPerM = currentPxPerMeter().coerceAtLeast(0.0005f)
                        val yScale = (1.0f - effTiltNow * 0.64f).coerceIn(0.36f, 1.0f)
                        val dRightM = -(dx / pxPerM).toDouble()
                        val dForwardM = (dy / (pxPerM * yScale)).toDouble()
                        val effectiveBrg = Math.toRadians(effectiveDisplayBearingDeg().toDouble())
                        val cosB = cos(effectiveBrg)
                        val sinB = sin(effectiveBrg)
                        val dNorth = dForwardM * cosB - dRightM * sinB
                        val dEast = dForwardM * sinB + dRightM * cosB
                        shiftCamCenterMeters(dNorth, dEast)
                        invalidate()
                    }
                    lastTouchX = event.x
                    lastTouchY = event.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                isRotating = false
                // Find the remaining active pointer cleanly so lifting finger 0 never jumps the map
                val upIdx = event.actionIndex
                val keepIdx = (0 until event.pointerCount).firstOrNull { it != upIdx }
                if (keepIdx != null) {
                    lastTouchX = event.getX(keepIdx)
                    lastTouchY = event.getY(keepIdx)
                    isDragging = true
                } else {
                    isDragging = false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                isRotating = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isUserExploring && !isOverviewMode) scheduleAutoRecenter()
                invalidate()
                maybeFetchNearbyVectors()
            }
        }
        return true
    }

    private fun effectiveDisplayBearingDeg(): Float {
        return if (isOverviewMode) {
            overviewBearingOffsetDeg
        } else {
            ((dispBearing + userBearingOffsetDeg) % 360f + 360f) % 360f
        }
    }

    fun setCameraPreset(presetIdx: Int) {
        activeCamPresetIdx = presetIdx
        isOverviewMode = false
        isOverviewFreePan = false
        onOverviewFreePanChanged?.invoke(false)
        overviewCenterLat = Double.NaN
        overviewCenterLon = Double.NaN
        camCenterLat = Double.NaN
        camCenterLon = Double.NaN
        overviewBearingOffsetDeg = 0f
        targetOverviewBearingOffsetDeg = 0f
        setExploring(false)
        panOffsetNorthM = 0.0
        panOffsetEastM = 0.0
        targetBearingOffsetDeg = 0f
        targetZoomFactor = when (presetIdx) {
            0 -> 3.85f // Close (default nav zoomed-in view)
            1 -> 2.25f // Medium
            2 -> 0.45f // Far
            else -> 0.18f // Zoom Out
        }
        maybeFetchNearbyVectors()
        postInvalidateOnAnimation()
    }

    fun setPerspective3D(enabled: Boolean) {
        is3DPerspective = enabled
        targetTiltFactor = if (enabled) 0.78f else 0.0f
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    fun setTrafficVisible(enabled: Boolean) {
        isTrafficVisible = enabled
        if (visibility == VISIBLE) invalidate()
        maybeFetchNearbyVectors()
    }

    fun updateAlternateRoutes(alts: List<List<Pair<Double, Double>>>) {
        altRoutePolylines = alts
        if (visibility == VISIBLE) invalidate()
    }

    fun fitRouteOverview(bottomInsetFraction: Float = 0.24f) {
        if (width <= 0 || height <= 0) {
            post { fitRouteOverview(bottomInsetFraction) }
            return
        }
        val bFrac = bottomInsetFraction.coerceIn(0.12f, 0.56f)
        fitRouteOverviewSafe(
            topPx = height * 0.24f,
            bottomPx = height * bFrac,
            leftPx = width * 0.06f,
            rightPx = width * 0.12f
        )
    }

    fun fitRouteOverviewSafe(topPx: Float, bottomPx: Float, leftPx: Float, rightPx: Float) {
        val pts = routePoints
        if (pts.size < 2) return
        if (width <= 0 || height <= 0) {
            post { fitRouteOverviewSafe(topPx, bottomPx, leftPx, rightPx) }
            return
        }
        val wF = width.toFloat()
        val hF = height.toFloat()
        val safeLeft = leftPx.coerceIn(0f, wF * 0.35f)
        val safeRight = rightPx.coerceIn(0f, wF * 0.35f)
        val safeTop = topPx.coerceIn(0f, hF * 0.48f)
        val safeBottom = bottomPx.coerceIn(0f, hF * 0.58f)
        overviewLeftPx = safeLeft
        overviewRightPx = safeRight
        overviewTopPx = safeTop
        overviewBottomPx = safeBottom
        overviewBottomInsetFraction = (safeBottom / hF).coerceIn(0.08f, 0.58f)

        val firstPt = pts.first()
        var minLat = firstPt.first
        var maxLat = firstPt.first
        var minLon = firstPt.second
        var maxLon = firstPt.second
        fun acc(la: Double, lo: Double) {
            if (la.isNaN() || lo.isNaN() || abs(la) > 85.0 || abs(lo) > 180.0) return
            if (la < minLat) minLat = la
            if (la > maxLat) maxLat = la
            if (lo < minLon) minLon = lo
            if (lo > maxLon) maxLon = lo
        }
        // Only include current car GPS if reasonably close (< 500 km) so un-locked emulator GPS cannot pull overview off-route
        if (abs(curLat - firstPt.first) < 4.5 && abs(curLon - firstPt.second) < 4.5) {
            acc(curLat, curLon)
        }
        for ((la, lo) in pts) acc(la, lo)
        for (alt in altRoutePolylines) {
            for ((la, lo) in alt) acc(la, lo)
        }
        destPoint?.let { (dLat, dLon) ->
            if (abs(dLat - firstPt.first) < 6.0 && abs(dLon - firstPt.second) < 6.0) acc(dLat, dLon)
        }
        val midLat = (minLat + maxLat) * 0.5
        val midLon = (minLon + maxLon) * 0.5
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(midLat)).coerceAtLeast(0.2)
        val spanNorthM = ((maxLat - minLat) * metersPerDegLat).coerceAtLeast(250.0)
        val spanEastM = ((maxLon - minLon) * metersPerDegLon).coerceAtLeast(250.0)

        // Leave breathing margin inside the exact empty safe rectangle so zero pins/lines touch UI pills
        val availW = ((wF - safeLeft - safeRight) * 0.84f).coerceAtLeast(80f)
        val availH = ((hF - safeTop - safeBottom) * 0.80f).coerceAtLeast(80f)
        val neededPxPerM = min(availW / spanEastM.toFloat(), availH / spanNorthM.toFloat())
        val basePxPerM = basePxPerMeter().coerceAtLeast(0.01f)

        isOverviewMode = true
        isOverviewFreePan = false
        onOverviewFreePanChanged?.invoke(false)
        cancelAutoRecenter()
        overviewCenterLat = midLat
        overviewCenterLon = midLon
        camCenterLat = midLat
        camCenterLon = midLon
        overviewBearingOffsetDeg = 0f
        targetOverviewBearingOffsetDeg = 0f
        setExploring(true)
        targetBearingOffsetDeg = 0f
        userBearingOffsetDeg = 0f
        panOffsetNorthM = 0.0
        panOffsetEastM = 0.0
        userZoomFactor = (neededPxPerM / basePxPerM).coerceIn(0.0008f, 3.0f)
        targetZoomFactor = userZoomFactor
        invalidate()
        maybeFetchNearbyVectors()
    }

    fun exitOverview() {
        isOverviewMode = false
        isOverviewFreePan = false
        onOverviewFreePanChanged?.invoke(false)
        overviewCenterLat = Double.NaN
        overviewCenterLon = Double.NaN
        camCenterLat = Double.NaN
        camCenterLon = Double.NaN
        overviewBearingOffsetDeg = 0f
        targetOverviewBearingOffsetDeg = 0f
        setExploring(false)
        panOffsetNorthM = 0.0
        panOffsetEastM = 0.0
        targetBearingOffsetDeg = 0f
        targetZoomFactor = when (activeCamPresetIdx) {
            0 -> 3.85f
            1 -> 2.25f
            2 -> 0.45f
            else -> 0.18f
        }
        postInvalidateOnAnimation()
        maybeFetchNearbyVectors()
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

    fun updateRouteTrafficSegments(segments: List<Pair<List<Pair<Double, Double>>, Int>>) {
        trafficRouteSegments = segments
        if (visibility == VISIBLE) invalidate()
    }

    fun setNavigatingMode(active: Boolean) {
        if (isNavigatingMode != active) {
            isNavigatingMode = active
            if (visibility == VISIBLE) invalidate()
        }
    }

    fun updateNextTurnPoint(nextTurn: Pair<Double, Double>?) {
        nextTurnPoint = nextTurn
        if (visibility == VISIBLE) invalidate()
    }

    fun clearRoute() {
        isNavigatingMode = false
        routePoints = emptyList()
        trafficRouteSegments = emptyList()
        altRoutePolylines = emptyList()
        nextTurnPoint = null
        destPoint = null
        destLabel = ""
        exitOverview()
    }

    private fun basePxPerMeter(): Float {
        val baseMpp = when {
            curSpeedKmh > 80f -> 2.40f
            curSpeedKmh > 50f -> 1.65f
            curSpeedKmh > 25f -> 1.10f
            else -> 0.78f
        }
        return (1f / baseMpp) * (ctx.resources.displayMetrics.density / 1.5f).coerceIn(0.75f, 1.8f)
    }

    private fun currentPxPerMeter(): Float = basePxPerMeter() * userZoomFactor

    fun currentViewCenterPair(): Pair<Double, Double> = currentViewCenter()

    private fun currentViewCenter(): Pair<Double, Double> {
        if ((isOverviewMode || isUserExploring) && !camCenterLat.isNaN() && !camCenterLon.isNaN()) {
            return camCenterLat to camCenterLon
        }
        if (isOverviewMode && !overviewCenterLat.isNaN() && !overviewCenterLon.isNaN()) {
            return overviewCenterLat to overviewCenterLon
        }
        return dispLat to dispLon
    }

    private val vectorZoneCache = object : LinkedHashMap<String, Pair<List<VectorRoad>, List<VectorPlace>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<List<VectorRoad>, List<VectorPlace>>>?): Boolean = size > 12
    }
    @Volatile private var lastFetchZoomBucket: Int = -1

    private val offlineRegionalCities = listOf(
        VectorPlace("New Delhi", 2, 28.6139, 77.2090),
        VectorPlace("Ghaziabad", 2, 28.6692, 77.4538),
        VectorPlace("Noida", 2, 28.5355, 77.3910),
        VectorPlace("Greater Noida", 2, 28.4744, 77.5040),
        VectorPlace("Meerut", 2, 28.9845, 77.7064),
        VectorPlace("Modinagar", 2, 28.8315, 77.5810),
        VectorPlace("Muradnagar", 1, 28.7824, 77.5046),
        VectorPlace("Hapur", 2, 28.7306, 77.7759),
        VectorPlace("Indirapuram", 1, 28.6415, 77.3714),
        VectorPlace("Vaishali", 1, 28.6490, 77.3413),
        VectorPlace("Crossings Republik", 1, 28.6304, 77.4342),
        VectorPlace("Raj Nagar Ext", 1, 28.7041, 77.4280),
        VectorPlace("Gaur City", 1, 28.6064, 77.4295),
        VectorPlace("Pilkhuwa", 1, 28.7118, 77.6540),
        VectorPlace("Partapur", 1, 28.9182, 77.6485),
        VectorPlace("Gurugram", 2, 28.4595, 77.0266),
        VectorPlace("Faridabad", 2, 28.4089, 77.3178),
        VectorPlace("Sonipat", 2, 28.9931, 77.0151),
        VectorPlace("Panipat", 2, 29.3909, 76.9635),
        VectorPlace("Bulandshahr", 2, 28.4070, 77.8498),
        VectorPlace("Muzaffarnagar", 2, 29.4727, 77.7085),
        VectorPlace("Roorkee", 2, 29.8543, 77.8880),
        VectorPlace("Haridwar", 2, 29.9457, 78.1642),
        VectorPlace("Dehradun", 2, 30.3165, 78.0322),
        VectorPlace("Mathura", 2, 27.4924, 77.6737),
        VectorPlace("Agra", 2, 27.1767, 78.0081),
        VectorPlace("Aligarh", 2, 27.8974, 78.0880),
        VectorPlace("Jaipur", 2, 26.9124, 75.7873),
        VectorPlace("Chandigarh", 2, 30.7333, 76.7794),
        VectorPlace("Vasundhara", 1, 28.6606, 77.3724),
        VectorPlace("Sahibabad", 1, 28.6780, 77.3622),
        VectorPlace("Kaushambi", 1, 28.6456, 77.3243),
        VectorPlace("Mohan Nagar", 1, 28.6817, 77.3826),
        VectorPlace("Loni", 1, 28.7515, 77.2886),
        VectorPlace("Tronica City", 1, 28.7866, 77.2690),
        VectorPlace("Sector 62 Noida", 1, 28.6279, 77.3649),
        VectorPlace("Noida Ext", 1, 28.5900, 77.4460),
        VectorPlace("Dadri", 1, 28.5517, 77.5542),
        VectorPlace("Sikandrabad", 1, 28.4508, 77.6948),
        VectorPlace("Dasna", 1, 28.6785, 77.5262),
        VectorPlace("Dhaulana", 1, 28.6289, 77.6484),
        VectorPlace("Baghpat", 2, 28.9447, 77.2186),
        VectorPlace("Shahdara", 1, 28.6731, 77.2891),
        VectorPlace("Anand Vihar", 1, 28.6469, 77.3160),
        VectorPlace("Mayur Vihar", 1, 28.6091, 77.2974),
        VectorPlace("Dwarka", 1, 28.5921, 77.0460),
        VectorPlace("Rohini", 1, 28.7495, 77.0565),
        VectorPlace("Sardhana", 1, 29.1460, 77.6143),
        VectorPlace("Khatauli", 1, 29.2775, 77.7310)
    )

    private fun currentZoomBucket(): Int {
        val ppm = basePxPerMeter() * targetZoomFactor
        return when {
            isOverviewMode || ppm < 0.18f || activeCamPresetIdx >= 3 -> 2 // Wide / Overview / Zoom Out
            ppm < 0.72f || activeCamPresetIdx == 2 -> 1                   // Far (arterials + suburbs + wider places)
            else -> 0                                                     // Close / Medium (all local roads + colonies)
        }
    }

    private fun mergePlacesKeepingExisting(incoming: List<VectorPlace>, existing: List<VectorPlace>): List<VectorPlace> {
        if (existing.isEmpty()) return incoming
        if (incoming.isEmpty()) return existing
        val seen = HashSet<String>(incoming.size + existing.size)
        val merged = ArrayList<VectorPlace>(minOf(240, incoming.size + existing.size))
        for (p in incoming) {
            val k = p.name.trim().lowercase()
            if (k.isNotEmpty() && seen.add(k)) merged.add(p)
        }
        for (p in existing) {
            if (merged.size >= 240) break
            val k = p.name.trim().lowercase()
            if (k.isNotEmpty() && seen.add(k)) merged.add(p)
        }
        return merged
    }

    private fun zoneKey(lat: Double, lon: Double, bucket: Int): String {
        val step = when (bucket) {
            2 -> 0.18
            1 -> 0.045
            else -> 0.015
        }
        return "${bucket}_${(lat / step).roundToInt()}_${(lon / step).roundToInt()}"
    }

    private fun maybeFetchNearbyVectors() {
        if (!diskCacheLoaded) loadDiskVectorCacheAsync()
        if (visibility != VISIBLE) return
        val (cLat, cLon) = currentViewCenter()
        val bucket = currentZoomBucket()
        val key = zoneKey(cLat, cLon, bucket)

        // Instant 0ms restore from multi-zone RAM cache when toggling Overview <-> Car!
        synchronized(vectorZoneCache) {
            vectorZoneCache[key]?.let { (r, pl) ->
                if (lastFetchZoomBucket != bucket || cachedRoads.isEmpty()) {
                    cachedRoads = if (r.isNotEmpty()) r else cachedRoads
                    cachedPlaces = mergePlacesKeepingExisting(pl, cachedPlaces)
                    polyZoneCache[key]?.let { if (it.isNotEmpty()) cachedPolys = it }
                    lastFetchLat = cLat
                    lastFetchLon = cLon
                    lastFetchZoomBucket = bucket
                    postInvalidate()
                }
                return
            }
        }

        val now = System.currentTimeMillis()
        if (isFetchingVectors) return
        val movedM = if (lastFetchLat.isNaN()) Double.MAX_VALUE else approxDistM(lastFetchLat, lastFetchLon, cLat, cLon)
        val stale = (now - lastFetchMs) > 120_000L
        val bucketChanged = bucket != lastFetchZoomBucket
        val moveThresh = when (bucket) { 2 -> 8000.0; 1 -> 2200.0; else -> 700.0 }
        if (!bucketChanged && movedM < moveThresh && !stale && cachedRoads.isNotEmpty()) return
        if (!bucketChanged && now - lastFetchMs < 4_000L) return

        isFetchingVectors = true
        lastFetchMs = now
        vectorExec.execute {
            try {
                val ofm = OpenFreeMapVectors.fetchVectors(ctx, cLat, cLon, bucket)
                val (roads, places) = if (ofm.roads.isNotEmpty() || ofm.places.isNotEmpty()) {
                    ofm.roads.map { VectorRoad(it.name, it.tier, it.pts, it.hash) } to
                        ofm.places.map { VectorPlace(it.name, it.kind, it.lat, it.lon, it.normName) }
                } else {
                    fetchOverpassVectors(cLat, cLon, bucket)
                }
                if (ofm.polys.isNotEmpty()) {
                    synchronized(vectorZoneCache) { polyZoneCache[key] = ofm.polys }
                    cachedPolys = ofm.polys
                }
                if (roads.isNotEmpty() || places.isNotEmpty()) {
                    val keptRoads = if (roads.isNotEmpty()) roads else cachedRoads
                    val keptPlaces = mergePlacesKeepingExisting(places, cachedPlaces)
                    synchronized(vectorZoneCache) { vectorZoneCache[key] = keptRoads to keptPlaces }
                    cachedRoads = keptRoads
                    cachedPlaces = keptPlaces
                    lastFetchLat = cLat
                    lastFetchLon = cLon
                    lastFetchZoomBucket = bucket
                    postInvalidate()
                    if (bucket == 0) prefetchZoomBucketsAsync(cLat, cLon)
                } else if (cachedRoads.isEmpty()) {
                    removeCallbacks(retryVectorFetchRunnable); postDelayed(retryVectorFetchRunnable, 5500L)
                }
            } catch (_: Exception) {
                if (cachedRoads.isEmpty()) {
                    removeCallbacks(retryVectorFetchRunnable); postDelayed(retryVectorFetchRunnable, 5500L)
                }
            } finally {
                isFetchingVectors = false
            }
        }
    }

    private fun raceOverpassQuery(query: String, timeoutMs: Long): String? {
        val bodyStr = "data=" + URLEncoder.encode(query, "UTF-8")
        val mediaType = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
        val endpoints = listOf(
            "https://overpass.kumi.systems/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
            "https://overpass-api.de/api/interpreter"
        )
        val winner = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val calls = ArrayList<okhttp3.Call>(endpoints.size)
        for (ep in endpoints) {
            val req = Request.Builder()
                .url(ep)
                .post(bodyStr.toRequestBody(mediaType))
                .header("User-Agent", "VektorCarDash/10.5")
                .build()
            val call = TurboNetwork.backgroundClient.newCall(req)
            calls.add(call)
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.use { resp ->
                        if (resp.isSuccessful) {
                            val txt = resp.body?.string()
                            if (!txt.isNullOrBlank() && txt.contains("\"elements\"")) {
                                if (winner.compareAndSet(null, txt)) {
                                    latch.countDown()
                                }
                            }
                        }
                    }
                }
            })
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}
        for (c in calls) {
            try { c.cancel() } catch (_: Exception) {}
        }
        return winner.get()
    }

    private fun fetchOverpassVectors(lat: Double, lon: Double, zoomBucket: Int): Pair<List<VectorRoad>, List<VectorPlace>> {
        // Independent fast Places query (never blocked or timed out by heavy highway ways!)
        val placesQuery = when (zoomBucket) {
            2 -> """
                [out:json][timeout:8];
                (
                  nwr["place"~"^(city|town|suburb)$"](around:38000,$lat,$lon);
                  nwr["place"~"^(neighbourhood|locality|quarter|village)$"](around:16000,$lat,$lon);
                );
                out center;
            """.trimIndent()
            1 -> """
                [out:json][timeout:8];
                nwr["place"~"^(city|town|suburb|neighbourhood|locality|quarter|village)$"](around:14000,$lat,$lon);
                out center;
            """.trimIndent()
            else -> """
                [out:json][timeout:8];
                (
                  nwr["place"~"^(city|town|suburb|neighbourhood|locality|quarter|village)$"](around:5500,$lat,$lon);
                  node["amenity"~"^(hospital|fuel)$"](around:2200,$lat,$lon);
                  node["railway"="station"](around:3500,$lat,$lon);
                );
                out center;
            """.trimIndent()
        }
        // Independent lean Roads query (fast tight radius to avoid HTTP 504)
        val roadsQuery = when (zoomBucket) {
            2 -> """
                [out:json][timeout:8];
                way["highway"~"^(motorway|trunk)$"](around:16000,$lat,$lon);
                out geom 200;
            """.trimIndent()
            1 -> """
                [out:json][timeout:8];
                way["highway"~"^(motorway|trunk|primary|secondary)$"](around:4800,$lat,$lon);
                out geom 220;
            """.trimIndent()
            else -> """
                [out:json][timeout:8];
                way["highway"~"^(motorway|trunk|primary|secondary|tertiary|residential|unclassified)$"](around:2000,$lat,$lon);
                out geom 320;
            """.trimIndent()
        }

        val placesRef = AtomicReference<List<VectorPlace>>(emptyList())
        val roadsRef = AtomicReference<List<VectorRoad>>(emptyList())
        val rawRoadsRef = AtomicReference<String?>(null)
        val bothLatch = CountDownLatch(2)

        vectorSubExec.execute {
            try {
                val pJson = raceOverpassQuery(placesQuery, 7000L)
                if (!pJson.isNullOrBlank()) {
                    val (_, pls) = parseOverpassJson(pJson)
                    if (pls.isNotEmpty()) {
                        placesRef.set(pls)
                        // Render places immediately without waiting for roads!
                        cachedPlaces = mergePlacesKeepingExisting(pls, cachedPlaces)
                        postInvalidate()
                    }
                }
            } catch (_: Exception) {
            } finally {
                bothLatch.countDown()
            }
        }

        vectorSubExec.execute {
            try {
                val rJson = raceOverpassQuery(roadsQuery, 7000L)
                if (!rJson.isNullOrBlank()) {
                    val (rds, _) = parseOverpassJson(rJson)
                    if (rds.isNotEmpty()) {
                        roadsRef.set(rds)
                        rawRoadsRef.set(rJson)
                    }
                }
            } catch (_: Exception) {
            } finally {
                bothLatch.countDown()
            }
        }

        try {
            bothLatch.await(7500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}

        val roads = roadsRef.get()
        val places = placesRef.get()
        android.util.Log.d("VektorMap", "Overpass b=$zoomBucket -> roads=${roads.size}, places=${places.size}")
        if (zoomBucket == 0 && roads.isNotEmpty()) {
            rawRoadsRef.get()?.let { raw ->
                try { File(ctx.cacheDir, "lite_roads_cache.json").writeText(raw, Charsets.UTF_8) } catch (_: Exception) {}
            }
        }
        return roads to places
    }

    @Volatile private var lastPrefetchKey: String = ""
    private fun prefetchZoomBucketsAsync(lat: Double, lon: Double) {
        val pKey = "${(lat * 20).roundToInt()}_${(lon * 20).roundToInt()}"
        if (pKey == lastPrefetchKey) return
        lastPrefetchKey = pKey
        vectorSubExec.execute {
            try {
                for (b in 1..2) {
                    val key = zoneKey(lat, lon, b)
                    val already = synchronized(vectorZoneCache) { vectorZoneCache.containsKey(key) }
                    if (already) continue
                    val ofm = OpenFreeMapVectors.fetchVectors(ctx, lat, lon, b)
                    if (ofm.roads.isNotEmpty() || ofm.places.isNotEmpty()) {
                        val r = ofm.roads.map { VectorRoad(it.name, it.tier, it.pts, it.hash) }
                        val pl = ofm.places.map { VectorPlace(it.name, it.kind, it.lat, it.lon, it.normName) }
                        synchronized(vectorZoneCache) {
                            vectorZoneCache[key] = r to pl
                            if (ofm.polys.isNotEmpty()) polyZoneCache[key] = ofm.polys
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun parseOverpassJson(jsonStr: String): Pair<List<VectorRoad>, List<VectorPlace>> {
        val root = JSONObject(jsonStr)
        val elements = root.optJSONArray("elements") ?: return emptyList<VectorRoad>() to emptyList()
        val roads = ArrayList<VectorRoad>(320)
        val places = ArrayList<VectorPlace>(64)

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val type = el.optString("type")
            val tags = el.optJSONObject("tags") ?: continue
            if (type == "way" && tags.has("highway")) {
                val hw = tags.optString("highway")
                val tier = when (hw) {
                    "motorway", "trunk" -> 3
                    "primary", "secondary" -> 2
                    "tertiary" -> 1
                    else -> 0
                }
                val geom = el.optJSONArray("geometry") ?: continue
                if (geom.length() < 2) continue
                val pts = DoubleArray(geom.length() * 2)
                var wIdx = 0
                for (j in 0 until geom.length()) {
                    val gp = geom.optJSONObject(j) ?: continue
                    pts[wIdx++] = gp.optDouble("lat")
                    pts[wIdx++] = gp.optDouble("lon")
                }
                val finalPts = if (wIdx == pts.size) pts else pts.copyOf(wIdx)
                val name = tags.optString("name", "").trim()
                val hCode = el.optLong("id", i.toLong()).hashCode()
                if (finalPts.size >= 4) roads.add(VectorRoad(name, tier, finalPts, hCode))
            } else if (type == "node" || tags.has("place")) {
                val name = tags.optString("name", "").trim()
                if (name.isBlank()) continue
                val center = el.optJSONObject("center")
                val nLat = if (center != null) center.optDouble("lat", Double.NaN) else el.optDouble("lat", Double.NaN)
                val nLon = if (center != null) center.optDouble("lon", Double.NaN) else el.optDouble("lon", Double.NaN)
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

        // Snappy 60 FPS interpolation for position, heading, rotation offset & zoom (~130ms preset transitions)
        val dLat = curLat - dispLat
        val dLon = curLon - dispLon
        dispLat += dLat * 0.32
        dispLon += dLon * 0.32

        var dBrg = curBearing - dispBearing
        while (dBrg > 180f) dBrg -= 360f
        while (dBrg < -180f) dBrg += 360f
        dispBearing = ((dispBearing + dBrg * 0.30f) % 360f + 360f) % 360f

        var dRot = targetBearingOffsetDeg - userBearingOffsetDeg
        while (dRot > 180f) dRot -= 360f
        while (dRot < -180f) dRot += 360f
        if (abs(dRot) < 0.4f) {
            userBearingOffsetDeg = targetBearingOffsetDeg
            dRot = 0f
        } else {
            userBearingOffsetDeg = ((userBearingOffsetDeg + dRot * 0.36f) % 360f + 360f) % 360f
        }

        val dZoom = targetZoomFactor - userZoomFactor
        if (abs(dZoom) < 0.01f) {
            userZoomFactor = targetZoomFactor
        } else {
            userZoomFactor += dZoom * 0.38f
        }

        val dTilt = targetTiltFactor - tiltFactor
        if (abs(dTilt) < 0.01f) {
            tiltFactor = targetTiltFactor
        } else {
            tiltFactor += dTilt * 0.38f
        }

        val isZoomAnimating = abs(dZoom) > 0.02f || abs(dTilt) > 0.02f || abs(dRot) > 1.0f
        if (abs(dLat) > 2e-6 || abs(dLon) > 2e-6 || abs(dBrg) > 0.5f || abs(dRot) > 0.4f || abs(dZoom) > 0.01f || abs(dTilt) > 0.01f) {
            postInvalidateOnAnimation()
        }

        val p = AppConfig.getPalette(ctx)
        val isDark = p.isDark
        val dp1 = ctx.resources.displayMetrics.density
        val activeAccent = p.primary

        // 1. Ultra-Fast Flat Monotone Vector Map Background (0 shader allocations per frame, 100% UI-matched)
        canvas.drawColor(p.bgRoot)

        val pxPerMeter = currentPxPerMeter()
        val effTilt = if (isOverviewMode) 0f else tiltFactor.coerceIn(0f, 1f)
        val anchorX = if (isOverviewMode && overviewLeftPx >= 0f && overviewRightPx >= 0f) {
            overviewLeftPx + (w - overviewLeftPx - overviewRightPx) * 0.5f
        } else {
            w * 0.5f
        }
        val anchorY = when {
            isOverviewMode && overviewTopPx >= 0f && overviewBottomPx >= 0f -> {
                overviewTopPx + (h - overviewTopPx - overviewBottomPx) * 0.5f
            }
            isOverviewMode -> h * (0.24f + (1f - 0.24f - overviewBottomInsetFraction) * 0.5f)
            isUserExploring -> h * 0.52f
            else -> h * (0.64f + effTilt * 0.13f)
        }
        val effectiveBrg = Math.toRadians(effectiveDisplayBearingDeg().toDouble())
        val cosB = cos(effectiveBrg)
        val sinB = sin(effectiveBrg)
        val (camLat, camLon) = currentViewCenter()
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(camLat)).coerceAtLeast(0.2)

        // Continuous projective 3D tilt: 0% = flat 2D (0°), 100% = ultra-deep 3D driving view (72°)
        val horizonDist = h * 0.90f
        val yComp = 1.0f - effTilt * 0.64f
        val perspStrength = effTilt * 1.15f
        val isInteracting = isDragging || scaleDetector.isInProgress
        val isFar3D = pxPerMeter < 1.15f
        var projX = 0f
        var projY = 0f
        fun projectFast(lat: Double, lon: Double) {
            val northM = (lat - camLat) * metersPerDegLat
            val eastM = (lon - camLon) * metersPerDegLon
            val forwardM = northM * cosB + eastM * sinB
            val rightM = -northM * sinB + eastM * cosB
            val rawX = (rightM * pxPerMeter).toFloat()
            val rawY = (forwardM * pxPerMeter).toFloat()
            if (effTilt < 0.01f) {
                projX = anchorX + rawX
                projY = anchorY - rawY
                return
            }
            val tiltedY = rawY * yComp
            val depthDenom = (1f + (tiltedY / horizonDist) * perspStrength).coerceIn(0.35f, 3.0f)
            val perspScale = 1f / depthDenom
            projX = anchorX + rawX * perspScale
            projY = anchorY - tiltedY * perspScale
        }
        fun project(lat: Double, lon: Double): Pair<Float, Float> {
            projectFast(lat, lon)
            return projX to projY
        }

        // 2. Subtle Monotone World-Anchored Reference Grid (batched into 1 drawPath for minimal GPU overhead)
        val gridBaseAlpha = if (isDark) 0x14 else 0x10
        val gridRgb = p.primary and 0xFFFFFF
        val gridStepM = when {
            pxPerMeter < 0.003f -> 250_000.0
            pxPerMeter < 0.012f -> 80_000.0
            pxPerMeter < 0.04f -> 20_000.0
            pxPerMeter < 0.08f -> 4_000.0
            pxPerMeter < 0.25f -> 1_000.0
            else -> 150.0
        }
        val baseNorthIdx = floor((camLat * metersPerDegLat) / gridStepM).toLong()
        val baseEastIdx = floor((camLon * metersPerDegLon) / gridStepM).toLong()
        val halfSpan = if (isOverviewMode) -1 else if (pxPerMeter < 0.02f) 6 else 8
        if (halfSpan >= 0) {
            gridPath.reset()
            for (i in -halfSpan..halfSpan) {
                val lineLat = ((baseNorthIdx + i) * gridStepM) / metersPerDegLat
                val lonA = ((baseEastIdx - halfSpan) * gridStepM) / metersPerDegLon
                val lonB = ((baseEastIdx + halfSpan) * gridStepM) / metersPerDegLon
                projectFast(lineLat, lonA); val x1 = projX; val y1 = projY
                projectFast(lineLat, lonB); val x2 = projX; val y2 = projY
                gridPath.moveTo(x1, y1)
                gridPath.lineTo(x2, y2)
            }
            for (j in -halfSpan..halfSpan) {
                val lineLon = ((baseEastIdx + j) * gridStepM) / metersPerDegLon
                val latA = ((baseNorthIdx - halfSpan) * gridStepM) / metersPerDegLat
                val latB = ((baseNorthIdx + halfSpan) * gridStepM) / metersPerDegLat
                projectFast(latA, lineLon); val x1 = projX; val y1 = projY
                projectFast(latB, lineLon); val x2 = projX; val y2 = projY
                gridPath.moveTo(x1, y1)
                gridPath.lineTo(x2, y2)
            }
            gridPaint.color = (gridBaseAlpha shl 24) or gridRgb
            canvas.drawPath(gridPath, gridPaint)
        }

        // 2.5 Flat 2D Area & Building Blocks — BATCHED into 4 Path draw calls (was up to 900 calls/frame!)
        val polys = cachedPolys
        if (AppConfig.isMapAreaBlocksEnabled(ctx) && !isOverviewMode && pxPerMeter >= 1.15f && polys.isNotEmpty()) {
            val colLanduse = AppConfig.blendColors(p.bgRoot, if (isDark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(), if (isDark) 0.055f else 0.045f)
            val colPark = AppConfig.blendColors(p.bgRoot, if (isDark) 0xFF22C55E.toInt() else 0xFF16A34A.toInt(), if (isDark) 0.14f else 0.14f)
            val colWater = AppConfig.blendColors(p.bgRoot, if (isDark) 0xFF38BDF8.toInt() else 0xFF0284C7.toInt(), if (isDark) 0.20f else 0.18f)
            val colBuilding = AppConfig.blendColors(p.bgRoot, if (isDark) 0xFF94A3B8.toInt() else 0xFF64748B.toInt(), if (isDark) 0.16f else 0.14f)
            val colBuildingStroke = AppConfig.blendColors(p.bgRoot, if (isDark) 0xFFCBD5E1.toInt() else 0xFF475569.toInt(), if (isDark) 0.24f else 0.20f)
            val polyMinStep = if (isInteracting) 4.2f else if (isFar3D) 2.5f else 1.5f
            val skipBuildings = isOverviewMode || pxPerMeter < 1.15f
            for (bi in 0..3) batchPolyPaths[bi].reset()
            var hasKind0 = false; var hasKind1 = false; var hasKind2 = false; var hasKind3 = false
            for (poly in polys) {
                if (poly.kind == 3 && skipBuildings) continue
                val arr = poly.pts
                val nPairs = arr.size ushr 1
                if (nPairs < 3) continue
                polyPath.reset()
                var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
                var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                var lastX = 0f; var lastY = 0f
                var k = 0
                while (k < arr.size) {
                    projectFast(arr[k], arr[k + 1])
                    val px = projX; val py = projY
                    if (k == 0) {
                        polyPath.moveTo(px, py)
                        lastX = px; lastY = py
                    } else if (k >= arr.size - 2 || abs(px - lastX) + abs(py - lastY) >= polyMinStep) {
                        polyPath.lineTo(px, py)
                        lastX = px; lastY = py
                    }
                    if (px < minX) minX = px; if (px > maxX) maxX = px
                    if (py < minY) minY = py; if (py > maxY) maxY = py
                    k += 2
                }
                if (maxX < -60f || minX > w + 60f || maxY < -60f || minY > h + 60f) continue
                if ((maxX - minX) < 2.5f && (maxY - minY) < 2.5f) continue
                polyPath.close()
                val slot = poly.kind.coerceIn(0, 3)
                batchPolyPaths[slot].addPath(polyPath)
                when (slot) {
                    0 -> hasKind0 = true
                    1 -> hasKind1 = true
                    2 -> hasKind2 = true
                    else -> hasKind3 = true
                }
            }
            if (hasKind0) { polyFillPaint.color = colLanduse; canvas.drawPath(batchPolyPaths[0], polyFillPaint) }
            if (hasKind1) { polyFillPaint.color = colPark; canvas.drawPath(batchPolyPaths[1], polyFillPaint) }
            if (hasKind2) { polyFillPaint.color = colWater; canvas.drawPath(batchPolyPaths[2], polyFillPaint) }
            if (hasKind3) {
                polyFillPaint.color = colBuilding
                canvas.drawPath(batchPolyPaths[3], polyFillPaint)
                if (!isInteracting && pxPerMeter >= 1.15f) {
                    polyStrokePaint.color = colBuildingStroke
                    canvas.drawPath(batchPolyPaths[3], polyStrokePaint)
                }
            }
        }

        // 3. Draw Real Nearby Vector Roads + Crisp Live Traffic Overlay — BATCHED into 4 road + 3 traffic drawPath calls!
        val roads = cachedRoads
        placedLabelCount = 0
        namedRoadCandidatesPool.clear()
        val namedRoadCandidates = namedRoadCandidatesPool
        val trafficBucket = (System.currentTimeMillis() / 300_000L).toInt()
        val roadCol3 = if (isDark) 0xFF64748B.toInt() else 0xFF475569.toInt()
        val roadCol2 = if (isDark) 0xFF4B5563.toInt() else 0xFF64748B.toInt()
        val roadCol1 = if (isDark) 0xFF3A414D.toInt() else 0xFF94A3B8.toInt()
        val roadCol0 = if (isDark) 0xFF2E343E.toInt() else 0xFFCBD5E1.toInt()
        val skipTier0 = isOverviewMode || pxPerMeter < 1.15f
        val skipTier1 = isOverviewMode || pxPerMeter < 0.14f
        val skipTier2 = pxPerMeter < 0.015f
        val skipTier3 = pxPerMeter < 0.002f
        val fastMotion = isInteracting || isZoomAnimating
        val roadMinStep = when {
            fastMotion -> 5.5f
            pxPerMeter < 0.25f -> 4.2f
            isFar3D -> 2.8f
            else -> 1.4f
        }
        val minRoadPx = when {
            fastMotion -> 7.0f
            pxPerMeter < 0.25f -> 8.0f
            pxPerMeter < 0.72f -> 4.5f
            else -> 1.8f
        }
        val zoomScale = (pxPerMeter / 0.8f).coerceIn(0.45f, 2.2f)
        val drawTrafficNow = !fastMotion && !isOverviewMode && isTrafficVisible && pxPerMeter >= 0.55f
        if (fastMotion) {
            mapRoadPaint.strokeJoin = Paint.Join.BEVEL
            mapRoadPaint.strokeCap = Paint.Cap.BUTT
        } else {
            mapRoadPaint.strokeJoin = Paint.Join.ROUND
            mapRoadPaint.strokeCap = Paint.Cap.ROUND
        }

        for (ti in 0..3) batchRoadPaths[ti].reset()
        if (drawTrafficNow) for (fi in 0..2) batchTrafficPaths[fi].reset()
        var hasRoad0 = false; var hasRoad1 = false; var hasRoad2 = false; var hasRoad3 = false
        var hasTraf0 = false; var hasTraf1 = false; var hasTraf2 = false

        for (road in roads) {
            if (road.tier == 0 && skipTier0) continue
            if (road.tier == 1 && skipTier1) continue
            if (road.tier == 2 && skipTier2) continue
            if (road.tier == 3 && skipTier3) continue
            val arr = road.pts
            if (arr.size < 4) continue

            roadPath.reset()
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var midX = 0f
            var midY = 0f
            val midOff = ((arr.size / 4) * 2)
            var lastX = 0f; var lastY = 0f
            var k = 0
            while (k < arr.size) {
                projectFast(arr[k], arr[k + 1])
                val rx = projX; val ry = projY
                if (k == 0) {
                    roadPath.moveTo(rx, ry)
                    lastX = rx; lastY = ry
                } else if (k >= arr.size - 2 || abs(rx - lastX) + abs(ry - lastY) >= roadMinStep) {
                    roadPath.lineTo(rx, ry)
                    lastX = rx; lastY = ry
                }
                if (k == midOff) {
                    midX = rx
                    midY = ry
                }
                if (rx < minX) minX = rx; if (rx > maxX) maxX = rx
                if (ry < minY) minY = ry; if (ry > maxY) maxY = ry
                k += 2
            }
            if (maxX < -80f || minX > w + 80f || maxY < -80f || minY > h + 80f) continue
            if ((maxX - minX) < minRoadPx && (maxY - minY) < minRoadPx) continue

            val tSlot = road.tier.coerceIn(0, 3)
            batchRoadPaths[tSlot].addPath(roadPath)
            when (tSlot) {
                0 -> hasRoad0 = true
                1 -> hasRoad1 = true
                2 -> hasRoad2 = true
                else -> hasRoad3 = true
            }

            // Real live traffic is rendered on route segments; surrounding roads stay clean neutral.

            if (road.name.isNotEmpty() && road.tier >= 1 && midX in 60f..(w - 60f) && midY in 90f..(h - 60f)) {
                namedRoadCandidates.add(Triple(road.name, midX, midY))
            }
        }
        // Render all roads lower-tier -> highway in at most 4 GPU draw commands
        if (hasRoad0) { mapRoadPaint.strokeWidth = 2.1f * dp1 * zoomScale; mapRoadPaint.color = roadCol0; canvas.drawPath(batchRoadPaths[0], mapRoadPaint) }
        if (hasRoad1) { mapRoadPaint.strokeWidth = 3.4f * dp1 * zoomScale; mapRoadPaint.color = roadCol1; canvas.drawPath(batchRoadPaths[1], mapRoadPaint) }
        if (hasRoad2) { mapRoadPaint.strokeWidth = 5.2f * dp1 * zoomScale; mapRoadPaint.color = roadCol2; canvas.drawPath(batchRoadPaths[2], mapRoadPaint) }
        if (hasRoad3) { mapRoadPaint.strokeWidth = 7.5f * dp1 * zoomScale; mapRoadPaint.color = roadCol3; canvas.drawPath(batchRoadPaths[3], mapRoadPaint) }
        // Render live traffic overlays in at most 3 GPU draw commands
        if (drawTrafficNow) {
            dimTrafficPaint.strokeWidth = (3.4f * dp1 * zoomScale * 0.68f).coerceAtLeast(2.4f * dp1)
            if (hasTraf2) { dimTrafficPaint.color = if (isDark) 0x4822C55E.toInt() else 0x5016A34A.toInt(); canvas.drawPath(batchTrafficPaths[2], dimTrafficPaint) }
            if (hasTraf1) { dimTrafficPaint.color = if (isDark) 0x55F59E0B.toInt() else 0x60D97706.toInt(); canvas.drawPath(batchTrafficPaths[1], dimTrafficPaint) }
            if (hasTraf0) { dimTrafficPaint.color = if (isDark) 0x58EF4444.toInt() else 0x62DC2626.toInt(); canvas.drawPath(batchTrafficPaths[0], dimTrafficPaint) }
        }

        // 4. Dimmed Alternate Routes + Active Route Ribbon (Live Traffic-Colored Segments, zero-alloc projectFast)
        if (altRoutePolylines.isNotEmpty()) {
            roadGlowPaint.strokeWidth = 7.5f * dp1
            roadGlowPaint.color = if (isDark) 0x5594A3B8.toInt() else 0x6664748B.toInt()
            for (alt in altRoutePolylines) {
                if (alt.size < 2) continue
                roadPath.reset()
                for (k in alt.indices) {
                    projectFast(alt[k].first, alt[k].second)
                    if (k == 0) roadPath.moveTo(projX, projY) else roadPath.lineTo(projX, projY)
                }
                canvas.drawPath(roadPath, roadGlowPaint)
            }
        }
        val pts = routePoints
        val tSegs = trafficRouteSegments
        if (pts.size >= 2) {
            // Google Maps-style live route trimming: while navigating (non-overview), start route ribbon at car's snapped GPS point
            var trimStartIdx = 0
            var snapLat = pts[0].first
            var snapLon = pts[0].second
            var hasSnapTrim = false
            if (!hasCustomRouteOrigin) {
                val mPerDegLat = 111_132.92
                val mPerDegLon = 111_412.84 * kotlin.math.cos(Math.toRadians(dispLat))
                var bestD = Double.MAX_VALUE
                var bestSeg = 0
                var bestLat = dispLat
                var bestLon = dispLon
                for (i in 0 until pts.size - 1) {
                    val ax = (pts[i].second - dispLon) * mPerDegLon
                    val ay = (pts[i].first - dispLat) * mPerDegLat
                    val bx = (pts[i + 1].second - dispLon) * mPerDegLon
                    val by = (pts[i + 1].first - dispLat) * mPerDegLat
                    val dx = bx - ax
                    val dy = by - ay
                    val lenSq = dx * dx + dy * dy
                    val t = if (lenSq > 1e-6) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
                    val px = ax + t * dx
                    val py = ay + t * dy
                    val d = kotlin.math.sqrt(px * px + py * py)
                    if (d < bestD) {
                        bestD = d
                        bestSeg = i
                        bestLat = pts[i].first + t * (pts[i + 1].first - pts[i].first)
                        bestLon = pts[i].second + t * (pts[i + 1].second - pts[i].second)
                    }
                }
                if (bestD <= 120.0) {
                    trimStartIdx = bestSeg + 1
                    snapLat = bestLat
                    snapLon = bestLon
                    hasSnapTrim = true
                }
            }

            // Fixed semantic navigation route color (never altered by media monotone accent)
            val navRouteBlue = if (isDark) 0xFF2589FF.toInt() else 0xFF0066CC.toInt()
            routePath.reset()
            var lastRx = 0f; var lastRy = 0f
            if (hasSnapTrim) {
                projectFast(snapLat, snapLon)
                routePath.moveTo(projX, projY)
                lastRx = projX; lastRy = projY
                for (k in trimStartIdx until pts.size) {
                    projectFast(pts[k].first, pts[k].second)
                    if (k == pts.lastIndex || abs(projX - lastRx) + abs(projY - lastRy) >= 1.5f) {
                        routePath.lineTo(projX, projY)
                        lastRx = projX; lastRy = projY
                    }
                }
            } else {
                for (k in pts.indices) {
                    projectFast(pts[k].first, pts[k].second)
                    if (k == 0) {
                        routePath.moveTo(projX, projY)
                        lastRx = projX; lastRy = projY
                    } else if (k == pts.lastIndex || abs(projX - lastRx) + abs(projY - lastRy) >= 1.5f) {
                        routePath.lineTo(projX, projY)
                        lastRx = projX; lastRy = projY
                    }
                }
            }
            roadBasePaint.strokeWidth = 22f * dp1
            roadBasePaint.color = (0x36 shl 24) or (navRouteBlue and 0xFFFFFF)
            canvas.drawPath(routePath, roadBasePaint)

            if (isTrafficVisible && tSegs.isNotEmpty()) {
                // Semantic live traffic segments: Nav Blue (smooth), Amber (slow), Red (jam)
                roadGlowPaint.strokeWidth = 12.5f * dp1
                var runningVertIdx = 0
                for ((segPts, segColor) in tSegs) {
                    val segLen = (segPts.size - 1).coerceAtLeast(0)
                    val segEndIdx = runningVertIdx + segLen
                    if (segPts.size >= 2 && (!hasSnapTrim || segEndIdx >= trimStartIdx)) {
                        val localStart = if (hasSnapTrim && runningVertIdx < trimStartIdx) {
                            (trimStartIdx - runningVertIdx).coerceIn(0, segPts.lastIndex)
                        } else 0
                        roadPath.reset()
                        if (hasSnapTrim && runningVertIdx < trimStartIdx) {
                            projectFast(snapLat, snapLon)
                            roadPath.moveTo(projX, projY)
                            for (k in localStart until segPts.size) {
                                projectFast(segPts[k].first, segPts[k].second)
                                roadPath.lineTo(projX, projY)
                            }
                        } else {
                            for (k in segPts.indices) {
                                projectFast(segPts[k].first, segPts[k].second)
                                if (k == 0) roadPath.moveTo(projX, projY) else roadPath.lineTo(projX, projY)
                            }
                        }
                        val isDefaultBlue = (segColor and 0xFFFFFF) == 0x1A73E8 || (segColor and 0xFFFFFF) == 0x0A84FF
                        roadGlowPaint.color = if (isDefaultBlue) navRouteBlue else segColor
                        canvas.drawPath(roadPath, roadGlowPaint)
                    }
                    runningVertIdx = segEndIdx
                }
            } else {
                roadGlowPaint.strokeWidth = 12.5f * dp1
                roadGlowPaint.color = navRouteBlue
                canvas.drawPath(routePath, roadGlowPaint)
            }

            // Crisp bright inner highway centerline
            roadCorePaint.strokeWidth = 3.2f * dp1
            roadCorePaint.color = if (isDark) 0xB8FFFFFF.toInt() else 0xDDFFFFFF.toInt()
            canvas.drawPath(routePath, roadCorePaint)

            // Upcoming Turn Beacon Ring
            nextTurnPoint?.let { (tLat, tLon) ->
                projectFast(tLat, tLon)
                val tx = projX; val ty = projY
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
                projectFast(dLat2, dLon2)
                val dx = projX; val dy = projY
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
                projectFast(lat, lon)
                if (!started) {
                    routePath.moveTo(projX, projY)
                    started = true
                } else {
                    routePath.lineTo(projX, projY)
                }
            }
            trailPaint.color = (0x88 shl 24) or (activeAccent and 0xFFFFFF)
            canvas.drawPath(routePath, trailPaint)
        }

        // 5. Nearby Places / Colonies / Landmarks + Non-Overlapping Street Names (Deduped, capped for fast Zoom-Out)
        drawnPlaceNamesPool.clear()
        val maxPlaces = if (fastMotion) 12 else if (pxPerMeter < 0.25f) 18 else if (isFar3D) 22 else 30
        // Always show major offline regional cities/towns in Overview, Far, or Zoom Out (0ms Frame-1 labels!)
        if (isOverviewMode || activeCamPresetIdx >= 2 || pxPerMeter < 0.95f) {
            val regionalList = if (bundledOfflinePlaces.isNotEmpty()) bundledOfflinePlaces else offlineRegionalCities
            for (city in regionalList) {
                if (drawnPlaceNamesPool.size >= maxPlaces) break
                if (city.kind < 2 && fastMotion) continue
                if (city.normName in drawnPlaceNamesPool) continue
                projectFast(city.lat, city.lon)
                val cx = projX; val cy = projY
                if (cx < 20f || cx > w - 20f || cy < 52f || cy > h - 22f) continue
                val cSz = if (city.kind >= 2) 12.5f * dp1 else 11f * dp1
                if (drawMapLabel(canvas, city.name, cx, cy, cSz, isDark, isHighlight = city.kind >= 2, dp1 = dp1)) {
                    drawnPlaceNamesPool.add(city.normName)
                    accentPaint.style = Paint.Style.FILL
                    accentPaint.color = if (isDark) 0xCC94A3B8.toInt() else 0xCC475569.toInt()
                    canvas.drawCircle(cx, cy + 7f * dp1, 2.6f * dp1, accentPaint)
                }
            }
        }
        val places = cachedPlaces
        for (pl in places) {
            if (drawnPlaceNamesPool.size >= maxPlaces) break
            if (pl.kind == 0 && (isOverviewMode || pxPerMeter < 1.15f)) continue
            projectFast(pl.lat, pl.lon)
            val px = projX; val py = projY
            if (px !in 24f..(w - 24f) || py !in 60f..(h - 26f)) continue
            if (pl.normName in drawnPlaceNamesPool) continue
            val textSz = when (pl.kind) {
                2 -> 12.5f * dp1
                1 -> 11f * dp1
                else -> 10f * dp1
            }
            if (drawMapLabel(canvas, pl.name, px, py, textSz, isDark, isHighlight = pl.kind == 2, dp1 = dp1)) {
                drawnPlaceNamesPool.add(pl.normName)
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = if (pl.kind == 0) activeAccent else (if (isDark) 0xAA94A3B8.toInt() else 0xAA475569.toInt())
                canvas.drawCircle(px, py + 7f * dp1, 2.8f * dp1, accentPaint)
            }
        }
        drawnRoadNamesPool.clear()
        val drawnRoadNames = drawnRoadNamesPool
        val maxRoadLabels = if (isInteracting) 5 else 10
        for ((rName, rx, ry) in namedRoadCandidates) {
            if (drawnRoadNames.size >= maxRoadLabels) break
            if (!drawnRoadNames.add(rName)) continue
            drawMapLabel(canvas, rName, rx, ry, 10f * dp1, isDark, isHighlight = false, dp1 = dp1)
        }

        // 6. Hyundai Elite i20 True 12-Angle 3D Orbit Sprite (never flips upside down) + Road-Matched Scale
        projectFast(dispLat, dispLon)
        val carX = projX; val carY = projY
        val chevronRot = ((dispBearing - effectiveDisplayBearingDeg()) % 360f + 360f) % 360f
        val useArrowOnly = AppConfig.getCarAvatarStyle(ctx) == CarAvatarStyle.ARROW
        ensureI20Sprites()
        val is3DTilt = effTilt >= 0.25f
        val orbitIdx = ((chevronRot / 30f).roundToInt() % 12 + 12) % 12
        val carBmp = if (useArrowOnly) null else if (is3DTilt) {
            val ring = if (activeCamPresetIdx <= 1) i20Bmps3DMid[orbitIdx] else i20Bmps3D[orbitIdx]
            ring ?: i20Bmps3D[orbitIdx] ?: i20Bmp2D
        } else i20Bmp2D
        if (carBmp != null) {
            val roadScale = (pxPerMeter / 0.8f).coerceIn(0.45f, 2.2f)
            val carHalf = (19f * dp1 * roadScale).coerceIn(13f * dp1, 34f * dp1)

            canvas.save()
            canvas.translate(carX, carY)
            // In 3D tilt, 12 baked yaw orbit sprites handle full 360° rotation cleanly without flipping upside-down!
            if (!is3DTilt && abs(chevronRot) > 0.5f) canvas.rotate(chevronRot)
            spriteDst.set(-carHalf, -carHalf, carHalf, carHalf)
            canvas.drawBitmap(carBmp, null, spriteDst, spritePaint)
            canvas.restore()
        } else {
            // Clean single-tone ground-plane flat arrow in 3D perspective with subtle extrusion + dim theme-matched white outline
            val rad = Math.toRadians(chevronRot.toDouble())
            val sinR = sin(rad).toFloat()
            val cosR = cos(rad).toFloat()
            val arrowScale = ((pxPerMeter / 0.9f).coerceIn(0.78f, 1.18f)) * dp1
            val extrudePx = (4.6f * dp1 * effTilt).coerceAtLeast(0f)
            val arrowYComp = (1.0f - effTilt * 0.62f).coerceIn(0.36f, 1.0f)
            val arrowPersp = effTilt * 0.95f
            val arrowHorizon = h * 0.85f

            if (effTilt > 0.05f) {
                val shRx = 14.5f * arrowScale
                val shRy = shRx * arrowYComp
                val shOffY = 2.4f * dp1 * effTilt
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = if (isDark) 0x72000000.toInt() else 0x42000000.toInt()
                arrowRectF.set(carX - shRx, carY + shOffY - shRy, carX + shRx, carY + shOffY + shRy)
                canvas.drawOval(arrowRectF, accentPaint)
            }

            // Classic clean single-tone arrow vertices on ground plane (tip, right wing, back notch, left wing)
            val lx0 = 0f;     val ly0 = 15.8f
            val lx1 = 11.8f;  val ly1 = -10.5f
            val lx2 = 0f;     val ly2 = -4.6f
            val lx3 = -11.8f; val ly3 = -10.5f

            for (i in 0..3) {
                val lx = when (i) { 0 -> lx0; 1 -> lx1; 2 -> lx2; else -> lx3 }
                val ly = when (i) { 0 -> ly0; 1 -> ly1; 2 -> ly2; else -> ly3 }
                val rx = lx * cosR + ly * sinR
                val fy = -lx * sinR + ly * cosR
                val rawX = rx * arrowScale
                val rawY = fy * arrowScale * arrowYComp
                val pScale = if (effTilt < 0.02f) 1f else {
                    1f / (1f + (rawY / arrowHorizon) * arrowPersp).coerceIn(0.45f, 2.4f)
                }
                val gx = carX + rawX * pScale
                val gy = carY - rawY * pScale
                arrowBotX[i] = gx
                arrowBotY[i] = gy
                arrowTopX[i] = gx
                arrowTopY[i] = gy - extrudePx * pScale
            }

            // Subtle extruded 3D side walls in single darker shade of activeAccent (depth-sorted back-to-front)
            if (extrudePx > 0.6f) {
                val sideCol = AppConfig.blendColors(activeAccent, Color.BLACK, 0.36f)
                val baseCol = AppConfig.blendColors(activeAccent, Color.BLACK, 0.46f)
                carPath.reset()
                carPath.moveTo(arrowBotX[0], arrowBotY[0])
                carPath.lineTo(arrowBotX[1], arrowBotY[1])
                carPath.lineTo(arrowBotX[2], arrowBotY[2])
                carPath.lineTo(arrowBotX[3], arrowBotY[3])
                carPath.close()
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = baseCol
                canvas.drawPath(carPath, accentPaint)

                for (e in 0..3) {
                    val ne = (e + 1) and 3
                    arrowEdgeOrder[e] = e
                    arrowEdgeDepth[e] = (arrowBotY[e] + arrowBotY[ne]) * 0.5f
                }
                for (i in 1..3) {
                    val key = arrowEdgeOrder[i]
                    val keyD = arrowEdgeDepth[key]
                    var j = i - 1
                    while (j >= 0 && arrowEdgeDepth[arrowEdgeOrder[j]] > keyD) {
                        arrowEdgeOrder[j + 1] = arrowEdgeOrder[j]
                        j--
                    }
                    arrowEdgeOrder[j + 1] = key
                }
                accentPaint.color = sideCol
                for (idx in 0..3) {
                    val e = arrowEdgeOrder[idx]
                    val ne = (e + 1) and 3
                    arrowSidePath.reset()
                    arrowSidePath.moveTo(arrowBotX[e], arrowBotY[e])
                    arrowSidePath.lineTo(arrowBotX[ne], arrowBotY[ne])
                    arrowSidePath.lineTo(arrowTopX[ne], arrowTopY[ne])
                    arrowSidePath.lineTo(arrowTopX[e], arrowTopY[e])
                    arrowSidePath.close()
                    canvas.drawPath(arrowSidePath, accentPaint)
                }
            }

            // Pure single-tone top arrow face lying flat on the road + soft dim white outline matching the theme
            carPath.reset()
            carPath.moveTo(arrowTopX[0], arrowTopY[0])
            carPath.lineTo(arrowTopX[1], arrowTopY[1])
            carPath.lineTo(arrowTopX[2], arrowTopY[2])
            carPath.lineTo(arrowTopX[3], arrowTopY[3])
            carPath.close()
            accentPaint.style = Paint.Style.FILL
            accentPaint.color = activeAccent
            canvas.drawPath(carPath, accentPaint)

            accentPaint.style = Paint.Style.STROKE
            accentPaint.strokeJoin = Paint.Join.ROUND
            accentPaint.strokeWidth = 1.5f * dp1
            accentPaint.color = if (isDark) 0x99FFFFFF.toInt() else 0xCCFFFFFF.toInt()
            canvas.drawPath(carPath, accentPaint)
        }

        // Live 2-finger tilt angle HUD readout (auto-fades after 1.1s)
        if (System.currentTimeMillis() - lastTiltTouchMs < 1100L) {
            val deg = (tiltFactor * 72f).roundToInt()
            drawMapLabel(canvas, "3D Tilt ${deg}°", w * 0.5f, h - 22f * dp1, 12.5f * dp1, isDark, isHighlight = true, dp1 = dp1)
            postInvalidateDelayed(180L)
        }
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
        val wKey = (label.hashCode().toLong() shl 20) or textSizePx.roundToInt().toLong()
        var tw = textWidthCache[wKey]
        if (tw == null) {
            if (textWidthCache.size > 256) textWidthCache.clear()
            tw = labelFillPaint.measureText(label)
            textWidthCache[wKey] = tw
        }
        val padX = 8f * dp1
        val padY = 5f * dp1
        if (placedLabelCount >= labelRectPool.size) return false
        val l = x - tw * 0.5f - padX
        val t = y - textSizePx - padY
        val r = x + tw * 0.5f + padX
        val b = y + padY
        for (i in 0 until placedLabelCount) {
            val prev = labelRectPool[i]
            if (l < prev.right && prev.left < r && t < prev.bottom && prev.top < b) return false
        }
        labelRectPool[placedLabelCount++].set(l, t, r, b)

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
