package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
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
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.widget.ProgressBar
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
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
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
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private data class MapPt(val latitude: Double, val longitude: Double)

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
    val point: MapPt
)

private data class NavStep(
    val instruction: String,
    val spokenText: String,
    val point: MapPt,
    val distanceMeters: Double
)

private data class ActiveRouteData(
    val destName: String,
    val destSubtitle: String,
    val destPoint: MapPt,
    val points: List<MapPt>,
    val totalDistKm: Double,
    val totalDurMin: Int,
    val steps: List<NavStep>,
    val summaryRoad: String = "",
    val tollCount: Int = 0,
    val estTollInr: Int = 0
)

class OsmMapFragment : Fragment(), LocationListener {

    private lateinit var mapRoot: FrameLayout
    private var webMapView: WebView? = null
    private var liteNavView: LiteNavCanvasView? = null
    private var cachedI20GlbBase64: String? = null
    private var usingZeroWebGlEngine: Boolean = false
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
    private lateinit var mapRightRail: LinearLayout
    private lateinit var btnRecenterRef: ImageButton
    private lateinit var gpsBadge: TextView
    private lateinit var gpsStatusDot: View
    private lateinit var btnTrafficToggle: ImageButton
    private lateinit var btnViewMode: ImageButton
    private lateinit var btnPinCam: ImageButton
    private lateinit var btnCarAvatarToggle: ImageButton
    private lateinit var btnThemeToggle: ImageButton
    private lateinit var btnVoiceMode: ImageButton
    private lateinit var btnMapFullscreen: ImageButton
    private lateinit var btnRailMore: Button
    private lateinit var mapRightRailOuterRef: View
    private lateinit var inlineOriginPanel: LinearLayout
    private lateinit var inlineOriginInput: EditText
    private lateinit var inlineOriginResults: LinearLayout
    private var railExpandedInSimpleMode: Boolean = false
    private val railAutoCollapseRunnable = Runnable {
        if (isAdded && railExpandedInSimpleMode) {
            railExpandedInSimpleMode = false
            applyRightRailSimpleVisibility()
        }
    }
    private fun resetRailAutoCollapseTimer() {
        autoRelockHandler.removeCallbacks(railAutoCollapseRunnable)
        if (railExpandedInSimpleMode) {
            autoRelockHandler.postDelayed(railAutoCollapseRunnable, 5_000L)
        }
    }
    private fun railButtonSizePx(ctx: Context): Int {
        val dm = resources.displayMetrics
        val heightDp = dm.heightPixels / dm.density.coerceAtLeast(1f)
        return AppConfig.dp(ctx, if (heightDp < 460f) 32 else 38)
    }
    private fun railGapPx(ctx: Context): Int {
        val dm = resources.displayMetrics
        val heightDp = dm.heightPixels / dm.density.coerceAtLeast(1f)
        return AppConfig.dp(ctx, if (heightDp < 460f) 4 else 6, false)
    }
    private var isPickingOfflineArea: Boolean = false
    private var navTripStartMeters: Double = 0.0
    private var navTripStartMs: Long = 0L
    private var navTripMaxKmh: Int = 0
    private var tripSummaryOverlay: FrameLayout? = null
    private lateinit var overviewAltRoutesBar: LinearLayout
    private var overviewAltRefreshJob: Job? = null
    private lateinit var mapTimePill: android.widget.TextClock
    private lateinit var searchMicBtnRef: View
    private lateinit var searchGoBtnRef: ImageButton
    private lateinit var navCollapsedSearchBtn: ImageButton
    private var navSearchExpanded: Boolean = false
    private var leftDockIsHidden: Boolean = false
    private var lastPanelWidthPx: Int = -1
    private lateinit var speedCamBanner: TextView
    private lateinit var avgSpeedZonePill: TextView
    private lateinit var trafficDelayPill: TextView
    private var lastTrafficSegments: List<Pair<List<MapPt>, Int>> = emptyList()
    private lateinit var telemetryBar: LinearLayout
    private lateinit var telemetrySep1: TextView
    private lateinit var telemetrySep2: TextView
    private lateinit var tripMeterPill: TextView
    private lateinit var cngRangePill: TextView
    private lateinit var obdPill: TextView
    private lateinit var hwTelemetryPill: TextView
    private lateinit var telemetrySep3: TextView
    private lateinit var telemetrySep4: TextView
    private var liveHardBraking: Boolean = false
    private var lastVoltageLabel: String = ""
    private var lastCpuTempC: Int = 0
    private var lastThermalHot: Boolean = false
    private lateinit var topOverlayRef: LinearLayout
    private lateinit var bottomStackRef: LinearLayout

    // In-Navigation Floating Add-Stop Magnifying Glass Button + Route Pit-Stop Search Panel
    private lateinit var btnAddStopNav: ImageButton
    private lateinit var addStopPanel: LinearLayout
    private lateinit var addStopInput: EditText
    private lateinit var addStopResultsBox: LinearLayout
    private lateinit var addStopCatRow: LinearLayout

    // Location Preview Card (Name + Distance + ETA + Multi-Route Chips + Start Navigation / Close)
    private lateinit var previewCard: LinearLayout
    private lateinit var previewTitle: TextView
    private lateinit var btnOriginPill: TextView
    private lateinit var btnSwapOriginDest: TextView
    private var customOriginPt: MapPt? = null
    private var customOriginName: String? = null
    private var ipGeoFetchedOnce: Boolean = false
    private lateinit var pinPickerOverlay: FrameLayout
    private var isPickingOriginPin: Boolean = false
    private lateinit var previewMeta: TextView
    private lateinit var previewLoadingRow: LinearLayout
    private lateinit var previewLoadingPb: ProgressBar
    private lateinit var previewLoadingLbl: TextView
    private lateinit var btnStartNav: Button
    private lateinit var btnClosePreview: Button
    private lateinit var routeOptionsScroll: HorizontalScrollView
    private lateinit var routeOptionsRow: LinearLayout

    private var locationManager: LocationManager? = null
    private var gnssCallback: GnssStatus.Callback? = null
    private var routeTrafficJob: Job? = null
    private var routeTrafficRefreshJob: Job? = null
    private var lastTrafficRouteGeoJson: String = ""
    private var lastBroadcastEtaMin: Int = -1
    private var previewRoutes: List<ActiveRouteData> = emptyList()
    private var selectedRouteIndex = 0
    private val activeStops = mutableListOf<WaypointStop>()

    private var hotspotTcpJob: Job? = null
    private var hotspotUdpJob: Job? = null
    private var placeSuggestJob: Job? = null
    private var addStopSearchJob: Job? = null
    private var roadLimitJob: Job? = null
    private var speedCamOsmJob: Job? = null
    private var hazardOsmJob: Job? = null
    private var cngSearchJob: Job? = null
    private var suppressSearchWatch = false
    private var lastGpsDotColor: Int = 0
    private var lastGpsBadgeText: String = ""
    private var lastGpsBadgeVisible: Boolean = true
    private var lastGpsBadgeColor: Int = 0
    private var lastSavedLocMs: Long = 0L
    private var lastSavedLocLat: Double = Double.NaN
    private var lastSavedLocLon: Double = Double.NaN
    private var lastJsCarPushMs: Long = 0L
    private var lastJsCarLat: Double = Double.NaN
    private var lastJsCarLon: Double = Double.NaN
    private var lastJsCarBearing: Float = -999f
    private var lastJsCarZoom: Double = -1.0
    private val mapResizeDebouncedRunnable = Runnable {
        if (isAdded) {
            webMapView?.evaluateJavascript("window.triggerResize && window.triggerResize();", null)
            if ((::previewCard.isInitialized && previewCard.isVisible) ||
                (isOverviewMode && liteNavView?.isOverviewFreePanned() != true)
            ) {
                fitLiteRouteOverviewSafe()
            }
        }
    }

    // Turn-by-Turn Navigation + TTS + Auto-Reroute + Camera Presets
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var audioManager: AudioManager? = null
    private var ttsFocusRequest: AudioFocusRequest? = null
    private var pendingRoute: ActiveRouteData? = null
    private var isNavigating = false
    private var isOverviewMode = false

    private data class CamPreset(
        val label: String,
        val zoom2D: Double,
        val zoom3D: Double,
        val pitch3D: Float
    )

    private val cameraPresets = listOf(
        CamPreset("Close", 19.6, 20.5, 56f),
        CamPreset("Medium", 18.5, 19.4, 50f),
        CamPreset("Far", 17.0, 17.9, 35f),
        CamPreset("Zoom Out", 15.6, 16.0, 0f)
    )
    private var activeCamPresetIdx = 0
    private var userExploringMap = false
    private val autoRelockHandler = Handler(Looper.getMainLooper())
    private val clearExploreRunnable = Runnable { userExploringMap = false }
    @Volatile private var lastNonHwGpsMs: Long = 0L
    @Volatile private var hasDeviceHwGps: Boolean = true
    @Volatile private var locationListenersActive: Boolean = false
    private var activeStepIdx = 0
    private var lastSpokenKey = ""
    private var lastRerouteMs = 0L
    private var consecutiveOffRouteFixes = 0
    private var routeBuiltOriginLat: Double = Double.NaN
    private var routeBuiltOriginLon: Double = Double.NaN
    private var lastPreviewAutoRefreshMs: Long = 0L
    private var routePreviewJob: Job? = null

    // Live Road Speed Limit (OSM Overpass maxspeed + MoRTH India road-class fallback)
    @Volatile private var detectedRoadLimitKmh: Int = 60
    @Volatile private var lastRoadLimitLat: Double = 0.0
    @Volatile private var lastRoadLimitLon: Double = 0.0
    @Volatile private var lastRoadLimitFetchMs: Long = 0L
    @Volatile private var lastOverspeedVoiceMs: Long = 0L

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

    // Smart CNG Range Tracker state
    private var cngTankDrivenMeters: Double = 0.0
    private var lastCngPersistMs: Long = 0L

    // Average Speed Zone (Section Control) state
    private var activeAvgZone: AvgSpeedZone? = null
    private var manualAvgZoneLimitKmh: Int = 0
    private var avgZoneDistMeters: Double = 0.0
    private var avgZoneElapsedMs: Long = 0L
    private var lastAvgZoneWarnMs: Long = 0L
    private var lastNavExitAlertStepIdx: Int = -1

    // Speed-Sensitive Volume (Auto GALA) state
    private var galaBaseVol: Int = -1
    private var galaAppliedOffset: Int = 0
    private var galaLastAppliedVol: Int = -1
    private var galaLastAdjustMs: Long = 0L

    // OBD-II Live Engine Health state
    @Volatile private var latestObdData: ObdLiveData = ObdLiveData()
    private var lastObdAlertMs: Long = 0L

    // Hardware GNSS + iPhone NMEA GPS State (strictly zero IP geolocation!)
    @Volatile private var currentLat: Double = 28.6096
    @Volatile private var currentLon: Double = 77.4290
    @Volatile private var currentBearing: Float = 0f
    @Volatile private var currentSpeedKmh: Int = 0
    private var speedAnchorLat: Double = Double.NaN
    private var speedAnchorLon: Double = Double.NaN
    private var speedAnchorMs: Long = 0L
    @Volatile private var bearingAnchorLat: Double = Double.NaN
    @Volatile private var bearingAnchorLon: Double = Double.NaN
    @Volatile private var currentLocSource: String = "GPS Locking..."
    @Volatile private var lastHotspotGpsMs: Long = 0L
    @Volatile private var lastHardwareGpsMs: Long = 0L
    @Volatile private var lastGpsAccuracyM: Float = 999f
    @Volatile private var gnssSatUsed: Int = 0
    @Volatile private var gnssSatTotal: Int = 0

    fun updateHeadunitTelemetry(
        volts: Float?,
        voltLabel: String,
        tempC: Int,
        hotWarn: Boolean,
        gForce: Float,
        hardBraking: Boolean
    ) {
        if (!isAdded) return
        liveHardBraking = hardBraking
        if (voltLabel.isNotBlank()) lastVoltageLabel = voltLabel
        if (tempC > 0) {
            lastCpuTempC = tempC
            lastThermalHot = hotWarn
        }
        if (::hwTelemetryPill.isInitialized) {
            val parts = mutableListOf<String>()
            if (lastVoltageLabel.isNotBlank()) parts.add(lastVoltageLabel)
            if (lastThermalHot && lastCpuTempC >= 78) parts.add("${lastCpuTempC}°C!")
            if (parts.isNotEmpty()) {
                val ctx = requireContext()
                val p = AppConfig.getPalette(ctx)
                hwTelemetryPill.text = parts.joinToString(" • ")
                hwTelemetryPill.textSize = AppConfig.sp(ctx, 11f)
                hwTelemetryPill.typeface = AppConfig.getTypeface(ctx, extraBold = true)
                val warnCol = when {
                    (volts != null && volts < 11.8f) || lastThermalHot -> 0xFFEF4444.toInt()
                    volts != null && volts >= 13.1f -> 0xFF22C55E.toInt()
                    else -> p.textPrimary
                }
                hwTelemetryPill.setTextColor(warnCol)
                hwTelemetryPill.isVisible = true
                if (::telemetrySep3.isInitialized) telemetrySep3.setTextColor(p.textSecondary)
                updateTelemetryBarVisibility()
            }
        }
        syncCarDynamicStateToMap()
    }

    fun getCurrentSpeedKmh(): Int = currentSpeedKmh
    fun getCurrentSpeedLimitKmh(): Int = 60
    fun getCurrentTripKm(): Double = tripDistanceMeters / 1000.0

    fun syncCarDynamicStateToMap() {
        if (!isAdded) return
        val beam = AppConfig.getEffectiveHeadlightBeam(requireContext())
        val spd = currentSpeedKmh
        val brk = liveHardBraking
        webMapView?.evaluateJavascript(
            "window.setCarHeadlights && window.setCarHeadlights($beam, $spd, $brk);",
            null
        )

    }

    fun syncExhaustSmokeSetting(enabled: Boolean) {
        webMapView?.evaluateJavascript("window.setExhaustSmokeEnabled && window.setExhaustSmokeEnabled($enabled);", null)
    }

    fun reloadCarAvatar() {
        if (!isAdded) return
        pushCarMeshToMap()
    }

    private fun buildCarMeshJsPayload(): Triple<Boolean, String, Boolean> {
        val ctx = context ?: return Triple(true, "203,213,225", true)
        val style = AppConfig.getCarAvatarStyle(ctx)
        val paint = AppConfig.getCarPaintColor(ctx)
        val r = (paint.hex shr 16) and 0xFF
        val g = (paint.hex shr 8) and 0xFF
        val b = paint.hex and 0xFF
        val rgb = "$r,$g,$b"
        return Triple(style == CarAvatarStyle.HYUNDAI_I20, rgb, paint.isStock)
    }

    private fun pushCarMeshToMap() {
        val wv = webMapView ?: return
        val (useGlb, rgb, isStock) = buildCarMeshJsPayload()
        wv.evaluateJavascript("window.setCarMesh && window.setCarMesh($useGlb, [$rgb], $isStock);", null)
    }

    @SuppressLint("ClickableViewAccessibility", "SetJavaScriptEnabled")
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
        currentBearing = AppConfig.getLastBearing(ctx)
        activeCamPresetIdx = AppConfig.getLastCamPresetIdx(ctx).coerceIn(0, cameraPresets.lastIndex)
        currentLocSource = "GPS Locking..."
        tripDistanceMeters = AppConfig.getTripDistanceMeters(ctx).toDouble()
        tripActiveMs = AppConfig.getTripActiveMs(ctx)
        tripMaxSpeedKmh = AppConfig.getTripMaxSpeedKmh(ctx)
        cngTankDrivenMeters = AppConfig.getCngTankDrivenMeters(ctx).toDouble()

