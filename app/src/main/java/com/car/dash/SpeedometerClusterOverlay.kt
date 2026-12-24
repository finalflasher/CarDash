package com.car.dash

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/**
 * Vektor GT Virtual Cockpit (v4.5.0)
 * - Clean, aggressive OEM-sport dark-glass cockpit (BMW M / Porsche GT inspired)
 * - Center Native OpenGL ES 2.0 multi-material Hyundai Elite i20 (separate Body, Glass, Tire, Alloy, Trim, Headlight, Taillight shading + 3D cylindrical beams + 1:1 swipe 360°)
 * - Twin precision gauges with luminous arcs, tapered needles, live Gear & Peak Speed, top RPM shift-light strip, and bottom telemetry deck
 * - Dedicated slide-over Cockpit Settings drawer with live UI Scale & Text Scale sliders
 */
class SpeedometerClusterOverlay(
    private val ctx: Context,
    private val onConnectObdClick: () -> Unit,
    private val onCloseClick: () -> Unit,
    private val onCockpitInteract: () -> Unit = {}
) : FrameLayout(ctx) {

    private val clusterView: SportCockpitCanvasView
    private var glCarView: GlCar3DView? = null
    private val carStageContainer: FrameLayout
    private val carStatusChip: TextView
    private val carTripLabel: TextView
    private val brandTag: TextView
    private val obdPill: LinearLayout
    private val statusDot: View
    private val statusLabel: TextView
    private val clockLabel: TextView
    private val btnSettings: TextView
    private val btnClose: TextView
    private val settingsDrawerScrim: FrameLayout
    private val settingsDrawerCard: LinearLayout

    // Live telemetry state
    private var targetSpeed = 0f
    private var targetRpm = 800f
    private var peakSpeed = 0
    private var obdConnected = false
    private var obdDeviceName = ""
    private var coolantC: Int? = null
    private var engineLoadPct: Int? = null
    private var throttlePct: Int? = null
    private var batteryV: Float? = null
    private var cngRemainKm: Int = 180
    private var tripKm: Float = 0f
    private var gForceVal: Float = 0f
    private var speedLimitKmh: Int = 60
    private var navHint: String = ""
    private var nowPlayingTitle: String = ""
    private var headlightsBeamLevel: Int = 0
    private var cockpitTheme: String = "gt" // "gt"=GT Cyan, "msport"=M-Sport Red, "amber"=Track Amber

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    init {
        background = AppConfig.hudBackdropDrawable(ctx, AppConfig.getPalette(ctx))
        isClickable = true
        isFocusable = true

        cockpitTheme = AppConfig.getCockpitTheme(ctx)

        // 1. Full-screen Native OpenGL ES 2.0 3D Car + Beams + Exhaust Smoke BEHIND the gauges (zero side cutoff!)
        carStageContainer = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
        }
        if (!AppConfig.isLiteNavMapEnabled(ctx)) {
            glCarView = GlCar3DView(ctx, zOrderOnTop = false, zOrderMediaOverlay = false).apply {
                onCleanTap = { onCockpitInteract() }
            }
            carStageContainer.addView(
                glCarView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
        }
        addView(carStageContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 2. Transparent twin-gauge & telemetry canvas rendered IN FRONT OF the 3D car & headlight beams
        clusterView = SportCockpitCanvasView(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        addView(clusterView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Bottom car status & trip summary positioned cleanly BELOW the 3D car stage (above bottom telemetry deck)
        val carBottomStack = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        carStatusChip = TextView(ctx).apply {
            text = "DRL STANDBY"
            textSize = 12.5f
            setTextColor(0xFFE5E5EA.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.09f
            setPadding(dp(16), dp(6), dp(16), dp(6))
            background = frostedGlassBg(999)
        }
        carTripLabel = TextView(ctx).apply {
            text = "TRIP 0.0 km  •  CNG ~180 km"
            textSize = 13.5f
            setTextColor(0xFFAEAEB2.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.02f
            setPadding(0, dp(6), 0, 0)
        }
        carBottomStack.addView(carStatusChip, LinearLayout.LayoutParams(-2, -2))
        carBottomStack.addView(carTripLabel, LinearLayout.LayoutParams(-2, -2))
        addView(
            carBottomStack,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(84)
            }
        )

        // 3. Apple CarPlay Ultra / visionOS Liquid Frosted Glass Top Bar
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(10))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xB8060910.toInt(), 0x00060910)
            )
        }

        val brandRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandTitle = TextView(ctx).apply {
            text = "VEKTOR"
            textSize = 19.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.14f
        }
        brandTag = TextView(ctx).apply {
            text = "COCKPIT"
            textSize = 11.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.12f
            setPadding(dp(11), dp(4), dp(11), dp(4))
            background = AppConfig.tintedFrostedBg(ctx, getAccentColor(), 999)
        }
        brandRow.addView(brandTitle)
        brandRow.addView(brandTag, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })

        // OBD-II / GPS Connection Frosted Capsule Pill
        obdPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(7), dp(15), dp(7))
            background = frostedGlassBg(999)
            setOnClickListener { onConnectObdClick() }
        }
        statusDot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF0A84FF.toInt())
            }
        }
        statusLabel = TextView(ctx).apply {
            text = "GPS Mode • Tap for OBD-II"
            textSize = 13.5f
            setTextColor(0xFFE5E5EA.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        obdPill.addView(statusDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(8) })
        obdPill.addView(statusLabel)

        val spacer = View(ctx)

        clockLabel = TextView(ctx).apply {
            text = timeFmt.format(Date())
            textSize = 20f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.04f
        }

        btnSettings = makeFrostedPillBtn("⚙ Settings", 0xFFF5F5F7.toInt()) {
            toggleSettingsDrawer(true)
        }
        btnClose = makeFrostedPillBtn("✕ Exit", 0xFFFFD6D4.toInt(), accentTint = 0xFFFF453A.toInt()) {
            onCloseClick()
        }

        topBar.addView(brandRow)
        topBar.addView(obdPill, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(14) })
        topBar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(clockLabel, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
        topBar.addView(btnSettings, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        topBar.addView(btnClose)

        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // 4. Apple Control Center Frosted Glass Slide-Over Settings Panel
        settingsDrawerScrim = FrameLayout(ctx).apply {
            setBackgroundColor(0x7A04060A.toInt())
            visibility = View.GONE
            setOnClickListener { toggleSettingsDrawer(false) }
        }
        settingsDrawerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            background = frostedGlassBg(24)
            isClickable = true
        }
        val drawerScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(settingsDrawerCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        settingsDrawerScrim.addView(
            drawerScroll,
            LayoutParams(dp(310), LayoutParams.MATCH_PARENT, Gravity.END).apply {
                topMargin = dp(58)
                bottomMargin = dp(16)
                rightMargin = dp(16)
            }
        )
        addView(settingsDrawerScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        buildSettingsDrawer()
        syncCarVisuals()
        // Touch swipes pass through transparent clusterView to glCarView; clean taps trigger onCockpitInteract()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutCenterStage(w, h)
    }

    private fun layoutCenterStage(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val lp = carStageContainer.layoutParams as LayoutParams
        if (lp.width != LayoutParams.MATCH_PARENT || lp.height != LayoutParams.MATCH_PARENT) {
            lp.width = LayoutParams.MATCH_PARENT
            lp.height = LayoutParams.MATCH_PARENT
            lp.topMargin = 0
            lp.bottomMargin = 0
            carStageContainer.layoutParams = lp
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        glCarView?.onResume()
    }

    override fun onDetachedFromWindow() {
        glCarView?.onPause()
        super.onDetachedFromWindow()
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        if (visibility == View.VISIBLE) {
            glCarView?.onResume()
            refreshFrostedChrome()
            syncCarVisuals()
        } else {
            glCarView?.onPause()
        }
    }

    private fun getAccentColor(): Int = when (cockpitTheme) {
        "msport", "nline" -> 0xFFFF453A.toInt() // Apple System Red
        "amber" -> 0xFFFF9F0A.toInt() // Apple System Orange
        else -> 0xFF0A84FF.toInt() // Apple System Blue
    }

    private fun frostedGlassBg(radiusDp: Int = 999): android.graphics.drawable.Drawable {
        val darkP = AppConfig.getPalette(ctx).copy(isDark = true)
        return AppConfig.floatingSurfaceBg(ctx, darkP, radiusDp)
    }

    private fun refreshFrostedChrome() {
        carStatusChip.background = frostedGlassBg(999)
        brandTag.background = AppConfig.tintedFrostedBg(ctx, getAccentColor(), 999)
        obdPill.background = frostedGlassBg(999)
        btnSettings.background = frostedGlassBg(999)
        btnClose.background = AppConfig.tintedFrostedBg(ctx, 0xFFFF453A.toInt(), 999)
        settingsDrawerCard.background = frostedGlassBg(24)
    }

    private fun makeFrostedPillBtn(label: String, txtCol: Int, accentTint: Int = 0, compact: Boolean = false, onClick: () -> Unit): TextView {
        return TextView(ctx).apply {
            text = label
            textSize = if (compact) 12.5f else 14.5f
            gravity = Gravity.CENTER
            minHeight = dp(if (compact) 38 else 42)
            setTextColor(txtCol)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(if (compact) 14 else 18), dp(if (compact) 7 else 9), dp(if (compact) 14 else 18), dp(if (compact) 7 else 9))
            background = if (accentTint != 0) AppConfig.tintedFrostedBg(ctx, accentTint, 999) else frostedGlassBg(999)
            setOnClickListener { onClick() }
        }
    }

    private fun toggleSettingsDrawer(show: Boolean) {
        settingsDrawerScrim.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            settingsDrawerCard.background = frostedGlassBg(24)
            buildSettingsDrawer()
        }
    }

    private fun buildSettingsDrawer() {
        settingsDrawerCard.removeAllViews()

        val headRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(ctx).apply {
            text = "Cockpit"
            textSize = 18f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.01f
        }
        val closeBtn = TextView(ctx).apply {
            text = "Done"
            textSize = 12.5f
            setTextColor(0xFFFFFFFF.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = AppConfig.tintedFrostedBg(ctx, getAccentColor(), 999)
            setOnClickListener { toggleSettingsDrawer(false) }
        }
        headRow.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        headRow.addView(closeBtn)
        settingsDrawerCard.addView(headRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        addDrawerSection("3D CAR EFFECTS")
        fun addDrawerToggle(label: String, initial: Boolean, onToggle: (Boolean) -> Unit) {
            var state = initial
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(12), dp(11))
                background = frostedGlassBg(16)
            }
            val tv = TextView(ctx).apply {
                text = label
                textSize = 13f
                setTextColor(0xFFF5F5F7.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val pill = TextView(ctx).apply {
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(12), dp(4), dp(12), dp(4))
            }
            fun renderPill() {
                pill.text = if (state) "ON" else "OFF"
                pill.setTextColor(if (state) 0xFFFFFFFF.toInt() else 0xFFAEAEB2.toInt())
                pill.background = if (state) {
                    GradientDrawable().apply {
                        cornerRadius = dp(999).toFloat()
                        setColor(0xFF30D158.toInt()) // Apple System Green
                    }
                } else {
                    frostedGlassBg(999)
                }
            }
            renderPill()
            row.setOnClickListener {
                state = !state
                renderPill()
                onToggle(state)
            }
            row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(pill)
            settingsDrawerCard.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        addDrawerToggle("Auto-Rotate 3D Car", AppConfig.isCockpitCarAutoRotate(ctx)) { on ->
            AppConfig.setCockpitCarAutoRotate(ctx, on)
            syncCarVisuals()
        }
        addDrawerToggle("Exhaust Smoke Particles", AppConfig.isExhaustSmokeEnabled(ctx)) { on ->
            AppConfig.setExhaustSmokeEnabled(ctx, on)
            syncCarVisuals()
        }
        addDrawerToggle("Liquid Glass Gauges", AppConfig.isCockpitGaugesTransparent(ctx)) { on ->
            AppConfig.setCockpitGaugesTransparent(ctx, on)
            clusterView.invalidate()
        }

        addDrawerSection("ACCENT THEME")
        val themeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = frostedGlassBg(999)
        }
        val themes = listOf("Blue" to "gt", "Red" to "msport", "Amber" to "amber")
        themes.forEachIndexed { idx, (name, id) ->
            val active = cockpitTheme == id
            val chip = TextView(ctx).apply {
                text = name
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (active) 0xFFFFFFFF.toInt() else 0xFFD1D1D6.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = if (active) {
                    AppConfig.tintedFrostedBg(ctx, getAccentColor(), 999)
                } else {
                    null
                }
                setOnClickListener {
                    cockpitTheme = id
                    AppConfig.setCockpitTheme(ctx, id)
                    refreshFrostedChrome()
                    syncCarVisuals()
                    clusterView.invalidate()
                    buildSettingsDrawer()
                }
            }
            themeRow.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                rightMargin = if (idx < 2) dp(4) else 0
            })
        }
        settingsDrawerCard.addView(themeRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // Live UI Scale Slider (75% - 125%)
        val curUiPct = (AppConfig.getCockpitUiScale(ctx) * 100f).roundToInt().coerceIn(75, 125)
        addLiveSliderRow(
            title = "UI Scale",
            minVal = 75,
            maxVal = 125,
            currentVal = curUiPct,
            unit = "%"
        ) { pct ->
            AppConfig.setCockpitUiScale(ctx, pct / 100f)
            layoutCenterStage(width, height)
            clusterView.invalidate()
        }

        val curBeamOff = AppConfig.getCockpitBeamOffset(ctx)
        addLiveSliderRow(
            title = "Headlight Beam Height",
            minVal = -15,
            maxVal = 15,
            currentVal = curBeamOff,
            unit = ""
        ) { off ->
            AppConfig.setCockpitBeamOffset(ctx, off)
            syncCarVisuals()
        }

        // Normalized Text Scale Slider (80% - 150%, default 100%)
        val curTxtPct = (AppConfig.getCockpitTextScale(ctx) * 100f).roundToInt().coerceIn(80, 150)
        addLiveSliderRow(
            title = "Text Scale",
            minVal = 80,
            maxVal = 150,
            currentVal = curTxtPct,
            unit = "%"
        ) { pct ->
            AppConfig.setCockpitTextScale(ctx, pct / 100f)
            clusterView.invalidate()
        }

        val btnResetSliders = makeFrostedPillBtn("Reset Cockpit Defaults", 0xFFF5F5F7.toInt(), compact = true) {
            AppConfig.setCockpitUiScale(ctx, 1.0f)
            AppConfig.setCockpitTextScale(ctx, 1.0f)
            AppConfig.setCockpitBeamOffset(ctx, 0)
            AppConfig.setCockpitCarAutoRotate(ctx, true)
            AppConfig.setExhaustSmokeEnabled(ctx, true)
            AppConfig.setCockpitGaugesTransparent(ctx, true)
            layoutCenterStage(width, height)
            refreshFrostedChrome()
            syncCarVisuals()
            clusterView.invalidate()
            buildSettingsDrawer()
        }
        settingsDrawerCard.addView(btnResetSliders, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // Reset View Angle + Peak Speed
        addDrawerSection("VEHICLE & TRIP")
        val actRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnResetAngle = makeFrostedPillBtn("Reset 3D", 0xFFF5F5F7.toInt(), compact = true) {
            glCarView?.resetAngle()
        }
        val btnResetPeak = makeFrostedPillBtn("Reset Peak", 0xFFF5F5F7.toInt(), compact = true) {
            peakSpeed = 0
            clusterView.invalidate()
        }
        actRow.addView(btnResetAngle, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        actRow.addView(btnResetPeak, LinearLayout.LayoutParams(0, -2, 1f))
        settingsDrawerCard.addView(actRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        val btnObd = makeFrostedPillBtn("Connect OBD-II Adapter", 0xFFFFFFFF.toInt(), accentTint = getAccentColor(), compact = true) {
            toggleSettingsDrawer(false)
            onConnectObdClick()
        }
        settingsDrawerCard.addView(btnObd, LinearLayout.LayoutParams(-1, -2))
    }

    private fun addDrawerSection(label: String) {
        val tv = TextView(ctx).apply {
            text = label
            textSize = 10.5f
            setTextColor(0xFF98989D.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.10f
            setPadding(dp(4), 0, 0, 0)
        }
        settingsDrawerCard.addView(tv, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
    }

    private fun addLiveSliderRow(
        title: String,
        minVal: Int,
        maxVal: Int,
        currentVal: Int,
        unit: String,
        onChanged: (Int) -> Unit
    ) {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = frostedGlassBg(16)
        }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val lbl = TextView(ctx).apply {
            text = title
            textSize = 12.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val valTv = TextView(ctx).apply {
            text = "$currentVal$unit"
            textSize = 12.5f
            setTextColor(getAccentColor())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        top.addView(lbl, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(valTv)

        val seek = SeekBar(ctx).apply {
            max = maxVal - minVal
            progress = (currentVal - minVal).coerceIn(0, maxVal - minVal)
            progressTintList = android.content.res.ColorStateList.valueOf(getAccentColor())
            thumbTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = minVal + progress
                    valTv.text = "$v$unit"
                    if (fromUser) onChanged(v)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        wrap.addView(top)
        wrap.addView(seek, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        settingsDrawerCard.addView(wrap, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }

    private fun syncCarVisuals() {
        val paint = AppConfig.getCarPaintColor(ctx)
        val beam = AppConfig.getEffectiveHeadlightBeam(ctx)
        headlightsBeamLevel = beam
        glCarView?.syncState(
            beamLevel = beam,
            braking = gForceVal < -0.25f,
            paintHex = if (paint.isStock) 0xFFCBD5E1.toInt() else paint.hex,
            accentHex = getAccentColor(),
            currentSpeedKmh = targetSpeed,
            autoRotate = AppConfig.isCockpitCarAutoRotate(ctx),
            exhaustSmoke = AppConfig.isExhaustSmokeEnabled(ctx),
            beamHeightOffset = AppConfig.getCockpitBeamOffset(ctx),
            darkTheme = true
        )
        when {
            beam >= 2 -> {
                carStatusChip.text = "HIGH BEAM ON"
                carStatusChip.setTextColor(0xFFFFFFFF.toInt())
            }
            beam == 1 -> {
                carStatusChip.text = "HEADLIGHTS ON"
                carStatusChip.setTextColor(0xFFF1F5F9.toInt())
            }
            else -> {
                carStatusChip.text = "DRL STANDBY"
                carStatusChip.setTextColor(0xFF94A3B8.toInt())
            }
        }
        carTripLabel.text = String.format(Locale.US, "TRIP %.1f km  •  CNG ~%d km", tripKm, cngRemainKm)
    }

    fun updateTelemetry(
        gpsSpeedKmh: Float,
        tripDistanceKm: Float,
        speedLimit: Int,
        cngRangeKm: Int,
        gForce: Float,
        batteryVolts: Float,
        cpuTempC: Float,
        obd: ClusterObdData?,
        navHintText: String = "",
        mediaTitle: String = ""
    ) {
        obdConnected = obd?.connected == true
        obdDeviceName = obd?.deviceName ?: ""
        val obdSpd = obd?.speedKmh?.takeIf { it >= 0 }
        val obdRpm = obd?.rpm?.takeIf { it > 0 }
        targetSpeed = if (obdConnected && obdSpd != null) obdSpd.toFloat() else gpsSpeedKmh
        if (targetSpeed.roundToInt() > peakSpeed) peakSpeed = targetSpeed.roundToInt()
        targetRpm = if (obdConnected && obdRpm != null) {
            obdRpm.toFloat()
        } else {
            val s = targetSpeed.coerceIn(0f, 180f)
            when {
                s < 2f -> 800f
                s < 22f -> 1150f + s * 65f
                s < 45f -> 1500f + (s - 22f) * 58f
                s < 70f -> 1850f + (s - 45f) * 44f
                s < 100f -> 2150f + (s - 70f) * 35f
                else -> 2850f + (s - 100f) * 32f
            }.coerceIn(800f, 6500f)
        }
        coolantC = obd?.coolantC?.takeIf { it > -900 } ?: if (cpuTempC > 10f) cpuTempC.roundToInt() else null
        engineLoadPct = obd?.engineLoadPct?.takeIf { it >= 0 }
        throttlePct = obd?.throttlePct?.takeIf { it >= 0 }
        batteryV = obd?.voltageV?.takeIf { it > 4f } ?: if (batteryVolts > 5f) batteryVolts else null
        cngRemainKm = cngRangeKm
        tripKm = tripDistanceKm
        gForceVal = gForce
        speedLimitKmh = speedLimit
        if (navHintText.isNotBlank()) navHint = navHintText
        if (mediaTitle.isNotBlank()) nowPlayingTitle = mediaTitle

        statusLabel.text = if (obdConnected) {
            "OBD-II • ${obdDeviceName.ifBlank { "Live" }}"
        } else {
            "GPS Mode • Tap for OBD-II"
        }
        (statusDot.background as? GradientDrawable)?.setColor(
            if (obdConnected) 0xFF22C55E.toInt() else getAccentColor()
        )
        clockLabel.text = timeFmt.format(Date())

        syncCarVisuals()
        clusterView.invalidate()
    }

    private fun estimateGear(spd: Float): String = when {
        spd < 2f -> "N"
        spd < 24f -> "1"
        spd < 46f -> "2"
        spd < 72f -> "3"
        spd < 104f -> "4"
        else -> "5"
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    private inner class SportCockpitCanvasView(context: Context) : View(context) {

        private var dispSpeed = 0f
        private var dispRpm = 800f

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arcRect = RectF()
        private val barRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (glCarView == null) {
                val pHud = AppConfig.getPalette(ctx)
                val cx = w * 0.5f
                val cy = h * 0.46f
                val d = ctx.resources.displayMetrics.density
                val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 1.4f * d
                    color = (0x2E shl 24) or (pHud.primary and 0xFFFFFF)
                }
                canvas.drawCircle(cx, cy, minOf(w, h) * 0.14f, ringP)
                ringP.color = (0x18 shl 24) or (pHud.primary and 0xFFFFFF)
                canvas.drawCircle(cx, cy, minOf(w, h) * 0.22f, ringP)
                val carBody = RectF(cx - 20f * d, cy - 38f * d, cx + 20f * d, cy + 38f * d)
                val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = (0x33 shl 24) or (pHud.primary and 0xFFFFFF)
                }
                canvas.drawRoundRect(carBody, 14f * d, 14f * d, fillP)
                ringP.strokeWidth = 2.2f * d
                ringP.color = pHud.primary
                canvas.drawRoundRect(carBody, 14f * d, 14f * d, ringP)
                val wind = RectF(cx - 13f * d, cy - 16f * d, cx + 13f * d, cy - 2f * d)
                fillP.color = 0xAAFFFFFF.toInt()
                canvas.drawRoundRect(wind, 5f * d, 5f * d, fillP)
            }

            // Smooth needle interpolation
            dispSpeed += (targetSpeed - dispSpeed) * 0.22f
            dispRpm += (targetRpm - dispRpm) * 0.22f
            if (abs(targetSpeed - dispSpeed) > 0.15f || abs(targetRpm - dispRpm) > 8f) {
                postInvalidateOnAnimation()
            }

            val uiScale = AppConfig.getCockpitUiScale(ctx).coerceIn(0.75f, 1.25f)
            val txtScale = AppConfig.getCockpitTextScale(ctx).coerceIn(0.75f, 1.35f)
            val accent = getAccentColor()

            // 1. Transparent foreground canvas so full-screen 3D car & headlight beams render freely behind both gauges

            // Subtle architectural horizon line behind center car stage
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f
            paint.shader = LinearGradient(
                w * 0.18f, 0f, w * 0.82f, 0f,
                intArrayOf(0x00000000, (accent and 0x00FFFFFF) or 0x44000000, 0x00000000),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(w * 0.18f, h * 0.68f, w * 0.82f, h * 0.68f, paint)
            paint.shader = null

            // 2. Integrated Top 16-LED RPM Shift-Light Strip (clean, understated at idle, fierce at high RPM)
            drawShiftLights(canvas, w, h, accent)

            // 3. Twin Precision Gauges (Left: Speed, Right: Tachometer)
            val gaugeR = (min(w * 0.195f, h * 0.34f) * uiScale).coerceIn(dp(92).toFloat(), dp(195).toFloat())
            val cy = h * 0.485f
            val leftCx = (gaugeR + dp(34)).coerceAtLeast(w * 0.185f)
            val rightCx = (w - gaugeR - dp(34)).coerceAtMost(w * 0.815f)

            drawSpeedGauge(canvas, leftCx, cy, gaugeR, accent, txtScale)
            drawRpmGauge(canvas, rightCx, cy, gaugeR, accent, txtScale)

            // 4. Bottom Dark-Glass Telemetry Deck
            drawBottomTelemetryBar(canvas, w, h, accent, txtScale)
        }

        private fun drawShiftLights(canvas: Canvas, w: Float, h: Float, accent: Int) {
            val leds = 16
            val barW = min(w * 0.30f, dp(340).toFloat())
            val startX = (w - barW) * 0.5f
            val y = dp(52).toFloat()
            val gap = dp(4).toFloat()
            val segW = (barW - gap * (leds - 1)) / leds
            val segH = dp(4).toFloat()
            val rpmNorm = ((dispRpm - 1400f) / 5600f).coerceIn(0f, 1f)
            val litCount = (rpmNorm * leds).roundToInt()

            paint.style = Paint.Style.FILL
            for (i in 0 until leds) {
                val x = startX + i * (segW + gap)
                barRect.set(x, y, x + segW, y + segH)
                val isLit = i < litCount
                paint.color = when {
                    !isLit -> 0x2664748B
                    i >= 12 -> 0xFFEF4444.toInt()
                    i >= 8 -> 0xFFF59E0B.toInt()
                    else -> accent
                }
                canvas.drawRoundRect(barRect, segH * 0.5f, segH * 0.5f, paint)
            }
        }

        private fun drawSpeedGauge(canvas: Canvas, cx: Float, cy: Float, r: Float, accent: Int, txtScale: Float) {
            val maxSpd = 220f
            val startDeg = 135f
            val sweepTotal = 270f
            val frac = (dispSpeed / maxSpd).coerceIn(0f, 1f)

            drawGaugeChassis(canvas, cx, cy, r, accent)

            // Active speed luminous arc
            arcRect.set(cx - r * 0.87f, cy - r * 0.87f, cx + r * 0.87f, cy + r * 0.87f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = r * 0.068f
            paint.color = 0x1F94A3B8
            canvas.drawArc(arcRect, startDeg, sweepTotal, false, paint)

            if (frac > 0.005f) {
                val overspeed = speedLimitKmh > 0 && dispSpeed > speedLimitKmh + 3
                paint.color = if (overspeed) 0xFFEF4444.toInt() else accent
                canvas.drawArc(arcRect, startDeg, sweepTotal * frac, false, paint)
            }

            // Major & minor ticks + labels (0..220 by 20)
            for (v in 0..220 step 10) {
                val isMajor = v % 20 == 0
                val deg = startDeg + (v / maxSpd) * sweepTotal
                val rad = Math.toRadians(deg.toDouble())
                val outer = r * 0.96f
                val inner = if (isMajor) r * 0.83f else r * 0.89f
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = if (isMajor) 2.2f else 1.1f
                paint.color = if (v >= 160) 0xCCEF4444.toInt() else if (isMajor) 0xCC94A3B8.toInt() else 0x5564748B
                canvas.drawLine(
                    cx + cos(rad).toFloat() * inner,
                    cy + sin(rad).toFloat() * inner,
                    cx + cos(rad).toFloat() * outer,
                    cy + sin(rad).toFloat() * outer,
                    paint
                )
                if (isMajor && v % 40 == 0) {
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    textPaint.textSkewX = 0f
                    textPaint.textSize = (r * 0.115f * txtScale).coerceIn(10f, 22f)
                    textPaint.color = if (v >= 160) 0xFFFCA5A5.toInt() else 0xFF94A3B8.toInt()
                    val lr = r * 0.69f
                    canvas.drawText(
                        "$v",
                        cx + cos(rad).toFloat() * lr,
                        cy + sin(rad).toFloat() * lr + textPaint.textSize * 0.35f,
                        textPaint
                    )
                }
            }

            // Precision tapered needle
            drawNeedle(canvas, cx, cy, r, startDeg + sweepTotal * frac, accent)

            // Center digital speed readout (Apple CarPlay Ultra clean geometric numerals)
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textPaint.textSkewX = 0f
            textPaint.textSize = (r * 0.38f * txtScale).coerceIn(30f, 78f)
            textPaint.color = 0xFFF5F5F7.toInt()
            canvas.drawText("${dispSpeed.roundToInt()}", cx, cy + textPaint.textSize * 0.24f, textPaint)

            textPaint.textSkewX = 0f
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textPaint.textSize = (r * 0.105f * txtScale).coerceIn(10f, 18f)
            textPaint.color = 0xFF98989D.toInt()
            canvas.drawText("KM/H", cx, cy + r * 0.29f, textPaint)

            // Bottom Limit & Peak pill inside lower open arc
            textPaint.textSize = (r * 0.095f * txtScale).coerceIn(9.5f, 16f)
            textPaint.color = accent
            canvas.drawText("LIMIT $speedLimitKmh  •  PEAK $peakSpeed", cx, cy + r * 0.64f, textPaint)
        }

        private fun drawRpmGauge(canvas: Canvas, cx: Float, cy: Float, r: Float, accent: Int, txtScale: Float) {
            val maxRpm = 8000f
            val startDeg = 135f
            val sweepTotal = 270f
            val frac = (dispRpm / maxRpm).coerceIn(0f, 1f)

            drawGaugeChassis(canvas, cx, cy, r, accent)

            arcRect.set(cx - r * 0.87f, cy - r * 0.87f, cx + r * 0.87f, cy + r * 0.87f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = r * 0.068f
            paint.color = 0x1F94A3B8
            canvas.drawArc(arcRect, startDeg, sweepTotal, false, paint)

            // Redline zone (6.5k - 8k)
            paint.color = 0x55EF4444
            canvas.drawArc(arcRect, startDeg + (6500f / maxRpm) * sweepTotal, (1500f / maxRpm) * sweepTotal, false, paint)

            if (frac > 0.005f) {
                paint.color = when {
                    dispRpm >= 6200f -> 0xFFEF4444.toInt()
                    dispRpm >= 4500f -> 0xFFF59E0B.toInt()
                    else -> 0xFF10B981.toInt()
                }
                canvas.drawArc(arcRect, startDeg, sweepTotal * frac, false, paint)
            }

            // Major & minor ticks (0..8)
            for (v in 0..16) {
                val isMajor = v % 2 == 0
                val deg = startDeg + (v / 16f) * sweepTotal
                val rad = Math.toRadians(deg.toDouble())
                val outer = r * 0.96f
                val inner = if (isMajor) r * 0.83f else r * 0.89f
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = if (isMajor) 2.2f else 1.1f
                paint.color = if (v >= 13) 0xCCEF4444.toInt() else if (isMajor) 0xCC94A3B8.toInt() else 0x5564748B
                canvas.drawLine(
                    cx + cos(rad).toFloat() * inner,
                    cy + sin(rad).toFloat() * inner,
                    cx + cos(rad).toFloat() * outer,
                    cy + sin(rad).toFloat() * outer,
                    paint
                )
                if (isMajor) {
                    val labelNum = v / 2
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    textPaint.textSkewX = 0f
                    textPaint.textSize = (r * 0.12f * txtScale).coerceIn(10f, 22f)
                    textPaint.color = if (labelNum >= 7) 0xFFFCA5A5.toInt() else 0xFF94A3B8.toInt()
                    val lr = r * 0.69f
                    canvas.drawText(
                        "$labelNum",
                        cx + cos(rad).toFloat() * lr,
                        cy + sin(rad).toFloat() * lr + textPaint.textSize * 0.35f,
                        textPaint
                    )
                }
            }

            drawNeedle(canvas, cx, cy, r, startDeg + sweepTotal * frac, 0xFF10B981.toInt())

            // Center RPM readout + Live Gear badge (Apple CarPlay Ultra clean numerals)
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textPaint.textSkewX = 0f
            textPaint.textSize = (r * 0.33f * txtScale).coerceIn(26f, 68f)
            textPaint.color = 0xFFF5F5F7.toInt()
            canvas.drawText(String.format(Locale.US, "%.1f", dispRpm / 1000f), cx, cy + textPaint.textSize * 0.24f, textPaint)

            textPaint.textSkewX = 0f
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textPaint.textSize = (r * 0.10f * txtScale).coerceIn(9.5f, 17f)
            textPaint.color = 0xFF98989D.toInt()
            canvas.drawText("×1000 RPM", cx, cy + r * 0.29f, textPaint)

            // Live Gear Badge
            val gear = estimateGear(dispSpeed)
            textPaint.textSize = (r * 0.12f * txtScale).coerceIn(11f, 20f)
            textPaint.color = if (obdConnected) 0xFF30D158.toInt() else accent
            canvas.drawText("GEAR $gear", cx, cy + r * 0.64f, textPaint)
        }

        private fun drawGaugeChassis(canvas: Canvas, cx: Float, cy: Float, r: Float, accent: Int) {
            val isTransparent = AppConfig.isCockpitGaugesTransparent(ctx)
            // Apple visionOS / CarPlay Ultra Liquid Frosted Glass disc
            paint.style = Paint.Style.FILL
            paint.alpha = if (isTransparent) 118 else 232
            paint.shader = RadialGradient(
                cx - r * 0.22f, cy - r * 0.28f, r * 1.15f,
                intArrayOf(0xFF2C3344.toInt(), 0xFF161A24.toInt(), 0xFF0B0E15.toInt()),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
            paint.alpha = 255

            // Soft top-left specular glass sheen
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                cx, cy - r, cx, cy + r * 0.15f,
                intArrayOf(0x22FFFFFF, 0x00FFFFFF),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r * 0.985f, paint)
            paint.shader = null

            // Precision Liquid Glass outer rim catchlight
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f
            paint.shader = LinearGradient(
                cx - r * 0.8f, cy - r, cx + r * 0.8f, cy + r,
                intArrayOf(0x66FFFFFF, 0x1AFFFFFF, (accent and 0x00FFFFFF) or 0x44000000),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
        }

        private fun drawNeedle(canvas: Canvas, cx: Float, cy: Float, r: Float, deg: Float, glowCol: Int) {
            val rad = Math.toRadians(deg.toDouble())
            val tipX = cx + cos(rad).toFloat() * (r * 0.89f)
            val tipY = cy + sin(rad).toFloat() * (r * 0.89f)
            val tailX = cx + cos(rad).toFloat() * (r * 0.56f)
            val tailY = cy + sin(rad).toFloat() * (r * 0.56f)

            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            // Subtle glow halo
            paint.strokeWidth = 6.5f
            paint.color = (glowCol and 0x00FFFFFF) or 0x44000000
            canvas.drawLine(tailX, tailY, tipX, tipY, paint)
            // Razor white core needle
            paint.strokeWidth = 2.6f
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawLine(tailX, tailY, tipX, tipY, paint)
        }

        private fun drawBottomTelemetryBar(canvas: Canvas, w: Float, h: Float, accent: Int, txtScale: Float) {
            val marginX = dp(24).toFloat()
            val barH = dp(62).toFloat()
            val top = h - barH - dp(12).toFloat()
            val cornerR = dp(28).toFloat()
            barRect.set(marginX, top, w - marginX, top + barH)

            // Apple visionOS Floating Liquid Frosted Glass Dock
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                0f, top, 0f, top + barH,
                intArrayOf(0xB8242938.toInt(), 0xCC121622.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(barRect, cornerR, cornerR, paint)
            paint.shader = null

            // Specular glass border (brighter top rim, soft bottom rim)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f
            paint.shader = LinearGradient(
                0f, top, 0f, top + barH,
                intArrayOf(0x55FFFFFF, 0x18FFFFFF, 0x26FFFFFF),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(barRect, cornerR, cornerR, paint)
            paint.shader = null

            val cells = listOf(
                "COOLANT" to (coolantC?.let { "$it°C" } ?: "--"),
                "LOAD" to (engineLoadPct?.let { "$it%" } ?: "--"),
                "THROTTLE" to (throttlePct?.let { "$it%" } ?: "--"),
                "BATTERY" to (batteryV?.let { String.format(Locale.US, "%.1fV", it) } ?: "--"),
                "CNG RANGE" to "~$cngRemainKm km",
                "G-FORCE" to String.format(Locale.US, "%.2f G", abs(gForceVal))
            )

            val cellW = barRect.width() / cells.size
            for (i in cells.indices) {
                val cx = barRect.left + cellW * (i + 0.5f)
                if (i > 0) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1f
                    paint.color = 0x22FFFFFF
                    val dx = barRect.left + cellW * i
                    canvas.drawLine(dx, top + dp(13), dx, top + barH - dp(13), paint)
                }

                textPaint.textAlign = Paint.Align.CENTER
                textPaint.textSkewX = 0f
                textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                textPaint.textSize = (dp(11).toFloat() * txtScale).coerceIn(10f, 17f)
                textPaint.color = 0xFF98989D.toInt()
                canvas.drawText(cells[i].first, cx, top + dp(23), textPaint)

                textPaint.textSize = (dp(16).toFloat() * txtScale).coerceIn(13f, 24f)
                textPaint.color = if (i == 4) accent else 0xFFF5F5F7.toInt()
                canvas.drawText(cells[i].second, cx, top + dp(47), textPaint)
            }
        }
    }
}
