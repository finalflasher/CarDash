package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import kotlin.math.roundToInt

class OsmMapFragment : Fragment(), LocationListener {

    private lateinit var mapView: MapView
    private lateinit var speedText: TextView
    private var locationManager: LocationManager? = null
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var darkMapEnabled = true

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        Configuration.getInstance().userAgentValue = ctx.packageName

        val root = FrameLayout(ctx)

        mapView = MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(16.0)
            controller.setCenter(GeoPoint(28.6139, 77.2090)) // Default Delhi NCR
        }
        applyDarkMapFilter(true)

        myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(ctx), mapView).apply {
            enableMyLocation()
            enableFollowLocation()
        }
        mapView.overlays.add(myLocationOverlay)

        // Large Car-Readable Speedometer Badge
        val speedCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xDD111622.toInt())
            setPadding(28, 14, 28, 14)
        }
        speedText = TextView(ctx).apply {
            text = "0"
            textSize = 42f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val unitText = TextView(ctx).apply {
            text = "km/h"
            textSize = 18f
            setTextColor(0xFF94A3B8.toInt())
        }
        speedCard.addView(speedText)
        speedCard.addView(unitText)

        // Bottom-right quick map controls (Dark/Light + Recenter)
        val controls = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnTheme = Button(ctx).apply {
            text = "🌙"
            textSize = 22f
            setBackgroundColor(0xDD1C2230.toInt())
            setTextColor(Color.WHITE)
            setOnClickListener {
                darkMapEnabled = !darkMapEnabled
                applyDarkMapFilter(darkMapEnabled)
                text = if (darkMapEnabled) "🌙" else "☀️"
            }
        }
        val btnRecenter = Button(ctx).apply {
            text = "◎"
            textSize = 24f
            setBackgroundColor(0xDD3B82F6.toInt())
            setTextColor(Color.WHITE)
            setOnClickListener {
                myLocationOverlay?.myLocation?.let { loc ->
                    mapView.controller.animateTo(loc)
                    mapView.controller.setZoom(17.0)
                }
                myLocationOverlay?.enableFollowLocation()
            }
        }
        controls.addView(btnTheme, LinearLayout.LayoutParams(110, 84).apply { marginEnd = 12 })
        controls.addView(btnRecenter, LinearLayout.LayoutParams(110, 84))

        root.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        root.addView(
            speedCard,
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                setMargins(16, 16, 16, 16)
            }
        )
        root.addView(
            controls,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(16, 16, 16, 16)
            }
        )

        startGpsUpdates()
        return root
    }

    private fun applyDarkMapFilter(enabled: Boolean) {
        if (enabled) {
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
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        try {
            locationManager = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
        } catch (_: Exception) {
            // Permission not granted yet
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
