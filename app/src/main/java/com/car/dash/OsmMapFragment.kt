package com.car.dash

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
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
    private lateinit var mapView: MapView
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
    private lateinit var searchBar: LinearLayout
    private lateinit var quickRow: LinearLayout
    private lateinit var gpsBadge: TextView
    private lateinit var btnTrafficToggle: Button

    // Location Preview Card (Name + Distance + ETA + Start Navigation / Close)
    private lateinit var previewCard: LinearLayout
    private lateinit var previewTitle: TextView
    private lateinit var previewMeta: TextView
    private lateinit var btnStartNav: Button
    private lateinit var btnClosePreview: Button
    private lateinit var routeOptionsScroll: HorizontalScrollView
    private lateinit var routeOptionsRow: LinearLayout

    private var locationManager: LocationManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val unifiedLocationProvider = UnifiedMapLocationProvider()
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var routeLine: Polyline? = null
    private val alternateRouteLines = mutableListOf<Polyline>()
    private var previewRoutes: List<ActiveRouteData> = emptyList()
    private var selectedRouteIndex = 0
    private var destMarker: Marker? = null
    private var activeProvider: MapProvider? = null

    private var hotspotTcpJob: Job? = null
    private var hotspotUdpJob: Job? = null
    private var wifiGeoIpJob: Job? = null
    private var placeSuggestJob: Job? = null
    private var roadLimitJob: Job? = null
    private var suppressSearchWatch = false

    // Turn-by-Turn Navigation + TTS + Auto-Reroute + Live Road Speed Limit state
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var audioManager: AudioManager? = null
    private var ttsFocusRequest: AudioFocusRequest? = null
    private var pendingRoute: ActiveRouteData? = null
    private var isNavigating = false
    private var isOverviewMode = false
    private var activeStepIdx = 0
    private var lastSpokenKey = ""
    private var lastRerouteMs = 0L

    // Live Road Speed Limit (OSM Overpass maxspeed + MoRTH India road-class fallback)
    @Volatile private var detectedRoadLimitKmh: Int = 60
    @Volatile private var lastRoadLimitLat: Double = 0.0
    @Volatile private var lastRoadLimitLon: Double = 0.0
    @Volatile private var lastRoadLimitFetchMs: Long = 0L
    @Volatile private var lastOverspeedVoiceMs: Long = 0L

    @Volatile private var currentLat: Double = 28.6096
    @Volatile private var currentLon: Double = 77.4290
    @Volatile private var currentBearing: Float = 0f
    @Volatile private var currentSpeedKmh: Int = 0
    @Volatile private var currentLocSource: String = "Default"
    @Volatile private var lastHotspotGpsMs: Long = 0L
    @Volatile private var lastHardwareGpsMs: Long = 0L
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
        val avatarBmp = CarAvatarRenderer.render(ctx, AppConfig.getCarAvatarStyle(ctx))
        myLocationOverlay?.apply {
            setDirectionArrow(avatarBmp, avatarBmp)
            setPersonAnchor(0.5f, 0.5f)
            setDirectionAnchor(0.5f, 0.5f)
        }
        mapView.invalidate()
    }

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
        currentLocSource = savedLoc.third

        val osmBase = File(ctx.cacheDir, "osmdroid").apply { mkdirs() }
        val osmTiles = File(osmBase, "tiles").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = "Vektor/${AppConfig.APP_VERSION} (com.car.dash)"
            osmdroidBasePath = osmBase
            osmdroidTileCache = osmTiles
        }

        mapRoot = FrameLayout(ctx)

        mapView = MapView(ctx).apply {
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            controller.setZoom(15.5)
            controller.setCenter(GeoPoint(currentLat, currentLon))
        }

        val navArrowBmp = CarAvatarRenderer.render(ctx, AppConfig.getCarAvatarStyle(ctx))
        myLocationOverlay = MyLocationNewOverlay(unifiedLocationProvider, mapView).apply {
            setDirectionArrow(navArrowBmp, navArrowBmp)
            setPersonAnchor(0.5f, 0.5f)
            setDirectionAnchor(0.5f, 0.5f)
            enableMyLocation()
            enableFollowLocation()
        }
        mapView.overlays.add(myLocationOverlay)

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
                if (hasFocus && text.isNullOrBlank()) showRecentPlacesDropdown()
            }
            setOnClickListener {
                if (text.isNullOrBlank()) showRecentPlacesDropdown()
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
            setTextColor(Color.WHITE)
            setOnClickListener { toggleRouteOverview() }
        }
        btnStopNav = Button(ctx).apply {
            text = "Stop"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setBackgroundColor(0xFFDC2626.toInt())
            setTextColor(Color.WHITE)
            setOnClickListener { stopNavigation() }
        }
        navBannerCard.addView(navTextCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        navBannerCard.addView(btnRouteOverview, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        navBannerCard.addView(btnStopNav, LinearLayout.LayoutParams(-2, -2))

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

        // Quick Row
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
        val btnCng = makeIconBtn(ctx, R.drawable.ic_fuel, "CNG") { searchAndPreview("CNG Station") }
        val btnCache = makeIconBtn(ctx, R.drawable.ic_download, "Offline Cache") { cacheCurrentAreaOffline() }
        val btnRecenter = makeIconBtn(ctx, R.drawable.ic_gps, "Recenter") { recenterOnActiveLocation(showSourceToast = true) }
        btnTrafficToggle = Button(ctx).apply {
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val next = !AppConfig.isTrafficLayerEnabled(ctx)
                AppConfig.setTrafficLayerEnabled(ctx, next)
                if (activeProvider == MapProvider.GOOGLE_TRAFFIC || activeProvider == MapProvider.GOOGLE_SATELLITE) {
                    applyMapProvider(activeProvider!!, forceReload = true)
                }
                updateTrafficChipLabel()
                Toast.makeText(ctx, if (next) "Live Traffic: ON" else "Live Traffic: OFF", Toast.LENGTH_SHORT).show()
            }
        }
        gpsBadge = TextView(ctx).apply {
            text = currentLocSource
            maxLines = 1
        }

        val chipSz = AppConfig.dp(ctx, 38)
        listOf(btnHome, btnWork, btnCng, btnCache, btnRecenter).forEachIndexed { idx, b ->
            quickRow.addView(b, LinearLayout.LayoutParams(chipSz, chipSz).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 6)
            })
        }
        quickRow.addView(btnTrafficToggle, LinearLayout.LayoutParams(-2, chipSz).apply { marginStart = AppConfig.dp(ctx, 6) })
        quickRow.addView(gpsBadge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = AppConfig.dp(ctx, 6) })

        val topOverlay = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(searchBar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = AppConfig.dp(ctx, 8) })
        topRow.addView(speedCluster, LinearLayout.LayoutParams(-2, -2))
        topOverlay.addView(topRow)
        topOverlay.addView(searchSuggestionsBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })
        topOverlay.addView(navBannerCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6, false) })

        val bottomStack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        bottomStack.addView(previewCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
        bottomStack.addView(quickRow, LinearLayout.LayoutParams(-2, -2))

        mapRoot.addView(mapView, FrameLayout.LayoutParams(-1, -1))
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
        updateTrafficChipLabel()
        startGpsUpdates()
        registerNetworkLocationMonitor()
        restartAutoLocationEngine()
        refreshRoadSpeedLimitIfNeeded(currentLat, currentLon, force = true)
        return mapRoot
    }

    /**
     * Fetches the real speed limit of the road we are driving on using OSM Overpass `maxspeed`
     * with automatic Indian MoRTH highway-class fallback (Expressway 100, NH 80, Primary 60, City 50, Residential 40).
     */
    private fun refreshRoadSpeedLimitIfNeeded(lat: Double, lon: Double, force: Boolean = false) {
        if (!isAdded) return
        val mode = AppConfig.getSpeedLimitKmh(requireContext())
        if (mode >= 0) {
            // Manual fixed limit or OFF — no network query needed!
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

        // Trigger red flash + soft 1-time voice alert when exceeding road limit by >3 km/h grace buffer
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
            speedCard.background = AppConfig.surfaceBg(ctx, p, 20)
            speedText.setTextColor(p.textPrimary)
            unitText.setTextColor(p.textSecondary)
        }
    }

    private fun updateTrafficChipLabel() {
        if (!isAdded || !::btnTrafficToggle.isInitialized) return
        val on = AppConfig.isTrafficLayerEnabled(requireContext())
        btnTrafficToggle.text = if (on) "Traffic ON" else "Traffic OFF"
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
            val results = fetchClosestPlaceSuggestions(query)
            if (!isAdded) return@launch
            if (results.isEmpty()) searchSuggestionsBox.isVisible = false else renderPlaceSuggestions(results)
        }
    }

    private suspend fun fetchClosestPlaceSuggestions(query: String): List<PlaceSuggestion> = withContext(Dispatchers.IO) {
        val out = mutableListOf<PlaceSuggestion>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://photon.komoot.io/api/?q=$encoded&lat=$currentLat&lon=$currentLon&limit=6"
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
        out.sortedBy { it.distKm }.take(5)
    }

    private fun renderPlaceSuggestions(items: List<PlaceSuggestion>) {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        searchSuggestionsBox.removeAllViews()
        searchSuggestionsBox.background = AppConfig.surfaceBg(ctx, p, 16)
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
        btnTrafficToggle.isVisible = provider in listOf(MapProvider.GOOGLE_TRAFFIC, MapProvider.GOOGLE_SATELLITE)

        if (!isWebMap) {
            webMapView?.isVisible = false
            mapView.isVisible = true
            val ts = when (provider) {
                MapProvider.GOOGLE_TRAFFIC -> if (trafficOn) googleRoadTrafficTiles else googleRoadCleanTiles
                MapProvider.GOOGLE_SATELLITE -> if (trafficOn) googleSatTrafficTiles else googleSatCleanTiles
                MapProvider.OPEN_TOPO -> TileSourceFactory.OpenTopo
                else -> TileSourceFactory.MAPNIK
            }
            mapView.setTileSource(ts)
            mapView.controller.setCenter(GeoPoint(currentLat, currentLon))
            applyMapTileTheme()
            mapView.invalidate()
        } else {
            mapView.isVisible = false
            if (webMapView == null) {
                webMapView = WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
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
    }

    private fun loadOpenFreeMap3DHtml(wv: WebView) {
        val dark = AppConfig.isNightNow(requireContext())
        val styleUrl = if (dark) "https://tiles.openfreemap.org/styles/positron" else "https://tiles.openfreemap.org/styles/liberty"
        val filterCss = if (dark) "filter: invert(92%) hue-rotate(180deg) brightness(95%) contrast(92%);" else ""
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no" />
              <link href="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css" rel="stylesheet" />
              <script src="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js"></script>
              <style>
                html,body,#map{margin:0;padding:0;width:100%;height:100%;background:#0f172a;overflow:hidden;}
                #map canvas{$filterCss}
                .car-dot{width:18px;height:18px;border-radius:50%;background:#2563eb;border:3px solid #fff;box-shadow:0 0 14px rgba(37,99,235,0.95);}
              </style>
            </head>
            <body>
              <div id="map"></div>
              <script>
                const map = new maplibregl.Map({
                  container: 'map', style: '$styleUrl',
                  center: [$currentLon, $currentLat], zoom: 16.5, pitch: 55, bearing: 0, antialias: true
                });
                const dotEl = document.createElement('div');
                dotEl.className = 'car-dot';
                const carMarker = new maplibregl.Marker({ element: dotEl }).setLngLat([$currentLon, $currentLat]).addTo(map);
                let destMarker = null;
                window.updateCarLocation = function(lat, lon) {
                  carMarker.setLngLat([lon, lat]);
                  map.easeTo({ center: [lon, lat], duration: 700 });
                };
                window.flyToDest = function(lat, lon) {
                  if (destMarker) destMarker.remove();
                  destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat([lon, lat]).addTo(map);
                  map.flyTo({ center: [lon, lat], zoom: 16.5, pitch: 55, duration: 900 });
                };
              </script>
            </body>
            </html>
        """.trimIndent()
        wv.loadDataWithBaseURL("https://tiles.openfreemap.org/", html, "text/html", "UTF-8", null)
    }

    private fun searchAndPreview(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return

        val coordMatch = Regex("^(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)$").find(query)
        if (coordMatch != null) {
            previewRouteToPoint(GeoPoint(coordMatch.groupValues[1].toDouble(), coordMatch.groupValues[2].toDouble()), "Saved Location", query)
            return
        }

        previewCard.isVisible = true
        previewTitle.text = "Searching: $query..."
        previewMeta.text = "Finding closest match..."
        btnStartNav.isEnabled = false

        lifecycleScope.launch {
            val photon = fetchClosestPlaceSuggestions(query)
            if (photon.isNotEmpty()) {
                val best = photon.first()
                AppConfig.addRecentPlace(requireContext(), RecentPlace(best.name, best.subtitle, best.lat, best.lon))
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
                previewRouteToPoint(dest.first, dest.second, dest.third)
            } else {
                previewTitle.text = "Place not found"
                previewMeta.text = "Try a nearby landmark or city"
            }
        }
    }

    private fun removeAllRoutePolylines() {
        routeLine?.let { mapView.overlays.remove(it) }
        routeLine = null
        alternateRouteLines.forEach { mapView.overlays.remove(it) }
        alternateRouteLines.clear()
    }

    private fun renderPreviewRoutesOnMap(showAlternates: Boolean) {
        removeAllRoutePolylines()
        val routes = previewRoutes
        if (routes.isEmpty()) return
        val activeIdx = selectedRouteIndex.coerceIn(0, routes.lastIndex)

        // Draw inactive alternate routes FIRST underneath in muted slate-blue (tappable to switch!)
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

        // Draw active selected route ON TOP in vibrant Google Blue
        val active = routes[activeIdx]
        routeLine = Polyline(mapView).apply {
            setPoints(active.points)
            outlinePaint.color = Color.parseColor("#1A73E8")
            outlinePaint.strokeWidth = 13f
        }
        mapView.overlays.add(routeLine)

        // Keep vehicle avatar & destination marker cleanly above route polylines
        myLocationOverlay?.let {
            mapView.overlays.remove(it)
            mapView.overlays.add(it)
        }
        destMarker?.let {
            mapView.overlays.remove(it)
            mapView.overlays.add(it)
        }
        mapView.invalidate()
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
    }

    private fun previewRouteToPoint(destPt: GeoPoint, destName: String, destSubtitle: String, autoResumeNav: Boolean = false) {
        if (!autoResumeNav) {
            previewCard.isVisible = true
            routeOptionsScroll.isVisible = false
            previewTitle.text = destName
            previewMeta.text = "Finding fastest & alternate routes..."
            btnStartNav.isEnabled = false
        }

        lifecycleScope.launch {
            val origin = GeoPoint(currentLat, currentLon)
            val routes = fetchOsrmRoutesWithSteps(origin, destPt, destName, destSubtitle)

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

            if (routes.isNotEmpty()) {
                previewRoutes = routes
                selectedRouteIndex = 0
                pendingRoute = routes[0]

                if (autoResumeNav && isNavigating) {
                    renderPreviewRoutesOnMap(showAlternates = false)
                    activeStepIdx = 0
                    lastSpokenKey = ""
                    updateTurnByTurnProgress(GeoPoint(currentLat, currentLon))
                } else {
                    btnStartNav.isEnabled = true
                    previewCard.isVisible = true
                    selectPreviewRoute(0)
                    try {
                        val allPts = routes.flatMap { it.points } + origin
                        val bb = BoundingBox.fromGeoPointsSafe(allPts)
                        mapView.zoomToBoundingBox(bb.increaseByScale(1.25f), true)
                    } catch (_: Exception) {
                        mapView.controller.animateTo(destPt)
                    }
                }
            } else {
                val directKm = haversineKm(origin.latitude, origin.longitude, destPt.latitude, destPt.longitude)
                val fallback = ActiveRouteData(
                    destName = destName, destSubtitle = destSubtitle, destPoint = destPt,
                    points = listOf(origin, destPt), totalDistKm = directKm,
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
        }
    }

    private suspend fun fetchOsrmRoutesWithSteps(
        origin: GeoPoint, destPt: GeoPoint, destName: String, destSubtitle: String
    ): List<ActiveRouteData> = withContext(Dispatchers.IO) {
        try {
            val osrmUrl =
                "https://router.project-osrm.org/route/v1/driving/${origin.longitude},${origin.latitude};${destPt.longitude},${destPt.latitude}?overview=full&geometries=geojson&steps=true&alternatives=3"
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
                        val leg0 = legs.getJSONObject(0)
                        summaryRoad = leg0.optString("summary", "").trim()
                        val rawSteps = leg0.optJSONArray("steps")
                        if (rawSteps != null) {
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

    /**
     * Start Navigation: Zooms tightly to 18.0 on our Blue Arrow Gizmo and offsets it to the lower-third
     * so 2x more road ahead is visible (Google Maps / Waze driving view!).
     */
    private fun startActiveNavigation() {
        val route = pendingRoute ?: return
        isNavigating = true
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        activeStepIdx = 0
        lastSpokenKey = ""
        previewCard.isVisible = false
        navBannerCard.isVisible = true
        // Hide unselected alternate routes once guidance begins
        renderPreviewRoutesOnMap(showAlternates = false)
        myLocationOverlay?.enableFollowLocation()

        // Lower-third offset for 2x forward visibility ahead of the 3D car avatar
        val offsetY = (mapView.height / 6).coerceAtLeast(0)
        mapView.setMapCenterOffset(0, offsetY)
        mapView.controller.setZoom(18.0)
        mapView.controller.animateTo(GeoPoint(currentLat, currentLon))

        updateTurnByTurnProgress(GeoPoint(currentLat, currentLon))
        speakNav("Starting navigation to ${route.destName}. ${route.totalDurMin} minutes.")
    }

    /**
     * In-Navigation Route Overview Toggle:
     * 1st tap zooms out North-Up showing the ENTIRE route + live car position.
     * 2nd tap resumes Heading-Up driving view with lower-third offset & speed auto-zoom.
     */
    private fun toggleRouteOverview() {
        val route = pendingRoute ?: return
        if (!isNavigating) return
        if (!isOverviewMode) {
            isOverviewMode = true
            btnRouteOverview.text = "Resume"
            myLocationOverlay?.disableFollowLocation()
            mapView.setMapCenterOffset(0, 0)
            mapView.mapOrientation = 0f
            try {
                val pts = route.points + GeoPoint(currentLat, currentLon)
                val bb = BoundingBox.fromGeoPointsSafe(pts)
                mapView.zoomToBoundingBox(bb.increaseByScale(1.24f), true)
            } catch (_: Exception) {
                mapView.controller.setZoom(13.0)
                mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
            }
            mapView.invalidate()
        } else {
            isOverviewMode = false
            btnRouteOverview.text = "Overview"
            myLocationOverlay?.enableFollowLocation()
            val offsetY = (mapView.height / 6).coerceAtLeast(0)
            mapView.setMapCenterOffset(0, offsetY)
            mapView.controller.setZoom(18.0)
            mapView.controller.animateTo(GeoPoint(currentLat, currentLon))
            if (currentSpeedKmh >= 6) mapView.mapOrientation = -currentBearing
            mapView.invalidate()
        }
    }

    private fun stopNavigation() {
        isNavigating = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        navBannerCard.isVisible = false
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
        isNavigating = false
        isOverviewMode = false
        btnRouteOverview.text = "Overview"
        mapView.setMapCenterOffset(0, 0)
        mapView.mapOrientation = 0f
        removeAllRoutePolylines()
        destMarker?.let { mapView.overlays.remove(it) }
        destMarker = null
        mapView.invalidate()
    }

    private fun updateTurnByTurnProgress(curPt: GeoPoint) {
        val route = pendingRoute ?: return
        val distToDestM = haversineKm(curPt.latitude, curPt.longitude, route.destPoint.latitude, route.destPoint.longitude) * 1000.0
        if (distToDestM < 45.0) {
            navBannerText.text = "🏁 Arrived at ${route.destName}"
            navSubText.text = "Destination reached"
            speakNav("You have arrived at ${route.destName}")
            isNavigating = false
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

    private fun applyCapturedLocation(
        lat: Double, lon: Double, speedKmh: Int?, bearingDeg: Float?, source: String, priority: Int
    ) {
        if (!isAdded) return
        val now = System.currentTimeMillis()
        if (priority == 1 && (now - lastHotspotGpsMs < 20_000L || now - lastHardwareGpsMs < 20_000L)) return
        if (priority == 2 && (now - lastHotspotGpsMs < 8_000L)) return

        if (priority == 3) lastHotspotGpsMs = now
        if (priority == 2) lastHardwareGpsMs = now

        val prevLat = currentLat
        val prevLon = currentLon
        currentLat = lat
        currentLon = lon
        currentLocSource = source
        if (speedKmh != null) currentSpeedKmh = speedKmh
        AppConfig.saveLastLocation(requireContext(), lat, lon, source)

        val effectiveBearing = when {
            bearingDeg != null && bearingDeg > 0f -> bearingDeg
            haversineKm(prevLat, prevLon, lat, lon) > 0.008 -> computeBearing(prevLat, prevLon, lat, lon)
            else -> currentBearing
        }
        currentBearing = effectiveBearing

        val loc = Location(source).apply {
            latitude = lat
            longitude = lon
            time = now
            bearing = effectiveBearing
            accuracy = when (priority) { 3 -> 5f; 2 -> 12f; else -> 300f }
            if (speedKmh != null) speed = speedKmh / 3.6f
        }
        unifiedLocationProvider.pushLocation(loc)

        if (speedKmh != null) {
            speedText.text = speedKmh.toString()
            updateSpeedometerAndSign(speedKmh)
        }
        gpsBadge.text = source

        // Live Road Speed Limit update (throttled every 250m / 18s)
        refreshRoadSpeedLimitIfNeeded(lat, lon)

        val pt = GeoPoint(lat, lon)
        if (mapView.isVisible) {
            if (isNavigating) {
                if (!isOverviewMode) {
                    mapView.controller.animateTo(pt)
                    if (currentSpeedKmh >= 6) {
                        mapView.mapOrientation = -effectiveBearing
                    }
                    // Ideal 4-tier Dynamic Speed Auto-Zoom (18.2 city -> 15.4 expressway)
                    val targetZoom = when {
                        currentSpeedKmh >= 85 -> 15.4
                        currentSpeedKmh >= 55 -> 16.2
                        currentSpeedKmh >= 25 -> 17.2
                        else -> 18.2
                    }
                    if (abs(mapView.zoomLevelDouble - targetZoom) > 0.5) {
                        mapView.controller.setZoom(targetZoom)
                    }
                }
                updateTurnByTurnProgress(pt)
            } else if (!hasCenteredOnLiveFix || priority >= 2) {
                hasCenteredOnLiveFix = true
                mapView.controller.animateTo(pt)
            }
        } else if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
            webMapView?.evaluateJavascript("window.updateCarLocation && window.updateCarLocation($lat, $lon);", null)
        }
    }

    private fun recenterOnActiveLocation(showSourceToast: Boolean) {
        val pt = GeoPoint(currentLat, currentLon)
        if (mapView.isVisible) {
            if (isNavigating && isOverviewMode) {
                isOverviewMode = false
                btnRouteOverview.text = "Overview"
                val offsetY = (mapView.height / 6).coerceAtLeast(0)
                mapView.setMapCenterOffset(0, offsetY)
            }
            mapView.controller.animateTo(pt)
            mapView.controller.setZoom(if (isNavigating) 18.0 else 16.0)
            myLocationOverlay?.enableFollowLocation()
        } else if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
            webMapView?.evaluateJavascript("window.updateCarLocation && window.updateCarLocation($currentLat, $currentLon);", null)
        }
        if (showSourceToast && isAdded) {
            Toast.makeText(requireContext(), "Location ($currentLocSource)", Toast.LENGTH_SHORT).show()
        }
        if (currentLocSource == "Default") fetchWifiOrHotspotGeoIp()
    }

    private fun registerNetworkLocationMonitor() {
        try {
            val cm = requireContext().applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (isAdded) {
                        requireActivity().runOnUiThread {
                            hasCenteredOnLiveFix = false
                            restartAutoLocationEngine()
                        }
                    }
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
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
        wifiGeoIpJob?.cancel()
        if (!isAdded || !AppConfig.isHotspotGpsEnabled(requireContext())) return

        fetchWifiOrHotspotGeoIp()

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
                                            applyCapturedLocation(pt.latitude, pt.longitude, kmh, brg, "Hotspot GPS", priority = 3)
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
                                            applyCapturedLocation(pt.latitude, pt.longitude, kmh, brg, "Hotspot GPS", priority = 3)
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

    private fun fetchWifiOrHotspotGeoIp() {
        wifiGeoIpJob?.cancel()
        wifiGeoIpJob = lifecycleScope.launch(Dispatchers.IO) {
            val result = TurboNetwork.raceFirstNonNull(
                { queryGeoIp("https://ipwho.is/", "latitude", "longitude", "city") },
                { queryGeoIp("https://get.geojs.io/v1/ip/geo.json", "latitude", "longitude", "city") },
                { queryGeoIp("http://ip-api.com/json/", "lat", "lon", "city") }
            )
            if (result != null) {
                val (lat, lon, city) = result
                val label = if (city.isNotBlank()) "Wi-Fi ($city)" else "Wi-Fi Net"
                withContext(Dispatchers.Main) {
                    applyCapturedLocation(lat, lon, null, null, label, priority = 1)
                }
            }
        }
    }

    private suspend fun queryGeoIp(url: String, latKey: String, lonKey: String, cityKey: String): Triple<Double, Double, String>? {
        return try {
            val req = Request.Builder().url(url).header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA).build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val lat = json.optString(latKey).toDoubleOrNull() ?: json.optDouble(latKey, Double.NaN)
                val lon = json.optString(lonKey).toDoubleOrNull() ?: json.optDouble(lonKey, Double.NaN)
                if (lat.isNaN() || lon.isNaN() || (lat == 0.0 && lon == 0.0)) return null
                Triple(lat, lon, json.optString(cityKey, ""))
            }
        } catch (_: Exception) {
            null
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
        return Triple(GeoPoint(lat, lon), (knots * 1.852).roundToInt().coerceAtLeast(0), course)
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
        mapView.invalidate()

        val padH = AppConfig.dp(ctx, 10)
        val padV = AppConfig.dp(ctx, 5)

        searchBar.background = AppConfig.surfaceBg(ctx, p, 22)
        searchBar.setPadding(padH, padV, padH, padV)

        speedCard.setPadding(AppConfig.dp(ctx, 12), padV, AppConfig.dp(ctx, 12), padV)

        // Classic Circular Red-Ring Road Speed Limit Sign
        speedLimitSign.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(AppConfig.dp(ctx, 4, false), 0xFFDC2626.toInt())
        }
        speedLimitSign.textSize = AppConfig.sp(ctx, 13.5f)
        speedLimitSign.typeface = tfBold
        updateSpeedometerAndSign(currentSpeedKmh)

        navBannerCard.background = AppConfig.roundedBg(ctx, 0xF015803D.toInt(), 18)
        navBannerCard.setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 10, false))
        navBannerText.setTextColor(Color.WHITE)
        navBannerText.textSize = AppConfig.sp(ctx, 14.5f)
        navBannerText.typeface = tfBold
        navSubText.setTextColor(0xFFDCFCE7.toInt())
        navSubText.textSize = AppConfig.sp(ctx, 11.5f)
        btnRouteOverview.background = AppConfig.roundedBg(ctx, 0xFF1E3A8A.toInt(), 12)
        btnRouteOverview.setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false))
        btnRouteOverview.textSize = AppConfig.sp(ctx, 12.5f)
        btnRouteOverview.typeface = tfBold
        btnStopNav.background = AppConfig.roundedBg(ctx, 0xFFDC2626.toInt(), 12)
        btnStopNav.setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false))

        previewCard.background = AppConfig.surfaceBg(ctx, p, 20)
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

        val chipSz = AppConfig.dp(ctx, 38)
        for (i in 0 until quickRow.childCount) {
            (quickRow.getChildAt(i) as? ImageButton)?.apply {
                background = AppConfig.surfaceBg(ctx, p, 19)
                setColorFilter(p.textPrimary)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = chipSz
                    height = chipSz
                }
            }
        }
        btnTrafficToggle.background = AppConfig.surfaceBg(ctx, p, 18)
        btnTrafficToggle.setTextColor(p.textPrimary)
        btnTrafficToggle.textSize = AppConfig.sp(ctx, 11.5f)
        btnTrafficToggle.typeface = tfBold
        btnTrafficToggle.setPadding(AppConfig.dp(ctx, 10, false), 0, AppConfig.dp(ctx, 10, false), 0)

        gpsBadge.background = AppConfig.surfaceBg(ctx, p, 14)
        gpsBadge.setTextColor(p.primary)
        gpsBadge.textSize = AppConfig.sp(ctx, 11f)
        gpsBadge.typeface = tfBold
        gpsBadge.setPadding(AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 5, false))

        val sBtnSz = AppConfig.dp(ctx, 36)
        for (i in 1 until searchBar.childCount) {
            (searchBar.getChildAt(i) as? ImageButton)?.apply {
                background = AppConfig.roundedBg(ctx, p.primary, 18)
                setColorFilter(p.onPrimary)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = sBtnSz
                    height = sBtnSz
                }
            }
        }
    }

    fun refreshMap() {
        if (::mapView.isInitialized && mapView.isVisible) {
            mapView.onResume()
            mapView.invalidate()
        }
    }

    private fun cacheCurrentAreaOffline() {
        val ctx = requireContext()
        val cm = CacheManager(mapView)
        Toast.makeText(ctx, "Caching visible map area for offline use...", Toast.LENGTH_SHORT).show()
        cm.downloadAreaAsync(ctx, mapView.boundingBox, 12, 16)
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        try {
            val lm = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            val bestLast = providers.mapNotNull { p ->
                try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
            }.maxByOrNull { it.time }
            if (bestLast != null) {
                val src = if (bestLast.provider == LocationManager.GPS_PROVIDER) "Device GPS" else "Network"
                applyCapturedLocation(bestLast.latitude, bestLast.longitude, null, bestLast.bearing, src, priority = 2)
            }
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 5f, this)
            }
        } catch (_: Exception) {
        }
    }

    override fun onLocationChanged(location: Location) {
        val kmh = (location.speed * 3.6f).roundToInt().coerceAtLeast(0)
        val src = if (location.provider == LocationManager.GPS_PROVIDER) "Device GPS" else "Network"
        applyCapturedLocation(
            location.latitude,
            location.longitude,
            kmh,
            if (location.hasBearing()) location.bearing else null,
            src,
            priority = 2
        )
    }

    @Deprecated("Required for Android 9 (API 28) LocationListener compatibility")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {}

    override fun onProviderDisabled(provider: String) {}

    override fun onResume() {
        super.onResume()
        if (mapView.isVisible) mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        hotspotTcpJob?.cancel()
        hotspotUdpJob?.cancel()
        wifiGeoIpJob?.cancel()
        placeSuggestJob?.cancel()
        roadLimitJob?.cancel()
        networkCallback?.let { cb ->
            try { connectivityManager?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
        locationManager?.removeUpdates(this)
        tts?.stop()
        tts?.shutdown()
        releaseTtsAudioFocus()
        webMapView?.destroy()
    }
}
