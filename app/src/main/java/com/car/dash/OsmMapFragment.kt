package com.car.dash

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.IMyLocationConsumer
import org.osmdroid.views.overlay.mylocation.IMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private data class PlaceSuggestion(
    val name: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
    val distKm: Double
)

private data class WaypointStop(
    val name: String,
    val subtitle: String,
    val point: GeoPoint
)

private data class NavStep(
    val instruction: String,
    val spokenText: String,
    val point: GeoPoint,
    val distanceMeters: Double
)

private data class ActiveRouteData(
    val destName: String,
    val destSubtitle: String,
    val destPoint: GeoPoint,
    val points: List<GeoPoint>,
    val totalDistKm: Double,
    val totalDurMin: Int,
    val steps: List<NavStep>,
    val summaryRoad: String = ""
)

private class UnifiedMapLocationProvider : IMyLocationProvider {
    private var consumer: IMyLocationConsumer? = null
    @Volatile
    private var latest: Location? = null

    fun pushLocation(loc: Location) {
        latest = loc
        consumer?.onLocationChanged(loc, this)
    }

    override fun startLocationProvider(myLocationConsumer: IMyLocationConsumer?): Boolean {
        consumer = myLocationConsumer
        latest?.let { consumer?.onLocationChanged(it, this) }
        return true
    }

    override fun stopLocationProvider() {
        consumer = null
    }

    override fun getLastKnownLocation(): Location? = latest

    override fun destroy() {
        consumer = null
    }
}

class OsmMapFragment : Fragment(), LocationListener {

    private lateinit var mapRoot: FrameLayout
    private lateinit var mapViewportContainer: FrameLayout
    private lateinit var mapView: MapView
    private lateinit var horizonFadeView: View
    private lateinit var car3DRoadRenderer: Car3DRoadRenderer
    private var car3DMapOverlay: Overlay? = null
    private val carGeoScratch = GeoPoint(0.0, 0.0)
    private var webMapView: WebView? = null
    private lateinit var speedText: TextView
    private lateinit var unitText: TextView
    private lateinit var speedCard: LinearLayout
    private lateinit var speedLimitSign: TextView
    private lateinit var searchInput: EditText
    private lateinit var searchSuggestionsBox: LinearLayout
    private lateinit var navBannerCard: LinearLayout
    private lateinit var navBannerText: TextView
    private lateinit var navSubText: TextView
    private lateinit var btnRouteOverview: Button
    private lateinit var btnStopNav: Button
    private lateinit var viaStopBar: LinearLayout
    private lateinit var viaStopText: TextView
    private lateinit var btnRemoveStop: Button
    private lateinit var searchBar: LinearLayout
    private lateinit var quickRow: LinearLayout
    private lateinit var gpsBadge: TextView
    private lateinit var btnTrafficToggle: Button
    private lateinit var btnSatToggle: Button
    private lateinit var topOverlayRef: LinearLayout
    private lateinit var bottomStackRef: LinearLayout
    private lateinit var speedCamBanner: TextView
    private lateinit var tripMeterPill: TextView
    private lateinit var btnPinCam: Button
    private var speedCamOverlay: Overlay? = null

    // Real-time optical blurred Liquid Glass backdrop state (API 28-34)
    private val glassBackdrop = GlassBackdropState()
    private val glassHandler = Handler(Looper.getMainLooper())
    private var lastGlassCaptureMs = 0L
    private var glassCapturePending = false
    private var glassScratchBmp: Bitmap? = null
    private var glassScratchCanvas: Canvas? = null
    private val glassLocScratch = IntArray(2)
    private val glassCaptureRunnable = Runnable {
        glassCapturePending = false
        captureGlassBackdropNow()
    }

    // In-Navigation Floating Add-Stop Magnifying Glass Button + Route Pit-Stop Search Panel
    private lateinit var btnAddStopNav: ImageButton
    private lateinit var addStopPanel: LinearLayout
    private lateinit var addStopInput: EditText
    private lateinit var addStopResultsBox: LinearLayout
    private lateinit var addStopCatRow: LinearLayout

    // Location Preview Card (Name + Distance + ETA + Multi-Route Chips + Start Navigation / Close)
    private lateinit var previewCard: LinearLayout
    private lateinit var previewTitle: TextView
    private lateinit var previewMeta: TextView
    private lateinit var btnStartNav: Button
    private lateinit var btnClosePreview: Button
    private lateinit var routeOptionsScroll: HorizontalScrollView
    private lateinit var routeOptionsRow: LinearLayout

    private var locationManager: LocationManager? = null
    private var gnssCallback: GnssStatus.Callback? = null
    private val unifiedLocationProvider = UnifiedMapLocationProvider()
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var transparentDotBmp: Bitmap? = null
    private var routeLine: Polyline? = null
    private var routeCasingLine: Polyline? = null
    private val trafficRouteLines = mutableListOf<Polyline>()
    private val alternateRouteLines = mutableListOf<Polyline>()
    private var routeTrafficJob: Job? = null
    private var routeTrafficRefreshJob: Job? = null
    private var lastTrafficRouteGeoJson: String = ""
    private var lastBroadcastEtaMin: Int = -1
    private var previewRoutes: List<ActiveRouteData> = emptyList()
    private var selectedRouteIndex = 0
    private var destMarker: Marker? = null
    private val stopMarkers = mutableListOf<Marker>()
    private val activeStops = mutableListOf<WaypointStop>()
    private var activeProvider: MapProvider? = null

    private var hotspotTcpJob: Job? = null
    private var hotspotUdpJob: Job? = null
    private var placeSuggestJob: Job? = null
    private var addStopSearchJob: Job? = null
    private var roadLimitJob: Job? = null
    private var speedCamOsmJob: Job? = null
    private var cngSearchJob: Job? = null
    private var suppressSearchWatch = false

    // Speed Camera Alert & Mini Trip Meter state
    private var lastSpeedCamSpokenId: String = ""
    private var lastSpeedCamSpokenMs: Long = 0L
    private var tripDistanceMeters: Double = 0.0
    private var tripActiveMs: Long = 0L
    private var tripMaxSpeedKmh: Int = 0
    private var lastTripFixLat: Double = Double.NaN
    private var lastTripFixLon: Double = Double.NaN
    private var lastTripFixMs: Long = 0L
    private var lastTripPersistMs: Long = 0L

    // Turn-by-Turn Navigation + TTS + Auto-Reroute + Speed-Dynamic 3D Chase Camera state
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var audioManager: AudioManager? = null
    private var ttsFocusRequest: AudioFocusRequest? = null
    private var pendingRoute: ActiveRouteData? = null
    private var isNavigating = false
    private var isOverviewMode = false
    private data class ChaseCamPreset(
        val label: String,
        val baseZoom: Double,
        val tiltDeg: Float,
        val anchorY: Float,
        val ofmZoom: Double,
        val ofmPitch: Float
    )
    // Game-style 'C' camera toggle presets (GPS button cycles: Close -> Medium -> Far -> Zoom Out)
    private val cameraPresets = listOf(
        ChaseCamPreset("Close",    19.6, 48f, 0.64f, 19.8, 60f),
        ChaseCamPreset("Medium",   18.3, 40f, 0.66f, 18.4, 50f),
        ChaseCamPreset("Far",      16.9, 30f, 0.70f, 16.9, 35f),
        ChaseCamPreset("Zoom Out", 15.4,  0f, 0.50f, 15.2,  0f)
    )
    private var activeCamPresetIdx = 0
    private var is3DChaseActive = false
    private var userTiltDeg = 48f
    private var activeAnchorYRatio = 0.64f
    private val carProjPt = Point()
    // Temporary unlock while user pans/rotates/zooms -> smoothly auto-relocks behind car after 3.5s!
    private var userExploringMap = false
    private var orientationAnim: ValueAnimator? = null
    private val autoRelockHandler = Handler(Looper.getMainLooper())
    private val autoRelockRunnable = Runnable { performAutoRelockToCar() }
    @Volatile private var lastNonHwGpsMs: Long = 0L
    @Volatile private var hasDeviceHwGps: Boolean = true
    @Volatile private var locationListenersActive: Boolean = false
    private var activeStepIdx = 0
    private var lastSpokenKey = ""
    private var lastRerouteMs = 0L

    // Live Road Speed Limit (OSM Overpass maxspeed + MoRTH India road-class fallback)
    @Volatile private var detectedRoadLimitKmh: Int = 60
    @Volatile private var lastRoadLimitLat: Double = 0.0
    @Volatile private var lastRoadLimitLon: Double = 0.0
    @Volatile private var lastRoadLimitFetchMs: Long = 0L
    @Volatile private var lastOverspeedVoiceMs: Long = 0L

    // Hardware GNSS + iPhone NMEA GPS State (strictly zero IP geolocation!)
    @Volatile private var currentLat: Double = 28.6096
    @Volatile private var currentLon: Double = 77.4290
    @Volatile private var currentBearing: Float = 0f
    @Volatile private var currentSpeedKmh: Int = 0
    @Volatile private var currentLocSource: String = "GPS Locking..."
    @Volatile private var lastHotspotGpsMs: Long = 0L
    @Volatile private var lastHardwareGpsMs: Long = 0L
    @Volatile private var lastGpsAccuracyM: Float = 999f
    @Volatile private var gnssSatUsed: Int = 0
    @Volatile private var gnssSatTotal: Int = 0
    private var hasCenteredOnLiveFix = false

