package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import kotlin.math.roundToInt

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
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var routeLine: Polyline? = null
    private var destMarker: Marker? = null
    private var activeProvider: MapProvider? = null
    private var hotspotGpsJob: Job? = null
    private val http = OkHttpClient()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        val osmBase = File(ctx.cacheDir, "osmdroid").apply { mkdirs() }
        val osmTiles = File(osmBase, "tiles").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = "${ctx.packageName}/${AppConfig.APP_VERSION}"
            osmdroidBasePath = osmBase
            osmdroidTileCache = osmTiles
        }

        mapRoot = FrameLayout(ctx)

        mapView = MapView(ctx).apply {
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            controller.setZoom(15.5)
            controller.setCenter(GeoPoint(28.6096, 77.4290))
        }

        myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(ctx), mapView).apply {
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
            myLocationOverlay?.myLocation?.let { loc ->
                mapView.controller.animateTo(loc)
                mapView.controller.setZoom(16.5)
            }
            myLocationOverlay?.enableFollowLocation()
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
        restartHotspotGpsIfEnabled()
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

    /**
     * On-demand Map Engine switcher:
     * - Offloads/clears previous map if Auto-Unload is enabled.
     * - Supports OSM Free, OpenTopo, Google Maps (MicroG/Web), Google Maps Lite, and OpenFreeMap 3D.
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

        val isWebMap = provider in listOf(MapProvider.GOOGLE_MAPS, MapProvider.GOOGLE_MAPS_LITE, MapProvider.OPEN_FREE_MAP)
        if (!isWebMap) {
            webMapView?.isVisible = false
            mapView.isVisible = true
            val ts = if (provider == MapProvider.OPEN_TOPO) TileSourceFactory.OpenTopo else TileSourceFactory.MAPNIK
            mapView.setTileSource(ts)
            mapView.invalidate()
        } else {
            mapView.isVisible = false
            if (webMapView == null) {
                webMapView = WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.setGeolocationEnabled(true)
                    webViewClient = WebViewClient()
                    webChromeClient = object : WebChromeClient() {
                        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                            callback.invoke(origin, true, false)
                        }
                    }
                }
                mapRoot.addView(webMapView, 1, FrameLayout.LayoutParams(-1, -1))
            }
            webMapView?.isVisible = true
            val loc = myLocationOverlay?.myLocation ?: GeoPoint(28.6096, 77.4290)
            val url = when (provider) {
                MapProvider.GOOGLE_MAPS -> "https://www.google.com/maps/@${loc.latitude},${loc.longitude},15z"
                MapProvider.GOOGLE_MAPS_LITE -> "https://maps.google.com/maps?q=${loc.latitude},${loc.longitude}&z=15&output=embed"
                MapProvider.OPEN_FREE_MAP -> "https://tiles.openfreemap.org/styles/liberty"
                else -> "https://www.google.com/maps"
            }
            webMapView?.loadUrl(url)
        }
    }

    /**
     * Auto-detects Hotspot Gateway IP (iPhone = 172.20.10.1, Android = 192.168.43.1)
     * and connects to phone's NMEA GPS stream over hotspot.
     */
    private fun detectHotspotGatewayIp(): String {
        return try {
            val wm = requireContext().applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val gw = wm?.dhcpInfo?.gateway ?: 0
            if (gw != 0) {
                "${gw and 0xff}.${gw shr 8 and 0xff}.${gw shr 16 and 0xff}.${gw shr 24 and 0xff}"
            } else {
                "172.20.10.1" // iPhone Personal Hotspot default gateway
            }
        } catch (_: Exception) {
            "172.20.10.1"
        }
    }

    fun restartHotspotGpsIfEnabled() {
        hotspotGpsJob?.cancel()
        if (!isAdded || !AppConfig.isHotspotGpsEnabled(requireContext())) return
        val port = AppConfig.getHotspotGpsPort(requireContext())

        hotspotGpsJob = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                val host = detectHotspotGatewayIp()
                try {
                    Socket().use { sock ->
                        sock.connect(InetSocketAddress(host, port), 3500)
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            if (line.startsWith("\$GPRMC") || line.startsWith("\$GNRMC")) {
                                parseNmeaRmc(line)?.let { (pt, kmh) ->
                                    withContext(Dispatchers.Main) {
                                        speedText.text = kmh.toString()
                                        if (mapView.isVisible) mapView.controller.animateTo(pt)
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    delay(6000)
                }
            }
        }
    }

    private fun parseNmeaRmc(sentence: String): Pair<GeoPoint, Int>? {
        val parts = sentence.split(",")
        if (parts.size < 8 || parts[2] != "A") return null
        val latRaw = parts[3].toDoubleOrNull() ?: return null
        val latDir = parts[4]
        val lonRaw = parts[5].toDoubleOrNull() ?: return null
        val lonDir = parts[6]
        val knots = parts[7].toDoubleOrNull() ?: 0.0

        val latDeg = (latRaw / 100).toInt()
        val latMin = latRaw - (latDeg * 100)
        var lat = latDeg + (latMin / 60.0)
        if (latDir == "S") lat = -lat

        val lonDeg = (lonRaw / 100).toInt()
        val lonMin = lonRaw - (lonDeg * 100)
        var lon = lonDeg + (lonMin / 60.0)
        if (lonDir == "W") lon = -lon

        return Pair(GeoPoint(lat, lon), (knots * 1.852).roundToInt().coerceAtLeast(0))
    }

    fun applyAppearance() {
        if (!isAdded || !::mapView.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        // Toggle (+/-) Zoom Buttons visibility (OFF by default)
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

        if (webMapView?.isVisible == true) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            webMapView?.loadUrl("https://www.google.com/maps/search/$encoded")
            return
        }

        etaBanner.visibility = View.VISIBLE
        etaBanner.text = "Searching: $query..."

        lifecycleScope.launch {
            try {
                val origin = myLocationOverlay?.myLocation
                    ?: GeoPoint(mapView.mapCenter.latitude, mapView.mapCenter.longitude)

                val dest = withContext(Dispatchers.IO) {
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    val url = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1"
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "CarDash-Android/${AppConfig.APP_VERSION}")
                        .build()
                    http.newCall(req).execute().use { resp ->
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
                val routeResult = withContext(Dispatchers.IO) {
                    val osrmUrl =
                        "https://router.project-osrm.org/route/v1/driving/${origin.longitude},${origin.latitude};${destPt.longitude},${destPt.latitude}?overview=full&geometries=geojson"
                    val req = Request.Builder().url(osrmUrl).build()
                    http.newCall(req).execute().use { resp ->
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
            locationManager = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
            locationManager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 5f, this)
        } catch (_: Exception) {
        }
    }

    override fun onLocationChanged(location: Location) {
        val kmh = (location.speed * 3.6f).roundToInt().coerceAtLeast(0)
        speedText.text = kmh.toString()
    }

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
        hotspotGpsJob?.cancel()
        locationManager?.removeUpdates(this)
        webMapView?.destroy()
    }
}