        mapRoot = FrameLayout(ctx)
        mapRoot.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newW = right - left
            val oldW = oldRight - oldLeft
            if (newW > 0 && newW != oldW) {
                mapRoot.post {
                    updateMapCompactModeForWidth(newW)
                    syncRightRailOverlayVisibility()
                    if ((::previewCard.isInitialized && previewCard.isVisible) ||
                        (isOverviewMode && liteNavView?.isOverviewFreePanned() != true)
                    ) {
                        fitLiteRouteOverviewSafe()
                    }
                }
            }
        }

        liteNavView = LiteNavCanvasView(ctx).apply {
            visibility = View.VISIBLE
            setPerspective3D(!AppConfig.isMapPerformanceMode(ctx))
            setTrafficVisible(AppConfig.isTrafficLayerEnabled(ctx))
            onUserExploreChanged = { exploring -> userExploringMap = exploring }
            updateCarState(currentLat, currentLon, currentBearing, currentSpeedKmh.toFloat())
        }
        mapRoot.addView(liteNavView, FrameLayout.LayoutParams(-1, -1))


        pinPickerOverlay = FrameLayout(ctx).apply {
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 12, false).toFloat()
            val pinCross = TextView(ctx).apply {
                text = "📍"
                textSize = 30f
                gravity = Gravity.CENTER
            }
            addView(pinCross, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { bottomMargin = AppConfig.dp(ctx, 16, false) })

            val bar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pNow = AppConfig.getPalette(ctx)
                background = AppConfig.floatingSurfaceBg(ctx, pNow, 16)
                setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 8, false))
                val lbl = TextView(ctx).apply {
                    text = "Move map to place Start Pin"
                    textSize = AppConfig.sp(ctx, 12.5f)
                    typeface = AppConfig.getTypeface(ctx, extraBold = true)
                    setTextColor(pNow.textPrimary)
                }
                val btnOk = Button(ctx).apply {
                    text = "Confirm Pin"
                    isAllCaps = false
                    typeface = AppConfig.getTypeface(ctx, extraBold = true)
                    background = AppConfig.roundedBg(ctx, pNow.primary, 10)
                    setTextColor(pNow.onPrimary)
                    setOnClickListener { confirmOriginPinFromMap() }
                }
                val btnCancel = Button(ctx).apply {
                    text = "Cancel"
                    isAllCaps = false
                    background = AppConfig.roundedBg(ctx, pNow.surfaceContainer, 10, pNow.outline)
                    setTextColor(pNow.textPrimary)
                    setOnClickListener {
                        isPickingOriginPin = false
                        liteNavView?.setAutoRecenterBlocked(false)
                        pinPickerOverlay.isVisible = false
                        syncRightRailOverlayVisibility()
                        webMapView?.evaluateJavascript("window.setAreaSelectionMode && window.setAreaSelectionMode(false);", null)
                    }
                }
                addView(lbl, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
                addView(btnOk, LinearLayout.LayoutParams(-2, AppConfig.dp(ctx, 36, false)).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
                addView(btnCancel, LinearLayout.LayoutParams(-2, AppConfig.dp(ctx, 36, false)))
            }
            addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                setMargins(AppConfig.dp(ctx, 16, false), 0, AppConfig.dp(ctx, 16, false), AppConfig.dp(ctx, 56, false))
            })
        }
        mapRoot.addView(pinPickerOverlay, FrameLayout.LayoutParams(-1, -1))

        // Top Search Bar (zero-elevation for 60fps Android 9 HWUI compositing over WebView)
        searchBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = 0f
        }
        val btnClearSearch = TextView(ctx).apply {
            text = "✕"
            gravity = Gravity.CENTER
            textSize = AppConfig.sp(ctx, 14f)
            setTextColor(0xFF94A3B8.toInt())
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            contentDescription = "Clear Search"
            setOnClickListener {
                placeSuggestJob?.cancel()
                searchInput.setText("")
                searchInput.requestFocus()
                showRecentPlacesDropdown()
            }
        }
        searchInput = EditText(ctx).apply {
            hint = "Search destination..."
            background = null
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(0, 0, AppConfig.dp(ctx, 4, false), 0)
            ellipsize = TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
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
                    val q = text?.toString().orEmpty().trim()
                    if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val rawTxt = s?.toString().orEmpty()
                    btnClearSearch.isVisible = rawTxt.isNotEmpty()
                    if (suppressSearchWatch) return
                    val q = rawTxt.trim()
                    if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
                }
            })
        }
        val btnMic = makeIconBtn(ctx, R.drawable.ic_mic, "Voice Search") {
            (activity as? MainActivity)?.startVoiceInput { spoken ->
                suppressSearchWatch = true
                searchInput.setText(spoken)
                btnClearSearch.isVisible = spoken.isNotEmpty()
                suppressSearchWatch = false
                searchSuggestionsBox.isVisible = false
                searchAndPreview(spoken)
            }
        }
        searchMicBtnRef = btnMic
        val btnGo = makeIconBtn(ctx, R.drawable.ic_search, "Search") {
            hideKeyboard(searchInput)
            val q = searchInput.text?.toString().orEmpty().trim()
            if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
        }
        searchGoBtnRef = btnGo
        val sbIconSz = AppConfig.dp(ctx, VektorTokens.SEARCH_ICON_DP, true)
        val sbIconGap = AppConfig.dp(ctx, VektorTokens.SEARCH_ICON_GAP_DP, false)
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        searchBar.addView(btnClearSearch, LinearLayout.LayoutParams(sbIconSz, sbIconSz).apply { marginEnd = sbIconGap })
        searchBar.addView(btnMic, LinearLayout.LayoutParams(sbIconSz, sbIconSz).apply { marginEnd = sbIconGap })
        searchBar.addView(btnGo, LinearLayout.LayoutParams(sbIconSz, sbIconSz))

        searchSuggestionsBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            elevation = 0f
        }

        // Compact Horizontal Capsule Speedometer Pill (same height as search bar, auto-hidden when stationary)
        speedCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            elevation = 0f
        }
        speedText = TextView(ctx).apply {
            text = "0"
            gravity = Gravity.CENTER
            includeFontPadding = false
            VektorTokens.applyTabularDigits(this)
        }
        unitText = TextView(ctx).apply {
            text = "km/h"
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        gpsStatusDot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFF59E0B.toInt())
            }
        }
        val dotSz = AppConfig.dp(ctx, 6, false)
        speedCard.addView(gpsStatusDot, LinearLayout.LayoutParams(dotSz, dotSz).apply { marginEnd = AppConfig.dp(ctx, 5, false) })
        speedCard.addView(speedText, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 4, false) })
        speedCard.addView(unitText, LinearLayout.LayoutParams(-2, -2))

        speedLimitSign = TextView(ctx).apply {
            text = "60"
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            visibility = View.GONE
            elevation = 0f
        }

        val speedCluster = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val signSz = AppConfig.dp(ctx, 32, true)
        speedCluster.addView(speedLimitSign, LinearLayout.LayoutParams(signSz, signSz).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        speedCluster.addView(speedCard, LinearLayout.LayoutParams(-2, AppConfig.dp(ctx, 32, true)))

        // Ultra-Minimal Monotone Turn-by-Turn Pill
        navBannerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            elevation = 0f
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleRouteOverview() }
        }
        val navTextCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        navBannerText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        navSubText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        navTextCol.addView(navBannerText)
        navTextCol.addView(navSubText)
        btnRouteOverview = Button(ctx).apply {
            text = "Map"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { toggleRouteOverview() }
        }
        btnStopNav = Button(ctx).apply {
            text = "✕"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            setOnClickListener { stopNavigation() }
        }
        navBannerCard.addView(navTextCol, LinearLayout.LayoutParams(-2, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8) })
        btnRouteOverview.visibility = View.GONE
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
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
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
            VektorIcons.set(this, R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val cp = AppConfig.dp(ctx, 8, false)
            setPadding(cp, cp, cp, cp)
            setOnClickListener {
                hideKeyboard(addStopInput)
                addStopPanel.isVisible = false
                syncRightRailOverlayVisibility()
            }
        }
        val closeStopSz = AppConfig.dp(ctx, 32, false)
        addStopHeader.addView(addStopHeaderTitle, LinearLayout.LayoutParams(0, -2, 1f))
        addStopHeader.addView(btnCloseAddStop, LinearLayout.LayoutParams(closeStopSz, closeStopSz))

        val addStopSearchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addStopInput = EditText(ctx).apply {
            hint = "Petrol pump, dhaba, cafe, ATM..."
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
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
        val addStopBtnSz = AppConfig.dp(ctx, 32, false)
        addStopSearchRow.addView(addStopInput, LinearLayout.LayoutParams(0, addStopBtnSz, 1f))
        addStopSearchRow.addView(btnAddStopMic, LinearLayout.LayoutParams(addStopBtnSz, addStopBtnSz).apply { marginStart = AppConfig.dp(ctx, 5, false) })
        addStopSearchRow.addView(btnAddStopGo, LinearLayout.LayoutParams(addStopBtnSz, addStopBtnSz).apply { marginStart = AppConfig.dp(ctx, 5, false) })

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
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
        }
        val endpointsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val endpointsCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        btnOriginPill = TextView(ctx).apply {
            text = "● From: Current Location (GPS)"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            textSize = AppConfig.sp(ctx, 11.5f)
            includeFontPadding = false
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false))
            setOnClickListener { toggleInlineOriginPicker() }
        }
        previewTitle = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false))
        }
        endpointsCol.addView(btnOriginPill, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 3, false) })
        endpointsCol.addView(previewTitle, LinearLayout.LayoutParams(-1, -2))

        btnSwapOriginDest = TextView(ctx).apply {
            text = "⇅"
            textSize = AppConfig.sp(ctx, 15f)
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            gravity = Gravity.CENTER
            minWidth = AppConfig.dp(ctx, 36, false)
            minHeight = AppConfig.dp(ctx, 44, false)
            setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 4, false))
            setOnClickListener { swapOriginAndDestination() }
        }
        endpointsRow.addView(endpointsCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        endpointsRow.addView(btnSwapOriginDest, LinearLayout.LayoutParams(AppConfig.dp(ctx, 38, false), LinearLayout.LayoutParams.MATCH_PARENT))
        inlineOriginPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false))
        }
        inlineOriginInput = EditText(ctx).apply {
            hint = "Search starting point..."
            isSingleLine = true
            textSize = AppConfig.sp(ctx, 11.5f)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false))
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard(v)
                    runInlineOriginSearch()
                    true
                } else false
            }
        }
        inlineOriginResults = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        previewCard.addView(endpointsRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 3, false) })
        previewCard.addView(inlineOriginPanel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 4, false) })
        previewMeta = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val previewBtnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val prevBtnH = AppConfig.dp(ctx, 36, true)
        btnStartNav = Button(ctx).apply {
            text = "Start"
            isAllCaps = false
            minHeight = 0
            minimumHeight = 0
            includeFontPadding = false
            textSize = AppConfig.sp(ctx, 13f)
            setTextColor(Color.WHITE)
            setOnClickListener { startActiveNavigation() }
        }
        btnClosePreview = Button(ctx).apply {
            text = "Cancel"
            isAllCaps = false
            minHeight = 0
            minimumHeight = 0
            includeFontPadding = false
            textSize = AppConfig.sp(ctx, 12f)
            setOnClickListener { clearRouteAndPreview() }
        }
        previewBtnRow.addView(btnStartNav, LinearLayout.LayoutParams(0, prevBtnH, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        previewBtnRow.addView(btnClosePreview, LinearLayout.LayoutParams(-2, prevBtnH))
        routeOptionsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        routeOptionsScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            visibility = View.GONE
            addView(routeOptionsRow, ViewGroup.LayoutParams(-1, -2))
        }
        // previewTitle is inside endpointsCol above
        previewLoadingRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isVisible = false
            setPadding(0, AppConfig.dp(ctx, 4, false), 0, AppConfig.dp(ctx, 4, false))
            val pInit = AppConfig.getPalette(ctx)
            previewLoadingPb = ProgressBar(ctx).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(pInit.primary)
            }
            previewLoadingLbl = TextView(ctx).apply {
                text = "Calculating best route..."
                textSize = 13f
                setTextColor(pInit.primary)
                typeface = AppConfig.getTypeface(ctx, extraBold = true)
            }
            addView(previewLoadingPb, LinearLayout.LayoutParams(AppConfig.dp(ctx, 20, false), AppConfig.dp(ctx, 20, false)).apply {
                rightMargin = AppConfig.dp(ctx, 10, false)
            })
            addView(previewLoadingLbl, LinearLayout.LayoutParams(-2, -2))
        }
        previewCard.addView(previewLoadingRow)
        previewCard.addView(previewMeta)
        previewCard.addView(routeOptionsScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 8, false) })
        previewCard.addView(previewBtnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 8, false) })

        // Bottom Quick Row: Home, Work, CNG, Recenter, Traffic, 2D/3D Toggle, Cam+, GPS Badge
        mapRightRail = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        btnRecenterRef = makeIconBtn(ctx, R.drawable.ic_gps, "Camera Zoom / Recenter") {
            resetRailAutoCollapseTimer()
            handleCameraOrRecenterTap()
        }

        // 1-Tap 2D Performance Mode <-> 3D Map Mode Toggle (3D Cube icon, always visible above Recenter)
        val initIsArrow = AppConfig.getCarAvatarStyle(ctx) == CarAvatarStyle.ARROW
        btnCarAvatarToggle = makeIconBtn(
            ctx,
            if (initIsArrow) R.drawable.ic_nav_arrow_mode else R.drawable.ic_car_mode,
            "Toggle Car / Arrow"
        ) {
            resetRailAutoCollapseTimer()
            val c = requireContext()
            val cur = AppConfig.getCarAvatarStyle(c)
            val next = if (cur == CarAvatarStyle.ARROW) CarAvatarStyle.HYUNDAI_I20 else CarAvatarStyle.ARROW
            AppConfig.setCarAvatarStyle(c, next)
            VektorIcons.set(
                btnCarAvatarToggle,
                if (next == CarAvatarStyle.ARROW) R.drawable.ic_nav_arrow_mode else R.drawable.ic_car_mode
            )
            liteNavView?.invalidate()
            showQuickToast(if (next == CarAvatarStyle.ARROW) "Nav Arrow" else "3D Car Model")
        }
        btnViewMode = makeIconBtn(ctx, R.drawable.ic_cube_3d, "Toggle 2D / 3D") {
            resetRailAutoCollapseTimer()
            val nextPerf = !AppConfig.isMapPerformanceMode(ctx)
            AppConfig.setMapPerformanceMode(ctx, nextPerf)
            applyPerformanceMode(nextPerf)
            showQuickToast(if (nextPerf) "2D Top-Down Mode" else "3D Chase Mode")
        }

        btnTrafficToggle = makeIconBtn(ctx, R.drawable.ic_traffic, "Toggle Live Traffic") {
            resetRailAutoCollapseTimer()
            val next = !AppConfig.isTrafficLayerEnabled(ctx)
            AppConfig.setTrafficLayerEnabled(ctx, next)
            liteNavView?.setTrafficVisible(next)
            webMapView?.evaluateJavascript("window.setTrafficVisible && window.setTrafficVisible($next);", null)
            updateTrafficChipLabel()
            showQuickToast(if (next) "Live Traffic: ON" else "Live Traffic: OFF")
        }

        btnPinCam = makeIconBtn(ctx, R.drawable.ic_pin_add, "Pin Road Alert") {
            resetRailAutoCollapseTimer()
            showPinSpeedCameraDialog()
        }

        btnThemeToggle = makeIconBtn(
            ctx,
            when {
                AppConfig.isGreyNow(ctx) -> R.drawable.ic_theme_grey
                AppConfig.isNightNow(ctx) -> R.drawable.ic_theme_moon
                else -> R.drawable.ic_theme_sun
            },
            "Cycle Day / Grey / Night Theme"
        ) {
            resetRailAutoCollapseTimer()
            val nextMode = AppConfig.cycleDayGreyNight(ctx)
            (activity as? MainActivity)?.applyGlobalAppearance(rebuildSettings = true)
            val lbl = when (nextMode) {
                ThemeMode.LIGHT -> "Day Mode"
                ThemeMode.GREY -> "Grey Mode"
                else -> "Night Mode"
            }
            showQuickToast(lbl)
        }

        btnVoiceMode = makeIconBtn(ctx, R.drawable.ic_voice_full, "Voice Guidance Mode") {
            resetRailAutoCollapseTimer()
            val cur = AppConfig.getVoiceGuidanceMode(ctx)
            val next = when (cur) {
                VoiceGuidanceMode.FULL -> VoiceGuidanceMode.ALERTS_ONLY
                VoiceGuidanceMode.ALERTS_ONLY -> VoiceGuidanceMode.MUTED
                VoiceGuidanceMode.MUTED -> VoiceGuidanceMode.FULL
            }
            AppConfig.setVoiceGuidanceMode(ctx, next)
            if (next == VoiceGuidanceMode.MUTED) {
                tts?.stop()
                releaseTtsAudioFocus()
            }
            updateVoiceModeButton()
            showQuickToast("Voice: ${next.label}")
        }

        btnMapFullscreen = makeIconBtn(ctx, R.drawable.ic_fullscreen, "Toggle Map Fullscreen") {
            resetRailAutoCollapseTimer()
            val full = (activity as? MainActivity)?.toggleMapFullscreen() ?: false
            VektorIcons.set(btnMapFullscreen, if (full) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        }

        speedCamBanner = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
            setOnClickListener { showPinSpeedCameraDialog() }
        }

        avgSpeedZonePill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            elevation = AppConfig.dp(ctx, 5, false).toFloat()
            setOnClickListener { showAvgSpeedZoneDialog() }
        }

        val pillPadH = AppConfig.dp(ctx, 4, false)
        tripMeterPill = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            VektorTokens.applyTabularDigits(this)
            setPadding(pillPadH, 0, pillPadH, 0)
            setOnClickListener { showTripMeterDialog() }
        }

        cngRangePill = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            VektorTokens.applyTabularDigits(this)
            setPadding(pillPadH, 0, pillPadH, 0)
            setOnClickListener { showCngRangeDialog() }
        }

        obdPill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            VektorTokens.applyTabularDigits(this)
            setPadding(pillPadH, 0, pillPadH, 0)
            setOnClickListener { openObdDiagnostics() }
        }

        hwTelemetryPill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            VektorTokens.applyTabularDigits(this)
            setPadding(pillPadH, 0, pillPadH, 0)
            setOnClickListener {
                val info = buildString {
                    if (lastVoltageLabel.isNotBlank()) append("Battery: $lastVoltageLabel")
                    if (lastCpuTempC > 0) {
                        if (isNotEmpty()) append("  •  ")
                        append("Unit CPU: ${lastCpuTempC}°C")
                    }
                }.ifBlank { "Headunit Sensors Active" }
                Toast.makeText(ctx, info, Toast.LENGTH_SHORT).show()
            }
        }

        gpsBadge = TextView(ctx).apply {
            text = currentLocSource
            maxLines = 1
            elevation = AppConfig.dp(ctx, 3, false).toFloat()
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
            resetRailAutoCollapseTimer()
            toggleAddStopPanel()
        }.apply {
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
        }

        btnRailMore = Button(ctx).apply {
            text = "+"
            isAllCaps = false
            includeFontPadding = false
            gravity = Gravity.CENTER
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            elevation = AppConfig.dp(ctx, 4, false).toFloat()
            setOnClickListener {
                railExpandedInSimpleMode = !railExpandedInSimpleMode
                applyRightRailSimpleVisibility()
                if (railExpandedInSimpleMode) {
                    resetRailAutoCollapseTimer()
                } else {
                    autoRelockHandler.removeCallbacks(railAutoCollapseRunnable)
                }
            }
        }
        val railSz = railButtonSizePx(ctx)
        val railGap = railGapPx(ctx)
        // Secondary buttons on TOP so tapping ••• expands UPWARDS while ••• stays pinned at the very bottom
        mapRightRail.addView(btnMapFullscreen, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnVoiceMode, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        btnPinCam.visibility = View.GONE
        mapRightRail.addView(btnTrafficToggle, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnCarAvatarToggle, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnViewMode, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnAddStopNav, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnRecenterRef, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnThemeToggle, LinearLayout.LayoutParams(railSz, railSz))

        val topOverlay = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        topOverlayRef = topOverlay
        mapTimePill = android.widget.TextClock(ctx).apply {
            format12Hour = "hh:mm"
            format24Hour = "HH:mm"
            gravity = Gravity.CENTER
            visibility = View.GONE
            elevation = 0f
            isClickable = true
            isFocusable = true
            setOnClickListener { IndianCalendarDialog.show(requireContext()) }
        }
        trafficDelayPill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            elevation = AppConfig.dp(ctx, 5, false).toFloat()
        }

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val topBarH = VektorTokens.barHeightPx(ctx)
        navCollapsedSearchBtn = makeIconBtn(ctx, R.drawable.ic_search, "Search Destination") {
            navSearchExpanded = true
            syncNavSearchCollapseState()
            searchInput.requestFocus()
        }.apply {
            visibility = View.GONE
        }
        VektorTokens.applyTabularDigits(mapTimePill)
        topRow.addView(mapTimePill, LinearLayout.LayoutParams(-2, topBarH).apply { marginEnd = AppConfig.dp(ctx, 6) })
        topRow.addView(navCollapsedSearchBtn, LinearLayout.LayoutParams(topBarH, topBarH).apply { marginEnd = AppConfig.dp(ctx, 6) })
        topRow.addView(searchBar, LinearLayout.LayoutParams(0, topBarH, 1f).apply { marginEnd = AppConfig.dp(ctx, 6) })
        topRow.addView(speedCluster, LinearLayout.LayoutParams(-2, topBarH))
        topOverlay.addView(topRow)
        gpsBadge.isVisible = false
        topOverlay.addView(gpsBadge, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.START
            topMargin = AppConfig.dp(ctx, 4)
        })
        topOverlay.addView(speedCamBanner, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = AppConfig.dp(ctx, 5)
        })
        topOverlay.addView(avgSpeedZonePill, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = AppConfig.dp(ctx, 4)
        })
        topOverlay.addView(trafficDelayPill, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = AppConfig.dp(ctx, 4)
        })
        topOverlay.addView(searchSuggestionsBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4) })
        topOverlay.addView(addStopPanel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6) })

        telemetrySep1 = TextView(ctx).apply { text = " • " }
        telemetrySep2 = TextView(ctx).apply { text = " • " }
        telemetrySep3 = TextView(ctx).apply { text = " • "; visibility = View.GONE }
        telemetrySep4 = TextView(ctx).apply { text = " • "; visibility = View.GONE }
        telemetryBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = AppConfig.dp(ctx, 2, false).toFloat()
        }
        telemetryBar.addView(tripMeterPill, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(telemetrySep1, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(cngRangePill, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(telemetrySep2, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(obdPill, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(telemetrySep3, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(hwTelemetryPill, LinearLayout.LayoutParams(-2, -2))
        telemetryBar.addView(telemetrySep4, LinearLayout.LayoutParams(-2, -2))

        val telemetryScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(telemetryBar, ViewGroup.LayoutParams(-2, -2))
        }

        val bottomBarRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottomBarRow.addView(telemetryScroll, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = railButtonSizePx(ctx) + AppConfig.dp(ctx, 10, false)
        })

        overviewAltRoutesBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 8, false).toFloat()
        }

        val bottomStack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        bottomStackRef = bottomStack
        bottomStack.addView(previewCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6) })
        bottomStack.addView(overviewAltRoutesBar, LinearLayout.LayoutParams(-1, -2).apply {
            marginEnd = railButtonSizePx(ctx) + AppConfig.dp(ctx, 20, false)
            bottomMargin = AppConfig.dp(ctx, 6, false)
        })
        bottomStack.addView(bottomBarRow, LinearLayout.LayoutParams(-1, -2))
        applyNavBannerPosition()

        mapRoot.addView(
            topOverlay,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                val mh = AppConfig.dp(ctx, 10, false)
                val mt = AppConfig.dp(ctx, 5, false)
                setMargins(mh, mt, mh, mh)
            }
        )
        // Keep + / − ALWAYS pinned at the bottom-right inside a generous invisible touch square so taps never pan map or grab split divider
        val mapRightRailScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(mapRightRail, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
        }
        val rSzInit = railButtonSizePx(ctx)
        val rGapInit = railGapPx(ctx)
        val railMorePadEnd = AppConfig.dp(ctx, 10, false)
        val railMorePadBot = AppConfig.dp(ctx, 12, false)
        val railHitExtra = AppConfig.dp(ctx, 22, false)
        val btnRailMoreHitArea = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = false
            background = null
            setOnClickListener { btnRailMore.performClick() }
            addView(
                btnRailMore,
                FrameLayout.LayoutParams(rSzInit, rSzInit, Gravity.END or Gravity.BOTTOM).apply {
                    marginEnd = railMorePadEnd
                    bottomMargin = railMorePadBot
                }
            )
        }
        val mapRightRailOuter = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END or Gravity.BOTTOM
            addView(
                mapRightRailScroll,
                LinearLayout.LayoutParams(-2, 0, 1f).apply {
                    marginEnd = railMorePadEnd
                    bottomMargin = (rGapInit - 0).coerceAtLeast(0)
                }
            )
            addView(
                btnRailMoreHitArea,
                LinearLayout.LayoutParams(
                    rSzInit + railMorePadEnd + railHitExtra,
                    rSzInit + railMorePadBot + AppConfig.dp(ctx, 10, false)
                )
            )
        }
        mapRoot.addView(
            bottomStack,
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )
        // Add right rail AFTER bottomStack so + / − and all rail buttons stay on top & clickable at EVERY panel width!
        mapRightRailOuterRef = mapRightRailOuter
        mapRoot.addView(
            mapRightRailOuter,
            FrameLayout.LayoutParams(-2, -1, Gravity.END or Gravity.BOTTOM).apply {
                topMargin = AppConfig.dp(ctx, 44, false)
            }
        )
        mapRightRailOuter.bringToFront()

        applyAppearance()
        applyMapRenderMode()
        updateTrafficChipLabel()
        updateViewModeChipStyle()
        startHardwareGpsUpdates()
        restartAutoLocationEngine()
        refreshRoadSpeedLimitIfNeeded(currentLat, currentLon, force = true)
        updateTripMeterPillUi()
        updateCngRangePillUi()
        attachObdListenerAndStart()
        refreshOsmSpeedCamerasAsync(currentLat, currentLon)
        refreshOsmHazardsAsync(currentLat, currentLon)
        return mapRoot
    }

    // ==================== CAMERA PRESETS & PERFORMANCE MODE (2D / 3D) ====================

    fun applyMapRenderMode() {
        if (!isAdded) return
        liteNavView?.visibility = View.VISIBLE
        liteNavView?.updateCarState(currentLat, currentLon, currentBearing, currentSpeedKmh.toFloat())
        val r = pendingRoute
        if (r != null) {
            val nextPt = r.steps.getOrNull(activeStepIdx)?.point
            liteNavView?.updateRoute(r.points.map { it.latitude to it.longitude }, nextPt?.let { it.latitude to it.longitude }, r.destPoint.latitude to r.destPoint.longitude, r.destName)
        }
        applyRightRailSimpleVisibility()
    }

    fun setLeftDockHidden(hidden: Boolean) {
        leftDockIsHidden = hidden
        if (::mapTimePill.isInitialized) {
            mapTimePill.isVisible = hidden && !isMapNarrowCompact
        }
    }

    private fun computeCameraParams(speedKmh: Int): Pair<Double, Float> {
        val ctx = context ?: return 19.8 to 0f
        val perf2D = AppConfig.isMapPerformanceMode(ctx)
        val preset = cameraPresets[activeCamPresetIdx.coerceIn(0, cameraPresets.lastIndex)]
        val maxKmh = AppConfig.getSpeedZoomMaxKmh(ctx).toFloat().coerceAtLeast(35f)
        val maxZoomOut = AppConfig.getSpeedZoomIntensity(ctx).toDouble()
        val t = ((speedKmh - 15f) / (maxKmh - 15f)).coerceIn(0f, 1f)
        return if (perf2D) {
            val zoom = (preset.zoom2D - t * (maxZoomOut * 0.85)).coerceIn(13.0, 20.4)
            zoom to 0f
        } else {
            val pitch = preset.pitch3D.coerceIn(0f, 60f)
            val pullback = if (pitch <= 1f) t * (maxZoomOut * 0.85) else t * maxZoomOut
            val zoom = (preset.zoom3D - pullback).coerceIn(13.2, 21.4)
            zoom to pitch
        }
    }

    fun applyPerformanceMode(perf2D: Boolean) {
        if (!isAdded) return
        updateViewModeChipStyle()
        liteNavView?.setPerspective3D(!perf2D)
        val (zoom, pitch) = computeCameraParams(currentSpeedKmh)
        val brg = currentBearing
        webMapView?.evaluateJavascript(
            "window.setPerformanceMode && window.setPerformanceMode($perf2D, $zoom, $pitch, $currentLat, $currentLon, $brg);",
            null
        )
    }

    private fun updateViewModeChipStyle() {
        if (!isAdded || !::btnViewMode.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val perf2D = AppConfig.isMapPerformanceMode(ctx)
        VektorIcons.set(btnViewMode, R.drawable.ic_cube_3d)
        btnViewMode.background = if (!perf2D) {
            AppConfig.roundedBg(ctx, p.primary, 12)
        } else {
            AppConfig.floatingSurfaceBg(ctx, p, 12)
        }
        btnViewMode.setColorFilter(if (!perf2D) p.onPrimary else p.textPrimary)
    }

    private var quickToast: Toast? = null
    private fun showQuickToast(msg: String) {
        if (!isAdded) return
        try { quickToast?.cancel() } catch (_: Exception) {}
        quickToast = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun applyCameraPreset(idx: Int, showToast: Boolean) {
        if (!isAdded) return
        activeCamPresetIdx = ((idx % cameraPresets.size) + cameraPresets.size) % cameraPresets.size
        context?.let { AppConfig.setLastCamPresetIdx(it, activeCamPresetIdx) }
        val preset = cameraPresets[activeCamPresetIdx]
        userExploringMap = false
        autoRelockHandler.removeCallbacks(clearExploreRunnable)

        liteNavView?.setCameraPreset(activeCamPresetIdx)
        if (webMapView != null) {
            val (zoom, pitch) = computeCameraParams(currentSpeedKmh)
            val brg = currentBearing
            webMapView?.evaluateJavascript(
                "window.applyCamPreset && window.applyCamPreset($zoom, $pitch, $currentLat, $currentLon, $brg);",
                null
            )
        }
        if (showToast && isAdded) {
            showQuickToast("Camera: ${preset.label}")
        }
    }

    private fun handleCameraOrRecenterTap() {
        if (!isAdded) return
        if (isNavigating && isOverviewMode) {
            isOverviewMode = false
            btnRouteOverview.text = "Map"
            applyCameraPreset(activeCamPresetIdx, showToast = true)
            return
        }
        if (userExploringMap) {
            applyCameraPreset(activeCamPresetIdx, showToast = true)
        } else {
            applyCameraPreset((activeCamPresetIdx + 1) % cameraPresets.size, showToast = true)
        }
    }

    private fun openSystemLocationSettings() {
        if (!isAdded) return
        try {
            Toast.makeText(requireContext(), "Turn ON Location for GPS lock", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        } catch (_: Exception) {
        }
    }

    // ==================== ADD STOP ALONG ROUTE ====================

    private fun toggleAddStopPanel() {
        if (!isNavigating) return
        val next = !addStopPanel.isVisible
        addStopPanel.isVisible = next
        syncRightRailOverlayVisibility()
        if (next) {
            rebuildAddStopCategoryChips()
            addStopResultsBox.removeAllViews()
            addStopInput.setText("")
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
                MapPt(currentLat, currentLon)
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
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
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
                        addStopToActiveRoute(WaypointStop(item.name, item.subtitle, MapPt(item.lat, item.lon)))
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
        syncRightRailOverlayVisibility()
        activeStops.add(stop)
        updateViaStopBar()
        pushStopPinsToMap()
        Toast.makeText(requireContext(), "Added stop: ${stop.name}", Toast.LENGTH_SHORT).show()
        speakNav("Adding stop at ${stop.name}")
        previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
    }

    private fun clearAllStopsAndReroute() {
        val route = pendingRoute ?: return
        activeStops.clear()
        pushStopPinsToMap()
        updateViaStopBar()
        Toast.makeText(requireContext(), "Pit-stop removed — rerouting direct", Toast.LENGTH_SHORT).show()
        previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
    }

    private fun pushStopPinsToMap() {
        val arr = JSONArray()
        activeStops.forEach { st ->
            arr.put(JSONArray().apply {
                put(st.point.longitude)
                put(st.point.latitude)
            })
        }
        webMapView?.evaluateJavascript("window.setStopPins && window.setStopPins($arr);", null)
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
            lastOverspeedVisual = null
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

    private var lastOverspeedVisual: Boolean? = null

    private fun updateSpeedometerAndSign(speedKmh: Int) {
        if (!isAdded || !::speedLimitSign.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val activeLimit = getActiveSpeedLimitKmh(ctx)

        // Show speedometer only when moving (>= 5 km/h to prevent parked GPS drift); show speed limit only when driving >= 15 km/h
        val showSpeedo = speedKmh >= 5
        if (speedCard.isVisible != showSpeedo) speedCard.isVisible = showSpeedo

        val showLimit = activeLimit > 0 && speedKmh >= 15
        if (speedLimitSign.isVisible != showLimit) speedLimitSign.isVisible = showLimit
        if (showLimit) {
            val limStr = activeLimit.toString()
            if (speedLimitSign.text?.toString() != limStr) speedLimitSign.text = limStr
        }

        val isOver = activeLimit > 0 && speedKmh > activeLimit + 3
        if (isOver) {
            if (lastOverspeedVisual != true) {
                lastOverspeedVisual = true
                speedCard.background = AppConfig.roundedBg(ctx, 0xFFDC2626.toInt(), 999)
                speedText.setTextColor(Color.WHITE)
                unitText.setTextColor(0xFFFEE2E2.toInt())
            }
            val now = System.currentTimeMillis()
            if (now - lastOverspeedVoiceMs > 30_000L) {
                lastOverspeedVoiceMs = now
                speakAlert("Speed limit $activeLimit")
            }
        } else if (lastOverspeedVisual != false) {
            lastOverspeedVisual = false
            speedCard.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
            speedText.setTextColor(p.textPrimary)
            unitText.setTextColor(p.textSecondary)
        }
    }

    private fun updateTrafficChipLabel() {
        if (!isAdded || !::btnTrafficToggle.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val on = AppConfig.isTrafficLayerEnabled(ctx)
        btnTrafficToggle.background = if (on) {
            AppConfig.roundedBg(ctx, p.primary, 12)
        } else {
            AppConfig.floatingSurfaceBg(ctx, p, 12)
        }
        btnTrafficToggle.setColorFilter(if (on) p.onPrimary else p.textSecondary)
    }

    private var isMapNarrowCompact: Boolean = false
    private var lastAutoCollapsedForNarrow: Boolean = false

    private fun updateMapCompactModeForWidth(widthPx: Int) {
        if (!isAdded || widthPx <= 0) return
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val widthDp = widthPx / density
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val shrankSignificantly = lastPanelWidthPx > 0 && widthPx < lastPanelWidthPx - AppConfig.dp(requireContext(), 32, false)
        lastPanelWidthPx = widthPx
        // Auto-minimize map UI whenever Movie/Media panel is widened so map stays < 42% screen OR < 370dp
        val shouldBeCompact = (widthDp < 370f) || (widthPx < (screenW * 0.42f).toInt())
        if (shouldBeCompact != isMapNarrowCompact || (shouldBeCompact && shrankSignificantly && railExpandedInSimpleMode)) {
            isMapNarrowCompact = shouldBeCompact
            if (shouldBeCompact) {
                lastAutoCollapsedForNarrow = true
                railExpandedInSimpleMode = false
            } else if (lastAutoCollapsedForNarrow) {
                lastAutoCollapsedForNarrow = false
            }
            applyRightRailSimpleVisibility()
            updateTelemetryBarVisibility()
            updateGpsBadgeUi()
            if (::mapTimePill.isInitialized) {
                mapTimePill.isVisible = leftDockIsHidden && !shouldBeCompact
            }
            if (::speedCard.isInitialized && shouldBeCompact) {
                speedCard.isVisible = false
            }
            if (::speedLimitSign.isInitialized && shouldBeCompact) {
                speedLimitSign.isVisible = false
            }
            if (!shouldBeCompact) navSearchExpanded = false
            syncNavSearchCollapseState()
        }
        if (::searchMicBtnRef.isInitialized) {
            searchMicBtnRef.isVisible = widthDp >= 265f
        }
        if (::searchInput.isInitialized) {
            searchInput.hint = when {
                widthDp < 245f -> "Find..."
                widthDp < 340f -> "Search..."
                else -> "Search destination..."
            }
        }
    }

    private fun applyRightRailSimpleVisibility() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val showButtons = railExpandedInSimpleMode
        if (!showButtons) {
            autoRelockHandler.removeCallbacks(railAutoCollapseRunnable)
        }
        if (::btnRailMore.isInitialized) {
            btnRailMore.isVisible = true
            btnRailMore.text = if (railExpandedInSimpleMode) "\u2212" else "+"
            btnRailMore.textSize = AppConfig.sp(ctx, 20f)
            btnRailMore.includeFontPadding = false
            btnRailMore.background = if (railExpandedInSimpleMode) {
                AppConfig.roundedBg(ctx, p.primary, 12)
            } else {
                AppConfig.floatingSurfaceBg(ctx, p, 12)
            }
            btnRailMore.setTextColor(if (railExpandedInSimpleMode) p.onPrimary else p.textPrimary)
        }
        // Collapse ALL right-rail buttons (3D car, 2D/3D, camera zoom, theme, traffic, voice, fullscreen) into + / −!
        listOfNotNull(
            if (::btnCarAvatarToggle.isInitialized) btnCarAvatarToggle else null,
            if (::btnViewMode.isInitialized) btnViewMode else null,
            if (::btnRecenterRef.isInitialized) btnRecenterRef else null,
            if (::btnThemeToggle.isInitialized) btnThemeToggle else null,
            if (::btnTrafficToggle.isInitialized) btnTrafficToggle else null,
            if (::btnVoiceMode.isInitialized) btnVoiceMode else null,
            if (::btnMapFullscreen.isInitialized) btnMapFullscreen else null
        ).forEach { it.isVisible = showButtons }
        if (::btnAddStopNav.isInitialized) {
            btnAddStopNav.isVisible = showButtons && isNavigating
        }
        // Keep map header/telemetry clean when user expands the Movie/Media panel
        if (::mapTimePill.isInitialized && isMapNarrowCompact) {
            mapTimePill.isVisible = false
        }
    }

    private fun updateTelemetryBarVisibility() {
        if (!isAdded || !::telemetryBar.isInitialized) return
        if (isMapNarrowCompact) {
            telemetryBar.isVisible = false
            return
        }
        val showTrip = ::tripMeterPill.isInitialized && tripMeterPill.isVisible
        val showCng = ::cngRangePill.isInitialized && cngRangePill.isVisible
        val showObd = ::obdPill.isInitialized && obdPill.isVisible
        val showHw = ::hwTelemetryPill.isInitialized && hwTelemetryPill.isVisible
        telemetrySep1.isVisible = showTrip && (showCng || showObd || showHw)
        telemetrySep2.isVisible = showCng && (showObd || showHw)
        if (::telemetrySep3.isInitialized) telemetrySep3.isVisible = showObd && showHw
        if (::telemetrySep4.isInitialized) telemetrySep4.isVisible = false
        telemetryBar.isVisible = showTrip || showCng || showObd || showHw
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

    private fun showSavePlaceDialog(key: String, label: String) {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        AppConfig.showMinimalDialog(ctx, "Save $label", "Tap Save or lock current GPS", widthFrac = 0.50f) { dlg, body ->
            val input = EditText(ctx).apply {
                setText(AppConfig.getSavedPlace(ctx, key, ""))
                hint = "Enter $label address"
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
                setTextColor(p.textPrimary)
                setHintTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 13.5f)
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 10, false))
            }
            body.addView(input, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 12, false) })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnGps = AppConfig.makeMinimalDialogBtn(ctx, "Use GPS") {
                val coord = String.format(Locale.US, "%.5f,%.5f", currentLat, currentLon)
                AppConfig.setSavedPlace(ctx, key, coord)
                Toast.makeText(ctx, "$label set to current GPS", Toast.LENGTH_SHORT).show()
                dlg.dismiss()
            }
            val btnSave = AppConfig.makeMinimalDialogBtn(ctx, "Save", primary = true) {
                val txt = input.text.toString().trim()
                if (txt.isNotBlank()) {
                    AppConfig.setSavedPlace(ctx, key, txt)
                    Toast.makeText(ctx, "$label saved", Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                }
            }
            row.addView(btnGps, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
            row.addView(btnSave, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // ==================== PLACE SEARCH & SUGGESTIONS ====================

    private fun showRecentPlacesDropdown() {
        val ctx = requireContext()
        val recent = AppConfig.getRecentPlaces(ctx)
        val items = mutableListOf<PlaceSuggestion>()
        AppConfig.getParkedLocation(ctx)?.let { (plat, plon, pts) ->
            val timeStr = if (pts > 0L) java.text.SimpleDateFormat("h:mm a", Locale.US).format(java.util.Date(pts)) else "Saved"
            items.add(
                PlaceSuggestion(
                    name = "Parked Car",
                    subtitle = "Auto-saved pin • $timeStr",
                    lat = plat,
                    lon = plon,
                    distKm = haversineKm(currentLat, currentLon, plat, plon)
                )
            )
        }
        recent.forEach { r ->
            items.add(
                PlaceSuggestion(
                    name = r.name,
                    subtitle = if (r.subtitle.isNotBlank()) "Recent • ${r.subtitle}" else "Recent place",
                    lat = r.lat,
                    lon = r.lon,
                    distKm = haversineKm(currentLat, currentLon, r.lat, r.lon)
                )
            )
        }
        renderPlaceSuggestions(items, includeQuickShortcuts = true)
    }

    private fun schedulePlaceSuggestions(query: String) {
        placeSuggestJob?.cancel()
        if (query.length < 2) {
            searchSuggestionsBox.isVisible = false
            if (::mapRightRail.isInitialized) mapRightRail.visibility = View.VISIBLE
            return
        }
        placeSuggestJob = lifecycleScope.launch {
            delay(250L)
            val results = fetchPlacesNearPoint(query, currentLat, currentLon, limit = 10).take(10)
            if (!isAdded) return@launch
            if (results.isEmpty()) {
                searchSuggestionsBox.isVisible = false
                if (::mapRightRail.isInitialized) mapRightRail.visibility = View.VISIBLE
            } else renderPlaceSuggestions(results)
        }
    }

    private suspend fun fetchPlacesNearPoint(
        query: String,
        biasLat: Double,
        biasLon: Double,
        limit: Int = 10
    ): List<PlaceSuggestion> = kotlinx.coroutines.coroutineScope {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val ua = TurboNetwork.CHROME_MOBILE_UA

        fun stripDiacritics(s: String): String {
            if (s.isBlank()) return s
            return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        }

        fun foldAscii(s: String): String = stripDiacritics(s).lowercase(Locale.US)

        // Parallel Source 1: ArcGIS Suggest + magicKey coordinate resolve (Google-Maps-style Indian sectors/colonies/POIs in clean English)
        val arcgisSuggestDeferred = async(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val sUrl = "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/suggest?text=$encoded&countryCode=IND&location=$biasLon,$biasLat&maxSuggestions=6&f=json"
                val sReq = Request.Builder().url(sUrl).header("User-Agent", ua).build()
                val (_, sRespObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, sReq)
                val suggs = sRespObj.use { resp ->
                    if (resp.isSuccessful) JSONObject(resp.body?.string().orEmpty()).optJSONArray("suggestions") else null
                }
                if (suggs != null && suggs.length() > 0) {
                    val jobs = (0 until minOf(suggs.length(), 6)).map { idx ->
                        async(Dispatchers.IO) {
                            val sg = suggs.optJSONObject(idx) ?: return@async null
                            val rawTxt = sg.optString("text").trim()
                            val mk = sg.optString("magicKey").trim()
                            if (rawTxt.isBlank() || mk.isBlank()) return@async null
                            val fUrl = "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/findAddressCandidates?SingleLine=${URLEncoder.encode(rawTxt, "UTF-8")}&magicKey=${URLEncoder.encode(mk, "UTF-8")}&langCode=EN&maxLocations=1&f=json"
                            val fReq = Request.Builder().url(fUrl).header("User-Agent", ua).build()
                            val (_, fRespObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, fReq)
                            fRespObj.use { fResp ->
                                if (!fResp.isSuccessful) return@use null
                                val cand = JSONObject(fResp.body?.string().orEmpty()).optJSONArray("candidates")?.optJSONObject(0) ?: return@use null
                                val loc = cand.optJSONObject("location") ?: return@use null
                                val lat = loc.optDouble("y", Double.NaN)
                                val lon = loc.optDouble("x", Double.NaN)
                                if (lat.isNaN() || lon.isNaN()) return@use null
                                val cleanTxt = stripDiacritics(rawTxt).removeSuffix(", IND").trim()
                                val name = cleanTxt.substringBefore(",").trim().ifBlank { query }
                                val sub = cleanTxt.substringAfter(",", "").trim()
                                PlaceSuggestion(name, sub, lat, lon, haversineKm(currentLat, currentLon, lat, lon))
                            }
                        }
                    }
                    jobs.awaitAll().filterNotNull().forEach { list.add(it) }
                }
            } catch (_: Exception) {}
            list
        }

        // Parallel Source 2: Photon (fast fuzzy autocomplete)
        val photonDeferred = async(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val url = "https://photon.komoot.io/api/?q=$encoded&lat=$biasLat&lon=$biasLon&lang=en&limit=$limit"
                val req = Request.Builder().url(url).header("User-Agent", ua).build()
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
                                val name = stripDiacritics(props.optString("name").ifBlank { props.optString("street") }.ifBlank { query })
                                val parts = listOf(
                                    props.optString("street"), props.optString("district"),
                                    props.optString("city"), props.optString("county"), props.optString("state")
                                ).map { stripDiacritics(it) }.filter { it.isNotBlank() && !it.equals(name, ignoreCase = true) }.distinct()
                                list.add(PlaceSuggestion(name, parts.take(3).joinToString(", "), lat, lon, haversineKm(currentLat, currentLon, lat, lon)))
                            }
                        }
                    }
                    Unit
                }
            } catch (_: Exception) {}
            list
        }

        // Parallel Source 3: Nominatim (Indian POIs, towns, colonies, sectors in English)
        val nominatimDeferred = async(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val d = 0.85
                val vb = "${biasLon - d},${biasLat + d},${biasLon + d},${biasLat - d}"
                val url = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&addressdetails=1&countrycodes=in&accept-language=en&viewbox=$vb&limit=8"
                val req = Request.Builder().url(url).header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)").build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                respObj.use { resp ->
                    if (resp.isSuccessful) {
                        val arr = org.json.JSONArray(resp.body?.string().orEmpty())
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val lat = obj.optString("lat").toDoubleOrNull() ?: continue
                            val lon = obj.optString("lon").toDoubleOrNull() ?: continue
                            val display = stripDiacritics(obj.optString("display_name"))
                            val rawName = stripDiacritics(obj.optString("name")).ifBlank { display.substringBefore(",").trim() }.ifBlank { query }
                            val sub = display.substringAfter(",", "").split(",").map { it.trim() }
                                .filter { it.isNotBlank() && !it.equals(rawName, ignoreCase = true) }
                                .take(3).joinToString(", ")
                            list.add(PlaceSuggestion(rawName, sub, lat, lon, haversineKm(currentLat, currentLon, lat, lon)))
                        }
                    }
                    Unit
                }
            } catch (_: Exception) {}
            list
        }

        // Parallel Source 4: ArcGIS Direct POI & Address Candidates biased to car's live location (catches local shops/landmarks)
        val arcgisDirectDeferred = async(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val url = "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/findAddressCandidates" +
                    "?SingleLine=$encoded&countryCode=IND&location=$biasLon,$biasLat&langCode=EN&maxLocations=8&outFields=PlaceName,Place_addr,City,Region&f=json"
                val req = Request.Builder().url(url).header("User-Agent", ua).build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                respObj.use { resp ->
                    if (resp.isSuccessful) {
                        val cands = JSONObject(resp.body?.string().orEmpty()).optJSONArray("candidates")
                        if (cands != null) {
                            for (i in 0 until cands.length()) {
                                val c = cands.optJSONObject(i) ?: continue
                                val loc = c.optJSONObject("location") ?: continue
                                val lat = loc.optDouble("y", Double.NaN)
                                val lon = loc.optDouble("x", Double.NaN)
                                if (lat.isNaN() || lon.isNaN()) continue
                                val attrs = c.optJSONObject("attributes")
                                val addr = stripDiacritics(c.optString("address")).removeSuffix(", IND").trim()
                                val pName = stripDiacritics(attrs?.optString("PlaceName").orEmpty()).trim()
                                val name = pName.ifBlank { addr.substringBefore(",").trim() }.ifBlank { query }
                                val sub = stripDiacritics(attrs?.optString("Place_addr").orEmpty()).trim()
                                    .ifBlank { addr.substringAfter(",", "").trim() }
                                list.add(PlaceSuggestion(name, sub, lat, lon, haversineKm(currentLat, currentLon, lat, lon)))
                            }
                        }
                    }
                    Unit
                }
            } catch (_: Exception) {}
            list
        }

        // Parallel Source 5: Google Maps public map search endpoint (best Indian local POIs, shops, colonies & sectors)
        val googleMapsDeferred = async(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val pb = "!2i10!4m12!1m3!1d15000!2d$biasLon!3d$biasLat!2m3!1f0!2f0!3f0!3m2!1i1024!2i768!4f13.1!7i10!10b1"
                val url = "https://www.google.com/s?tbm=map&gs_ri=maps&suggest=p&authuser=0&hl=en&gl=in&q=$encoded&pb=$pb"
                val req = Request.Builder().url(url).header("User-Agent", ua).header("Accept-Language", "en-IN,en;q=0.9").build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.fastProbeClient, req)
                respObj.use { resp ->
                    if (resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        val cleaned = raw.removePrefix(")]}'").trim()
                        fun unwrapJsonText(v: Any?): String {
                            return when (v) {
                                null, org.json.JSONObject.NULL -> ""
                                is String -> v
                                is org.json.JSONArray -> if (v.length() > 0) unwrapJsonText(v.opt(0)) else ""
                                else -> ""
                            }
                        }
                        if (cleaned.startsWith("[")) {
                            val rootArr = org.json.JSONArray(cleaned)
                            val group = rootArr.optJSONArray(0)?.optJSONArray(1)
                            if (group != null) {
                                for (i in 0 until minOf(group.length(), 8)) {
                                    val entry = group.optJSONArray(i) ?: continue
                                    val meta = entry.optJSONArray(22) ?: continue
                                    val fullText = stripDiacritics(unwrapJsonText(meta.opt(0))).trim()
                                    val shortTitle = stripDiacritics(unwrapJsonText(meta.opt(1))).trim()
                                    val rawName = if (shortTitle.isNotBlank()) shortTitle else fullText.substringBefore(",").trim()
                                    if (rawName.isBlank() || rawName.startsWith("[")) continue
                                    val rawSub = when {
                                        fullText.isNotBlank() && fullText.startsWith(rawName, ignoreCase = true) ->
                                            fullText.drop(rawName.length).trimStart(',', ' ', '-', '•').trim()
                                        fullText.isNotBlank() && !fullText.equals(rawName, ignoreCase = true) -> fullText
                                        else -> ""
                                    }
                                    val coordArr = meta.optJSONArray(11)
                                    val lat = coordArr?.optDouble(2, Double.NaN) ?: Double.NaN
                                    val lon = coordArr?.optDouble(3, Double.NaN) ?: Double.NaN
                                    if (!lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                                        list.add(PlaceSuggestion(rawName, rawSub, lat, lon, haversineKm(currentLat, currentLon, lat, lon)))
                                    }
                                }
                            }
                        }
                    }
                    Unit
                }
            } catch (_: Exception) {}
            list
        }

        // Official Google Places API (New) — minimal Pro field mask (displayName, formattedAddress, location)
        val officialGooglePlacesDeferred = async(Dispatchers.IO) {
            val list = mutableListOf<PlaceSuggestion>()
            try {
                val ctx = context ?: return@async list
                if (AppConfig.getNavApiProvider(ctx) != "google") return@async list
                val gKey = AppConfig.getGoogleMapsApiKey(ctx)
                if (gKey.isBlank()) return@async list
                val bodyJson = JSONObject().apply {
                    put("textQuery", query)
                    put("languageCode", "en")
                    put("regionCode", "IN")
                    put("maxResultCount", minOf(limit, 8))
                    put("locationBias", JSONObject().apply {
                        put("circle", JSONObject().apply {
                            put("center", JSONObject().apply {
                                put("latitude", biasLat)
                                put("longitude", biasLon)
                            })
                            put("radius", 30000.0)
                        })
                    })
                }.toString()
                val req = Request.Builder()
                    .url("https://places.googleapis.com/v1/places:searchText")
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("X-Goog-Api-Key", gKey)
                    .header("X-Goog-FieldMask", "places.displayName,places.formattedAddress,places.location")
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                respObj.use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("places")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                val loc = item.optJSONObject("location") ?: continue
                                val lat = loc.optDouble("latitude", Double.NaN)
                                val lon = loc.optDouble("longitude", Double.NaN)
                                if (lat.isNaN() || lon.isNaN()) continue
                                val name = item.optJSONObject("displayName")?.optString("text").orEmpty().trim()
                                val addr = item.optString("formattedAddress").trim()
                                if (name.isBlank()) continue
                                list.add(PlaceSuggestion(name, addr, lat, lon, haversineKm(currentLat, currentLon, lat, lon)))
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            list
        }

        val allRaw = officialGooglePlacesDeferred.await() + googleMapsDeferred.await() + arcgisSuggestDeferred.await() + arcgisDirectDeferred.await() + photonDeferred.await() + nominatimDeferred.await()

        val genericWords = setOf("sector", "sec", "road", "rd", "phase", "block", "nagar", "colony", "street", "st", "lane", "near", "main", "marg", "chowk", "india", "new", "east", "west", "north", "south")
        val qTokens = foldAscii(query).split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        val anchorTokens = qTokens.filter { it.length >= 4 && it !in genericWords }

        fun relevanceScore(item: PlaceSuggestion): Double {
            val hay = foldAscii("${item.name} ${item.subtitle}")
            val nameFold = foldAscii(item.name)
            val hayWords = hay.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }.toSet()
            var score = 0.0
            for (tok in qTokens) {
                val isAnchor = tok in anchorTokens
                val w = if (isAnchor) 300.0 else 95.0
                when {
                    tok in hayWords -> score += w
                    hay.contains(tok) -> score += w * 0.65
                }
                if (nameFold.startsWith(tok)) score += if (isAnchor) 120.0 else 45.0
            }
            val localBonus = when {
                item.distKm <= 5.0 -> 95.0
                item.distKm <= 15.0 -> 55.0
                item.distKm <= 40.0 -> 25.0
                else -> 0.0
            }
            val distPenalty = kotlin.math.ln(item.distKm.coerceAtLeast(0.5) + 1.0) * 24.0
            return score + localBonus - distPenalty
        }

        val anchorMatched = if (anchorTokens.isNotEmpty()) {
            allRaw.filter { item ->
                val hay = foldAscii("${item.name} ${item.subtitle}")
                anchorTokens.any { hay.contains(it) }
            }
        } else emptyList()

        val basePool = if (anchorMatched.isNotEmpty()) anchorMatched else allRaw
        // Filter out far-away international hits (> 400 km) whenever local results within 250 km exist
        val localHits = basePool.filter { it.distKm <= 250.0 }
        val pool = if (localHits.isNotEmpty()) localHits else basePool
        val ranked = pool.sortedByDescending { relevanceScore(it) }

        val deduped = mutableListOf<PlaceSuggestion>()
        for (item in ranked) {
            val isDup = deduped.any { existing ->
                haversineKm(existing.lat, existing.lon, item.lat, item.lon) < 0.25 &&
                    foldAscii(existing.name).take(12) == foldAscii(item.name).take(12)
            }
            if (!isDup) deduped.add(item)
            if (deduped.size >= limit) break
        }
        deduped
    }

    private fun renderPlaceSuggestions(items: List<PlaceSuggestion>, includeQuickShortcuts: Boolean = false) {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        searchSuggestionsBox.removeAllViews()
        searchSuggestionsBox.background = AppConfig.floatingSurfaceBg(ctx, p, 16)
        if (::mapRightRail.isInitialized) mapRightRail.visibility = View.INVISIBLE
        searchSuggestionsBox.setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 6, false))

        if (includeQuickShortcuts) {
            val quickBar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun makeQuickChip(iconRes: Int, label: String, onTap: () -> Unit, onLongTap: (() -> Unit)? = null): LinearLayout {
                return LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
                    setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 7, false))
                    addView(ImageView(ctx).apply {
                        setImageResource(iconRes)
                        setColorFilter(p.textPrimary)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    }, LinearLayout.LayoutParams(AppConfig.dp(ctx, 16, false), AppConfig.dp(ctx, 16, false)).apply {
                        marginEnd = AppConfig.dp(ctx, 6, false)
                    })
                    addView(TextView(ctx).apply {
                        text = label
                        setTextColor(p.textPrimary)
                        textSize = AppConfig.sp(ctx, 12f)
                        typeface = tfBold
                        maxLines = 1
                    })
                    setOnClickListener {
                        searchSuggestionsBox.isVisible = false
                        if (::mapRightRail.isInitialized) mapRightRail.visibility = View.VISIBLE
                        hideKeyboard(searchInput)
                        onTap()
                    }
                    if (onLongTap != null) {
                        setOnLongClickListener {
                            searchSuggestionsBox.isVisible = false
                            hideKeyboard(searchInput)
                            onLongTap()
                            true
                        }
                    }
                }
            }
            val gap = AppConfig.dp(ctx, 6, false)
            quickBar.addView(
                makeQuickChip(
                    R.drawable.ic_home, "Home",
                    onTap = { searchAndPreview(AppConfig.getSavedPlace(ctx, "home", "Gaur City 2, Greater Noida")) },
                    onLongTap = { showSavePlaceDialog("home", "Home") }
                ),
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap }
            )
            quickBar.addView(
                makeQuickChip(
                    R.drawable.ic_work, "Work",
                    onTap = { searchAndPreview(AppConfig.getSavedPlace(ctx, "work", "Noida Sector 62")) },
                    onLongTap = { showSavePlaceDialog("work", "Work") }
                ),
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap }
            )
            quickBar.addView(
                makeQuickChip(
                    R.drawable.ic_fuel, "CNG",
                    onTap = { openNearbyCngFinder() }
                ),
                LinearLayout.LayoutParams(0, -2, 1f)
            )
            searchSuggestionsBox.addView(quickBar, LinearLayout.LayoutParams(-1, -2).apply {
                if (items.isNotEmpty()) bottomMargin = AppConfig.dp(ctx, 4, false)
            })
        }

        items.forEach { item ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 7, false))
                setOnClickListener {
                    suppressSearchWatch = true
                    searchInput.setText(item.name)
                    suppressSearchWatch = false
                    searchSuggestionsBox.isVisible = false
                    if (::mapRightRail.isInitialized) mapRightRail.visibility = View.VISIBLE
                    hideKeyboard(searchInput)
                    AppConfig.addRecentPlace(ctx, RecentPlace(item.name, item.subtitle, item.lat, item.lon))
                    previewRouteToPoint(MapPt(item.lat, item.lon), item.name, item.subtitle)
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
                val shortSub = item.subtitle.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals(item.name, ignoreCase = true) }
                    .take(2)
                    .joinToString(", ")
                if (shortSub.isNotBlank()) {
                    val sub = TextView(ctx).apply {
                        text = shortSub
                        setTextColor(p.textSecondary)
                        textSize = AppConfig.sp(ctx, 11f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    row.addView(sub)
                }
            }
            searchSuggestionsBox.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        searchSuggestionsBox.isVisible = true
    }

    private fun hideKeyboard(v: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    private fun makeIconBtn(ctx: Context, resId: Int, desc: String, onClick: () -> Unit): ImageButton {
        return ImageButton(ctx).apply {
            VektorIcons.set(this, resId)
            contentDescription = desc
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = AppConfig.dp(ctx, 8, false)
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onClick() }
        }
    }

    private fun searchAndPreview(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return

        val coordMatch = Regex("^(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)$").find(query)
        if (coordMatch != null) {
            activeStops.clear()
            previewRouteToPoint(MapPt(coordMatch.groupValues[1].toDouble(), coordMatch.groupValues[2].toDouble()), "Saved Location", query)
            return
        }

        previewCard.isVisible = true
        syncRightRailOverlayVisibility()
        previewTitle.text = "Searching: $query..."
        previewMeta.text = "Finding closest match..."
        btnStartNav.isEnabled = false

        lifecycleScope.launch {
            val photon = fetchPlacesNearPoint(query, currentLat, currentLon, limit = 5)
            if (photon.isNotEmpty()) {
                val best = photon.first()
                AppConfig.addRecentPlace(requireContext(), RecentPlace(best.name, best.subtitle, best.lat, best.lon))
                activeStops.clear()
                previewRouteToPoint(MapPt(best.lat, best.lon), best.name, best.subtitle)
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
                        val pt = MapPt(obj.getDouble("lat"), obj.getDouble("lon"))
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

    private fun buildRouteGeoJson(segments: List<Pair<List<MapPt>, Int>>): String {
        val features = JSONArray()
        if (previewRoutes.size > 1) {
            previewRoutes.forEachIndexed { idx, alt ->
                if (idx != selectedRouteIndex && alt.points.size >= 2) {
                    val altCoords = JSONArray()
                    for (pt in alt.points) {
                        altCoords.put(JSONArray().apply { put(pt.longitude); put(pt.latitude) })
                    }
                    features.put(JSONObject().apply {
                        put("type", "Feature")
                        put("properties", JSONObject().apply {
                            put("color", "#64748B")
                            put("opacity", 0.42)
                            put("isAlt", true)
                        })
                        put("geometry", JSONObject().apply {
                            put("type", "LineString")
                            put("coordinates", altCoords)
                        })
                    })
                }
            }
        }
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
                put("properties", JSONObject().apply {
                    put("color", hex)
                    put("opacity", 1.0)
                    put("isAlt", false)
                })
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

    private fun pushRouteToMap(segments: List<Pair<List<MapPt>, Int>>) {
        liteNavView?.updateRouteTrafficSegments(segments.map { (pts, col) -> pts.map { it.latitude to it.longitude } to col })
        val wv = webMapView ?: return
        val json = buildRouteGeoJson(segments)
        lastTrafficRouteGeoJson = json
        wv.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($json);", null)
    }

    private fun computeBounds(pts: List<MapPt>): DoubleArray {
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        for (p in pts) {
            if (p.longitude < minLon) minLon = p.longitude
            if (p.longitude > maxLon) maxLon = p.longitude
            if (p.latitude < minLat) minLat = p.latitude
            if (p.latitude > maxLat) maxLat = p.latitude
        }
        return doubleArrayOf(minLon, minLat, maxLon, maxLat)
    }

    private suspend fun sampleRouteTrafficColors(points: List<MapPt>): List<Pair<List<MapPt>, Int>> =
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
                                r > 92 && g < 78 && b < 78 && (r - g) >= 40 -> 3
                                r > 175 && g in 72..156 && b < 95 && (r - g) >= 46 -> 2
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

                val out = mutableListOf<Pair<List<MapPt>, Int>>()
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

    fun onNavProviderChanged(providerLabel: String) {
        if (!isAdded) return
        Toast.makeText(requireContext(), "Routing Engine: $providerLabel", Toast.LENGTH_SHORT).show()
        val r = pendingRoute
        if (r != null) {
            previewRouteToPoint(r.destPoint, r.destName, r.destSubtitle, autoResumeNav = isNavigating)
        }
    }

    private fun refreshActiveRouteTrafficOverlay(route: ActiveRouteData) {
        routeTrafficJob?.cancel()
        routeTrafficJob = lifecycleScope.launch {
            val segments = sampleRouteTrafficColors(route.points)
            if (!isAdded || pendingRoute !== route) return@launch
            lastTrafficSegments = segments
            pushRouteToMap(segments)
            updateTrafficDelayPill(MapPt(currentLat, currentLon))
        }
    }

    private fun updateTrafficDelayPill(curPt: MapPt) {
        if (!isAdded || !::trafficDelayPill.isInitialized) return
        if (!AppConfig.isTrafficDelayPillEnabled(requireContext()) || !isNavigating || lastTrafficSegments.isEmpty()) {
            trafficDelayPill.isVisible = false
            return
        }
        val blue = 0xFF1A73E8.toInt()
        val yellow = 0xFFFACC15.toInt()
        val orange = 0xFFF97316.toInt()
        val red = 0xFFDC2626.toInt()

        // Locate closest segment & point index to car's current GPS position
        var bestSeg = 0
        var bestPt = 0
        var bestDistKm = Double.MAX_VALUE
        lastTrafficSegments.forEachIndexed { sIdx, (pts, _) ->
            pts.forEachIndexed { pIdx, pt ->
                val d = haversineKm(curPt.latitude, curPt.longitude, pt.latitude, pt.longitude)
                if (d < bestDistKm) {
                    bestDistKm = d
                    bestSeg = sIdx
                    bestPt = pIdx
                }
            }
        }
        if (bestDistKm > 0.6) {
            trafficDelayPill.isVisible = false
            return
        }

        fun segLenKm(pts: List<MapPt>, startIdx: Int): Double {
            var km = 0.0
            for (i in startIdx until pts.lastIndex) {
                km += haversineKm(pts[i].latitude, pts[i].longitude, pts[i + 1].latitude, pts[i + 1].longitude)
            }
            return km
        }

        // Scan forward from current position to find current or upcoming traffic jam (<= 1.5 km ahead)
        var distBeforeJamKm = 0.0
        var jamStartSeg = -1
        for (sIdx in bestSeg until lastTrafficSegments.size) {
            val (pts, col) = lastTrafficSegments[sIdx]
            val startP = if (sIdx == bestSeg) bestPt else 0
            if (col != blue) {
                jamStartSeg = sIdx
                break
            }
            distBeforeJamKm += segLenKm(pts, startP)
            if (distBeforeJamKm > 1.5) break
        }
        if (jamStartSeg < 0) {
            trafficDelayPill.isVisible = false
            return
        }

        // Sum contiguous jammed stretch (Yellow / Orange / Red) and estimate clear time
        var jamKm = 0.0
        var jamMinutes = 0.0
        var worstCol = yellow
        val insideJam = (jamStartSeg == bestSeg && distBeforeJamKm < 0.08)
        for (sIdx in jamStartSeg until lastTrafficSegments.size) {
            val (pts, col) = lastTrafficSegments[sIdx]
            if (col == blue) break
            val startP = if (sIdx == bestSeg) bestPt else 0
            val dKm = segLenKm(pts, startP)
            jamKm += dKm
            val bandSpeedKmh = when (col) {
                red -> { worstCol = red; 6.0 }
                orange -> { if (worstCol != red) worstCol = orange; 12.0 }
                else -> 22.0
            }
            val effSpeed = if (insideJam && currentSpeedKmh in 2..28) {
                (bandSpeedKmh * 0.60) + (currentSpeedKmh.toDouble() * 0.40)
            } else bandSpeedKmh
            jamMinutes += (dKm / effSpeed.coerceAtLeast(3.0)) * 60.0
        }

        if (jamKm < 0.08) {
            trafficDelayPill.isVisible = false
            return
        }
        val estMin = jamMinutes.roundToInt().coerceAtLeast(1)
        val distStr = if (jamKm >= 1.0) String.format(Locale.US, "%.1f km", jamKm) else "${(jamKm * 1000).roundToInt()} m"
        val sevLabel = when (worstCol) {
            red -> "Heavy Jam"
            orange -> "Slow Traffic"
            else -> "Traffic"
        }
        val pillBg = when (worstCol) {
            red -> 0xE6B91C1C.toInt()
            orange -> 0xE6C2410C.toInt()
            else -> 0xE6A16207.toInt()
        }
        trafficDelayPill.text = if (insideJam) {
            "$sevLabel • ~${estMin} min to clear ($distStr)"
        } else {
            val aheadStr = if (distBeforeJamKm >= 1.0) String.format(Locale.US, "%.1f km", distBeforeJamKm) else "${((distBeforeJamKm * 1000) / 50.0).roundToInt() * 50} m"
            "$sevLabel in $aheadStr • ~${estMin} min ($distStr)"
        }
        trafficDelayPill.background = AppConfig.roundedBg(requireContext(), pillBg, 14, 0x33FFFFFF)
        trafficDelayPill.isVisible = true
    }

    private fun startRouteTrafficAutoRefresh() {
        routeTrafficRefreshJob?.cancel()
        routeTrafficRefreshJob = lifecycleScope.launch {
            while (isActive && isNavigating) {
                val sec = context?.let { AppConfig.getTrafficRefreshSec(it) } ?: 10
                delay(sec * 1000L)
                val r = pendingRoute ?: break
                refreshActiveRouteTrafficOverlay(r)
            }
        }
    }

    private fun renderActiveRouteOnMap() {
        val routes = previewRoutes
        if (routes.isEmpty()) return
        val active = routes[selectedRouteIndex.coerceIn(0, routes.lastIndex)]
        val nextPt = active.steps.getOrNull(activeStepIdx)?.point
        val alts = routes.filterIndexed { idx, _ -> idx != selectedRouteIndex }.map { r -> r.points.map { it.latitude to it.longitude } }
        liteNavView?.updateAlternateRoutes(alts)
        liteNavView?.updateRoute(active.points.map { it.latitude to it.longitude }, nextPt?.let { it.latitude to it.longitude }, active.destPoint.latitude to active.destPoint.longitude, active.destName)
        if (!isNavigating) {
            fitLiteRouteOverviewSafe()
        } else if (isOverviewMode) {
            fitLiteRouteOverviewSafe()
        }
        val initialSegments = listOf(active.points to 0xFF1A73E8.toInt())
        pushRouteToMap(initialSegments)
        refreshActiveRouteTrafficOverlay(active)
    }

    private fun cleanRouteSubtitle(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.split("•", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("Recent", ignoreCase = true) }
            .distinct()
            .take(2)
            .joinToString(" • ")
    }

    private fun rebuildRouteOptionChips() {
        if (!isAdded || !::routeOptionsRow.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tfReg = AppConfig.getTypeface(ctx, extraBold = false)
        routeOptionsRow.removeAllViews()

        if (previewRoutes.size <= 1) {
            routeOptionsScroll.isVisible = false
            return
        }
        val shown = previewRoutes.take(3)
        val fastestMin = shown.minOf { it.totalDurMin }
        shown.forEachIndexed { idx, r ->
            val selected = (idx == selectedRouteIndex)
            val deltaMin = r.totalDurMin - fastestMin
            val tag = when {
                idx == 0 -> "Fastest"
                deltaMin > 0 -> "+${deltaMin}m"
                else -> "Alt ${idx + 1}"
            }
            val tollLabel = when {
                r.tollCount > 0 && r.estTollInr > 0 -> "Toll ~₹${r.estTollInr}"
                r.tollCount > 0 -> "${r.tollCount} Toll${if (r.tollCount > 1) "s" else ""}"
                else -> "No Tolls"
            }
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = AppConfig.roundedBg(ctx, if (selected) p.surface else p.surfaceContainer, 12, if (selected) p.primary else p.outline)
                setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 5, false))
                isClickable = true
                isFocusable = true
                setOnClickListener { selectPreviewRoute(idx) }
            }
            val topLine = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvTime = TextView(ctx).apply {
                text = "${r.totalDurMin} min"
                textSize = AppConfig.sp(ctx, 12f)
                includeFontPadding = false
                VektorTokens.applyTabularDigits(this)
                typeface = tfBold
                setTextColor(p.textPrimary)
            }
            val tvTag = TextView(ctx).apply {
                text = " • $tag"
                textSize = AppConfig.sp(ctx, 10f)
                includeFontPadding = false
                typeface = tfBold
                setTextColor(if (selected) p.primary else p.textSecondary)
            }
            topLine.addView(tvTime)
            topLine.addView(tvTag)

            val shortToll = when {
                r.tollCount > 0 && r.estTollInr > 0 -> "₹${r.estTollInr}"
                r.tollCount > 0 -> "${r.tollCount} Toll"
                else -> "Free"
            }
            val tvDistToll = TextView(ctx).apply {
                text = "${String.format(Locale.US, "%.0f", r.totalDistKm)} km • $shortToll"
                textSize = AppConfig.sp(ctx, 10.5f)
                includeFontPadding = false
                VektorTokens.applyTabularDigits(this)
                typeface = tfReg
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (r.tollCount > 0 && selected) p.primary else p.textSecondary)
            }
            box.addView(topLine)
            box.addView(tvDistToll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 2, false) })

            routeOptionsRow.addView(box, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 8, false)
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
        val tollInfo = when {
            route.tollCount > 0 && route.estTollInr > 0 -> " • ₹${route.estTollInr}"
            route.tollCount > 0 -> " • ${route.tollCount} Toll"
            else -> " • Free"
        }
        if (previewRoutes.size >= 2) {
            previewMeta.isVisible = false
        } else {
            previewMeta.isVisible = true
            previewMeta.text = "${route.totalDurMin} min • ${String.format(Locale.US, "%.1f", route.totalDistKm)} km$tollInfo"
        }
        rebuildRouteOptionChips()
        renderActiveRouteOnMap()
        if (::previewCard.isInitialized) {
            previewCard.post { if (isAdded && previewCard.isVisible) fitLiteRouteOverviewSafe() }
        }
        lastBroadcastEtaMin = route.totalDurMin
        (activity as? MainActivity)?.updateNavigationEta(route.totalDurMin, route.destName)
    }

    fun dismissSearchOverlaysIfOutside(rawX: Float, rawY: Float) {
        if (!isAdded) return
        fun inside(v: View?): Boolean {
            if (v == null || !v.isVisible) return false
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return rawX >= loc[0] && rawX <= loc[0] + v.width && rawY >= loc[1] && rawY <= loc[1] + v.height
        }
        val inSearch = (::searchBar.isInitialized && inside(searchBar)) ||
            (::searchSuggestionsBox.isInitialized && inside(searchSuggestionsBox))
        if (!inSearch && ::searchSuggestionsBox.isInitialized && searchSuggestionsBox.isVisible) {
            searchSuggestionsBox.isVisible = false
            if (::mapRightRail.isInitialized) mapRightRail.visibility = View.VISIBLE
            if (::searchInput.isInitialized) hideKeyboard(searchInput)
        }
    }

    private fun updateOriginPillUi() {
        if (!isAdded || !::btnOriginPill.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val label = customOriginName?.takeIf { it.isNotBlank() } ?: "GPS"
        btnOriginPill.text = "From: $label"
        btnOriginPill.setTextColor(p.textPrimary)
        btnOriginPill.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        if (::btnSwapOriginDest.isInitialized) {
            btnSwapOriginDest.setTextColor(p.textPrimary)
            btnSwapOriginDest.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
        }
    }

    private var offlineAreaOverlay: FrameLayout? = null
    private var offlineDownloadJob: Job? = null

    fun openOfflineMapDownloaderOverlay() {
        if (!isAdded) return
        val ctx = requireContext()
        val rootView = view as? ViewGroup ?: return
        offlineAreaOverlay?.let { rootView.removeView(it) }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val ov = FrameLayout(ctx).apply {
            isClickable = false
            isFocusable = false
        }

        // Translucent Rectangular Selection Box in center (pan/zoom map behind it!)
        val rectBox = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(0x1A38BDF8)
                setStroke(AppConfig.dp(ctx, 3, false), 0xFF38BDF8.toInt(), AppConfig.dp(ctx, 10, false).toFloat(), AppConfig.dp(ctx, 6, false).toFloat())
                cornerRadius = AppConfig.dp(ctx, 14, false).toFloat()
            }
        }
        ov.addView(rectBox, FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.36f).toInt().coerceAtLeast(220),
            (resources.displayMetrics.heightPixels * 0.44f).toInt().coerceAtLeast(180),
            Gravity.CENTER
        ).apply { bottomMargin = AppConfig.dp(ctx, 36, false) })

        // Bottom control bar with storage estimate & Download button
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.floatingSurfaceBg(ctx, p, 16)
            val pad = AppConfig.dp(ctx, 12, false)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }
        val infoTv = TextView(ctx).apply {
            text = "Pan/zoom map to frame area • Free Storage: ${OfflineMapManager.formatBytes(OfflineMapManager.getFreeBytes(ctx))}"
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            setPadding(0, 0, 0, AppConfig.dp(ctx, 8, false))
        }
        val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnEst = Button(ctx).apply {
            text = "Estimate Size"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
        }
        val btnDownload = Button(ctx).apply {
            text = "Download Area"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, 0xFF10B981.toInt(), 12)
            setTextColor(Color.WHITE)
        }
        val btnClose = Button(ctx).apply {
            text = "Close"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setOnClickListener {
                offlineDownloadJob?.cancel()
                rootView.removeView(ov)
                offlineAreaOverlay = null
                isPickingOfflineArea = false
                userExploringMap = false
                webMapView?.evaluateJavascript("window.setAreaSelectionMode && window.setAreaSelectionMode(false);", null)
            }
        }
        fun fetchBounds(onReady: (Double, Double, Double, Double) -> Unit) {
            webMapView?.evaluateJavascript("window.getMapBoundsCoords ? window.getMapBoundsCoords() : '';") { raw ->
                val parts = raw.orEmpty().trim('"').split(",").mapNotNull { it.trim().toDoubleOrNull() }
                if (parts.size == 4) onReady(parts[0], parts[1], parts[2], parts[3])
                else onReady(currentLat - 0.08, currentLon - 0.10, currentLat + 0.08, currentLon + 0.10)
            }
        }
        btnEst.setOnClickListener {
            fetchBounds { s, w, n, e ->
                val count = OfflineMapManager.estimateTileCount(s, w, n, e, 11, 15).coerceAtMost(1600)
                val est = OfflineMapManager.formatBytes(OfflineMapManager.estimateBytes(count))
                val free = OfflineMapManager.formatBytes(OfflineMapManager.getFreeBytes(ctx))
                infoTv.text = "Selected Area: ~$count tiles (~$est) • Free Storage: $free"
            }
        }
        btnDownload.setOnClickListener {
            fetchBounds { s, w, n, e ->
                btnDownload.isEnabled = false
                btnEst.isEnabled = false
                offlineDownloadJob?.cancel()
                offlineDownloadJob = lifecycleScope.launch {
                    val reg = OfflineMapManager.downloadRegion(
                        ctx = ctx,
                        name = "Area ${String.format(Locale.US, "%.2f,%.2f", (s + n) * 0.5, (w + e) * 0.5)}",
                        minLat = s, minLon = w, maxLat = n, maxLon = e,
                        minZ = 11, maxZ = 15
                    ) { done, total ->
                        activity?.runOnUiThread {
                            infoTv.text = "Downloading offline map: $done / $total tiles..."
                        }
                    }
                    if (!isAdded) return@launch
                    btnDownload.isEnabled = true
                    btnEst.isEnabled = true
                    if (reg != null) {
                        infoTv.text = "Downloaded ${reg.tileCount} tiles (${OfflineMapManager.formatBytes(reg.sizeBytes)}) • Ready Offline!"
                        Toast.makeText(ctx, "Offline map area saved!", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        btnRow.addView(btnEst, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
        btnRow.addView(btnDownload, LinearLayout.LayoutParams(0, -2, 1.2f).apply { marginEnd = 6 })
        btnRow.addView(btnClose, LinearLayout.LayoutParams(-2, -2))
        bar.addView(infoTv)
        bar.addView(btnRow)
        ov.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            val m = AppConfig.dp(ctx, 12, false)
            setMargins(m, 0, m, m)
        })

        offlineAreaOverlay = ov
        rootView.addView(ov, ViewGroup.LayoutParams(-1, -1))
        btnEst.performClick()
    }

    private fun confirmOriginPinFromMap() {
        isPickingOriginPin = false
        liteNavView?.setAutoRecenterBlocked(false)
        if (::pinPickerOverlay.isInitialized) pinPickerOverlay.isVisible = false
        syncRightRailOverlayVisibility()
        val center = liteNavView?.currentViewCenterPair()
        val lat = center?.first?.takeIf { it.isFinite() } ?: currentLat
        val lon = center?.second?.takeIf { it.isFinite() } ?: currentLon
        customOriginPt = MapPt(lat, lon)
        customOriginName = String.format(Locale.US, "Pinned (%.4f, %.4f)", lat, lon)
        updateOriginPillUi()
        if (pendingRoute != null) {
            previewCard.isVisible = true
            pendingRoute?.let { previewRouteToPoint(it.destPoint, it.destName, it.destSubtitle) }
        }
    }

    private fun swapOriginAndDestination() {
        val curRoute = pendingRoute ?: return
        if (isNavigating) {
            isNavigating = false
        navSearchExpanded = false
        syncNavSearchCollapseState()
            navBannerCard.isVisible = false
            btnAddStopNav.isVisible = false
        }
        val oldOriginPt = customOriginPt ?: MapPt(currentLat, currentLon)
        val oldOriginName = customOriginName ?: "Current Location"
        customOriginPt = curRoute.destPoint
        customOriginName = curRoute.destName
        updateOriginPillUi()
        previewRouteToPoint(oldOriginPt, oldOriginName, "", autoResumeNav = false)
    }

    private fun syncRightRailOverlayVisibility() {
        if (!::mapRightRailOuterRef.isInitialized) return
        val blocked = (::previewCard.isInitialized && previewCard.isVisible) ||
            (::addStopPanel.isInitialized && addStopPanel.isVisible)
        if (blocked && railExpandedInSimpleMode) {
            railExpandedInSimpleMode = false
            autoRelockHandler.removeCallbacks(railAutoCollapseRunnable)
        }
        mapRightRailOuterRef.isVisible = !blocked
    }

    private fun toggleInlineOriginPicker() {
        if (!isAdded || !::inlineOriginPanel.isInitialized) return
        val opening = !inlineOriginPanel.isVisible
        if (!opening) {
            hideKeyboard(inlineOriginInput)
            inlineOriginPanel.isVisible = false
            previewCard.post { if (isAdded && previewCard.isVisible) fitLiteRouteOverviewSafe() }
            return
        }
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        inlineOriginPanel.background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
        inlineOriginPanel.removeAllViews()
        inlineOriginResults.removeAllViews()

        val quickRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnGps = Button(ctx).apply {
            text = "GPS"
            isAllCaps = false
            minHeight = 0; minimumHeight = 0; includeFontPadding = false; gravity = Gravity.CENTER
            setPadding(AppConfig.dp(ctx, 8, false), 0, AppConfig.dp(ctx, 8, false), 0)
            typeface = tfBold
            textSize = AppConfig.sp(ctx, 11.5f)
            background = AppConfig.roundedBg(ctx, p.primary, 999)
            setTextColor(p.onPrimary)
            setOnClickListener {
                customOriginPt = null
                customOriginName = null
                updateOriginPillUi()
                inlineOriginPanel.isVisible = false
                hideKeyboard(inlineOriginInput)
                pendingRoute?.let { previewRouteToPoint(it.destPoint, it.destName, it.destSubtitle) }
            }
        }
        val btnPin = Button(ctx).apply {
            text = "Pin Map"
            isAllCaps = false
            minHeight = 0; minimumHeight = 0; includeFontPadding = false; gravity = Gravity.CENTER
            setPadding(AppConfig.dp(ctx, 8, false), 0, AppConfig.dp(ctx, 8, false), 0)
            typeface = tfBold
            textSize = AppConfig.sp(ctx, 11.5f)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
            setTextColor(p.textPrimary)
            setOnClickListener {
                inlineOriginPanel.isVisible = false
                isPickingOriginPin = true
                userExploringMap = true
                liteNavView?.setAutoRecenterBlocked(true)
                autoRelockHandler.removeCallbacks(clearExploreRunnable)
                webMapView?.evaluateJavascript("window.setAreaSelectionMode && window.setAreaSelectionMode(true);", null)
                if (::pinPickerOverlay.isInitialized) pinPickerOverlay.isVisible = true
                previewCard.isVisible = false
                syncRightRailOverlayVisibility()
            }
        }
        val btnCloseInline = Button(ctx).apply {
            text = "✕"
            isAllCaps = false
            minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0; includeFontPadding = false; gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            typeface = tfBold
            textSize = AppConfig.sp(ctx, 11.5f)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
            setTextColor(p.textSecondary)
            setOnClickListener {
                hideKeyboard(inlineOriginInput)
                inlineOriginPanel.isVisible = false
                previewCard.post { if (isAdded && previewCard.isVisible) fitLiteRouteOverviewSafe() }
            }
        }
        val qH = AppConfig.dp(ctx, 34, true)
        quickRow.addView(btnGps, LinearLayout.LayoutParams(0, qH, 1f).apply { marginEnd = AppConfig.dp(ctx, 5, false) })
        quickRow.addView(btnPin, LinearLayout.LayoutParams(0, qH, 1f).apply { marginEnd = AppConfig.dp(ctx, 5, false) })
        quickRow.addView(btnCloseInline, LinearLayout.LayoutParams(qH, qH))
        inlineOriginPanel.addView(quickRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 5, false) })

        val searchRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        (inlineOriginInput.parent as? ViewGroup)?.removeView(inlineOriginInput)
        inlineOriginInput.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
        inlineOriginInput.setTextColor(p.textPrimary)
        inlineOriginInput.setHintTextColor(p.textSecondary)
        val btnFind = Button(ctx).apply {
            text = "Go"
            isAllCaps = false
            minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0; includeFontPadding = false; gravity = Gravity.CENTER
            typeface = tfBold
            textSize = AppConfig.sp(ctx, 11.5f)
            background = AppConfig.roundedBg(ctx, p.primary, 999)
            setTextColor(p.onPrimary)
            setPadding(AppConfig.dp(ctx, 14, false), 0, AppConfig.dp(ctx, 14, false), 0)
            setOnClickListener {
                hideKeyboard(inlineOriginInput)
                runInlineOriginSearch()
            }
        }
        searchRow.addView(inlineOriginInput, LinearLayout.LayoutParams(0, qH, 1f).apply { marginEnd = AppConfig.dp(ctx, 5, false) })
        searchRow.addView(btnFind, LinearLayout.LayoutParams(-2, qH))
        inlineOriginPanel.addView(searchRow, LinearLayout.LayoutParams(-1, -2))
        (inlineOriginResults.parent as? ViewGroup)?.removeView(inlineOriginResults)
        inlineOriginPanel.addView(inlineOriginResults, LinearLayout.LayoutParams(-1, -2))
        inlineOriginPanel.isVisible = true
        // Smoothly re-fit the active route into the remaining empty space above the expanded preview card!
        previewCard.post { if (isAdded && previewCard.isVisible) fitLiteRouteOverviewSafe() }
    }

    private fun runInlineOriginSearch() {
        val ctx = context ?: return
        val q = inlineOriginInput.text?.toString().orEmpty().trim()
        if (q.length < 2) return
        val p = AppConfig.getPalette(ctx)
        inlineOriginResults.removeAllViews()
        inlineOriginResults.addView(TextView(ctx).apply {
            text = "Searching..."
            setTextColor(p.textSecondary)
            textSize = AppConfig.sp(ctx, 11f)
            setPadding(AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 4, false), 0, 0)
        })
        lifecycleScope.launch {
            val list = fetchPlacesNearPoint(q, currentLat, currentLon, limit = 4)
            if (!isAdded) return@launch
            inlineOriginResults.removeAllViews()
            if (list.isEmpty()) {
                inlineOriginResults.addView(TextView(ctx).apply {
                    text = "No matches"
                    setTextColor(p.textSecondary)
                    textSize = AppConfig.sp(ctx, 11f)
                })
            } else {
                list.forEach { place ->
                    val row = TextView(ctx).apply {
                        text = "${place.name}${if (place.subtitle.isNotBlank()) " • ${place.subtitle}" else ""}"
                        setTextColor(p.textPrimary)
                        textSize = AppConfig.sp(ctx, 11.5f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 6, false))
                        background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10)
                        setOnClickListener {
                            customOriginPt = MapPt(place.lat, place.lon)
                            customOriginName = place.name
                            updateOriginPillUi()
                            inlineOriginPanel.isVisible = false
                            hideKeyboard(inlineOriginInput)
                            pendingRoute?.let { previewRouteToPoint(it.destPoint, it.destName, it.destSubtitle) }
                        }
                    }
                    inlineOriginResults.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })
                }
            }
        }
    }

    private fun showChooseOriginDialog() {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        AppConfig.showMinimalDialog(ctx, "Choose Starting Point", "Default uses your live GPS location", widthFrac = 0.56f) { dlg, body ->
            val btnUseGps = Button(ctx).apply {
                text = "● Use Current Location (GPS)"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.primary, 12)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    customOriginPt = null
                    customOriginName = null
                    updateOriginPillUi()
                    dlg.dismiss()
                    pendingRoute?.let { previewRouteToPoint(it.destPoint, it.destName, it.destSubtitle) }
                }
            }
            val quickOriginRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnPinMap = Button(ctx).apply {
                text = "📍 Pin on Map"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    dlg.dismiss()
                    isPickingOriginPin = true
                    userExploringMap = true
                    autoRelockHandler.removeCallbacks(clearExploreRunnable)
                    webMapView?.evaluateJavascript("window.setAreaSelectionMode && window.setAreaSelectionMode(true);", null)
                    if (::pinPickerOverlay.isInitialized) pinPickerOverlay.isVisible = true
                    previewCard.isVisible = false
                }
            }
            quickOriginRow.addView(btnUseGps, LinearLayout.LayoutParams(0, AppConfig.dp(ctx, 42, false), 1f).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
            quickOriginRow.addView(btnPinMap, LinearLayout.LayoutParams(0, AppConfig.dp(ctx, 42, false), 1f))
            body.addView(quickOriginRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })

            val searchRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val input = EditText(ctx).apply {
                hint = "Search custom starting point..."
                setHintTextColor(p.textSecondary)
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 13f)
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
                setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false))
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            }
            val resultsCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val btnGo = Button(ctx).apply {
                text = "Search"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    val q = input.text?.toString().orEmpty().trim()
                    if (q.length < 2) return@setOnClickListener
                    resultsCol.removeAllViews()
                    val loadingTv = TextView(ctx).apply { text = "Searching..."; setTextColor(p.textSecondary); textSize = AppConfig.sp(ctx, 12f) }
                    resultsCol.addView(loadingTv)
                    lifecycleScope.launch {
                        val list = fetchPlacesNearPoint(q, currentLat, currentLon, limit = 6)
                        if (!isAdded) return@launch
                        resultsCol.removeAllViews()
                        if (list.isEmpty()) {
                            resultsCol.addView(TextView(ctx).apply { text = "No matches found"; setTextColor(p.textSecondary) })
                        } else {
                            list.forEach { place ->
                                val row = TextView(ctx).apply {
                                    text = "${place.name}${if (place.subtitle.isNotBlank()) " — ${place.subtitle}" else ""}"
                                    setTextColor(p.textPrimary)
                                    textSize = AppConfig.sp(ctx, 12.5f)
                                    maxLines = 2
                                    setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 9, false))
                                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 8)
                                    setOnClickListener {
                                        customOriginPt = MapPt(place.lat, place.lon)
                                        customOriginName = place.name
                                        updateOriginPillUi()
                                        dlg.dismiss()
                                        pendingRoute?.let { previewRouteToPoint(it.destPoint, it.destName, it.destSubtitle) }
                                    }
                                }
                                resultsCol.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 5, false) })
                            }
                        }
                    }
                }
            }
            searchRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
            searchRow.addView(btnGo, LinearLayout.LayoutParams(-2, -2))
            body.addView(searchRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 8, false) })
            body.addView(resultsCol, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun isDefaultEmulatorMountainView(lat: Double, lon: Double): Boolean {
        return lat in 37.38..37.46 && lon in -122.14..-122.04
    }

    private fun fetchAccurateIpLocationFallbackIfNeeded() {
        if (ipGeoFetchedOnce) return
        ipGeoFetchedOnce = true
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("https://ipwho.is/")
                    .header("User-Agent", "Vektor/${AppConfig.APP_VERSION}")
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                respObj.use { resp ->
                    if (!resp.isSuccessful) return@launch
                    val json = JSONObject(resp.body?.string().orEmpty())
                    if (!json.optBoolean("success", true)) return@launch
                    val lat = json.optDouble("latitude", Double.NaN)
                    val lon = json.optDouble("longitude", Double.NaN)
                    val city = json.optString("city").ifBlank { "IP Location" }
                    if (lat.isNaN() || lon.isNaN()) return@launch
                    withContext(Dispatchers.Main) {
                        if (!isAdded) return@withContext
                        // Apply IP location if we don't have a real non-Mountain-View GPS fix yet
                        if (isDefaultEmulatorMountainView(currentLat, currentLon) || currentLocSource.contains("Default", ignoreCase = true) || currentLocSource.contains("Last", ignoreCase = true)) {
                            currentLat = lat
                            currentLon = lon
                            currentLocSource = "Live Net ($city)"
                            val (z, p) = computeCameraParams(currentSpeedKmh)
                            webMapView?.evaluateJavascript(
                                "window.resumeChaseCamera && window.resumeChaseCamera($z, $p, $lat, $lon, $currentBearing);",
                                null
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun previewRouteToPoint(destPt: MapPt, destName: String, destSubtitle: String, autoResumeNav: Boolean = false, silentOriginRefresh: Boolean = false) {
        if (!autoResumeNav && !silentOriginRefresh) {
            previewCard.isVisible = true
        syncRightRailOverlayVisibility()
            updateOriginPillUi()
            routeOptionsScroll.isVisible = false
            previewTitle.text = "● To: $destName" 
            previewLoadingRow.isVisible = true
            previewMeta.isVisible = false
            previewMeta.text = "Finding fastest & alternate routes..."
            btnStartNav.isEnabled = false
        }

        routePreviewJob?.cancel()
        routePreviewJob = lifecycleScope.launch {
            val isLiveOrigin = (autoResumeNav && isNavigating) || customOriginPt == null
            liteNavView?.setCustomRouteOrigin(!isLiveOrigin)
            val origin = if (autoResumeNav && isNavigating) MapPt(currentLat, currentLon) else (customOriginPt ?: MapPt(currentLat, currentLon))
            val waypoints = activeStops.map { it.point }
            val useGoogleRoutes = isAdded && AppConfig.getNavApiProvider(requireContext()) == "google" && AppConfig.getGoogleMapsApiKey(requireContext()).isNotBlank()
            val googleRoutes = if (useGoogleRoutes) fetchGoogleRoutesWithSteps(origin, waypoints, destPt, destName, destSubtitle) else emptyList()
            val routes = if (googleRoutes.isNotEmpty()) googleRoutes else fetchOsrmRoutesWithSteps(origin, waypoints, destPt, destName, destSubtitle)
            if (!isAdded) return@launch

            if (routes.isNotEmpty()) {
                previewRoutes = routes
                selectedRouteIndex = 0
                pendingRoute = routes[0]
                routeBuiltOriginLat = origin.latitude
                routeBuiltOriginLon = origin.longitude
                lastPreviewAutoRefreshMs = System.currentTimeMillis()

                if (autoResumeNav && isNavigating) {
                    renderActiveRouteOnMap()
                    activeStepIdx = 0
                    lastSpokenKey = ""
                    updateViaStopBar()
                    updateTurnByTurnProgress(MapPt(currentLat, currentLon))
                } else {
                    previewLoadingRow.isVisible = false
                    previewMeta.isVisible = true
                    btnStartNav.isEnabled = true
                    previewCard.isVisible = true
        syncRightRailOverlayVisibility()
                    selectPreviewRoute(0)
                    if (!silentOriginRefresh) {
                        val allPts = routes.flatMap { it.points } + origin + destPt
                        val b = computeBounds(allPts)
                        previewCard.postDelayed({
                            dispatchDynamicRouteOverview(b, destPt)
                        }, 95L)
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
                previewLoadingRow.isVisible = false
                previewMeta.isVisible = true
                selectedRouteIndex = 0
                pendingRoute = fallback
                routeBuiltOriginLat = origin.latitude
                routeBuiltOriginLon = origin.longitude
                lastPreviewAutoRefreshMs = System.currentTimeMillis()
                routeOptionsScroll.isVisible = false
                previewTitle.text = destName
                previewMeta.text = "${String.format(Locale.US, "%.1f", directKm)} km (direct)"
                btnStartNav.isEnabled = true
                renderActiveRouteOnMap()
                webMapView?.evaluateJavascript("window.flyToDest && window.flyToDest(${destPt.latitude}, ${destPt.longitude});", null)
            }
        }
    }

    private fun decodeGooglePolyline(encoded: String): List<MapPt> {
        val poly = ArrayList<MapPt>()
        var index = 0
        val len = encoded.length
        var lat = 0
        var lng = 0
        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            val dlat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += dlat
            shift = 0
            result = 0
            while (index < len) {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            val dlng = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lng += dlng
            poly.add(MapPt(lat / 1E5, lng / 1E5))
        }
        return poly
    }

    private suspend fun fetchGoogleRoutesWithSteps(
        origin: MapPt,
        waypoints: List<MapPt>,
        destPt: MapPt,
        destName: String,
        destSubtitle: String
    ): List<ActiveRouteData> = withContext(Dispatchers.IO) {
        val out = ArrayList<ActiveRouteData>()
        try {
            val ctx = context ?: return@withContext out
            val gKey = AppConfig.getGoogleMapsApiKey(ctx)
            if (gKey.isBlank()) return@withContext out
            fun wpObj(pt: MapPt) = JSONObject().apply {
                put("location", JSONObject().apply {
                    put("latLng", JSONObject().apply {
                        put("latitude", pt.latitude)
                        put("longitude", pt.longitude)
                    })
                })
            }
            val payload = JSONObject().apply {
                put("origin", wpObj(origin))
                put("destination", wpObj(destPt))
                if (waypoints.isNotEmpty()) {
                    val inter = org.json.JSONArray()
                    waypoints.forEach { inter.put(wpObj(it)) }
                    put("intermediates", inter)
                }
                put("travelMode", "DRIVE")
                put("routingPreference", "TRAFFIC_AWARE")
                put("computeAlternativeRoutes", waypoints.isEmpty())
                put("languageCode", "en-IN")
                put("units", "METRIC")
            }.toString()
            val req = Request.Builder()
                .url("https://routes.googleapis.com/directions/v2:computeRoutes")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("X-Goog-Api-Key", gKey)
                .header("X-Goog-FieldMask", "routes.duration,routes.distanceMeters,routes.polyline.encodedPolyline,routes.description,routes.legs.steps.distanceMeters,routes.legs.steps.navigationInstruction,routes.legs.steps.startLocation")
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@withContext out
                val root = JSONObject(resp.body?.string().orEmpty())
                val routesArr = root.optJSONArray("routes") ?: return@withContext out
                for (i in 0 until minOf(routesArr.length(), 3)) {
                    val r = routesArr.optJSONObject(i) ?: continue
                    val encPoly = r.optJSONObject("polyline")?.optString("encodedPolyline").orEmpty()
                    val pts = if (encPoly.isNotBlank()) decodeGooglePolyline(encPoly) else emptyList()
                    if (pts.size < 2) continue
                    val distKm = r.optDouble("distanceMeters", 0.0) / 1000.0
                    val durSecStr = r.optString("duration", "60s").removeSuffix("s")
                    val durMin = ((durSecStr.toDoubleOrNull() ?: 60.0) / 60.0).roundToInt().coerceAtLeast(1)
                    val summary = r.optString("description").trim()
                    val stepsList = ArrayList<NavStep>()
                    val legs = r.optJSONArray("legs")
                    if (legs != null) {
                        for (lIdx in 0 until legs.length()) {
                            val stepsArr = legs.optJSONObject(lIdx)?.optJSONArray("steps") ?: continue
                            for (sIdx in 0 until stepsArr.length()) {
                                val st = stepsArr.optJSONObject(sIdx) ?: continue
                                val instr = st.optJSONObject("navigationInstruction")?.optString("instructions").orEmpty().trim()
                                if (instr.isBlank()) continue
                                val sl = st.optJSONObject("startLocation")?.optJSONObject("latLng")
                                val sLat = sl?.optDouble("latitude", Double.NaN) ?: Double.NaN
                                val sLon = sl?.optDouble("longitude", Double.NaN) ?: Double.NaN
                                val sPt = if (!sLat.isNaN() && !sLon.isNaN()) MapPt(sLat, sLon) else pts.first()
                                val sDist = st.optDouble("distanceMeters", 0.0)
                                stepsList.add(NavStep(instr, instr, sPt, sDist))
                            }
                        }
                    }
                    out.add(
                        ActiveRouteData(
                            destName = destName,
                            destSubtitle = destSubtitle,
                            destPoint = destPt,
                            points = pts,
                            totalDistKm = distKm,
                            totalDurMin = durMin,
                            steps = stepsList,
                            summaryRoad = summary.ifBlank { "Google Traffic Route" }
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        out
    }

    private suspend fun fetchOsrmRoutesWithSteps(
        origin: MapPt,
        waypoints: List<MapPt>,
        destPt: MapPt,
        destName: String,
        destSubtitle: String
    ): List<ActiveRouteData> = withContext(Dispatchers.IO) {
        val merged = ArrayList<ActiveRouteData>()
        try {
            val coordList = (listOf(origin) + waypoints + listOf(destPt))
                .joinToString(";") { "${it.longitude},${it.latitude}" }
            val altFlag = if (waypoints.isEmpty()) "alternatives=3" else "alternatives=false"
            val candidateUrls = listOf(
                "https://router.project-osrm.org/route/v1/driving/$coordList?overview=full&geometries=geojson&steps=true&$altFlag",
                "https://routing.openstreetmap.de/routed-car/route/v1/driving/$coordList?overview=full&geometries=geojson&steps=true&$altFlag",
                "http://router.project-osrm.org/route/v1/driving/$coordList?overview=full&geometries=geojson&steps=true&$altFlag",
                "http://router.project-osrm.org/route/v1/driving/$coordList?overview=full&geometries=geojson&steps=true&alternatives=false"
            )
            var bodyStr = ""
            for (u in candidateUrls) {
                try {
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", TurboNetwork.CHROME_MOBILE_UA)
                        .build()
                    val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                    respObj.use { resp ->
                        if (resp.isSuccessful) {
                            val s = resp.body?.string().orEmpty()
                            if (s.contains("routes")) {
                                bodyStr = s
                                Log.d("VektorRoute", "OSRM OK from ${u.substringBefore("/route")}")
                            }
                        } else {
                            Log.w("VektorRoute", "OSRM HTTP ${resp.code} from ${u.substringBefore("/route")}")
                        }
                        Unit
                    }
                    if (bodyStr.isNotEmpty()) break
                } catch (e: Exception) {
                    Log.e("VektorRoute", "OSRM fail ${u.substringBefore("/route")}: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            if (bodyStr.isNotEmpty()) {
                val root = JSONObject(bodyStr)
                val routesArr = root.optJSONArray("routes")
                if (routesArr != null) {
                    for (rIdx in 0 until minOf(routesArr.length(), 3)) {
                        val rObj = routesArr.getJSONObject(rIdx)
                        val distKm = rObj.optDouble("distance", 0.0) / 1000.0
                        val durMin = (rObj.optDouble("duration", 0.0) / 60.0).roundToInt().coerceAtLeast(1)
                        val coords = rObj.getJSONObject("geometry").getJSONArray("coordinates")
                        val pts = ArrayList<MapPt>(coords.length())
                        for (i in 0 until coords.length()) {
                            val c = coords.getJSONArray(i)
                            pts.add(MapPt(c.getDouble(1), c.getDouble(0)))
                        }
                        if (pts.size < 2) continue
                        val steps = ArrayList<NavStep>()
                        var summaryRoad = ""
                        var tollSegments = 0
                        var tollDistM = 0.0
                        var prevStepWasToll = false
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
                                    val pt = MapPt(loc.getDouble(1), loc.getDouble(0))
                                    val stName = st.optString("name", "").trim()
                                    val stDist = st.optDouble("distance", 0.0)
                                    var stepHasToll = stName.contains("toll", ignoreCase = true) ||
                                        stName.contains("expressway", ignoreCase = true) ||
                                        stName.contains("peripheral", ignoreCase = true)
                                    if (!stepHasToll) {
                                        val inters = st.optJSONArray("intersections")
                                        if (inters != null) {
                                            for (ii in 0 until inters.length()) {
                                                val cls = inters.getJSONObject(ii).optJSONArray("classes") ?: continue
                                                for (ci in 0 until cls.length()) {
                                                    if (cls.optString(ci).equals("toll", ignoreCase = true)) {
                                                        stepHasToll = true
                                                        break
                                                    }
                                                }
                                                if (stepHasToll) break
                                            }
                                        }
                                    }
                                    if (stepHasToll) {
                                        tollDistM += stDist
                                        if (!prevStepWasToll) tollSegments++
                                    }
                                    prevStepWasToll = stepHasToll
                                    val (uiText, speech) = formatManeuver(
                                        man.optString("type", "continue"),
                                        man.optString("modifier", ""),
                                        stName
                                    )
                                    steps.add(NavStep(uiText, speech, pt, stDist))
                                }
                            }
                        }
                        val estToll = if (tollSegments > 0) {
                            val rawInr = ((tollDistM / 1000.0) * 1.85).roundToInt().coerceAtLeast(tollSegments * 45)
                            ((rawInr + 2) / 5) * 5
                        } else 0
                        merged.add(ActiveRouteData(destName, destSubtitle, destPt, pts, distKm, durMin, steps, summaryRoad, tollSegments, estToll))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("VektorRoute", "OSRM parse error: ${e.message}")
        }

        // Fallback & alternate-route enrichment via Valhalla (gives real road-following alternates when OSRM fails or returns only 1 route)
        if (merged.isEmpty() || (waypoints.isEmpty() && merged.size < 2)) {
            val valRoutes = fetchValhallaRoutes(origin, waypoints, destPt, destName, destSubtitle)
            for (vr in valRoutes) {
                val duplicate = merged.any { existing ->
                    kotlin.math.abs(existing.totalDistKm - vr.totalDistKm) < 1.2 &&
                        kotlin.math.abs(existing.totalDurMin - vr.totalDurMin) <= 3
                }
                if (!duplicate) merged.add(vr)
            }
        }

        val ctxSafe = context
        if (merged.isNotEmpty() && ctxSafe != null) {
            val best = merged.minByOrNull { it.totalDurMin }
            if (best != null && best.points.size >= 3) {
                OfflineMapManager.cacheRouteJson(
                    ctxSafe, origin.latitude, origin.longitude, destPt.latitude, destPt.longitude,
                    destName, best.totalDistKm, best.totalDurMin, best.summaryRoad,
                    best.points.map { it.latitude to it.longitude }
                )
            }
        } else if (merged.isEmpty() && ctxSafe != null) {
            // Offline fallback: match previously cached road route!
            val cached = OfflineMapManager.findCachedOfflineRoute(ctxSafe, origin.latitude, origin.longitude, destPt.latitude, destPt.longitude)
            if (cached != null) {
                val pArr = cached.optJSONArray("pts")
                val pts = ArrayList<MapPt>()
                if (pArr != null) {
                    for (i in 0 until pArr.length()) {
                        val c = pArr.optJSONArray(i) ?: continue
                        pts.add(MapPt(c.getDouble(0), c.getDouble(1)))
                    }
                }
                if (pts.size >= 2) {
                    merged.add(
                        ActiveRouteData(
                            destName = destName,
                            destSubtitle = destSubtitle,
                            destPoint = destPt,
                            points = pts,
                            totalDistKm = cached.optDouble("distKm", haversineKm(origin.latitude, origin.longitude, destPt.latitude, destPt.longitude)),
                            totalDurMin = cached.optInt("durMin", 15).coerceAtLeast(1),
                            steps = listOf(NavStep("↑ Follow Offline Route", "Following offline cached route", pts.first(), 0.0)),
                            summaryRoad = (cached.optString("summary").ifBlank { "Offline Route" })
                        )
                    )
                }
            }
        }
        merged.sortedBy { it.totalDurMin }.take(3)
    }

    private suspend fun fetchValhallaRoutes(
        origin: MapPt,
        waypoints: List<MapPt>,
        destPt: MapPt,
        destName: String,
        destSubtitle: String
    ): List<ActiveRouteData> {
        return try {
            val locs = JSONArray()
            (listOf(origin) + waypoints + listOf(destPt)).forEach { pt ->
                locs.put(JSONObject().apply {
                    put("lat", pt.latitude)
                    put("lon", pt.longitude)
                })
            }
            val payload = JSONObject().apply {
                put("locations", locs)
                put("costing", "auto")
                if (waypoints.isEmpty()) put("alternates", 2)
                put("directions_options", JSONObject().apply { put("units", "kilometers") })
            }.toString()

            val req = Request.Builder()
                .url("https://valhalla1.openstreetmap.de/route")
                .header("User-Agent", TurboNetwork.CHROME_MOBILE_UA)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            val bodyStr = respObj.use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else {
                    Log.w("VektorRoute", "Valhalla HTTP ${resp.code}")
                    ""
                }
            }
            if (bodyStr.isEmpty()) return emptyList()
            val root = JSONObject(bodyStr)
            val out = ArrayList<ActiveRouteData>()
            fun parseTrip(tripObj: JSONObject) {
                val legs = tripObj.optJSONArray("legs") ?: return
                val allPts = ArrayList<MapPt>()
                val steps = ArrayList<NavStep>()
                var summaryRoad = ""
                for (lIdx in 0 until legs.length()) {
                    val leg = legs.getJSONObject(lIdx)
                    val shapePts = decodePolyline6(leg.optString("shape", ""))
                    if (shapePts.isEmpty()) continue
                    if (allPts.isNotEmpty()) allPts.addAll(shapePts.drop(1)) else allPts.addAll(shapePts)
                    val mans = leg.optJSONArray("maneuvers")
                    if (mans != null) {
                        for (mIdx in 0 until mans.length()) {
                            val m = mans.getJSONObject(mIdx)
                            val bIdx = m.optInt("begin_shape_index", 0).coerceIn(0, shapePts.lastIndex)
                            val instr = m.optString("instruction", "").trim()
                            val streetArr = m.optJSONArray("street_names")
                            val road = if (streetArr != null && streetArr.length() > 0) streetArr.optString(0, "").trim() else ""
                            if (summaryRoad.isBlank() && road.isNotBlank() && mIdx > 0) summaryRoad = road
                            val arrow = when (m.optInt("type", 0)) {
                                9, 10, 11, 18, 20 -> "↱"
                                14, 15, 16, 19, 21 -> "↰"
                                12, 13 -> "↺"
                                26, 27 -> "⟳"
                                4, 5, 6 -> "🏁"
                                else -> "↑"
                            }
                            val ui = if (instr.isNotBlank()) "$arrow $instr" else "$arrow Continue"
                            val speech = instr.ifBlank { "Continue straight" }
                            steps.add(NavStep(ui, speech, shapePts[bIdx], m.optDouble("length", 0.0) * 1000.0))
                        }
                    }
                }
                if (allPts.size < 2) return
                val sum = tripObj.optJSONObject("summary")
                val distKm = sum?.optDouble("length", 0.0) ?: 0.0
                val durMin = ((sum?.optDouble("time", 0.0) ?: 0.0) / 60.0).roundToInt().coerceAtLeast(1)
                out.add(ActiveRouteData(destName, destSubtitle, destPt, allPts, distKm, durMin, steps, summaryRoad))
            }
            root.optJSONObject("trip")?.let { parseTrip(it) }
            val alts = root.optJSONArray("alternates")
            if (alts != null) {
                for (aIdx in 0 until alts.length()) {
                    alts.optJSONObject(aIdx)?.optJSONObject("trip")?.let { parseTrip(it) }
                }
            }
            Log.d("VektorRoute", "Valhalla OK: ${out.size} route(s), pts[0]=${out.firstOrNull()?.points?.size ?: 0}")
            out
        } catch (e: Exception) {
            Log.e("VektorRoute", "Valhalla fail: ${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
    }

    private fun decodePolyline6(encoded: String): List<MapPt> {
        if (encoded.isEmpty()) return emptyList()
        val pts = ArrayList<MapPt>(encoded.length / 4)
        var index = 0
        val len = encoded.length
        var lat = 0
        var lng = 0
        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            lat += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            shift = 0
            result = 0
            while (index < len) {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            lng += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            pts.add(MapPt(lat / 1e6, lng / 1e6))
        }
        return pts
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

    private fun syncNavSearchCollapseState() {
        if (!isAdded || !::searchBar.isInitialized || !::navCollapsedSearchBtn.isInitialized) return
        // Keep full Search bar visible in normal split/map/nav view; ONLY collapse to 🔍 when Media panel is enlarged (narrow map)
        val collapse = isMapNarrowCompact && !navSearchExpanded
        searchBar.isVisible = !collapse
        navCollapsedSearchBtn.isVisible = collapse
    }

    private fun startActiveNavigation() {
        val route = pendingRoute ?: return
        isNavigating = true
        navSearchExpanded = false
        syncNavSearchCollapseState()
        navTripStartMeters = tripDistanceMeters
        navTripStartMs = System.currentTimeMillis()
        navTripMaxKmh = currentSpeedKmh
        overviewAltRefreshJob?.cancel()
        if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
        isOverviewMode = false
        btnRouteOverview.text = "Map"
        activeStepIdx = 0
        lastSpokenKey = ""
        previewCard.isVisible = false
        if (::inlineOriginPanel.isInitialized) inlineOriginPanel.isVisible = false
        // Immediately seed banner text so the top turn-by-turn pill is never blank (even before first GPS fix or with a custom origin)
        val firstInstr = route.steps.firstOrNull()?.instruction?.takeIf { it.isNotBlank() }
            ?: "Head to ${route.destName}"
        navBannerText.text = firstInstr
        val startEtaClock = java.text.SimpleDateFormat("h:mm a", Locale.US)
            .format(java.util.Date(System.currentTimeMillis() + route.totalDurMin * 60_000L))
        val startDurLbl = if (route.totalDurMin >= 60) "${route.totalDurMin / 60}h ${route.totalDurMin % 60}m" else "${route.totalDurMin} min"
        navSubText.text = "$startDurLbl • ${String.format(Locale.US, "%.1f", route.totalDistKm)} km • $startEtaClock"
        navBannerCard.isVisible = true
        applyRightRailSimpleVisibility()
        syncRightRailOverlayVisibility()
        addStopPanel.isVisible = false
        updateViaStopBar()

        liteNavView?.setNavigatingMode(customOriginPt == null)
        renderActiveRouteOnMap()
        if (customOriginPt == null && route.points.isNotEmpty()) {
            val startGapM = haversineKm(currentLat, currentLon, route.points[0].latitude, route.points[0].longitude) * 1000.0
            if (startGapM > 60.0) {
                lastRerouteMs = System.currentTimeMillis()
                previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
            }
        }

        activeCamPresetIdx = 0
        liteNavView?.setCameraPreset(0)
        userExploringMap = false
        autoRelockHandler.removeCallbacks(clearExploreRunnable)
        val (zoom, pitch) = computeCameraParams(currentSpeedKmh)
        webMapView?.evaluateJavascript(
            "window.resumeChaseCamera && window.resumeChaseCamera($zoom, $pitch, $currentLat, $currentLon, $currentBearing);",
            null
        )

        lastBroadcastEtaMin = route.totalDurMin
        (activity as? MainActivity)?.updateNavigationEta(route.totalDurMin, route.destName)
        startRouteTrafficAutoRefresh()
        updateTurnByTurnProgress(MapPt(currentLat, currentLon))
        speakNav("Starting navigation to ${route.destName}. ${route.totalDurMin} minutes.")
    }

    private fun fitLiteRouteOverviewSafe() {
        val ctx = context ?: return
        val lv = liteNavView ?: return
        val mapH = (if (::mapRoot.isInitialized && mapRoot.height > 0) mapRoot.height else lv.height).toFloat()
        if (mapH <= 1f) {
            lv.post { if (isAdded) fitLiteRouteOverviewSafe() }
            return
        }
        val padPx = AppConfig.dp(ctx, 14, false).toFloat()
        var topOcc = AppConfig.dp(ctx, 44, false).toFloat()
        if (::topOverlayRef.isInitialized && topOverlayRef.bottom > topOcc) {
            topOcc = topOverlayRef.bottom.toFloat()
        }
        if (::searchBar.isInitialized && searchBar.isVisible && searchBar.bottom > topOcc) {
            topOcc = searchBar.bottom.toFloat()
        }
        if (::navBannerCard.isInitialized && navBannerCard.isVisible && navBannerCard.parent === topOverlayRef) {
            val navBot = topOverlayRef.top + navBannerCard.bottom.toFloat()
            if (navBot > topOcc) topOcc = navBot
        }
        if (::viaStopBar.isInitialized && viaStopBar.isVisible && viaStopBar.parent === topOverlayRef) {
            val viaBot = topOverlayRef.top + viaStopBar.bottom.toFloat()
            if (viaBot > topOcc) topOcc = viaBot
        }
        var botOcc = AppConfig.dp(ctx, 44, false).toFloat()
        if (::bottomStackRef.isInitialized && bottomStackRef.height > 0 && bottomStackRef.top > 0) {
            val measuredBot = mapH - bottomStackRef.top.toFloat()
            if (measuredBot > botOcc) botOcc = measuredBot
        } else if (::overviewAltRoutesBar.isInitialized && overviewAltRoutesBar.isVisible) {
            botOcc = AppConfig.dp(ctx, 118, false).toFloat()
        }
        val leftSafe = padPx
        val rightSafe = railButtonSizePx(ctx).toFloat() + AppConfig.dp(ctx, 22, false).toFloat()
        lv.fitRouteOverviewSafe(
            topPx = topOcc + padPx,
            bottomPx = botOcc + padPx,
            leftPx = leftSafe,
            rightPx = rightSafe
        )
    }

    private fun dispatchDynamicRouteOverview(b: DoubleArray, destPt: MapPt) {
        if (!isAdded) return
        fitLiteRouteOverviewSafe()
        val mapH = (webMapView?.height ?: mapRoot.height).coerceAtLeast(300).toFloat()
        var topOcc = if (::searchBar.isInitialized && searchBar.bottom > 20) searchBar.bottom.toFloat()
            else AppConfig.dp(requireContext(), 64, false).toFloat()
        if (::navBannerCard.isInitialized && navBannerCard.isVisible && navBannerCard.bottom > topOcc) {
            topOcc = navBannerCard.bottom.toFloat()
        }
        if (::viaStopBar.isInitialized && viaStopBar.isVisible && viaStopBar.bottom > topOcc) {
            topOcc = viaStopBar.bottom.toFloat()
        }
        val botOcc = if (::previewCard.isInitialized && previewCard.isVisible && ::bottomStackRef.isInitialized && bottomStackRef.height > 80) {
            (mapH - bottomStackRef.top.toFloat()).coerceAtLeast(bottomStackRef.height.toFloat())
        } else if (::overviewAltRoutesBar.isInitialized && overviewAltRoutesBar.isVisible) {
            val h = if (::bottomStackRef.isInitialized && bottomStackRef.height > 80)
                (mapH - bottomStackRef.top.toFloat()).coerceAtLeast(bottomStackRef.height.toFloat())
            else AppConfig.dp(requireContext(), 138, false).toFloat()
            h
        } else if (::telemetryBar.isInitialized && telemetryBar.isVisible) {
            AppConfig.dp(requireContext(), 54, false).toFloat()
        } else {
            AppConfig.dp(requireContext(), 44, false).toFloat()
        }
        val topFrac = (topOcc / mapH).coerceIn(0.08f, 0.42f)
        val bottomFrac = (botOcc / mapH).coerceIn(0.06f, 0.72f)
        webMapView?.evaluateJavascript(
            "window.setDestPin && window.setDestPin(${destPt.latitude}, ${destPt.longitude});" +
                "window.showRouteOverview && window.showRouteOverview(${b[0]}, ${b[1]}, ${b[2]}, ${b[3]}, $bottomFrac, $topFrac);",
            null
        )
    }

    private fun renderOverviewAltRouteCards() {
        if (!isAdded || !::overviewAltRoutesBar.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tf = AppConfig.getTypeface(ctx)
        overviewAltRoutesBar.removeAllViews()
        if (!isNavigating || !isOverviewMode || previewRoutes.isEmpty()) {
            overviewAltRoutesBar.isVisible = false
            return
        }
        overviewAltRoutesBar.isVisible = true
        val bestDur = previewRoutes.minOfOrNull { it.totalDurMin } ?: previewRoutes.first().totalDurMin
        val routesToShow = previewRoutes.take(3)
        routesToShow.forEachIndexed { idx, rt ->
            val sel = (idx == selectedRouteIndex)
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = if (sel) AppConfig.roundedBg(ctx, p.primary, 14) else AppConfig.floatingSurfaceBg(ctx, p, 14)
                val padH = AppConfig.dp(ctx, 9, false)
                val padV = AppConfig.dp(ctx, 5, false)
                setPadding(padH, padV, padH, padV)
                setOnClickListener {
                    if (selectedRouteIndex == idx) return@setOnClickListener
                    selectedRouteIndex = idx
                    pendingRoute = rt
                    activeStepIdx = 0
                    lastSpokenKey = ""
                    renderActiveRouteOnMap()
                    renderOverviewAltRouteCards()
                    if (rt.steps.isNotEmpty()) {
                        navBannerText.text = rt.steps[0].instruction
                    }
                    val etaClock = java.text.SimpleDateFormat("h:mm a", Locale.US)
                        .format(java.util.Date(System.currentTimeMillis() + rt.totalDurMin * 60_000L))
                    navSubText.text = "${rt.totalDurMin} min • ${String.format(Locale.US, "%.1f", rt.totalDistKm)} km • $etaClock"
                    lastBroadcastEtaMin = rt.totalDurMin
                    (activity as? MainActivity)?.updateNavigationEta(rt.totalDurMin, rt.destName)
                    Toast.makeText(
                        ctx,
                        "Route switched (${rt.totalDurMin} min${if (rt.summaryRoad.isNotBlank()) " • via ${rt.summaryRoad}" else ""})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            val deltaStr = when {
                rt.totalDurMin <= bestDur -> "Fastest"
                else -> "+${rt.totalDurMin - bestDur}m"
            }
            card.background = if (sel) AppConfig.tintedFrostedBg(ctx, p.primary, 14) else AppConfig.floatingSurfaceBg(ctx, p, 14)
            val selFg = AppConfig.contrastTextOn(p.primary)
            val topTv = TextView(ctx).apply {
                text = "${rt.totalDurMin} min • $deltaStr"
                textSize = AppConfig.sp(ctx, 11.5f)
                includeFontPadding = false
                VektorTokens.applyTabularDigits(this)
                typeface = tfBold
                setTextColor(if (sel) selFg else p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tollStr = when {
                rt.tollCount > 0 && rt.estTollInr > 0 -> "₹${rt.estTollInr}"
                rt.tollCount > 0 -> "${rt.tollCount} Toll"
                else -> "Free"
            }
            val midTv = TextView(ctx).apply {
                text = "${String.format(Locale.US, "%.0f", rt.totalDistKm)} km • $tollStr"
                textSize = AppConfig.sp(ctx, 10.5f)
                includeFontPadding = false
                VektorTokens.applyTabularDigits(this)
                typeface = tf
                setTextColor(if (sel) selFg else p.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(topTv)
            card.addView(midTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 2, false) })
            val lp = if (routesToShow.size == 1) {
                LinearLayout.LayoutParams(-2, -2)
            } else {
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (idx < routesToShow.lastIndex) marginEnd = AppConfig.dp(ctx, 8, false)
                }
            }
            if (routesToShow.size == 1) {
                card.minimumWidth = AppConfig.dp(ctx, 148, false)
            }
            overviewAltRoutesBar.addView(card, lp)
        }
    }

    private fun toggleRouteOverview() {
        val route = pendingRoute ?: return
        if (!isNavigating) return
        if (!isOverviewMode) {
            isOverviewMode = true
            btnRouteOverview.text = "Drive"
            addStopPanel.isVisible = false
            syncRightRailOverlayVisibility()
            renderOverviewAltRouteCards()
            overviewAltRoutesBar.post {
                if (isAdded && isOverviewMode) fitLiteRouteOverviewSafe()
            }
            val originForBounds = customOriginPt ?: MapPt(currentLat, currentLon)
            val allPts = (if (previewRoutes.isNotEmpty()) previewRoutes.flatMap { it.points } else route.points) +
                originForBounds + route.destPoint
            val b = computeBounds(allPts)
            // Always guarantee a non-empty route polyline is pushed to MapLibre immediately on Overview tap
            val routeJsonNow = if (lastTrafficRouteGeoJson.isNotBlank() && lastTrafficRouteGeoJson.contains("LineString")) {
                lastTrafficRouteGeoJson
            } else {
                buildRouteGeoJson(listOf(route.points to 0xFF1A73E8.toInt())).also { lastTrafficRouteGeoJson = it }
            }
            webMapView?.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($routeJsonNow);", null)
            overviewAltRoutesBar.post {
                if (isAdded && isOverviewMode && liteNavView?.isOverviewFreePanned() != true) {
                    dispatchDynamicRouteOverview(b, route.destPoint)
                }
            }
            // Refresh alternative route cards in background WITHOUT clearing or flickering the active visible route
            overviewAltRefreshJob?.cancel()
            overviewAltRefreshJob = lifecycleScope.launch {
                val originNow = customOriginPt ?: MapPt(currentLat, currentLon)
                val stopsNow = activeStops.map { it.point }
                val fresh = fetchOsrmRoutesWithSteps(originNow, stopsNow, route.destPoint, route.destName, route.destSubtitle)
                if (!isAdded || !isNavigating || !isOverviewMode || fresh.isEmpty()) return@launch
                if (fresh[0].points.size >= 2) {
                    previewRoutes = fresh
                    selectedRouteIndex = 0
                    pendingRoute = fresh[0]
                    activeStepIdx = 0
                    val freshJson = buildRouteGeoJson(listOf(fresh[0].points to 0xFF1A73E8.toInt()))
                    lastTrafficRouteGeoJson = freshJson
                    webMapView?.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($freshJson);", null)
                    renderOverviewAltRouteCards()
                    // Do NOT snap camera back if user already started panning/zooming inside Overview!
                    if (liteNavView?.isOverviewFreePanned() != true) {
                        val freshPts = fresh.flatMap { it.points } + originNow + route.destPoint
                        val freshB = computeBounds(freshPts)
                        overviewAltRoutesBar.post {
                            if (isAdded && isOverviewMode && liteNavView?.isOverviewFreePanned() != true) {
                                dispatchDynamicRouteOverview(freshB, route.destPoint)
                            }
                        }
                    }
                }
            }
        } else {
            overviewAltRefreshJob?.cancel()
            isOverviewMode = false
            userExploringMap = false
            autoRelockHandler.removeCallbacks(clearExploreRunnable)
            btnRouteOverview.text = "Map"
            liteNavView?.exitOverview()
            if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
            val (zoom, pitch) = computeCameraParams(currentSpeedKmh)
            webMapView?.evaluateJavascript(
                "window.resumeChaseCamera && window.resumeChaseCamera($zoom, $pitch, $currentLat, $currentLon, $currentBearing);",
                null
            )
        }
    }

    private fun stopNavigation() {
        val endedDest = pendingRoute?.destName
        val droveKm = ((tripDistanceMeters - navTripStartMeters).coerceAtLeast(0.0)) / 1000.0
        val durMin = if (navTripStartMs > 0L) ((System.currentTimeMillis() - navTripStartMs) / 60_000L).toInt().coerceAtLeast(1) else 0
        routePreviewJob?.cancel()
        if (isAdded && droveKm >= 0.05) {
            AppConfig.saveParkedLocation(requireContext(), currentLat, currentLon, endedDest ?: "Parked Car")
        }
        isNavigating = false
        navSearchExpanded = false
        syncNavSearchCollapseState()
        overviewAltRefreshJob?.cancel()
        if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
        isOverviewMode = false
        btnRouteOverview.text = "Map"
        navBannerCard.isVisible = false
        btnAddStopNav.isVisible = false
        addStopPanel.isVisible = false
        viaStopBar.isVisible = false
        syncRightRailOverlayVisibility()
        activeStops.clear()
        tts?.stop()
        releaseTtsAudioFocus()
        clearRouteAndPreview()
        if (droveKm >= 0.2 && endedDest != null) {
            showTripSummaryCard(endedDest, droveKm, durMin, navTripMaxKmh)
        }
    }

    private fun showTripSummaryCard(destName: String, distKm: Double, durMin: Int, maxKmh: Int) {
        if (!isAdded) return
        val ctx = requireContext()
        val rootView = view as? ViewGroup ?: return
        tripSummaryOverlay?.let { rootView.removeView(it) }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tf = AppConfig.getTypeface(ctx)
        val cngUsedKg = distKm / 24.0
        val avgKmh = if (durMin > 0) ((distKm / (durMin / 60.0)).roundToInt()).coerceAtMost(maxKmh.coerceAtLeast(1)) else 0

        val ov = FrameLayout(ctx).apply { isClickable = false }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.floatingSurfaceBg(ctx, p, 18)
            val pad = AppConfig.dp(ctx, 14, false)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }
        val title = TextView(ctx).apply {
            text = "Trip Summary • $destName"
            textSize = AppConfig.sp(ctx, 14f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val stats = TextView(ctx).apply {
            text = String.format(
                Locale.US,
                "%.1f km  •  %d min  •  Avg %d / Max %d km/h  •  ~%.2f kg CNG",
                distKm, durMin, avgKmh, maxKmh, cngUsedKg
            )
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tf
            setTextColor(p.textSecondary)
            setPadding(0, AppConfig.dp(ctx, 4, false), 0, AppConfig.dp(ctx, 6, false))
        }
        val parkNote = TextView(ctx).apply {
            text = "Parked GPS pin auto-saved for quick return"
            textSize = AppConfig.sp(ctx, 11.5f)
            typeface = tfBold
            setTextColor(p.primary)
            setPadding(0, 0, 0, AppConfig.dp(ctx, 10, false))
        }
        val btnDismiss = Button(ctx).apply {
            text = "Done"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.primary, 12)
            setTextColor(p.onPrimary)
            setOnClickListener {
                rootView.removeView(ov)
                tripSummaryOverlay = null
            }
        }
        card.addView(title)
        card.addView(stats)
        card.addView(parkNote)
        card.addView(btnDismiss, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 38, false)))
        ov.addView(card, FrameLayout.LayoutParams(AppConfig.dp(ctx, 360, false), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = AppConfig.dp(ctx, 56, false)
        })
        tripSummaryOverlay = ov
        rootView.addView(ov, ViewGroup.LayoutParams(-1, -1))
    }

    private fun clearRouteAndPreview() {
        routePreviewJob?.cancel()
        liteNavView?.clearRoute()
        customOriginPt = null
        customOriginName = null
        pendingRoute = null
        previewRoutes = emptyList()
        selectedRouteIndex = 0
        previewCard.isVisible = false
        if (::inlineOriginPanel.isInitialized) inlineOriginPanel.isVisible = false
        routeOptionsScroll.isVisible = false
        navBannerCard.isVisible = false
        btnAddStopNav.isVisible = false
        addStopPanel.isVisible = false
        viaStopBar.isVisible = false
        syncRightRailOverlayVisibility()
        activeStops.clear()
        isNavigating = false
        navSearchExpanded = false
        syncNavSearchCollapseState()
        overviewAltRefreshJob?.cancel()
        if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
        isOverviewMode = false
        btnRouteOverview.text = "Map"
        routeTrafficJob?.cancel()
        routeTrafficRefreshJob?.cancel()
        lastTrafficRouteGeoJson = ""
        lastTrafficSegments = emptyList()
        if (::trafficDelayPill.isInitialized) trafficDelayPill.isVisible = false
        lastBroadcastEtaMin = 0
        (activity as? MainActivity)?.updateNavigationEta(0, "")
        val (rz, rp) = computeCameraParams(currentSpeedKmh)
        webMapView?.evaluateJavascript("window.clearTrafficRoute && window.clearTrafficRoute(); window.resumeChaseCamera && window.resumeChaseCamera($rz, $rp, $currentLat, $currentLon, $currentBearing);", null)
    }

    private fun distanceToPolylineMeters(cur: MapPt, pts: List<MapPt>): Double {
        if (pts.isEmpty()) return 0.0
        if (pts.size == 1) return haversineKm(cur.latitude, cur.longitude, pts[0].latitude, pts[0].longitude) * 1000.0
        val latRad = Math.toRadians(cur.latitude)
        val mPerDegLat = 111_132.92
        val mPerDegLon = 111_412.84 * kotlin.math.cos(latRad)
        var best = Double.MAX_VALUE
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val ax = (a.longitude - cur.longitude) * mPerDegLon
            val ay = (a.latitude - cur.latitude) * mPerDegLat
            val bx = (b.longitude - cur.longitude) * mPerDegLon
            val by = (b.latitude - cur.latitude) * mPerDegLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 1e-6) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val px = ax + t * dx
            val py = ay + t * dy
            val d = kotlin.math.sqrt(px * px + py * py)
            if (d < best) best = d
        }
        return best
    }

    private fun remainingPolylineKm(cur: MapPt, pts: List<MapPt>): Double {
        if (pts.size < 2) return 0.0
        var bestIdx = 0
        var bestD = Double.MAX_VALUE
        for (i in pts.indices) {
            val d = haversineKm(cur.latitude, cur.longitude, pts[i].latitude, pts[i].longitude)
            if (d < bestD) {
                bestD = d
                bestIdx = i
            }
        }
        var total = bestD
        for (i in bestIdx until pts.size - 1) {
            total += haversineKm(pts[i].latitude, pts[i].longitude, pts[i + 1].latitude, pts[i + 1].longitude)
        }
        return total
    }

    private fun updateTurnByTurnProgress(curPt: MapPt) {
        val route = pendingRoute ?: return
        if (customOriginPt != null) {
            // Keep previewed custom-origin route info visible in the banner instead of leaving only the ✕ button!
            val firstInstr = route.steps.firstOrNull()?.instruction?.takeIf { it.isNotBlank() }
                ?: "Head to ${route.destName}"
            navBannerText.text = firstInstr
            val etaClock = java.text.SimpleDateFormat("h:mm a", Locale.US)
                .format(java.util.Date(System.currentTimeMillis() + route.totalDurMin * 60_000L))
            val durLbl = if (route.totalDurMin >= 60) "${route.totalDurMin / 60}h ${route.totalDurMin % 60}m" else "${route.totalDurMin} min"
            navSubText.text = "$durLbl • ${String.format(Locale.US, "%.1f", route.totalDistKm)} km • $etaClock"
            return
        }

        if (activeStops.isNotEmpty()) {
            val nextStop = activeStops.first()
            val dStopM = haversineKm(curPt.latitude, curPt.longitude, nextStop.point.latitude, nextStop.point.longitude) * 1000.0
            if (dStopM < 60.0) {
                activeStops.removeAt(0)
                pushStopPinsToMap()
                updateViaStopBar()
                speakNav("Arrived at ${nextStop.name}. Continuing to ${route.destName}.")
            }
        }

        updateTrafficDelayPill(curPt)
        val distToDestM = haversineKm(curPt.latitude, curPt.longitude, route.destPoint.latitude, route.destPoint.longitude) * 1000.0
        if (activeStops.isEmpty() && distToDestM < 45.0) {
            navBannerText.text = "Arrived at ${route.destName}"
            navSubText.text = "Destination reached"
            routeTrafficRefreshJob?.cancel()
            lastBroadcastEtaMin = 0
            (activity as? MainActivity)?.updateNavigationEta(0, "")
            speakAlert("You have arrived at ${route.destName}")
            if (isAdded) {
                AppConfig.saveParkedLocation(requireContext(), currentLat, currentLon, route.destName)
            }
            val droveKm = ((tripDistanceMeters - navTripStartMeters).coerceAtLeast(0.0)) / 1000.0
            val durMin = if (navTripStartMs > 0L) ((System.currentTimeMillis() - navTripStartMs) / 60_000L).toInt().coerceAtLeast(1) else 1
            isNavigating = false
        navSearchExpanded = false
        syncNavSearchCollapseState()
            btnAddStopNav.isVisible = false
            addStopPanel.isVisible = false
            viaStopBar.isVisible = false
            syncRightRailOverlayVisibility()
            showTripSummaryCard(route.destName, droveKm.coerceAtLeast(0.1), durMin, navTripMaxKmh)
            return
        }

        val now = System.currentTimeMillis()
        if (route.points.size >= 2 && now - lastRerouteMs > 5_000L) {
            val minOffRouteM = distanceToPolylineMeters(curPt, route.points)
            val offRouteThresholdM = if (lastGpsAccuracyM > 25f) 45.0 else 30.0
            val driftedFromStartM = if (!routeBuiltOriginLat.isNaN() && !routeBuiltOriginLon.isNaN()) {
                haversineKm(routeBuiltOriginLat, routeBuiltOriginLon, curPt.latitude, curPt.longitude) * 1000.0
            } else 0.0
            val isOffThisFix = (minOffRouteM > offRouteThresholdM) ||
                (now - lastRerouteMs > 8_000L && activeStepIdx == 0 && driftedFromStartM > 60.0 && minOffRouteM > 20.0)
            if (isOffThisFix) {
                consecutiveOffRouteFixes++
            } else {
                consecutiveOffRouteFixes = 0
            }
            if (consecutiveOffRouteFixes >= 2 || minOffRouteM > 65.0) {
                consecutiveOffRouteFixes = 0
                lastRerouteMs = now
                navBannerText.text = "Rerouting..."
                speakAlert("Rerouting")
                previewRouteToPoint(route.destPoint, route.destName, route.destSubtitle, autoResumeNav = true)
                return
            }
        }

        if (route.steps.isNotEmpty()) {
            val prevStepIdx = activeStepIdx
            while (activeStepIdx < route.steps.lastIndex) {
                val dStepM = haversineKm(
                    curPt.latitude, curPt.longitude,
                    route.steps[activeStepIdx].point.latitude, route.steps[activeStepIdx].point.longitude
                ) * 1000.0
                if (dStepM < 35.0) activeStepIdx++ else break
            }
            val nextStep = route.steps[activeStepIdx]
            if (activeStepIdx != prevStepIdx) {
                liteNavView?.updateNextTurnPoint(nextStep.point.latitude to nextStep.point.longitude)
            }
            val distM = (haversineKm(curPt.latitude, curPt.longitude, nextStep.point.latitude, nextStep.point.longitude) * 1000.0).roundToInt()
            val distLabel = if (distM >= 1000) String.format(Locale.US, "%.1f km", distM / 1000.0) else "$distM m"
            navBannerText.text = "$distLabel • ${nextStep.instruction}"

            if (currentSpeedKmh > navTripMaxKmh) navTripMaxKmh = currentSpeedKmh
            val remKm = remainingPolylineKm(curPt, route.points).coerceAtLeast(distToDestM / 1000.0)
            val estMin = ((remKm / (currentSpeedKmh.coerceAtLeast(25).toDouble())) * 60.0).roundToInt().coerceAtLeast(1)
            val etaClock = java.text.SimpleDateFormat("h:mm a", Locale.US).format(java.util.Date(System.currentTimeMillis() + estMin * 60_000L))
            val durLabel = if (estMin >= 60) "${estMin / 60}h ${estMin % 60}m" else "$estMin min"
            navSubText.text = "$durLabel • ${String.format(Locale.US, "%.1f", remKm)} km • $etaClock"
            if (abs(estMin - lastBroadcastEtaMin) >= 1) {
                lastBroadcastEtaMin = estMin
                (activity as? MainActivity)?.updateNavigationEta(estMin, route.destName)
            }

            // Early Expressway Exit Alert (1.2-1.85 km ahead on off-ramps / exits / forks)
            val instLow = nextStep.instruction.lowercase(Locale.US)
            val isExitLike = instLow.contains("exit") || instLow.contains("ramp") || instLow.contains("fork") || instLow.contains("expressway")
            if (isExitLike && distM in 1150..1850 && activeStepIdx != lastNavExitAlertStepIdx && AppConfig.isTollExitAlertsEnabled(requireContext())) {
                lastNavExitAlertStepIdx = activeStepIdx
                val kmStr = String.format(Locale.US, "%.1f", distM / 1000.0)
                speakNav("Expressway exit ahead in $kmStr kilometers. ${nextStep.spokenText}")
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
            navBannerText.text = "Head towards ${route.destName}"
            navSubText.text = String.format(Locale.US, "%.1f km remaining", distToDestM / 1000.0)
        }
    }

    private fun speakNav(text: String) {
        if (!isAdded || !ttsReady) return
        if (AppConfig.getVoiceGuidanceMode(requireContext()) != VoiceGuidanceMode.FULL) return
        speakWithDucking(text, "nav_${System.currentTimeMillis()}")
    }

    private fun speakAlert(text: String) {
        if (!isAdded || !ttsReady) return
        if (AppConfig.getVoiceGuidanceMode(requireContext()) == VoiceGuidanceMode.MUTED) return
        speakWithDucking(text, "alert_${System.currentTimeMillis()}")
    }

    private fun speakSpeedCamWarning(text: String) {
        if (!isAdded || !ttsReady || !AppConfig.isSpeedCamVoiceEnabled(requireContext())) return
        if (AppConfig.getVoiceGuidanceMode(requireContext()) == VoiceGuidanceMode.MUTED) return
        speakWithDucking(text, "cam_${System.currentTimeMillis()}")
    }

    private fun updateVoiceModeButton() {
        if (!isAdded || !::btnVoiceMode.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val mode = AppConfig.getVoiceGuidanceMode(ctx)
        val iconRes = when (mode) {
            VoiceGuidanceMode.FULL -> R.drawable.ic_voice_full
            VoiceGuidanceMode.ALERTS_ONLY -> R.drawable.ic_voice_alerts
            VoiceGuidanceMode.MUTED -> R.drawable.ic_voice_muted
        }
        VektorIcons.set(btnVoiceMode, iconRes)
        btnVoiceMode.background = if (mode == VoiceGuidanceMode.MUTED) {
            AppConfig.floatingSurfaceBg(ctx, p, 12)
        } else {
            AppConfig.roundedBg(ctx, if (mode == VoiceGuidanceMode.FULL) p.primary else p.surfaceContainer, 12, if (mode == VoiceGuidanceMode.ALERTS_ONLY) p.primary else 0)
        }
        btnVoiceMode.setColorFilter(if (mode == VoiceGuidanceMode.FULL) p.onPrimary else p.textPrimary)
    }

    private fun speakWithDucking(text: String, uttId: String) {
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
            activity?.runOnUiThread { (activity as? MainActivity)?.setNavVoiceDuck(true) }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
        } catch (_: Exception) {
        }
    }

    private fun releaseTtsAudioFocus() {
        activity?.runOnUiThread { (activity as? MainActivity)?.setNavVoiceDuck(false) }
        ttsFocusRequest?.let { req ->
            try { audioManager?.abandonAudioFocusRequest(req) } catch (_: Exception) {}
        }
        ttsFocusRequest = null
    }

    // ==================== STRICT HARDWARE + iPHONE NMEA GPS ENGINE ====================

    private fun setGpsDotColor(col: Int) {
        if (!::gpsStatusDot.isInitialized || lastGpsDotColor == col) return
        lastGpsDotColor = col
        gpsStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(col)
        }
    }

    private fun applyGpsBadgeState(text: String, visible: Boolean, dotCol: Int, textCol: Int = 0) {
        if (text != lastGpsBadgeText) {
            lastGpsBadgeText = text
            gpsBadge.text = text
        }
        if (textCol != 0 && textCol != lastGpsBadgeColor) {
            lastGpsBadgeColor = textCol
            gpsBadge.setTextColor(textCol)
        }
        val finalVis = visible && !isMapNarrowCompact && !isNavigating
        if (finalVis != lastGpsBadgeVisible || gpsBadge.isVisible != finalVis) {
            lastGpsBadgeVisible = finalVis
            gpsBadge.isVisible = finalVis
        }
        setGpsDotColor(dotCol)
    }

    private fun updateGpsBadgeUi() {
        if (!isAdded || !::gpsBadge.isInitialized) return
        val lm = locationManager ?: (requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
        val locEnabled = try { lm?.isLocationEnabled ?: true } catch (_: Exception) { true }
        val now = System.currentTimeMillis()
        val hasFreshNmea = (now - lastHotspotGpsMs) < 25_000L
        val hasFreshHwGps = (now - lastHardwareGpsMs) < 35_000L
        val hasFreshNet = (now - lastNonHwGpsMs) < 60_000L
        val hasActiveDriveLock = (gnssSatUsed >= 4) || (currentSpeedKmh >= 4 && (now - lastHardwareGpsMs) < 90_000L)
        when {
            hasFreshNmea -> {
                applyGpsBadgeState("iPhone NMEA", visible = false, dotCol = 0xFF22C55E.toInt())
            }
            !locEnabled -> {
                applyGpsBadgeState("Location OFF • Tap", visible = true, dotCol = 0xFFEF4444.toInt(), textCol = 0xFFEF4444.toInt())
            }
            hasFreshHwGps || hasActiveDriveLock -> {
                val accStr = if (lastGpsAccuracyM < 200f) "${lastGpsAccuracyM.roundToInt()}m" else ""
                val satStr = if (gnssSatUsed > 0) "${gnssSatUsed} sat" else accStr
                applyGpsBadgeState(if (satStr.isNotBlank()) "GPS • $satStr" else "GPS Lock", visible = false, dotCol = 0xFF22C55E.toInt())
            }
            hasFreshNet -> {
                val accStr = if (lastGpsAccuracyM < 1000f) "±${lastGpsAccuracyM.roundToInt()}m" else "Locked"
                applyGpsBadgeState("$currentLocSource • $accStr", visible = false, dotCol = 0xFF22C55E.toInt())
            }
            else -> {
                val lbl = if (gnssSatTotal > 0) "GPS Locking ($gnssSatTotal)..." else currentLocSource
                applyGpsBadgeState(lbl, visible = true, dotCol = 0xFFF59E0B.toInt(), textCol = 0xFFF59E0B.toInt())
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
        if (priority < 5 && (now - lastHotspotGpsMs < 10_000L)) return
        if (priority < 4 && (now - lastHardwareGpsMs < 15_000L)) return

        if (source == "NMEA GPS") lastHotspotGpsMs = now
        if (source == "GPS") lastHardwareGpsMs = now else if (source != "NMEA GPS") lastNonHwGpsMs = now
        lastGpsAccuracyM = accuracyM

        val minMoveM = (accuracyM * 0.45f).toDouble().coerceIn(6.0, 14.0)
        if (speedAnchorLat.isNaN()) {
            speedAnchorLat = lat
            speedAnchorLon = lon
            speedAnchorMs = now
        }
        val anchorMoveM = haversineKm(speedAnchorLat, speedAnchorLon, lat, lon) * 1000.0
        val brokeOutOfJitter = anchorMoveM >= minMoveM
        if (brokeOutOfJitter) {
            speedAnchorLat = lat
            speedAnchorLon = lon
            speedAnchorMs = now
        }
        val cleanSpeedKmh = speedKmh?.let { raw ->
            when {
                raw < 5 -> 0
                accuracyM > 22f && raw < 12 -> 0
                raw < 15 && !brokeOutOfJitter && (now - speedAnchorMs) < 20_000L -> 0
                else -> raw
            }
        }

        val prevLat = currentLat
        val prevLon = currentLon
        val stepKm = haversineKm(prevLat, prevLon, lat, lon)
        val stepM = stepKm * 1000.0
        val movingSpeed = cleanSpeedKmh ?: currentSpeedKmh

        // Anti-backtrack guard: while driving forward, reject small (<18m) backward GPS multipath jumps
        if (movingSpeed >= 4 && stepM in 1.5..18.0 && !bearingAnchorLat.isNaN()) {
            val stepBrg = computeBearing(prevLat, prevLon, lat, lon)
            val backDelta = kotlin.math.abs((((stepBrg - currentBearing) + 540f) % 360f) - 180f)
            if (backDelta > 115f) {
                return
            }
        }

        currentLat = lat
        currentLon = lon
        currentLocSource = source
        liteNavView?.updateCarState(lat, lon, bearingDeg ?: currentBearing, (cleanSpeedKmh ?: currentSpeedKmh).toFloat())
        if (cleanSpeedKmh != null) currentSpeedKmh = cleanSpeedKmh

        if (bearingAnchorLat.isNaN() || stepM > 150.0) {
            bearingAnchorLat = lat
            bearingAnchorLon = lon
        }
        val anchorDistM = haversineKm(bearingAnchorLat, bearingAnchorLon, lat, lon) * 1000.0
        var pathBearing: Float? = null
        if (anchorDistM >= 8.0) {
            pathBearing = computeBearing(bearingAnchorLat, bearingAnchorLon, lat, lon)
            // Advance anchor smoothly so path direction always reflects real travel vector
            bearingAnchorLat = bearingAnchorLat + (lat - bearingAnchorLat) * 0.65
            bearingAnchorLon = bearingAnchorLon + (lon - bearingAnchorLon) * 0.65
        }

        val movedFromSavedKm = if (lastSavedLocLat.isNaN()) 999.0 else haversineKm(lastSavedLocLat, lastSavedLocLon, lat, lon)
        if (now - lastSavedLocMs >= 15_000L || movedFromSavedKm >= 0.1) {
            lastSavedLocMs = now
            lastSavedLocLat = lat
            lastSavedLocLon = lon
            AppConfig.saveLastLocation(requireContext(), lat, lon, source)
            AppConfig.saveLastBearing(requireContext(), currentBearing)
        }

        // Prefer clean 8m+ travel vector or hardware GPS bearing when moving; never flip from stationary jitter
        val rawBearing = when {
            pathBearing != null && movingSpeed >= 3 -> {
                if (bearingDeg != null && bearingDeg >= 0f) {
                    val d = (((bearingDeg - pathBearing) + 540f) % 360f) - 180f
                    if (kotlin.math.abs(d) <= 45f) ((pathBearing + d * 0.45f) + 360f) % 360f else pathBearing
                } else pathBearing
            }
            bearingDeg != null && bearingDeg >= 0f && movingSpeed >= 5 -> bearingDeg
            pathBearing != null -> pathBearing
            else -> currentBearing
        }

        val effectiveBearing = if (pathBearing != null || (bearingDeg != null && bearingDeg >= 0f && movingSpeed >= 5)) {
            val delta = (((rawBearing - currentBearing) + 540f) % 360f) - 180f
            if (kotlin.math.abs(delta) > 85f) rawBearing
            else ((currentBearing + delta * 0.55f) + 360f) % 360f
        } else {
            currentBearing
        }
        currentBearing = effectiveBearing

        if (cleanSpeedKmh != null) {
            speedText.text = cleanSpeedKmh.toString()
            updateSpeedometerAndSign(cleanSpeedKmh)
        }
        updateGpsBadgeUi()

        refreshRoadSpeedLimitIfNeeded(lat, lon)
        updateTripMeterFromFix(lat, lon, cleanSpeedKmh ?: currentSpeedKmh, now)
        evaluateSpeedCameras(lat, lon, effectiveBearing, currentSpeedKmh)
        updateAutoGalaVolume(currentSpeedKmh, now)
        refreshOsmSpeedCamerasAsync(lat, lon)
        refreshOsmHazardsAsync(lat, lon)

        val brg = effectiveBearing
        val (zoom, _) = computeCameraParams(currentSpeedKmh)
        val movedM = if (lastJsCarLat.isNaN()) 999.0 else haversineKm(lastJsCarLat, lastJsCarLon, lat, lon) * 1000.0
        val brgDiff = kotlin.math.abs(brg - lastJsCarBearing)
        val zoomDiff = kotlin.math.abs(zoom - lastJsCarZoom)
        if (movedM >= 1.2 || brgDiff >= 1.5f || zoomDiff >= 0.08 || (now - lastJsCarPushMs) >= 2_000L) {
            lastJsCarPushMs = now
            lastJsCarLat = lat
            lastJsCarLon = lon
            lastJsCarBearing = brg
            lastJsCarZoom = zoom
            webMapView?.evaluateJavascript(
                "window.updateCarLocation && window.updateCarLocation($lat, $lon, $brg, $zoom, $currentSpeedKmh);",
                null
            )
        }
        if (isNavigating) {
            updateTurnByTurnProgress(MapPt(lat, lon))
        } else {
            val prevRoute = pendingRoute
            if (prevRoute != null && customOriginPt == null && !routeBuiltOriginLat.isNaN() && !routeBuiltOriginLon.isNaN()) {
                val movedFromOriginM = haversineKm(routeBuiltOriginLat, routeBuiltOriginLon, lat, lon) * 1000.0
                if ((now - lastPreviewAutoRefreshMs >= 4_000L && movedFromOriginM >= 25.0) || (now - lastPreviewAutoRefreshMs >= 1_500L && movedFromOriginM >= 80.0)) {
                    lastPreviewAutoRefreshMs = now
                    previewRouteToPoint(
                        prevRoute.destPoint,
                        prevRoute.destName,
                        prevRoute.destSubtitle,
                        autoResumeNav = false,
                        silentOriginRefresh = true
                    )
                }
            }
        }
    }

    private fun recenterOnActiveLocation(showSourceToast: Boolean) {
        userExploringMap = false
        autoRelockHandler.removeCallbacks(clearExploreRunnable)
        if (isNavigating && isOverviewMode) {
            isOverviewMode = false
            btnRouteOverview.text = "Map"
        }
        applyCameraPreset(activeCamPresetIdx, showToast = false)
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
                                pkt.length = buf.size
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

    private fun parseAnyNmea(sentence: String): Triple<MapPt, Int?, Float?>? {
        return when {
            sentence.startsWith("\$GPRMC") || sentence.startsWith("\$GNRMC") -> parseNmeaRmc(sentence)
            sentence.startsWith("\$GPGGA") || sentence.startsWith("\$GNGGA") -> parseNmeaGga(sentence)
            else -> null
        }
    }

    private fun parseNmeaRmc(sentence: String): Triple<MapPt, Int?, Float?>? {
        val parts = sentence.split(",")
        if (parts.size < 9 || parts[2] != "A") return null
        val lat = nmeaToDecimal(parts[3], parts[4]) ?: return null
        val lon = nmeaToDecimal(parts[5], parts[6]) ?: return null
        val knots = parts[7].toDoubleOrNull() ?: 0.0
        val course = parts[8].toFloatOrNull()
        val kmh = (knots * 1.852).roundToInt().coerceAtLeast(0)
        return Triple(MapPt(lat, lon), if (kmh < 3) 0 else kmh, course)
    }

    private fun parseNmeaGga(sentence: String): Triple<MapPt, Int?, Float?>? {
        val parts = sentence.split(",")
        if (parts.size < 7 || parts[6].toIntOrNull().let { it == null || it <= 0 }) return null
        val lat = nmeaToDecimal(parts[2], parts[3]) ?: return null
        val lon = nmeaToDecimal(parts[4], parts[5]) ?: return null
        return Triple(MapPt(lat, lon), null, null)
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

    // ==================== UNIFIED ROAD RADAR (SPEED CAMS, RLVD, BREAKERS, TOLLS, EXITS) ====================

    private fun pushSpeedCamerasToMap() {
        if (!isAdded) return
        val wv = webMapView ?: return
        val ctx = requireContext()
        val json = SpeedCameraManager.toAllRadarGeoJsonString(ctx, currentLat, currentLon)
        wv.evaluateJavascript("window.setSpeedCameras && window.setSpeedCameras($json);", null)
    }

    private fun refreshOsmSpeedCamerasAsync(lat: Double, lon: Double) {
        if (!isAdded || !AppConfig.isSpeedCamAlertsEnabled(requireContext())) return
        if (speedCamOsmJob?.isActive == true) return
        speedCamOsmJob = lifecycleScope.launch {
            val ctx = context ?: return@launch
            val updated = SpeedCameraManager.refreshOsmCamerasIfNeeded(ctx, lat, lon)
            if (updated && isAdded) {
                pushSpeedCamerasToMap()
            }
        }
    }

    private fun refreshOsmHazardsAsync(lat: Double, lon: Double) {
        if (!isAdded) return
        val ctx = requireContext()
        val wantAny = AppConfig.isSpeedBreakerAlertsEnabled(ctx) ||
            AppConfig.isRlvdAlertsEnabled(ctx) ||
            AppConfig.isTollExitAlertsEnabled(ctx)
        if (!wantAny || hazardOsmJob?.isActive == true) return
        hazardOsmJob = lifecycleScope.launch {
            val c = context ?: return@launch
            val updated = SpeedCameraManager.refreshOsmHazardsIfNeeded(c, lat, lon)
            if (updated && isAdded) {
                pushSpeedCamerasToMap()
            }
        }
    }

    private fun evaluateSpeedCameras(lat: Double, lon: Double, bearingDeg: Float, speedKmh: Int) {
        if (!isAdded || !::speedCamBanner.isInitialized) return
        val ctx = requireContext()
        val alert = SpeedCameraManager.findApproachingRoadAlert(ctx, lat, lon, bearingDeg, speedKmh)
        if (alert == null) {
            speedCamBanner.isVisible = false
            return
        }
        val hz = alert.hazard
        val distM = alert.distanceMeters.roundToInt().coerceAtLeast(10)
        val distLabel = if (distM >= 1000) String.format(Locale.US, "%.1f km", distM / 1000.0) else "${distM}m"

        val (badgeBg, borderCol, bannerText, spokenMsg) = when (hz.type) {
            RoadHazardType.SPEED_CAM -> {
                val bg = if (alert.isUrgent) 0xF0DC2626.toInt() else 0xEA92400E.toInt()
                val br = if (alert.isUrgent) 0xFFFCA5A5.toInt() else 0xFFFDE68A.toInt()
                val pre = if (alert.isUrgent) "SLOW DOWN • " else "SPEED CAM • "
                val rDist = ((distM + 25) / 50 * 50).coerceAtLeast(50)
                val sp = if (alert.isUrgent) {
                    "Speed camera ahead in $rDist meters. Slow down to ${hz.speedLimitKmh}."
                } else {
                    "Speed camera ahead in $rDist meters, limit ${hz.speedLimitKmh}."
                }
                Quadruple(bg, br, "$pre${hz.name} • $distLabel • Limit ${hz.speedLimitKmh}", sp)
            }
            RoadHazardType.RLVD -> {
                val rDist = ((distM + 25) / 50 * 50).coerceAtLeast(50)
                Quadruple(
                    0xEEBE185D.toInt(),
                    0xFFF9A8D4.toInt(),
                    "RED-LIGHT CAM • ${hz.name} • $distLabel",
                    "Red light camera ahead in $rDist meters."
                )
            }
            RoadHazardType.CHECKPOST -> {
                val rDist = ((distM + 25) / 50 * 50).coerceAtLeast(50)
                Quadruple(
                    0xEE4338CA.toInt(),
                    0xFFA5B4FC.toInt(),
                    "CHECKPOST • ${hz.name} • $distLabel",
                    "Traffic checkpost ahead in $rDist meters."
                )
            }
            RoadHazardType.SPEED_BREAKER -> {
                val bg = if (alert.isUrgent) 0xEED97706.toInt() else 0xEA92400E.toInt()
                Quadruple(
                    bg,
                    0xFFFDE68A.toInt(),
                    "SPEED BREAKER • ${hz.name} • $distLabel",
                    "Speed breaker ahead."
                )
            }
            RoadHazardType.RAILWAY -> {
                Quadruple(
                    0xEEB45309.toInt(),
                    0xFFFEF08A.toInt(),
                    "RAILWAY CROSSING • ${hz.name} • $distLabel",
                    "Railway crossing ahead in $distM meters."
                )
            }
            RoadHazardType.TOLL -> {
                val kmSpoken = if (distM >= 1000) String.format(Locale.US, "%.1f kilometers", distM / 1000.0) else "$distM meters"
                Quadruple(
                    0xEE0369A1.toInt(),
                    0xFF7DD3FC.toInt(),
                    "TOLL PLAZA • ${hz.name} • $distLabel • FASTag",
                    "Toll plaza ahead in $kmSpoken. Keep FASTag lane ready."
                )
            }
            RoadHazardType.EXIT -> {
                val kmSpoken = if (distM >= 1000) String.format(Locale.US, "%.1f kilometers", distM / 1000.0) else "$distM meters"
                Quadruple(
                    0xEE047857.toInt(),
                    0xFF6EE7B7.toInt(),
                    "EXPWY EXIT • ${hz.name} • $distLabel",
                    "Expressway exit ahead in $kmSpoken."
                )
            }
        }

        speedCamBanner.background = AppConfig.roundedBg(ctx, badgeBg, 16, borderCol)
        speedCamBanner.text = bannerText
        speedCamBanner.isVisible = true

        val now = System.currentTimeMillis()
        val cooldownMs = if (hz.type == RoadHazardType.SPEED_BREAKER) 45_000L else 90_000L
        if (hz.id != lastSpeedCamSpokenId || (now - lastSpeedCamSpokenMs) > cooldownMs) {
            lastSpeedCamSpokenId = hz.id
            lastSpeedCamSpokenMs = now
            speakSpeedCamWarning(spokenMsg)
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun showPinSpeedCameraDialog() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tf = AppConfig.getTypeface(ctx)
        val activeTotal = SpeedCameraManager.getAllActiveHazards(ctx).size

        data class PinTile(
            val label: String,
            val sub: String = "",
            val iconRes: Int,
            val accentColor: Int,
            val highlightBg: Boolean = false,
            val onClick: () -> Unit
        )

        AppConfig.showMinimalDialog(ctx, "Pin Road Alert", "$activeTotal active on map", widthFrac = 0.54f) { dlg, body ->
            val gap = AppConfig.dp(ctx, 8, false)
            val tileMinH = AppConfig.dp(ctx, 96, false)
            val iconSz = (AppConfig.dp(ctx, 22, false) * AppConfig.getIconScale(ctx).coerceIn(0.85f, 1.35f)).toInt()

            fun renderTileGrid(tiles: List<PinTile>, cols: Int, backTitle: String?, onBack: (() -> Unit)?) {
                body.removeAllViews()
                if (backTitle != null && onBack != null) {
                    val backRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setOnClickListener { onBack() }
                    }
                    backRow.addView(ImageView(ctx).apply {
                        VektorIcons.set(this, R.drawable.ic_chevron_left)
                        setColorFilter(p.textPrimary)
                    }, LinearLayout.LayoutParams(AppConfig.dp(ctx, 20, false), AppConfig.dp(ctx, 20, false)).apply {
                        marginEnd = AppConfig.dp(ctx, 6, false)
                    })
                    backRow.addView(TextView(ctx).apply {
                        text = backTitle
                        textSize = AppConfig.sp(ctx, 13f)
                        typeface = tfBold
                        setTextColor(p.textPrimary)
                    })
                    body.addView(backRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })
                }

                tiles.chunked(cols).forEachIndexed { rIdx, rowTiles ->
                    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                    for (cIdx in 0 until cols) {
                        val tile = rowTiles.getOrNull(cIdx)
                        if (tile == null) {
                            row.addView(View(ctx), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (cIdx < cols - 1) marginEnd = gap
                            })
                            continue
                        }
                        val card = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            background = if (tile.highlightBg) {
                                AppConfig.roundedBg(ctx, p.primary, 14)
                            } else {
                                AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                            }
                            minimumHeight = tileMinH
                            setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 12, false))
                            setOnClickListener { tile.onClick() }
                        }
                        card.addView(ImageView(ctx).apply {
                            VektorIcons.set(this, tile.iconRes)
                            scaleType = ImageView.ScaleType.CENTER_INSIDE
                            setColorFilter(if (tile.highlightBg) p.onPrimary else tile.accentColor)
                            alpha = if (tile.highlightBg) 1f else 0.92f
                        }, LinearLayout.LayoutParams(iconSz, iconSz).apply {
                            bottomMargin = AppConfig.dp(ctx, 7, false)
                        })
                        card.addView(TextView(ctx).apply {
                            text = tile.label
                            textSize = AppConfig.sp(ctx, 12f)
                            typeface = tfBold
                            setTextColor(if (tile.highlightBg) p.onPrimary else p.textPrimary)
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        if (tile.sub.isNotBlank()) {
                            card.addView(TextView(ctx).apply {
                                text = tile.sub
                                textSize = AppConfig.sp(ctx, 10f)
                                typeface = tf
                                setTextColor(if (tile.highlightBg) p.onPrimary else p.textSecondary)
                                gravity = Gravity.CENTER
                                maxLines = 1
                            })
                        }
                        row.addView(card, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (cIdx < cols - 1) marginEnd = gap
                        })
                    }
                    body.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                        if (rIdx > 0) topMargin = gap
                    })
                }
            }

            fun showRootGrid() {
                val avgActive = manualAvgZoneLimitKmh > 0
                val rootTiles = listOf(
                    PinTile("Cameras", "Speed • RLVD • Post", R.drawable.ic_camera_radar, p.textPrimary) {
                        val camTiles = listOf(
                            PinTile("50 km/h", "Speed Cam", R.drawable.ic_camera_radar, p.textPrimary) {
                                SpeedCameraManager.addCustomCamera(ctx, currentLat, currentLon, 50, "Custom 50 km/h Cam")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned 50 km/h Speed Camera", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("60 km/h", "Speed Cam", R.drawable.ic_camera_radar, p.textPrimary) {
                                SpeedCameraManager.addCustomCamera(ctx, currentLat, currentLon, 60, "Custom 60 km/h Cam")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned 60 km/h Speed Camera", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("80 km/h", "Speed Cam", R.drawable.ic_camera_radar, p.textPrimary) {
                                SpeedCameraManager.addCustomCamera(ctx, currentLat, currentLon, 80, "Custom 80 km/h Cam")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned 80 km/h Speed Camera", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("100 km/h", "Speed Cam", R.drawable.ic_camera_radar, p.textPrimary) {
                                SpeedCameraManager.addCustomCamera(ctx, currentLat, currentLon, 100, "Custom 100 km/h Cam")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned 100 km/h Speed Camera", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("Red-Light", "RLVD Cam", R.drawable.ic_traffic, p.textPrimary) {
                                SpeedCameraManager.addCustomHazard(ctx, currentLat, currentLon, RoadHazardType.RLVD, "Custom RLVD Camera")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned Red-Light Camera", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("Checkpost", "Traffic Post", R.drawable.ic_checkpost, p.textPrimary) {
                                SpeedCameraManager.addCustomHazard(ctx, currentLat, currentLon, RoadHazardType.CHECKPOST, "Custom Checkpost")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned Traffic Checkpost", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            }
                        )
                        renderTileGrid(camTiles, cols = 3, backTitle = "Cameras & Enforcement", onBack = { showRootGrid() })
                    },
                    PinTile("Hazards", "Breaker • Rail • Toll", R.drawable.ic_speed_breaker, p.textPrimary) {
                        val hazTiles = listOf(
                            PinTile("Breaker", "Speed Bump", R.drawable.ic_speed_breaker, p.textPrimary) {
                                SpeedCameraManager.addCustomHazard(ctx, currentLat, currentLon, RoadHazardType.SPEED_BREAKER, "Custom Speed Breaker")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned Speed Breaker", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("Railway", "Crossing", R.drawable.ic_railway, p.textPrimary) {
                                SpeedCameraManager.addCustomHazard(ctx, currentLat, currentLon, RoadHazardType.RAILWAY, "Railway Crossing")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned Railway Crossing", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            },
                            PinTile("Toll Plaza", "FASTag", R.drawable.ic_toll, p.textPrimary) {
                                SpeedCameraManager.addCustomHazard(ctx, currentLat, currentLon, RoadHazardType.TOLL, "Custom Toll Plaza")
                                pushSpeedCamerasToMap()
                                Toast.makeText(ctx, "Pinned Toll Plaza", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            }
                        )
                        renderTileGrid(hazTiles, cols = 3, backTitle = "Road Hazards & Tolls", onBack = { showRootGrid() })
                    },
                    PinTile(
                        label = if (avgActive) "Stop Zone" else "Avg Zone",
                        sub = if (avgActive) "${manualAvgZoneLimitKmh} km/h Active" else "Start 100 km/h",
                        iconRes = R.drawable.ic_avg_zone,
                        accentColor = if (avgActive) p.onPrimary else p.textPrimary,
                        highlightBg = avgActive
                    ) {
                        if (manualAvgZoneLimitKmh > 0) {
                            manualAvgZoneLimitKmh = 0
                            avgZoneDistMeters = 0.0
                            avgZoneElapsedMs = 0L
                            updateAvgSpeedZonePillUi()
                            Toast.makeText(ctx, "Manual Avg Speed Zone stopped", Toast.LENGTH_SHORT).show()
                        } else {
                            manualAvgZoneLimitKmh = 100
                            avgZoneDistMeters = 0.0
                            avgZoneElapsedMs = 0L
                            updateAvgSpeedZonePillUi()
                            Toast.makeText(ctx, "Manual Avg Speed Zone started (100 km/h)", Toast.LENGTH_SHORT).show()
                        }
                        dlg.dismiss()
                    },
                    PinTile("Remove Pin", "Nearest 600m", R.drawable.ic_trash_pin, p.textSecondary) {
                        val removed = SpeedCameraManager.removeNearestCustomPin(ctx, currentLat, currentLon, 600f)
                        if (removed != null) {
                            pushSpeedCamerasToMap()
                            Toast.makeText(ctx, "Removed custom pin: $removed", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(ctx, "No custom pin within 600m", Toast.LENGTH_SHORT).show()
                        }
                        dlg.dismiss()
                    }
                )
                renderTileGrid(rootTiles, cols = 2, backTitle = null, onBack = null)
            }

            showRootGrid()
        }
    }

    // ==================== AVERAGE SPEED ZONE TRACKER (SECTION CONTROL) ====================

    private fun updateAvgSpeedZoneFromStep(lat: Double, lon: Double, stepM: Double, dtMs: Long, nowMs: Long) {
        if (!isAdded || !::avgSpeedZonePill.isInitialized) return
        val ctx = requireContext()
        if (!AppConfig.isAvgSpeedZoneEnabled(ctx) && manualAvgZoneLimitKmh <= 0) {
            activeAvgZone = null
            avgSpeedZonePill.isVisible = false
            return
        }
        val detected = if (AppConfig.isAvgSpeedZoneEnabled(ctx)) {
            SpeedCameraManager.findActiveAvgSpeedZone(lat, lon)
        } else {
            null
        }
        if (detected != null) {
            if (activeAvgZone?.id != detected.id) {
                activeAvgZone = detected
                avgZoneDistMeters = 0.0
                avgZoneElapsedMs = 0L
                lastAvgZoneWarnMs = 0L
            }
            if (stepM > 0.0 && dtMs > 0L) {
                avgZoneDistMeters += stepM
                avgZoneElapsedMs += dtMs
            }
        } else if (manualAvgZoneLimitKmh > 0) {
            activeAvgZone = null
            if (stepM > 0.0 && dtMs > 0L) {
                avgZoneDistMeters += stepM
                avgZoneElapsedMs += dtMs
            }
        } else {
            activeAvgZone = null
            avgZoneDistMeters = 0.0
            avgZoneElapsedMs = 0L
        }
        updateAvgSpeedZonePillUi(nowMs)
    }

    private fun updateAvgSpeedZonePillUi(nowMs: Long = System.currentTimeMillis()) {
        if (!isAdded || !::avgSpeedZonePill.isInitialized) return
        val ctx = requireContext()
        val zoneName: String
        val limit: Int
        val autoZone = activeAvgZone
        if (autoZone != null) {
            zoneName = autoZone.name
            limit = autoZone.limitKmh
        } else if (manualAvgZoneLimitKmh > 0) {
            zoneName = "Manual Section"
            limit = manualAvgZoneLimitKmh
        } else {
            avgSpeedZonePill.isVisible = false
            return
        }

        val km = avgZoneDistMeters / 1000.0
        val hrs = avgZoneElapsedMs / 3_600_000.0
        val avgKmh = if (hrs > 0.0015 && km > 0.04) (km / hrs).roundToInt().coerceIn(0, 220) else currentSpeedKmh

        val (bg, border) = when {
            avgKmh > limit + 2 -> 0xF0DC2626.toInt() to 0xFFFCA5A5.toInt()
            avgKmh >= limit - 4 -> 0xEED97706.toInt() to 0xFFFDE68A.toInt()
            else -> 0xEE15803D.toInt() to 0xFF86EFAC.toInt()
        }
        avgSpeedZonePill.background = AppConfig.roundedBg(ctx, bg, 14, border)
        avgSpeedZonePill.text = String.format(Locale.US, "AVG ZONE %d / %d km/h • %s (%.1f km)", avgKmh, limit, zoneName, km)
        avgSpeedZonePill.isVisible = true

        if (avgKmh > limit + 2 && km >= 0.35 && (nowMs - lastAvgZoneWarnMs) > 65_000L) {
            lastAvgZoneWarnMs = nowMs
            speakSpeedCamWarning("Average speed is $avgKmh. Section limit is $limit.")
        }
    }

    private fun showAvgSpeedZoneDialog() {
        if (!isAdded) return
        val ctx = requireContext()
        val items = listOf(
            "Reset Current Zone Average",
            "Set Manual Zone: 80 km/h",
            "Set Manual Zone: 100 km/h",
            "Set Manual Zone: 120 km/h",
            "Stop Manual Zone"
        )
        AppConfig.showMinimalListDialog(ctx, "Average Speed Zone", items) { which ->
            when (which) {
                0 -> {
                    avgZoneDistMeters = 0.0
                    avgZoneElapsedMs = 0L
                    updateAvgSpeedZonePillUi()
                }
                1 -> { manualAvgZoneLimitKmh = 80; avgZoneDistMeters = 0.0; avgZoneElapsedMs = 0L; updateAvgSpeedZonePillUi() }
                2 -> { manualAvgZoneLimitKmh = 100; avgZoneDistMeters = 0.0; avgZoneElapsedMs = 0L; updateAvgSpeedZonePillUi() }
                3 -> { manualAvgZoneLimitKmh = 120; avgZoneDistMeters = 0.0; avgZoneElapsedMs = 0L; updateAvgSpeedZonePillUi() }
                else -> { manualAvgZoneLimitKmh = 0; avgZoneDistMeters = 0.0; avgZoneElapsedMs = 0L; updateAvgSpeedZonePillUi() }
            }
        }
    }

    // ==================== SMART CNG RANGE BAR & REFILL TRACKER ====================

    private fun updateCngRangePillUi() {
        if (!isAdded || !::cngRangePill.isInitialized) return
        val ctx = requireContext()
        val enabled = AppConfig.isCngRangeBarEnabled(ctx)
        cngRangePill.isVisible = enabled
        updateTelemetryBarVisibility()
        if (!enabled) return
        val fullKm = AppConfig.getCngFullRangeKm(ctx).toDouble()
        val drivenKm = cngTankDrivenMeters / 1000.0
        val remKm = (fullKm - drivenKm).coerceAtLeast(0.0)
        val lowThresh = AppConfig.getCngLowAlertKm(ctx).toDouble()
        val p = AppConfig.getPalette(ctx)

        val textCol = when {
            remKm <= 12.0 -> 0xFFEF4444.toInt()
            remKm <= lowThresh -> 0xFFF59E0B.toInt()
            else -> p.textPrimary
        }
        cngRangePill.background = ColorDrawable(Color.TRANSPARENT)
        cngRangePill.setTextColor(textCol)
        cngRangePill.text = String.format(Locale.US, "CNG ~%d km", remKm.roundToInt())

        if (remKm <= lowThresh && drivenKm > 5.0 && !AppConfig.isCngLowAlertFired(ctx)) {
            AppConfig.setCngLowAlertFired(ctx, true)
            speakSpeedCamWarning("Low CNG range. About ${remKm.roundToInt()} kilometers remaining.")
            Toast.makeText(ctx, "Low CNG (~${remKm.roundToInt()} km left) — Tap CNG for nearby pumps", Toast.LENGTH_LONG).show()
        }
    }

    fun showCngRangeDialog() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val fullKm = AppConfig.getCngFullRangeKm(ctx)
        val drivenKm = (cngTankDrivenMeters / 1000.0).toFloat()
        val remKm = (fullKm - drivenKm).coerceAtLeast(0f)
        val lastMil = AppConfig.getCngLastMileageKmPerKg(ctx)
        val avgMil = AppConfig.getCngAvgMileageKmPerKg(ctx)
        val refills = AppConfig.getCngRefillCount(ctx)

        AppConfig.showMinimalDialog(ctx, "CNG Range & Refill", String.format(Locale.US, "~%.0f km left of %.0f km", remKm, fullKm), widthFrac = 0.54f) { dlg, body ->
            val statsTv = TextView(ctx).apply {
                text = buildString {
                    appendLine(String.format(Locale.US, "Driven This Tank: %.1f km", drivenKm))
                    if (refills > 0 && avgMil > 0f) {
                        append(String.format(Locale.US, "Mileage: Last %.1f km/kg • Avg %.1f km/kg (%d refills)", lastMil, avgMil, refills))
                    } else {
                        append("Enter kg filled on refill to track km/kg mileage.")
                    }
                }
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(p.textSecondary)
            }
            body.addView(statsTv, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })

            val kgInput = EditText(ctx).apply {
                hint = "Optional: CNG filled (kg, e.g. 8.5)"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
                setTextColor(p.textPrimary)
                setHintTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 13f)
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 9, false))
            }
            body.addView(kgInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 8, false) })

            val rangeInput = EditText(ctx).apply {
                hint = "Full-tank range in km (default 180)"
                setText(fullKm.roundToInt().toString())
                inputType = InputType.TYPE_CLASS_NUMBER
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
                setTextColor(p.textPrimary)
                setHintTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 13f)
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 9, false))
            }
            body.addView(rangeInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 12, false) })

            val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnFull = Button(ctx).apply {
                text = "CNG Full"
                isAllCaps = false
                typeface = tfBold
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(Color.WHITE)
                background = AppConfig.roundedBg(ctx, 0xFF16A34A.toInt(), 12)
                setOnClickListener {
                    rangeInput.text.toString().toFloatOrNull()?.let { AppConfig.setCngFullRangeKm(ctx, it) }
                    val kg = kgInput.text.toString().toFloatOrNull() ?: 0f
                    val mil = AppConfig.recordCngRefill(ctx, kg)
                    cngTankDrivenMeters = 0.0
                    updateCngRangePillUi()
                    val msg = if (mil > 0f) {
                        String.format(Locale.US, "CNG Reset • %.1f km/kg", mil)
                    } else {
                        "CNG Tank Reset (${AppConfig.getCngFullRangeKm(ctx).roundToInt()} km)"
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                }
            }
            val btnSave = AppConfig.makeMinimalDialogBtn(ctx, "Save Range") {
                rangeInput.text.toString().toFloatOrNull()?.let {
                    AppConfig.setCngFullRangeKm(ctx, it)
                    updateCngRangePillUi()
                    Toast.makeText(ctx, "Full-tank range saved: ${it.roundToInt()} km", Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                }
            }
            val btnPumps = AppConfig.makeMinimalDialogBtn(ctx, "CNG Pumps", primary = true) {
                dlg.dismiss()
                openNearbyCngFinder()
            }
            val gap = AppConfig.dp(ctx, 6, false)
            btnRow.addView(btnFull, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
            btnRow.addView(btnSave, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
            btnRow.addView(btnPumps, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(btnRow, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // ==================== SPEED-SENSITIVE VOLUME (AUTO GALA) ====================

    private fun updateAutoGalaVolume(speedKmh: Int, nowMs: Long) {
        if (!isAdded) return
        val ctx = requireContext()
        val am = audioManager ?: return
        if (!AppConfig.isAutoGalaEnabled(ctx)) {
            restoreAutoGalaBaseVolume()
            return
        }
        val curVol = try { am.getStreamVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { return }
        val maxVol = try { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { return }
        if (maxVol <= 2) return

        // If user manually turned steering wheel / headunit volume, adopt it cleanly without fighting
        if (galaBaseVol < 0 || (galaLastAppliedVol >= 0 && curVol != galaLastAppliedVol)) {
            galaBaseVol = (curVol - galaAppliedOffset).coerceIn(0, maxVol)
            galaLastAppliedVol = curVol
        }

        val maxSteps = when (AppConfig.getAutoGalaStrength(ctx)) {
            0 -> 2
            2 -> 4
            else -> 3
        }
        // Speed bands with 5 km/h downward hysteresis to prevent flicker
        val targetOffset = when {
            speedKmh >= 105 || (galaAppliedOffset >= 3 && speedKmh >= 100) -> maxSteps
            speedKmh >= 84 || (galaAppliedOffset >= 2 && speedKmh >= 79) -> (maxSteps - 1).coerceAtLeast(1)
            speedKmh >= 62 || (galaAppliedOffset >= 1 && speedKmh >= 56) -> 1
            else -> 0
        }.coerceIn(0, maxSteps)

        if (targetOffset == galaAppliedOffset) return
        if (nowMs - galaLastAdjustMs < 4_500L) return

        // Step smoothly by 1 notch at a time
        val nextOffset = if (targetOffset > galaAppliedOffset) galaAppliedOffset + 1 else galaAppliedOffset - 1
        val nextVol = (galaBaseVol + nextOffset).coerceIn(0, maxVol)
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
            galaAppliedOffset = nextOffset
            galaLastAppliedVol = nextVol
            galaLastAdjustMs = nowMs
        } catch (_: Exception) {
        }
    }

    fun restoreAutoGalaBaseVolume() {
        val am = audioManager ?: return
        if (galaBaseVol >= 0 && galaAppliedOffset > 0) {
            try {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, galaBaseVol.coerceIn(0, maxVol), 0)
            } catch (_: Exception) {}
        }
        galaAppliedOffset = 0
        galaLastAppliedVol = -1
        galaBaseVol = -1
    }

    // ==================== OBD-II LIVE ENGINE HEALTH & DTC SCANNER ====================

    private fun attachObdListenerAndStart() {
        val ctx = context ?: return
        Obd2Manager.setListener { data ->
            latestObdData = data
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                updateObdPillUi(data)
                evaluateObdSafetyAlerts(data)
            }
        }
        Obd2Manager.startIfEnabled(ctx)
        updateObdPillUi(Obd2Manager.latest)
    }

    fun refreshObdConnection() {
        val ctx = context ?: return
        Obd2Manager.startIfEnabled(ctx)
        updateObdPillUi(Obd2Manager.latest)
    }

    private fun updateObdPillUi(data: ObdLiveData = latestObdData) {
        if (!isAdded || !::obdPill.isInitialized) return
        val ctx = requireContext()
        if (!AppConfig.isObdEnabled(ctx)) {
            obdPill.isVisible = false
            updateTelemetryBarVisibility()
            return
        }
        val p = AppConfig.getPalette(ctx)
        val overheatC = AppConfig.getObdOverheatTempC(ctx)
        val temp = data.coolantTempC
        val volts = data.batteryVolts
        val rpm = data.rpm

        val isOverheat = temp != null && temp >= overheatC
        val isLowVolt = volts != null && volts < 11.8f && (rpm == null || rpm > 400)
        val isHighVolt = volts != null && volts > 15.1f

        val textCol = when {
            isOverheat || isLowVolt || isHighVolt -> 0xFFEF4444.toInt()
            data.connected -> p.textPrimary
            else -> p.textSecondary
        }
        obdPill.background = ColorDrawable(Color.TRANSPARENT)
        obdPill.setTextColor(textCol)
        obdPill.text = if (data.connected) {
            val parts = mutableListOf<String>()
            temp?.let { parts.add("${it}°C") }
            volts?.let { parts.add(String.format(Locale.US, "%.1fV", it)) }
            rpm?.let { parts.add(if (it >= 1000) String.format(Locale.US, "%.1fk", it / 1000.0) else "$it") }
            if (parts.isEmpty()) "OBD Live" else parts.joinToString(" ")
        } else {
            "OBD ${data.status.take(14)}"
        }
        obdPill.isVisible = true
        updateTelemetryBarVisibility()
    }

    private fun evaluateObdSafetyAlerts(data: ObdLiveData) {
        if (!isAdded || !data.connected) return
        val ctx = requireContext()
        val now = System.currentTimeMillis()
        if (now - lastObdAlertMs < 45_000L) return
        val overheatC = AppConfig.getObdOverheatTempC(ctx)
        val temp = data.coolantTempC
        val volts = data.batteryVolts
        val rpm = data.rpm ?: 0

        when {
            temp != null && temp >= overheatC -> {
                lastObdAlertMs = now
                speakSpeedCamWarning("Warning. Engine coolant temperature is $temp degrees. Check overheating.")
                Toast.makeText(ctx, "ENGINE OVERHEAT ALERT: ${temp}°C!", Toast.LENGTH_LONG).show()
            }
            volts != null && volts < 11.8f && rpm > 400 -> {
                lastObdAlertMs = now
                speakSpeedCamWarning("Warning. Low battery voltage, ${String.format(Locale.US, "%.1f", volts)} volts.")
                Toast.makeText(ctx, "LOW BATTERY / ALTERNATOR: ${String.format(Locale.US, "%.1fV", volts)}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openObdDevicePicker() {
        if (!isAdded) return
        val ctx = requireContext()
        if (!Obd2Manager.hasBluetoothPermission(ctx)) {
            Toast.makeText(ctx, "Please allow Bluetooth permission to scan paired OBD-II adapters.", Toast.LENGTH_LONG).show()
            (activity as? MainActivity)?.requestBluetoothPermissionForObd()
            return
        }
        val paired = Obd2Manager.getPairedDevices(ctx)
        if (paired.isEmpty()) {
            AppConfig.showMinimalConfirmDialog(
                ctx,
                "No Paired Bluetooth Devices",
                "Pair your ELM327 OBD-II dongle in Android Bluetooth Settings (PIN 1234 or 0000), then select it here.",
                "Bluetooth Settings"
            ) {
                try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
            }
            return
        }
        val labels = paired.map { dev ->
            val tag = if (dev.likelyObd) " [OBD]" else ""
            "${dev.name}$tag (${dev.address})"
        }
        AppConfig.showMinimalListDialog(ctx, "Select ELM327 Adapter", labels) { which ->
            val chosen = paired[which]
            AppConfig.setObdDeviceAddress(ctx, chosen.address)
            AppConfig.setObdDeviceName(ctx, chosen.name)
            AppConfig.setObdEnabled(ctx, true)
            refreshObdConnection()
            Toast.makeText(ctx, "Connecting to ${chosen.name}...", Toast.LENGTH_SHORT).show()
        }
    }

    fun openObdDiagnostics() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val d = Obd2Manager.latest

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = AppConfig.dp(ctx, 16, false)
            setPadding(pad, pad, pad, pad)
        }
        val liveTv = TextView(ctx).apply {
            text = buildString {
                appendLine("Adapter: ${d.deviceName.ifBlank { AppConfig.getObdDeviceName(ctx).ifBlank { "Not Selected" } }}")
                appendLine("Status: ${d.status}")
                appendLine("Coolant Temp: ${d.coolantTempC?.let { "${it}°C" } ?: "--"} (Alarm >= ${AppConfig.getObdOverheatTempC(ctx)}°C)")
                appendLine("Battery Voltage: ${d.batteryVolts?.let { String.format(Locale.US, "%.2f V", it) } ?: "--"}")
                appendLine("Engine RPM: ${d.rpm?.toString() ?: "--"}")
                appendLine("Throttle: ${d.throttlePct?.let { "$it%" } ?: "--"}  •  Load: ${d.engineLoadPct?.let { "$it%" } ?: "--"}")
            }
            textSize = AppConfig.sp(ctx, 13f)
            setTextColor(p.textPrimary)
        }
        root.addView(liveTv)

        val dtcTv = TextView(ctx).apply {
            text = "Tap 'Scan DTCs' to read Check Engine error codes from your ECU."
            textSize = AppConfig.sp(ctx, 12f)
            setTextColor(p.textSecondary)
            setPadding(0, AppConfig.dp(ctx, 10, false), 0, AppConfig.dp(ctx, 10, false))
        }
        root.addView(dtcTv)

        val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnScan = Button(ctx).apply {
            text = "Scan DTCs"
            isAllCaps = false
            typeface = tfBold
            setTextColor(p.onPrimary)
            background = AppConfig.roundedBg(ctx, p.primary, 12)
            setOnClickListener {
                dtcTv.text = "Reading ECU trouble codes (Mode 03)..."
                lifecycleScope.launch {
                    val res = Obd2Manager.readDtcCodes()
                    if (!isAdded) return@launch
                    res.onSuccess { list ->
                        if (list.isEmpty()) {
                            dtcTv.text = "No stored Check Engine DTC error codes! Engine looks healthy."
                            dtcTv.setTextColor(0xFF16A34A.toInt())
                        } else {
                            dtcTv.text = list.joinToString("\n") { "${it.code}: ${it.description}" }
                            dtcTv.setTextColor(0xFFEF4444.toInt())
                        }
                    }.onFailure { err ->
                        dtcTv.text = "Scan failed: ${err.message}"
                        dtcTv.setTextColor(0xFFF59E0B.toInt())
                    }
                }
            }
        }
        val btnClear = Button(ctx).apply {
            text = "Clear DTCs"
            isAllCaps = false
            typeface = tfBold
            setTextColor(Color.WHITE)
            background = AppConfig.roundedBg(ctx, 0xFFDC2626.toInt(), 12)
            setOnClickListener {
                AppConfig.showMinimalConfirmDialog(
                    ctx,
                    title = "Clear Check Engine Codes?",
                    message = "This sends OBD-II Mode 04 to clear stored DTCs and reset the Check Engine Light.",
                    confirmText = "Clear",
                    destructive = true
                ) {
                    dtcTv.text = "Clearing ECU codes (Mode 04)..."
                    lifecycleScope.launch {
                        val res = Obd2Manager.clearDtcCodes()
                        if (!isAdded) return@launch
                        res.onSuccess { ok ->
                            dtcTv.text = if (ok) "DTCs cleared successfully!" else "ECU acknowledged clear command."
                            dtcTv.setTextColor(0xFF16A34A.toInt())
                        }.onFailure { err ->
                            dtcTv.text = "Clear failed: ${err.message}"
                            dtcTv.setTextColor(0xFFF59E0B.toInt())
                        }
                    }
                }
            }
        }
        btnRow.addView(btnScan, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        btnRow.addView(btnClear, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(btnRow)

        AppConfig.showMinimalDialog(ctx, "OBD-II Engine Health", null, widthFrac = 0.54f) { dlg, body ->
            body.addView(root, LinearLayout.LayoutParams(-1, -2))
            val foot = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnPick = AppConfig.makeMinimalDialogBtn(ctx, "Select Adapter") {
                dlg.dismiss()
                openObdDevicePicker()
            }
            val btnClose = AppConfig.makeMinimalDialogBtn(ctx, "Close") { dlg.dismiss() }
            foot.addView(btnPick, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
            foot.addView(btnClose, LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(foot, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 10, false) })
        }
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
        val scroll = ScrollView(ctx).apply { addView(listBox) }
        container.addView(scroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 260, false)).apply {
            topMargin = AppConfig.dp(ctx, 8, false)
        })

        val dlg = AppConfig.showMinimalDialog(ctx, "Nearby CNG Stations", null, widthFrac = 0.56f) { _, body ->
            body.addView(container, LinearLayout.LayoutParams(-1, -2))
        }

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
                        previewRouteToPoint(MapPt(st.lat, st.lon), st.name, st.subtitle)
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
                listBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 12, false) })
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
                    cngTankDrivenMeters += stepM
                    if (nowMs - lastTripPersistMs >= 15_000L) {
                        lastTripPersistMs = nowMs
                        AppConfig.saveTripStats(requireContext(), tripDistanceMeters.toFloat(), tripActiveMs, tripMaxSpeedKmh)
                    }
                    if (nowMs - lastCngPersistMs >= 15_000L) {
                        lastCngPersistMs = nowMs
                        AppConfig.setCngTankDrivenMeters(requireContext(), cngTankDrivenMeters.toFloat())
                    }
                    updateTripMeterPillUi()
                    updateCngRangePillUi()
                    updateAvgSpeedZoneFromStep(lat, lon, stepM, dtMs, nowMs)
                }
            }
        }
        updateAvgSpeedZoneFromStep(lat, lon, 0.0, 0L, nowMs)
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
        if (enabled) {
            val km = tripDistanceMeters / 1000.0
            tripMeterPill.text = String.format(Locale.US, "%.1f km • %s", km, formatTripDuration(tripActiveMs))
        }
        updateTelemetryBarVisibility()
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
        AppConfig.showMinimalConfirmDialog(
            ctx,
            title = "Trip Meter",
            message = msg,
            confirmText = "Reset Trip",
            destructive = true
        ) {
            tripDistanceMeters = 0.0
            tripActiveMs = 0L
            tripMaxSpeedKmh = 0
            AppConfig.resetTripStats(ctx)
            updateTripMeterPillUi()
            Toast.makeText(ctx, "Trip meter reset to 0.0 km", Toast.LENGTH_SHORT).show()
        }
    }

    // ==================== MINIMALIST MATERIAL YOU APPEARANCE ====================

    fun applyAppearance() {
        if (!isAdded || !::searchBar.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val grey = AppConfig.isGreyNow(ctx)
        val dark = AppConfig.isNightNow(ctx)
        if (::btnThemeToggle.isInitialized) {
            val themeIcon = when {
                grey -> R.drawable.ic_theme_grey
                dark -> R.drawable.ic_theme_moon
                else -> R.drawable.ic_theme_sun
            }
            VektorIcons.set(btnThemeToggle, themeIcon)
            btnThemeToggle.background = AppConfig.floatingSurfaceBg(ctx, p, 12)
            btnThemeToggle.setColorFilter(p.textPrimary)
        }
        updateVoiceModeButton()
        if (::btnMapFullscreen.isInitialized) {
            val isFull = (activity as? MainActivity)?.isMapFullscreen() ?: false
            VektorIcons.set(btnMapFullscreen, if (isFull) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
            btnMapFullscreen.background = AppConfig.floatingSurfaceBg(ctx, p, 12)
            btnMapFullscreen.setColorFilter(p.textPrimary)
        }
        val pushRouteAfterTheme = if (lastTrafficRouteGeoJson.isNotBlank()) {
            "window.setTrafficRoute && window.setTrafficRoute($lastTrafficRouteGeoJson);"
        } else ""
        webMapView?.evaluateJavascript(pushRouteAfterTheme + "window.setMapDarkTheme && window.setMapDarkTheme($dark, $grey);", null)

        val padH = AppConfig.dp(ctx, 10)
        val padV = AppConfig.dp(ctx, 5)

        val scaledTopH = AppConfig.dp(ctx, 32, true)
        if (::mapTimePill.isInitialized) {
            mapTimePill.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
            mapTimePill.setTextColor(p.textPrimary)
            mapTimePill.textSize = AppConfig.sp(ctx, 12f)
            mapTimePill.typeface = tfBold
            mapTimePill.includeFontPadding = false
            mapTimePill.gravity = Gravity.CENTER
            mapTimePill.setPadding(AppConfig.dp(ctx, 11, true), 0, AppConfig.dp(ctx, 11, true), 0)
            (mapTimePill.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = scaledTopH
                lp.gravity = Gravity.CENTER_VERTICAL
                mapTimePill.layoutParams = lp
            }
        }
        if (::trafficDelayPill.isInitialized) {
            trafficDelayPill.textSize = AppConfig.sp(ctx, 11.5f)
            trafficDelayPill.typeface = tfBold
            trafficDelayPill.setPadding(AppConfig.dp(ctx, 11), AppConfig.dp(ctx, 5), AppConfig.dp(ctx, 11), AppConfig.dp(ctx, 5))
            if (!AppConfig.isTrafficDelayPillEnabled(ctx)) trafficDelayPill.isVisible = false
        }
        VektorTokens.applySearchBarChrome(searchBar, ctx, p)
        if (::searchMicBtnRef.isInitialized && searchMicBtnRef is ImageButton) {
            VektorTokens.styleSearchIconBtn(searchMicBtnRef as ImageButton, ctx, p)
        }
        if (::searchGoBtnRef.isInitialized) {
            VektorTokens.styleSearchIconBtn(searchGoBtnRef, ctx, p)
        }
        if (::navCollapsedSearchBtn.isInitialized) {
            val topSz = VektorTokens.barHeightPx(ctx)
            val pad6 = AppConfig.dp(ctx, 6, true)
            navCollapsedSearchBtn.scaleType = ImageView.ScaleType.CENTER_INSIDE
            navCollapsedSearchBtn.background = AppConfig.floatingSurfaceBg(ctx, p, VektorTokens.PILL_RADIUS)
            navCollapsedSearchBtn.setColorFilter(p.textPrimary)
            navCollapsedSearchBtn.setPadding(pad6, pad6, pad6, pad6)
            (navCollapsedSearchBtn.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.width = topSz
                lp.height = topSz
                navCollapsedSearchBtn.layoutParams = lp
            }
        }
        syncNavSearchCollapseState()
        (speedCard.parent as? View)?.let { sc ->
            (sc.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = scaledTopH
                sc.layoutParams = lp
            }
        }

        speedCard.setPadding(AppConfig.dp(ctx, 12), 0, AppConfig.dp(ctx, 12), 0)

        speedLimitSign.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(AppConfig.dp(ctx, 4, false), 0xFFDC2626.toInt())
        }
        speedLimitSign.textSize = AppConfig.sp(ctx, 13.5f)
        speedLimitSign.typeface = tfBold
        updateSpeedometerAndSign(currentSpeedKmh)

        applyNavBannerPosition()
        navBannerCard.background = AppConfig.surfaceBg(ctx, p, 16)
        val navPadH = AppConfig.dp(ctx, 12)
        val navPadV = AppConfig.dp(ctx, 7)
        navBannerCard.setPadding(navPadH, navPadV, AppConfig.dp(ctx, 8), navPadV)
        val navMaxTextW = AppConfig.dp(ctx, 220)
        navBannerText.setTextColor(p.textPrimary)
        navBannerText.textSize = AppConfig.sp(ctx, 12.5f)
        navBannerText.typeface = tfBold
        navBannerText.maxWidth = navMaxTextW
        navSubText.setTextColor(p.textSecondary)
        navSubText.textSize = AppConfig.sp(ctx, 10f)
        navSubText.maxWidth = navMaxTextW
        val navBtnPadH = AppConfig.dp(ctx, 10)
        val navBtnPadV = AppConfig.dp(ctx, 5)
        btnRouteOverview.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnRouteOverview.setTextColor(p.textPrimary)
        btnRouteOverview.setPadding(navBtnPadH, navBtnPadV, navBtnPadH, navBtnPadV)
        btnRouteOverview.textSize = AppConfig.sp(ctx, 11f)
        btnRouteOverview.typeface = tfBold
        btnStopNav.background = AppConfig.roundedBg(ctx, 0xFFEF4444.toInt(), 999)
        btnStopNav.setTextColor(Color.WHITE)
        btnStopNav.setPadding(AppConfig.dp(ctx, 9), navBtnPadV, AppConfig.dp(ctx, 9), navBtnPadV)
        btnStopNav.textSize = AppConfig.sp(ctx, 11f)
        btnStopNav.typeface = tfBold

        viaStopBar.background = AppConfig.roundedBg(ctx, 0xEB92400E.toInt(), 14)
        viaStopBar.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 6, false))
        viaStopText.textSize = AppConfig.sp(ctx, 12f)
        viaStopText.typeface = tfBold
        btnRemoveStop.background = AppConfig.roundedBg(ctx, 0xFF78350F.toInt(), 10)
        btnRemoveStop.textSize = AppConfig.sp(ctx, 11f)
        btnRemoveStop.setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false))

        addStopPanel.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
        addStopPanel.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false))
        ((addStopPanel.getChildAt(0) as? LinearLayout)?.getChildAt(1) as? ImageButton)?.let { closeBtn ->
            closeBtn.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
            closeBtn.setColorFilter(p.textPrimary)
        }
        ((addStopPanel.getChildAt(1) as? LinearLayout)?.let { row ->
            (row.getChildAt(1) as? ImageButton)?.let { micBtn ->
                micBtn.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
                micBtn.setColorFilter(p.textPrimary)
                micBtn.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val mp = AppConfig.dp(ctx, 8, false)
                micBtn.setPadding(mp, mp, mp, mp)
            }
            (row.getChildAt(2) as? ImageButton)?.let { goBtn ->
                goBtn.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
                goBtn.setColorFilter(p.textPrimary)
                goBtn.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val gp = AppConfig.dp(ctx, 8, false)
                goBtn.setPadding(gp, gp, gp, gp)
            }
        })
        addStopInput.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
        addStopInput.setPadding(AppConfig.dp(ctx, 12, false), 0, AppConfig.dp(ctx, 12, false), 0)
        addStopInput.includeFontPadding = false
        addStopInput.gravity = Gravity.CENTER_VERTICAL
        addStopInput.setTextColor(p.textPrimary)
        addStopInput.setHintTextColor(p.textSecondary)
        addStopInput.textSize = AppConfig.sp(ctx, 12f)

        btnAddStopNav.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnAddStopNav.setColorFilter(p.textPrimary)

        previewCard.background = AppConfig.floatingSurfaceBg(ctx, p, 16)
        previewCard.setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false))
        previewTitle.setTextColor(p.textPrimary)
        previewTitle.textSize = AppConfig.sp(ctx, 13.5f)
        previewTitle.typeface = tfBold
        previewMeta.setTextColor(p.textSecondary)
        if (::previewLoadingPb.isInitialized) previewLoadingPb.indeterminateTintList = ColorStateList.valueOf(p.primary)
        if (::previewLoadingLbl.isInitialized) {
            previewLoadingLbl.setTextColor(p.primary)
            previewLoadingLbl.typeface = tfBold
        }
        previewMeta.textSize = AppConfig.sp(ctx, 11f)
        VektorTokens.applyTabularDigits(previewMeta)
        btnStartNav.background = AppConfig.roundedBg(ctx, p.primary, 999)
        btnStartNav.setTextColor(p.onPrimary)
        btnStartNav.typeface = tfBold
        btnClosePreview.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnClosePreview.setTextColor(p.textPrimary)

        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textSecondary)
        searchInput.textSize = AppConfig.sp(ctx, 12.5f)
        searchInput.typeface = tf
        searchInput.includeFontPadding = false
        searchInput.gravity = Gravity.CENTER_VERTICAL

        speedText.textSize = AppConfig.sp(ctx, 15.5f)
        speedText.typeface = tfBold
        speedText.includeFontPadding = false
        speedText.gravity = Gravity.CENTER
        unitText.textSize = AppConfig.sp(ctx, 10.5f)
        unitText.typeface = tf
        unitText.includeFontPadding = false
        unitText.gravity = Gravity.CENTER

        val railSz = railButtonSizePx(ctx)
        val iconScale = AppConfig.getIconScale(ctx)
        val targetGlyphPx = (AppConfig.dp(ctx, 20, false) * iconScale).toInt()
        val railIconPad = ((railSz - targetGlyphPx) / 2).coerceIn(AppConfig.dp(ctx, 3, false), (railSz * 0.36f).toInt())

        val allRightIconBtns = listOfNotNull(
            if (::btnCarAvatarToggle.isInitialized) btnCarAvatarToggle else null,
            if (::btnViewMode.isInitialized) btnViewMode else null,
            if (::btnRecenterRef.isInitialized) btnRecenterRef else null,
            if (::btnTrafficToggle.isInitialized) btnTrafficToggle else null,
            if (::btnPinCam.isInitialized) btnPinCam else null,
            if (::btnThemeToggle.isInitialized) btnThemeToggle else null,
            if (::btnVoiceMode.isInitialized) btnVoiceMode else null,
            if (::btnMapFullscreen.isInitialized) btnMapFullscreen else null
        )
        allRightIconBtns.forEach { b ->
            b.scaleType = ImageView.ScaleType.FIT_CENTER
            b.setPadding(railIconPad, railIconPad, railIconPad, railIconPad)
            (b.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.width = railSz
                lp.height = railSz
                b.layoutParams = lp
            }
            b.requestLayout()
        }
        listOf(btnCarAvatarToggle, btnRecenterRef, btnPinCam).forEach { b ->
            b.background = AppConfig.floatingSurfaceBg(ctx, p, 12)
            b.setColorFilter(p.textPrimary)
        }
        updateTrafficChipLabel()
        updateVoiceModeButton()

        updateViewModeChipStyle()
        if (::btnRailMore.isInitialized) {
            btnRailMore.typeface = tfBold
            (btnRailMore.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.width = railSz
                lp.height = railSz
                btnRailMore.layoutParams = lp
            }
            btnRailMore.requestLayout()
        }
        applyRightRailSimpleVisibility()
        updateTelemetryBarVisibility()

        speedCamBanner.textSize = AppConfig.sp(ctx, 12f)
        speedCamBanner.typeface = tfBold
        speedCamBanner.setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6))

        avgSpeedZonePill.textSize = AppConfig.sp(ctx, 11.5f)
        avgSpeedZonePill.typeface = tfBold
        avgSpeedZonePill.setPadding(AppConfig.dp(ctx, 11), AppConfig.dp(ctx, 5), AppConfig.dp(ctx, 11), AppConfig.dp(ctx, 5))
        updateAvgSpeedZonePillUi()

        telemetryBar.background = AppConfig.floatingSurfaceBg(ctx, p, VektorTokens.PILL_RADIUS)
        telemetryBar.setPadding(AppConfig.dp(ctx, 11, true), 0, AppConfig.dp(ctx, 11, true), 0)
        (telemetryBar.layoutParams as? ViewGroup.LayoutParams)?.let { lp ->
            lp.height = VektorTokens.barHeightPx(ctx)
            telemetryBar.layoutParams = lp
        }
        telemetrySep1.setTextColor(p.textSecondary)
        telemetrySep2.setTextColor(p.textSecondary)
        if (::telemetrySep3.isInitialized) telemetrySep3.setTextColor(p.textSecondary)
        if (::telemetrySep4.isInitialized) telemetrySep4.setTextColor(p.textSecondary)
        liteNavView?.invalidate()

        tripMeterPill.background = null
        tripMeterPill.setTextColor(p.textPrimary)
        tripMeterPill.textSize = AppConfig.sp(ctx, 11f)
        tripMeterPill.typeface = tfBold
        tripMeterPill.includeFontPadding = false
        tripMeterPill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        updateTripMeterPillUi()

        cngRangePill.background = null
        cngRangePill.textSize = AppConfig.sp(ctx, 11f)
        cngRangePill.typeface = tfBold
        cngRangePill.includeFontPadding = false
        cngRangePill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        updateCngRangePillUi()

        obdPill.background = null
        obdPill.textSize = AppConfig.sp(ctx, 11f)
        obdPill.typeface = tfBold
        obdPill.includeFontPadding = false
        obdPill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        updateObdPillUi()
        updateTelemetryBarVisibility()

        pushSpeedCamerasToMap()

        gpsBadge.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
        gpsBadge.textSize = AppConfig.sp(ctx, 10.5f)
        gpsBadge.typeface = tfBold
        gpsBadge.setPadding(AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 4))
        updateGpsBadgeUi()
    }

    fun refreshMap() {
        autoRelockHandler.removeCallbacks(mapResizeDebouncedRunnable)
        autoRelockHandler.postDelayed(mapResizeDebouncedRunnable, 60L)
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

            val lastHwGps = if (hasDeviceHwGps) try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: Exception) { null } else null
            val lastFused = if (Build.VERSION.SDK_INT >= 31 && providers.contains(LocationManager.FUSED_PROVIDER)) {
                try { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) } catch (_: Exception) { null }
            } else null
            val lastNet = if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
                try { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { null }
            } else null

            fun android.location.Location.isRecentSeed(): Boolean {
                val ageNs = android.os.SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos
                return ageNs in 0L..300_000_000_000L
            }
            val seedLoc = when {
                lastHwGps != null && lastHwGps.isRecentSeed() && lastHwGps.accuracy <= 150f -> Triple(lastHwGps, "GPS", 4)
                lastFused != null && lastFused.isRecentSeed() && lastFused.accuracy <= netCap -> Triple(lastFused, "Fused", 2)
                lastNet != null && lastNet.isRecentSeed() && lastNet.accuracy <= netCap -> Triple(lastNet, "Wi-Fi", 1)
                else -> null
            }
            seedLoc?.let { (loc, label, prio) ->
                applyCapturedLocation(
                    loc.latitude, loc.longitude, null,
                    if (loc.hasBearing()) loc.bearing else null,
                    loc.accuracy, label, priority = prio
                )
            }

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
                fetchAccurateIpLocationFallbackIfNeeded()
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    try {
                        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
                    } catch (_: SecurityException) {
                    }
                }
            }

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
        if (isDefaultEmulatorMountainView(location.latitude, location.longitude)) {
            fetchAccurateIpLocationFallbackIfNeeded()
            return
        }
        val prov = location.provider ?: return
        val acc = if (location.hasAccuracy()) location.accuracy else 999f
        val netCap = if (hasDeviceHwGps) 150f else 800f

        when {
            prov == LocationManager.GPS_PROVIDER -> {
                val maxGpsAcc = if (location.hasSpeed() && location.speed > 1.2f) 300f else 150f
                if (acc > maxGpsAcc) return
                val rawKmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt().coerceAtLeast(0) else 0
                val kmh = if (rawKmh < 5) 0 else rawKmh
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
                    if (r < 5) 0 else r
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

    fun setMapRenderActive(active: Boolean) {
        val wv = webMapView ?: return
        if (active) {
            wv.onResume()
            wv.resumeTimers()
        } else {
            wv.onPause()
        }
    }

    override fun onResume() {
        super.onResume()
        webMapView?.onResume()
        val lm = locationManager ?: (requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager)
        if (lm != null && lm.isLocationEnabled && !locationListenersActive) {
            startHardwareGpsUpdates()
        } else {
            updateGpsBadgeUi()
        }
    }

    override fun onPause() {
        super.onPause()
        webMapView?.onPause()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        autoRelockHandler.removeCallbacksAndMessages(null)
        hotspotTcpJob?.cancel()
        hotspotUdpJob?.cancel()
        placeSuggestJob?.cancel()
        addStopSearchJob?.cancel()
        roadLimitJob?.cancel()
        routeTrafficJob?.cancel()
        routeTrafficRefreshJob?.cancel()
        speedCamOsmJob?.cancel()
        hazardOsmJob?.cancel()
        cngSearchJob?.cancel()
        overviewAltRefreshJob?.cancel()
        routePreviewJob?.cancel()
        offlineDownloadJob?.cancel()
        restoreAutoGalaBaseVolume()
        Obd2Manager.setListener(null)
        Obd2Manager.stop()
        context?.let {
            AppConfig.saveTripStats(it, tripDistanceMeters.toFloat(), tripActiveMs, tripMaxSpeedKmh)
            AppConfig.setCngTankDrivenMeters(it, cngTankDrivenMeters.toFloat())
        }
        gnssCallback?.let { cb ->
            try { locationManager?.unregisterGnssStatusCallback(cb) } catch (_: Exception) {}
        }
        gnssCallback = null
        locationManager?.removeUpdates(this)
        locationListenersActive = false
        ttsReady = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        releaseTtsAudioFocus()
        webMapView?.let { wv ->
            wv.loadUrl("about:blank")
            wv.destroy()
        }
        webMapView = null
    }
}


/**
 * Native 60fps 3D Sketchfab Car Overlay for the Zero-WebGL Android 9 Map Engine.
 * Draws the user's real 3D car model (Elite i20 / selected vehicle) with live Low/High Beam
 * headlight cones, taillight/brake glow, and speed-based smoke/dust particles in both 3D Chase
 * and 2D Top-Down modes without needing WebGL2.
 */
