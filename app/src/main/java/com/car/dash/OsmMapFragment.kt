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
    private lateinit var btnViewMode: Button
    private lateinit var btnLiteNavToggle: Button
    private lateinit var btnPinCam: ImageButton
    private lateinit var btnThemeToggle: ImageButton
    private lateinit var btnWeather: ImageButton
    private lateinit var btnVoiceMode: ImageButton
    private lateinit var btnMapFullscreen: ImageButton
    private lateinit var btnRailMore: Button
    private var railExpandedInSimpleMode: Boolean = false
    private lateinit var weatherOverlay: MapWeatherOverlayView
    private var weatherFetchJob: Job? = null
    private var isPickingOfflineArea: Boolean = false
    private var navTripStartMeters: Double = 0.0
    private var navTripStartMs: Long = 0L
    private var navTripMaxKmh: Int = 0
    private var tripSummaryOverlay: FrameLayout? = null
    private lateinit var overviewAltRoutesBar: LinearLayout
    private var overviewAltRefreshJob: Job? = null
    private lateinit var mapTimePill: android.widget.TextClock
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
    private lateinit var weatherTempPill: TextView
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
        CamPreset("Close", 19.2, 20.1, 56f),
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
        currentLocSource = "GPS Locking..."
        tripDistanceMeters = AppConfig.getTripDistanceMeters(ctx).toDouble()
        tripActiveMs = AppConfig.getTripActiveMs(ctx)
        tripMaxSpeedKmh = AppConfig.getTripMaxSpeedKmh(ctx)
        cngTankDrivenMeters = AppConfig.getCngTankDrivenMeters(ctx).toDouble()

        mapRoot = FrameLayout(ctx)

        val startLite = AppConfig.isLiteNavMapEnabled(ctx)
        if (!startLite) {
            ensureWebMapInitialized(ctx)
        }
        liteNavView = LiteNavCanvasView(ctx).apply {
            visibility = if (startLite) View.VISIBLE else View.GONE
            setPerspective3D(!AppConfig.isMapPerformanceMode(ctx))
            setTrafficVisible(AppConfig.isTrafficLayerEnabled(ctx))
            onUserExploreChanged = { exploring -> userExploringMap = exploring }
            if (startLite) updateCarState(currentLat, currentLon, currentBearing, currentSpeedKmh.toFloat())
        }
        mapRoot.addView(liteNavView, FrameLayout.LayoutParams(-1, -1))
        weatherOverlay = MapWeatherOverlayView(ctx).apply {
            visibility = View.GONE
            elevation = 0f
        }
        mapRoot.addView(weatherOverlay, FrameLayout.LayoutParams(-1, -1))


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
                        pinPickerOverlay.isVisible = false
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
        // WebView HTML is lazy-loaded inside ensureWebMapInitialized() only when Full Map mode is active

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
        val btnGo = makeIconBtn(ctx, R.drawable.ic_search, "Search") {
            hideKeyboard(searchInput)
            val q = searchInput.text?.toString().orEmpty().trim()
            if (q.isEmpty()) showRecentPlacesDropdown() else schedulePlaceSuggestions(q)
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        searchBar.addView(btnClearSearch, LinearLayout.LayoutParams(AppConfig.dp(ctx, 32), AppConfig.dp(ctx, 32)).apply { marginStart = AppConfig.dp(ctx, 2) })
        searchBar.addView(btnMic, LinearLayout.LayoutParams(AppConfig.dp(ctx, 36), AppConfig.dp(ctx, 36)).apply { marginStart = AppConfig.dp(ctx, 4) })
        searchBar.addView(btnGo, LinearLayout.LayoutParams(AppConfig.dp(ctx, 36), AppConfig.dp(ctx, 36)).apply { marginStart = AppConfig.dp(ctx, 6) })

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
        speedText = TextView(ctx).apply { text = "0" }
        unitText = TextView(ctx).apply { text = "km/h" }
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
        val signSz = AppConfig.dp(ctx, 42)
        speedCluster.addView(speedLimitSign, LinearLayout.LayoutParams(signSz, signSz).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        speedCluster.addView(speedCard, LinearLayout.LayoutParams(-2, AppConfig.dp(ctx, 42, false)))

        // Active Turn-by-Turn Maneuver Banner
        navBannerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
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
            textSize = AppConfig.sp(ctx, 13.5f)
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 10, false))
            setOnClickListener { showChooseOriginDialog() }
        }
        previewTitle = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false))
        }
        endpointsCol.addView(btnOriginPill, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 4, false) })
        endpointsCol.addView(previewTitle, LinearLayout.LayoutParams(-1, -2))

        btnSwapOriginDest = TextView(ctx).apply {
            text = "⇅"
            textSize = AppConfig.sp(ctx, 18f)
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            gravity = Gravity.CENTER
            minWidth = AppConfig.dp(ctx, 44, false)
            minHeight = AppConfig.dp(ctx, 64, false)
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false))
            setOnClickListener { swapOriginAndDestination() }
        }
        endpointsRow.addView(endpointsCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        endpointsRow.addView(btnSwapOriginDest, LinearLayout.LayoutParams(AppConfig.dp(ctx, 46, false), LinearLayout.LayoutParams.MATCH_PARENT))
        previewCard.addView(endpointsRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 4, false) })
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
            val pb = ProgressBar(ctx).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(0xFF0A84FF.toInt())
            }
            val lbl = TextView(ctx).apply {
                text = "Calculating best route..."
                textSize = 13f
                setTextColor(0xFF60A5FA.toInt())
                setTypeface(null, Typeface.BOLD)
            }
            addView(pb, LinearLayout.LayoutParams(AppConfig.dp(ctx, 20, false), AppConfig.dp(ctx, 20, false)).apply {
                rightMargin = AppConfig.dp(ctx, 10, false)
            })
            addView(lbl, LinearLayout.LayoutParams(-2, -2))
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
        btnRecenterRef = makeIconBtn(ctx, R.drawable.ic_gps, "Camera Zoom / Recenter") { handleCameraOrRecenterTap() }

        // 1-Tap ⚡ Lite 60 FPS Native Map HUD <-> Full Map Toggle
        btnLiteNavToggle = Button(ctx).apply {
            text = if (AppConfig.isLiteNavMapEnabled(ctx)) "⚡" else "MAP"
            isAllCaps = false
            maxLines = 1
            isSingleLine = true
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                val nextLite = !AppConfig.isLiteNavMapEnabled(ctx)
                AppConfig.setLiteNavMapEnabled(ctx, nextLite)
                applyMapRenderMode()
                Toast.makeText(
                    ctx,
                    if (nextLite) "⚡ Lite 60 FPS Native Map" else "🗺 Full Map Mode",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        // 1-Tap 2D Performance Mode <-> 3D Map Mode Toggle
        btnViewMode = Button(ctx).apply {
            text = "2D"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                val nextPerf = !AppConfig.isMapPerformanceMode(ctx)
                AppConfig.setMapPerformanceMode(ctx, nextPerf)
                applyPerformanceMode(nextPerf)
                Toast.makeText(
                    ctx,
                    if (nextPerf) "Performance Mode: 2D Top-Down" else "3D Map Mode",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        btnTrafficToggle = makeIconBtn(ctx, R.drawable.ic_traffic, "Toggle Live Traffic") {
            val next = !AppConfig.isTrafficLayerEnabled(ctx)
            AppConfig.setTrafficLayerEnabled(ctx, next)
            liteNavView?.setTrafficVisible(next)
            webMapView?.evaluateJavascript("window.setTrafficVisible && window.setTrafficVisible($next);", null)
            updateTrafficChipLabel()
            Toast.makeText(ctx, if (next) "Live Traffic: ON" else "Live Traffic: OFF", Toast.LENGTH_SHORT).show()
        }

        btnPinCam = makeIconBtn(ctx, R.drawable.ic_pin_add, "Pin Road Alert") {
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
            val nextMode = AppConfig.cycleDayGreyNight(ctx)
            (activity as? MainActivity)?.applyGlobalAppearance(rebuildSettings = true)
            val lbl = when (nextMode) {
                ThemeMode.LIGHT -> "Day Mode"
                ThemeMode.GREY -> "Grey Mode"
                else -> "Night Mode"
            }
            Toast.makeText(ctx, lbl, Toast.LENGTH_SHORT).show()
        }

        btnWeather = makeIconBtn(ctx, R.drawable.ic_weather, "Tap: Weather FX • Hold: Forecast") {
            val nextOn = !AppConfig.isWeatherEffectsEnabled(ctx)
            AppConfig.setWeatherEffectsEnabled(ctx, nextOn)
            syncWeatherOverlay()
            updateWeatherButtonUi()
            Toast.makeText(ctx, if (nextOn) "Weather Effects: ON (Hold for Forecast)" else "Weather Effects: OFF (Hold for Forecast)", Toast.LENGTH_SHORT).show()
        }.apply {
            setOnLongClickListener {
                showWeatherForecastDialog()
                true
            }
        }
        btnVoiceMode = makeIconBtn(ctx, R.drawable.ic_voice_full, "Voice Guidance Mode") {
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
            Toast.makeText(ctx, "Voice: ${next.label}", Toast.LENGTH_SHORT).show()
        }

        btnMapFullscreen = makeIconBtn(ctx, R.drawable.ic_fullscreen, "Toggle Map Fullscreen") {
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

        val pillPadH = AppConfig.dp(ctx, 8, false)
        val pillPadV = AppConfig.dp(ctx, 8, false)
        val pillMinH = AppConfig.dp(ctx, 36, false)
        tripMeterPill = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            minHeight = pillMinH
            setPadding(pillPadH, pillPadV, pillPadH, pillPadV)
            elevation = AppConfig.dp(ctx, 3, false).toFloat()
            setOnClickListener { showTripMeterDialog() }
        }

        cngRangePill = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            minHeight = pillMinH
            setPadding(pillPadH, pillPadV, pillPadH, pillPadV)
            elevation = AppConfig.dp(ctx, 3, false).toFloat()
            setOnClickListener { showCngRangeDialog() }
        }

        obdPill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            minHeight = pillMinH
            setPadding(pillPadH, pillPadV, pillPadH, pillPadV)
            elevation = AppConfig.dp(ctx, 3, false).toFloat()
            setOnClickListener { openObdDiagnostics() }
        }

        hwTelemetryPill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            minHeight = pillMinH
            setPadding(pillPadH, pillPadV, pillPadH, pillPadV)
            elevation = AppConfig.dp(ctx, 3, false).toFloat()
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
            toggleAddStopPanel()
        }.apply {
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 6, false).toFloat()
        }

        btnRailMore = Button(ctx).apply {
            text = "•••"
            isAllCaps = false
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
            }
        }
        val railSz = AppConfig.dp(ctx, 38)
        val railGap = AppConfig.dp(ctx, 6, false)
        // Secondary buttons on TOP so tapping ••• expands UPWARDS while ••• stays pinned at the very bottom
        mapRightRail.addView(btnMapFullscreen, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnVoiceMode, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnWeather, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnPinCam, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnTrafficToggle, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnViewMode, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnAddStopNav, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnLiteNavToggle, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnRecenterRef, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnThemeToggle, LinearLayout.LayoutParams(railSz, railSz).apply { bottomMargin = railGap })
        mapRightRail.addView(btnRailMore, LinearLayout.LayoutParams(railSz, railSz))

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
        val topBarH = AppConfig.dp(ctx, 42, false)
        topRow.addView(mapTimePill, LinearLayout.LayoutParams(-2, topBarH).apply { marginEnd = AppConfig.dp(ctx, 8) })
        topRow.addView(searchBar, LinearLayout.LayoutParams(0, topBarH, 1f).apply { marginEnd = AppConfig.dp(ctx, 8) })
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
        weatherTempPill = TextView(ctx).apply {
            visibility = View.GONE
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { showWeatherForecastDialog() }
        }
        telemetryBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = AppConfig.dp(ctx, 38, false)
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
        telemetryBar.addView(weatherTempPill, LinearLayout.LayoutParams(-2, -2))

        val telemetryScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(telemetryBar, ViewGroup.LayoutParams(-2, -2))
        }

        val bottomBarRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottomBarRow.addView(telemetryScroll, LinearLayout.LayoutParams(0, -2, 1f))

        overviewAltRoutesBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            elevation = AppConfig.dp(ctx, 8, false).toFloat()
        }

        val bottomStack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        bottomStackRef = bottomStack
        bottomStack.addView(previewCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6) })
        bottomStack.addView(overviewAltRoutesBar, LinearLayout.LayoutParams(-1, -2).apply {
            marginEnd = AppConfig.dp(ctx, 56, false)
            bottomMargin = AppConfig.dp(ctx, 8, false)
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
        mapRoot.addView(
            mapRightRail,
            FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply {
                marginEnd = AppConfig.dp(ctx, 10, false)
                bottomMargin = AppConfig.dp(ctx, 14, false)
            }
        )
        mapRoot.addView(
            bottomStack,
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )

        applyAppearance()
        applyMapRenderMode()
        updateTrafficChipLabel()
        updateViewModeChipStyle()
        updateLiteNavChipStyle()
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

    private fun ensureWebMapInitialized(ctx: Context): WebView {
        webMapView?.let { return it }
        // Single Unified OpenFreeMap (MapLibre GL) WebView Engine
        val dragSlopPx = AppConfig.dp(ctx, 12, false).toFloat()
        var wvDownX = 0f
        var wvDownY = 0f
        webMapView = WebView(ctx).apply {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            settings.loadsImagesAutomatically = true
            settings.blockNetworkImage = false
            @Suppress("DEPRECATION")
            try { settings.setRenderPriority(android.webkit.WebSettings.RenderPriority.HIGH) } catch (_: Exception) {}
            webViewClient = object : android.webkit.WebViewClient() {
                private val tileClient = TurboNetwork.playbackClient
                private val mapDiskCacheDir = java.io.File(ctx.filesDir, "vektor_map_cache").apply { mkdirs() }
                private val diskWriteExec = java.util.concurrent.Executors.newSingleThreadExecutor()
                private val bgTilePrefetchExec = java.util.concurrent.Executors.newFixedThreadPool(3)
                private val inflightTiles = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
                private val ramTileCache = object : android.util.LruCache<String, ByteArray>(24 * 1024 * 1024) {
                    override fun sizeOf(key: String, value: ByteArray): Int = value.size
                }
                private var diskTrimCounter = 0

                private fun cacheKey(url: String): String {
                    val md = java.security.MessageDigest.getInstance("SHA-1")
                    val d = md.digest(url.toByteArray(Charsets.UTF_8))
                    val sb = StringBuilder(d.size * 2)
                    for (b in d) sb.append(String.format("%02x", b))
                    return sb.toString()
                }

                private fun guessVectorMime(url: String): Pair<String, String?> {
                    val clean = url.substringBefore("?").lowercase()
                    return when {
                        clean.endsWith(".json") || clean.contains("/styles/") -> "application/json" to "UTF-8"
                        clean.endsWith(".pbf") || clean.endsWith(".mvt") -> "application/x-protobuf" to null
                        clean.endsWith(".png") -> "image/png" to null
                        clean.endsWith(".webp") -> "image/webp" to null
                        clean.endsWith(".jpg") || clean.endsWith(".jpeg") -> "image/jpeg" to null
                        else -> "application/octet-stream" to null
                    }
                }

                private fun scheduleDiskWrite(file: java.io.File, bytes: ByteArray) {
                    diskWriteExec.execute {
                        try {
                            val tmp = java.io.File(mapDiskCacheDir, file.name + ".tmp")
                            tmp.writeBytes(bytes)
                            tmp.renameTo(file)
                            diskTrimCounter++
                            if (diskTrimCounter % 80 == 0) {
                                val files = mapDiskCacheDir.listFiles() ?: return@execute
                                var total = 0L
                                for (f in files) total += f.length()
                                val maxBytes = 120L * 1024L * 1024L
                                if (total > maxBytes) {
                                    files.sortBy { it.lastModified() }
                                    for (f in files) {
                                        if (total <= (96L * 1024L * 1024L)) break
                                        total -= f.length()
                                        f.delete()
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): android.webkit.WebResourceResponse? {
                    val u = request?.url?.toString() ?: return null
                    if (u.contains("/__vektor_local__/")) {
                        val assetRel = u.substringAfter("/__vektor_local__/").substringBefore("?")
                        val mime = when {
                            assetRel.endsWith(".js") -> "application/javascript"
                            assetRel.endsWith(".css") -> "text/css"
                            assetRel.endsWith(".glb") -> "model/gltf-binary"
                            else -> "application/octet-stream"
                        }
                        return try {
                            val enc = if (assetRel.endsWith(".glb")) null else "UTF-8"
                            val resp = android.webkit.WebResourceResponse(mime, enc, ctx.assets.open(assetRel))
                            resp.responseHeaders = mapOf("Access-Control-Allow-Origin" to "*")
                            resp
                        } catch (_: Exception) { null }
                    }
                    // Hyper-fast dual-tier RAM (24 MB) + persistent Disk (120 MB) cache for Ola Maps & OpenFreeMap vector tiles, styles, glyphs & sprites
                    val isCacheableVector = (u.startsWith("https://tiles.openfreemap.org/") || u.startsWith("https://api.olamaps.io/tiles/"))
                    if (isCacheableVector && (request?.method == null || request.method.equals("GET", ignoreCase = true))) {
                        val (mime, enc) = guessVectorMime(u)
                        val key = cacheKey(u.replace(Regex("([?&])api_key=[^&]*"), "$1"))
                        val corsHeaders = mapOf(
                            "Access-Control-Allow-Origin" to "*",
                            "Cache-Control" to "public, max-age=604800"
                        )
                        ramTileCache.get(key)?.let { cached ->
                            val r = android.webkit.WebResourceResponse(mime, enc, java.io.ByteArrayInputStream(cached))
                            r.responseHeaders = corsHeaders
                            return r
                        }
                        val diskFile = java.io.File(mapDiskCacheDir, key)
                        if (diskFile.exists() && diskFile.length() > 16L) {
                            try {
                                val bytes = diskFile.readBytes()
                                if (bytes.size <= 2 * 1024 * 1024) ramTileCache.put(key, bytes)
                                diskFile.setLastModified(System.currentTimeMillis())
                                val r = android.webkit.WebResourceResponse(mime, enc, java.io.ByteArrayInputStream(bytes))
                                r.responseHeaders = corsHeaders
                                return r
                            } catch (_: Exception) {}
                        }
                        // ZERO IO-thread stall: on cold cache miss, let Chromium's multi-socket C++ stack fetch in parallel
                        // while our background pool silently warms RAM + Disk for <1ms instant loads next time!
                        if (AppConfig.isNetworkOnline(ctx) && inflightTiles.add(key)) {
                            bgTilePrefetchExec.execute {
                                try {
                                    val req = okhttp3.Request.Builder()
                                        .url(u)
                                        .header("User-Agent", "VektorCarDash/${AppConfig.APP_VERSION} (com.car.dash)")
                                        .build()
                                    val resp = tileClient.newCall(req).execute()
                                    if (resp.isSuccessful) {
                                        val bytes = resp.body?.bytes()
                                        resp.close()
                                        if (bytes != null && bytes.isNotEmpty()) {
                                            if (bytes.size <= 2 * 1024 * 1024) ramTileCache.put(key, bytes)
                                            scheduleDiskWrite(diskFile, bytes)
                                        }
                                    } else {
                                        resp.close()
                                    }
                                } catch (_: Exception) {
                                } finally {
                                    inflightTiles.remove(key)
                                }
                            }
                        }
                    }
                    val m = Regex("tile\\.openstreetmap\\.(?:org|de)/(\\d+)/(\\d+)/(\\d+)\\.png").find(u)
                    if (m != null) {
                        val z = m.groupValues[1].toIntOrNull() ?: return null
                        val x = m.groupValues[2].toIntOrNull() ?: return null
                        val y = m.groupValues[3].toIntOrNull() ?: return null
                        val f = OfflineMapManager.tileFile(ctx, z, x, y)
                        if (f.exists() && f.length() > 512L) {
                            return try {
                                android.webkit.WebResourceResponse("image/png", null, java.io.FileInputStream(f))
                            } catch (_: Exception) { null }
                        }
                        if (!AppConfig.isNetworkOnline(ctx)) {
                            val emptyPng = android.util.Base64.decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=",
                                android.util.Base64.DEFAULT
                            )
                            return android.webkit.WebResourceResponse("image/png", null, java.io.ByteArrayInputStream(emptyPng))
                        }
                        // Fetch OSM tile with compliant identifying User-Agent so OSM never blocks Android WebView with 403!
                        try {
                            val req = okhttp3.Request.Builder()
                                .url(u)
                                .header("User-Agent", "VektorCarDash/${AppConfig.APP_VERSION} (com.car.dash)")
                                .build()
                            val resp = tileClient.newCall(req).execute()
                            if (resp.isSuccessful) {
                                val bytes = resp.body?.bytes()
                                resp.close()
                                if (bytes != null && bytes.size > 200) {
                                    return android.webkit.WebResourceResponse("image/png", null, java.io.ByteArrayInputStream(bytes))
                                }
                            } else {
                                resp.close()
                            }
                        } catch (_: Exception) {}
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }
            addJavascriptInterface(object {
                @JavascriptInterface
                fun onZeroWebGlActivated(active: Boolean) {
                    activity?.runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        usingZeroWebGlEngine = active
                    }
                }

                @JavascriptInterface
                fun getI20GlbBase64(): String {
                    return cachedI20GlbBase64 ?: try {
                        ctx.assets.open("cars/i20.glb").use {
                            Base64.encodeToString(it.readBytes(), Base64.NO_WRAP)
                        }.also { cachedI20GlbBase64 = it }
                    } catch (_: Exception) { "" }
                }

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
                            autoRelockHandler.removeCallbacks(clearExploreRunnable)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (userExploringMap && !isOverviewMode && !isPickingOfflineArea && !isPickingOriginPin) {
                            autoRelockHandler.removeCallbacks(clearExploreRunnable)
                            autoRelockHandler.postDelayed(clearExploreRunnable, 3500L)
                        }
                    }
                }
                false
            }
        }
        val wv = webMapView!!
        wv.visibility = View.VISIBLE
        mapRoot.addView(wv, 0, FrameLayout.LayoutParams(-1, -1))
        wv.onResume()
        wv.requestLayout()
        loadOpenFreeMapHtml(wv)
        wv.postDelayed({
            if (!isAdded || AppConfig.isLiteNavMapEnabled(requireContext())) return@postDelayed
            if (lastTrafficRouteGeoJson.isNotBlank()) {
                wv.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($lastTrafficRouteGeoJson);", null)
            }
            val (z, pitch) = computeCameraParams(currentSpeedKmh)
            wv.evaluateJavascript("window.resumeChaseCamera && window.resumeChaseCamera($z, $pitch, $currentLat, $currentLon, $currentBearing);", null)
        }, 1200L)
        return wv
    }

    fun applyMapRenderMode() {
        if (!isAdded) return
        val lite = AppConfig.isLiteNavMapEnabled(requireContext())
        liteNavView?.visibility = if (lite) View.VISIBLE else View.GONE
        if (lite) {
            webMapView?.let { wv ->
                try {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.onPause()
                    mapRoot.removeView(wv)
                    wv.destroy()
                } catch (_: Exception) {}
                webMapView = null
            }
            liteNavView?.updateCarState(currentLat, currentLon, currentBearing, currentSpeedKmh.toFloat())
            val r = pendingRoute
            if (r != null) {
                val nextPt = r.steps.getOrNull(activeStepIdx)?.point
                liteNavView?.updateRoute(r.points.map { it.latitude to it.longitude }, nextPt?.let { it.latitude to it.longitude }, r.destPoint.latitude to r.destPoint.longitude, r.destName)
            }
        } else {
            val wv = ensureWebMapInitialized(requireContext())
            wv.visibility = View.VISIBLE
            wv.onResume()
            wv.requestLayout()
            wv.invalidate()
        }
        updateLiteNavChipStyle()
        applyRightRailSimpleVisibility()
        syncWeatherOverlay()
    }

    private fun updateLiteNavChipStyle() {
        if (!isAdded || !::btnLiteNavToggle.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val lite = AppConfig.isLiteNavMapEnabled(ctx)
        btnLiteNavToggle.text = if (lite) "⚡" else "MAP"
        btnLiteNavToggle.background = if (lite) {
            AppConfig.roundedBg(ctx, p.primary, 12)
        } else {
            AppConfig.floatingSurfaceBg(ctx, p, 12)
        }
        btnLiteNavToggle.setTextColor(if (lite) p.onPrimary else p.textPrimary)
    }

    fun setLeftDockHidden(hidden: Boolean) {
        if (::mapTimePill.isInitialized) {
            mapTimePill.isVisible = hidden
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
        syncWeatherOverlay()
    }

    private fun updateViewModeChipStyle() {
        if (!isAdded || !::btnViewMode.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val perf2D = AppConfig.isMapPerformanceMode(ctx)
        btnViewMode.text = if (perf2D) "2D" else "3D"
        btnViewMode.background = if (!perf2D) {
            AppConfig.roundedBg(ctx, p.primary, 12)
        } else {
            AppConfig.floatingSurfaceBg(ctx, p, 12)
        }
        btnViewMode.setTextColor(if (!perf2D) p.onPrimary else p.textPrimary)
    }

    private fun applyCameraPreset(idx: Int, showToast: Boolean) {
        if (!isAdded) return
        activeCamPresetIdx = ((idx % cameraPresets.size) + cameraPresets.size) % cameraPresets.size
        val preset = cameraPresets[activeCamPresetIdx]
        userExploringMap = false
        autoRelockHandler.removeCallbacks(clearExploreRunnable)

        liteNavView?.setCameraPreset(activeCamPresetIdx)
        val (zoom, pitch) = computeCameraParams(currentSpeedKmh)
        val brg = currentBearing
        webMapView?.evaluateJavascript(
            "window.applyCamPreset && window.applyCamPreset($zoom, $pitch, $currentLat, $currentLon, $brg);",
            null
        )
        if (showToast && isAdded) {
            Toast.makeText(requireContext(), "Camera: ${preset.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleCameraOrRecenterTap() {
        if (!isAdded) return
        if (isNavigating && isOverviewMode) {
            isOverviewMode = false
            btnRouteOverview.text = "Overview"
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
        isPickingOfflineArea = true
        userExploringMap = true
        autoRelockHandler.removeCallbacks(clearExploreRunnable)
        webMapView?.evaluateJavascript("window.setAreaSelectionMode && window.setAreaSelectionMode(true);", null)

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

        // Show speedometer only when moving (non-zero >= 2 km/h); show speed limit only when driving >= 15 km/h
        val showSpeedo = speedKmh >= 2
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

    private fun applyRightRailSimpleVisibility() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val simple = AppConfig.isCarPlaySimpleMap(ctx)
        val showSecondary = !simple || railExpandedInSimpleMode
        if (::btnRailMore.isInitialized) {
            btnRailMore.isVisible = simple
            btnRailMore.text = if (railExpandedInSimpleMode) "×" else "•••"
            btnRailMore.textSize = AppConfig.sp(ctx, if (railExpandedInSimpleMode) 17f else 11.5f)
            btnRailMore.background = if (railExpandedInSimpleMode) {
                AppConfig.roundedBg(ctx, p.primary, 12)
            } else {
                AppConfig.floatingSurfaceBg(ctx, p, 12)
            }
            btnRailMore.setTextColor(if (railExpandedInSimpleMode) p.onPrimary else p.textPrimary)
        }
        listOfNotNull(
            if (::btnViewMode.isInitialized) btnViewMode else null,
            if (::btnTrafficToggle.isInitialized) btnTrafficToggle else null,
            if (::btnPinCam.isInitialized) btnPinCam else null,
            if (::btnWeather.isInitialized && !AppConfig.isLiteNavMapEnabled(ctx)) btnWeather else null,
            if (::btnVoiceMode.isInitialized) btnVoiceMode else null,
            if (::btnMapFullscreen.isInitialized) btnMapFullscreen else null
        ).forEach { it.isVisible = showSecondary }
        if (::btnWeather.isInitialized && AppConfig.isLiteNavMapEnabled(ctx)) {
            btnWeather.isVisible = false
        }
    }

    private fun updateTelemetryBarVisibility() {
        if (!isAdded || !::telemetryBar.isInitialized) return
        if (AppConfig.isCarPlaySimpleMap(requireContext())) {
            telemetryBar.isVisible = false
            return
        }
        val showTrip = ::tripMeterPill.isInitialized && tripMeterPill.isVisible
        val showCng = ::cngRangePill.isInitialized && cngRangePill.isVisible
        val showObd = ::obdPill.isInitialized && obdPill.isVisible
        val showHw = ::hwTelemetryPill.isInitialized && hwTelemetryPill.isVisible
        val showWeather = ::weatherTempPill.isInitialized && weatherTempPill.isVisible
        telemetrySep1.isVisible = showTrip && (showCng || showObd || showHw || showWeather)
        telemetrySep2.isVisible = showCng && (showObd || showHw || showWeather)
        if (::telemetrySep3.isInitialized) telemetrySep3.isVisible = showObd && (showHw || showWeather)
        if (::telemetrySep4.isInitialized) telemetrySep4.isVisible = showHw && showWeather
        telemetryBar.isVisible = showTrip || showCng || showObd || showHw || showWeather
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

    // ==================== UNIFIED OPENFREEMAP (MAPLIBRE GL) ENGINE ====================

    private fun loadOpenFreeMapHtml(wv: WebView) {
        val ctx = requireContext()
        val grey = AppConfig.isGreyNow(ctx)
        val dark = AppConfig.isNightNow(ctx)
        val trafficOn = AppConfig.isTrafficLayerEnabled(ctx)
        val perfMode = AppConfig.isMapPerformanceMode(ctx)
        val olaApiKey = AppConfig.getOlaMapsApiKey(ctx)
        val useOlaMaps = olaApiKey.isNotBlank()
        val styleUrl = if (useOlaMaps) {
            if (dark) "https://api.olamaps.io/tiles/vector/v1/styles/default-dark-standard/style.json"
            else "https://api.olamaps.io/tiles/vector/v1/styles/default-light-standard/style.json"
        } else if (dark) {
            "https://tiles.openfreemap.org/styles/dark"
        } else {
            "https://tiles.openfreemap.org/styles/liberty"
        }
        val (carUseGlb, carRgb, carIsStock) = buildCarMeshJsPayload()
        val (initZoom, initPitchVal) = computeCameraParams(currentSpeedKmh)
        val initPitch = if (perfMode) 0.0 else initPitchVal.toDouble()
        val initMaxPitch = if (perfMode) 0 else 60
        val initAntialias = !perfMode
        val initRouteJson = if (lastTrafficRouteGeoJson.isNotBlank()) lastTrafficRouteGeoJson else "{\"type\":\"FeatureCollection\",\"features\":[]}"
        val initSpeedCamsJson = SpeedCameraManager.toAllRadarGeoJsonString(ctx, currentLat, currentLon)
        val initDestJs = pendingRoute?.destPoint?.let { "[${it.longitude}, ${it.latitude}]" } ?: "null"

        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no" />
              <style>
                html,body,#map,#canvas2d{margin:0;padding:0;width:100%;height:100%;background:${if (grey) "#232a35" else if (dark) "#0b0f17" else "#e2e8f0"};overflow:hidden;touch-action:none;}
                #map.grey-mode{filter:brightness(1.36) contrast(0.86) saturate(0.76);}
                #canvas2d{position:fixed;left:0;top:0;display:none;z-index:2;}
                .maplibregl-ctrl-attrib,.maplibregl-ctrl-bottom-right,.maplibregl-ctrl-bottom-left,.maplibregl-ctrl-logo{display:none!important;visibility:hidden!important;pointer-events:none!important;}
              </style>
            </head>
            <body>
              <div id="map"></div>
              <canvas id="canvas2d"></canvas>
              <script>
                // ---- VEKTOR v4.0.0 ZERO-WEBGL 2D CANVAS TILE ENGINE (100% Android 9 / Topway Safe, Pure ES5) ----
                (function() {
                  var active2D = false;
                  var c = document.getElementById('canvas2d');
                  var ctx = c.getContext('2d');
                  var dpr = Math.min(window.devicePixelRatio || 1, 2);
                  var state = {
                    lat: $currentLat, lon: $currentLon, bearing: $currentBearing,
                    zoom: ${initZoom}, dark: $dark, is3D: ${!perfMode},
                    carLat: $currentLat, carLon: $currentLon,
                    dest: $initDestJs, stops: [], routeFeatures: [],
                    cams: [], exploring: false, relockTimer: null,
                    beam: ${AppConfig.getEffectiveHeadlightBeam(ctx)},
                    speedKmh: ${currentSpeedKmh}, braking: false,
                    carRgb: [$carRgb], isStock: $carIsStock,
                    particles: []
                  };
                  try {
                    var initR = $initRouteJson;
                    if (initR && initR.features) state.routeFeatures = initR.features;
                  } catch (e) {}
                  try {
                    var initC = $initSpeedCamsJson;
                    if (initC && initC.features) state.cams = initC.features;
                  } catch (e) {}

                  var tileCache = {};
                  var tileKeys = [];
                  var MAX_TILES = 140;

                  function lon2x(lon, z) { return ((lon + 180) / 360) * Math.pow(2, z); }
                  function lat2y(lat, z) {
                    var r = lat * Math.PI / 180;
                    return ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * Math.pow(2, z);
                  }
                  function x2lon(x, z) { return x / Math.pow(2, z) * 360 - 180; }
                  function y2lat(y, z) {
                    var n = Math.PI - 2 * Math.PI * y / Math.pow(2, z);
                    return (180 / Math.PI) * Math.atan(0.5 * (Math.exp(n) - Math.exp(-n)));
                  }

                  function tileUrl(z, x, y, isAlt) {
                    if (!isAlt) return 'https://tile.openstreetmap.org/' + z + '/' + x + '/' + y + '.png';
                    return 'https://tile.openstreetmap.de/' + z + '/' + x + '/' + y + '.png';
                  }

                  function getTile(z, x, y) {
                    var n = Math.pow(2, z);
                    var wx = ((x % n) + n) % n;
                    if (y < 0 || y >= n) return null;
                    var key = (state.dark ? 'd_' : 'l_') + z + '_' + wx + '_' + y;
                    var entry = tileCache[key];
                    if (entry) return entry;
                    var img = new Image();
                    entry = { img: img, ok: false, triedAlt: false };
                    tileCache[key] = entry;
                    tileKeys.push(key);
                    if (tileKeys.length > MAX_TILES) {
                      var old = tileKeys.shift();
                      delete tileCache[old];
                    }
                    img.onload = function() {
                      entry.ok = true;
                      if (state.dark) {
                        try {
                          var dc = document.createElement('canvas');
                          dc.width = 256; dc.height = 256;
                          var dctx = dc.getContext('2d');
                          try { dctx.filter = 'invert(92%) hue-rotate(180deg) brightness(95%) contrast(92%)'; } catch (e) {}
                          dctx.drawImage(img, 0, 0, 256, 256);
                          entry.darkCanvas = dc;
                        } catch (e) {}
                      }
                      scheduleDraw2D();
                    };
                    img.onerror = function() {
                      if (!entry.triedAlt) {
                        entry.triedAlt = true;
                        img.src = tileUrl(z, wx, y, true);
                      }
                    };
                    img.src = tileUrl(z, wx, y, false);
                    return entry;
                  }

                  function resize2D() {
                    if (!active2D) return;
                    var bw = window.innerWidth || 800;
                    var bh = window.innerHeight || 480;
                    var w = (state.is3D && !state.isOverview) ? Math.round(bw * 1.60) : bw;
                    var h = (state.is3D && !state.isOverview) ? Math.round(bh * 1.85) : bh;
                    c.width = Math.round(w * dpr);
                    c.height = Math.round(h * dpr);
                    draw2D();
                  }

                  function latLonToScreen(lat, lon, w, h) {
                    var z = state.zoom;
                    var cx = lon2x(state.lon, z) * 256;
                    var cy = lat2y(state.lat, z) * 256;
                    var px = lon2x(lon, z) * 256;
                    var py = lat2y(lat, z) * 256;
                    return [w * 0.5 + (px - cx), h * 0.5 + (py - cy)];
                  }

                  function drawCar2D(w, h) {
                    var pos = latLonToScreen(state.carLat, state.carLon, w, h);
                    var cx = pos[0], cy = pos[1];
                    var rad = (state.bearing || 0) * Math.PI / 180;

                    // Update speed-based tire dust / exhaust smoke particles
                    if (state.speedKmh > 10 && state.particles.length < 18) {
                      var backX = cx - Math.sin(rad) * 18;
                      var backY = cy + Math.cos(rad) * 18;
                      state.particles.push({
                        x: backX + (Math.random() - 0.5) * 8,
                        y: backY + (Math.random() - 0.5) * 8,
                        r: 3 + Math.random() * 4,
                        a: 0.42
                      });
                    }
                    for (var pi = state.particles.length - 1; pi >= 0; pi--) {
                      var pt = state.particles[pi];
                      pt.r += 0.35;
                      pt.a -= 0.025;
                      if (pt.a <= 0.02) {
                        state.particles.splice(pi, 1);
                      } else {
                        ctx.beginPath();
                        ctx.arc(pt.x, pt.y, pt.r, 0, Math.PI * 2);
                        ctx.fillStyle = state.dark ? 'rgba(203,213,225,' + pt.a.toFixed(2) + ')' : 'rgba(100,116,139,' + pt.a.toFixed(2) + ')';
                        ctx.fill();
                      }
                    }

                    ctx.save();
                    ctx.translate(cx, cy);
                    ctx.rotate(rad);

                    // Headlight Cones (Low Beam = 1, High Beam = 2)
                    if (state.beam > 0) {
                      var isHigh = state.beam >= 2;
                      var reach = isHigh ? 118 : 66;
                      var spread = isHigh ? 34 : 22;
                      var grad = ctx.createLinearGradient(0, -14, 0, -14 - reach);
                      grad.addColorStop(0, isHigh ? 'rgba(245,250,255,0.84)' : 'rgba(250,252,255,0.68)');
                      grad.addColorStop(1, 'rgba(248,252,255,0)');
                      ctx.fillStyle = grad;
                      ctx.beginPath();
                      ctx.moveTo(-7, -14);
                      ctx.lineTo(-spread, -14 - reach);
                      ctx.lineTo(spread, -14 - reach);
                      ctx.lineTo(7, -14);
                      ctx.closePath();
                      ctx.fill();
                    }

                    // Drop shadow
                    ctx.fillStyle = 'rgba(0,0,0,0.45)';
                    ctx.beginPath();
                    ctx.ellipse(0, 2, 13, 22, 0, 0, Math.PI * 2);
                    ctx.fill();

                    // Sleek top-down car body
                    var r = state.isStock ? 236 : (state.carRgb[0] || 56);
                    var g = state.isStock ? 240 : (state.carRgb[1] || 189);
                    var b = state.isStock ? 245 : (state.carRgb[2] || 248);
                    ctx.fillStyle = 'rgb(' + r + ',' + g + ',' + b + ')';
                    ctx.strokeStyle = state.dark ? '#0f172a' : '#1e293b';
                    ctx.lineWidth = 1.5;
                    ctx.beginPath();
                    ctx.moveTo(-9, -16);
                    ctx.quadraticCurveTo(0, -21, 9, -16);
                    ctx.lineTo(10, 15);
                    ctx.quadraticCurveTo(0, 19, -10, 15);
                    ctx.closePath();
                    ctx.fill();
                    ctx.stroke();

                    // Windshield & cabin glass
                    ctx.fillStyle = '#1e293b';
                    ctx.beginPath();
                    ctx.moveTo(-7, -7);
                    ctx.lineTo(7, -7);
                    ctx.lineTo(6, 8);
                    ctx.lineTo(-6, 8);
                    ctx.closePath();
                    ctx.fill();

                    // Headlight lenses
                    if (state.beam > 0) {
                      ctx.fillStyle = '#f8fafc';
                      ctx.beginPath(); ctx.arc(-6, -16, 2.6, 0, Math.PI * 2); ctx.fill();
                      ctx.beginPath(); ctx.arc(6, -16, 2.6, 0, Math.PI * 2); ctx.fill();
                    }
                    // Taillight glow when night / braking / headlights on
                    if (state.dark || state.braking || state.beam > 0) {
                      ctx.fillStyle = state.braking ? 'rgba(255,30,30,0.95)' : 'rgba(239,68,68,0.75)';
                      ctx.beginPath(); ctx.arc(-6.5, 16, state.braking ? 3.5 : 2.3, 0, Math.PI * 2); ctx.fill();
                      ctx.beginPath(); ctx.arc(6.5, 16, state.braking ? 3.5 : 2.3, 0, Math.PI * 2); ctx.fill();
                    }
                    ctx.restore();
                  }

                  var drawRafPending = false;
                  function scheduleDraw2D() {
                    if (drawRafPending) return;
                    drawRafPending = true;
                    (window.requestAnimationFrame || function(fn){ return setTimeout(fn, 16); })(function() {
                      drawRafPending = false;
                      draw2D();
                    });
                  }

                  function draw2D() {
                    if (!active2D) return;
                    var w = Math.round(c.width / dpr) || (window.innerWidth || 800);
                    var h = Math.round(c.height / dpr) || (window.innerHeight || 480);
                    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
                    ctx.fillStyle = state.dark ? '#0b0f17' : '#e2e8f0';
                    ctx.fillRect(0, 0, w, h);

                    var zInt = Math.max(3, Math.min(17, Math.floor(state.zoom)));
                    var scale = Math.pow(2, state.zoom - zInt);
                    var tilePx = 256 * scale;
                    var centerX = lon2x(state.lon, zInt) * tilePx;
                    var centerY = lat2y(state.lat, zInt) * tilePx;
                    var startCol = Math.floor((centerX - w * 0.5) / tilePx) - 1;
                    var endCol = Math.floor((centerX + w * 0.5) / tilePx) + 1;
                    var startRow = Math.floor((centerY - h * 0.5) / tilePx) - 1;
                    var endRow = Math.floor((centerY + h * 0.5) / tilePx) + 1;

                    for (var col = startCol; col <= endCol; col++) {
                      for (var row = startRow; row <= endRow; row++) {
                        var dx = Math.floor(w * 0.5 + col * tilePx - centerX);
                        var dy = Math.floor(h * 0.5 + row * tilePx - centerY);
                        var dw = Math.ceil(tilePx) + 1;
                        var t = getTile(zInt, col, row);
                        if (t && t.ok) {
                          ctx.drawImage((state.dark && t.darkCanvas) ? t.darkCanvas : t.img, dx, dy, dw, dw);
                        } else if (zInt > 4) {
                          var pz = zInt - 1;
                          var pCol = Math.floor(col / 2);
                          var pRow = Math.floor(row / 2);
                          var pn = Math.pow(2, pz);
                          var pKey = (state.dark ? 'd_' : 'l_') + pz + '_' + (((pCol % pn) + pn) % pn) + '_' + pRow;
                          var ptile = tileCache[pKey];
                          if (ptile && ptile.ok) {
                            var sx = (col & 1) ? 128 : 0;
                            var sy = (row & 1) ? 128 : 0;
                            ctx.drawImage((state.dark && ptile.darkCanvas) ? ptile.darkCanvas : ptile.img, sx, sy, 128, 128, dx, dy, dw, dw);
                          }
                        }
                      }
                    }

                    if (state.routeFeatures && state.routeFeatures.length > 0) {
                      ctx.save();
                      ctx.lineCap = 'round';
                      ctx.lineJoin = 'round';
                      for (var rf = 0; rf < state.routeFeatures.length; rf++) {
                        var feat = state.routeFeatures[rf];
                        var coords = feat && feat.geometry && feat.geometry.coordinates;
                        if (!coords || coords.length < 2) continue;
                        var props = feat.properties || {};
                        var segCol = props.color || '#1A73E8';
                        var segOp = (typeof props.opacity === 'number') ? props.opacity : 1.0;
                        var isAlt = !!props.isAlt;
                        ctx.globalAlpha = segOp;
                        ctx.beginPath();
                        for (var ci2 = 0; ci2 < coords.length; ci2++) {
                          var pt2 = latLonToScreen(coords[ci2][1], coords[ci2][0], w, h);
                          if (ci2 === 0) ctx.moveTo(pt2[0], pt2[1]); else ctx.lineTo(pt2[0], pt2[1]);
                        }
                        if (!isAlt) {
                          ctx.strokeStyle = 'rgba(15,23,42,0.32)';
                          ctx.lineWidth = 10;
                          ctx.stroke();
                        }
                        ctx.strokeStyle = segCol;
                        ctx.lineWidth = isAlt ? 5 : 6.5;
                        ctx.stroke();
                      }
                      ctx.globalAlpha = 1.0;
                      ctx.restore();
                    }

                    // Speed cameras
                    if (state.cams && state.cams.length) {
                      for (var ci = 0; ci < state.cams.length; ci++) {
                        var cf = state.cams[ci];
                        if (!cf.geometry || !cf.geometry.coordinates) continue;
                        var cp = latLonToScreen(cf.geometry.coordinates[1], cf.geometry.coordinates[0], w, h);
                        if (cp[0] < -20 || cp[0] > w + 20 || cp[1] < -20 || cp[1] > h + 20) continue;
                        ctx.beginPath();
                        ctx.arc(cp[0], cp[1], 7, 0, Math.PI * 2);
                        ctx.fillStyle = '#f59e0b';
                        ctx.fill();
                        ctx.lineWidth = 2;
                        ctx.strokeStyle = '#ffffff';
                        ctx.stroke();
                      }
                    }

                    // Stop pins
                    for (var si = 0; si < state.stops.length; si++) {
                      var sp = latLonToScreen(state.stops[si][1], state.stops[si][0], w, h);
                      ctx.beginPath();
                      ctx.arc(sp[0], sp[1], 7, 0, Math.PI * 2);
                      ctx.fillStyle = '#10b981';
                      ctx.fill();
                      ctx.strokeStyle = '#ffffff';
                      ctx.lineWidth = 2;
                      ctx.stroke();
                    }

                    // Destination pin
                    if (state.dest && state.dest.length >= 2) {
                      var dp = latLonToScreen(state.dest[1], state.dest[0], w, h);
                      ctx.beginPath();
                      ctx.arc(dp[0], dp[1] - 10, 9, 0, Math.PI * 2);
                      ctx.fillStyle = '#ef4444';
                      ctx.fill();
                      ctx.strokeStyle = '#ffffff';
                      ctx.lineWidth = 2.5;
                      ctx.stroke();
                    }

                    if (state.isOverview || state.exploring || !(window.VektorMapBridge && window.VektorMapBridge.onZeroWebGlActivated)) {
                      drawCar2D(w, h);
                    }
                  }

                  // Touch pan + pinch-to-zoom for Zero-WebGL 2D engine
                  var dragStart = null;
                  var pinchDist = 0;
                  var twoFingerMidY = 0;
                  c.addEventListener('touchstart', function(e) {
                    if (!active2D) return;
                    if (!state.exploring) {
                      state.exploring = true;
                      if (window.VektorMapBridge && window.VektorMapBridge.onZeroWebGlActivated) {
                        window.VektorMapBridge.onZeroWebGlActivated(false);
                      }
                    }
                    if (state.relockTimer) clearTimeout(state.relockTimer);
                    if (e.touches.length === 1) {
                      dragStart = { x: e.touches[0].clientX, y: e.touches[0].clientY, lat: state.lat, lon: state.lon };
                      pinchDist = 0;
                    } else if (e.touches.length === 2) {
                      var dx = e.touches[0].clientX - e.touches[1].clientX;
                      var dy = e.touches[0].clientY - e.touches[1].clientY;
                      pinchDist = Math.sqrt(dx * dx + dy * dy);
                      twoFingerMidY = (e.touches[0].clientY + e.touches[1].clientY) * 0.5;
                      dragStart = null;
                    }
                  }, false);
                  c.addEventListener('touchmove', function(e) {
                    if (!active2D) return;
                    e.preventDefault();
                    if (e.touches.length === 1 && dragStart) {
                      var dx = e.touches[0].clientX - dragStart.x;
                      var dy = e.touches[0].clientY - dragStart.y;
                      var px0 = lon2x(dragStart.lon, state.zoom) * 256 - dx;
                      var py0 = lat2y(dragStart.lat, state.zoom) * 256 - dy;
                      state.lon = x2lon(px0 / 256, state.zoom);
                      state.lat = Math.max(-85, Math.min(85, y2lat(py0 / 256, state.zoom)));
                      scheduleDraw2D();
                    } else if (e.touches.length === 2 && pinchDist > 0) {
                      var pdx = e.touches[0].clientX - e.touches[1].clientX;
                      var pdy = e.touches[0].clientY - e.touches[1].clientY;
                      var nd = Math.sqrt(pdx * pdx + pdy * pdy);
                      var midY = (e.touches[0].clientY + e.touches[1].clientY) * 0.5;
                      var dMidY = midY - twoFingerMidY;
                      twoFingerMidY = midY;
                      var ratio = nd / pinchDist;
                      if (ratio > 0.5 && ratio < 2.0) {
                        state.zoom = Math.max(4, Math.min(18.5, state.zoom + Math.log(ratio) / Math.LN2));
                        pinchDist = nd;
                      }
                      if (Math.abs(dMidY) > 1.5 && Math.abs(nd - pinchDist) < 12) {
                        state.is3D = dMidY < 0 ? true : (dMidY > 4 ? false : state.is3D);
                        state.isOverview = !state.is3D;
                        apply2D3DTilt();
                      }
                      scheduleDraw2D();
                    }
                  }, false);
                  c.addEventListener('touchend', function() {
                    dragStart = null; pinchDist = 0;
                    if (state.relockTimer) clearTimeout(state.relockTimer);
                    state.relockTimer = setTimeout(function() { state.exploring = false; }, 12000);
                  }, false);
                  c.addEventListener('wheel', function(e) {
                    if (!active2D) return;
                    e.preventDefault();
                    state.exploring = true;
                    state.zoom = Math.max(3, Math.min(19, state.zoom - (e.deltaY || 0) * 0.0025));
                    draw2D();
                  }, { passive: false });

                  function apply2D3DTilt() {
                    if (!active2D) return;
                    if (state.is3D && !state.isOverview) {
                      c.style.left = '-30%';
                      c.style.top = '-55%';
                      c.style.width = '160%';
                      c.style.height = '185%';
                      c.style.transformOrigin = '50% 68%';
                      c.style.transition = 'transform 0.32s ease';
                      c.style.transform = 'perspective(900px) rotateX(42deg)';
                    } else {
                      c.style.left = '0';
                      c.style.top = '0';
                      c.style.width = '100%';
                      c.style.height = '100%';
                      c.style.transformOrigin = '50% 50%';
                      c.style.transition = 'transform 0.32s ease';
                      c.style.transform = 'none';
                    }
                    resize2D();
                  }

                  window.__startZeroWebGl2D = function() {
                    if (active2D) return;
                    active2D = true;
                    document.getElementById('map').style.display = 'none';
                    c.style.display = 'block';
                    apply2D3DTilt();
                    if (window.VektorMapBridge && window.VektorMapBridge.onZeroWebGlActivated) {
                      window.VektorMapBridge.onZeroWebGlActivated(true);
                    }
                    window.addEventListener('resize', resize2D);
                    resize2D();

                    // Bind all 16 Vektor JS bridge calls to 2D Canvas Engine
                    window.triggerResize = resize2D;
                    window.setCarMesh = function(b64, rgb, isStock) { state.carRgb = rgb || [56,189,248]; state.isStock = !!isStock; draw2D(); };
                    window.setExhaustSmokeEnabled = function(on) {
                  exhaustSmokeEnabled = !!on;
                  try { map.triggerRepaint(); } catch (e) {}
                };
                window.setCarSpeed = function(spd) {
                  carSpeedKmh = (typeof spd === 'number' && isFinite(spd)) ? spd : 0;
                  if (exhaustSmokeEnabled && carSpeedKmh > 2.0) {
                    try { map.triggerRepaint(); } catch (e) {}
                  }
                };
                window.setPerformanceMode = function(isPerf, z, p, lat, lon, bearing) {
                      state.is3D = !isPerf;
                      apply2D3DTilt();
                      if (typeof lat === 'number') { state.lat = lat; state.carLat = lat; }
                      if (typeof lon === 'number') { state.lon = lon; state.carLon = lon; }
                      if (typeof z === 'number') state.zoom = Math.max(4, Math.min(18.5, z));
                      if (typeof bearing === 'number') state.bearing = bearing;
                      draw2D();
                    };
                    window.setMapDarkTheme = function(isDark) { state.dark = !!isDark; draw2D(); };
                    window.setTrafficVisible = function() {};
                    window.setSpeedCameras = function(gj) { state.cams = (gj && gj.features) ? gj.features : []; draw2D(); };
                    window.setStopPins = function(arr) { state.stops = arr || []; draw2D(); };
                    window.setTrafficRoute = function(gj) {
                      state.routeFeatures = (gj && gj.features) ? gj.features : [];
                      draw2D();
                    };
                    window.clearTrafficRoute = function() { state.routeFeatures = []; state.dest = null; state.stops = []; draw2D(); };
                    window.getMapCenterCoords = function() { return state.lat + ',' + state.lon; };
                    window.getMapBoundsCoords = function() {
                      var dLat = 120 / Math.pow(2, state.zoom);
                      var dLon = 180 / Math.pow(2, state.zoom);
                      return (state.lat - dLat*0.35) + ',' + (state.lon - dLon*0.35) + ',' + (state.lat + dLat*0.35) + ',' + (state.lon + dLon*0.35);
                    };
                    window.showRouteOverview = function(minLon, minLat, maxLon, maxLat) {
                      state.exploring = true;
                      state.isOverview = true;
                      var spanLat = Math.max(Math.abs(maxLat - minLat), 0.004);
                      var spanLon = Math.max(Math.abs(maxLon - minLon), 0.004);
                      var span = Math.max(spanLon, spanLat);
                      state.lon = (minLon + maxLon) * 0.5;
                      state.lat = (minLat + maxLat) * 0.5 - spanLat * 0.24;
                      state.zoom = Math.max(3, Math.min(15.5, Math.log(360 / (span * 2.75)) / Math.LN2));
                      if (window.VektorMapBridge && window.VektorMapBridge.onZeroWebGlActivated) {
                        window.VektorMapBridge.onZeroWebGlActivated(false);
                      }
                      apply2D3DTilt();
                      draw2D();
                    };
                    window.resumeChaseCamera = function(z, p, lat, lon, bearing) {
                      state.exploring = false;
                      state.isOverview = false;
                      if (typeof lat === 'number') { state.lat = lat; state.carLat = lat; }
                      if (typeof lon === 'number') { state.lon = lon; state.carLon = lon; }
                      if (typeof z === 'number') state.zoom = Math.max(4, Math.min(18.5, z));
                      if (typeof bearing === 'number') state.bearing = bearing;
                      if (window.VektorMapBridge && window.VektorMapBridge.onZeroWebGlActivated) {
                        window.VektorMapBridge.onZeroWebGlActivated(true);
                      }
                      apply2D3DTilt();
                      draw2D();
                    };
                    window.applyCamPreset = window.resumeChaseCamera;
                    window.updateCarLocation = function(lat, lon, bearing, dynZoom) {
                      state.carLat = lat; state.carLon = lon;
                      if (typeof bearing === 'number' && isFinite(bearing)) state.bearing = bearing;
                      if (!state.exploring) {
                        state.lat = lat; state.lon = lon;
                        if (typeof dynZoom === 'number' && isFinite(dynZoom)) state.zoom = Math.max(4, Math.min(18.5, dynZoom));
                      }
                      draw2D();
                    };
                    window.flyToDest = function(lat, lon) {
                      state.dest = [lon, lat];
                      state.lat = lat; state.lon = lon;
                      state.zoom = 15.8;
                      state.exploring = true;
                      draw2D();
                    };
                    window.setDestPin = function(lat, lon) { state.dest = [lon, lat]; draw2D(); };
                    window.setCarHeadlights = function(beam, spd, brk) {
                      state.beam = beam || 0;
                      if (typeof spd === 'number') state.speedKmh = spd;
                      state.braking = !!brk;
                      draw2D();
                    };
                  };

                  // 3-Tier Map Engine Probe:
                  // Tier 1: WebGL2 + ES2020 -> MapLibre GL v4.7.1 (True 3D Vector Map)
                  // Tier 2: WebGL1 (Android 9!) -> MapLibre GL v2.4.0 (True 3D Vector Map on WebGL1!)
                  // Tier 3: No WebGL / Load Timeout -> Edge-to-Edge Zero-WebGL Canvas Fallback
                  var webgl2Ok = false;
                  var webgl1Ok = false;
                  var es2020Ok = false;
                  try {
                    var tc = document.createElement('canvas');
                    webgl2Ok = !!tc.getContext('webgl2');
                    webgl1Ok = webgl2Ok || !!(tc.getContext('webgl') || tc.getContext('experimental-webgl'));
                  } catch (e) { webgl2Ok = false; webgl1Ok = false; }
                  try {
                    es2020Ok = (new Function('var o={a:1}; return (o?.a ?? 0) === 1;')()) === true;
                  } catch (e) { es2020Ok = false; }

                  if (!webgl1Ok) {
                    window.__startZeroWebGl2D();
                  } else {
                    window.__mapLibreLoaded = false;
                    var css = document.createElement('link');
                    css.rel = 'stylesheet';
                    css.href = 'https://tiles.openfreemap.org/__vektor_local__/maplibre/maplibre-gl.css';
                    document.head.appendChild(css);
                    var js = document.createElement('script');
                    js.src = 'https://tiles.openfreemap.org/__vektor_local__/maplibre/maplibre-gl.js';
                    js.onerror = function() { window.__startZeroWebGl2D(); };
                    js.onload = function() {
                      window.__mapLibreLoaded = true;
                      try {
                        if (window.__bootMapLibre) window.__bootMapLibre();
                      } catch (e) {
                        window.__startZeroWebGl2D();
                      }
                    };
                    document.head.appendChild(js);
                  }
                })();
              </script>
              <script>
                window.__bootMapLibre = function() {
                if (typeof maplibregl === 'undefined') { window.__startZeroWebGl2D(); return; }
                let currentDarkStyle = $dark;
                let currentGreyMode = $grey;
                try {
                  const mapElInit = document.getElementById('map');
                  if (mapElInit) mapElInit.classList.toggle('grey-mode', currentGreyMode);
                } catch (e) {}
                let perfMode2D = $perfMode;
                let carHeadlightBeam = ${AppConfig.getEffectiveHeadlightBeam(ctx)};
                const OLA_API_KEY = '${olaApiKey.replace("'", "")}';
                let usingOlaMaps = ${useOlaMaps};
                let olaFallbackTriggered = false;
                function getStyleUrlForMode(isDark) {
                  if (usingOlaMaps && OLA_API_KEY) {
                    return isDark
                      ? 'https://api.olamaps.io/tiles/vector/v1/styles/default-dark-standard/style.json'
                      : 'https://api.olamaps.io/tiles/vector/v1/styles/default-light-standard/style.json';
                  }
                  return isDark
                    ? 'https://tiles.openfreemap.org/styles/dark'
                    : 'https://tiles.openfreemap.org/styles/liberty';
                }
                const map = new maplibregl.Map({
                  container: 'map',
                  style: getStyleUrlForMode(currentDarkStyle),
                  transformRequest: (url, resourceType) => {
                    if (!OLA_API_KEY || !url) return { url };
                    try {
                      const u = new URL(url);
                      if (u.hostname === 'app.olamaps.io') u.hostname = 'api.olamaps.io';
                      if (u.hostname === 'olamaps.io' || u.hostname.endsWith('.olamaps.io')) {
                        if (!u.searchParams.has('api_key')) u.searchParams.set('api_key', OLA_API_KEY);
                        return { url: u.toString() };
                      }
                    } catch (e) {}
                    return { url };
                  },
                  center: [$currentLon, $currentLat],
                  zoom: $initZoom,
                  pitch: $initPitch,
                  maxPitch: $initMaxPitch,
                  pitchWithRotate: ${!perfMode},
                  bearing: $currentBearing,
                  maxZoom: 22.0,
                  maxTileCacheSize: 28,
                  pixelRatio: Math.min(window.devicePixelRatio || 1, 1.0),
                  fadeDuration: 0,
                  renderWorldCopies: false,
                  antialias: false,
                  crossSourceCollisions: false,
                  refreshExpiredTiles: false,
                  collectResourceTiming: false,
                  attributionControl: false
                });

                let destMarker = null;
                let stopMarkers = [];
                let destCoord = $initDestJs;
                let lastLat = $currentLat, lastLon = $currentLon, lastBearing = $currentBearing;
                let dispLat = $currentLat, dispLon = $currentLon, dispBearing = $currentBearing;
                let startLat = $currentLat, startLon = $currentLon, startBearing = $currentBearing;
                let targetLat = $currentLat, targetLon = $currentLon, targetBearing = $currentBearing;
                let targetZoom = $initZoom, dispZoom = $initZoom, startZoom = $initZoom;
                let interpStartMs = 0, interpDurMs = 550, lastGpsFixMs = 0, interpRafId = 0, lastInterpDrawMs = 0;

                function shortestAngleDelta(fromDeg, toDeg) {
                  return (((toDeg - fromDeg) + 540) % 360) - 180;
                }

                function stepCarInterpolation() {
                  interpRafId = 0;
                  const now = performance.now();
                  if (lastInterpDrawMs > 0 && (now - lastInterpDrawMs) < 15) {
                    interpRafId = requestAnimationFrame(stepCarInterpolation);
                    return;
                  }
                  lastInterpDrawMs = now;
                  const tRaw = interpDurMs > 0 ? Math.min(1, Math.max(0, (now - interpStartMs) / interpDurMs)) : 1;
                  // Gentle linear-ease blend so consecutive 1Hz GPS ticks flow seamlessly without stop-start pulsing
                  const t = tRaw < 1 ? (tRaw * 0.78 + (1 - Math.pow(1 - tRaw, 2)) * 0.22) : 1;
                  const nextLat = startLat + (targetLat - startLat) * t;
                  const nextLon = startLon + (targetLon - startLon) * t;
                  const nextBear = (startBearing + shortestAngleDelta(startBearing, targetBearing) * t + 360) % 360;
                  const nextZoom = startZoom + (targetZoom - startZoom) * t;
                  const movedEnough = Math.abs(nextLat - dispLat) > 1e-7 || Math.abs(nextLon - dispLon) > 1e-7 ||
                    Math.abs(shortestAngleDelta(dispBearing, nextBear)) > 0.05 || Math.abs(nextZoom - dispZoom) > 0.005;
                  dispLat = nextLat; dispLon = nextLon; dispBearing = nextBear; dispZoom = nextZoom;

                  if (!movedEnough && tRaw >= 1) return;
                  if (!userExploring && !isOverviewLock && Date.now() >= presetAnimUntilMs) {
                    const pNow = perfMode2D ? 0 : presetPitch;
                    try {
                      map.jumpTo({
                        center: [dispLon, dispLat],
                        bearing: dispBearing,
                        zoom: dispZoom,
                        pitch: pNow,
                        padding: getChasePadding(pNow)
                      });
                    } catch (e) {}
                  } else {
                    map.triggerRepaint();
                  }

                  if (tRaw < 1) {
                    interpRafId = requestAnimationFrame(stepCarInterpolation);
                  }
                }

                function startSmoothGlide(newLat, newLon, newBearing, newZoom, durMs) {
                  startLat = dispLat;
                  startLon = dispLon;
                  startBearing = dispBearing;
                  startZoom = (typeof map.getZoom === 'function') ? map.getZoom() : dispZoom;
                  targetLat = newLat;
                  targetLon = newLon;
                  targetBearing = ((newBearing % 360) + 360) % 360;
                  targetZoom = (typeof newZoom === 'number' && isFinite(newZoom)) ? newZoom : presetZoom;
                  interpStartMs = performance.now();
                  interpDurMs = durMs;
                  if (!interpRafId) interpRafId = requestAnimationFrame(stepCarInterpolation);
                }
                let presetZoom = $initZoom, presetPitch = $initPitch;
                let userExploring = false, isOverviewLock = false, relockTimer = null;
                let presetAnimUntilMs = 0;
                const _chasePad3D = { top: Math.round(window.innerHeight * 0.28), bottom: 0, left: 0, right: 0 };
                const _chasePad2D = { top: 0, bottom: 0, left: 0, right: 0 };
                let _chasePadLastH = window.innerHeight;
                function getChasePadding(pitch) {
                  if (!perfMode2D && pitch > 5) {
                    if (window.innerHeight !== _chasePadLastH) {
                      _chasePadLastH = window.innerHeight;
                      _chasePad3D.top = Math.round(_chasePadLastH * 0.28);
                    }
                    return _chasePad3D;
                  }
                  return _chasePad2D;
                }
                let trafficVisible = $trafficOn;
                let pendingRouteGeoJson = $initRouteJson;
                let pendingSpeedCamsGeoJson = $initSpeedCamsJson;

                // ---- Vektor Float64-Precision WebGL 3D Car Engine ----
                let carBodyData = null;
                let carBodyVertCount = 0;
                let carShadowData = null;
                let carShadowVertCount = 0;
                let carMeshDirty = true;
                // Direct untouched i20.glb (with embedded PNG texture) state
                let glbVertData = null;
                let glbVertCount = 0;
                let glbTexImg = null;
                let glbDirty = false;
                let glbTexDirty = false;
                let useDirectGlb = ${AppConfig.getCarAvatarStyle(ctx) == CarAvatarStyle.HYUNDAI_I20};
                let exhaustSmokeEnabled = ${AppConfig.isExhaustSmokeEnabled(ctx)};
                let carSpeedKmh = 0;

                (function loadDirectGlbForMap() {
                  const parseGlbBuf = (buf) => {
                      const dv = new DataView(buf);
                      if (dv.getUint32(0, true) !== 0x46546C67) return;
                      const jsonLen = dv.getUint32(12, true);
                      const gltf = JSON.parse(new TextDecoder('utf-8').decode(new Uint8Array(buf, 20, jsonLen)));
                      const binOff = 20 + jsonLen + 8;
                      const bvs = gltf.bufferViews;
                      const accs = gltf.accessors;
                      const readF = (ai, nc) => {
                        const acc = accs[ai], bv = bvs[acc.bufferView];
                        const off = binOff + (bv.byteOffset || 0) + (acc.byteOffset || 0);
                        const stride = bv.byteStride || (nc * 4);
                        const out = new Float32Array(acc.count * nc);
                        for (let i = 0; i < acc.count; i++) {
                          const base = off + i * stride;
                          for (let c = 0; c < nc; c++) out[i * nc + c] = dv.getFloat32(base + c * 4, true);
                        }
                        return out;
                      };
                      const readIdx = (ai) => {
                        const acc = accs[ai], bv = bvs[acc.bufferView];
                        const off = binOff + (bv.byteOffset || 0) + (acc.byteOffset || 0);
                        const out = new Uint32Array(acc.count);
                        for (let i = 0; i < acc.count; i++) {
                          out[i] = acc.componentType === 5123 ? dv.getUint16(off + i * 2, true)
                                 : acc.componentType === 5125 ? dv.getUint32(off + i * 4, true)
                                 : dv.getUint8(off + i);
                        }
                        return out;
                      };
                      const parts = [];
                      const addMesh = (mi, wx, wy, wz) => {
                        const m = gltf.meshes[mi];
                        if (!m || !m.primitives) return;
                        for (const prim of m.primitives) {
                          const pos = readF(prim.attributes.POSITION, 3);
                          const norm = prim.attributes.NORMAL !== undefined ? readF(prim.attributes.NORMAL, 3) : new Float32Array(pos.length);
                          const uv = prim.attributes.TEXCOORD_0 !== undefined ? readF(prim.attributes.TEXCOORD_0, 2) : new Float32Array((pos.length / 3) * 2);
                          const idx = prim.indices !== undefined ? readIdx(prim.indices) : Uint32Array.from({length: pos.length / 3}, (_, k) => k);
                          parts.push({ pos, norm, uv, idx, wx, wy, wz });
                        }
                      };
                      const walkNode = (ni, px, py, pz) => {
                        const n = gltf.nodes && gltf.nodes[ni];
                        if (!n) return;
                        const t = n.translation || [0, 0, 0];
                        const wx = px + t[0], wy = py + t[1], wz = pz + t[2];
                        if (n.mesh !== undefined) addMesh(n.mesh, wx, wy, wz);
                        if (n.children) for (const c of n.children) walkNode(c, wx, wy, wz);
                      };
                      if (gltf.scenes && gltf.scenes[0] && gltf.scenes[0].nodes && gltf.nodes) {
                        for (const rn of gltf.scenes[0].nodes) walkNode(rn, 0, 0, 0);
                      } else if (gltf.meshes) {
                        for (let mi = 0; mi < gltf.meshes.length; mi++) addMesh(mi, 0, 0, 0);
                      }
                      if (!parts.length) return;
                      let minX = 1e9, maxX = -1e9, minY = 1e9, minZ = 1e9, maxZ = -1e9, totalIdx = 0;
                      for (const pt of parts) {
                        totalIdx += pt.idx.length;
                        for (let i = 0; i < pt.pos.length; i += 3) {
                          const x = pt.pos[i] + pt.wx, y = pt.pos[i+1] + pt.wy, z = pt.pos[i+2] + pt.wz;
                          if (x < minX) minX = x; if (x > maxX) maxX = x;
                          if (y < minY) minY = y;
                          if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
                        }
                      }
                      const cx = (minX + maxX) * 0.5, cz = (minZ + maxZ) * 0.5;
                      const sc = 3.90 / Math.max(0.01, maxZ - minZ);
                      const arr = new Float32Array(totalIdx * 8);
                      let o = 0;
                      for (const pt of parts) {
                        for (let k = 0; k < pt.idx.length; k++) {
                          const vi = pt.idx[k];
                          arr[o]   = (pt.pos[vi*3]   + pt.wx - cx) * sc;
                          arr[o+1] = (pt.pos[vi*3+1] + pt.wy - minY) * sc;
                          arr[o+2] = (pt.pos[vi*3+2] + pt.wz - cz) * sc;
                          const nx = pt.norm[vi*3], ny = pt.norm[vi*3+1], nz = pt.norm[vi*3+2];
                          const nl = Math.hypot(nx, ny, nz) || 1;
                          arr[o+3] = nx / nl; arr[o+4] = ny / nl; arr[o+5] = nz / nl;
                          arr[o+6] = pt.uv[vi*2]; arr[o+7] = pt.uv[vi*2+1];
                          o += 8;
                        }
                      }
                      glbVertData = arr;
                      glbVertCount = totalIdx;
                      glbDirty = true;
                      if (gltf.images && gltf.images.length > 0 && gltf.images[0].bufferView !== undefined) {
                        const ibv = bvs[gltf.images[0].bufferView];
                        const imgBytes = new Uint8Array(buf, binOff + (ibv.byteOffset || 0), ibv.byteLength);
                        const blob = new Blob([imgBytes], { type: gltf.images[0].mimeType || 'image/png' });
                        const url = URL.createObjectURL(blob);
                        const im = new Image();
                        im.onload = () => {
                          glbTexImg = im;
                          glbTexDirty = true;
                          URL.revokeObjectURL(url);
                          try { map.triggerRepaint(); } catch (e) {}
                        };
                        im.src = url;
                      }
                      try { map.triggerRepaint(); } catch (e) {}
                  };
                  try {
                    const b64 = (window.VektorMapBridge && window.VektorMapBridge.getI20GlbBase64) ? window.VektorMapBridge.getI20GlbBase64() : '';
                    if (b64 && b64.length > 100) {
                      const bin = atob(b64);
                      const u8 = new Uint8Array(bin.length);
                      for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
                      parseGlbBuf(u8.buffer);
                      return;
                    }
                  } catch (e) {}
                  fetch('https://tiles.openfreemap.org/__vektor_local__/cars/i20.glb')
                    .then(r => r.arrayBuffer())
                    .then(parseGlbBuf)
                    .catch(() => {});
                })();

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

                window.setCarMesh = function(useGlb, paintRgb, isStock) {
                  useDirectGlb = !!useGlb;
                  const res = buildArrowTriangles(paintRgb || [56,189,248], isStock);
                  carBodyData = res.bodyData;
                  carBodyVertCount = res.bodyCount;
                  carShadowData = res.shadowData;
                  carShadowVertCount = res.shadowCount;
                  carMeshDirty = true;
                  try { map.triggerRepaint(); } catch (e) {}
                };
                window.setCarMesh($carUseGlb, [$carRgb], $carIsStock);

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
                        if (u_is_shadow > 1.5) {
                          float along = clamp(v_norm.y, 0.0, 1.0);
                          float edge = clamp(v_norm.z, 0.0, 1.0);
                          float lenFade = pow(1.0 - along, 1.95);
                          float sideFade = pow(edge, 1.45);
                          float lensHot = pow(1.0 - along, 4.2) * 0.42;
                          float a = clamp((lenFade * sideFade + lensHot * sideFade) * u_alpha, 0.0, 0.92);
                          if (a <= 0.004) discard;
                          gl_FragColor = vec4(v_col, a);
                          return;
                        }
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
                        vec3 n = normalize(v_norm);
                        vec3 keyDir = normalize(vec3(0.35, 0.90, 0.45));
                        vec3 fillDir = normalize(vec3(-0.55, 0.65, -0.45));
                        vec3 viewDir = normalize(vec3(0.0, 0.72, -0.70));
                        float keyDiff = dot(n, keyDir) * 0.5 + 0.5;
                        float fillDiff = dot(n, fillDir) * 0.5 + 0.5;
                        float topSky = max(n.y, 0.0) * 0.5 + 0.5;
                        vec3 halfV = normalize(keyDir + viewDir);
                        float spec = pow(max(dot(n, halfV), 0.0), 22.0) * 0.28;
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
                    this.beamVbo = gl.createBuffer();
                    carMeshDirty = true;
                    glbDirty = true;
                    glbTexDirty = true;

                    const gvs = `
                      precision highp float;
                      attribute vec3 a_pos;
                      attribute vec3 a_norm;
                      attribute vec2 a_uv;
                      uniform mat4 u_mvp;
                      varying vec3 v_norm;
                      varying vec2 v_uv;
                      void main() {
                        gl_Position = u_mvp * vec4(a_pos, 1.0);
                        v_norm = a_norm;
                        v_uv = a_uv;
                      }
                    `;
                    const gfs = `
                      precision highp float;
                      uniform sampler2D u_tex;
                      uniform float u_has_tex;
                      uniform float u_is_dark;
                      varying vec3 v_norm;
                      varying vec2 v_uv;
                      void main() {
                        vec3 n = normalize(v_norm);
                        vec3 keyDir = normalize(vec3(0.35, 0.90, 0.45));
                        vec3 fillDir = normalize(vec3(-0.55, 0.65, -0.45));
                        vec3 viewDir = normalize(vec3(0.0, 0.72, -0.70));
                        float keyDiff = dot(n, keyDir) * 0.5 + 0.5;
                        float fillDiff = dot(n, fillDir) * 0.5 + 0.5;
                        vec3 halfV = normalize(keyDir + viewDir);
                        float spec = pow(max(dot(n, halfV), 0.0), 34.0) * (u_is_dark > 0.5 ? 0.22 : 0.38);
                        vec3 base = (u_has_tex > 0.5) ? texture2D(u_tex, v_uv).rgb : vec3(0.78, 0.82, 0.88);
                        float amb = (u_is_dark > 0.5) ? 0.62 : 0.74;
                        float expMult = (u_is_dark > 0.5) ? 1.06 : 1.18;
                        vec3 lit = base * (amb + 0.34 * keyDiff + 0.16 * fillDiff) * expMult + vec3(spec);
                        gl_FragColor = vec4(clamp(lit, 0.0, 1.0), 1.0);
                      }
                    `;
                    this.glbProg = gl.createProgram();
                    gl.attachShader(this.glbProg, comp(gl.VERTEX_SHADER, gvs));
                    gl.attachShader(this.glbProg, comp(gl.FRAGMENT_SHADER, gfs));
                    gl.linkProgram(this.glbProg);
                    this.gMvp = gl.getUniformLocation(this.glbProg, 'u_mvp');
                    this.gTex = gl.getUniformLocation(this.glbProg, 'u_tex');
                    this.gHasTex = gl.getUniformLocation(this.glbProg, 'u_has_tex');
                    this.gIsDark = gl.getUniformLocation(this.glbProg, 'u_is_dark');
                    this.gPos = gl.getAttribLocation(this.glbProg, 'a_pos');
                    this.gNorm = gl.getAttribLocation(this.glbProg, 'a_norm');
                    this.gUv = gl.getAttribLocation(this.glbProg, 'a_uv');
                    this.glbVbo = gl.createBuffer();
                    this.glbTexObj = null;
                    this.hasVao = (typeof gl.createVertexArray === 'function');
                    this.bodyVao = this.hasVao ? gl.createVertexArray() : null;
                    this.shadowVao = this.hasVao ? gl.createVertexArray() : null;
                    carMeshDirty = true;
                  },
                  onRemove: function(mapInst, gl) {
                    if (this.hasVao) {
                      if (this.bodyVao) gl.deleteVertexArray(this.bodyVao);
                      if (this.shadowVao) gl.deleteVertexArray(this.shadowVao);
                    }
                    if (this.bodyVbo) gl.deleteBuffer(this.bodyVbo);
                    if (this.shadowVbo) gl.deleteBuffer(this.shadowVbo);
                    if (this.beamVbo) gl.deleteBuffer(this.beamVbo);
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

                    const merc = maplibregl.MercatorCoordinate.fromLngLat([dispLon, dispLat], 0);
                    const zoomNow = (typeof map.getZoom === 'function') ? map.getZoom() : 17.5;
                    const roadScale = zoomNow >= 19.0 ? 1.52 : (zoomNow > 17.5 ? 1.15 + (zoomNow - 17.5) * 0.24 : 1.15);
                    const s = merc.meterInMercatorCoordinateUnits() * roadScale;
                    const rad = dispBearing * Math.PI / 180.0;
                    const cs = Math.cos(rad) * s;
                    const sn = Math.sin(rad) * s;
                    if (!this._m64) {
                      this._m64 = new Float64Array(16);
                      this._mvp32 = new Float32Array(16);
                    }
                    const m = this._m64;
                    m[0] = cs;  m[1] = sn;  m[2] = 0;   m[3] = 0;
                    m[4] = 0;   m[5] = 0;   m[6] = s;   m[7] = 0;
                    m[8] = sn;  m[9] = -cs; m[10] = 0;  m[11] = 0;
                    m[12] = merc.x; m[13] = merc.y; m[14] = merc.z + (carOnElevatedHighway ? merc.meterInMercatorCoordinateUnits() * 1.4 : 0); m[15] = 1;
                    const out = mat4Mul64(projMat, m);
                    const mvp32 = this._mvp32;
                    for (let k = 0; k < 16; k++) mvp32[k] = out[k];

                    gl.useProgram(this.program);
                    gl.uniformMatrix4fv(this.uMvp, false, mvp32);

                    gl.enable(gl.DEPTH_TEST);
                    gl.depthFunc(gl.LEQUAL);
                    gl.depthMask(true);
                    gl.clear(gl.DEPTH_BUFFER_BIT);
                    gl.disable(gl.STENCIL_TEST);
                    gl.disable(gl.CULL_FACE);

                    if (carShadowData && carShadowVertCount > 0) {
                      gl.enable(gl.BLEND);
                      gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
                      gl.depthMask(false);
                      gl.uniform1f(this.uIsShadow, 1.0);
                      gl.uniform1f(this.uAlpha, currentDarkStyle ? 0.92 : 0.78);
                      if (this.hasVao) gl.bindVertexArray(this.shadowVao);
                      else this.bindAttrs(gl, this.shadowVbo);
                      gl.drawArrays(gl.TRIANGLES, 0, carShadowVertCount);
                    }

                    gl.disable(gl.BLEND);
                    gl.depthMask(true);
                    if (useDirectGlb && glbVertData && glbVertCount > 0 && this.glbProg && this.glbVbo) {
                      if (this.hasVao) gl.bindVertexArray(null);
                      if (glbDirty) {
                        gl.bindBuffer(gl.ARRAY_BUFFER, this.glbVbo);
                        gl.bufferData(gl.ARRAY_BUFFER, glbVertData, gl.STATIC_DRAW);
                        glbDirty = false;
                      }
                      if (glbTexDirty && glbTexImg) {
                        if (!this.glbTexObj) this.glbTexObj = gl.createTexture();
                        gl.bindTexture(gl.TEXTURE_2D, this.glbTexObj);
                        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
                        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
                        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
                        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
                        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, glbTexImg);
                        glbTexDirty = false;
                      }
                      gl.useProgram(this.glbProg);
                      gl.uniformMatrix4fv(this.gMvp, false, mvp32);
                      if (this.gIsDark) gl.uniform1f(this.gIsDark, currentDarkStyle ? 1.0 : 0.0);
                      if (this.glbTexObj) {
                        gl.activeTexture(gl.TEXTURE0);
                        gl.bindTexture(gl.TEXTURE_2D, this.glbTexObj);
                        gl.uniform1i(this.gTex, 0);
                        gl.uniform1f(this.gHasTex, 1.0);
                      } else {
                        gl.uniform1f(this.gHasTex, 0.0);
                      }
                      gl.bindBuffer(gl.ARRAY_BUFFER, this.glbVbo);
                      const gStride = 8 * 4;
                      gl.enableVertexAttribArray(this.gPos);
                      gl.vertexAttribPointer(this.gPos, 3, gl.FLOAT, false, gStride, 0);
                      gl.enableVertexAttribArray(this.gNorm);
                      gl.vertexAttribPointer(this.gNorm, 3, gl.FLOAT, false, gStride, 3 * 4);
                      gl.enableVertexAttribArray(this.gUv);
                      gl.vertexAttribPointer(this.gUv, 2, gl.FLOAT, false, gStride, 6 * 4);
                      gl.drawArrays(gl.TRIANGLES, 0, glbVertCount);
                      gl.useProgram(this.program);
                      gl.uniformMatrix4fv(this.uMvp, false, mvp32);
                    } else {
                      gl.uniform1f(this.uIsShadow, 0.0);
                      gl.uniform1f(this.uAlpha, 1.0);
                      if (this.hasVao) gl.bindVertexArray(this.bodyVao);
                      else this.bindAttrs(gl, this.bodyVbo);
                      gl.drawArrays(gl.TRIANGLES, 0, carBodyVertCount);
                    }

                    if (!isOverviewLock && exhaustSmokeEnabled && carSpeedKmh > 2.0 && this.shadowVbo) {
                      const tSec = Date.now() * 0.001;
                      if (!this._smokeBuf) this._smokeBuf = new Float32Array(5 * 6 * 10);
                      const sb = this._smokeBuf;
                      let si = 0;
                      const spdRate = 1.4 + Math.min(carSpeedKmh / 40.0, 2.0);
                      const spdDist = 1.8 + Math.min(carSpeedKmh / 35.0, 2.2);
                      for (let pi = 0; pi < 5; pi++) {
                        const phase = (tSec * spdRate + pi * 0.2) % 1.0;
                        const pz = -2.02 - phase * spdDist;
                        const py = 0.28 + phase * 0.58;
                        const px = 0.52 + Math.sin(phase * 5.0 + pi) * 0.14;
                        const r = 0.16 + phase * 0.42;
                        const a = (1.0 - phase) * (1.0 - phase) * 0.55;
                        const x0 = px - r, x1 = px + r, z0 = pz - r, z1 = pz + r;
                        // Unrolled 6-vertex quad write directly into pre-allocated Float32Array (zero GC!)
                        sb[si++]=x0; sb[si++]=py; sb[si++]=z0; sb[si++]=-1; sb[si++]=1; sb[si++]=-1; sb[si++]=0.78; sb[si++]=0.84; sb[si++]=0.92; sb[si++]=a;
                        sb[si++]=x1; sb[si++]=py; sb[si++]=z0; sb[si++]= 1; sb[si++]=1; sb[si++]=-1; sb[si++]=0.78; sb[si++]=0.84; sb[si++]=0.92; sb[si++]=a;
                        sb[si++]=x1; sb[si++]=py; sb[si++]=z1; sb[si++]= 1; sb[si++]=1; sb[si++]= 1; sb[si++]=0.78; sb[si++]=0.84; sb[si++]=0.92; sb[si++]=a;
                        sb[si++]=x0; sb[si++]=py; sb[si++]=z0; sb[si++]=-1; sb[si++]=1; sb[si++]=-1; sb[si++]=0.78; sb[si++]=0.84; sb[si++]=0.92; sb[si++]=a;
                        sb[si++]=x1; sb[si++]=py; sb[si++]=z1; sb[si++]= 1; sb[si++]=1; sb[si++]= 1; sb[si++]=0.78; sb[si++]=0.84; sb[si++]=0.92; sb[si++]=a;
                        sb[si++]=x0; sb[si++]=py; sb[si++]=z1; sb[si++]=-1; sb[si++]=1; sb[si++]= 1; sb[si++]=0.78; sb[si++]=0.84; sb[si++]=0.92; sb[si++]=a;
                      }
                      if (!this.smokeVbo) {
                        this.smokeVbo = gl.createBuffer();
                        gl.bindBuffer(gl.ARRAY_BUFFER, this.smokeVbo);
                        gl.bufferData(gl.ARRAY_BUFFER, sb.byteLength, gl.STREAM_DRAW);
                      } else {
                        gl.bindBuffer(gl.ARRAY_BUFFER, this.smokeVbo);
                      }
                      gl.bufferSubData(gl.ARRAY_BUFFER, 0, sb);
                      gl.useProgram(this.program);
                      gl.uniformMatrix4fv(this.uMvp, false, mvp32);
                      gl.enable(gl.BLEND);
                      gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
                      gl.depthMask(false);
                      gl.uniform1f(this.uIsShadow, 1.0);
                      gl.uniform1f(this.uAlpha, 0.52);
                      if (this.hasVao) gl.bindVertexArray(null);
                      this.bindAttrs(gl, this.smokeVbo);
                      gl.drawArrays(gl.TRIANGLES, 0, 30);
                      gl.depthMask(true);
                      gl.disable(gl.BLEND);
                    }

                    if (!isOverviewLock && carHeadlightBeam > 0 && this.beamVbo) {
                      const isHigh = carHeadlightBeam >= 2;
                      const is3D = (!perfMode2D && typeof map.getPitch === 'function' && map.getPitch() > 15);
                      const beamKey = (isHigh ? 2 : 1) * 10 + (is3D ? 1 : 0);
                      if (this._beamCacheKey !== beamKey) {
                        const reach = isHigh ? 8.2 : 5.4;
                        const br = isHigh ? 0.94 : 0.98;
                        const bg = isHigh ? 0.98 : 0.99;
                        const bb = 1.00;
                        const zFront = 1.62;
                        const verts = [];
                        const pushV = (x, y, z, along, edge) => {
                          verts.push(x, y, z, 0.0, along, edge, br, bg, bb, 1.0);
                        };
                        const originsX = [-0.54, 0.54];
                        if (is3D) {
                          const segs = 10;
                          const rings = 4;
                          const rStart = 0.13;
                          const rEnd = isHigh ? 1.35 : 0.95;
                          const yStart = 0.46;
                          const yEnd = 0.16;
                          for (let side = 0; side < 2; side++) {
                            const ox = originsX[side];
                            const flareX = side === 0 ? -0.22 : 0.22;
                            for (let rIdx = 0; rIdx < rings; rIdx++) {
                              const t0 = rIdx / rings;
                              const t1 = (rIdx + 1) / rings;
                              const z0 = zFront + reach * t0;
                              const z1 = zFront + reach * t1;
                              const rad0 = rStart + (rEnd - rStart) * t0;
                              const rad1 = rStart + (rEnd - rStart) * t1;
                              const yc0 = yStart + (yEnd - yStart) * t0;
                              const yc1 = yStart + (yEnd - yStart) * t1;
                              const xc0 = ox + flareX * t0;
                              const xc1 = ox + flareX * t1;
                              for (let sIdx = 0; sIdx < segs; sIdx++) {
                                const a0 = (sIdx / segs) * Math.PI * 2.0;
                                const a1 = ((sIdx + 1) / segs) * Math.PI * 2.0;
                                const e0 = 0.30 + 0.70 * Math.abs(Math.sin(a0));
                                const e1 = 0.30 + 0.70 * Math.abs(Math.sin(a1));
                                const x00 = xc0 + Math.cos(a0) * rad0;
                                const y00 = Math.max(0.03, yc0 + Math.sin(a0) * rad0 * 0.62);
                                const x01 = xc0 + Math.cos(a1) * rad0;
                                const y01 = Math.max(0.03, yc0 + Math.sin(a1) * rad0 * 0.62);
                                const x10 = xc1 + Math.cos(a0) * rad1;
                                const y10 = Math.max(0.03, yc1 + Math.sin(a0) * rad1 * 0.62);
                                const x11 = xc1 + Math.cos(a1) * rad1;
                                const y11 = Math.max(0.03, yc1 + Math.sin(a1) * rad1 * 0.62);
                                pushV(x00, y00, z0, t0, e0);
                                pushV(x01, y01, z0, t0, e1);
                                pushV(x10, y10, z1, t1, e0);
                                pushV(x01, y01, z0, t0, e1);
                                pushV(x11, y11, z1, t1, e1);
                                pushV(x10, y10, z1, t1, e0);
                              }
                            }
                          }
                        } else {
                          const y0 = 0.08;
                          const reach2D = isHigh ? 8.6 : 6.0;
                          const halfStart = 0.22;
                          const halfEnd = isHigh ? 2.35 : 1.70;
                          const rings2D = 5;
                          const addSymFan = (cx, hs, he, reachLen, peakEdge) => {
                            for (let r = 0; r < rings2D; r++) {
                              const t0 = r / rings2D, t1 = (r + 1) / rings2D;
                              const z0 = zFront + reachLen * t0, z1 = zFront + reachLen * t1;
                              const w0 = hs + (he - hs) * t0, w1 = hs + (he - hs) * t1;
                              pushV(cx - w0, y0, z0, t0, 0.0);
                              pushV(cx,      y0, z0, t0, peakEdge);
                              pushV(cx - w1, y0, z1, t1, 0.0);
                              pushV(cx,      y0, z0, t0, peakEdge);
                              pushV(cx,      y0, z1, t1, peakEdge);
                              pushV(cx - w1, y0, z1, t1, 0.0);
                              pushV(cx,      y0, z0, t0, peakEdge);
                              pushV(cx + w0, y0, z0, t0, 0.0);
                              pushV(cx + w1, y0, z1, t1, 0.0);
                              pushV(cx,      y0, z0, t0, peakEdge);
                              pushV(cx + w1, y0, z1, t1, 0.0);
                              pushV(cx,      y0, z1, t1, peakEdge);
                            }
                          };
                          addSymFan(originsX[0], halfStart, halfEnd, reach2D, 1.0);
                          addSymFan(originsX[1], halfStart, halfEnd, reach2D, 1.0);
                          addSymFan(0.0, 0.44, isHigh ? 2.15 : 1.55, reach2D * 0.90, 0.55);
                        }
                        const beamVerts = new Float32Array(verts);
                        gl.bindBuffer(gl.ARRAY_BUFFER, this.beamVbo);
                        gl.bufferData(gl.ARRAY_BUFFER, beamVerts, gl.STATIC_DRAW);
                        this._beamVertCount = beamVerts.length / 10;
                        this._beamCacheKey = beamKey;
                      }
                      if (this._beamVertCount > 0) {
                        if (this.hasVao) gl.bindVertexArray(null);
                        gl.enable(gl.BLEND);
                        gl.blendFunc(gl.SRC_ALPHA, gl.ONE);
                        gl.depthMask(false);
                        gl.uniform1f(this.uIsShadow, 2.0);
                        gl.uniform1f(this.uAlpha, is3D ? (isHigh ? 0.34 : 0.24) : (isHigh ? 0.58 : 0.42));
                        gl.bindBuffer(gl.ARRAY_BUFFER, this.beamVbo);
                        this.bindAttrs(gl, this.beamVbo);
                        gl.drawArrays(gl.TRIANGLES, 0, this._beamVertCount);
                        gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
                        gl.depthMask(true);
                        gl.disable(gl.BLEND);
                      }
                    }

                    if (this.hasVao) gl.bindVertexArray(null);
                    gl.bindBuffer(gl.ARRAY_BUFFER, null);
                  }
                };

                function apply3DBuildingsVisibility() {
                  try {
                    const layers = (map.getStyle() && map.getStyle().layers) ? map.getStyle().layers : [];
                    // Surgical Mali GPU Overdraw Stripper: hide heavy non-driving geometry (3D buildings, footprints,
                    // footpaths, landcover micro-polygons, rail hatchings) to cut GPU fragment/vertex load ~55%!
                    const pruneRe = /building|footway|path|track|steps|bridleway|cycleway|pedestrian|landcover|glacier|ice|sand|wood|scrub|wetland|cemetery|pitch|stadium|aeroway|rail.*hatch/i;
                    for (let i = 0; i < layers.length; i++) {
                      const ly = layers[i];
                      if (!ly || !ly.id) continue;
                      if (ly.id.startsWith('vektor-') || ly.id === 'google-traffic-layer') continue;
                      if (ly.type === 'fill-extrusion') {
                        map.setLayoutProperty(ly.id, 'visibility', 'none');
                      } else if (ly.type !== 'symbol' && pruneRe.test(ly.id)) {
                        map.setLayoutProperty(ly.id, 'visibility', 'none');
                      }
                    }
                  } catch (e) {}
                }

                let areaSelectLock = false;
                function bringCustomLayersToTop() {
                  try {
                    if (map.getLayer('vektor-route-glow')) map.moveLayer('vektor-route-glow');
                    if (map.getLayer('vektor-route-casing')) map.moveLayer('vektor-route-casing');
                    if (map.getLayer('vektor-route-line')) map.moveLayer('vektor-route-line');
                    if (map.getLayer('google-labels-layer')) map.moveLayer('google-labels-layer');
                    if (map.getLayer('vektor-speedcams-circle')) map.moveLayer('vektor-speedcams-circle');
                    if (map.getLayer('vektor-speedcams-label')) map.moveLayer('vektor-speedcams-label');
                    if (map.getLayer('vektor-car-3d')) map.moveLayer('vektor-car-3d');
                  } catch (e) {}
                }

                window.setAreaSelectionMode = function(active) {
                  areaSelectLock = !!active;
                  if (areaSelectLock) {
                    userExploring = true;
                    if (relockTimer) clearTimeout(relockTimer);
                    try { map.setPadding({ top: 0, bottom: 0, left: 0, right: 0 }); } catch (e) {}
                    try { map.setMaxPitch(0); } catch (e) {}
                    try { map.touchPitch && map.touchPitch.disable(); } catch (e) {}
                    try {
                      map.easeTo({
                        pitch: 0,
                        bearing: 0,
                        zoom: Math.min(map.getZoom ? map.getZoom() : 12.5, 13.0),
                        duration: 380
                      });
                    } catch (e) {}
                  } else {
                    userExploring = false;
                    try { map.setMaxPitch(perfMode2D ? 0 : 60); } catch (e) {}
                    try {
                      if (perfMode2D) map.touchPitch && map.touchPitch.disable();
                      else map.touchPitch && map.touchPitch.enable();
                    } catch (e) {}
                    if (!isOverviewLock) {
                      try {
                        map.easeTo({
                          center: [lastLon, lastLat],
                          bearing: lastBearing,
                          zoom: presetZoom,
                          pitch: perfMode2D ? 0 : presetPitch,
                          padding: getChasePadding(perfMode2D ? 0 : presetPitch),
                          duration: 500
                        });
                      } catch (e) {}
                    }
                  }
                };

                function attachCustomLayers() {
                  let layers = [];
                  try { layers = (map.getStyle() && map.getStyle().layers) ? map.getStyle().layers : []; } catch (e) { layers = []; }
                  apply3DBuildingsVisibility();

                  let labelInsertBeforeId = undefined;
                  for (let i = 0; i < layers.length; i++) {
                    if (layers[i] && layers[i].type === 'symbol') {
                      labelInsertBeforeId = layers[i].id;
                      break;
                    }
                  }

                  // 1. Live Google Traffic transparent overlay
                  try {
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
                    }
                    if (!map.getLayer('google-traffic-layer')) {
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
                  } catch (e) {}

                  // 2. Real-Time Traffic-Colored Navigation Route Layer (ALWAYS preserved across Day/Night style switches)
                  try {
                    if (!map.getSource('vektor-route')) {
                      map.addSource('vektor-route', { type: 'geojson', data: pendingRouteGeoJson });
                    } else {
                      map.getSource('vektor-route').setData(pendingRouteGeoJson);
                    }
                    if (!map.getLayer('vektor-route-glow')) {
                      map.addLayer({
                        id: 'vektor-route-glow',
                        type: 'line',
                        source: 'vektor-route',
                        layout: { 'line-join': 'round', 'line-cap': 'round' },
                        paint: {
                          'line-color': '#38BDF8',
                          'line-width': ['interpolate', ['linear'], ['zoom'], 8, 16, 13, 24, 17, 32],
                          'line-blur': 3,
                          'line-opacity': currentDarkStyle ? 0.42 : 0.28
                        }
                      });
                    }
                    if (!map.getLayer('vektor-route-casing')) {
                      map.addLayer({
                        id: 'vektor-route-casing',
                        type: 'line',
                        source: 'vektor-route',
                        layout: { 'line-join': 'round', 'line-cap': 'round' },
                        paint: {
                          'line-color': currentDarkStyle ? '#FFFFFF' : '#0F172A',
                          'line-width': ['interpolate', ['linear'], ['zoom'], 8, 10.5, 13, 16.0, 17, 21.5],
                          'line-opacity': 0.96
                        }
                      });
                    }
                    if (!map.getLayer('vektor-route-line')) {
                      map.addLayer({
                        id: 'vektor-route-line',
                        type: 'line',
                        source: 'vektor-route',
                        layout: { 'line-join': 'round', 'line-cap': 'round' },
                        paint: {
                          'line-color': ['coalesce', ['get', 'color'], '#2563EB'],
                          'line-width': ['interpolate', ['linear'], ['zoom'], 8, 7.2, 13, 11.4, 17, 15.6]
                        }
                      });
                    }
                  } catch (e) {}

                  // 3. Speed Camera Markers (below 3D Car)
                  if (!map.getSource('vektor-speedcams')) {
                    map.addSource('vektor-speedcams', { type: 'geojson', data: pendingSpeedCamsGeoJson });
                    map.addLayer({
                      id: 'vektor-speedcams-circle',
                      type: 'circle',
                      source: 'vektor-speedcams',
                      minzoom: 11,
                      paint: {
                        'circle-radius': ['interpolate', ['linear'], ['zoom'], 11, 5.5, 15, 9.5, 18, 12],
                        'circle-color': ['coalesce', ['get', 'color'], ['match', ['get', 'source'], 'CUSTOM', '#0ea5e9', 'OSM', '#f59e0b', '#dc2626']],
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
                        'text-field': ['coalesce', ['get', 'badge'], ['to-string', ['get', 'limit']]],
                        'text-size': 9.5,
                        'text-allow-overlap': true,
                        'text-ignore-placement': true
                      },
                      paint: {
                        'text-color': '#ffffff'
                      }
                    });
                  }

                  // Keep ALL place & road names upright & high-contrast + show nearby POIs/localities from loaded vector tiles
                  try {
                    const stObj = map.getStyle();
                    const styleLayers = (stObj && stObj.layers) ? stObj.layers : [];
                    let vecSrcId = null;
                    if (stObj && stObj.sources) {
                      const srcKeys = Object.keys(stObj.sources);
                      for (let si = 0; si < srcKeys.length; si++) {
                        if (stObj.sources[srcKeys[si]] && stObj.sources[srcKeys[si]].type === 'vector') {
                          vecSrcId = srcKeys[si];
                          break;
                        }
                      }
                    }
                    const txtCol = currentDarkStyle ? '#e2e8f0' : '#0f172a';
                    const haloCol = currentDarkStyle ? '#090d16' : '#ffffff';
                    let baseFont = null;
                    for (let li = 0; li < styleLayers.length; li++) {
                      const ly = styleLayers[li];
                      if (ly && ly.type === 'symbol' && !ly.id.startsWith('vektor-')) {
                        if (!baseFont && ly.layout && ly.layout['text-font']) baseFont = ly.layout['text-font'];
                        try { map.setLayoutProperty(ly.id, 'visibility', 'visible'); } catch (e) {}
                        try { map.setLayoutProperty(ly.id, 'text-rotation-alignment', 'viewport'); } catch (e) {}
                        try { map.setLayoutProperty(ly.id, 'text-pitch-alignment', 'viewport'); } catch (e) {}
                        if (currentDarkStyle) {
                          try { map.setPaintProperty(ly.id, 'text-color', txtCol); } catch (e) {}
                          try { map.setPaintProperty(ly.id, 'text-halo-color', haloCol); } catch (e) {}
                          try { map.setPaintProperty(ly.id, 'text-halo-width', 1.6); } catch (e) {}
                        }
                      }
                    }
                    // Google Maps Transparent Labels Overlay ONLY when falling back from Ola Maps (Ola Maps has native upright vector labels!)
                    if (!usingOlaMaps) {
                      try {
                        if (!map.getSource('google-labels')) {
                          map.addSource('google-labels', {
                            type: 'raster',
                            tiles: [
                              'https://mt0.google.com/vt/lyrs=h&hl=en&x={x}&y={y}&z={z}&scale=2',
                              'https://mt1.google.com/vt/lyrs=h&hl=en&x={x}&y={y}&z={z}&scale=2',
                              'https://mt2.google.com/vt/lyrs=h&hl=en&x={x}&y={y}&z={z}&scale=2',
                              'https://mt3.google.com/vt/lyrs=h&hl=en&x={x}&y={y}&z={z}&scale=2'
                            ],
                            tileSize: 256,
                            maxzoom: 20
                          });
                        }
                        if (!map.getLayer('google-labels-layer')) {
                          map.addLayer({
                            id: 'google-labels-layer',
                            type: 'raster',
                            source: 'google-labels',
                            paint: {
                              'raster-opacity': currentDarkStyle ? 0.94 : 0.88,
                              'raster-contrast': currentDarkStyle ? 0.14 : 0.22
                            }
                          });
                        }
                      } catch (e) {}
                    }
                  } catch (e) {}

                  // 4. WebGL 3D Car Layer — ALWAYS topmost above route, cameras & traffic!
                  if (!map.getLayer('vektor-car-3d')) {
                    map.addLayer(car3DLayer);
                  }
                  bringCustomLayersToTop();

                  if (destCoord && !destMarker) {
                    destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat(destCoord).addTo(map);
                  }
                }

                map.on('error', (ev) => {
                  try {
                    const msg = String((ev && ev.error && ev.error.message) || '');
                    const st = ev && ev.error && ev.error.status;
                    if (usingOlaMaps && !olaFallbackTriggered && (st === 401 || st === 403 || st === 429 || msg.indexOf('olamaps.io') >= 0)) {
                      olaFallbackTriggered = true;
                      usingOlaMaps = false;
                      map.setStyle(getStyleUrlForMode(currentDarkStyle), { diff: false });
                    }
                  } catch (e) {}
                });
                map.on('style.load', attachCustomLayers);
                map.on('load', () => {
                  try { map.setPadding(getChasePadding(presetPitch)); } catch (e) {}
                });

                window.setPerformanceMode = function(isPerf, z, p, lat, lon, bearing) {
                  perfMode2D = !!isPerf;
                  try { map.setMaxPitch(perfMode2D ? 0 : 60); } catch (e) {}
                  try {
                    if (perfMode2D) map.touchPitch && map.touchPitch.disable();
                    else map.touchPitch && map.touchPitch.enable();
                  } catch (e) {}
                  apply3DBuildingsVisibility();
                  if (typeof z === 'number' && isFinite(z)) presetZoom = z;
                  presetPitch = perfMode2D ? 0 : ((typeof p === 'number' && isFinite(p)) ? p : 50);
                  if (typeof lat === 'number' && typeof lon === 'number') { lastLat = lat; lastLon = lon; dispLat = lat; dispLon = lon; targetLat = lat; targetLon = lon; }
                  if (typeof bearing === 'number' && isFinite(bearing)) { lastBearing = bearing; dispBearing = bearing; targetBearing = bearing; }
                  isOverviewLock = false;
                  userExploring = false;
                  presetAnimUntilMs = Date.now() + 700;
                  map.easeTo({
                    center: [lastLon, lastLat],
                    zoom: presetZoom,
                    pitch: presetPitch,
                    bearing: lastBearing,
                    padding: getChasePadding(presetPitch),
                    duration: perfMode2D ? 320 : 550
                  });
                  map.triggerRepaint();
                };

                window.setMapDarkTheme = function(isDark, isGrey) {
                  const wantDark = !!isDark;
                  const wantGrey = !!isGrey;
                  currentGreyMode = wantGrey;
                  const bg = wantGrey ? '#232a35' : (wantDark ? '#0b0f17' : '#e2e8f0');
                  document.documentElement.style.background = bg;
                  document.body.style.background = bg;
                  const el = document.getElementById('map');
                  if (el) {
                    el.style.background = bg;
                    el.classList.toggle('grey-mode', wantGrey);
                  }
                  if (wantDark === currentDarkStyle) {
                    try { map.triggerRepaint(); } catch (e) {}
                    return;
                  }
                  currentDarkStyle = wantDark;
                  const nextUrl = getStyleUrlForMode(wantDark);
                  map.setStyle(nextUrl, { diff: false });
                  map.once('styledata', () => { attachCustomLayers(); });
                  setTimeout(() => { attachCustomLayers(); try { map.triggerRepaint(); } catch (e) {} }, 500);
                  setTimeout(() => { attachCustomLayers(); try { map.triggerRepaint(); } catch (e) {} }, 1400);
                };

                window.triggerResize = function() {
                  try { map.resize(); } catch (e) {}
                };

                function scheduleRelock() {
                  if (isOverviewLock || areaSelectLock) return;
                  if (relockTimer) clearTimeout(relockTimer);
                  relockTimer = setTimeout(() => {
                    if (isOverviewLock) return;
                    userExploring = false;
                    const pNow = perfMode2D ? 0 : presetPitch;
                    presetAnimUntilMs = Date.now() + 750;
                    map.easeTo({
                      center: [lastLon, lastLat],
                      bearing: lastBearing,
                      zoom: presetZoom,
                      pitch: pNow,
                      padding: getChasePadding(pNow),
                      duration: 550
                    });
                  }, 3500);
                }
                ['dragstart', 'rotatestart', 'pitchstart', 'zoomstart'].forEach(ev => {
                  map.on(ev, (e) => { if (e && e.originalEvent) { userExploring = true; if (relockTimer) clearTimeout(relockTimer); } });
                });
                ['dragend', 'rotateend', 'pitchend', 'zoomend'].forEach(ev => {
                  map.on(ev, (e) => { if (e && e.originalEvent && !isOverviewLock && !areaSelectLock) scheduleRelock(); });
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

                const NORMAL_TRAFFIC_OPACITY = ['interpolate', ['linear'], ['zoom'], 8, 0.20, 11, 0.32, 13.5, 0.50, 16, 0.72];
                const NAV_DIM_TRAFFIC_OPACITY = ['interpolate', ['linear'], ['zoom'], 8, 0.10, 13, 0.18, 16, 0.26];
                function hasActiveRouteNow() {
                  return !!(pendingRouteGeoJson && pendingRouteGeoJson.features && pendingRouteGeoJson.features.length > 0);
                }
                function applyTrafficOpacity(overview) {
                  try {
                    if (map.getLayer('google-traffic-layer')) {
                      const op = overview ? 0.10 : (hasActiveRouteNow() ? NAV_DIM_TRAFFIC_OPACITY : NORMAL_TRAFFIC_OPACITY);
                      map.setPaintProperty('google-traffic-layer', 'raster-opacity', op);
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
                window.setStopPins = function(coordsArr) {
                  stopMarkers.forEach(m => m.remove());
                  stopMarkers = [];
                  if (Array.isArray(coordsArr)) {
                    coordsArr.forEach(c => {
                      if (Array.isArray(c) && c.length >= 2) {
                        stopMarkers.push(new maplibregl.Marker({ color: '#f59e0b' }).setLngLat([c[0], c[1]]).addTo(map));
                      }
                    });
                  }
                };
                window.setTrafficRoute = function(geojsonObj) {
                  pendingRouteGeoJson = geojsonObj || { type: 'FeatureCollection', features: [] };
                  const src = map.getSource('vektor-route');
                  if (src) {
                    src.setData(pendingRouteGeoJson);
                  } else {
                    attachCustomLayers();
                  }
                  applyTrafficOpacity(isOverviewLock);
                  bringCustomLayersToTop();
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
                  stopMarkers.forEach(m => m.remove());
                  stopMarkers = [];
                  map.triggerRepaint();
                };
                window.showRouteOverview = function(minLon, minLat, maxLon, maxLat, bottomFrac, topFrac) {
                  isOverviewLock = true;
                  userExploring = true;
                  if (interpRafId) { cancelAnimationFrame(interpRafId); interpRafId = 0; }
                  if (relockTimer) clearTimeout(relockTimer);
                  try { map.stop(); } catch (e) {}
                  function ensureRouteVisibleOnTop() {
                    try {
                      if (!map.getSource('vektor-route') || !map.getLayer('vektor-route-line')) {
                        attachCustomLayers();
                      }
                      const rSrc = map.getSource('vektor-route');
                      if (rSrc && pendingRouteGeoJson && pendingRouteGeoJson.features && pendingRouteGeoJson.features.length > 0) {
                        rSrc.setData(pendingRouteGeoJson);
                      }
                      if (map.getLayer('vektor-route-glow')) map.setLayoutProperty('vektor-route-glow', 'visibility', 'visible');
                      if (map.getLayer('vektor-route-casing')) map.setLayoutProperty('vektor-route-casing', 'visibility', 'visible');
                      if (map.getLayer('vektor-route-line')) map.setLayoutProperty('vektor-route-line', 'visibility', 'visible');
                      applyTrafficOpacity(true);
                      bringCustomLayersToTop();
                      map.triggerRepaint();
                    } catch (e) {}
                  }
                  ensureRouteVisibleOnTop();
                  try {
                    const spanLon = Math.max(Math.abs(maxLon - minLon), 0.003);
                    const spanLat = Math.max(Math.abs(maxLat - minLat), 0.003);
                    const padLon = spanLon * 0.08;
                    const padLat = spanLat * 0.08;
                    const vh = window.innerHeight || 720;
                    const tRaw = (typeof topFrac === 'number' && topFrac > 0 && topFrac < 0.36)
                      ? Math.round(vh * topFrac) + 14
                      : 74;
                    const tPad = Math.min(tRaw, Math.round(vh * 0.24));
                    const bRaw = (typeof bottomFrac === 'number' && bottomFrac > 0.04 && bottomFrac < 0.72)
                      ? Math.round(vh * bottomFrac) + 14
                      : Math.round(vh * 0.26);
                    const bPad = Math.min(bRaw, Math.max(48, Math.round(vh * 0.32)));
                    map.once('moveend', function() {
                      if (isOverviewLock) ensureRouteVisibleOnTop();
                    });
                    map.fitBounds(
                      [[minLon - padLon, minLat - padLat], [maxLon + padLon, maxLat + padLat]],
                      { padding: { top: tPad, bottom: bPad, left: 36, right: 56 }, pitch: 0, bearing: 0, maxZoom: 16.0, duration: 280 }
                    );
                    setTimeout(function() { if (isOverviewLock) ensureRouteVisibleOnTop(); }, 340);
                  } catch (e) {
                    map.easeTo({ center: [lastLon, lastLat], zoom: 12.5, pitch: 0, bearing: 0, duration: 280 });
                  }
                  map.triggerRepaint();
                };
                window.resumeChaseCamera = function(z, p, lat, lon, bearing) {
                  isOverviewLock = false;
                  userExploring = false;
                  applyTrafficOpacity(false);
                  if (relockTimer) clearTimeout(relockTimer);
                  if (typeof z === 'number' && isFinite(z)) presetZoom = z;
                  presetPitch = perfMode2D ? 0 : ((typeof p === 'number' && isFinite(p)) ? p : presetPitch);
                  if (typeof lat === 'number' && typeof lon === 'number') { lastLat = lat; lastLon = lon; dispLat = lat; dispLon = lon; targetLat = lat; targetLon = lon; }
                  if (typeof bearing === 'number' && isFinite(bearing)) { lastBearing = bearing; dispBearing = bearing; targetBearing = bearing; }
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
                window.applyCamPreset = function(z, p, lat, lon, bearing) {
                  isOverviewLock = false;
                  userExploring = false;
                  applyTrafficOpacity(false);
                  if (relockTimer) clearTimeout(relockTimer);
                  if (typeof z === 'number' && isFinite(z)) presetZoom = z;
                  presetPitch = perfMode2D ? 0 : ((typeof p === 'number' && isFinite(p)) ? p : presetPitch);
                  if (typeof lat === 'number' && typeof lon === 'number') { lastLat = lat; lastLon = lon; dispLat = lat; dispLon = lon; targetLat = lat; targetLon = lon; }
                  if (typeof bearing === 'number' && isFinite(bearing)) { lastBearing = bearing; dispBearing = bearing; targetBearing = bearing; }
                  presetAnimUntilMs = Date.now() + 700;
                  map.easeTo({
                    center: [lastLon, lastLat],
                    zoom: presetZoom,
                    pitch: presetPitch,
                    bearing: lastBearing,
                    padding: getChasePadding(presetPitch),
                    duration: 480
                  });
                  map.triggerRepaint();
                };
                let lastSpeedKmh = 0;
                let carOnElevatedHighway = false;
                let lastElevCheckMs = 0;
                let roadAlignedOnce = false;
                let lastRoadSnapAtMs = 0;

                function computeRoadTangentBearing(lon1, lat1, lon2, lat2) {
                  const rad = Math.PI / 180;
                  const y = Math.sin((lon2 - lon1) * rad) * Math.cos(lat2 * rad);
                  const x = Math.cos(lat1 * rad) * Math.sin(lat2 * rad) -
                            Math.sin(lat1 * rad) * Math.cos(lat2 * rad) * Math.cos((lon2 - lon1) * rad);
                  return (Math.atan2(y, x) * 180 / Math.PI + 360) % 360;
                }

                function tryAutoAlignToRoad(forceNow) {
                  if (userExploring || isOverviewLock || lastSpeedKmh >= 4) return;
                  const nowMs = Date.now();
                  if (!forceNow && roadAlignedOnce && (nowMs - lastRoadSnapAtMs) < 12000) return;
                  try {
                    const px = map.project([lastLon, lastLat]);
                    const box = [[px.x - 42, px.y - 42], [px.x + 42, px.y + 42]];
                    const feats = map.queryRenderedFeatures(box);
                    let bestDistSq = Infinity;
                    let bestBrg = null;
                    for (let i = 0; i < feats.length; i++) {
                      const f = feats[i];
                      if (!f || !f.geometry) continue;
                      const sl = f.sourceLayer || (f.layer && f.layer['source-layer']) || '';
                      if (sl !== 'transportation' && !(f.layer && f.layer.id && f.layer.id.indexOf('road') >= 0)) continue;
                      const rCls = (f.properties && f.properties.class) ? String(f.properties.class) : '';
                      const rBrun = (f.properties && f.properties.brunnel) ? String(f.properties.brunnel) : '';
                      // When cruising >= 35 km/h, ignore service/residential roads underneath flyovers!
                      if (lastSpeedKmh >= 35 && (rCls === 'service' || rCls === 'minor' || rCls === 'residential') && rBrun !== 'bridge') continue;
                      const lines = f.geometry.type === 'LineString'
                        ? [f.geometry.coordinates]
                        : (f.geometry.type === 'MultiLineString' ? f.geometry.coordinates : []);
                      for (let li = 0; li < lines.length; li++) {
                        const pts = lines[li];
                        for (let pi = 0; pi < pts.length - 1; pi++) {
                          const a = pts[pi], b = pts[pi + 1];
                          const dx = b[0] - a[0], dy = b[1] - a[1];
                          const lenSq = dx * dx + dy * dy;
                          if (lenSq < 1e-11) continue;
                          let t = ((lastLon - a[0]) * dx + (lastLat - a[1]) * dy) / lenSq;
                          if (t < 0) t = 0; else if (t > 1) t = 1;
                          const cx = a[0] + t * dx, cy = a[1] + t * dy;
                          const dSq = (lastLon - cx) * (lastLon - cx) + (lastLat - cy) * (lastLat - cy);
                          if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            bestBrg = computeRoadTangentBearing(a[0], a[1], b[0], b[1]);
                          }
                        }
                      }
                    }
                    if (bestBrg !== null && bestDistSq < 0.00000035) {
                      const opp = (bestBrg + 180) % 360;
                      const diff1 = Math.abs((((bestBrg - lastBearing) + 540) % 360) - 180);
                      const diff2 = Math.abs((((opp - lastBearing) + 540) % 360) - 180);
                      const chosen = diff1 <= diff2 ? bestBrg : opp;
                      const delta = Math.abs((((chosen - lastBearing) + 540) % 360) - 180);
                      roadAlignedOnce = true;
                      lastRoadSnapAtMs = nowMs;
                      if (delta >= 4 && delta <= 88) {
                        lastBearing = chosen;
                        startSmoothGlide(lastLat, lastLon, lastBearing, presetZoom, 480);
                      }
                    }
                  } catch (e) {}
                }

                map.on('idle', function() {
                  if (!roadAlignedOnce && lastSpeedKmh < 4) tryAutoAlignToRoad(true);
                });

                window.updateCarLocation = function(lat, lon, bearing, dynZoom, spdKmh) {
                  const nowFix = performance.now();
                  const fixDt = lastGpsFixMs > 0 ? Math.min(1150, Math.max(380, nowFix - lastGpsFixMs)) : 520;
                  lastGpsFixMs = nowFix;

                  // Teleport cleanly if jumping > 250m (e.g. initial GPS lock)
                  const jumpDeg = Math.hypot(lat - dispLat, lon - dispLon);
                  lastLat = lat; lastLon = lon;
                  if (typeof spdKmh === 'number' && isFinite(spdKmh)) lastSpeedKmh = spdKmh;
                  if (typeof bearing === 'number' && isFinite(bearing) && (lastSpeedKmh >= 3 || !roadAlignedOnce)) {
                    lastBearing = bearing;
                  }
                  if (lastSpeedKmh >= 4) roadAlignedOnce = false;

                  const targetZ = (typeof dynZoom === 'number' && isFinite(dynZoom)) ? dynZoom : presetZoom;
                  if (jumpDeg > 0.0025) {
                    dispLat = lat; dispLon = lon; dispBearing = lastBearing; dispZoom = targetZ;
                    startLat = lat; startLon = lon; startBearing = lastBearing; startZoom = targetZ;
                    targetLat = lat; targetLon = lon; targetBearing = lastBearing; targetZoom = targetZ;
                    if (!userExploring && !isOverviewLock) {
                      const pNow = perfMode2D ? 0 : presetPitch;
                      map.jumpTo({ center: [lon, lat], bearing: lastBearing, zoom: targetZ, pitch: pNow, padding: getChasePadding(pNow) });
                    }
                  } else {
                    startSmoothGlide(lat, lon, lastBearing, targetZ, Math.round(fixDt * 1.05));
                  }

                  if (nowFix - lastElevCheckMs > 1800) {
                    lastElevCheckMs = nowFix;
                    try {
                      const pxy = map.project([lon, lat]);
                      const hFeats = map.queryRenderedFeatures([[pxy.x - 18, pxy.y - 18], [pxy.x + 18, pxy.y + 18]]);
                      let onElev = false;
                      for (let hi = 0; hi < hFeats.length; hi++) {
                        const hp = hFeats[hi] && hFeats[hi].properties;
                        if (!hp) continue;
                        if (hp.brunnel === 'bridge' || (lastSpeedKmh >= 42 && (hp.class === 'motorway' || hp.class === 'trunk'))) {
                          onElev = true;
                          break;
                        }
                      }
                      carOnElevatedHighway = onElev;
                    } catch (e) {}
                  }
                  if (lastSpeedKmh < 4 && !roadAlignedOnce) {
                    setTimeout(function() { tryAutoAlignToRoad(false); }, 650);
                  }
                };
                window.flyToDest = function(lat, lon) {
                  destCoord = [lon, lat];
                  if (destMarker) destMarker.remove();
                  destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat(destCoord).addTo(map);
                  map.flyTo({ center: [lon, lat], zoom: 16.0, pitch: perfMode2D ? 0 : 38, duration: 750 });
                };
                window.setDestPin = function(lat, lon) {
                  destCoord = [lon, lat];
                  if (destMarker) destMarker.remove();
                  destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat(destCoord).addTo(map);
                };
                window.setCarHeadlights = function(beam, spd, brk) {
                  carHeadlightBeam = beam || 0;
                  map.triggerRepaint();
                };
                window.getMapCenterCoords = function() {
                  var ctr = map.getCenter();
                  return ctr.lat + ',' + ctr.lng;
                };
                window.getMapBoundsCoords = function() {
                  var b = map.getBounds();
                  var s = b.getSouth(), n = b.getNorth(), w = b.getWest(), e = b.getEast();
                  var dLat = (n - s) * 0.18, dLon = (e - w) * 0.18;
                  return (s + dLat) + ',' + (w + dLon) + ',' + (n - dLat) + ',' + (e - dLon);
                };
                map.on('load', function() { window.__mapLibreLoaded = true; });
                map.on('error', function() { if (!window.__mapLibreLoaded) window.__startZeroWebGl2D(); });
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
            previewRouteToPoint(MapPt(coordMatch.groupValues[1].toDouble(), coordMatch.groupValues[2].toDouble()), "Saved Location", query)
            return
        }

        previewCard.isVisible = true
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
        val json = buildRouteGeoJson(segments)
        lastTrafficRouteGeoJson = json
        webMapView?.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($json);", null)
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
            liteNavView?.fitRouteOverview(bottomInsetFraction = 0.42f)
        } else if (isOverviewMode) {
            liteNavView?.fitRouteOverview(bottomInsetFraction = 0.28f)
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
                background = AppConfig.roundedBg(ctx, if (selected) p.surface else p.surfaceContainer, 14, if (selected) p.primary else p.outline)
                setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 7, false))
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
                textSize = AppConfig.sp(ctx, 13f)
                typeface = tfBold
                setTextColor(p.textPrimary)
            }
            val tvTag = TextView(ctx).apply {
                text = " • $tag"
                textSize = AppConfig.sp(ctx, 10.5f)
                typeface = tfBold
                setTextColor(if (selected) p.primary else p.textSecondary)
            }
            topLine.addView(tvTime)
            topLine.addView(tvTag)

            val tvDistToll = TextView(ctx).apply {
                text = "${String.format(Locale.US, "%.1f", r.totalDistKm)} km  •  $tollLabel"
                textSize = AppConfig.sp(ctx, 10.8f)
                typeface = tfBold
                setTextColor(
                    if (r.tollCount > 0) 0xFFD4A359.toInt() else p.textSecondary
                )
            }
            val viaClean = r.summaryRoad.ifBlank { "Standard route" }
            val tvVia = TextView(ctx).apply {
                text = "via $viaClean"
                textSize = AppConfig.sp(ctx, 10f)
                typeface = tfReg
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(p.textSecondary)
            }
            box.addView(topLine)
            box.addView(tvDistToll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 2, false) })
            box.addView(tvVia, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 2, false) })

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
            route.tollCount > 0 && route.estTollInr > 0 -> " • Toll ~₹${route.estTollInr}"
            route.tollCount > 0 -> " • ${route.tollCount} Toll"
            else -> " • No Tolls"
        }
        val via = if (route.summaryRoad.isNotBlank()) " • via ${route.summaryRoad}" else ""
        val cleanSub = cleanRouteSubtitle(route.destSubtitle)
        val subPart = if (cleanSub.isNotBlank()) " • $cleanSub" else ""
        previewMeta.text = "${route.totalDurMin} min (${String.format(Locale.US, "%.1f", route.totalDistKm)} km)$tollInfo$via$subPart"
        rebuildRouteOptionChips()
        renderActiveRouteOnMap()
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
        val label = customOriginName?.takeIf { it.isNotBlank() } ?: "Current Location (GPS)"
        btnOriginPill.text = "● From: $label"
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
        if (::pinPickerOverlay.isInitialized) pinPickerOverlay.isVisible = false
        webMapView?.evaluateJavascript("window.setAreaSelectionMode && window.setAreaSelectionMode(false);", null)
        webMapView?.evaluateJavascript("window.getMapCenterCoords ? window.getMapCenterCoords() : '';") { raw ->
            val cleaned = raw?.trim()?.trim('"').orEmpty()
            val parts = cleaned.split(",")
            val lat = parts.getOrNull(0)?.toDoubleOrNull()
            val lon = parts.getOrNull(1)?.toDoubleOrNull()
            if (lat != null && lon != null) {
                customOriginPt = MapPt(lat, lon)
                customOriginName = String.format(Locale.US, "Pinned (%.4f, %.4f)", lat, lon)
                updateOriginPillUi()
                pendingRoute?.let { previewRouteToPoint(it.destPoint, it.destName, it.destSubtitle) }
            }
        }
    }

    private fun swapOriginAndDestination() {
        val curRoute = pendingRoute ?: return
        if (isNavigating) {
            isNavigating = false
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

    private fun previewRouteToPoint(destPt: MapPt, destName: String, destSubtitle: String, autoResumeNav: Boolean = false) {
        if (!autoResumeNav) {
            previewCard.isVisible = true
            updateOriginPillUi()
            routeOptionsScroll.isVisible = false
            previewTitle.text = "● To: $destName" 
            previewLoadingRow.isVisible = true
            previewMeta.isVisible = false
            previewMeta.text = "Finding fastest & alternate routes..."
            btnStartNav.isEnabled = false
        }

        lifecycleScope.launch {
            val origin = customOriginPt ?: MapPt(currentLat, currentLon)
            val waypoints = activeStops.map { it.point }
            val useGoogleRoutes = isAdded && AppConfig.getNavApiProvider(requireContext()) == "google" && AppConfig.getGoogleMapsApiKey(requireContext()).isNotBlank()
            val googleRoutes = if (useGoogleRoutes) fetchGoogleRoutesWithSteps(origin, waypoints, destPt, destName, destSubtitle) else emptyList()
            val routes = if (googleRoutes.isNotEmpty()) googleRoutes else fetchOsrmRoutesWithSteps(origin, waypoints, destPt, destName, destSubtitle)
            if (!isAdded) return@launch

            if (routes.isNotEmpty()) {
                previewRoutes = routes
                selectedRouteIndex = 0
                pendingRoute = routes[0]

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
                    selectPreviewRoute(0)
                    val allPts = routes.flatMap { it.points } + origin + destPt
                    val b = computeBounds(allPts)
                    previewCard.postDelayed({
                        dispatchDynamicRouteOverview(b, destPt)
                    }, 95L)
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

    private fun startActiveNavigation() {
        val route = pendingRoute ?: return
        isNavigating = true
        navTripStartMeters = tripDistanceMeters
        navTripStartMs = System.currentTimeMillis()
        navTripMaxKmh = currentSpeedKmh
        overviewAltRefreshJob?.cancel()
        if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        activeStepIdx = 0
        lastSpokenKey = ""
        previewCard.isVisible = false
        navBannerCard.isVisible = true
        btnAddStopNav.isVisible = true
        addStopPanel.isVisible = false
        updateViaStopBar()

        renderActiveRouteOnMap()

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

    private fun dispatchDynamicRouteOverview(b: DoubleArray, destPt: MapPt) {
        if (!isAdded) return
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
                val padH = AppConfig.dp(ctx, 11, false)
                val padV = AppConfig.dp(ctx, 8, false)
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
                    navSubText.text = "ETA $etaClock • ${String.format(Locale.US, "%.1f", rt.totalDistKm)} km • ${rt.totalDurMin} min"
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
            card.background = if (sel) AppConfig.tintedFrostedBg(ctx, 0xFF0A84FF.toInt(), 16) else AppConfig.floatingSurfaceBg(ctx, p, 16)
            val topTv = TextView(ctx).apply {
                text = "${rt.totalDurMin} min • $deltaStr"
                textSize = AppConfig.sp(ctx, 13f)
                typeface = tfBold
                setTextColor(if (sel) Color.WHITE else p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tollStr = when {
                rt.tollCount > 0 && rt.estTollInr > 0 -> "Toll ~₹${rt.estTollInr}"
                rt.tollCount > 0 -> "${rt.tollCount} Toll"
                else -> "No Tolls"
            }
            val midTv = TextView(ctx).apply {
                text = "${String.format(Locale.US, "%.1f", rt.totalDistKm)} km • $tollStr"
                textSize = AppConfig.sp(ctx, 11f)
                typeface = tfBold
                setTextColor(if (sel) 0xFFF1F5F9.toInt() else if (rt.tollCount > 0) 0xFFF59E0B.toInt() else p.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val viaTv = TextView(ctx).apply {
                text = if (rt.summaryRoad.isNotBlank()) "via ${rt.summaryRoad}" else "Route ${idx + 1}"
                textSize = AppConfig.sp(ctx, 10.5f)
                typeface = tf
                setTextColor(if (sel) 0xFFE2E8F0.toInt() else p.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(topTv)
            card.addView(midTv)
            card.addView(viaTv)
            overviewAltRoutesBar.addView(
                card,
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (idx < routesToShow.lastIndex) marginEnd = AppConfig.dp(ctx, 8, false)
                }
            )
        }
    }

    private fun toggleRouteOverview() {
        val route = pendingRoute ?: return
        if (!isNavigating) return
        if (!isOverviewMode) {
            isOverviewMode = true
            btnRouteOverview.text = "Resume"
            liteNavView?.fitRouteOverview(bottomInsetFraction = 0.28f)
            addStopPanel.isVisible = false
            renderOverviewAltRouteCards()
            val allPts = (if (previewRoutes.isNotEmpty()) previewRoutes.flatMap { it.points } else route.points) +
                MapPt(currentLat, currentLon) + route.destPoint
            val b = computeBounds(allPts)
            // Always guarantee a non-empty route polyline is pushed to MapLibre immediately on Overview tap
            val routeJsonNow = if (lastTrafficRouteGeoJson.isNotBlank() && lastTrafficRouteGeoJson.contains("LineString")) {
                lastTrafficRouteGeoJson
            } else {
                buildRouteGeoJson(listOf(route.points to 0xFF1A73E8.toInt())).also { lastTrafficRouteGeoJson = it }
            }
            webMapView?.evaluateJavascript("window.setTrafficRoute && window.setTrafficRoute($routeJsonNow);", null)
            overviewAltRoutesBar.post {
                if (isAdded && isOverviewMode) dispatchDynamicRouteOverview(b, route.destPoint)
            }
            // Refresh alternative route cards in background WITHOUT clearing or flickering the active visible route
            overviewAltRefreshJob?.cancel()
            overviewAltRefreshJob = lifecycleScope.launch {
                val originNow = MapPt(currentLat, currentLon)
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
                    val freshPts = fresh.flatMap { it.points } + originNow + route.destPoint
                    val freshB = computeBounds(freshPts)
                    overviewAltRoutesBar.post {
                        if (isAdded && isOverviewMode) dispatchDynamicRouteOverview(freshB, route.destPoint)
                    }
                }
            }
        } else {
            overviewAltRefreshJob?.cancel()
            isOverviewMode = false
            userExploringMap = false
            autoRelockHandler.removeCallbacks(clearExploreRunnable)
            btnRouteOverview.text = "Overview"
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
        if (isAdded) {
            AppConfig.saveParkedLocation(requireContext(), currentLat, currentLon, endedDest ?: "Parked Car")
        }
        isNavigating = false
        overviewAltRefreshJob?.cancel()
        if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        navBannerCard.isVisible = false
        btnAddStopNav.isVisible = false
        addStopPanel.isVisible = false
        viaStopBar.isVisible = false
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
        liteNavView?.clearRoute()
        customOriginPt = null
        customOriginName = null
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
        isNavigating = false
        overviewAltRefreshJob?.cancel()
        if (::overviewAltRoutesBar.isInitialized) overviewAltRoutesBar.isVisible = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        routeTrafficJob?.cancel()
        routeTrafficRefreshJob?.cancel()
        lastTrafficRouteGeoJson = ""
        lastTrafficSegments = emptyList()
        if (::trafficDelayPill.isInitialized) trafficDelayPill.isVisible = false
        lastBroadcastEtaMin = 0
        (activity as? MainActivity)?.updateNavigationEta(0, "")
        webMapView?.evaluateJavascript("window.clearTrafficRoute && window.clearTrafficRoute();", null)
    }

    private fun updateTurnByTurnProgress(curPt: MapPt) {
        val route = pendingRoute ?: return
        if (customOriginPt != null) return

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
            btnAddStopNav.isVisible = false
            addStopPanel.isVisible = false
            viaStopBar.isVisible = false
            showTripSummaryCard(route.destName, droveKm.coerceAtLeast(0.1), durMin, navTripMaxKmh)
            return
        }

        val now = System.currentTimeMillis()
        if (route.points.size >= 2 && now - lastRerouteMs > 12_000L) {
            val minOffRouteM = route.points.minOf { pt ->
                haversineKm(curPt.latitude, curPt.longitude, pt.latitude, pt.longitude) * 1000.0
            }
            if (minOffRouteM > 65.0) {
                lastRerouteMs = now
                navBannerText.text = "Rerouting..."
                speakAlert("Rerouting")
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

            if (currentSpeedKmh > navTripMaxKmh) navTripMaxKmh = currentSpeedKmh
            val remKm = distToDestM / 1000.0
            val estMin = ((remKm / (currentSpeedKmh.coerceAtLeast(25).toDouble())) * 60.0).roundToInt().coerceAtLeast(1)
            val etaClock = java.text.SimpleDateFormat("h:mm a", Locale.US).format(java.util.Date(System.currentTimeMillis() + estMin * 60_000L))
            val durLabel = if (estMin >= 60) "${estMin / 60}h ${estMin % 60}m" else "$estMin min"
            navSubText.text = "ETA $etaClock • ${String.format(Locale.US, "%.1f", remKm)} km • $durLabel"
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
        if (visible != lastGpsBadgeVisible || gpsBadge.isVisible != visible) {
            lastGpsBadgeVisible = visible
            gpsBadge.isVisible = visible
        }
        setGpsDotColor(dotCol)
    }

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
                applyGpsBadgeState("iPhone NMEA", visible = false, dotCol = 0xFF22C55E.toInt())
            }
            !locEnabled -> {
                applyGpsBadgeState("Location OFF • Tap", visible = true, dotCol = 0xFFEF4444.toInt(), textCol = 0xFFEF4444.toInt())
            }
            hasFreshHwGps -> {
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

        val cleanSpeedKmh = speedKmh?.let { if (it < 3) 0 else it }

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
        refreshLiveWeatherIfNeeded(lat, lon)
        syncWeatherOverlay()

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
                if (bearingDeg != null && bearingDeg > 0f) {
                    val d = (((bearingDeg - pathBearing) + 540f) % 360f) - 180f
                    if (kotlin.math.abs(d) <= 45f) ((pathBearing + d * 0.45f) + 360f) % 360f else pathBearing
                } else pathBearing
            }
            bearingDeg != null && bearingDeg > 0f && movingSpeed >= 5 -> bearingDeg
            pathBearing != null -> pathBearing
            else -> currentBearing
        }

        val effectiveBearing = if (pathBearing != null || (bearingDeg != null && bearingDeg > 0f && movingSpeed >= 5)) {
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
        }
    }

    private fun recenterOnActiveLocation(showSourceToast: Boolean) {
        userExploringMap = false
        autoRelockHandler.removeCallbacks(clearExploreRunnable)
        if (isNavigating && isOverviewMode) {
            isOverviewMode = false
            btnRouteOverview.text = "Overview"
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
        val ctx = requireContext()
        val json = SpeedCameraManager.toAllRadarGeoJsonString(ctx, currentLat, currentLon)
        webMapView?.evaluateJavascript("window.setSpeedCameras && window.setSpeedCameras($json);", null)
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
            val tileH = AppConfig.dp(ctx, 94, false)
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
                            row.addView(View(ctx), LinearLayout.LayoutParams(0, tileH, 1f).apply {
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
                            setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false))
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
                        row.addView(card, LinearLayout.LayoutParams(0, tileH, 1f).apply {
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

        if (::mapTimePill.isInitialized) {
            mapTimePill.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
            mapTimePill.setTextColor(p.textPrimary)
            mapTimePill.textSize = AppConfig.sp(ctx, 14.5f)
            mapTimePill.typeface = tfBold
            mapTimePill.setPadding(AppConfig.dp(ctx, 13, false), 0, AppConfig.dp(ctx, 13, false), 0)
        }
        if (::trafficDelayPill.isInitialized) {
            trafficDelayPill.textSize = AppConfig.sp(ctx, 11.5f)
            trafficDelayPill.typeface = tfBold
            trafficDelayPill.setPadding(AppConfig.dp(ctx, 11), AppConfig.dp(ctx, 5), AppConfig.dp(ctx, 11), AppConfig.dp(ctx, 5))
            if (!AppConfig.isTrafficDelayPillEnabled(ctx)) trafficDelayPill.isVisible = false
        }
        searchBar.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        searchBar.setPadding(AppConfig.dp(ctx, 14, false), 0, AppConfig.dp(ctx, 5, false), 0)

        speedCard.setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6, false))

        speedLimitSign.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(AppConfig.dp(ctx, 4, false), 0xFFDC2626.toInt())
        }
        speedLimitSign.textSize = AppConfig.sp(ctx, 13.5f)
        speedLimitSign.typeface = tfBold
        updateSpeedometerAndSign(currentSpeedKmh)

        applyNavBannerPosition()
        navBannerCard.background = AppConfig.roundedBg(ctx, 0xE6115E38.toInt(), 999, 0x44FFFFFF)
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
        btnRouteOverview.background = AppConfig.roundedBg(ctx, 0xCC0F172A.toInt(), 999, 0x44FFFFFF)
        btnRouteOverview.setPadding(navBtnPadH, navBtnPadV, navBtnPadH, navBtnPadV)
        btnRouteOverview.textSize = AppConfig.sp(ctx, 11f)
        btnRouteOverview.typeface = tfBold
        btnStopNav.background = AppConfig.roundedBg(ctx, 0xE6DC2626.toInt(), 999)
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

        addStopPanel.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
        addStopPanel.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false))
        addStopInput.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
        addStopInput.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 7, false))
        addStopInput.setTextColor(p.textPrimary)
        addStopInput.setHintTextColor(p.textSecondary)
        addStopInput.textSize = AppConfig.sp(ctx, 13f)

        btnAddStopNav.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnAddStopNav.setColorFilter(p.textPrimary)

        previewCard.background = AppConfig.floatingSurfaceBg(ctx, p, 20)
        previewCard.setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 12, false))
        previewTitle.setTextColor(p.textPrimary)
        previewTitle.textSize = AppConfig.sp(ctx, 15.5f)
        previewTitle.typeface = tfBold
        previewMeta.setTextColor(p.textSecondary)
        previewMeta.textSize = AppConfig.sp(ctx, 12.5f)
        btnStartNav.background = AppConfig.tintedFrostedBg(ctx, 0xFF16A34A.toInt(), 999)
        btnStartNav.typeface = tfBold
        btnClosePreview.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnClosePreview.setTextColor(p.textPrimary)

        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textSecondary)
        searchInput.textSize = AppConfig.sp(ctx, 14f)
        searchInput.typeface = tf

        speedText.textSize = AppConfig.sp(ctx, 17f)
        speedText.typeface = tfBold
        unitText.textSize = AppConfig.sp(ctx, 10.5f)
        unitText.typeface = tf

        val railSz = AppConfig.dp(ctx, 38)
        val iconScale = AppConfig.getIconScale(ctx)
        val targetGlyphPx = (AppConfig.dp(ctx, 20, false) * iconScale).toInt()
        val railIconPad = ((railSz - targetGlyphPx) / 2).coerceIn(AppConfig.dp(ctx, 3, false), (railSz * 0.36f).toInt())

        val allRightIconBtns = listOfNotNull(
            if (::btnRecenterRef.isInitialized) btnRecenterRef else null,
            if (::btnTrafficToggle.isInitialized) btnTrafficToggle else null,
            if (::btnPinCam.isInitialized) btnPinCam else null,
            if (::btnThemeToggle.isInitialized) btnThemeToggle else null,
            if (::btnWeather.isInitialized) btnWeather else null,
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
        listOf(btnRecenterRef, btnPinCam).forEach { b ->
            b.background = AppConfig.floatingSurfaceBg(ctx, p, 12)
            b.setColorFilter(p.textPrimary)
        }
        updateTrafficChipLabel()
        updateWeatherButtonUi()
        updateVoiceModeButton()

        btnViewMode.textSize = AppConfig.sp(ctx, 11f * iconScale.coerceIn(0.82f, 1.38f))
        btnViewMode.typeface = tfBold
        btnViewMode.setPadding(0, 0, 0, 0)
        (btnViewMode.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.width = railSz
            lp.height = railSz
            btnViewMode.layoutParams = lp
        }
        btnViewMode.requestLayout()
        updateViewModeChipStyle()
        if (::btnLiteNavToggle.isInitialized) {
            btnLiteNavToggle.textSize = AppConfig.sp(ctx, 9.2f * iconScale.coerceIn(0.82f, 1.25f))
            btnLiteNavToggle.typeface = tfBold
            btnLiteNavToggle.setPadding(0, 0, 0, 0)
            (btnLiteNavToggle.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.width = railSz
                lp.height = railSz
                btnLiteNavToggle.layoutParams = lp
            }
            btnLiteNavToggle.requestLayout()
            updateLiteNavChipStyle()
        }
        if (::btnRailMore.isInitialized) {
            btnRailMore.typeface = tfBold
            (btnRailMore.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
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

        telemetryBar.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
        telemetryBar.setPadding(AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 4))
        telemetrySep1.setTextColor(p.textSecondary)
        telemetrySep2.setTextColor(p.textSecondary)
        if (::telemetrySep3.isInitialized) telemetrySep3.setTextColor(p.textSecondary)
        if (::telemetrySep4.isInitialized) telemetrySep4.setTextColor(p.textSecondary)
        if (::weatherTempPill.isInitialized) {
            weatherTempPill.background = null
            weatherTempPill.setTextColor(p.textPrimary)
            weatherTempPill.textSize = AppConfig.sp(ctx, 10.5f)
            weatherTempPill.typeface = tfBold
            weatherTempPill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        }
        syncWeatherOverlay()

        tripMeterPill.background = null
        tripMeterPill.setTextColor(p.textPrimary)
        tripMeterPill.textSize = AppConfig.sp(ctx, 10.5f)
        tripMeterPill.typeface = tfBold
        tripMeterPill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        updateTripMeterPillUi()

        cngRangePill.background = null
        cngRangePill.textSize = AppConfig.sp(ctx, 10.5f)
        cngRangePill.typeface = tfBold
        cngRangePill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        updateCngRangePillUi()

        obdPill.background = null
        obdPill.textSize = AppConfig.sp(ctx, 10.5f)
        obdPill.typeface = tfBold
        obdPill.setPadding(AppConfig.dp(ctx, 2), 0, AppConfig.dp(ctx, 2), 0)
        updateObdPillUi()
        updateTelemetryBarVisibility()

        pushSpeedCamerasToMap()

        gpsBadge.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
        gpsBadge.textSize = AppConfig.sp(ctx, 10.5f)
        gpsBadge.typeface = tfBold
        gpsBadge.setPadding(AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 4))
        updateGpsBadgeUi()

        val sBtnSz = AppConfig.dp(ctx, 32, false)
        val sBtnPad = AppConfig.dp(ctx, 7, false)
        for (i in 1 until searchBar.childCount) {
            (searchBar.getChildAt(i) as? ImageButton)?.apply {
                background = AppConfig.floatingSurfaceBg(ctx, p, 999)
                setColorFilter(p.textPrimary)
                setPadding(sBtnPad, sBtnPad, sBtnPad, sBtnPad)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = sBtnSz
                    height = sBtnSz
                }
            }
        }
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
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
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

    private fun updateWeatherButtonUi() {
        if (!isAdded || !::btnWeather.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val perf2D = AppConfig.isMapPerformanceMode(ctx)
        val fxActive = AppConfig.isWeatherEffectsEnabled(ctx) && !perf2D
        VektorIcons.set(btnWeather, R.drawable.ic_weather)
        btnWeather.background = if (fxActive) {
            AppConfig.roundedBg(ctx, p.primary, 12)
        } else {
            AppConfig.floatingSurfaceBg(ctx, p, 12)
        }
        btnWeather.setColorFilter(if (fxActive) p.onPrimary else p.textPrimary)
    }

    private fun refreshLiveWeatherIfNeeded(lat: Double, lon: Double, force: Boolean = false) {
        if (!isAdded) return
        if (lat == 0.0 && lon == 0.0) return
        if (weatherFetchJob?.isActive == true && !force) return
        weatherFetchJob?.cancel()
        weatherFetchJob = viewLifecycleOwner.lifecycleScope.launch {
            val snap = WeatherManager.fetchIfNeeded(lat, lon, force = force)
            if (!isAdded || snap == null) return@launch
            updateWeatherPillUi(snap)
            syncWeatherOverlay()
        }
    }

    private fun updateWeatherPillUi(snap: WeatherSnapshot?) {
        if (!isAdded || !::weatherTempPill.isInitialized) return
        if (snap == null) {
            weatherTempPill.visibility = View.GONE
        } else {
            weatherTempPill.text = "${snap.tempC}°C • ${snap.conditionLabel}"
            weatherTempPill.visibility = View.VISIBLE
        }
        updateTelemetryBarVisibility()
    }

    private fun syncWeatherOverlay() {
        if (!isAdded || !::weatherOverlay.isInitialized) return
        val ctx = requireContext()
        val perf2D = AppConfig.isMapPerformanceMode(ctx)
        val fxEnabled = AppConfig.isWeatherEffectsEnabled(ctx)
        val intensity = AppConfig.getWeatherIntensity(ctx)
        val preview = AppConfig.getWeatherPreviewMode(ctx)
        val liveEffect = WeatherManager.latest?.effectKind ?: WeatherEffectKind.NONE
        val resolvedEffect = if (preview == WeatherEffectKind.AUTO_LIVE) liveEffect else preview
        val visibleIn3D = !perf2D && fxEnabled && !AppConfig.isLiteNavMapEnabled(ctx)
        weatherOverlay.updateState(
            effect = resolvedEffect,
            intensityVal = intensity,
            speed = currentSpeedKmh,
            dark = AppConfig.isNightNow(ctx),
            visibleIn3D = visibleIn3D
        )
        updateWeatherButtonUi()
    }

    private fun showWeatherForecastDialog() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val dlg = android.app.Dialog(ctx)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.floatingSurfaceBg(ctx, p, 18)
            setPadding(AppConfig.dp(ctx, 18), AppConfig.dp(ctx, 16), AppConfig.dp(ctx, 18), AppConfig.dp(ctx, 16))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tvTitle = TextView(ctx).apply {
            text = "Live Weather"
            textSize = AppConfig.sp(ctx, 18f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }
        val tvSub = TextView(ctx).apply {
            text = "Loading current location weather..."
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tf
            setTextColor(p.textSecondary)
        }
        titleBox.addView(tvTitle)
        titleBox.addView(tvSub)
        header.addView(titleBox, LinearLayout.LayoutParams(0, -2, 1f))

        val btnRefresh = Button(ctx).apply {
            text = "Refresh"
            isAllCaps = false
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10)
            setPadding(AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 6))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
        }
        header.addView(btnRefresh, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8) })

        val btnClose = TextView(ctx).apply {
            text = "×"
            textSize = AppConfig.sp(ctx, 20f)
            typeface = tfBold
            gravity = Gravity.CENTER
            setTextColor(p.textPrimary)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10)
            setOnClickListener { dlg.dismiss() }
        }
        header.addView(btnClose, LinearLayout.LayoutParams(AppConfig.dp(ctx, 34), AppConfig.dp(ctx, 34)))
        root.addView(header)

        // Current stats banner
        val currentCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14)
            setPadding(AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 10))
        }
        val tvBigTemp = TextView(ctx).apply {
            text = "--°C"
            textSize = AppConfig.sp(ctx, 28f)
            typeface = tfBold
            setTextColor(p.primary)
        }
        val currentMetaCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tvCond = TextView(ctx).apply {
            text = "Fetching..."
            textSize = AppConfig.sp(ctx, 14.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }
        val tvMeta = TextView(ctx).apply {
            text = "Feels --°C • Humidity --% • Wind -- km/h"
            textSize = AppConfig.sp(ctx, 11.5f)
            typeface = tf
            setTextColor(p.textSecondary)
        }
        currentMetaCol.addView(tvCond)
        currentMetaCol.addView(tvMeta)
        currentCard.addView(tvBigTemp, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 14) })
        currentCard.addView(currentMetaCol, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(currentCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 10) })

        // 3D Map Weather Effects Toggle + Intensity + Preview
        val fxCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14)
            setPadding(AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 10))
        }
        val toggleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val toggleLabelCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tvFxTitle = TextView(ctx).apply {
            text = "3D Map Weather Effects"
            textSize = AppConfig.sp(ctx, 13.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }
        val perf2DNow = AppConfig.isMapPerformanceMode(ctx)
        val tvFxHint = TextView(ctx).apply {
            text = if (perf2DNow) "Paused in 2D Performance Mode (switch to 3D to view)" else "Subtle horizon-weighted rain, fog & clouds in 3D view"
            textSize = AppConfig.sp(ctx, 11f)
            typeface = tf
            setTextColor(if (perf2DNow) p.primary else p.textSecondary)
        }
        toggleLabelCol.addView(tvFxTitle)
        toggleLabelCol.addView(tvFxHint)
        val swFx = Switch(ctx).apply {
            isChecked = AppConfig.isWeatherEffectsEnabled(ctx)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setWeatherEffectsEnabled(ctx, checked)
                syncWeatherOverlay()
            }
        }
        toggleRow.addView(toggleLabelCol, LinearLayout.LayoutParams(0, -2, 1f))
        toggleRow.addView(swFx)
        fxCard.addView(toggleRow)

        val intensityRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val curIntPct = (AppConfig.getWeatherIntensity(ctx) * 100f).roundToInt()
        val tvIntLbl = TextView(ctx).apply {
            text = "Effect Intensity: $curIntPct%"
            textSize = AppConfig.sp(ctx, 11.5f)
            typeface = tf
            setTextColor(p.textSecondary)
        }
        val sbInt = SeekBar(ctx).apply {
            max = 70 // 15..85
            progress = (curIntPct - 15).coerceIn(0, 70)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                    val pct = 15 + prog
                    tvIntLbl.text = "Effect Intensity: $pct%"
                    if (fromUser) {
                        AppConfig.setWeatherIntensity(ctx, pct / 100f)
                        syncWeatherOverlay()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        intensityRow.addView(tvIntLbl, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 10) })
        intensityRow.addView(sbInt, LinearLayout.LayoutParams(0, -2, 1f))
        fxCard.addView(intensityRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 8) })

        // Quick preview mode chips
        val previewChips = listOf(
            WeatherEffectKind.AUTO_LIVE,
            WeatherEffectKind.RAIN,
            WeatherEffectKind.FOG,
            WeatherEffectKind.STORM,
            WeatherEffectKind.CLOUDY
        )
        val previewButtons = mutableListOf<Pair<WeatherEffectKind, TextView>>()
        val previewRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun stylePreviewChips() {
            val active = AppConfig.getWeatherPreviewMode(ctx)
            previewButtons.forEach { (kind, tv) ->
                val sel = kind == active
                tv.background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surface, 10)
                tv.setTextColor(if (sel) p.onPrimary else p.textPrimary)
            }
        }
        previewChips.forEach { kind ->
            val chip = TextView(ctx).apply {
                text = kind.label
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tfBold
                setPadding(AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 5), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 5))
                setOnClickListener {
                    AppConfig.setWeatherPreviewMode(ctx, kind)
                    if (!AppConfig.isWeatherEffectsEnabled(ctx)) {
                        AppConfig.setWeatherEffectsEnabled(ctx, true)
                        swFx.isChecked = true
                    }
                    stylePreviewChips()
                    syncWeatherOverlay()
                }
            }
            previewButtons.add(kind to chip)
            previewRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6) })
        }
        stylePreviewChips()
        val previewScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(previewRow)
        }
        fxCard.addView(previewScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 8) })
        root.addView(fxCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 10) })

        // 7-Day Forecast Section
        val tvFcHeader = TextView(ctx).apply {
            text = "7-Day Forecast"
            textSize = AppConfig.sp(ctx, 13f)
            typeface = tfBold
            setTextColor(p.textSecondary)
        }
        root.addView(tvFcHeader, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 12); bottomMargin = AppConfig.dp(ctx, 6) })

        val fcList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val fcScroll = ScrollView(ctx).apply {
            addView(fcList)
        }
        root.addView(fcScroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 195)))

        fun bindSnapshot(snap: WeatherSnapshot?) {
            if (snap == null) {
                tvSub.text = "Waiting for network / GPS..."
                return
            }
            tvSub.text = String.format(Locale.US, "%.3f, %.3f • Open-Meteo Live", snap.lat, snap.lon)
            tvBigTemp.text = "${snap.tempC}°C"
            tvCond.text = snap.conditionLabel
            tvMeta.text = "Feels ${snap.feelsLikeC}°C • Humidity ${snap.humidityPct}% • Wind ${snap.windKmh} km/h"
            fcList.removeAllViews()
            snap.forecast7Days.forEach { d ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10)
                    setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 7), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 7))
                }
                val tvDay = TextView(ctx).apply {
                    text = d.dayLabel
                    textSize = AppConfig.sp(ctx, 12.5f)
                    typeface = tfBold
                    setTextColor(p.textPrimary)
                }
                val tvDCond = TextView(ctx).apply {
                    text = if (d.rainProbPct >= 15) "${d.condition} • ${d.rainProbPct}% rain" else d.condition
                    textSize = AppConfig.sp(ctx, 12f)
                    typeface = tf
                    setTextColor(p.textSecondary)
                }
                val tvRange = TextView(ctx).apply {
                    text = "${d.minC}° / ${d.maxC}°"
                    textSize = AppConfig.sp(ctx, 12.5f)
                    typeface = tfBold
                    setTextColor(p.textPrimary)
                }
                row.addView(tvDay, LinearLayout.LayoutParams(AppConfig.dp(ctx, 84), -2))
                row.addView(tvDCond, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(tvRange, LinearLayout.LayoutParams(-2, -2))
                fcList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 5) })
            }
        }

        bindSnapshot(WeatherManager.latest)
        btnRefresh.setOnClickListener {
            tvSub.text = "Refreshing live weather..."
            viewLifecycleOwner.lifecycleScope.launch {
                val snap = WeatherManager.fetchIfNeeded(currentLat, currentLon, force = true)
                if (isAdded) {
                    updateWeatherPillUi(snap)
                    syncWeatherOverlay()
                    bindSnapshot(snap)
                }
            }
        }
        if (WeatherManager.latest == null) {
            viewLifecycleOwner.lifecycleScope.launch {
                val snap = WeatherManager.fetchIfNeeded(currentLat, currentLon, force = true)
                if (isAdded) {
                    updateWeatherPillUi(snap)
                    syncWeatherOverlay()
                    bindSnapshot(snap)
                }
            }
        }

        dlg.setContentView(root)
        dlg.show()
        val dm = resources.displayMetrics
        dlg.window?.setLayout((dm.widthPixels * 0.62f).toInt().coerceAtLeast(AppConfig.dp(ctx, 420)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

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
        refreshLiveWeatherIfNeeded(currentLat, currentLon)
        syncWeatherOverlay()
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
        if (::weatherOverlay.isInitialized) {
            weatherOverlay.updateState(WeatherEffectKind.NONE, 0.45f, 0, true, false)
        }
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
        weatherFetchJob?.cancel()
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
        locationManager?.removeUpdates(this)
        tts?.stop()
        tts?.shutdown()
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
