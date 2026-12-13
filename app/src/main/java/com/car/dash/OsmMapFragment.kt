package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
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
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.net.URLEncoder
import kotlin.math.roundToInt

class OsmMapFragment : Fragment(), LocationListener {

    private lateinit var mapView: MapView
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
    private val http = OkHttpClient()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        // CRITICAL FIX: Store osmdroid cache inside app cacheDir so Android 9+ never shows blank grid
        val osmBase = File(ctx.cacheDir, "osmdroid").apply { mkdirs() }
        val osmTiles = File(osmBase, "tiles").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = "${ctx.packageName}/${AppConfig.APP_VERSION}"
            osmdroidBasePath = osmBase
            osmdroidTileCache = osmTiles
        }

        val root = FrameLayout(ctx)

        mapView = MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            controller.setZoom(15.5)
            controller.setCenter(GeoPoint(28.6096, 77.4290)) // Greater Noida West default
        }

        myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(ctx), mapView).apply {
            enableMyLocation()
            enableFollowLocation()
        }
        mapView.overlays.add(myLocationOverlay)

        // Top Search Bar (Search + Mic + Go)
        searchBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 6))
        }
        searchInput = EditText(ctx).apply {
            hint = "Search destination..."
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 6))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    searchAndRoute(text.toString())
                    true
                } else false
            }
        }
        val btnMic = makeChipBtn(ctx, "🎤") {
            (activity as? MainActivity)?.startVoiceInput { spoken ->
                searchInput.setText(spoken)
                searchAndRoute(spoken)
            }
        }
        val btnGo = makeChipBtn(ctx, "Go") {
            searchAndRoute(searchInput.text.toString())
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchBar.addView(btnMic, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = AppConfig.dp(ctx, 6)
        })
        searchBar.addView(btnGo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = AppConfig.dp(ctx, 6)
        })

        // Speedometer Badge (Top Right)
        speedCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6))
        }
        speedText = TextView(ctx).apply { text = "0" }
        unitText = TextView(ctx).apply { text = "km/h" }
        speedCard.addView(speedText)
        speedCard.addView(unitText)

        // ETA / Route Banner (Top Left under search)
        etaBanner = TextView(ctx).apply {
            visibility = View.GONE
            setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 8))
        }

        // Bottom Quick Stops + Offline Cache + Recenter
        quickRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnHome = makeChipBtn(ctx, "🏠 Home") {
            searchAndRoute(AppConfig.getSavedPlace(ctx, "home", "Gaur City 2, Greater Noida"))
        }
        val btnWork = makeChipBtn(ctx, "💼 Work") {
            searchAndRoute(AppConfig.getSavedPlace(ctx, "work", "Noida Sector 62"))
        }
        val btnCng = makeChipBtn(ctx, "⛽ CNG") {
            searchAndRoute("CNG Station near me")
        }
        val btnCache = makeChipBtn(ctx, "⬇ Offline") {
            cacheCurrentAreaOffline()
        }
        val btnRecenter = makeChipBtn(ctx, "◎") {
            myLocationOverlay?.myLocation?.let { loc ->
                mapView.controller.animateTo(loc)
                mapView.controller.setZoom(16.5)
            }
            myLocationOverlay?.enableFollowLocation()
        }
        listOf(btnHome, btnWork, btnCng, btnCache, btnRecenter).forEachIndexed { idx, b ->
            quickRow.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 6)
            })
        }

        val topOverlay = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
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

        root.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        root.addView(
            topOverlay,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                val m = AppConfig.dp(ctx, 10)
                setMargins(m, m, m, m)
            }
        )
        root.addView(
            quickRow,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 10)
                setMargins(m, m, m, m)
            }
        )

        applyAppearance()
        startGpsUpdates()
        return root
    }

    private fun makeChipBtn(ctx: Context, label: String, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = AppConfig.dp(ctx, 36)
            minimumHeight = AppConfig.dp(ctx, 36)
            setPadding(AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 4))
            setOnClickListener { onClick() }
        }
    }

    fun applyAppearance() {
        if (!isAdded || !::mapView.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        // Automatic / Manual Dark Map filter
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

        val cardBg = if (p.isDark) 0xDD141822.toInt() else 0xEEF8FAFC.toInt()
        searchBar.setBackgroundColor(cardBg)
        speedCard.setBackgroundColor(cardBg)
        etaBanner.setBackgroundColor(0xDD15803D.toInt())
        etaBanner.setTextColor(Color.WHITE)
        etaBanner.textSize = AppConfig.sp(ctx, 15f)
        etaBanner.typeface = tfBold

        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textSecondary)
        searchInput.textSize = AppConfig.sp(ctx, 15f)
        searchInput.typeface = tf

        speedText.setTextColor(p.textPrimary)
        speedText.textSize = AppConfig.sp(ctx, 28f)
        speedText.typeface = tfBold

        unitText.setTextColor(p.textSecondary)
        unitText.textSize = AppConfig.sp(ctx, 12f)
        unitText.typeface = tf

        for (i in 0 until quickRow.childCount) {
            (quickRow.getChildAt(i) as? Button)?.apply {
                setBackgroundColor(cardBg)
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 13f)
                typeface = tfBold
            }
        }
        for (i in 1 until searchBar.childCount) {
            (searchBar.getChildAt(i) as? Button)?.apply {
                setBackgroundColor(p.accent)
                setTextColor(Color.WHITE)
                textSize = AppConfig.sp(ctx, 14f)
                typeface = tfBold
            }
        }
    }

    fun refreshMap() {
        if (::mapView.isInitialized) {
            mapView.onResume()
            mapView.invalidate()
        }
    }

    private fun searchAndRoute(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return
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
        val bbox = mapView.boundingBox
        Toast.makeText(ctx, "Caching visible map area for offline use...", Toast.LENGTH_SHORT).show()
        cm.downloadAreaAsync(ctx, bbox, 12, 16)
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        try {
            locationManager = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
        } catch (_: Exception) {
        }
    }

    override fun onLocationChanged(location: Location) {
        val kmh = (location.speed * 3.6f).roundToInt().coerceAtLeast(0)
        speedText.text = kmh.toString()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        locationManager?.removeUpdates(this)
    }
}
