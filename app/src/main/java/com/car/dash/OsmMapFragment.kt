package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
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
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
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
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.roundToInt

/**
 * Unified Location Provider feeding osmdroid's blue dot from ALL automatic sources:
 * Phone Hotspot NMEA GPS > Hardware/microG GPS > Wi-Fi/Hotspot Network GeoIP.
 */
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
    private lateinit var searchInput: EditText
    private lateinit var etaBanner: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var quickRow: LinearLayout

    private var locationManager: LocationManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val unifiedLocationProvider = UnifiedMapLocationProvider()
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var routeLine: Polyline? = null
    private var destMarker: Marker? = null
    private var activeProvider: MapProvider? = null

    private var hotspotTcpJob: Job? = null
    private var hotspotUdpJob: Job? = null
    private var wifiGeoIpJob: Job? = null

    @Volatile private var currentLat: Double = 28.6096
    @Volatile private var currentLon: Double = 77.4290
    @Volatile private var currentLocSource: String = "Default"
    @Volatile private var lastHotspotGpsMs: Long = 0L
    @Volatile private var lastHardwareGpsMs: Long = 0L
    private var hasCenteredOnLiveFix = false
    private var promptedGoogleMapsLogin = false

    private val googleLiteTileSource = object : OnlineTileSourceBase(
        "GoogleMapsLite",
        1,
        19,
        256,
        ".png",
        arrayOf(
            "https://mt0.google.com/vt/lyrs=m,traffic&hl=en&",
            "https://mt1.google.com/vt/lyrs=m,traffic&hl=en&",
            "https://mt2.google.com/vt/lyrs=m,traffic&hl=en&",
            "https://mt3.google.com/vt/lyrs=m,traffic&hl=en&"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val z = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "${baseUrl}x=$x&y=$y&z=$z"
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        val savedLoc = AppConfig.getLastLocation(ctx)
        currentLat = savedLoc.first
        currentLon = savedLoc.second
        currentLocSource = savedLoc.third

        val osmBase = File(ctx.cacheDir, "osmdroid").apply { mkdirs() }
        val osmTiles = File(osmBase, "tiles").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = TurboNetwork.CHROME_DESKTOP_UA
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

        myLocationOverlay = MyLocationNewOverlay(unifiedLocationProvider, mapView).apply {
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
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard(v)
                    searchAndRoute(text.toString())
                    true
                } else false
            }
        }
        val btnMic = makeIconBtn(ctx, R.drawable.ic_mic, "Voice Search") {
            (activity as? MainActivity)?.startVoiceInput { spoken ->
                searchInput.setText(spoken)
                searchAndRoute(spoken)
            }
        }
        val btnGo = makeIconBtn(ctx, R.drawable.ic_search, "Search") {
            hideKeyboard(searchInput)
            searchAndRoute(searchInput.text.toString())
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchBar.addView(btnMic, LinearLayout.LayoutParams(AppConfig.dp(ctx, 36), AppConfig.dp(ctx, 36)).apply {
            marginStart = AppConfig.dp(ctx, 6)
        })
        searchBar.addView(btnGo, LinearLayout.LayoutParams(AppConfig.dp(ctx, 36), AppConfig.dp(ctx, 36)).apply {
            marginStart = AppConfig.dp(ctx, 6)
        })

        speedCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        speedText = TextView(ctx).apply { text = "0" }
        unitText = TextView(ctx).apply { text = "km/h" }
        speedCard.addView(speedText)
        speedCard.addView(unitText)

        etaBanner = TextView(ctx).apply { visibility = View.GONE }

        quickRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnHome = makeIconBtn(ctx, R.drawable.ic_home, "Home") {
            searchAndRoute(AppConfig.getSavedPlace(ctx, "home", "Gaur City 2, Greater Noida"))
        }
        val btnWork = makeIconBtn(ctx, R.drawable.ic_work, "Work") {
            searchAndRoute(AppConfig.getSavedPlace(ctx, "work", "Noida Sector 62"))
        }
        val btnCng = makeIconBtn(ctx, R.drawable.ic_fuel, "CNG") {
            searchAndRoute("CNG Station near me")
        }
        val btnCache = makeIconBtn(ctx, R.drawable.ic_download, "Offline Cache") {
            cacheCurrentAreaOffline()
        }
        val btnRecenter = makeIconBtn(ctx, R.drawable.ic_gps, "Recenter") {
            recenterOnActiveLocation(showSourceToast = true)
        }
        val chipSz = AppConfig.dp(ctx, 40)
        listOf(btnHome, btnWork, btnCng, btnCache, btnRecenter).forEachIndexed { idx, b ->
            quickRow.addView(b, LinearLayout.LayoutParams(chipSz, chipSz).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 8)
            })
        }

        val topOverlay = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        topRow.addView(searchBar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = AppConfig.dp(ctx, 8)
        })
        topRow.addView(speedCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        topOverlay.addView(topRow)
        topOverlay.addView(etaBanner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = AppConfig.dp(ctx, 6)
        })

        mapRoot.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        mapRoot.addView(
            topOverlay,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )
        mapRoot.addView(
            quickRow,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )

        applyMapProvider(AppConfig.getMapProvider(ctx))
        applyAppearance()
        startGpsUpdates()
        registerNetworkLocationMonitor()
        restartAutoLocationEngine()
        return mapRoot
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
            setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 8, false))
            setOnClickListener { onClick() }
        }
    }

    fun onGoogleLoginUpdated() {
        if (activeProvider == MapProvider.GOOGLE_MAPS && webMapView != null) {
            webMapView?.loadUrl("https://www.google.com/maps/@$currentLat,$currentLon,15z")
        }
    }

    /**
     * On-demand Map Engine switcher:
     * - OSM Free: native osmdroid MAPNIK
     * - OpenTopo: native osmdroid OpenTopo
     * - Google Maps Lite: ultra-fast native osmdroid Google Maps + Live Traffic tiles (zero blank page!)
     * - Google Maps (MicroG/Web): clean Desktop Chrome WebView with intent:// blocker + auto microG single login!
     * - OpenFreeMap 3D: MapLibre GL JS 3D tilted car-nav renderer (zero raw JSON!)
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun applyMapProvider(provider: MapProvider) {
        if (!::mapView.isInitialized || activeProvider == provider) return
        val ctx = requireContext()
        val unloadPrev = AppConfig.isAutoUnloadPreviousMap(ctx)
        activeProvider = provider

        if (unloadPrev) {
            mapView.tileProvider.clearTileCache()
            webMapView?.let { wv ->
                wv.loadUrl("about:blank")
                wv.clearCache(true)
                mapRoot.removeView(wv)
                wv.destroy()
            }
            webMapView = null
        }

        // Google Maps Lite now uses native Google Maps + Live Traffic tiles inside osmdroid -> zero blank page & 10x faster!
        val isWebMap = provider in listOf(MapProvider.GOOGLE_MAPS, MapProvider.OPEN_FREE_MAP)
        if (!isWebMap) {
            webMapView?.isVisible = false
            mapView.isVisible = true
            val ts = when (provider) {
                MapProvider.OPEN_TOPO -> TileSourceFactory.OpenTopo
                MapProvider.GOOGLE_MAPS_LITE -> googleLiteTileSource
                else -> TileSourceFactory.MAPNIK
            }
            mapView.setTileSource(ts)
            mapView.controller.setCenter(GeoPoint(currentLat, currentLon))
            mapView.invalidate()
        } else {
            mapView.isVisible = false
            if (webMapView == null) {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                webMapView = WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.setGeolocationEnabled(true)
                    // Desktop Chrome UA stops Google Maps from forcing Android `intent://` redirects!
                    settings.userAgentString = TurboNetwork.CHROME_DESKTOP_UA
                    cm.setAcceptThirdPartyCookies(this, true)

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val raw = request.url.toString()
                            if (raw.startsWith("intent://", ignoreCase = true)) {
                                val fallback = extractHttpsFromIntentUrl(raw)
                                if (!fallback.isNullOrBlank()) {
                                    view.loadUrl(fallback)
                                }
                                return true
                            }
                            if (raw.startsWith("geo:", true) ||
                                raw.startsWith("market:", true) ||
                                raw.startsWith("google.navigation:", true)
                            ) {
                                return true
                            }
                            return false
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            super.onPageFinished(view, url)
                            if (activeProvider == MapProvider.GOOGLE_MAPS) {
                                injectGeoShimIntoWebMap(view)
                            } else if (activeProvider == MapProvider.OPEN_FREE_MAP) {
                                view.evaluateJavascript("window.updateCarLocation && window.updateCarLocation($currentLat, $currentLon);", null)
                            }
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onGeolocationPermissionsShowPrompt(
                            origin: String,
                            callback: GeolocationPermissions.Callback
                        ) {
                            callback.invoke(origin, true, false)
                        }
                    }
                }
                mapRoot.addView(webMapView, 1, FrameLayout.LayoutParams(-1, -1))
            }
            webMapView?.isVisible = true

            if (provider == MapProvider.GOOGLE_MAPS) {
                webMapView?.loadUrl("https://www.google.com/maps/@$currentLat,$currentLon,15z")
                // Ask ONCE for unified microG login when switching to Google Maps if not signed in yet
                if (!AppConfig.isGoogleLoggedIn(ctx) && !promptedGoogleMapsLogin) {
                    promptedGoogleMapsLogin = true
                    (activity as? MainActivity)?.requestUnifiedMicroGLogin("Google Maps (microG)") { ok ->
                        if (ok) onGoogleLoginUpdated()
                    }
                }
            } else if (provider == MapProvider.OPEN_FREE_MAP) {
                loadOpenFreeMap3DHtml(webMapView!!)
            }
        }
    }

    private fun extractHttpsFromIntentUrl(intentUrl: String): String? {
        try {
            val fbMatch = Regex("S\\.browser_fallback_url=([^;]+)").find(intentUrl)
            if (fbMatch != null) {
                val decoded = URLDecoder.decode(fbMatch.groupValues[1], "UTF-8")
                if (decoded.startsWith("http")) return decoded
            }
            val stripped = intentUrl.removePrefix("intent://").substringBefore("#Intent")
            if (stripped.isNotBlank()) return "https://$stripped"
        } catch (_: Exception) {
        }
        return null
    }

    private fun injectGeoShimIntoWebMap(wv: WebView) {
        val js = """
            (function(){
              var lat=$currentLat, lon=$currentLon;
              window.__carDashLat=lat; window.__carDashLon=lon;
              if (navigator.geolocation && !navigator.geolocation.__carDashHooked) {
                navigator.geolocation.__carDashHooked = true;
                var mkPos = function(){ return { coords: { latitude: window.__carDashLat, longitude: window.__carDashLon, accuracy: 15, altitude: null, heading: null, speed: 0 }, timestamp: Date.now() }; };
                navigator.geolocation.getCurrentPosition = function(ok){ if(ok) ok(mkPos()); };
                navigator.geolocation.watchPosition = function(ok){ if(ok) ok(mkPos()); return setInterval(function(){ if(ok) ok(mkPos()); }, 4000); };
              }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun loadOpenFreeMap3DHtml(wv: WebView) {
        val dark = AppConfig.isNightNow(requireContext())
        val styleUrl = if (dark) {
            "https://tiles.openfreemap.org/styles/positron"
        } else {
            "https://tiles.openfreemap.org/styles/liberty"
        }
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
                .car-dot{width:18px;height:18px;border-radius:50%;background:#2563eb;border:3px solid #ffffff;box-shadow:0 0 14px rgba(37,99,235,0.95);}
              </style>
            </head>
            <body>
              <div id="map"></div>
              <script>
                const map = new maplibregl.Map({
                  container: 'map',
                  style: '$styleUrl',
                  center: [$currentLon, $currentLat],
                  zoom: 15.8,
                  pitch: 52,
                  bearing: 0,
                  antialias: true
                });
                const dotEl = document.createElement('div');
                dotEl.className = 'car-dot';
                const carMarker = new maplibregl.Marker({ element: dotEl }).setLngLat([$currentLon, $currentLat]).addTo(map);
                let destMarker = null;

                window.updateCarLocation = function(lat, lon) {
                  carMarker.setLngLat([lon, lat]);
                  map.easeTo({ center: [lon, lat], duration: 700 });
                };

                window.flyToDest = function(lat, lon, label) {
                  if (destMarker) destMarker.remove();
                  destMarker = new maplibregl.Marker({ color: '#ef4444' }).setLngLat([lon, lat]).addTo(map);
                  map.flyTo({ center: [lon, lat], zoom: 15.5, pitch: 52, duration: 900 });
                };
              </script>
            </body>
            </html>
        """.trimIndent()
        wv.loadDataWithBaseURL("https://tiles.openfreemap.org/", html, "text/html", "UTF-8", null)
    }

    /**
     * Pushes any newly captured coordinates (Hotspot GPS, Hardware GPS, or Wi-Fi/Hotspot GeoIP)
     * across ALL map engines, the speedometer, and persistent cache.
     */
    private fun applyCapturedLocation(
        lat: Double,
        lon: Double,
        speedKmh: Int?,
        source: String,
        priority: Int // 3 = Phone Hotspot GPS, 2 = Hardware/microG GPS, 1 = Wi-Fi / GeoIP
    ) {
        if (!isAdded) return
        val now = System.currentTimeMillis()
        // Don't let coarse Wi-Fi/GeoIP override a fresh live GPS fix (<20s old)
        if (priority == 1 && (now - lastHotspotGpsMs < 20_000L || now - lastHardwareGpsMs < 20_000L)) return
        // Prefer live Phone Hotspot GPS over inaccurate headunit hardware GPS
        if (priority == 2 && (now - lastHotspotGpsMs < 8_000L)) return

        if (priority == 3) lastHotspotGpsMs = now
        if (priority == 2) lastHardwareGpsMs = now

        currentLat = lat
        currentLon = lon
        currentLocSource = source
        AppConfig.saveLastLocation(requireContext(), lat, lon, source)

        val loc = Location(source).apply {
            latitude = lat
            longitude = lon
            time = now
            accuracy = when (priority) {
                3 -> 5f
                2 -> 12f
                else -> 300f
            }
            if (speedKmh != null) speed = speedKmh / 3.6f
        }

        unifiedLocationProvider.pushLocation(loc)
        if (speedKmh != null) speedText.text = speedKmh.toString()

        val pt = GeoPoint(lat, lon)
        if (mapView.isVisible) {
            if (!hasCenteredOnLiveFix || priority >= 2) {
                hasCenteredOnLiveFix = true
                mapView.controller.animateTo(pt)
            }
        } else if (webMapView?.isVisible == true) {
            if (activeProvider == MapProvider.OPEN_FREE_MAP) {
                webMapView?.evaluateJavascript("window.updateCarLocation && window.updateCarLocation($lat, $lon);", null)
            } else if (activeProvider == MapProvider.GOOGLE_MAPS) {
                webMapView?.evaluateJavascript("window.__carDashLat=$lat; window.__carDashLon=$lon;", null)
                if (!hasCenteredOnLiveFix) {
                    hasCenteredOnLiveFix = true
                    webMapView?.loadUrl("https://www.google.com/maps/@$lat,$lon,15z")
                }
            }
        }
    }

    private fun recenterOnActiveLocation(showSourceToast: Boolean) {
        val pt = GeoPoint(currentLat, currentLon)
        if (mapView.isVisible) {
            mapView.controller.animateTo(pt)
            mapView.controller.setZoom(16.0)
            myLocationOverlay?.enableFollowLocation()
        } else if (webMapView?.isVisible == true) {
            if (activeProvider == MapProvider.OPEN_FREE_MAP) {
                webMapView?.evaluateJavascript("window.updateCarLocation && window.updateCarLocation($currentLat, $currentLon);", null)
            } else if (activeProvider == MapProvider.GOOGLE_MAPS) {
                webMapView?.loadUrl("https://www.google.com/maps/@$currentLat,$currentLon,16z")
            }
        }
        if (showSourceToast && isAdded) {
            Toast.makeText(requireContext(), "Location ($currentLocSource)", Toast.LENGTH_SHORT).show()
        }
        // Also kick a fresh Wi-Fi/Hotspot lookup if still on default
        if (currentLocSource == "Default") {
            fetchWifiOrHotspotGeoIp()
        }
    }

    /**
     * Automatically detects Wi-Fi / Phone Hotspot switches via ConnectivityManager
     * and immediately refreshes both Phone Hotspot GPS bridge + Wi-Fi GeoIP location!
     */
    private fun registerNetworkLocationMonitor() {
        try {
            val cm = requireContext().applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            connectivityManager = cm
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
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

    /**
     * Auto-detects connected Wi-Fi / Hotspot Gateway IP (iPhone = 172.20.10.1, Android = 192.168.43.1 / 192.168.x.1).
     */
    @Suppress("DEPRECATION")
    private fun detectHotspotGatewayIps(): List<String> {
        val hosts = LinkedHashSet<String>()
        try {
            val cm = requireContext().applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val lp = cm?.getLinkProperties(cm.activeNetwork)
            lp?.routes?.forEach { route ->
                val gwAddr = route.gateway?.hostAddress
                if (!gwAddr.isNullOrBlank() && !gwAddr.contains(":") && gwAddr != "0.0.0.0") {
                    hosts.add(gwAddr)
                }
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
        hosts.add("172.20.10.1")   // iPhone Personal Hotspot gateway
        hosts.add("192.168.43.1")  // Android Hotspot default gateway
        return hosts.toList()
    }

    fun restartAutoLocationEngine() {
        hotspotTcpJob?.cancel()
        hotspotUdpJob?.cancel()
        wifiGeoIpJob?.cancel()
        if (!isAdded || !AppConfig.isHotspotGpsEnabled(requireContext())) return

        // 1. Instant Wi-Fi / Hotspot Network GeoIP capture (works automatically on ANY Wi-Fi router or Phone Hotspot!)
        fetchWifiOrHotspotGeoIp()

        // 2. Automatic Phone Hotspot NMEA TCP scanner (iPhone GPS2IP, Android Share GPS, BlueNMEA, GPSd)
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
                                    parseAnyNmea(line)?.let { (pt, kmh) ->
                                        withContext(Dispatchers.Main) {
                                            applyCapturedLocation(pt.latitude, pt.longitude, kmh, "Phone Hotspot GPS", priority = 3)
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

        // 3. Automatic UDP NMEA listener (for zero-config iPhone GPS2IP / Share GPS UDP broadcast on port 11123)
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
                                val text = String(pkt.data, 0, pkt.length)
                                text.lines().forEach { line ->
                                    parseAnyNmea(line.trim())?.let { (pt, kmh) ->
                                        withContext(Dispatchers.Main) {
                                            applyCapturedLocation(pt.latitude, pt.longitude, kmh, "Phone Hotspot UDP GPS", priority = 3)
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

    /**
     * Captures location automatically from whichever Wi-Fi router or Mobile Hotspot is connected
     * using fast IPv4-first GeoIP endpoints (fallback chain so it never fails).
     */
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
                val label = if (city.isNotBlank()) "Wi-Fi/Hotspot ($city)" else "Wi-Fi/Hotspot Network"
                withContext(Dispatchers.Main) {
                    applyCapturedLocation(lat, lon, null, label, priority = 1)
                }
            }
        }
    }

    private suspend fun queryGeoIp(
        url: String,
        latKey: String,
        lonKey: String,
        cityKey: String
    ): Triple<Double, Double, String>? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val lat = json.optString(latKey).toDoubleOrNull() ?: json.optDouble(latKey, Double.NaN)
                val lon = json.optString(lonKey).toDoubleOrNull() ?: json.optDouble(lonKey, Double.NaN)
                if (lat.isNaN() || lon.isNaN() || (lat == 0.0 && lon == 0.0)) return null
                val city = json.optString(cityKey, "")
                Triple(lat, lon, city)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseAnyNmea(sentence: String): Pair<GeoPoint, Int?>? {
        return when {
            sentence.startsWith("\$GPRMC") || sentence.startsWith("\$GNRMC") -> parseNmeaRmc(sentence)
            sentence.startsWith("\$GPGGA") || sentence.startsWith("\$GNGGA") -> parseNmeaGga(sentence)
            else -> null
        }
    }

    private fun parseNmeaRmc(sentence: String): Pair<GeoPoint, Int?>? {
        val parts = sentence.split(",")
        if (parts.size < 8 || parts[2] != "A") return null
        val lat = nmeaToDecimal(parts[3], parts[4]) ?: return null
        val lon = nmeaToDecimal(parts[5], parts[6]) ?: return null
        val knots = parts[7].toDoubleOrNull() ?: 0.0
        return Pair(GeoPoint(lat, lon), (knots * 1.852).roundToInt().coerceAtLeast(0))
    }

    private fun parseNmeaGga(sentence: String): Pair<GeoPoint, Int?>? {
        val parts = sentence.split(",")
        if (parts.size < 7 || parts[6].toIntOrNull().let { it == null || it <= 0 }) return null
        val lat = nmeaToDecimal(parts[2], parts[3]) ?: return null
        val lon = nmeaToDecimal(parts[4], parts[5]) ?: return null
        return Pair(GeoPoint(lat, lon), null)
    }

    private fun nmeaToDecimal(rawStr: String, dir: String): Double? {
        val raw = rawStr.toDoubleOrNull() ?: return null
        val deg = (raw / 100).toInt()
        val min = raw - (deg * 100)
        var dec = deg + (min / 60.0)
        if (dir == "S" || dir == "W") dec = -dec
        return dec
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

        if (p.isDark) {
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
        mapView.invalidate()

        val padH = AppConfig.dp(ctx, 10)
        val padV = AppConfig.dp(ctx, 5)

        searchBar.background = AppConfig.surfaceBg(ctx, p, 22)
        searchBar.setPadding(padH, padV, padH, padV)

        speedCard.background = AppConfig.surfaceBg(ctx, p, 20)
        speedCard.setPadding(AppConfig.dp(ctx, 14), padV, AppConfig.dp(ctx, 14), padV)

        etaBanner.background = AppConfig.roundedBg(ctx, 0xEE15803D.toInt(), 18)
        etaBanner.setPadding(padH, padV, padH, padV)
        etaBanner.setTextColor(Color.WHITE)
        etaBanner.textSize = AppConfig.sp(ctx, 14f)
        etaBanner.typeface = tfBold

        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textSecondary)
        searchInput.textSize = AppConfig.sp(ctx, 14f)
        searchInput.typeface = tf

        speedText.setTextColor(p.textPrimary)
        speedText.textSize = AppConfig.sp(ctx, 26f)
        speedText.typeface = tfBold

        unitText.setTextColor(p.textSecondary)
        unitText.textSize = AppConfig.sp(ctx, 11f)
        unitText.typeface = tf

        val chipSz = AppConfig.dp(ctx, 40)
        for (i in 0 until quickRow.childCount) {
            (quickRow.getChildAt(i) as? ImageButton)?.apply {
                background = AppConfig.surfaceBg(ctx, p, 20)
                setColorFilter(p.textPrimary)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = chipSz
                    height = chipSz
                }
            }
        }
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

    private fun searchAndRoute(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return

        if (webMapView?.isVisible == true && activeProvider == MapProvider.GOOGLE_MAPS) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            webMapView?.loadUrl("https://www.google.com/maps/search/$encoded/@$currentLat,$currentLon,14z")
            return
        }

        etaBanner.visibility = View.VISIBLE
        etaBanner.text = "Searching: $query..."

        lifecycleScope.launch {
            try {
                val origin = GeoPoint(currentLat, currentLon)
                val dest = withContext(Dispatchers.IO) {
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    val url = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1"
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "CarDash-Android/${AppConfig.APP_VERSION}")
                        .build()
                    val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                    respObj.use { resp ->
                        val arr = JSONArray(resp.body?.string().orEmpty())
                        if (arr.length() == 0) return@withContext null
                        val obj = arr.getJSONObject(0)
                        Pair(
                            GeoPoint(obj.getDouble("lat"), obj.getDouble("lon")),
                            obj.optString("display_name", query).substringBefore(",")
                        )
                    }
                }

                if (dest == null) {
                    etaBanner.text = "Place not found"
                    return@launch
                }

                val (destPt, destName) = dest

                if (webMapView?.isVisible == true && activeProvider == MapProvider.OPEN_FREE_MAP) {
                    etaBanner.text = destName
                    val safeName = destName.replace("'", "\\'")
                    webMapView?.evaluateJavascript(
                        "window.flyToDest && window.flyToDest(${destPt.latitude}, ${destPt.longitude}, '$safeName');",
                        null
                    )
                    return@launch
                }

                val routeResult = withContext(Dispatchers.IO) {
                    val osrmUrl =
                        "https://router.project-osrm.org/route/v1/driving/${origin.longitude},${origin.latitude};${destPt.longitude},${destPt.latitude}?overview=full&geometries=geojson"
                    val req = Request.Builder().url(osrmUrl).build()
                    val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                    respObj.use { resp ->
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val routes = root.optJSONArray("routes") ?: return@withContext null
                        if (routes.length() == 0) return@withContext null
                        val r0 = routes.getJSONObject(0)
                        val distKm = r0.optDouble("distance", 0.0) / 1000.0
                        val durMin = (r0.optDouble("duration", 0.0) / 60.0).roundToInt()
                        val coords = r0.getJSONObject("geometry").getJSONArray("coordinates")
                        val pts = ArrayList<GeoPoint>(coords.length())
                        for (i in 0 until coords.length()) {
                            val c = coords.getJSONArray(i)
                            pts.add(GeoPoint(c.getDouble(1), c.getDouble(0)))
                        }
                        Triple(pts, distKm, durMin)
                    }
                }

                routeLine?.let { mapView.overlays.remove(it) }
                destMarker?.let { mapView.overlays.remove(it) }

                destMarker = Marker(mapView).apply {
                    position = destPt
                    title = destName
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                }
                mapView.overlays.add(destMarker)

                if (routeResult != null) {
                    val (pts, distKm, durMin) = routeResult
                    routeLine = Polyline(mapView).apply {
                        setPoints(pts)
                        outlinePaint.color = Color.parseColor("#3B82F6")
                        outlinePaint.strokeWidth = 12f
                    }
                    mapView.overlays.add(routeLine)
                    etaBanner.text = "$destName • $durMin min (${String.format("%.1f", distKm)} km)"
                } else {
                    etaBanner.text = destName
                }

                mapView.controller.animateTo(destPt)
                mapView.invalidate()
            } catch (e: Exception) {
                etaBanner.text = "Route error: ${e.localizedMessage ?: "No net"}"
            }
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
            // Grab freshest last known location immediately (includes microG UnifiedNlp network location!)
            val bestLast = providers.mapNotNull { p ->
                try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
            }.maxByOrNull { it.time }
            if (bestLast != null) {
                val src = if (bestLast.provider == LocationManager.GPS_PROVIDER) "Device GPS" else "Network/microG"
                applyCapturedLocation(bestLast.latitude, bestLast.longitude, null, src, priority = 2)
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
        val src = if (location.provider == LocationManager.GPS_PROVIDER) "Device GPS" else "Network/microG"
        applyCapturedLocation(location.latitude, location.longitude, kmh, src, priority = 2)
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
        networkCallback?.let { cb ->
            try { connectivityManager?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
        locationManager?.removeUpdates(this)
        webMapView?.destroy()
    }
}