    private fun makeGoogleTileSource(name: String, lyrs: String, ext: String): OnlineTileSourceBase {
        return object : OnlineTileSourceBase(
            name, 1, 20, 256, ext,
            arrayOf(
                "https://mt0.google.com/vt/lyrs=$lyrs&hl=en&",
                "https://mt1.google.com/vt/lyrs=$lyrs&hl=en&",
                "https://mt2.google.com/vt/lyrs=$lyrs&hl=en&",
                "https://mt3.google.com/vt/lyrs=$lyrs&hl=en&"
            )
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "${baseUrl}x=$x&y=$y&z=$z"
            }
        }
    }

    private val googleRoadTrafficTiles = makeGoogleTileSource("GoogleRoadTraffic", "m,traffic", ".png")
    private val googleRoadCleanTiles = makeGoogleTileSource("GoogleRoadClean", "m", ".png")
    private val googleSatTrafficTiles = makeGoogleTileSource("GoogleSatTraffic", "y,traffic", ".jpg")
    private val googleSatCleanTiles = makeGoogleTileSource("GoogleSatClean", "y", ".jpg")

    fun reloadCarAvatar() {
        if (!isAdded || myLocationOverlay == null) return
        val ctx = requireContext()
        if (::car3DRoadRenderer.isInitialized) {
            car3DRoadRenderer.refreshAppearance(ctx)
        }
        if (isNavigating && !isOverviewMode) {
            applyNav3DTiltMode(AppConfig.isNav3DTiltEnabled(ctx))
        } else {
            applyTiltAngle(userTiltDeg, animate = false)
        }
        mapView.invalidate()
        pushCarMeshToOpenFreeMap()
    }

    private fun buildCarMeshJsPayload(): Triple<String, String, Boolean> {
        val ctx = context ?: return Triple("", "229,57,53", true)
        val style = AppConfig.getCarAvatarStyle(ctx)
        val paint = AppConfig.getCarPaintColor(ctx)
        val r = (paint.hex shr 16) and 0xFF
        val g = (paint.hex shr 8) and 0xFF
        val b = paint.hex and 0xFF
        val rgb = "$r,$g,$b"
        val b64 = if (style.assetFile != null) {
            try {
                ctx.assets.open("cars/${style.assetFile}").use { inp ->
                    Base64.encodeToString(inp.readBytes(), Base64.NO_WRAP)
                }
            } catch (_: Exception) {
                ""
            }
        } else ""
        return Triple(b64, rgb, paint.isStock)
    }

    private fun pushCarMeshToOpenFreeMap() {
        val wv = webMapView ?: return
        if (!wv.isVisible || activeProvider != MapProvider.OPEN_FREE_MAP) return
        val (b64, rgb, isStock) = buildCarMeshJsPayload()
        wv.evaluateJavascript("window.setCarMesh && window.setCarMesh('$b64', [$rgb], $isStock);", null)
    }

    private fun applyFlatMapCarBitmap() {
        if (!isAdded || myLocationOverlay == null) return
        val ctx = requireContext()
        val avatarBmp = CarAvatarRenderer.render(
            ctx,
            AppConfig.getCarAvatarStyle(ctx),
            AppConfig.getCarPaintColor(ctx)
        )
        myLocationOverlay?.apply {
            setDirectionArrow(avatarBmp, avatarBmp)
            setPersonAnchor(0.5f, 0.5f)
            setDirectionAnchor(0.5f, 0.5f)
        }
    }

    private fun getTransparentDot(): Bitmap {
        return transparentDotBmp ?: Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).also {
            transparentDotBmp = it
        }
    }

    // ==================== REAL OPTICAL BLURRED LIQUID GLASS ENGINE ====================

    private fun invalidateGlassOverlays() {
        if (!::searchBar.isInitialized) return
        searchBar.invalidate()
        speedCard.invalidate()
        previewCard.invalidate()
        addStopPanel.invalidate()
        searchSuggestionsBox.invalidate()
        btnTrafficToggle.invalidate()
        btnSatToggle.invalidate()
        if (::btnPinCam.isInitialized) btnPinCam.invalidate()
        if (::tripMeterPill.isInitialized) tripMeterPill.invalidate()
        gpsBadge.invalidate()
        for (i in 0 until quickRow.childCount) {
            quickRow.getChildAt(i)?.invalidate()
        }
    }

    private fun scheduleGlassBackdropRefresh(immediate: Boolean = false) {
        if (!isAdded || !::mapViewportContainer.isInitialized) return
        val ctx = requireContext()
        val isGlass = AppConfig.getVisualStyle(ctx) == VisualStyle.LIQUID_GLASS
        val blurLevel = AppConfig.getGlassBlurLevel(ctx)
        if (!isGlass || blurLevel <= 0 || !mapViewportContainer.isVisible) {
            if (glassBackdrop.blurredBitmap != null) {
                glassBackdrop.blurredBitmap = null
                invalidateGlassOverlays()
            }
            return
        }
        val now = System.currentTimeMillis()
        val elapsed = now - lastGlassCaptureMs
        val minInterval = if (immediate) 45L else 180L
        if (elapsed >= minInterval && !glassCapturePending) {
            glassCapturePending = true
            glassHandler.post(glassCaptureRunnable)
        } else if (!glassCapturePending) {
            glassCapturePending = true
            glassHandler.postDelayed(glassCaptureRunnable, (minInterval - elapsed).coerceAtLeast(32L))
        }
    }

    private fun captureGlassBackdropNow() {
        if (!isAdded || !::mapViewportContainer.isInitialized) return
        val ctx = requireContext()
        if (AppConfig.getVisualStyle(ctx) != VisualStyle.LIQUID_GLASS) return
        val blurLevel = AppConfig.getGlassBlurLevel(ctx)
        if (blurLevel <= 0 || !mapViewportContainer.isVisible) return

        val w = mapViewportContainer.width
        val h = mapViewportContainer.height
        if (w <= 0 || h <= 0) return

        try {
            val scaleDiv = 12
            val sw = (w / scaleDiv).coerceIn(36, 160)
            val sh = (h / scaleDiv).coerceIn(24, 120)
            var scratch = glassScratchBmp
            if (scratch == null || scratch.isRecycled || scratch.width != sw || scratch.height != sh) {
                scratch = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                glassScratchBmp = scratch
                glassScratchCanvas = Canvas(scratch)
            }
            val c = glassScratchCanvas ?: return
            c.drawColor(if (AppConfig.isNightNow(ctx)) 0xFF0B1220.toInt() else 0xFFE2E8F0.toInt())
            c.save()
            c.scale(sw.toFloat() / w.toFloat(), sh.toFloat() / h.toFloat())
            mapViewportContainer.draw(c)
            c.restore()

            mapViewportContainer.getLocationInWindow(glassLocScratch)
            glassBackdrop.anchorScreenX = glassLocScratch[0]
            glassBackdrop.anchorScreenY = glassLocScratch[1]
            glassBackdrop.sourceWidth = w
            glassBackdrop.sourceHeight = h

            val radius = (blurLevel / 6).coerceIn(1, 16)
            glassBackdrop.blurredBitmap = AppConfig.blurBitmapFast(scratch, radius)
            lastGlassCaptureMs = System.currentTimeMillis()
            invalidateGlassOverlays()
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        tts = TextToSpeech(ctx) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.language = Locale("en", "IN")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { releaseTtsAudioFocus() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { releaseTtsAudioFocus() }
                })
            }
        }

        val savedLoc = AppConfig.getLastLocation(ctx)
        currentLat = savedLoc.first
        currentLon = savedLoc.second
        tripDistanceMeters = AppConfig.getTripDistanceMeters(ctx).toDouble()
        tripActiveMs = AppConfig.getTripActiveMs(ctx)
        tripMaxSpeedKmh = AppConfig.getTripMaxSpeedKmh(ctx)
        currentLocSource = "GPS Locking..."

        val osmBase = File(ctx.cacheDir, "osmdroid").apply { mkdirs() }
        val osmTiles = File(osmBase, "tiles").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = "Vektor/${AppConfig.APP_VERSION} (com.car.dash)"
            osmdroidBasePath = osmBase
            osmdroidTileCache = osmTiles
        }

        mapRoot = FrameLayout(ctx)

        // Clipping 3D viewport container: holds tilted MapView + Horizon Fade + Live 3D Chase Car Overlay
        mapViewportContainer = FrameLayout(ctx).apply {
            clipChildren = true
            clipToPadding = true
        }

        mapView = MapView(ctx).apply {
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            maxZoomLevel = 21.5
            controller.setZoom(cameraPresets[activeCamPresetIdx].baseZoom)
            controller.setCenter(GeoPoint(currentLat, currentLon))
        }

        myLocationOverlay = MyLocationNewOverlay(unifiedLocationProvider, mapView).apply {
            setDrawAccuracyEnabled(false)
            enableMyLocation()
            enableFollowLocation()
        }
        applyFlatMapCarBitmap()
        mapView.overlays.add(myLocationOverlay)

        // Speed Camera Pins Overlay (Google Road & Satellite) — always drawn BELOW 3D car!
        val camCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val camStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
        }
        val camTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val camGeoScratch = GeoPoint(0.0, 0.0)
        val camPtScratch = Point()
        val camOverlay = object : Overlay() {
            override fun draw(canvas: Canvas, projection: Projection) {
                if (!isAdded || !mapView.isVisible || !AppConfig.isSpeedCamAlertsEnabled(ctx)) return
                if (mapView.zoomLevelDouble < 11.2) return
                val cams = SpeedCameraManager.getAllCameras(ctx)
                if (cams.isEmpty()) return
                val density = resources.displayMetrics.density
                val radius = 10.5f * density
                camStrokePaint.strokeWidth = 2f * density
                camTextPaint.textSize = 9.5f * density
                val w = mapView.width
                val h = mapView.height
                val margin = 80f * density
                for (cam in cams) {
                    if (abs(cam.lat - currentLat) > 0.25 || abs(cam.lon - currentLon) > 0.25) continue
                    camGeoScratch.setCoords(cam.lat, cam.lon)
                    projection.toPixels(camGeoScratch, camPtScratch)
                    val cx = camPtScratch.x.toFloat()
                    val cy = camPtScratch.y.toFloat()
                    if (cx < -margin || cx > w + margin || cy < -margin || cy > h + margin) continue
                    camCirclePaint.color = when (cam.source) {
                        "CUSTOM" -> 0xFF0EA5E9.toInt()
                        "OSM" -> 0xFFF59E0B.toInt()
                        else -> 0xFFDC2626.toInt()
                    }
                    canvas.drawCircle(cx, cy, radius, camCirclePaint)
                    canvas.drawCircle(cx, cy, radius, camStrokePaint)
                    val fm = camTextPaint.fontMetrics
                    val ty = cy - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(cam.speedLimitKmh.toString(), cx, ty, camTextPaint)
                }
            }
        }
        speedCamOverlay = camOverlay
        mapView.overlays.add(camOverlay)

        // Same-Universe 3D Car Overlay: drawn DIRECTLY inside MapView's own Canvas + Projection
        // so car and road tiles share the exact same transform matrix (0.000px drift on pan/fling/zoom/rotate/tilt!)
        car3DRoadRenderer = Car3DRoadRenderer(ctx)
        val carOverlay = object : Overlay() {
            override fun draw(canvas: Canvas, projection: Projection) {
                if (!isAdded || !is3DChaseActive || !mapView.isVisible || !car3DRoadRenderer.active) return
                val w = mapView.width
                val h = mapView.height
                if (w <= 0 || h <= 0) return

                carGeoScratch.setCoords(currentLat, currentLon)
                projection.toPixels(carGeoScratch, carProjPt)
                val px = carProjPt.x.toFloat()
                val py = carProjPt.y.toFloat()

                // Rotation-safe viewport cull so car never disappears near rotated corners
                val halfW = w * 0.5f
                val halfH = h * 0.5f
                val maxDist = kotlin.math.hypot(halfW.toDouble(), halfH.toDouble()).toFloat() + 220f
                if (abs(px - halfW) > maxDist || abs(py - halfH) > maxDist) return

                val density = resources.displayMetrics.density
                val mapScale = mapView.scaleX.coerceAtLeast(0.5f)
                // Locked 1:1 to real car length (4.9m = ~2.0m lane width) on ground plane across ALL zoom levels!
                val realCarLenPx = projection.metersToPixels(4.9f)
                val minPx = (10f * density) / mapScale
                val maxPx = (520f * density) / mapScale
                val carScalePx = (realCarLenPx / 1.58f).coerceIn(minPx, maxPx)

                val needsAnim = car3DRoadRenderer.drawOnRoadPlane(
                    canvas = canvas,
                    px = px,
                    py = py,
                    carScalePx = carScalePx,
                    bearingDeg = currentBearing,
                    mapOrientationDeg = mapView.mapOrientation,
                    tiltDeg = mapView.rotationX
                )
                if (needsAnim) {
                    mapView.postInvalidateOnAnimation()
                }
            }

            override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
                if (!isAdded || !mapView.isVisible) return false
                carGeoScratch.setCoords(currentLat, currentLon)
                mapView.projection.toPixels(carGeoScratch, carProjPt)
                val hitRadius = AppConfig.dp(requireContext(), 48, false).toDouble()
                val dist = kotlin.math.hypot((e.x - carProjPt.x).toDouble(), (e.y - carProjPt.y).toDouble())
                if (dist <= hitRadius) {
                    (activity as? MainActivity)?.showQuickCarPicker()
                    return true
                }
                return false
            }
        }
        car3DMapOverlay = carOverlay
        mapView.overlays.add(carOverlay)

        horizonFadeView = View(ctx).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }

        mapViewportContainer.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        mapViewportContainer.addView(
            horizonFadeView,
            FrameLayout.LayoutParams(-1, AppConfig.dp(ctx, 110, false), Gravity.TOP)
        )

        mapView.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                scheduleGlassBackdropRefresh()
                return false
            }
            override fun onZoom(event: ZoomEvent?): Boolean {
                scheduleGlassBackdropRefresh()
                return false
            }
        })

        var twoFingerDown = false
        var tiltGestureLocked = false
        var rotateGestureActive = false
        var startY0 = 0f
        var startY1 = 0f
        var startSpan = 0f
        var prevMidY = 0f
        var startAngleDeg = 0f
        var prevAngleDeg = 0f
        mapView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Temporarily unlock camera while user interacts; auto-relocks 3.5s after release
                    userExploringMap = true
                    autoRelockHandler.removeCallbacks(autoRelockRunnable)
                    orientationAnim?.cancel()
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    userExploringMap = true
                    autoRelockHandler.removeCallbacks(autoRelockRunnable)
                    orientationAnim?.cancel()
                    if (ev.pointerCount == 2) {
                        twoFingerDown = true
                        tiltGestureLocked = false
                        rotateGestureActive = false
                        startY0 = ev.getY(0)
                        startY1 = ev.getY(1)
                        prevMidY = (startY0 + startY1) * 0.5f
                        val dx = (ev.getX(1) - ev.getX(0)).toDouble()
                        val dy = (startY1 - startY0).toDouble()
                        startSpan = kotlin.math.hypot(dx, dy).toFloat()
                        startAngleDeg = Math.toDegrees(atan2(dy, dx)).toFloat()
                        prevAngleDeg = startAngleDeg
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    userExploringMap = true
                    autoRelockHandler.removeCallbacks(autoRelockRunnable)
                    if (twoFingerDown && ev.pointerCount == 2) {
                        val y0 = ev.getY(0)
                        val y1 = ev.getY(1)
                        val midY = (y0 + y1) * 0.5f
                        val dx = (ev.getX(1) - ev.getX(0)).toDouble()
                        val dy = (y1 - y0).toDouble()
                        val span = kotlin.math.hypot(dx, dy).toFloat()
                        val curAngleDeg = Math.toDegrees(atan2(dy, dx)).toFloat()
                        val dAngle = wrapAngleDeltaDeg(curAngleDeg - prevAngleDeg)
                        val totalAngle = abs(wrapAngleDeltaDeg(curAngleDeg - startAngleDeg))

                        if (!tiltGestureLocked && !rotateGestureActive) {
                            val totalDy0 = y0 - startY0
                            val totalDy1 = y1 - startY1
                            val totalMidDy = (totalDy0 + totalDy1) * 0.5f
                            val totalDSpan = abs(span - startSpan)
                            val slop = 14f * resources.displayMetrics.density
                            if (abs(totalMidDy) > slop && totalDy0 * totalDy1 > 0f && abs(totalMidDy) > totalDSpan * 1.35f && totalAngle < 12f) {
                                tiltGestureLocked = true
                                prevMidY = midY
                            } else if (totalAngle > 3.5f) {
                                rotateGestureActive = true
                            }
                        }

                        if (tiltGestureLocked) {
                            val dMidY = midY - prevMidY
                            userTiltDeg = (userTiltDeg - dMidY * 0.24f).coerceIn(0f, 55f)
                            applyTiltAngle(userTiltDeg, animate = false)
                            prevMidY = midY
                            prevAngleDeg = curAngleDeg
                            return@setOnTouchListener true
                        }

                        if (rotateGestureActive && abs(dAngle) > 0.15f) {
                            // Smooth live 2-finger rotation (works simultaneously with pinch-zoom!)
                            mapView.mapOrientation = ((mapView.mapOrientation + dAngle) % 360f + 360f) % 360f
                            mapView.invalidate()
                        }
                        prevMidY = midY
                        prevAngleDeg = curAngleDeg
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val wasLocked = tiltGestureLocked
                    if (ev.pointerCount <= 2) {
                        twoFingerDown = false
                        tiltGestureLocked = false
                        rotateGestureActive = false
                    }
                    if (wasLocked) return@setOnTouchListener true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasLocked = tiltGestureLocked
                    twoFingerDown = false
                    tiltGestureLocked = false
                    rotateGestureActive = false
                    // Schedule smooth auto-relock behind car 3.5 seconds after user lets go!
                    if (!isOverviewMode) {
                        autoRelockHandler.removeCallbacks(autoRelockRunnable)
                        autoRelockHandler.postDelayed(autoRelockRunnable, 3500L)
                    }
                    if (wasLocked) return@setOnTouchListener true
                }
            }
            false
        }

        // Top Search Bar
        searchBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = EditText(ctx).apply {
            hint = "Search destination..."
            background = null
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    val q = text?.toString().orEmpty().trim()
                    if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
                }
            }
            setOnClickListener {
                val q = text?.toString().orEmpty().trim()
                if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
            }
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard(v)
                    searchSuggestionsBox.isVisible = false
                    searchAndPreview(text.toString())
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (suppressSearchWatch) return
                    val q = s?.toString().orEmpty().trim()
                    if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
                }
            })
        }
        val btnMic = makeIconBtn(ctx, R.drawable.ic_mic, "Voice Search") {
            (activity as? MainActivity)?.startVoiceInput { spoken ->
                suppressSearchWatch = true
                searchInput.setText(spoken)
                suppressSearchWatch = false
                searchSuggestionsBox.isVisible = false
                searchAndPreview(spoken)
            }
        }
        val btnGo = makeIconBtn(ctx, R.drawable.ic_search, "Search") {
            hideKeyboard(searchInput)
            searchSuggestionsBox.isVisible = false
            searchAndPreview(searchInput.text.toString())
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchBar.addView(btnMic, LinearLayout.LayoutParams(AppConfig.dp(ctx, 36), AppConfig.dp(ctx, 36)).apply { marginStart = AppConfig.dp(ctx, 6) })
        searchBar.addView(btnGo, LinearLayout.LayoutParams(AppConfig.dp(ctx, 36), AppConfig.dp(ctx, 36)).apply { marginStart = AppConfig.dp(ctx, 6) })

        searchSuggestionsBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // Speedometer Card + Classic Red-Ring Live Road Speed Limit Sign
        speedCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        speedText = TextView(ctx).apply { text = "0" }
        unitText = TextView(ctx).apply { text = "km/h" }
        speedCard.addView(speedText)
        speedCard.addView(unitText)

        speedLimitSign = TextView(ctx).apply {
            text = "60"
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
        }

        val speedCluster = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val signSz = AppConfig.dp(ctx, 42)
        speedCluster.addView(speedLimitSign, LinearLayout.LayoutParams(signSz, signSz).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        speedCluster.addView(speedCard, LinearLayout.LayoutParams(-2, -2))

        // Active Turn-by-Turn Maneuver Banner
        navBannerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val navTextCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        navBannerText = TextView(ctx).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        navSubText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        navTextCol.addView(navBannerText)
        navTextCol.addView(navSubText)
        btnRouteOverview = Button(ctx).apply {
            text = "Overview"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            setOnClickListener { toggleRouteOverview() }
        }
        btnStopNav = Button(ctx).apply {
            text = "Stop"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setBackgroundColor(0xFFDC2626.toInt())
            setTextColor(Color.WHITE)
            setOnClickListener { stopNavigation() }
        }
        navBannerCard.addView(navTextCol, LinearLayout.LayoutParams(-2, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8) })
        navBannerCard.addView(btnRouteOverview, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 5) })
        navBannerCard.addView(btnStopNav, LinearLayout.LayoutParams(-2, -2))

        // Active Pit-Stop "Via: <Stop>" Pill Bar
        viaStopBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        viaStopText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
        }
        btnRemoveStop = Button(ctx).apply {
            text = "Remove Stop"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            setOnClickListener { clearAllStopsAndReroute() }
        }
        viaStopBar.addView(viaStopText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        viaStopBar.addView(btnRemoveStop, LinearLayout.LayoutParams(-2, -2))

        // Floating In-Navigation "Add Stop Along Route" Panel
        addStopPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val addStopHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addStopHeaderTitle = TextView(ctx).apply {
            text = "Add Stop Along Route"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
        }
        val btnCloseAddStop = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener {
                hideKeyboard(addStopInput)
                addStopPanel.isVisible = false
            }
        }
        addStopHeader.addView(addStopHeaderTitle, LinearLayout.LayoutParams(0, -2, 1f))
        addStopHeader.addView(btnCloseAddStop, LinearLayout.LayoutParams(AppConfig.dp(ctx, 30, false), AppConfig.dp(ctx, 30, false)))

        val addStopSearchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addStopInput = EditText(ctx).apply {
            hint = "Petrol pump, dhaba, cafe, ATM..."
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard(v)
                    searchStopsAlongRoute(text.toString())
                    true
                } else false
            }
        }
        val btnAddStopMic = makeIconBtn(ctx, R.drawable.ic_mic, "Voice Stop Search") {
            (activity as? MainActivity)?.startVoiceInput { spoken ->
                addStopInput.setText(spoken)
                searchStopsAlongRoute(spoken)
            }
        }
        val btnAddStopGo = makeIconBtn(ctx, R.drawable.ic_search, "Search Stop") {
            hideKeyboard(addStopInput)
            searchStopsAlongRoute(addStopInput.text.toString())
        }
        addStopSearchRow.addView(addStopInput, LinearLayout.LayoutParams(0, -2, 1f))
        addStopSearchRow.addView(btnAddStopMic, LinearLayout.LayoutParams(AppConfig.dp(ctx, 34, false), AppConfig.dp(ctx, 34, false)).apply { marginStart = AppConfig.dp(ctx, 5, false) })
        addStopSearchRow.addView(btnAddStopGo, LinearLayout.LayoutParams(AppConfig.dp(ctx, 34, false), AppConfig.dp(ctx, 34, false)).apply { marginStart = AppConfig.dp(ctx, 5, false) })

        addStopCatRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addStopCatScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(addStopCatRow, ViewGroup.LayoutParams(-2, -2))
        }
        addStopResultsBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        addStopPanel.addView(addStopHeader)
        addStopPanel.addView(addStopSearchRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6, false) })
        addStopPanel.addView(addStopCatScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6, false) })
        addStopPanel.addView(addStopResultsBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6, false) })

        // Bottom Location Preview Card
        previewCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        previewTitle = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        previewMeta = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val previewBtnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        btnStartNav = Button(ctx).apply {
            text = "Start Navigation"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setOnClickListener { startActiveNavigation() }
        }
        btnClosePreview = Button(ctx).apply {
            text = "Close"
            isAllCaps = false
            setOnClickListener { clearRouteAndPreview() }
        }
        previewBtnRow.addView(btnStartNav, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        previewBtnRow.addView(btnClosePreview, LinearLayout.LayoutParams(-2, -2))
        routeOptionsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        routeOptionsScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(routeOptionsRow, ViewGroup.LayoutParams(-2, -2))
        }
        previewCard.addView(previewTitle)
        previewCard.addView(previewMeta)
        previewCard.addView(routeOptionsScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 8, false) })
        previewCard.addView(previewBtnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 8, false) })

        // Bottom Quick Row: Home, Work, CNG, Recenter, Traffic, Satellite Toggle, GPS Badge
        quickRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnHome = makeIconBtn(ctx, R.drawable.ic_home, "Home (Long-press to edit)") {
            searchAndPreview(AppConfig.getSavedPlace(ctx, "home", "Gaur City 2, Greater Noida"))
        }.apply {
            setOnLongClickListener { showSavePlaceDialog("home", "Home"); true }
        }
        val btnWork = makeIconBtn(ctx, R.drawable.ic_work, "Work (Long-press to edit)") {
            searchAndPreview(AppConfig.getSavedPlace(ctx, "work", "Noida Sector 62"))
        }.apply {
            setOnLongClickListener { showSavePlaceDialog("work", "Work"); true }
        }
        val btnCng = makeIconBtn(ctx, R.drawable.ic_fuel, "Nearby CNG Pumps") { openNearbyCngFinder() }
        val btnRecenter = makeIconBtn(ctx, R.drawable.ic_gps, "Camera Toggle / Recenter") { handleCameraOrRecenterTap() }

        btnTrafficToggle = Button(ctx).apply {
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val next = !AppConfig.isTrafficLayerEnabled(ctx)
                AppConfig.setTrafficLayerEnabled(ctx, next)
                if (activeProvider == MapProvider.OPEN_FREE_MAP) {
                    webMapView?.evaluateJavascript("window.setTrafficVisible && window.setTrafficVisible($next);", null)
                } else if (activeProvider == MapProvider.GOOGLE_TRAFFIC || activeProvider == MapProvider.GOOGLE_SATELLITE) {
                    applyMapProvider(activeProvider!!, forceReload = true)
                }
                updateTrafficChipLabel()
                Toast.makeText(ctx, if (next) "Live Traffic: ON" else "Live Traffic: OFF", Toast.LENGTH_SHORT).show()
            }
        }

        btnSatToggle = Button(ctx).apply {
            text = "Road"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val next = when (activeProvider) {
                    MapProvider.GOOGLE_TRAFFIC -> MapProvider.GOOGLE_SATELLITE
                    MapProvider.GOOGLE_SATELLITE -> MapProvider.OPEN_FREE_MAP
                    else -> MapProvider.GOOGLE_TRAFFIC
                }
                AppConfig.setMapProvider(ctx, next)
                applyMapProvider(next, forceReload = true)
                Toast.makeText(ctx, next.label, Toast.LENGTH_SHORT).show()
            }
        }

        btnPinCam = Button(ctx).apply {
            text = "Cam+"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { showPinSpeedCameraDialog() }
        }

        speedCamBanner = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setOnClickListener { showPinSpeedCameraDialog() }
        }

        tripMeterPill = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { showTripMeterDialog() }
        }

        gpsBadge = TextView(ctx).apply {
            text = currentLocSource
            maxLines = 1
            setOnClickListener {
                val lm = locationManager ?: (ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
                if (lm != null && !lm.isLocationEnabled && (System.currentTimeMillis() - lastHotspotGpsMs) >= 10_000L) {
                    openSystemLocationSettings()
                } else {
                    recenterOnActiveLocation(showSourceToast = true)
                }
            }
        }

        btnAddStopNav = makeIconBtn(ctx, R.drawable.ic_search, "Add Stop Along Route") {
            toggleAddStopPanel()
        }.apply {
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
        }

        val chipSz = AppConfig.dp(ctx, 34)
        listOf(btnHome, btnWork, btnCng, btnRecenter).forEachIndexed { idx, b ->
            quickRow.addView(b, LinearLayout.LayoutParams(chipSz, chipSz).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 5)
            })
        }
        quickRow.addView(btnTrafficToggle, LinearLayout.LayoutParams(-2, chipSz).apply { marginStart = AppConfig.dp(ctx, 5) })
        quickRow.addView(btnSatToggle, LinearLayout.LayoutParams(-2, chipSz).apply { marginStart = AppConfig.dp(ctx, 5) })
        quickRow.addView(btnPinCam, LinearLayout.LayoutParams(-2, chipSz).apply { marginStart = AppConfig.dp(ctx, 5) })
        quickRow.addView(gpsBadge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = AppConfig.dp(ctx, 5) })

        val topOverlay = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        topOverlayRef = topOverlay
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(searchBar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = AppConfig.dp(ctx, 8) })
        topRow.addView(speedCluster, LinearLayout.LayoutParams(-2, -2))
        topOverlay.addView(topRow)
        topOverlay.addView(speedCamBanner, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = AppConfig.dp(ctx, 5)
        })
        topOverlay.addView(searchSuggestionsBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4) })
        topOverlay.addView(addStopPanel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6) })

        val bottomBarRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottomBarRow.addView(quickRow, LinearLayout.LayoutParams(0, -2, 1f))
        val fabSz = AppConfig.dp(ctx, 40)
        bottomBarRow.addView(btnAddStopNav, LinearLayout.LayoutParams(fabSz, fabSz).apply {
            marginStart = AppConfig.dp(ctx, 8)
        })

        val bottomStack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        bottomStackRef = bottomStack
        bottomStack.addView(tripMeterPill, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.START
            bottomMargin = AppConfig.dp(ctx, 5)
        })
        bottomStack.addView(previewCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6) })
        bottomStack.addView(bottomBarRow, LinearLayout.LayoutParams(-1, -2))
        applyNavBannerPosition()

        mapRoot.addView(mapViewportContainer, FrameLayout.LayoutParams(-1, -1))
        mapRoot.addView(
            topOverlay,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )
        mapRoot.addView(
            bottomStack,
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )

        applyMapProvider(AppConfig.getMapProvider(ctx), forceReload = true)
        applyAppearance()
        mapView.post {
            applyCameraPreset(activeCamPresetIdx, animate = false, showToast = false)
            scheduleGlassBackdropRefresh(immediate = true)
        }
        updateTrafficChipLabel()
        updateSatChipStyle()
        startHardwareGpsUpdates()
        restartAutoLocationEngine()
        refreshRoadSpeedLimitIfNeeded(currentLat, currentLon, force = true)
        updateTripMeterPillUi()
        refreshOsmSpeedCamerasAsync(currentLat, currentLon)
        return mapRoot
    }

    // ==================== SPEED-DYNAMIC 3D PERSPECTIVE TILT + CHASE CAMERA ====================

    private fun wrapAngleDeltaDeg(delta: Float): Float {
        var d = ((delta + 180f) % 360f + 360f) % 360f - 180f
        if (d < -180f) d += 360f
        return d
    }

    private fun animateMapOrientationTo(targetDeg: Float, durationMs: Long = 420L) {
        if (!isAdded || !::mapView.isInitialized) return
        val start = mapView.mapOrientation
        val normalizedTarget = ((targetDeg % 360f) + 360f) % 360f
        val delta = wrapAngleDeltaDeg(normalizedTarget - start)
        if (abs(delta) < 0.8f) {
            mapView.mapOrientation = normalizedTarget
            mapView.invalidate()
            return
        }
        orientationAnim?.cancel()
        orientationAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            addUpdateListener { anim ->
                if (!isAdded || userExploringMap) {
                    anim.cancel()
                    return@addUpdateListener
                }
                val f = anim.animatedValue as Float
                mapView.mapOrientation = ((start + delta * f) % 360f + 360f) % 360f
                mapView.invalidate()
            }
            start()
        }
    }

    /**
     * Continuous speed-dynamic chase camera anchored on the active camera preset:
     * - Slow (0-12 km/h): stays zoomed close at active preset baseZoom (e.g. 19.3 on Close!)
     * - Fast (90+ km/h): smoothly pulls back up to -2.0 zoom levels & lowers car anchor so upcoming turns appear early!
     */
    private fun computeDynamicChaseParams(speedKmh: Int): Pair<Double, Float> {
        val preset = cameraPresets[activeCamPresetIdx.coerceIn(0, cameraPresets.lastIndex)]
        val t = ((speedKmh - 15f) / 85f).coerceIn(0f, 1f)
        val zoomPullback = if (preset.tiltDeg <= 1f) t * 1.1 else t * 1.8
        val targetZoom = (preset.baseZoom - zoomPullback).coerceIn(14.5, 20.0)
        val anchorY = if (preset.tiltDeg <= 1f) 0.50f else (preset.anchorY + t * 0.08f).coerceAtMost(0.75f)
        return targetZoom to anchorY
    }

    private fun computeOpenFreeMapChaseParams(speedKmh: Int): Pair<Double, Float> {
        val preset = cameraPresets[activeCamPresetIdx.coerceIn(0, cameraPresets.lastIndex)]
        val allowTilt = isAdded && AppConfig.isNav3DTiltEnabled(requireContext())
        val pitch = if (allowTilt) preset.ofmPitch.coerceIn(0f, 60f) else 0f
        val t = ((speedKmh - 15f) / 85f).coerceIn(0f, 1f)
        val pullback = if (pitch <= 1f) t * 1.0 else t * 1.5
        val zoom = (preset.ofmZoom - pullback).coerceIn(14.2, 20.2)
        return zoom to pitch
    }

    private fun applyCameraPreset(idx: Int, animate: Boolean, showToast: Boolean) {
        if (!isAdded || !::mapView.isInitialized) return
        activeCamPresetIdx = ((idx % cameraPresets.size) + cameraPresets.size) % cameraPresets.size
        val preset = cameraPresets[activeCamPresetIdx]
        userExploringMap = false
        autoRelockHandler.removeCallbacks(autoRelockRunnable)

        if (activeProvider == MapProvider.OPEN_FREE_MAP && webMapView?.isVisible == true) {
            val (ofmZoom, ofmPitch) = computeOpenFreeMapChaseParams(currentSpeedKmh)
            val brg = if (isNavigating || currentSpeedKmh >= 4) currentBearing else 0f
            webMapView?.evaluateJavascript(
                "window.applyCamPreset && window.applyCamPreset($ofmZoom, $ofmPitch, $currentLat, $currentLon, $brg);",
                null
            )
        } else if (mapView.isVisible) {
            val (dynZoom, _) = computeDynamicChaseParams(currentSpeedKmh)
            userTiltDeg = if (AppConfig.isNav3DTiltEnabled(requireContext())) preset.tiltDeg else 0f
            myLocationOverlay?.enableFollowLocation()
            applyTiltAngle(userTiltDeg, animate = animate)
            mapView.controller.setZoom(dynZoom)
            mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
            if (isNavigating || currentSpeedKmh >= 4) {
                animateMapOrientationTo(-currentBearing, durationMs = if (animate) 380L else 0L)
            }
            scheduleGlassBackdropRefresh(immediate = true)
        }

        if (showToast && isAdded) {
            Toast.makeText(requireContext(), "Camera: ${preset.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleCameraOrRecenterTap() {
        if (!isAdded) return
        if (isNavigating && isOverviewMode) {
            isOverviewMode = false
            btnRouteOverview.text = "Overview"
            applyCameraPreset(activeCamPresetIdx, animate = true, showToast = true)
            return
        }
        val isOfm = (activeProvider == MapProvider.OPEN_FREE_MAP && webMapView?.isVisible == true)
        val wasUnlocked = userExploringMap || (!isOfm && mapView.isVisible && myLocationOverlay?.isFollowLocationEnabled != true)
        if (wasUnlocked) {
            // 1st tap while panned/rotated away: immediately snap & lock back behind car!
            applyCameraPreset(activeCamPresetIdx, animate = true, showToast = true)
        } else {
            // Already locked on car: cycle like game 'C' camera button (Close -> Medium -> Far -> Zoom Out -> Close)!
            applyCameraPreset((activeCamPresetIdx + 1) % cameraPresets.size, animate = true, showToast = true)
        }
    }

    private fun performAutoRelockToCar() {
        if (!isAdded || isOverviewMode || !::mapView.isInitialized || !mapView.isVisible) return
        userExploringMap = false
        myLocationOverlay?.enableFollowLocation()
        val preset = cameraPresets[activeCamPresetIdx.coerceIn(0, cameraPresets.lastIndex)]
        val (dynZoom, _) = computeDynamicChaseParams(currentSpeedKmh)
        userTiltDeg = if (AppConfig.isNav3DTiltEnabled(requireContext())) preset.tiltDeg else 0f
        applyTiltAngle(userTiltDeg, animate = true)
        mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
        if (abs(mapView.zoomLevelDouble - dynZoom) > 0.25) {
            mapView.controller.setZoom(dynZoom)
        }
        val targetOrient = if (isNavigating || currentSpeedKmh >= 4) -currentBearing else 0f
        animateMapOrientationTo(targetOrient, durationMs = 450L)
        scheduleGlassBackdropRefresh(immediate = true)
    }

    private fun bringCar3DOverlayToTop() {
        if (!::mapView.isInitialized) return
        car3DMapOverlay?.let { ov ->
            mapView.overlays.remove(ov)
            mapView.overlays.add(ov)
        }
    }

    private fun updateDynamicChaseAnchor(speedKmh: Int) {
        if (!isAdded || !::mapView.isInitialized || !::car3DRoadRenderer.isInitialized) return
        val chaseEngaged = is3DChaseActive && !isOverviewMode && (isNavigating || (myLocationOverlay?.isFollowLocationEnabled == true && userTiltDeg > 8f))
        if (!chaseEngaged) return
        val (_, desiredAnchorY) = computeDynamicChaseParams(speedKmh)
        if (abs(desiredAnchorY - activeAnchorYRatio) < 0.008f) return
        activeAnchorYRatio += (desiredAnchorY - activeAnchorYRatio) * 0.30f

        val h = mapViewportContainer.height.takeIf { it > 0 } ?: mapView.height.takeIf { it > 0 } ?: 600
        val pivotScreenY = h * activeAnchorYRatio
        val offsetY = (pivotScreenY - h * 0.5f).roundToInt().coerceAtLeast(0)
        mapView.pivotY = pivotScreenY
        mapView.setMapCenterOffset(0, offsetY)
        mapView.invalidate()
    }

    private fun applyNav3DTiltMode(enable3DChase: Boolean) {
        if (!isAdded || !::mapView.isInitialized || !::car3DRoadRenderer.isInitialized) return
        val ctx = requireContext()
        val targetTilt = if (enable3DChase && mapView.isVisible && AppConfig.isNav3DTiltEnabled(ctx)) 42f else 0f
        userTiltDeg = targetTilt
        applyTiltAngle(targetTilt, animate = true)
    }

    private fun applyTiltAngle(tiltDeg: Float, animate: Boolean) {
        if (!isAdded || !::mapView.isInitialized || !::car3DRoadRenderer.isInitialized) return
        val ctx = requireContext()
        val clampedTilt = tiltDeg.coerceIn(0f, 55f)
        val use3DOverlay = mapView.isVisible && AppConfig.isNav3DTiltEnabled(ctx)
        is3DChaseActive = use3DOverlay

        val w = mapViewportContainer.width.takeIf { it > 0 } ?: mapView.width.takeIf { it > 0 } ?: 800
        val h = mapViewportContainer.height.takeIf { it > 0 } ?: mapView.height.takeIf { it > 0 } ?: 600
        val useChaseOffset = !isOverviewMode && clampedTilt > 8f && (isNavigating || myLocationOverlay?.isFollowLocationEnabled == true)
        val anchorYRatio = if (useChaseOffset) computeDynamicChaseParams(currentSpeedKmh).second else 0.50f
        activeAnchorYRatio = anchorYRatio
        val pivotScreenY = h * anchorYRatio
        val offsetY = (pivotScreenY - h * 0.5f).roundToInt().coerceAtLeast(0)

        val density = resources.displayMetrics.density
        mapView.cameraDistance = 9500f * density
        mapView.pivotX = w * 0.5f
        mapView.pivotY = pivotScreenY

        if (useChaseOffset) {
            mapView.setMapCenterOffset(0, offsetY)
        } else {
            mapView.setMapCenterOffset(0, 0)
        }

        val tiltRatio = clampedTilt / 55f
        val targetScale = 1f + tiltRatio * 0.44f
        val dur = if (animate && AppConfig.isSmoothAnimations(ctx)) 320L else 0L
        mapView.animate().cancel()
        if (dur > 0L) {
            mapView.animate()
                .rotationX(clampedTilt)
                .scaleX(targetScale)
                .scaleY(targetScale)
                .setDuration(dur)
                .setUpdateListener { mapView.invalidate() }
                .withEndAction {
                    mapView.invalidate()
                    scheduleGlassBackdropRefresh(immediate = true)
                }
                .start()
        } else {
            mapView.rotationX = clampedTilt
            mapView.scaleX = targetScale
            mapView.scaleY = targetScale
            scheduleGlassBackdropRefresh()
        }

        if (clampedTilt > 5f) {
            updateHorizonFadeGradient()
            horizonFadeView.alpha = (clampedTilt / 42f).coerceIn(0f, 1f)
            horizonFadeView.isVisible = true
        } else {
            horizonFadeView.isVisible = false
        }

        if (use3DOverlay) {
            val dot = getTransparentDot()
            myLocationOverlay?.apply {
                setDrawAccuracyEnabled(false)
                setDirectionArrow(dot, dot)
                setPersonAnchor(0.5f, 0.5f)
                setDirectionAnchor(0.5f, 0.5f)
            }
            car3DRoadRenderer.refreshAppearance(ctx)
            car3DRoadRenderer.setActive(true)
            car3DRoadRenderer.updateTelemetry(currentSpeedKmh, 0f)
            bringCar3DOverlayToTop()
        } else {
            car3DRoadRenderer.setActive(false)
            applyFlatMapCarBitmap()
        }
        mapView.invalidate()
    }

    private fun openSystemLocationSettings() {
        if (!isAdded) return
        try {
            Toast.makeText(requireContext(), "Turn ON Location for GPS lock", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        } catch (_: Exception) {
        }
    }

    private fun updateHorizonFadeGradient() {
        if (!isAdded || !::horizonFadeView.isInitialized) return
        val dark = AppConfig.isNightNow(requireContext())
        val topCol = if (dark) 0xDD0B1220.toInt() else 0xCCF1F5F9.toInt()
        val midCol = if (dark) 0x550B1220 else 0x55F1F5F9
        horizonFadeView.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(topCol, midCol, Color.TRANSPARENT)
        )
    }

    // ==================== ADD STOP ALONG ROUTE (GOOGLE MAPS STYLE) ====================

    private fun toggleAddStopPanel() {
        if (!isNavigating) return
        val next = !addStopPanel.isVisible
        addStopPanel.isVisible = next
        if (next) {
            rebuildAddStopCategoryChips()
            addStopResultsBox.removeAllViews()
            addStopInput.setText("")
            scheduleGlassBackdropRefresh(immediate = true)
        } else {
            hideKeyboard(addStopInput)
        }
    }

    private fun rebuildAddStopCategoryChips() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        addStopCatRow.removeAllViews()

        val categories = listOf(
            "Petrol Pump" to "Petrol Pump",
            "CNG Station" to "CNG Station",
            "Food / Dhaba" to "Restaurant",
            "Cafe" to "Cafe",
            "Parking" to "Parking",
            "ATM" to "ATM",
            "Hospital" to "Hospital"
        )
        categories.forEachIndexed { idx, (label, query) ->
            val btn = Button(ctx).apply {
                text = label
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                setTextColor(p.textPrimary)
                setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false))
                setOnClickListener {
                    addStopInput.setText(label)
                    searchStopsAlongRoute(query)
                }
            }
            addStopCatRow.addView(btn, LinearLayout.LayoutParams(-2, -2).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 6, false)
            })
        }
    }

    private fun searchStopsAlongRoute(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank() || !isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        addStopResultsBox.removeAllViews()
        addStopResultsBox.addView(TextView(ctx).apply {
            text = "Searching \"$query\" along route..."
            setTextColor(p.textSecondary)
            textSize = AppConfig.sp(ctx, 12f)
            setPadding(4, 6, 4, 6)
        })

        addStopSearchJob?.cancel()
        addStopSearchJob = lifecycleScope.launch {
            val route = pendingRoute
            val biasPt = if (route != null && route.points.size >= 4) {
                route.points[(route.points.size * 0.30).toInt().coerceIn(0, route.points.lastIndex)]
            } else {
                GeoPoint(currentLat, currentLon)
            }

            val nearCar = fetchPlacesNearPoint(query, currentLat, currentLon, limit = 5)
            val nearMid = if (haversineKm(currentLat, currentLon, biasPt.latitude, biasPt.longitude) > 1.2) {
                fetchPlacesNearPoint(query, biasPt.latitude, biasPt.longitude, limit = 5)
            } else emptyList()

            val merged = (nearCar + nearMid)
                .distinctBy { "${it.name.lowercase()}_${(it.lat * 1000).roundToInt()}_${(it.lon * 1000).roundToInt()}" }
                .map { s ->
                    val offRouteKm = if (route != null && route.points.isNotEmpty()) {
                        route.points.filterIndexed { i, _ -> i % maxOf(1, route.points.size / 30) == 0 }
                            .minOf { pt -> haversineKm(s.lat, s.lon, pt.latitude, pt.longitude) }
                    } else s.distKm
                    s to (offRouteKm * 2.5 + s.distKm * 0.6)
                }
                .sortedBy { it.second }
                .map { it.first }
                .take(4)

            if (!isAdded) return@launch
            addStopResultsBox.removeAllViews()
            if (merged.isEmpty()) {
                addStopResultsBox.addView(TextView(ctx).apply {
                    text = "No matching stops found along route"
                    setTextColor(p.textSecondary)
                    textSize = AppConfig.sp(ctx, 12f)
                    setPadding(4, 6, 4, 6)
                })
                return@launch
            }

            val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
            merged.forEach { item ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12)
                    setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 7, false))
                }
                val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val distStr = if (item.distKm < 1.0) "${(item.distKm * 1000).roundToInt()} m" else String.format(Locale.US, "%.1f km", item.distKm)
                textCol.addView(TextView(ctx).apply {
                    text = "${item.name} • $distStr"
                    setTextColor(p.textPrimary)
                    textSize = AppConfig.sp(ctx, 13f)
                    typeface = tfBold
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (item.subtitle.isNotBlank()) {
                    textCol.addView(TextView(ctx).apply {
                        text = item.subtitle
                        setTextColor(p.textSecondary)
                        textSize = AppConfig.sp(ctx, 11f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                val btnAdd = Button(ctx).apply {
                    text = "+ Add"
                    isAllCaps = false
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    textSize = AppConfig.sp(ctx, 11.5f)
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, 0xFF16A34A.toInt(), 10)
                    setTextColor(Color.WHITE)
                    setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false))
                    setOnClickListener {
                        addStopToActiveRoute(WaypointStop(item.name, item.subtitle, GeoPoint(item.lat, item.lon)))
                    }
                }
                row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
                row.addView(btnAdd, LinearLayout.LayoutParams(-2, -2))
                addStopResultsBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 5, false) })
            }
        }
    }

    private fun addStopToActiveRoute(stop: WaypointStop) {
        val route = pendingRoute ?: return
        hideKeyboard(addStopInput)
        addStopPanel.isVisible = false
        activeStops.add(stop)
        updateViaStopBar()
        Toast.makeText(requireContext(), "Added stop: ${stop.name}", Toast.LENGTH_SHORT).show()
        speakNav("Adding stop at ${stop.name}")
        previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
    }

    private fun clearAllStopsAndReroute() {
        val route = pendingRoute ?: return
        activeStops.clear()
        removeStopMarkers()
        updateViaStopBar()
        Toast.makeText(requireContext(), "Pit-stop removed — rerouting direct", Toast.LENGTH_SHORT).show()
        previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
    }

    private fun removeStopMarkers() {
        stopMarkers.forEach { mapView.overlays.remove(it) }
        stopMarkers.clear()
    }

    private fun refreshStopMarkersOnMap() {
        removeStopMarkers()
        activeStops.forEachIndexed { idx, st ->
            val m = Marker(mapView).apply {
                position = st.point
                title = "Stop ${idx + 1}: ${st.name}"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            stopMarkers.add(m)
            mapView.overlays.add(m)
        }
        bringCar3DOverlayToTop()
    }

    private fun updateViaStopBar() {
        if (!::viaStopBar.isInitialized) return
        if (isNavigating && activeStops.isNotEmpty()) {
            val names = activeStops.joinToString(" → ") { it.name }
            viaStopText.text = "Pit-Stop: $names"
            viaStopBar.isVisible = true
        } else {
            viaStopBar.isVisible = false
        }
    }

    // ==================== LIVE ROAD SPEED LIMIT ====================

    private fun refreshRoadSpeedLimitIfNeeded(lat: Double, lon: Double, force: Boolean = false) {
        if (!isAdded) return
        val mode = AppConfig.getSpeedLimitKmh(requireContext())
        if (mode >= 0) {
            updateSpeedometerAndSign(currentSpeedKmh)
            return
        }
        val now = System.currentTimeMillis()
        val movedKm = haversineKm(lastRoadLimitLat, lastRoadLimitLon, lat, lon)
        if (!force && movedKm < 0.25 && (now - lastRoadLimitFetchMs) < 18_000L) return

        lastRoadLimitLat = lat
        lastRoadLimitLon = lon
        lastRoadLimitFetchMs = now

        roadLimitJob?.cancel()
        routeTrafficJob?.cancel()
        routeTrafficRefreshJob?.cancel()
        roadLimitJob = lifecycleScope.launch(Dispatchers.IO) {
            val resolved = queryOsmRoadSpeedLimit(lat, lon)
            if (resolved != null && isAdded) {
                detectedRoadLimitKmh = resolved
                withContext(Dispatchers.Main) {
                    updateSpeedometerAndSign(currentSpeedKmh)
                }
            }
        }
    }

    private suspend fun queryOsmRoadSpeedLimit(lat: Double, lon: Double): Int? {
        return try {
            val q = "[out:json][timeout:4];way(around:35,$lat,$lon)[\"highway\"];out tags;"
            val body = FormBody.Builder().add("data", q).build()
            val req = Request.Builder()
                .url("https://overpass-api.de/api/interpreter")
                .header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)")
                .post(body)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return null
                val elements = JSONObject(resp.body?.string().orEmpty()).optJSONArray("elements") ?: return null
                var fallbackFromClass: Int? = null
                for (i in 0 until elements.length()) {
                    val tags = elements.getJSONObject(i).optJSONObject("tags") ?: continue
                    val rawMax = tags.optString("maxspeed", "").trim()
                    if (rawMax.isNotBlank()) {
                        val num = Regex("(\\d+)").find(rawMax)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        if (num != null && num in 15..160) {
                            return if (rawMax.contains("mph", ignoreCase = true)) (num * 1.609).roundToInt() else num
                        }
                    }
                    if (fallbackFromClass == null) {
                        val hw = tags.optString("highway", "").lowercase()
                        fallbackFromClass = when {
                            hw.startsWith("motorway") -> 100
                            hw.startsWith("trunk") -> 80
                            hw.startsWith("primary") -> 60
                            hw.startsWith("secondary") || hw.startsWith("tertiary") -> 50
                            hw == "residential" || hw == "unclassified" || hw == "living_street" || hw == "service" -> 40
                            else -> null
                        }
                    }
                }
                fallbackFromClass
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun getActiveSpeedLimitKmh(ctx: Context): Int {
        val setting = AppConfig.getSpeedLimitKmh(ctx)
        return when {
            setting == 0 -> 0
            setting > 0 -> setting
            else -> detectedRoadLimitKmh
        }
    }

    private fun updateSpeedometerAndSign(speedKmh: Int) {
        if (!isAdded || !::speedLimitSign.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val activeLimit = getActiveSpeedLimitKmh(ctx)

        if (activeLimit > 0) {
            speedLimitSign.isVisible = true
            speedLimitSign.text = activeLimit.toString()
        } else {
            speedLimitSign.isVisible = false
        }

        if (activeLimit > 0 && speedKmh > activeLimit + 3) {
            speedCard.background = AppConfig.roundedBg(ctx, 0xFFDC2626.toInt(), 20)
            speedText.setTextColor(Color.WHITE)
            unitText.setTextColor(0xFFFEE2E2.toInt())
            val now = System.currentTimeMillis()
            if (now - lastOverspeedVoiceMs > 30_000L) {
                lastOverspeedVoiceMs = now
                speakNav("Speed limit $activeLimit")
            }
        } else {
            speedCard.background = AppConfig.frostedOverlayBg(ctx, speedCard, glassBackdrop, p, 20)
            speedText.setTextColor(p.textPrimary)
            unitText.setTextColor(p.textSecondary)
        }
    }

    private fun updateTrafficChipLabel() {
        if (!isAdded || !::btnTrafficToggle.isInitialized) return
        val on = AppConfig.isTrafficLayerEnabled(requireContext())
        btnTrafficToggle.text = if (on) "Traffic" else "No Traf"
    }

    private fun applyNavBannerPosition() {
        if (!isAdded || !::navBannerCard.isInitialized || !::topOverlayRef.isInitialized || !::bottomStackRef.isInitialized) return
        val ctx = requireContext()
        val atBottom = AppConfig.isNavBannerAtBottom(ctx)
        (navBannerCard.parent as? ViewGroup)?.removeView(navBannerCard)
        (viaStopBar.parent as? ViewGroup)?.removeView(viaStopBar)

        val navLp = LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            if (atBottom) bottomMargin = AppConfig.dp(ctx, 6) else topMargin = AppConfig.dp(ctx, 6)
        }
        val viaLp = LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            if (atBottom) bottomMargin = AppConfig.dp(ctx, 5) else topMargin = AppConfig.dp(ctx, 4)
        }
        if (atBottom) {
            bottomStackRef.addView(navBannerCard, 0, navLp)
            bottomStackRef.addView(viaStopBar, 1, viaLp)
        } else {
            val insertIdx = topOverlayRef.indexOfChild(searchSuggestionsBox).let { if (it >= 0) it + 1 else topOverlayRef.childCount }
            topOverlayRef.addView(navBannerCard, insertIdx, navLp)
            topOverlayRef.addView(viaStopBar, insertIdx + 1, viaLp)
        }
    }

    private fun updateSatChipStyle() {
        if (!isAdded || !::btnSatToggle.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val isSat = (activeProvider == MapProvider.GOOGLE_SATELLITE)
        val isVec = (activeProvider == MapProvider.OPEN_FREE_MAP)
        btnSatToggle.text = when {
            isSat -> "Satellite"
            isVec -> "3D Map"
            else -> "Road"
        }
        val highlight = isSat || isVec
        btnSatToggle.background = if (highlight) {
            AppConfig.roundedBg(ctx, p.primary, 17)
        } else {
            AppConfig.frostedOverlayBg(ctx, btnSatToggle, glassBackdrop, p, 17)
        }
        btnSatToggle.setTextColor(if (highlight) p.onPrimary else p.textPrimary)
    }

    private fun showSavePlaceDialog(key: String, label: String) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            setText(AppConfig.getSavedPlace(ctx, key, ""))
            hint = "Enter $label address or tap Use Current GPS"
            setPadding(24, 18, 24, 18)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Save $label Location")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val txt = input.text.toString().trim()
                if (txt.isNotBlank()) {
                    AppConfig.setSavedPlace(ctx, key, txt)
                    Toast.makeText(ctx, "$label saved!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Use Current GPS") { _, _ ->
                val coord = String.format(Locale.US, "%.5f,%.5f", currentLat, currentLon)
                AppConfig.setSavedPlace(ctx, key, coord)
                Toast.makeText(ctx, "$label set to current GPS!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ==================== PLACE SEARCH & SUGGESTIONS ====================

    private fun showRecentPlacesDropdown() {
        val ctx = requireContext()
        val recent = AppConfig.getRecentPlaces(ctx)
        if (recent.isEmpty()) {
            searchSuggestionsBox.isVisible = false
            return
        }
        renderPlaceSuggestions(recent.map { r ->
            PlaceSuggestion(
                name = r.name,
                subtitle = if (r.subtitle.isNotBlank()) "Recent • ${r.subtitle}" else "Recent place",
                lat = r.lat,
                lon = r.lon,
                distKm = haversineKm(currentLat, currentLon, r.lat, r.lon)
            )
        })
    }

    private fun schedulePlaceSuggestions(query: String) {
        placeSuggestJob?.cancel()
        if (query.length < 2) {
            searchSuggestionsBox.isVisible = false
            return
        }
        placeSuggestJob = lifecycleScope.launch {
            delay(250L)
            val results = fetchPlacesNearPoint(query, currentLat, currentLon, limit = 6).take(5)
            if (!isAdded) return@launch
            if (results.isEmpty()) searchSuggestionsBox.isVisible = false else renderPlaceSuggestions(results)
        }
    }

    private suspend fun fetchPlacesNearPoint(
        query: String,
        biasLat: Double,
        biasLon: Double,
        limit: Int = 6
    ): List<PlaceSuggestion> = withContext(Dispatchers.IO) {
        val out = mutableListOf<PlaceSuggestion>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://photon.komoot.io/api/?q=$encoded&lat=$biasLat&lon=$biasLon&limit=$limit"
            val req = Request.Builder().url(url).header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)").build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (resp.isSuccessful) {
                    val features = JSONObject(resp.body?.string().orEmpty()).optJSONArray("features")
                    if (features != null) {
                        for (i in 0 until features.length()) {
                            val f = features.getJSONObject(i)
                            val props = f.optJSONObject("properties") ?: continue
                            val coords = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                            val lon = coords.optDouble(0, Double.NaN)
                            val lat = coords.optDouble(1, Double.NaN)
                            if (lat.isNaN() || lon.isNaN()) continue
                            val name = props.optString("name").ifBlank { props.optString("street") }.ifBlank { query }
                            val parts = listOf(
                                props.optString("street"), props.optString("district"),
                                props.optString("city"), props.optString("state")
                            ).filter { it.isNotBlank() && !it.equals(name, ignoreCase = true) }.distinct()
                            out.add(PlaceSuggestion(name, parts.take(3).joinToString(", "), lat, lon, haversineKm(currentLat, currentLon, lat, lon)))
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        out.sortedBy { it.distKm }
    }

    private fun renderPlaceSuggestions(items: List<PlaceSuggestion>) {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        searchSuggestionsBox.removeAllViews()
        searchSuggestionsBox.background = AppConfig.frostedOverlayBg(ctx, searchSuggestionsBox, glassBackdrop, p, 16)
        searchSuggestionsBox.setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false))

        items.forEach { item ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 7, false))
                setOnClickListener {
                    suppressSearchWatch = true
                    searchInput.setText(item.name)
                    suppressSearchWatch = false
                    searchSuggestionsBox.isVisible = false
                    hideKeyboard(searchInput)
                    AppConfig.addRecentPlace(ctx, RecentPlace(item.name, item.subtitle, item.lat, item.lon))
                    previewRouteToPoint(GeoPoint(item.lat, item.lon), item.name, item.subtitle)
                }
            }
            val title = TextView(ctx).apply {
                val distStr = if (item.distKm < 1.0) "${(item.distKm * 1000).roundToInt()} m" else String.format(Locale.US, "%.1f km", item.distKm)
                text = "${item.name}  •  $distStr"
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 13.5f)
                typeface = AppConfig.getTypeface(ctx, extraBold = true)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(title)
            if (item.subtitle.isNotBlank()) {
                val sub = TextView(ctx).apply {
                    text = item.subtitle
                    setTextColor(p.textSecondary)
                    textSize = AppConfig.sp(ctx, 11.5f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                row.addView(sub)
            }
            searchSuggestionsBox.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        searchSuggestionsBox.isVisible = true
        scheduleGlassBackdropRefresh(immediate = true)
    }

    private fun hideKeyboard(v: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    private fun makeIconBtn(ctx: Context, resId: Int, desc: String, onClick: () -> Unit): ImageButton {
        return ImageButton(ctx).apply {
            setImageResource(resId)
            contentDescription = desc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 7, false))
            setOnClickListener { onClick() }
        }
    }

    // ==================== MAP PROVIDERS & THEME ====================

    @SuppressLint("SetJavaScriptEnabled")
    fun applyMapProvider(provider: MapProvider, forceReload: Boolean = false) {
        if (!::mapView.isInitialized || (!forceReload && activeProvider == provider)) return
        val ctx = requireContext()
        val unloadPrev = AppConfig.isAutoUnloadPreviousMap(ctx)
        activeProvider = provider

        if (unloadPrev && !forceReload) {
            mapView.tileProvider.clearTileCache()
            webMapView?.let { wv ->
                wv.loadUrl("about:blank")
                wv.clearCache(true)
                mapRoot.removeView(wv)
                wv.destroy()
            }
            webMapView = null
        }

        val isWebMap = provider == MapProvider.OPEN_FREE_MAP
        val trafficOn = AppConfig.isTrafficLayerEnabled(ctx)
        btnTrafficToggle.isVisible = true
        btnSatToggle.isVisible = true
        updateSatChipStyle()

        if (!isWebMap) {
            webMapView?.isVisible = false
            mapViewportContainer.isVisible = true
            mapView.isVisible = true
            val ts = when (provider) {
                MapProvider.GOOGLE_SATELLITE -> if (trafficOn) googleSatTrafficTiles else googleSatCleanTiles
                else -> if (trafficOn) googleRoadTrafficTiles else googleRoadCleanTiles
            }
            mapView.setTileSource(ts)
            mapView.controller.setCenter(GeoPoint(currentLat, currentLon))
            applyMapTileTheme()
            mapView.invalidate()
            mapViewportContainer.postDelayed({ scheduleGlassBackdropRefresh(immediate = true) }, 350L)
        } else {
            mapView.isVisible = false
            mapViewportContainer.isVisible = false
            userExploringMap = false
            autoRelockHandler.removeCallbacks(autoRelockRunnable)
            if (webMapView == null) {
                val dragSlopPx = AppConfig.dp(ctx, 12, false).toFloat()
                var wvDownX = 0f
                var wvDownY = 0f
                webMapView = WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onCarTapped() {
                            activity?.runOnUiThread {
                                if (isAdded) (activity as? MainActivity)?.showQuickCarPicker()
                            }
                        }
                    }, "VektorMapBridge")
                    setOnTouchListener { _, ev ->
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                wvDownX = ev.x
                                wvDownY = ev.y
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (abs(ev.x - wvDownX) > dragSlopPx || abs(ev.y - wvDownY) > dragSlopPx) {
                                    userExploringMap = true
                                    autoRelockHandler.removeCallbacks(autoRelockRunnable)
                                }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (userExploringMap && !isOverviewMode) {
                                    autoRelockHandler.removeCallbacks(autoRelockRunnable)
                                    autoRelockHandler.postDelayed({ userExploringMap = false }, 3500L)
                                }
                            }
                        }
                        false
                    }
                }
                mapRoot.addView(webMapView, 1, FrameLayout.LayoutParams(-1, -1))
            }
            webMapView?.isVisible = true
            loadOpenFreeMap3DHtml(webMapView!!)
        }
    }

    private fun applyMapTileTheme() {
        if (!isAdded || !::mapView.isInitialized) return
        val dark = AppConfig.isNightNow(requireContext())
        val allowInvert = dark && activeProvider != MapProvider.GOOGLE_SATELLITE
        if (allowInvert) {
            val inverseMatrix = floatArrayOf(
                -1.0f, 0.0f, 0.0f, 0.0f, 255f,
                0.0f, -1.0f, 0.0f, 0.0f, 255f,
                0.0f, 0.0f, -1.0f, 0.0f, 255f,
                0.0f, 0.0f, 0.0f, 1.0f, 0.0f
            )
            mapView.overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(inverseMatrix))
        } else {
            mapView.overlayManager.tilesOverlay.setColorFilter(null)
        }
        if (webMapView != null && activeProvider == MapProvider.OPEN_FREE_MAP) {
            webMapView?.evaluateJavascript("window.setMapDarkTheme && window.setMapDarkTheme($dark);", null)
        }
        updateHorizonFadeGradient()
    }

    private fun loadOpenFreeMap3DHtml(wv: WebView) {
        val ctx = requireContext()
        val dark = AppConfig.isNightNow(ctx)
        val trafficOn = AppConfig.isTrafficLayerEnabled(ctx)
        val styleUrl = if (dark) {
            "https://tiles.openfreemap.org/styles/dark"
        } else {
            "https://tiles.openfreemap.org/styles/liberty"
        }
        val (carB64, carRgb, carIsStock) = buildCarMeshJsPayload()
        val (initZoom, initPitchVal) = computeOpenFreeMapChaseParams(currentSpeedKmh)
        val initPitch = initPitchVal.toDouble()
        val initRouteJson = if (lastTrafficRouteGeoJson.isNotBlank()) lastTrafficRouteGeoJson else "{\"type\":\"FeatureCollection\",\"features\":[]}"
        val initSpeedCamsJson = if (AppConfig.isSpeedCamAlertsEnabled(ctx)) {
            SpeedCameraManager.toGeoJsonString(ctx, currentLat, currentLon)
        } else {
            "{\"type\":\"FeatureCollection\",\"features\":[]}"
        }
        val initDestJs = pendingRoute?.destPoint?.let { "[${it.longitude}, ${it.latitude}]" } ?: "null"

        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no" />
              <link href="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css" rel="stylesheet" />
              <script src="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js"></script>
              <style>
                html,body,#map{margin:0;padding:0;width:100%;height:100%;background:${if (dark) "#0b1120" else "#e2e8f0"};overflow:hidden;}
                .maplibregl-ctrl-attrib,.maplibregl-ctrl-bottom-right,.maplibregl-ctrl-bottom-left,.maplibregl-ctrl-logo{display:none!important;visibility:hidden!important;pointer-events:none!important;}
              </style>
            </head>
            <body>
              <div id="map"></div>
              <script>
                let currentDarkStyle = $dark;
                const map = new maplibregl.Map({
                  container: 'map',
                  style: '$styleUrl',
                  center: [$currentLon, $currentLat],
                  zoom: $initZoom,
                  pitch: $initPitch,
                  bearing: $currentBearing,
                  maxZoom: 21.5,
                  antialias: true,
                  attributionControl: false
                });

                let destMarker = null;
                let destCoord = $initDestJs;
                let lastLat = $currentLat, lastLon = $currentLon, lastBearing = $currentBearing;
                let presetZoom = $initZoom, presetPitch = $initPitch;
                let userExploring = false, isOverviewLock = false, relockTimer = null;
                let presetAnimUntilMs = 0;
                function getChasePadding(pitch) {
                  return (pitch > 5)
                    ? { top: Math.round(window.innerHeight * 0.28), bottom: 0, left: 0, right: 0 }
                    : { top: 0, bottom: 0, left: 0, right: 0 };
                }
                let trafficVisible = $trafficOn;
                let pendingRouteGeoJson = $initRouteJson;
                let pendingSpeedCamsGeoJson = $initSpeedCamsJson;

                // ---- Vektor v3.1.0 Float64-Precision 3D WebGL Car Engine ----
                // Computes MVP = ProjMatrix * ModelMatrix in 64-bit IEEE-754 double on CPU
                // before uploading u_mvp, completely eliminating float32 Mercator vertex snapping/glitching!
                let carBodyData = null;
                let carBodyVertCount = 0;
                let carShadowData = null;
                let carShadowVertCount = 0;
                let carMeshDirty = true;

                function mat4Mul64(a, b) {
                  const out = new Float64Array(16);
                  for (let col = 0; col < 4; col++) {
                    const c4 = col * 4;
                    const b0 = b[c4], b1 = b[c4 + 1], b2 = b[c4 + 2], b3 = b[c4 + 3];
                    out[c4]     = a[0]*b0 + a[4]*b1 + a[8]*b2  + a[12]*b3;
                    out[c4 + 1] = a[1]*b0 + a[5]*b1 + a[9]*b2  + a[13]*b3;
                    out[c4 + 2] = a[2]*b0 + a[6]*b1 + a[10]*b2 + a[14]*b3;
                    out[c4 + 3] = a[3]*b0 + a[7]*b1 + a[11]*b2 + a[15]*b3;
                  }
                  return out;
                }

                function buildShadowQuad(halfW, halfL) {
                  // Generous penumbra quad with normalized UV [-1, 1] stored in a_norm.xz for soft elliptical radial fade
                  const sw = halfW * 1.48, sl = halfL * 1.38;
                  const y = 0.022;
                  const verts = [
                    [-sw, y, -sl, -1, -1], [ sw, y, -sl,  1, -1], [ sw, y,  sl,  1,  1],
                    [-sw, y, -sl, -1, -1], [ sw, y,  sl,  1,  1], [-sw, y,  sl, -1,  1]
                  ];
                  const out = new Float32Array(verts.length * 10);
                  let o = 0;
                  for (const v of verts) {
                    out[o++]=v[0]; out[o++]=v[1]; out[o++]=v[2];
                    out[o++]=v[3]; out[o++]=1.0;  out[o++]=v[4];
                    out[o++]=0.02; out[o++]=0.04; out[o++]=0.08; out[o++]=1.0;
                  }
                  return { data: out, count: verts.length };
                }

                function buildArrowTriangles(paintRgb, isStock) {
                  const cr = isStock ? 0.22 : paintRgb[0] / 255;
                  const cg = isStock ? 0.74 : paintRgb[1] / 255;
                  const cb = isStock ? 0.97 : paintRgb[2] / 255;
                  const tris = [
                    [[0,0.12,1.65], [-1.10,0.12,-1.15], [0,0.58,0.10], [cr,cg,cb,0]],
                    [[0,0.12,1.65], [0,0.58,0.10], [1.10,0.12,-1.15], [cr,cg,cb,0]],
                    [[-1.10,0.12,-1.15], [0,0.14,-0.48], [0,0.58,0.10], [cr*0.72,cg*0.72,cb*0.72,0]],
                    [[0,0.14,-0.48], [1.10,0.12,-1.15], [0,0.58,0.10], [cr*0.72,cg*0.72,cb*0.72,0]]
                  ];
                  const out = new Float32Array(tris.length * 3 * 10);
                  let o = 0;
                  for (const t of tris) {
                    const a = t[0], b = t[1], c = t[2], col = t[3];
                    const ux = b[0]-a[0], uy = b[1]-a[1], uz = b[2]-a[2];
                    const vx = c[0]-a[0], vy = c[1]-a[1], vz = c[2]-a[2];
                    let nx = uy*vz - uz*vy, ny = uz*vx - ux*vz, nz = ux*vy - uy*vx;
                    const nl = Math.hypot(nx, ny, nz) || 1;
                    nx /= nl; ny /= nl; nz /= nl;
                    for (const pt of [a, b, c]) {
                      out[o++]=pt[0]; out[o++]=pt[1]; out[o++]=pt[2];
                      out[o++]=nx; out[o++]=ny; out[o++]=nz;
                      out[o++]=col[0]; out[o++]=col[1]; out[o++]=col[2]; out[o++]=col[3];
                    }
                  }
                  const sh = buildShadowQuad(1.10, 1.55);
                  return { bodyData: out, bodyCount: tris.length * 3, shadowData: sh.data, shadowCount: sh.count };
                }

                function decodeVmeshBase64(b64, paintRgb, isStock) {
                  if (!b64 || b64.length < 64) return buildArrowTriangles(paintRgb, isStock);
                  try {
                    const bin = atob(b64);
                    const buf = new ArrayBuffer(bin.length);
                    const u8 = new Uint8Array(buf);
                    for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
                    const dv = new DataView(buf);
                    if (u8[0] !== 86 || u8[1] !== 77 || u8[2] !== 48 || u8[3] !== 49) {
                      return buildArrowTriangles(paintRgb, isStock);
                    }
                    const vc = dv.getUint16(4, true);
                    const tc = dv.getUint16(6, true);
                    const halfW = dv.getFloat32(8, true) || 0.90;
                    const halfL = dv.getFloat32(12, true) || 2.05;
                    const scale = 3.2 / 32767.0;
                    const vx = new Float32Array(vc), vy = new Float32Array(vc), vz = new Float32Array(vc);
                    let off = 48;
                    for (let i = 0; i < vc; i++) {
                      vx[i] = dv.getInt16(off, true) * scale; off += 2;
                      vy[i] = dv.getInt16(off, true) * scale + 0.05; off += 2;
                      vz[i] = dv.getInt16(off, true) * scale; off += 2;
                    }
                    const out = new Float32Array(tc * 3 * 10);
                    let o = 0;
                    const pr = paintRgb[0] / 255, pg = paintRgb[1] / 255, pb = paintRgb[2] / 255;
                    for (let t = 0; t < tc; t++) {
                      const i0 = dv.getUint16(off, true);
                      const i1 = dv.getUint16(off + 2, true);
                      const i2 = dv.getUint16(off + 4, true);
                      let r = u8[off + 6] / 255, g = u8[off + 7] / 255, b = u8[off + 8] / 255;
                      const flags = u8[off + 9];
                      off += 10;
                      if ((flags & 2) !== 0 && !isStock) {
                        const lum = 0.65 + 0.35 * (0.299*r + 0.587*g + 0.114*b);
                        r = Math.min(1, pr * lum);
                        g = Math.min(1, pg * lum);
                        b = Math.min(1, pb * lum);
                      }
                      const emissive = (flags & 1) !== 0 ? 1.0 : 0.0;
                      const x0 = vx[i0], y0 = vy[i0], z0 = vz[i0];
                      const x1 = vx[i1], y1 = vy[i1], z1 = vz[i1];
                      const x2 = vx[i2], y2 = vy[i2], z2 = vz[i2];
                      const ux = x1 - x0, uy = y1 - y0, uz = z1 - z0;
                      const wx = x2 - x0, wy = y2 - y0, wz = z2 - z0;
                      let nx = uy*wz - uz*wy, ny = uz*wx - ux*wz, nz = ux*wy - uy*wx;
                      const nl = Math.hypot(nx, ny, nz) || 1;
                      nx /= nl; ny /= nl; nz /= nl;
                      out[o++]=x0; out[o++]=y0; out[o++]=z0; out[o++]=nx; out[o++]=ny; out[o++]=nz; out[o++]=r; out[o++]=g; out[o++]=b; out[o++]=emissive;
                      out[o++]=x1; out[o++]=y1; out[o++]=z1; out[o++]=nx; out[o++]=ny; out[o++]=nz; out[o++]=r; out[o++]=g; out[o++]=b; out[o++]=emissive;
                      out[o++]=x2; out[o++]=y2; out[o++]=z2; out[o++]=nx; out[o++]=ny; out[o++]=nz; out[o++]=r; out[o++]=g; out[o++]=b; out[o++]=emissive;
                    }
                    const sh = buildShadowQuad(halfW, halfL);
                    return { bodyData: out, bodyCount: tc * 3, shadowData: sh.data, shadowCount: sh.count };
                  } catch (e) {
                    return buildArrowTriangles(paintRgb, isStock);
                  }
                }

                window.setCarMesh = function(b64, paintRgb, isStock) {
                  const res = decodeVmeshBase64(b64, paintRgb, isStock);
                  carBodyData = res.bodyData;
                  carBodyVertCount = res.bodyCount;
                  carShadowData = res.shadowData;
                  carShadowVertCount = res.shadowCount;
                  carMeshDirty = true;
                  map.triggerRepaint();
                };
                window.setCarMesh('$carB64', [$carRgb], $carIsStock);

                const car3DLayer = {
                  id: 'vektor-car-3d',
                  type: 'custom',
                  renderingMode: '3d',
                  onAdd: function(mapInst, gl) {
                    const vs = `
                      precision highp float;
                      attribute vec3 a_pos;
                      attribute vec3 a_norm;
                      attribute vec3 a_col;
                      attribute float a_em;
                      uniform mat4 u_mvp;
                      varying vec3 v_norm;
                      varying vec3 v_col;
                      varying float v_em;
                      void main() {
                        gl_Position = u_mvp * vec4(a_pos, 1.0);
                        v_norm = a_norm;
                        v_col = a_col;
                        v_em = a_em;
                      }
                    `;
                    const fs = `
                      precision highp float;
                      uniform float u_alpha;
                      uniform float u_is_shadow;
                      varying vec3 v_norm;
                      varying vec3 v_col;
                      varying float v_em;
                      void main() {
                        if (u_is_shadow > 0.5) {
                          vec2 uv = vec2(v_norm.x, v_norm.z);
                          float d = length(uv);
                          if (d >= 1.0) discard;
                          float core = smoothstep(0.76, 0.18, d);
                          float penumbra = smoothstep(1.0, 0.12, d);
                          float a = (core * 0.40 + penumbra * 0.22) * u_alpha;
                          gl_FragColor = vec4(0.02, 0.04, 0.08, a);
                          return;
                        }
                        // Always-Daylight Studio Automotive Shading (bright & crisp in BOTH Day and Night modes!)
                        vec3 n = normalize(v_norm);
                        vec3 keyDir = normalize(vec3(0.35, 0.90, 0.45));
                        vec3 fillDir = normalize(vec3(-0.55, 0.65, -0.45));
                        vec3 viewDir = normalize(vec3(0.0, 0.72, -0.70));
                        // Half-Lambert wrapped lighting so zero panels fall into black shadow
                        float keyDiff = dot(n, keyDir) * 0.5 + 0.5;
                        float fillDiff = dot(n, fillDir) * 0.5 + 0.5;
                        float topSky = max(n.y, 0.0) * 0.5 + 0.5;
                        vec3 halfV = normalize(keyDir + viewDir);
                        float spec = pow(max(dot(n, halfV), 0.0), 22.0) * 0.28;
                        // Lift dark linear PBR glTF vertex albedos into vibrant daylight sRGB colors
                        vec3 baseCol = pow(clamp(v_col, 0.0, 1.0), vec3(0.68));
                        float shade = 0.72 + 0.34 * keyDiff + 0.16 * fillDiff + 0.10 * topSky;
                        vec3 lit = mix(baseCol * shade + vec3(spec), min(baseCol * 1.18, vec3(1.0)), v_em);
                        gl_FragColor = vec4(min(lit, vec3(1.0)), u_alpha);
                      }
                    `;
                    function comp(type, src) {
                      const sh = gl.createShader(type);
                      gl.shaderSource(sh, src);
                      gl.compileShader(sh);
                      return sh;
                    }
                    this.program = gl.createProgram();
                    gl.attachShader(this.program, comp(gl.VERTEX_SHADER, vs));
                    gl.attachShader(this.program, comp(gl.FRAGMENT_SHADER, fs));
                    gl.linkProgram(this.program);
                    this.aPos = gl.getAttribLocation(this.program, 'a_pos');
                    this.aNorm = gl.getAttribLocation(this.program, 'a_norm');
                    this.aCol = gl.getAttribLocation(this.program, 'a_col');
                    this.aEm = gl.getAttribLocation(this.program, 'a_em');
                    this.uMvp = gl.getUniformLocation(this.program, 'u_mvp');
                    this.uAlpha = gl.getUniformLocation(this.program, 'u_alpha');
                    this.uIsShadow = gl.getUniformLocation(this.program, 'u_is_shadow');
                    this.bodyVbo = gl.createBuffer();
                    this.shadowVbo = gl.createBuffer();
                    this.hasVao = (typeof gl.createVertexArray === 'function');
                    this.bodyVao = this.hasVao ? gl.createVertexArray() : null;
                    this.shadowVao = this.hasVao ? gl.createVertexArray() : null;
                    // Force fresh GPU buffer upload whenever style.load re-adds this layer!
                    carMeshDirty = true;
                  },
                  onRemove: function(mapInst, gl) {
                    if (this.hasVao) {
                      if (this.bodyVao) gl.deleteVertexArray(this.bodyVao);
                      if (this.shadowVao) gl.deleteVertexArray(this.shadowVao);
                    }
                    if (this.bodyVbo) gl.deleteBuffer(this.bodyVbo);
                    if (this.shadowVbo) gl.deleteBuffer(this.shadowVbo);
                    if (this.program) gl.deleteProgram(this.program);
                    this.program = null;
                  },
                  bindAttrs: function(gl, vbo) {
                    const stride = 10 * 4;
                    gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
                    gl.enableVertexAttribArray(this.aPos);
                    gl.vertexAttribPointer(this.aPos, 3, gl.FLOAT, false, stride, 0);
                    gl.enableVertexAttribArray(this.aNorm);
                    gl.vertexAttribPointer(this.aNorm, 3, gl.FLOAT, false, stride, 3 * 4);
                    gl.enableVertexAttribArray(this.aCol);
                    gl.vertexAttribPointer(this.aCol, 3, gl.FLOAT, false, stride, 6 * 4);
                    gl.enableVertexAttribArray(this.aEm);
                    gl.vertexAttribPointer(this.aEm, 1, gl.FLOAT, false, stride, 9 * 4);
                  },
                  render: function(gl, matrix) {
                    if (!this.program || !carBodyData || carBodyVertCount <= 0) return;
                    const projMat = (matrix && matrix.defaultProjectionData && matrix.defaultProjectionData.mainMatrix)
                      ? matrix.defaultProjectionData.mainMatrix
                      : matrix;
                    if (!projMat || projMat.length < 16) return;

                    if (carMeshDirty) {
                      if (this.hasVao) gl.bindVertexArray(this.bodyVao);
                      gl.bindBuffer(gl.ARRAY_BUFFER, this.bodyVbo);
                      gl.bufferData(gl.ARRAY_BUFFER, carBodyData, gl.STATIC_DRAW);
                      if (this.hasVao) this.bindAttrs(gl, this.bodyVbo);

                      if (carShadowData && carShadowVertCount > 0) {
                        if (this.hasVao) gl.bindVertexArray(this.shadowVao);
                        gl.bindBuffer(gl.ARRAY_BUFFER, this.shadowVbo);
                        gl.bufferData(gl.ARRAY_BUFFER, carShadowData, gl.STATIC_DRAW);
                        if (this.hasVao) this.bindAttrs(gl, this.shadowVbo);
                      }
                      if (this.hasVao) gl.bindVertexArray(null);
                      carMeshDirty = false;
                    }

                    const merc = maplibregl.MercatorCoordinate.fromLngLat([lastLon, lastLat], 0);
                    // .vmesh assets are in exact real meters (~4.2m long x ~1.9m wide); 1.15x = true road-lane proportion at EVERY zoom!
                    const s = merc.meterInMercatorCoordinateUnits() * 1.15;
                    const rad = lastBearing * Math.PI / 180.0;
                    const cs = Math.cos(rad) * s;
                    const sn = Math.sin(rad) * s;
                    const modelMat64 = new Float64Array([
                      cs,  sn,  0,   0,
                      0,   0,   s,   0,
                      sn, -cs,  0,   0,
                      merc.x, merc.y, merc.z, 1
                    ]);
                    const mvp32 = new Float32Array(mat4Mul64(projMat, modelMat64));

                    gl.useProgram(this.program);
                    gl.uniformMatrix4fv(this.uMvp, false, mvp32);

                    gl.enable(gl.DEPTH_TEST);
                    gl.depthFunc(gl.LEQUAL);
                    gl.depthMask(true);
                    gl.clear(gl.DEPTH_BUFFER_BIT);
                    gl.disable(gl.STENCIL_TEST);
                    gl.disable(gl.CULL_FACE);

                    // Pass 1: Soft feathered elliptical ground contact shadow under tires
                    if (carShadowData && carShadowVertCount > 0) {
                      gl.enable(gl.BLEND);
                      gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
                      gl.depthMask(false);
                      gl.uniform1f(this.uIsShadow, 1.0);
                      gl.uniform1f(this.uAlpha, currentDarkStyle ? 0.92 : 0.78);
                      if (this.hasVao) {
                        gl.bindVertexArray(this.shadowVao);
                      } else {
                        this.bindAttrs(gl, this.shadowVbo);
                      }
                      gl.drawArrays(gl.TRIANGLES, 0, carShadowVertCount);
                    }

                    // Pass 2: Solid 3D car body mesh with crisp depth buffer & zero jitter
                    gl.disable(gl.BLEND);
                    gl.depthMask(true);
                    gl.uniform1f(this.uIsShadow, 0.0);
                    gl.uniform1f(this.uAlpha, 1.0);
                    if (this.hasVao) {
                      gl.bindVertexArray(this.bodyVao);
                    } else {
                      this.bindAttrs(gl, this.bodyVbo);
                    }
                    gl.drawArrays(gl.TRIANGLES, 0, carBodyVertCount);

                    if (this.hasVao) gl.bindVertexArray(null);
                    gl.bindBuffer(gl.ARRAY_BUFFER, null);
                  }
                };

                function attachCustomLayers() {
                  const layers = (map.getStyle() && map.getStyle().layers) ? map.getStyle().layers : [];
                  // Find the first label symbol layer AFTER all road, bridge, railway, and building geometry layers!
                  // Previously matching the first symbol hit water_name / road_one_way_arrow UNDER roads & buildings,
                  // hiding both the Google Traffic overlay and the traffic-colored navigation route.
                  let lastGeomIdx = -1;
                  for (let i = 0; i < layers.length; i++) {
                    const l = layers[i];
                    if (l.type !== 'symbol' && !(l.id && l.id.indexOf('boundary') !== -1)) {
                      lastGeomIdx = i;
                    }
                  }
                  let labelInsertBeforeId = undefined;
                  for (let i = lastGeomIdx + 1; i < layers.length; i++) {
                    if (layers[i].type === 'symbol') {
                      labelInsertBeforeId = layers[i].id;
                      break;
                    }
                  }

                  // 1. Live Google Traffic pure transparent overlay (ON TOP of roads/bridges/buildings; OpenFreeMap upright labels stay ON TOP!)
                  if (!map.getSource('google-traffic')) {
                    map.addSource('google-traffic', {
                      type: 'raster',
                      tiles: [
                        'https://mt0.google.com/vt?lyrs=m@221097413,traffic|seconds_into_week:-1&apistyle=s.e%3Al%7Cp.v%3Aoff%2Cs.e%3Ag%7Cp.v%3Aoff&x={x}&y={y}&z={z}',
                        'https://mt1.google.com/vt?lyrs=m@221097413,traffic|seconds_into_week:-1&apistyle=s.e%3Al%7Cp.v%3Aoff%2Cs.e%3Ag%7Cp.v%3Aoff&x={x}&y={y}&z={z}',
                        'https://mt2.google.com/vt?lyrs=m@221097413,traffic|seconds_into_week:-1&apistyle=s.e%3Al%7Cp.v%3Aoff%2Cs.e%3Ag%7Cp.v%3Aoff&x={x}&y={y}&z={z}',
                        'https://mt3.google.com/vt?lyrs=m@221097413,traffic|seconds_into_week:-1&apistyle=s.e%3Al%7Cp.v%3Aoff%2Cs.e%3Ag%7Cp.v%3Aoff&x={x}&y={y}&z={z}'
                      ],
                      tileSize: 256,
                      maxzoom: 20
                    });
                    map.addLayer({
                      id: 'google-traffic-layer',
                      type: 'raster',
                      source: 'google-traffic',
                      layout: { visibility: trafficVisible ? 'visible' : 'none' },
                      paint: {
                        'raster-opacity': isOverviewLock
                          ? 0.18
                          : ['interpolate', ['linear'], ['zoom'], 8, 0.22, 11, 0.34, 13.5, 0.56, 16, 0.78]
                      }
                    }, labelInsertBeforeId);
                  }

                  // 2. Real-Time Traffic-Colored Navigation Route Layer (Blue / Yellow / Orange / Red segments)
                  if (!map.getSource('vektor-route')) {
                    map.addSource('vektor-route', { type: 'geojson', data: pendingRouteGeoJson });
                    map.addLayer({
                      id: 'vektor-route-casing',
                      type: 'line',
                      source: 'vektor-route',
                      layout: { 'line-join': 'round', 'line-cap': 'round' },
                      paint: {
                        'line-color': currentDarkStyle ? '#0f172a' : '#ffffff',
                        'line-width': ['interpolate', ['linear'], ['zoom'], 8, 5.2, 13, 8.8, 17, 12.2],
                        'line-opacity': 0.92
                      }
                    }, labelInsertBeforeId);
                    map.addLayer({
                      id: 'vektor-route-line',
                      type: 'line',
                      source: 'vektor-route',
                      layout: { 'line-join': 'round', 'line-cap': 'round' },
                      paint: {
                        'line-color': ['coalesce', ['get', 'color'], '#1A73E8'],
                        'line-width': ['interpolate', ['linear'], ['zoom'], 8, 3.2, 13, 6.0, 17, 8.4]
                      }
                    }, labelInsertBeforeId);
                  }

                  // 2b. India/NCR + OSM + Custom Speed Camera Markers (below 3D Car)
                  if (!map.getSource('vektor-speedcams')) {
                    map.addSource('vektor-speedcams', { type: 'geojson', data: pendingSpeedCamsGeoJson });
                    map.addLayer({
                      id: 'vektor-speedcams-circle',
                      type: 'circle',
                      source: 'vektor-speedcams',
                      minzoom: 11,
                      paint: {
                        'circle-radius': ['interpolate', ['linear'], ['zoom'], 11, 5.5, 15, 9.5, 18, 12],
                        'circle-color': ['match', ['get', 'source'], 'CUSTOM', '#0ea5e9', 'OSM', '#f59e0b', '#dc2626'],
                        'circle-stroke-color': '#ffffff',
                        'circle-stroke-width': 2
                      }
                    });
                    map.addLayer({
                      id: 'vektor-speedcams-label',
                      type: 'symbol',
                      source: 'vektor-speedcams',
                      minzoom: 12.5,
                      layout: {
                        'text-field': ['to-string', ['get', 'limit']],
                        'text-size': 10,
                        'text-allow-overlap': true,
                        'text-ignore-placement': true
                      },
                      paint: {
                        'text-color': '#ffffff'
                      }
                    });
                  }

                  // 3. Road-Plane 3D WebGL Car Layer (Float64 MVP) — ALWAYS topmost above route, cameras & traffic lines!
                  if (!map.getLayer('vektor-car-3d')) {
                    map.addLayer(car3DLayer);
                  }
                  try { map.moveLayer('vektor-car-3d'); } catch (e) {}

                  if (destCoord && !destMarker) {
                    destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat(destCoord).addTo(map);
                  }
                }

                map.on('style.load', attachCustomLayers);
                map.on('load', () => {
                  try { map.setPadding(getChasePadding(presetPitch)); } catch (e) {}
                });

                window.setMapDarkTheme = function(isDark) {
                  const wantDark = !!isDark;
                  if (wantDark === currentDarkStyle) return;
                  currentDarkStyle = wantDark;
                  const bg = wantDark ? '#0b1120' : '#e2e8f0';
                  document.documentElement.style.background = bg;
                  document.body.style.background = bg;
                  const el = document.getElementById('map');
                  if (el) el.style.background = bg;
                  const nextUrl = wantDark
                    ? 'https://tiles.openfreemap.org/styles/dark'
                    : 'https://tiles.openfreemap.org/styles/liberty';
                  map.setStyle(nextUrl);
                };

                function scheduleRelock() {
                  if (isOverviewLock) return;
                  if (relockTimer) clearTimeout(relockTimer);
                  relockTimer = setTimeout(() => {
                    if (isOverviewLock) return;
                    userExploring = false;
                    presetAnimUntilMs = Date.now() + 750;
                    map.easeTo({
                      center: [lastLon, lastLat],
                      bearing: lastBearing,
                      zoom: presetZoom,
                      pitch: presetPitch,
                      padding: getChasePadding(presetPitch),
                      duration: 650
                    });
                  }, 3500);
                }
                ['dragstart', 'rotatestart', 'pitchstart', 'zoomstart'].forEach(ev => {
                  map.on(ev, (e) => { if (e && e.originalEvent) { userExploring = true; if (relockTimer) clearTimeout(relockTimer); } });
                });
                ['dragend', 'rotateend', 'pitchend', 'zoomend'].forEach(ev => {
                  map.on(ev, (e) => { if (e && e.originalEvent && !isOverviewLock) scheduleRelock(); });
                });
                map.on('click', (e) => {
                  try {
                    const pt = map.project([lastLon, lastLat]);
                    const dx = e.point.x - pt.x;
                    const dy = e.point.y - (pt.y - 10);
                    if (Math.hypot(dx, dy) <= 50 && window.VektorMapBridge && window.VektorMapBridge.onCarTapped) {
                      window.VektorMapBridge.onCarTapped();
                    }
                  } catch (err) {}
                });

                const NORMAL_TRAFFIC_OPACITY = ['interpolate', ['linear'], ['zoom'], 8, 0.22, 11, 0.34, 13.5, 0.56, 16, 0.78];
                function applyTrafficOpacity(overview) {
                  try {
                    if (map.getLayer('google-traffic-layer')) {
                      map.setPaintProperty('google-traffic-layer', 'raster-opacity', overview ? 0.18 : NORMAL_TRAFFIC_OPACITY);
                    }
                  } catch (e) {}
                }

                window.setTrafficVisible = function(on) {
                  trafficVisible = !!on;
                  if (map.getLayer('google-traffic-layer')) {
                    map.setLayoutProperty('google-traffic-layer', 'visibility', trafficVisible ? 'visible' : 'none');
                  }
                };
                window.setSpeedCameras = function(geojsonObj) {
                  pendingSpeedCamsGeoJson = geojsonObj || { type: 'FeatureCollection', features: [] };
                  const src = map.getSource('vektor-speedcams');
                  if (src) src.setData(pendingSpeedCamsGeoJson);
                  if (map.getLayer('vektor-car-3d')) {
                    try { map.moveLayer('vektor-car-3d'); } catch (e) {}
                  }
                  map.triggerRepaint();
                };
                window.setTrafficRoute = function(geojsonObj) {
                  pendingRouteGeoJson = geojsonObj || { type: 'FeatureCollection', features: [] };
                  const src = map.getSource('vektor-route');
                  if (src) src.setData(pendingRouteGeoJson);
                  if (map.getLayer('vektor-car-3d')) {
                    try { map.moveLayer('vektor-car-3d'); } catch (e) {}
                  }
                  map.triggerRepaint();
                };
                window.clearTrafficRoute = function() {
                  pendingRouteGeoJson = { type: 'FeatureCollection', features: [] };
                  const src = map.getSource('vektor-route');
                  if (src) src.setData(pendingRouteGeoJson);
                  destCoord = null;
                  isOverviewLock = false;
                  userExploring = false;
                  applyTrafficOpacity(false);
                  if (destMarker) { destMarker.remove(); destMarker = null; }
                  map.triggerRepaint();
                };
                window.showRouteOverview = function(minLon, minLat, maxLon, maxLat) {
                  isOverviewLock = true;
                  userExploring = true;
                  applyTrafficOpacity(true);
                  if (relockTimer) clearTimeout(relockTimer);
                  try {
                    const spanLon = Math.max(Math.abs(maxLon - minLon), 0.004);
                    const spanLat = Math.max(Math.abs(maxLat - minLat), 0.004);
                    const padLon = spanLon * 0.08;
                    const padLat = spanLat * 0.08;
                    map.fitBounds(
                      [[minLon - padLon, minLat - padLat], [maxLon + padLon, maxLat + padLat]],
                      { padding: { top: 115, bottom: 95, left: 60, right: 60 }, pitch: 0, bearing: 0, maxZoom: 16, duration: 750 }
                    );
                  } catch (e) {
                    map.easeTo({ center: [lastLon, lastLat], zoom: 12.5, pitch: 0, bearing: 0, duration: 700 });
                  }
                  map.triggerRepaint();
                };
                window.resumeChaseCamera = function(z, p, lat, lon, bearing) {
                  isOverviewLock = false;
                  userExploring = false;
                  applyTrafficOpacity(false);
                  if (relockTimer) clearTimeout(relockTimer);
                  if (typeof z === 'number' && isFinite(z)) presetZoom = z;
                  if (typeof p === 'number' && isFinite(p)) presetPitch = p;
                  if (typeof lat === 'number' && typeof lon === 'number') { lastLat = lat; lastLon = lon; }
                  if (typeof bearing === 'number' && isFinite(bearing)) lastBearing = bearing;
                  presetAnimUntilMs = Date.now() + 800;
                  map.easeTo({
                    center: [lastLon, lastLat],
                    zoom: presetZoom,
                    pitch: presetPitch,
                    bearing: lastBearing,
                    padding: getChasePadding(presetPitch),
                    duration: 650
                  });
                  map.triggerRepaint();
                };
                window.applyCamPreset = function(z, p, lat, lon, bearing) {
                  isOverviewLock = false;
                  userExploring = false;
                  applyTrafficOpacity(false);
                  if (relockTimer) clearTimeout(relockTimer);
                  if (typeof z === 'number' && isFinite(z)) presetZoom = z;
                  if (typeof p === 'number' && isFinite(p)) presetPitch = p;
                  if (typeof lat === 'number' && typeof lon === 'number') { lastLat = lat; lastLon = lon; }
                  if (typeof bearing === 'number' && isFinite(bearing)) lastBearing = bearing;
                  presetAnimUntilMs = Date.now() + 750;
                  map.easeTo({
                    center: [lastLon, lastLat],
                    zoom: presetZoom,
                    pitch: presetPitch,
                    bearing: lastBearing,
                    padding: getChasePadding(presetPitch),
                    duration: 550
                  });
                  map.triggerRepaint();
                };
                window.updateCarLocation = function(lat, lon, bearing, dynZoom) {
                  lastLat = lat; lastLon = lon;
                  if (typeof bearing === 'number' && isFinite(bearing)) lastBearing = bearing;
                  if (!userExploring && !isOverviewLock && Date.now() >= presetAnimUntilMs) {
                    const targetZ = (typeof dynZoom === 'number' && isFinite(dynZoom)) ? dynZoom : presetZoom;
                    map.easeTo({
                      center: [lon, lat],
                      bearing: lastBearing,
                      zoom: targetZ,
                      pitch: presetPitch,
                      padding: getChasePadding(presetPitch),
                      duration: 550
                    });
                  }
                  map.triggerRepaint();
                };
                window.flyToDest = function(lat, lon) {
                  destCoord = [lon, lat];
                  if (destMarker) destMarker.remove();
                  destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat(destCoord).addTo(map);
                  map.flyTo({ center: [lon, lat], zoom: 16.0, pitch: 38, duration: 850 });
                };
                window.setDestPin = function(lat, lon) {
                  destCoord = [lon, lat];
                  if (destMarker) destMarker.remove();
                  destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat(destCoord).addTo(map);
                };
              </script>
            </body>
            </html>
        """.trimIndent()
        wv.loadDataWithBaseURL("https://tiles.openfreemap.org/", html, "text/html", "UTF-8", null)
    }

    // ==================== MULTI-ROUTE & MULTI-WAYPOINT OSRM ROUTING ====================

    private fun searchAndPreview(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return

        val coordMatch = Regex("^(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)$").find(query)
        if (coordMatch != null) {
            activeStops.clear()
            previewRouteToPoint(GeoPoint(coordMatch.groupValues[1].toDouble(), coordMatch.groupValues[2].toDouble()), "Saved Location", query)
            return
        }

        previewCard.isVisible = true
        previewTitle.text = "Searching: $query..."
        previewMeta.text = "Finding closest match..."
        btnStartNav.isEnabled = false
        scheduleGlassBackdropRefresh(immediate = true)

        lifecycleScope.launch {
            val photon = fetchPlacesNearPoint(query, currentLat, currentLon, limit = 5)
            if (photon.isNotEmpty()) {
                val best = photon.first()
                AppConfig.addRecentPlace(requireContext(), RecentPlace(best.name, best.subtitle, best.lat, best.lon))
                activeStops.clear()
                previewRouteToPoint(GeoPoint(best.lat, best.lon), best.name, best.subtitle)
                return@launch
            }
            val dest = withContext(Dispatchers.IO) {
                try {
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    val req = Request.Builder()
                        .url("https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1")
                        .header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)")
                        .build()
                    val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                    respObj.use { resp ->
                        val arr = JSONArray(resp.body?.string().orEmpty())
                        if (arr.length() == 0) return@withContext null
                        val obj = arr.getJSONObject(0)
                        val pt = GeoPoint(obj.getDouble("lat"), obj.getDouble("lon"))
                        val disp = obj.optString("display_name", query)
                        Triple(pt, disp.substringBefore(","), disp.substringAfter(",", "").trim().take(60))
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (dest != null) {
                AppConfig.addRecentPlace(requireContext(), RecentPlace(dest.second, dest.third, dest.first.latitude, dest.first.longitude))
                activeStops.clear()
                previewRouteToPoint(dest.first, dest.second, dest.third)
            } else {
                previewTitle.text = "Place not found"
                previewMeta.text = "Try a nearby landmark or city"
            }
        }
    }

    private fun removeAllRoutePolylines() {
        routeTrafficJob?.cancel()
        routeCasingLine?.let { mapView.overlays.remove(it) }
        routeCasingLine = null
        routeLine?.let { mapView.overlays.remove(it) }
        routeLine = null
        trafficRouteLines.forEach { mapView.overlays.remove(it) }
        trafficRouteLines.clear()
        alternateRouteLines.forEach { mapView.overlays.remove(it) }
        alternateRouteLines.clear()
    }

    private fun buildRouteGeoJson(segments: List<Pair<List<GeoPoint>, Int>>): String {
        val features = JSONArray()
        for ((pts, colorInt) in segments) {
            if (pts.size < 2) continue
            val coords = JSONArray()
            for (pt in pts) {
                coords.put(JSONArray().apply {
                    put(pt.longitude)
                    put(pt.latitude)
                })
            }
            val hex = String.format(Locale.US, "#%06X", colorInt and 0xFFFFFF)
            features.put(JSONObject().apply {
                put("type", "Feature")
                put("properties", JSONObject().apply { put("color", hex) })
                put("geometry", JSONObject().apply {
                    put("type", "LineString")
                    put("coordinates", coords)
                })
            })
        }
        return JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }.toString()
    }

    private fun pushRouteToOpenFreeMap(segments: List<Pair<List<GeoPoint>, Int>>) {
        val json = buildRouteGeoJson(segments)
        lastTrafficRouteGeoJson = json
        if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
            webMapView?.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($json);", null)
        }
    }

    private fun drawTrafficSegmentsOnMapView(
        fullPoints: List<GeoPoint>,
        segments: List<Pair<List<GeoPoint>, Int>>
    ) {
        if (!isAdded || !::mapView.isInitialized) return
        routeCasingLine?.let { mapView.overlays.remove(it) }
        routeCasingLine = null
        routeLine?.let { mapView.overlays.remove(it) }
        routeLine = null
        trafficRouteLines.forEach { mapView.overlays.remove(it) }
        trafficRouteLines.clear()

        if (fullPoints.size >= 2) {
            routeCasingLine = Polyline(mapView).apply {
                setPoints(fullPoints)
                outlinePaint.color = 0xCC0F172A.toInt()
                outlinePaint.strokeWidth = 15f
            }
            mapView.overlays.add(routeCasingLine)
        }

        for ((pts, col) in segments) {
            if (pts.size < 2) continue
            val segLine = Polyline(mapView).apply {
                setPoints(pts)
                outlinePaint.color = col
                outlinePaint.strokeWidth = 10.5f
            }
            trafficRouteLines.add(segLine)
            mapView.overlays.add(segLine)
        }

        refreshStopMarkersOnMap()
        myLocationOverlay?.let {
            mapView.overlays.remove(it)
            mapView.overlays.add(it)
        }
        destMarker?.let {
            mapView.overlays.remove(it)
            mapView.overlays.add(it)
        }
        bringCar3DOverlayToTop()
        mapView.invalidate()
    }

    /**
     * Real-Time Google Maps Traffic Route Coloring Engine:
     * Fetches Google's lightweight 4.7 KB transparent live traffic tiles (z=15) along the route in parallel,
     * classifies each road vertex into:
     *   - Heavy Traffic: Red (#DC2626)
     *   - Medium Traffic: Orange (#F97316)
     *   - Below-Average Traffic: Yellow (#FACC15)
     *   - Free-Flow Clear: Google Blue (#1A73E8)
     * Merges consecutive same-color runs so both MapView & OpenFreeMap 3D render crisp live traffic routes!
     */
    private suspend fun sampleRouteTrafficColors(points: List<GeoPoint>): List<Pair<List<GeoPoint>, Int>> =
        withContext(Dispatchers.IO) {
            val blue = 0xFF1A73E8.toInt()
            val yellow = 0xFFFACC15.toInt()
            val orange = 0xFFF97316.toInt()
            val red = 0xFFDC2626.toInt()
            if (points.size < 2) return@withContext listOf(points to blue)

            val zoom = 15
            val nTiles = (1 shl zoom).toDouble()
            fun latLonToTilePx(lat: Double, lon: Double): IntArray {
                val xF = ((lon + 180.0) / 360.0) * nTiles
                val rad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
                val yF = (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / Math.PI) / 2.0 * nTiles
                val tx = floor(xF).toInt()
                val ty = floor(yF).toInt()
                val px = ((xF - tx) * 256.0).toInt().coerceIn(0, 255)
                val py = ((yF - ty) * 256.0).toInt().coerceIn(0, 255)
                return intArrayOf(tx, ty, px, py)
            }

            // Collect unique tiles along route (capped at 16 tiles for instant <300ms fetch)
            val coordsInfo = Array(points.size) { idx ->
                latLonToTilePx(points[idx].latitude, points[idx].longitude)
            }
            val uniqueTiles = LinkedHashSet<Pair<Int, Int>>()
            for (c in coordsInfo) {
                uniqueTiles.add(c[0] to c[1])
                if (uniqueTiles.size >= 16) break
            }

            val tileBitmaps = HashMap<Pair<Int, Int>, Bitmap>()
            try {
                coroutineScope {
                    uniqueTiles.map { (tx, ty) ->
                        async {
                            val sub = ((tx + ty) and 3)
                            val url = "https://mt$sub.google.com/vt?lyrs=m@221097413,traffic|seconds_into_week:-1&apistyle=s.e%3Al%7Cp.v%3Aoff%2Cs.e%3Ag%7Cp.v%3Aoff&x=$tx&y=$ty&z=$zoom"
                            try {
                                val req = Request.Builder()
                                    .url(url)
                                    .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                                    .build()
                                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
                                val bmp = respObj.use { resp ->
                                    if (!resp.isSuccessful) null
                                    else resp.body?.bytes()?.let { bytes ->
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    }
                                }
                                if (bmp != null) (tx to ty) to bmp else null
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }.awaitAll().filterNotNull().forEach { (key, bmp) ->
                        tileBitmaps[key] = bmp
                    }
                }

                if (tileBitmaps.isEmpty()) return@withContext listOf(points to blue)

                val sev = IntArray(points.size)
                for (i in points.indices) {
                    val c = coordsInfo[i]
                    val bmp = tileBitmaps[c[0] to c[1]] ?: continue
                    val cx = c[2]
                    val cy = c[3]
                    var worst = 0
                    // Sample 7x7 road footprint (~12m radius) to catch traffic lines despite slight road centerline offsets
                    for (dy in -3..3) {
                        val py = (cy + dy).coerceIn(0, bmp.height - 1)
                        for (dx in -3..3) {
                            val px = (cx + dx).coerceIn(0, bmp.width - 1)
                            val pix = bmp.getPixel(px, py)
                            val a = (pix ushr 24) and 0xFF
                            if (a < 85) continue
                            val r = (pix ushr 16) and 0xFF
                            val g = (pix ushr 8) and 0xFF
                            val b = pix and 0xFF
                            val s = when {
                                // Heavy jam: bright red OR Google dark maroon (112,32,32)
                                r > 92 && g < 78 && b < 78 && (r - g) >= 40 -> 3
                                // Medium traffic: orange
                                r > 175 && g in 72..156 && b < 95 && (r - g) >= 46 -> 2
                                // Below average traffic: yellow / amber
                                r > 180 && g in 145..238 && b < 115 && (r - g) < 55 -> 1
                                else -> 0
                            }
                            if (s > worst) worst = s
                            if (worst == 3) break
                        }
                        if (worst == 3) break
                    }
                    sev[i] = worst
                }

                // Smooth 1-vertex isolated spikes so color transitions look sleek and continuous
                for (i in 1 until sev.size - 1) {
                    if (sev[i - 1] == sev[i + 1] && sev[i] != sev[i - 1]) {
                        sev[i] = sev[i - 1]
                    }
                }

                fun sevToColor(sv: Int): Int = when (sv) {
                    3 -> red
                    2 -> orange
                    1 -> yellow
                    else -> blue
                }

                val out = mutableListOf<Pair<List<GeoPoint>, Int>>()
                var runColor = sevToColor(maxOf(sev[0], sev[1]))
                var runPts = mutableListOf(points[0], points[1])
                for (i in 1 until points.size - 1) {
                    val segColor = sevToColor(maxOf(sev[i], sev[i + 1]))
                    if (segColor == runColor) {
                        runPts.add(points[i + 1])
                    } else {
                        out.add(runPts to runColor)
                        runColor = segColor
                        runPts = mutableListOf(points[i], points[i + 1])
                    }
                }
                if (runPts.size >= 2) out.add(runPts to runColor)
                out
            } finally {
                tileBitmaps.values.forEach { bmp ->
                    try { if (!bmp.isRecycled) bmp.recycle() } catch (_: Exception) {}
                }
            }
        }

    private fun refreshActiveRouteTrafficOverlay(route: ActiveRouteData) {
        routeTrafficJob?.cancel()
        routeTrafficJob = lifecycleScope.launch {
            val segments = sampleRouteTrafficColors(route.points)
            if (!isAdded || pendingRoute !== route) return@launch
            drawTrafficSegmentsOnMapView(route.points, segments)
            pushRouteToOpenFreeMap(segments)
        }
    }

    private fun startRouteTrafficAutoRefresh() {
        routeTrafficRefreshJob?.cancel()
        routeTrafficRefreshJob = lifecycleScope.launch {
            while (isActive && isNavigating) {
                delay(60_000L)
                val r = pendingRoute ?: break
                refreshActiveRouteTrafficOverlay(r)
            }
        }
    }

    private fun renderPreviewRoutesOnMap(showAlternates: Boolean) {
        removeAllRoutePolylines()
        val routes = previewRoutes
        if (routes.isEmpty()) return
        val activeIdx = selectedRouteIndex.coerceIn(0, routes.lastIndex)

        if (showAlternates) {
            routes.forEachIndexed { idx, r ->
                if (idx == activeIdx) return@forEachIndexed
                val altLine = Polyline(mapView).apply {
                    setPoints(r.points)
                    outlinePaint.color = Color.parseColor("#94A3B8")
                    outlinePaint.strokeWidth = 9f
                    setOnClickListener { _, _, _ ->
                        selectPreviewRoute(idx)
                        true
                    }
                }
                alternateRouteLines.add(altLine)
                mapView.overlays.add(altLine)
            }
        }

        val active = routes[activeIdx]
        val initialSegments = listOf(active.points to 0xFF1A73E8.toInt())
        drawTrafficSegmentsOnMapView(active.points, initialSegments)
        pushRouteToOpenFreeMap(initialSegments)
        // Immediately overlay real-time Google Traffic colors (Blue / Yellow / Orange / Red) along the route!
        refreshActiveRouteTrafficOverlay(active)
    }

    private fun rebuildRouteOptionChips() {
        if (!isAdded || !::routeOptionsRow.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        routeOptionsRow.removeAllViews()

        if (previewRoutes.size <= 1) {
            routeOptionsScroll.isVisible = false
            return
        }
        val fastestMin = previewRoutes.minOf { it.totalDurMin }
        previewRoutes.forEachIndexed { idx, r ->
            val selected = (idx == selectedRouteIndex)
            val deltaMin = r.totalDurMin - fastestMin
            val tag = when {
                idx == 0 -> "Fastest"
                deltaMin > 0 -> "+${deltaMin}m"
                else -> "Alt ${idx + 1}"
            }
            val via = if (r.summaryRoad.isNotBlank()) " • ${r.summaryRoad.take(18)}" else ""
            val chip = Button(ctx).apply {
                text = "${r.totalDurMin} min (${String.format(Locale.US, "%.1f", r.totalDistKm)} km) • $tag$via"
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, if (selected) p.primary else p.surfaceContainer, 14)
                setTextColor(if (selected) p.onPrimary else p.textPrimary)
                setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false))
                setOnClickListener { selectPreviewRoute(idx) }
            }
            routeOptionsRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 6, false)
            })
        }
        routeOptionsScroll.isVisible = true
    }

    private fun selectPreviewRoute(index: Int) {
        if (previewRoutes.isEmpty()) return
        selectedRouteIndex = index.coerceIn(0, previewRoutes.lastIndex)
        val route = previewRoutes[selectedRouteIndex]
        pendingRoute = route
        previewTitle.text = route.destName
        val via = if (route.summaryRoad.isNotBlank()) " • via ${route.summaryRoad}" else ""
        val subPart = if (route.destSubtitle.isNotBlank()) " • ${route.destSubtitle}" else ""
        previewMeta.text = "${route.totalDurMin} min (${String.format(Locale.US, "%.1f", route.totalDistKm)} km)$via$subPart"
        rebuildRouteOptionChips()
        renderPreviewRoutesOnMap(showAlternates = !isNavigating)
        lastBroadcastEtaMin = route.totalDurMin
        (activity as? MainActivity)?.updateNavigationEta(route.totalDurMin, route.destName)
    }

    private fun previewRouteToPoint(destPt: GeoPoint, destName: String, destSubtitle: String, autoResumeNav: Boolean = false) {
        if (!autoResumeNav) {
            applyNav3DTiltMode(false)
            previewCard.isVisible = true
            routeOptionsScroll.isVisible = false
            previewTitle.text = destName
            previewMeta.text = "Finding fastest & alternate routes..."
            btnStartNav.isEnabled = false
        }

        lifecycleScope.launch {
            val origin = GeoPoint(currentLat, currentLon)
            val waypoints = activeStops.map { it.point }
            val routes = fetchOsrmRoutesWithSteps(origin, waypoints, destPt, destName, destSubtitle)

            if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
                webMapView?.evaluateJavascript("window.flyToDest && window.flyToDest(${destPt.latitude}, ${destPt.longitude});", null)
            }

            removeAllRoutePolylines()
            destMarker?.let { mapView.overlays.remove(it) }

            destMarker = Marker(mapView).apply {
                position = destPt
                title = destName
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            mapView.overlays.add(destMarker)
            bringCar3DOverlayToTop()

            if (routes.isNotEmpty()) {
                previewRoutes = routes
                selectedRouteIndex = 0
                pendingRoute = routes[0]

                if (autoResumeNav && isNavigating) {
                    renderPreviewRoutesOnMap(showAlternates = false)
                    activeStepIdx = 0
                    lastSpokenKey = ""
                    updateViaStopBar()
                    updateTurnByTurnProgress(GeoPoint(currentLat, currentLon))
                } else {
                    btnStartNav.isEnabled = true
                    previewCard.isVisible = true
                    selectPreviewRoute(0)
                    try {
                        val allPts = routes.flatMap { it.points } + origin + destPt
                        val bb = BoundingBox.fromGeoPointsSafe(allPts)
                        mapView.zoomToBoundingBox(bb.increaseByScale(1.25f), true)
                        if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
                            webMapView?.evaluateJavascript(
                                "window.setDestPin && window.setDestPin(${destPt.latitude}, ${destPt.longitude});" +
                                    "window.showRouteOverview && window.showRouteOverview(${bb.lonWest}, ${bb.latSouth}, ${bb.lonEast}, ${bb.latNorth});",
                                null
                            )
                        }
                    } catch (_: Exception) {
                        mapView.controller.animateTo(destPt)
                    }
                }
            } else {
                val directKm = haversineKm(origin.latitude, origin.longitude, destPt.latitude, destPt.longitude)
                val fallback = ActiveRouteData(
                    destName = destName, destSubtitle = destSubtitle, destPoint = destPt,
                    points = listOf(origin) + waypoints + listOf(destPt), totalDistKm = directKm,
                    totalDurMin = (directKm * 2.0).roundToInt().coerceAtLeast(1), steps = emptyList()
                )
                previewRoutes = listOf(fallback)
                selectedRouteIndex = 0
                pendingRoute = fallback
                routeOptionsScroll.isVisible = false
                previewTitle.text = destName
                previewMeta.text = "${String.format(Locale.US, "%.1f", directKm)} km (direct)"
                btnStartNav.isEnabled = true
                renderPreviewRoutesOnMap(showAlternates = false)
                mapView.controller.animateTo(destPt)
            }
            mapView.invalidate()
            scheduleGlassBackdropRefresh(immediate = true)
        }
    }

    private suspend fun fetchOsrmRoutesWithSteps(
        origin: GeoPoint,
        waypoints: List<GeoPoint>,
        destPt: GeoPoint,
        destName: String,
        destSubtitle: String
    ): List<ActiveRouteData> = withContext(Dispatchers.IO) {
        try {
            val coordList = (listOf(origin) + waypoints + listOf(destPt))
                .joinToString(";") { "${it.longitude},${it.latitude}" }
            val altFlag = if (waypoints.isEmpty()) "alternatives=3" else "alternatives=false"
            val osrmUrl =
                "https://router.project-osrm.org/route/v1/driving/$coordList?overview=full&geometries=geojson&steps=true&$altFlag"
            val req = Request.Builder().url(osrmUrl).header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)").build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val root = JSONObject(resp.body?.string().orEmpty())
                val routesArr = root.optJSONArray("routes") ?: return@withContext emptyList()
                val out = ArrayList<ActiveRouteData>(minOf(routesArr.length(), 3))
                for (rIdx in 0 until minOf(routesArr.length(), 3)) {
                    val rObj = routesArr.getJSONObject(rIdx)
                    val distKm = rObj.optDouble("distance", 0.0) / 1000.0
                    val durMin = (rObj.optDouble("duration", 0.0) / 60.0).roundToInt().coerceAtLeast(1)
                    val coords = rObj.getJSONObject("geometry").getJSONArray("coordinates")
                    val pts = ArrayList<GeoPoint>(coords.length())
                    for (i in 0 until coords.length()) {
                        val c = coords.getJSONArray(i)
                        pts.add(GeoPoint(c.getDouble(1), c.getDouble(0)))
                    }
                    val steps = ArrayList<NavStep>()
                    var summaryRoad = ""
                    val legs = rObj.optJSONArray("legs")
                    if (legs != null && legs.length() > 0) {
                        for (legIdx in 0 until legs.length()) {
                            val leg = legs.getJSONObject(legIdx)
                            if (legIdx == 0) summaryRoad = leg.optString("summary", "").trim()
                            val rawSteps = leg.optJSONArray("steps") ?: continue
                            for (i in 0 until rawSteps.length()) {
                                val st = rawSteps.getJSONObject(i)
                                val man = st.optJSONObject("maneuver") ?: continue
                                val loc = man.optJSONArray("location") ?: continue
                                val pt = GeoPoint(loc.getDouble(1), loc.getDouble(0))
                                val (uiText, speech) = formatManeuver(
                                    man.optString("type", "continue"),
                                    man.optString("modifier", ""),
                                    st.optString("name", "").trim()
                                )
                                steps.add(NavStep(uiText, speech, pt, st.optDouble("distance", 0.0)))
                            }
                        }
                    }
                    out.add(ActiveRouteData(destName, destSubtitle, destPt, pts, distKm, durMin, steps, summaryRoad))
                }
                out.sortedBy { it.totalDurMin }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun formatManeuver(type: String, modifier: String, road: String): Pair<String, String> {
        val onto = if (road.isNotBlank()) " onto $road" else ""
        val arrow = when {
            modifier.contains("left") -> "↰"
            modifier.contains("right") -> "↱"
            modifier.contains("uturn") -> "↺"
            type == "roundabout" || type == "rotary" -> "⟳"
            type == "arrive" -> "🏁"
            else -> "↑"
        }
        val phrase = when (type) {
            "depart" -> "Head ${modifier.ifBlank { "straight" }}$onto"
            "arrive" -> "You have arrived at your destination"
            "roundabout", "rotary" -> "Take the roundabout$onto"
            "merge" -> "Merge ${modifier.ifBlank { "ahead" }}$onto"
            "fork" -> "Keep ${modifier.ifBlank { "straight" }} at fork$onto"
            "end of road" -> "Turn ${modifier.ifBlank { "ahead" }}$onto"
            else -> when {
                modifier.contains("uturn") -> "Make a U-turn$onto"
                modifier.contains("left") || modifier.contains("right") -> "Turn $modifier$onto"
                else -> "Continue straight$onto"
            }
        }
        return "$arrow $phrase" to phrase
    }

    private fun startActiveNavigation() {
        val route = pendingRoute ?: return
        isNavigating = true
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        activeStepIdx = 0
        lastSpokenKey = ""
        previewCard.isVisible = false
        navBannerCard.isVisible = true
        btnAddStopNav.isVisible = true
        addStopPanel.isVisible = false
        updateViaStopBar()

        renderPreviewRoutesOnMap(showAlternates = false)
        myLocationOverlay?.enableFollowLocation()

        // Always launch navigation on the Close chase camera preset on BOTH maps!
        activeCamPresetIdx = 0
        userExploringMap = false
        autoRelockHandler.removeCallbacks(autoRelockRunnable)
        applyNav3DTiltMode(true)
        if (activeProvider == MapProvider.OPEN_FREE_MAP && webMapView?.isVisible == true) {
            val (ofmZoom, ofmPitch) = computeOpenFreeMapChaseParams(currentSpeedKmh)
            webMapView?.evaluateJavascript(
                "window.resumeChaseCamera && window.resumeChaseCamera($ofmZoom, $ofmPitch, $currentLat, $currentLon, $currentBearing);",
                null
            )
        } else {
            val (initZoom, _) = computeDynamicChaseParams(currentSpeedKmh)
            userTiltDeg = if (AppConfig.isNav3DTiltEnabled(requireContext())) cameraPresets[0].tiltDeg else 0f
            applyTiltAngle(userTiltDeg, animate = true)
            mapView.controller.setZoom(initZoom)
            mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
            if (currentSpeedKmh >= 4) {
                animateMapOrientationTo(-currentBearing, durationMs = 380L)
            }
        }

        lastBroadcastEtaMin = route.totalDurMin
        (activity as? MainActivity)?.updateNavigationEta(route.totalDurMin, route.destName)
        startRouteTrafficAutoRefresh()
        updateTurnByTurnProgress(GeoPoint(currentLat, currentLon))
        speakNav("Starting navigation to ${route.destName}. ${route.totalDurMin} minutes.")
    }

    private fun toggleRouteOverview() {
        val route = pendingRoute ?: return
        if (!isNavigating) return
        if (!isOverviewMode) {
            isOverviewMode = true
            btnRouteOverview.text = "Resume"
            addStopPanel.isVisible = false
            applyNav3DTiltMode(false)
            myLocationOverlay?.disableFollowLocation()
            mapView.setMapCenterOffset(0, 0)
            mapView.mapOrientation = 0f
            try {
                val pts = route.points + GeoPoint(currentLat, currentLon) + route.destPoint
                val bb = BoundingBox.fromGeoPointsSafe(pts)
                mapView.zoomToBoundingBox(bb.increaseByScale(1.24f), true)
                if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
                    val pushRouteJs = if (lastTrafficRouteGeoJson.isNotBlank()) {
                        "window.setTrafficRoute && window.setTrafficRoute($lastTrafficRouteGeoJson);"
                    } else ""
                    webMapView?.evaluateJavascript(
                        pushRouteJs +
                            "window.showRouteOverview && window.showRouteOverview(${bb.lonWest}, ${bb.latSouth}, ${bb.lonEast}, ${bb.latNorth});",
                        null
                    )
                }
            } catch (_: Exception) {
                mapView.controller.setZoom(13.0)
                mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
            }
            mapView.invalidate()
        } else {
            isOverviewMode = false
            userExploringMap = false
            autoRelockHandler.removeCallbacks(autoRelockRunnable)
            btnRouteOverview.text = "Overview"
            if (activeProvider == MapProvider.OPEN_FREE_MAP && webMapView?.isVisible == true) {
                val (ofmZoom, ofmPitch) = computeOpenFreeMapChaseParams(currentSpeedKmh)
                webMapView?.evaluateJavascript(
                    "window.resumeChaseCamera && window.resumeChaseCamera($ofmZoom, $ofmPitch, $currentLat, $currentLon, $currentBearing);",
                    null
                )
            } else {
                myLocationOverlay?.enableFollowLocation()
                applyNav3DTiltMode(true)
                val (initZoom, _) = computeDynamicChaseParams(currentSpeedKmh)
                mapView.controller.setZoom(initZoom)
                mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
                if (currentSpeedKmh >= 4) mapView.mapOrientation = -currentBearing
                mapView.invalidate()
            }
        }
    }

    private fun stopNavigation() {
        isNavigating = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        navBannerCard.isVisible = false
        btnAddStopNav.isVisible = false
        addStopPanel.isVisible = false
        viaStopBar.isVisible = false
        activeStops.clear()
        removeStopMarkers()
        applyNav3DTiltMode(false)
        mapView.setMapCenterOffset(0, 0)
        mapView.mapOrientation = 0f
        tts?.stop()
        releaseTtsAudioFocus()
        clearRouteAndPreview()
    }

    private fun clearRouteAndPreview() {
        pendingRoute = null
        previewRoutes = emptyList()
        selectedRouteIndex = 0
        previewCard.isVisible = false
        routeOptionsScroll.isVisible = false
        navBannerCard.isVisible = false
        btnAddStopNav.isVisible = false
        addStopPanel.isVisible = false
        viaStopBar.isVisible = false
        activeStops.clear()
        removeStopMarkers()
        isNavigating = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        applyNav3DTiltMode(false)
        mapView.setMapCenterOffset(0, 0)
        mapView.mapOrientation = 0f
        routeTrafficRefreshJob?.cancel()
        lastTrafficRouteGeoJson = ""
        lastBroadcastEtaMin = 0
        (activity as? MainActivity)?.updateNavigationEta(0, "")
        if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
            webMapView?.evaluateJavascript("window.clearTrafficRoute && window.clearTrafficRoute();", null)
        }
        removeAllRoutePolylines()
        destMarker?.let { mapView.overlays.remove(it) }
        destMarker = null
        mapView.invalidate()
    }

    private fun updateTurnByTurnProgress(curPt: GeoPoint) {
        val route = pendingRoute ?: return

        if (activeStops.isNotEmpty()) {
            val nextStop = activeStops.first()
            val dStopM = haversineKm(curPt.latitude, curPt.longitude, nextStop.point.latitude, nextStop.point.longitude) * 1000.0
            if (dStopM < 60.0) {
                activeStops.removeAt(0)
                refreshStopMarkersOnMap()
                updateViaStopBar()
                speakNav("Arrived at ${nextStop.name}. Continuing to ${route.destName}.")
            }
        }

        val distToDestM = haversineKm(curPt.latitude, curPt.longitude, route.destPoint.latitude, route.destPoint.longitude) * 1000.0
        if (activeStops.isEmpty() && distToDestM < 45.0) {
            navBannerText.text = "🏁 Arrived at ${route.destName}"
            navSubText.text = "Destination reached"
            routeTrafficRefreshJob?.cancel()
            lastBroadcastEtaMin = 0
            (activity as? MainActivity)?.updateNavigationEta(0, "")
            speakNav("You have arrived at ${route.destName}")
            isNavigating = false
            btnAddStopNav.isVisible = false
            addStopPanel.isVisible = false
            viaStopBar.isVisible = false
            applyNav3DTiltMode(false)
            mapView.setMapCenterOffset(0, 0)
            mapView.mapOrientation = 0f
            return
        }

        val now = System.currentTimeMillis()
        if (route.points.size >= 2 && now - lastRerouteMs > 12_000L) {
            val minOffRouteM = route.points.minOf { pt ->
                haversineKm(curPt.latitude, curPt.longitude, pt.latitude, pt.longitude) * 1000.0
            }
            if (minOffRouteM > 65.0) {
                lastRerouteMs = now
                navBannerText.text = "↻ Rerouting..."
                speakNav("Rerouting")
                previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
                return
            }
        }

        if (route.steps.isNotEmpty()) {
            while (activeStepIdx < route.steps.lastIndex) {
                val dStepM = haversineKm(
                    curPt.latitude, curPt.longitude,
                    route.steps[activeStepIdx].point.latitude, route.steps[activeStepIdx].point.longitude
                ) * 1000.0
                if (dStepM < 35.0) activeStepIdx++ else break
            }
            val nextStep = route.steps[activeStepIdx]
            val distM = (haversineKm(curPt.latitude, curPt.longitude, nextStep.point.latitude, nextStep.point.longitude) * 1000.0).roundToInt()
            val distLabel = if (distM >= 1000) String.format(Locale.US, "%.1f km", distM / 1000.0) else "$distM m"
            navBannerText.text = "$distLabel • ${nextStep.instruction}"

            val remKm = distToDestM / 1000.0
            val estMin = ((remKm / (currentSpeedKmh.coerceAtLeast(25).toDouble())) * 60.0).roundToInt().coerceAtLeast(1)
            navSubText.text = "${route.destName} • ${String.format(Locale.US, "%.1f", remKm)} km • $estMin min left"
            if (abs(estMin - lastBroadcastEtaMin) >= 1) {
                lastBroadcastEtaMin = estMin
                (activity as? MainActivity)?.updateNavigationEta(estMin, route.destName)
            }

            val bucket = when {
                distM <= 40 -> "now"
                distM in 110..180 -> "150m"
                distM in 420..560 -> "500m"
                else -> ""
            }
            val key = "$activeStepIdx:$bucket"
            if (bucket.isNotBlank() && key != lastSpokenKey) {
                lastSpokenKey = key
                speakNav(if (bucket == "now") nextStep.spokenText else "In $bucket, ${nextStep.spokenText}")
            }
        } else {
            navBannerText.text = "↑ Head towards ${route.destName}"
            navSubText.text = String.format(Locale.US, "%.1f km remaining", distToDestM / 1000.0)
        }
    }

    private fun speakNav(text: String) {
        if (!isAdded || !ttsReady || !AppConfig.isVoiceNavEnabled(requireContext())) return
        try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            ttsFocusRequest = req
            audioManager?.requestAudioFocus(req)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav_${System.currentTimeMillis()}")
        } catch (_: Exception) {
        }
    }

    private fun releaseTtsAudioFocus() {
        ttsFocusRequest?.let { req ->
            try { audioManager?.abandonAudioFocusRequest(req) } catch (_: Exception) {}
        }
        ttsFocusRequest = null
    }

    // ==================== STRICT HARDWARE + iPHONE NMEA GPS ENGINE ====================

    private fun updateGpsBadgeUi() {
        if (!isAdded || !::gpsBadge.isInitialized) return
        val lm = locationManager ?: (requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
        val locEnabled = try { lm?.isLocationEnabled ?: true } catch (_: Exception) { true }
        val now = System.currentTimeMillis()
        val hasFreshNmea = (now - lastHotspotGpsMs) < 10_000L
        val hasFreshHwGps = (now - lastHardwareGpsMs) < 12_000L
        val hasFreshNet = (now - lastNonHwGpsMs) < 30_000L
        when {
            hasFreshNmea -> {
                gpsBadge.text = "iPhone NMEA"
                gpsBadge.setTextColor(0xFF22C55E.toInt())
            }
            !locEnabled -> {
                gpsBadge.text = "Location OFF • Tap"
                gpsBadge.setTextColor(0xFFEF4444.toInt())
            }
            hasFreshHwGps -> {
                val accStr = if (lastGpsAccuracyM < 200f) "${lastGpsAccuracyM.roundToInt()}m" else ""
                val satStr = if (gnssSatUsed > 0) "${gnssSatUsed} sat" else accStr
                gpsBadge.text = if (satStr.isNotBlank()) "GPS • $satStr" else "GPS Lock"
                gpsBadge.setTextColor(0xFF22C55E.toInt())
            }
            hasFreshNet -> {
                val accStr = if (lastGpsAccuracyM < 1000f) "±${lastGpsAccuracyM.roundToInt()}m" else "Locked"
                gpsBadge.text = "$currentLocSource • $accStr"
                gpsBadge.setTextColor(0xFF22C55E.toInt())
            }
            else -> {
                gpsBadge.text = if (gnssSatTotal > 0) "GPS Locking ($gnssSatTotal)..." else currentLocSource
                gpsBadge.setTextColor(0xFFF59E0B.toInt())
            }
        }
    }

    private fun applyCapturedLocation(
        lat: Double,
        lon: Double,
        speedKmh: Int?,
        bearingDeg: Float?,
        accuracyM: Float,
        source: String,
        priority: Int
    ) {
        if (!isAdded) return
        val now = System.currentTimeMillis()
        // Priority 5 = iPhone NMEA GPS hotspot bridge (strictly overrides headunit hardware GPS while fresh < 10s)
        // Priority 4 = Hardware GNSS
        // Priority 2-3 = High-accuracy Fused; Priority 1 = Wi-Fi BSSID
        if (priority < 5 && (now - lastHotspotGpsMs < 10_000L)) return
        if (priority < 4 && (now - lastHardwareGpsMs < 15_000L)) return

        if (source == "NMEA GPS") lastHotspotGpsMs = now
        if (source == "GPS") lastHardwareGpsMs = now else if (source != "NMEA GPS") lastNonHwGpsMs = now
        lastGpsAccuracyM = accuracyM

        // Clamp stationary GPS jitter (< 3 km/h -> 0)
        val cleanSpeedKmh = speedKmh?.let { if (it < 3) 0 else it }

        val prevLat = currentLat
        val prevLon = currentLon
        val prevBearing = currentBearing
        currentLat = lat
        currentLon = lon
        currentLocSource = source
        if (cleanSpeedKmh != null) currentSpeedKmh = cleanSpeedKmh
        AppConfig.saveLastLocation(requireContext(), lat, lon, source)

        val effectiveBearing = when {
            bearingDeg != null && bearingDeg > 0f && (cleanSpeedKmh == null || cleanSpeedKmh >= 3) -> bearingDeg
            haversineKm(prevLat, prevLon, lat, lon) > 0.006 -> computeBearing(prevLat, prevLon, lat, lon)
            else -> currentBearing
        }
        val bearingDelta = ((effectiveBearing - prevBearing + 540f) % 360f) - 180f
        currentBearing = effectiveBearing

        val loc = Location(source).apply {
            latitude = lat
            longitude = lon
            time = now
            bearing = effectiveBearing
            accuracy = accuracyM
            if (cleanSpeedKmh != null) speed = cleanSpeedKmh / 3.6f
        }
        unifiedLocationProvider.pushLocation(loc)

        if (cleanSpeedKmh != null) {
            speedText.text = cleanSpeedKmh.toString()
            updateSpeedometerAndSign(cleanSpeedKmh)
        }
        updateGpsBadgeUi()

        // Feed real GPS speed & turn delta directly to Same-Plane 3D Road Car Overlay
        if (::car3DRoadRenderer.isInitialized && is3DChaseActive) {
            car3DRoadRenderer.updateTelemetry(currentSpeedKmh, if (currentSpeedKmh >= 4) bearingDelta else 0f)
            if (::mapView.isInitialized && mapView.isVisible) mapView.invalidate()
        }

        refreshRoadSpeedLimitIfNeeded(lat, lon)
        updateTripMeterFromFix(lat, lon, cleanSpeedKmh ?: currentSpeedKmh, now)
        evaluateSpeedCameras(lat, lon, effectiveBearing, currentSpeedKmh)
        refreshOsmSpeedCamerasAsync(lat, lon)

        val pt = GeoPoint(lat, lon)
        if (activeProvider == MapProvider.OPEN_FREE_MAP && webMapView?.isVisible == true) {
            val brg = if (isNavigating || currentSpeedKmh >= 4) effectiveBearing else 0f
            val (ofmZoom, _) = computeOpenFreeMapChaseParams(currentSpeedKmh)
            webMapView?.evaluateJavascript(
                "window.updateCarLocation && window.updateCarLocation($lat, $lon, $brg, $ofmZoom);",
                null
            )
            if (isNavigating) {
                updateTurnByTurnProgress(pt)
            }
        } else if (mapView.isVisible) {
            if (isNavigating) {
                if (!isOverviewMode && !userExploringMap) {
                    mapView.controller.animateTo(pt)
                    if (currentSpeedKmh >= 4) {
                        mapView.mapOrientation = -effectiveBearing
                    }
                    val (targetZoom, _) = computeDynamicChaseParams(currentSpeedKmh)
                    val curZ = mapView.zoomLevelDouble
                    val diff = targetZoom - curZ
                    if (abs(diff) > 0.08) {
                        mapView.controller.setZoom((curZ + diff * 0.28).coerceIn(14.5, 20.0))
                    }
                    updateDynamicChaseAnchor(currentSpeedKmh)
                }
                updateTurnByTurnProgress(pt)
            } else if (!userExploringMap) {
                val followOn = myLocationOverlay?.isFollowLocationEnabled == true
                if (!hasCenteredOnLiveFix || (followOn && priority >= 4)) {
                    hasCenteredOnLiveFix = true
                    mapView.controller.animateTo(pt)
                }
                // Speed-dynamic zoom & heading behind car (zoomed IN close at low speed, smoothly pulls back at high speed!)
                if (followOn && is3DChaseActive) {
                    if (currentSpeedKmh >= 4) {
                        mapView.mapOrientation = -effectiveBearing
                    }
                    val (targetZoom, _) = computeDynamicChaseParams(currentSpeedKmh)
                    val curZ = mapView.zoomLevelDouble
                    val diff = targetZoom - curZ
                    if (abs(diff) > 0.08) {
                        mapView.controller.setZoom((curZ + diff * 0.26).coerceIn(14.5, 20.0))
                    }
                    updateDynamicChaseAnchor(currentSpeedKmh)
                }
            }
            scheduleGlassBackdropRefresh()
        }
    }

    private fun recenterOnActiveLocation(showSourceToast: Boolean) {
        userExploringMap = false
        autoRelockHandler.removeCallbacks(autoRelockRunnable)
        if (isNavigating && isOverviewMode) {
            isOverviewMode = false
            btnRouteOverview.text = "Overview"
        }
        applyCameraPreset(activeCamPresetIdx, animate = true, showToast = false)
        if (showSourceToast && isAdded) {
            val lm = locationManager ?: (requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
            if (lm != null && !lm.isLocationEnabled && (System.currentTimeMillis() - lastHotspotGpsMs) >= 10_000L) {
                openSystemLocationSettings()
            } else {
                Toast.makeText(requireContext(), "GPS: ${gpsBadge.text}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun detectHotspotGatewayIps(): List<String> {
        val hosts = LinkedHashSet<String>()
        try {
            val cm = requireContext().applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.getLinkProperties(cm.activeNetwork)?.routes?.forEach { route ->
                val gwAddr = route.gateway?.hostAddress
                if (!gwAddr.isNullOrBlank() && !gwAddr.contains(":") && gwAddr != "0.0.0.0") hosts.add(gwAddr)
            }
        } catch (_: Exception) {
        }
        try {
            val wm = requireContext().applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val gw = wm?.dhcpInfo?.gateway ?: 0
            if (gw != 0) {
                val ip = "${gw and 0xff}.${gw shr 8 and 0xff}.${gw shr 16 and 0xff}.${gw shr 24 and 0xff}"
                if (ip != "0.0.0.0") hosts.add(ip)
            }
        } catch (_: Exception) {
        }
        hosts.add("172.20.10.1")
        hosts.add("192.168.43.1")
        return hosts.toList()
    }

    /**
     * iPhone / Phone NMEA GPS Bridge (real satellite $GPRMC/$GPGGA stream over hotspot).
     * Runs at priority = 5 so iPhone GPS strictly overrides headunit GPS whenever active!
     */
    fun restartAutoLocationEngine() {
        hotspotTcpJob?.cancel()
        hotspotUdpJob?.cancel()
        if (!isAdded || !AppConfig.isHotspotGpsEnabled(requireContext())) return

        val primaryPort = AppConfig.getHotspotGpsPort(requireContext())
        val scanPorts = listOf(primaryPort, 11123, 50000, 20175, 10110, 4352).distinct()

        hotspotTcpJob = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                val hosts = detectHotspotGatewayIps()
                var connectedOnce = false
                for (host in hosts) {
                    if (!isActive) break
                    for (port in scanPorts) {
                        if (!isActive) break
                        try {
                            Socket().use { sock ->
                                sock.connect(InetSocketAddress(host, port), 1400)
                                sock.soTimeout = 10_000
                                connectedOnce = true
                                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                                while (isActive) {
                                    val line = reader.readLine() ?: break
                                    parseAnyNmea(line)?.let { (pt, kmh, brg) ->
                                        withContext(Dispatchers.Main) {
                                            applyCapturedLocation(pt.latitude, pt.longitude, kmh, brg, 4f, "NMEA GPS", priority = 5)
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
                delay(if (connectedOnce) 2000L else 7000L)
            }
        }

        hotspotUdpJob = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    DatagramSocket(null).use { ds ->
                        ds.reuseAddress = true
                        ds.soTimeout = 6000
                        ds.bind(InetSocketAddress(primaryPort))
                        val buf = ByteArray(1024)
                        val pkt = DatagramPacket(buf, buf.size)
                        while (isActive) {
                            try {
                                ds.receive(pkt)
                                String(pkt.data, 0, pkt.length).lines().forEach { line ->
                                    parseAnyNmea(line.trim())?.let { (pt, kmh, brg) ->
                                        withContext(Dispatchers.Main) {
                                            applyCapturedLocation(pt.latitude, pt.longitude, kmh, brg, 4f, "NMEA GPS", priority = 5)
                                        }
                                    }
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                    delay(8000L)
                }
            }
        }
    }

    private fun parseAnyNmea(sentence: String): Triple<GeoPoint, Int?, Float?>? {
        return when {
            sentence.startsWith("\$GPRMC") || sentence.startsWith("\$GNRMC") -> parseNmeaRmc(sentence)
            sentence.startsWith("\$GPGGA") || sentence.startsWith("\$GNGGA") -> parseNmeaGga(sentence)
            else -> null
        }
    }

    private fun parseNmeaRmc(sentence: String): Triple<GeoPoint, Int?, Float?>? {
        val parts = sentence.split(",")
        if (parts.size < 9 || parts[2] != "A") return null
        val lat = nmeaToDecimal(parts[3], parts[4]) ?: return null
        val lon = nmeaToDecimal(parts[5], parts[6]) ?: return null
        val knots = parts[7].toDoubleOrNull() ?: 0.0
        val course = parts[8].toFloatOrNull()
        val kmh = (knots * 1.852).roundToInt().coerceAtLeast(0)
        return Triple(GeoPoint(lat, lon), if (kmh < 3) 0 else kmh, course)
    }

    private fun parseNmeaGga(sentence: String): Triple<GeoPoint, Int?, Float?>? {
        val parts = sentence.split(",")
        if (parts.size < 7 || parts[6].toIntOrNull().let { it == null || it <= 0 }) return null
        val lat = nmeaToDecimal(parts[2], parts[3]) ?: return null
        val lon = nmeaToDecimal(parts[4], parts[5]) ?: return null
        return Triple(GeoPoint(lat, lon), null, null)
    }

    private fun nmeaToDecimal(rawStr: String, dir: String): Double? {
        val raw = rawStr.toDoubleOrNull() ?: return null
        val deg = (raw / 100).toInt()
        val min = raw - (deg * 100)
        var dec = deg + (min / 60.0)
        if (dir == "S" || dir == "W") dec = -dec
        return dec
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return r * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    }

    private fun computeBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(rLat2)
        val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    // ==================== SPEED CAMERAS (GHAZIABAD/NCR + OSM + CUSTOM) ====================

    private fun pushSpeedCamerasToMaps() {
        if (!isAdded) return
        val ctx = requireContext()
        if (::mapView.isInitialized && mapView.isVisible) {
            mapView.invalidate()
        }
        if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
            val json = if (AppConfig.isSpeedCamAlertsEnabled(ctx)) {
                SpeedCameraManager.toGeoJsonString(ctx, currentLat, currentLon)
            } else {
                "{\"type\":\"FeatureCollection\",\"features\":[]}"
            }
            webMapView?.evaluateJavascript("window.setSpeedCameras && window.setSpeedCameras($json);", null)
        }
    }

    private fun refreshOsmSpeedCamerasAsync(lat: Double, lon: Double) {
        if (!isAdded || !AppConfig.isSpeedCamAlertsEnabled(requireContext())) return
        if (speedCamOsmJob?.isActive == true) return
        speedCamOsmJob = lifecycleScope.launch {
            val ctx = context ?: return@launch
            val updated = SpeedCameraManager.refreshOsmCamerasIfNeeded(ctx, lat, lon)
            if (updated && isAdded) {
                pushSpeedCamerasToMaps()
            }
        }
    }

    private fun speakSpeedCamWarning(text: String) {
        if (!isAdded || !ttsReady || !AppConfig.isSpeedCamVoiceEnabled(requireContext())) return
        try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            ttsFocusRequest = req
            audioManager?.requestAudioFocus(req)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cam_${System.currentTimeMillis()}")
        } catch (_: Exception) {
        }
    }

    private fun evaluateSpeedCameras(lat: Double, lon: Double, bearingDeg: Float, speedKmh: Int) {
        if (!isAdded || !::speedCamBanner.isInitialized) return
        val ctx = requireContext()
        if (!AppConfig.isSpeedCamAlertsEnabled(ctx)) {
            speedCamBanner.isVisible = false
            return
        }
        val alert = SpeedCameraManager.findApproachingCamera(ctx, lat, lon, bearingDeg, speedKmh)
        if (alert == null) {
            speedCamBanner.isVisible = false
            return
        }
        val distM = alert.distanceMeters.roundToInt().coerceAtLeast(10)
        val cam = alert.camera
        val badgeBg = if (alert.isOverspeeding) 0xF0DC2626.toInt() else 0xEA92400E.toInt()
        val borderCol = if (alert.isOverspeeding) 0xFFFCA5A5.toInt() else 0xFFFDE68A.toInt()
        speedCamBanner.background = AppConfig.roundedBg(ctx, badgeBg, 16, borderCol)
        val warnPrefix = if (alert.isOverspeeding) "SLOW DOWN • " else "SPEED CAM • "
        speedCamBanner.text = "$warnPrefix${cam.name} • ${distM}m • Limit ${cam.speedLimitKmh}"
        speedCamBanner.isVisible = true

        val now = System.currentTimeMillis()
        if (cam.id != lastSpeedCamSpokenId || (now - lastSpeedCamSpokenMs) > 90_000L) {
            lastSpeedCamSpokenId = cam.id
            lastSpeedCamSpokenMs = now
            val roundedDist = ((distM + 25) / 50 * 50).coerceAtLeast(50)
            val msg = if (alert.isOverspeeding) {
                "Speed camera ahead in $roundedDist meters. Slow down to ${cam.speedLimitKmh}."
            } else {
                "Speed camera ahead in $roundedDist meters, limit ${cam.speedLimitKmh}."
            }
            speakSpeedCamWarning(msg)
        }
    }

    private fun showPinSpeedCameraDialog() {
        if (!isAdded) return
        val ctx = requireContext()
        val customCount = SpeedCameraManager.getCustomCameras(ctx).size
        val osmCount = SpeedCameraManager.getOsmCameras(ctx).size
        val totalCount = SpeedCameraManager.BUILT_IN_NCR_CAMERAS.size + customCount + osmCount
        val limits = arrayOf(
            "Pin 30 km/h Camera Here",
            "Pin 40 km/h Camera Here",
            "Pin 50 km/h Camera Here",
            "Pin 60 km/h Camera Here",
            "Pin 70 km/h Camera Here",
            "Pin 80 km/h Camera Here",
            "Pin 100 km/h Camera Here",
            "Remove Nearest Custom Camera (600m)"
        )
        val limitValues = intArrayOf(30, 40, 50, 60, 70, 80, 100)
        AlertDialog.Builder(ctx)
            .setTitle("Speed Cameras ($totalCount active)")
            .setItems(limits) { _, which ->
                if (which < limitValues.size) {
                    val lim = limitValues[which]
                    SpeedCameraManager.addCustomCamera(ctx, currentLat, currentLon, lim, "Custom ${lim} km/h Cam")
                    pushSpeedCamerasToMaps()
                    Toast.makeText(ctx, "Pinned ${lim} km/h speed camera here!", Toast.LENGTH_SHORT).show()
                } else {
                    val removed = SpeedCameraManager.removeNearestCustomCamera(ctx, currentLat, currentLon, 600f)
                    if (removed != null) {
                        pushSpeedCamerasToMaps()
                        Toast.makeText(ctx, "Removed custom camera: ${removed.name}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "No custom camera within 600m", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ==================== 1-TAP NEARBY CNG PUMP FINDER ====================

    private fun openNearbyCngFinder() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = AppConfig.dp(ctx, 14, false)
            setPadding(pad, pad, pad, pad)
        }
        val statusTv = TextView(ctx).apply {
            text = "Finding nearest CNG pumps around your GPS..."
            textSize = AppConfig.sp(ctx, 13f)
            setTextColor(p.textSecondary)
        }
        container.addView(statusTv)

        val listBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(ctx).apply { addView(listBox) }
        container.addView(scroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 260, false)).apply {
            topMargin = AppConfig.dp(ctx, 8, false)
        })

        val dlg = AlertDialog.Builder(ctx)
            .setTitle("Nearby CNG Stations")
            .setView(container)
            .setNegativeButton("Close", null)
            .create()
        dlg.show()

        cngSearchJob?.cancel()
        cngSearchJob = lifecycleScope.launch {
            val stations = fetchNearbyCngStations(currentLat, currentLon)
            if (!isAdded || !dlg.isShowing) return@launch
            listBox.removeAllViews()
            if (stations.isEmpty()) {
                statusTv.text = "No CNG stations found within 12 km. Try manual search."
                return@launch
            }
            statusTv.text = "Tap any station for instant turn-by-turn route:"
            stations.forEach { st ->
                val distStr = if (st.distKm < 1.0) {
                    "${(st.distKm * 1000).roundToInt()} m"
                } else {
                    String.format(Locale.US, "%.1f km", st.distKm)
                }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                    setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 9, false))
                    setOnClickListener {
                        dlg.dismiss()
                        activeStops.clear()
                        AppConfig.addRecentPlace(ctx, RecentPlace(st.name, st.subtitle, st.lat, st.lon))
                        previewRouteToPoint(GeoPoint(st.lat, st.lon), st.name, st.subtitle)
                    }
                }
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(ctx).apply {
                    text = st.name
                    textSize = AppConfig.sp(ctx, 13.5f)
                    typeface = tfBold
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (st.subtitle.isNotBlank()) {
                    col.addView(TextView(ctx).apply {
                        text = st.subtitle
                        textSize = AppConfig.sp(ctx, 11.5f)
                        setTextColor(p.textSecondary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                val distBadge = TextView(ctx).apply {
                    text = distStr
                    textSize = AppConfig.sp(ctx, 12f)
                    typeface = tfBold
                    setTextColor(Color.WHITE)
                    background = AppConfig.roundedBg(ctx, 0xFF16A34A.toInt(), 10)
                    setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false))
                }
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
                row.addView(distBadge, LinearLayout.LayoutParams(-2, -2))
                listBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
            }
        }
    }

    private suspend fun fetchNearbyCngStations(lat: Double, lon: Double): List<PlaceSuggestion> = withContext(Dispatchers.IO) {
        val out = mutableListOf<PlaceSuggestion>()
        try {
            val q = String.format(
                Locale.US,
                "[out:json][timeout:8];(" +
                    "node[\"amenity\"=\"fuel\"][\"fuel:cng\"=\"yes\"](around:12000,%.5f,%.5f);" +
                    "node[\"amenity\"=\"fuel\"][\"name\"~\"CNG|IGL|Adani|GAIL|Indraprastha\",i](around:12000,%.5f,%.5f);" +
                    "way[\"amenity\"=\"fuel\"][\"fuel:cng\"=\"yes\"](around:12000,%.5f,%.5f);" +
                    "way[\"amenity\"=\"fuel\"][\"name\"~\"CNG|IGL|Adani|GAIL|Indraprastha\",i](around:12000,%.5f,%.5f);" +
                    ");out center 25;",
                lat, lon, lat, lon, lat, lon, lat, lon
            )
            val body = FormBody.Builder().add("data", q).build()
            val req = Request.Builder()
                .url("https://overpass-api.de/api/interpreter")
                .header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)")
                .post(body)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (resp.isSuccessful) {
                    val els = JSONObject(resp.body?.string().orEmpty()).optJSONArray("elements")
                    if (els != null) {
                        for (i in 0 until els.length()) {
                            val o = els.optJSONObject(i) ?: continue
                            val center = o.optJSONObject("center")
                            val slat = center?.optDouble("lat", Double.NaN) ?: o.optDouble("lat", Double.NaN)
                            val slon = center?.optDouble("lon", Double.NaN) ?: o.optDouble("lon", Double.NaN)
                            if (slat.isNaN() || slon.isNaN()) continue
                            val tags = o.optJSONObject("tags")
                            val brand = tags?.optString("brand").orEmpty().ifBlank { tags?.optString("operator").orEmpty() }
                            val rawName = tags?.optString("name").orEmpty().ifBlank {
                                if (brand.isNotBlank()) "$brand CNG Station" else "CNG Fuel Station"
                            }
                            val addr = listOf(
                                tags?.optString("addr:street").orEmpty(),
                                tags?.optString("addr:suburb").orEmpty(),
                                tags?.optString("addr:city").orEmpty()
                            ).filter { it.isNotBlank() }.joinToString(", ").ifBlank {
                                if (brand.isNotBlank() && !rawName.contains(brand, ignoreCase = true)) "$brand • CNG" else "CNG Pump"
                            }
                            out.add(PlaceSuggestion(rawName, addr, slat, slon, haversineKm(lat, lon, slat, slon)))
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        if (out.isEmpty()) {
            out.addAll(fetchPlacesNearPoint("CNG Station", lat, lon, limit = 8))
        }
        out.distinctBy { "${(it.lat * 2000).roundToInt()}_${(it.lon * 2000).roundToInt()}" }
            .sortedBy { it.distKm }
            .take(10)
    }

    // ==================== MINI RESETTABLE TRIP METER ====================

    private fun updateTripMeterFromFix(lat: Double, lon: Double, speedKmh: Int, nowMs: Long) {
        if (!isAdded) return
        if (speedKmh > tripMaxSpeedKmh && speedKmh <= 240) {
            tripMaxSpeedKmh = speedKmh
        }
        if (!lastTripFixLat.isNaN() && !lastTripFixLon.isNaN() && lastTripFixMs > 0L) {
            val dtMs = nowMs - lastTripFixMs
            if (dtMs in 200L..15_000L && speedKmh >= 3) {
                val stepM = haversineKm(lastTripFixLat, lastTripFixLon, lat, lon) * 1000.0
                if (stepM in 2.0..450.0) {
                    tripDistanceMeters += stepM
                    tripActiveMs += dtMs
                    if (nowMs - lastTripPersistMs >= 15_000L) {
                        lastTripPersistMs = nowMs
                        AppConfig.saveTripStats(requireContext(), tripDistanceMeters.toFloat(), tripActiveMs, tripMaxSpeedKmh)
                    }
                    updateTripMeterPillUi()
                }
            }
        }
        lastTripFixLat = lat
        lastTripFixLon = lon
        lastTripFixMs = nowMs
    }

    private fun formatTripDuration(ms: Long): String {
        val totalMin = (ms / 60_000L).toInt().coerceAtLeast(0)
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun updateTripMeterPillUi() {
        if (!isAdded || !::tripMeterPill.isInitialized) return
        val enabled = AppConfig.isTripMeterEnabled(requireContext())
        tripMeterPill.isVisible = enabled
        if (!enabled) return
        val km = tripDistanceMeters / 1000.0
        val hrs = tripActiveMs / 3_600_000.0
        val avgKmh = if (hrs > 0.002 && km > 0.05) (km / hrs).roundToInt().coerceIn(0, 220) else 0
        tripMeterPill.text = String.format(Locale.US, "Trip %.1f km • Avg %d • %s", km, avgKmh, formatTripDuration(tripActiveMs))
    }

    private fun showTripMeterDialog() {
        if (!isAdded) return
        val ctx = requireContext()
        val km = tripDistanceMeters / 1000.0
        val hrs = tripActiveMs / 3_600_000.0
        val avgKmh = if (hrs > 0.002 && km > 0.05) (km / hrs).roundToInt().coerceIn(0, 220) else 0
        val msg = buildString {
            appendLine(String.format(Locale.US, "Distance: %.2f km", km))
            appendLine("Drive Time: ${formatTripDuration(tripActiveMs)}")
            appendLine("Average Speed: $avgKmh km/h")
            append("Max Speed: $tripMaxSpeedKmh km/h")
        }
        AlertDialog.Builder(ctx)
            .setTitle("Trip Meter")
            .setMessage(msg)
            .setPositiveButton("Reset Trip") { _, _ ->
                tripDistanceMeters = 0.0
                tripActiveMs = 0L
                tripMaxSpeedKmh = 0
                AppConfig.resetTripStats(ctx)
                updateTripMeterPillUi()
                Toast.makeText(ctx, "Trip meter reset to 0.0 km", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ==================== APPEARANCE & OFFLINE DOWNLOAD ====================

    fun applyAppearance() {
        if (!isAdded || !::mapView.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        mapView.zoomController.setVisibility(
            if (AppConfig.isMapZoomButtonsEnabled(ctx))
                CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT
            else
                CustomZoomButtonsController.Visibility.NEVER
        )
        applyMapTileTheme()
        if (::car3DRoadRenderer.isInitialized) car3DRoadRenderer.refreshAppearance(ctx)
        if (!is3DChaseActive) applyFlatMapCarBitmap()
        mapView.invalidate()

        val padH = AppConfig.dp(ctx, 10)
        val padV = AppConfig.dp(ctx, 5)

        searchBar.background = AppConfig.frostedOverlayBg(ctx, searchBar, glassBackdrop, p, 22)
        searchBar.setPadding(padH, padV, padH, padV)

        speedCard.setPadding(AppConfig.dp(ctx, 12), padV, AppConfig.dp(ctx, 12), padV)

        speedLimitSign.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(AppConfig.dp(ctx, 4, false), 0xFFDC2626.toInt())
        }
        speedLimitSign.textSize = AppConfig.sp(ctx, 13.5f)
        speedLimitSign.typeface = tfBold
        updateSpeedometerAndSign(currentSpeedKmh)

        // Compact, centered, fully UI-Scaled green turn-by-turn pill banner (Top or Bottom via Settings)
        applyNavBannerPosition()
        navBannerCard.background = AppConfig.roundedBg(ctx, 0xEC15803D.toInt(), 16, 0x44FFFFFF)
        val navPadH = AppConfig.dp(ctx, 11)
        val navPadV = AppConfig.dp(ctx, 6)
        navBannerCard.setPadding(navPadH, navPadV, AppConfig.dp(ctx, 8), navPadV)
        val navMaxTextW = AppConfig.dp(ctx, 210)
        navBannerText.setTextColor(Color.WHITE)
        navBannerText.textSize = AppConfig.sp(ctx, 13f)
        navBannerText.typeface = tfBold
        navBannerText.maxWidth = navMaxTextW
        navSubText.setTextColor(0xFFDCFCE7.toInt())
        navSubText.textSize = AppConfig.sp(ctx, 10.5f)
        navSubText.maxWidth = navMaxTextW
        val navBtnPadH = AppConfig.dp(ctx, 9)
        val navBtnPadV = AppConfig.dp(ctx, 5)
        btnRouteOverview.background = AppConfig.roundedBg(ctx, 0xCC0F172A.toInt(), 12, 0x33FFFFFF)
        btnRouteOverview.setPadding(navBtnPadH, navBtnPadV, navBtnPadH, navBtnPadV)
        btnRouteOverview.textSize = AppConfig.sp(ctx, 11f)
        btnRouteOverview.typeface = tfBold
        btnStopNav.background = AppConfig.roundedBg(ctx, 0xE6DC2626.toInt(), 12)
        btnStopNav.setPadding(navBtnPadH, navBtnPadV, navBtnPadH, navBtnPadV)
        btnStopNav.textSize = AppConfig.sp(ctx, 11f)
        btnStopNav.typeface = tfBold

        viaStopBar.background = AppConfig.roundedBg(ctx, 0xEB92400E.toInt(), 14)
        viaStopBar.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 6, false))
        viaStopText.textSize = AppConfig.sp(ctx, 12f)
        viaStopText.typeface = tfBold
        btnRemoveStop.background = AppConfig.roundedBg(ctx, 0xFF78350F.toInt(), 10)
        btnRemoveStop.textSize = AppConfig.sp(ctx, 11f)
        btnRemoveStop.setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false))

        addStopPanel.background = AppConfig.frostedOverlayBg(ctx, addStopPanel, glassBackdrop, p, 18)
        addStopPanel.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false))
        addStopInput.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14)
        addStopInput.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 7, false))
        addStopInput.setTextColor(p.textPrimary)
        addStopInput.setHintTextColor(p.textSecondary)
        addStopInput.textSize = AppConfig.sp(ctx, 13f)

        btnAddStopNav.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(p.primary)
            setStroke(AppConfig.dp(ctx, 2, false), Color.WHITE)
        }
        btnAddStopNav.setColorFilter(p.onPrimary)

        previewCard.background = AppConfig.frostedOverlayBg(ctx, previewCard, glassBackdrop, p, 20)
        previewCard.setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 12, false))
        previewTitle.setTextColor(p.textPrimary)
        previewTitle.textSize = AppConfig.sp(ctx, 15.5f)
        previewTitle.typeface = tfBold
        previewMeta.setTextColor(p.textSecondary)
        previewMeta.textSize = AppConfig.sp(ctx, 12.5f)
        btnStartNav.background = AppConfig.roundedBg(ctx, 0xFF16A34A.toInt(), 14)
        btnStartNav.typeface = tfBold
        btnClosePreview.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14)
        btnClosePreview.setTextColor(p.textPrimary)

        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textSecondary)
        searchInput.textSize = AppConfig.sp(ctx, 14f)
        searchInput.typeface = tf

        speedText.textSize = AppConfig.sp(ctx, 24f)
        speedText.typeface = tfBold
        unitText.textSize = AppConfig.sp(ctx, 10.5f)
        unitText.typeface = tf

        val chipSz = AppConfig.dp(ctx, 34)
        for (i in 0 until quickRow.childCount) {
            (quickRow.getChildAt(i) as? ImageButton)?.apply {
                background = AppConfig.frostedOverlayBg(ctx, this, glassBackdrop, p, 17)
                setColorFilter(p.textPrimary)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = chipSz
                    height = chipSz
                }
            }
        }
        val pillPadH = AppConfig.dp(ctx, 10)
        btnTrafficToggle.background = AppConfig.frostedOverlayBg(ctx, btnTrafficToggle, glassBackdrop, p, 17)
        btnTrafficToggle.setTextColor(p.textPrimary)
        btnTrafficToggle.textSize = AppConfig.sp(ctx, 11f)
        btnTrafficToggle.typeface = tfBold
        btnTrafficToggle.setPadding(pillPadH, 0, pillPadH, 0)
        (btnTrafficToggle.layoutParams as? LinearLayout.LayoutParams)?.height = chipSz

        btnSatToggle.textSize = AppConfig.sp(ctx, 11f)
        btnSatToggle.typeface = tfBold
        btnSatToggle.setPadding(pillPadH, 0, pillPadH, 0)
        (btnSatToggle.layoutParams as? LinearLayout.LayoutParams)?.height = chipSz
        updateSatChipStyle()

        if (::btnPinCam.isInitialized) {
            btnPinCam.background = AppConfig.frostedOverlayBg(ctx, btnPinCam, glassBackdrop, p, 17)
            btnPinCam.setTextColor(p.textPrimary)
            btnPinCam.textSize = AppConfig.sp(ctx, 11f)
            btnPinCam.typeface = tfBold
            btnPinCam.setPadding(pillPadH, 0, pillPadH, 0)
            (btnPinCam.layoutParams as? LinearLayout.LayoutParams)?.height = chipSz
        }
        if (::speedCamBanner.isInitialized) {
            speedCamBanner.textSize = AppConfig.sp(ctx, 12f)
            speedCamBanner.typeface = tfBold
            speedCamBanner.setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6))
            if (!AppConfig.isSpeedCamAlertsEnabled(ctx)) speedCamBanner.isVisible = false
        }
        if (::tripMeterPill.isInitialized) {
            tripMeterPill.background = AppConfig.frostedOverlayBg(ctx, tripMeterPill, glassBackdrop, p, 14)
            tripMeterPill.setTextColor(p.textPrimary)
            tripMeterPill.textSize = AppConfig.sp(ctx, 10.5f)
            tripMeterPill.typeface = tfBold
            tripMeterPill.setPadding(AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 4))
            updateTripMeterPillUi()
        }
        pushSpeedCamerasToMaps()

        gpsBadge.background = AppConfig.frostedOverlayBg(ctx, gpsBadge, glassBackdrop, p, 14)
        gpsBadge.textSize = AppConfig.sp(ctx, 10.5f)
        gpsBadge.typeface = tfBold
        gpsBadge.setPadding(AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 4))
        updateGpsBadgeUi()

        val sBtnSz = AppConfig.dp(ctx, 32)
        for (i in 1 until searchBar.childCount) {
            (searchBar.getChildAt(i) as? ImageButton)?.apply {
                background = AppConfig.roundedBg(ctx, p.primary, 16)
                setColorFilter(p.onPrimary)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = sBtnSz
                    height = sBtnSz
                }
            }
        }

        mapViewportContainer.post { scheduleGlassBackdropRefresh(immediate = true) }
    }

    fun refreshMap() {
        if (::mapView.isInitialized && mapView.isVisible) {
            mapView.onResume()
            mapView.invalidate()
            scheduleGlassBackdropRefresh(immediate = true)
        }
    }

    fun triggerOfflineAreaDownload() {
        if (!isAdded || !::mapView.isInitialized) return
        val ctx = requireContext()
        val cm = CacheManager(mapView)
        Toast.makeText(ctx, "Caching visible map area for offline use...", Toast.LENGTH_SHORT).show()
        cm.downloadAreaAsync(ctx, mapView.boundingBox, 12, 16)
    }

    fun onLocationPermissionGranted() {
        if (!isAdded) return
        startHardwareGpsUpdates()
    }

    @SuppressLint("MissingPermission")
    private fun startHardwareGpsUpdates() {
        try {
            val ctx = requireContext()
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            val providers = lm.allProviders
            hasDeviceHwGps = providers.contains(LocationManager.GPS_PROVIDER)
            Log.i("VektorGPS", "Init providers=$providers hasHwGps=$hasDeviceHwGps enabled=${lm.isLocationEnabled}")

            if (!lm.isLocationEnabled) {
                currentLocSource = "Location OFF • Tap"
                updateGpsBadgeUi()
                return
            }

            try { lm.removeUpdates(this) } catch (_: Exception) {}
            val netCap = if (hasDeviceHwGps) 180f else 800f

            // 1. Seed immediately from best available last-known location
            val lastHwGps = if (hasDeviceHwGps) try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: Exception) { null } else null
            val lastFused = if (Build.VERSION.SDK_INT >= 31 && providers.contains(LocationManager.FUSED_PROVIDER)) {
                try { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) } catch (_: Exception) { null }
            } else null
            val lastNet = if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
                try { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { null }
            } else null

            val seedLoc = when {
                lastHwGps != null && lastHwGps.accuracy <= 150f -> Triple(lastHwGps, "GPS", 4)
                lastFused != null && lastFused.accuracy <= netCap -> Triple(lastFused, "Fused", 2)
                lastNet != null && lastNet.accuracy <= netCap -> Triple(lastNet, "Wi-Fi", 1)
                else -> null
            }
            seedLoc?.let { (loc, label, prio) ->
                applyCapturedLocation(
                    loc.latitude, loc.longitude, null,
                    if (loc.hasBearing()) loc.bearing else null,
                    loc.accuracy, label, priority = prio
                )
            }

            // 2. Hardware GNSS Satellite Callback & 2Hz GPS updates (when GNSS hardware exists)
            if (hasDeviceHwGps) {
                if (gnssCallback == null) {
                    val cb = object : GnssStatus.Callback() {
                        override fun onSatelliteStatusChanged(status: GnssStatus) {
                            var used = 0
                            val total = status.satelliteCount
                            for (i in 0 until total) {
                                if (status.usedInFix(i)) used++
                            }
                            gnssSatUsed = used
                            gnssSatTotal = total
                            if (isAdded) {
                                activity?.runOnUiThread { updateGpsBadgeUi() }
                            }
                        }
                    }
                    gnssCallback = cb
                    try {
                        lm.registerGnssStatusCallback(cb, Handler(Looper.getMainLooper()))
                    } catch (_: Exception) {
                    }
                }
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
                }
            }

            // 3. Android 12+ HIGH_ACCURACY FUSED_PROVIDER (0m minDistance so stationary tablets lock immediately)
            if (Build.VERSION.SDK_INT >= 31 && providers.contains(LocationManager.FUSED_PROVIDER)) {
                try {
                    val req = LocationRequest.Builder(1000L)
                        .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMinUpdateIntervalMillis(800L)
                        .setMinUpdateDistanceMeters(0f)
                        .build()
                    lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, req, ctx.mainExecutor, this)
                } catch (_: Exception) {
                    try {
                        lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
                    } catch (_: Exception) {
                    }
                }
            }

            // 4. Local Wi-Fi BSSID NETWORK_PROVIDER (0m minDistance for instant stationary fix)
            if (providers.contains(LocationManager.NETWORK_PROVIDER) && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                try {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1500L, 0f, this, Looper.getMainLooper())
                } catch (_: Exception) {
                }
            }

            locationListenersActive = true
            updateGpsBadgeUi()
        } catch (e: Exception) {
            Log.w("VektorGPS", "Location init failed: ${e.message}")
        }
    }

    override fun onLocationChanged(location: Location) {
        val prov = location.provider ?: return
        val acc = if (location.hasAccuracy()) location.accuracy else 999f
        val netCap = if (hasDeviceHwGps) 150f else 800f
        Log.i("VektorGPS", "Fix prov=$prov acc=${acc.roundToInt()}m lat=${location.latitude} lon=${location.longitude}")

        when {
            prov == LocationManager.GPS_PROVIDER -> {
                if (acc > 150f) return
                val rawKmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt().coerceAtLeast(0) else 0
                val kmh = if (rawKmh < 3) 0 else rawKmh
                applyCapturedLocation(
                    location.latitude, location.longitude, kmh,
                    if (location.hasBearing()) location.bearing else null,
                    acc, "GPS", priority = 4
                )
            }
            Build.VERSION.SDK_INT >= 31 && prov == LocationManager.FUSED_PROVIDER -> {
                if (acc > netCap) return
                val kmh = if (location.hasSpeed()) {
                    val r = (location.speed * 3.6f).roundToInt().coerceAtLeast(0)
                    if (r < 3) 0 else r
                } else null
                val prio = if (acc <= 80f) 3 else 2
                applyCapturedLocation(
                    location.latitude, location.longitude, kmh,
                    if (location.hasBearing()) location.bearing else null,
                    acc, "Fused", priority = prio
                )
            }
            prov == LocationManager.NETWORK_PROVIDER -> {
                if (acc > netCap) return
                applyCapturedLocation(
                    location.latitude, location.longitude, null,
                    if (location.hasBearing()) location.bearing else null,
                    acc, "Wi-Fi", priority = 1
                )
            }
        }
    }

    @Deprecated("Required for Android 9 (API 28) LocationListener compatibility")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {}

    override fun onProviderDisabled(provider: String) {}

    override fun onResume() {
        super.onResume()
        if (mapView.isVisible) mapView.onResume()
        if (::car3DRoadRenderer.isInitialized && is3DChaseActive) {
            car3DRoadRenderer.setActive(true)
            mapView.invalidate()
        }
        val lm = locationManager ?: (requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
        if (lm != null && lm.isLocationEnabled && !locationListenersActive) {
            startHardwareGpsUpdates()
        } else {
            updateGpsBadgeUi()
        }
        scheduleGlassBackdropRefresh(immediate = true)
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
        if (::car3DRoadRenderer.isInitialized) {
            car3DRoadRenderer.setActive(false)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        glassHandler.removeCallbacksAndMessages(null)
        autoRelockHandler.removeCallbacksAndMessages(null)
        orientationAnim?.cancel()
        hotspotTcpJob?.cancel()
        hotspotUdpJob?.cancel()
        placeSuggestJob?.cancel()
        addStopSearchJob?.cancel()
        roadLimitJob?.cancel()
        speedCamOsmJob?.cancel()
        cngSearchJob?.cancel()
        context?.let { AppConfig.saveTripStats(it, tripDistanceMeters.toFloat(), tripActiveMs, tripMaxSpeedKmh) }
        gnssCallback?.let { cb ->
            try { locationManager?.unregisterGnssStatusCallback(cb) } catch (_: Exception) {}
        }
        locationManager?.removeUpdates(this)
        tts?.stop()
        tts?.shutdown()
        releaseTtsAudioFocus()
        webMapView?.destroy()
        glassScratchBmp?.recycle()
        glassScratchBmp = null
        glassBackdrop.blurredBitmap = null
    }
}
