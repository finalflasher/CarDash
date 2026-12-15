package com.car.dash

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/**
 * Vektor Sport Performance Cockpit (v4.4.0)
 * - Aggressive motorsport UI: F1/GT3 top LED shift-light bar, italic racing numerals, RPM-reactive ambient aura, live Gear badge
 * - Interactive 360° Swipeable 3D Silver Hyundai Elite i20 on glowing turntable with volumetric 3D cylindrical headlights synced to car ILL
 * - Dedicated slide-over Cockpit Settings drawer with live UI Scale & Text Scale sliders
 */
class SpeedometerClusterOverlay(
    private val ctx: Context,
    private val onConnectObdClick: () -> Unit,
    private val onCloseClick: () -> Unit
) : FrameLayout(ctx) {

    private val clusterView: SportCockpitCanvasView
    private val statusDot: View
    private val statusLabel: TextView
    private val clockLabel: TextView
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
    private var gForceLat: Float = 0f
    private var speedLimitKmh: Int = 60
    private var navHint: String = ""
    private var nowPlayingTitle: String = ""
    private var headlightsBeamLevel: Int = 0

    // Interactive 3D Car Turntable rotation state (swipe left/right to spin 360°!)
    private var carYawDeg: Float = 26f
    private var carYawVelocity: Float = 0f
    private var lastTouchX: Float = 0f
    private var isDraggingCar: Boolean = false

    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    init {
        setBackgroundColor(Color.parseColor("#04060B"))
        isClickable = true
        isFocusable = true

        clusterView = SportCockpitCanvasView(ctx)
        addView(clusterView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Aggressive Motorsport Top Bar
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(6))
        }

        val brandTv = TextView(ctx).apply {
            text = "VEKTOR"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD_ITALIC)
            letterSpacing = 0.20f
            setTextColor(Color.WHITE)
        }
        val brandSub = TextView(ctx).apply {
            text = " // SPORT"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD_ITALIC)
            letterSpacing = 0.16f
            setTextColor(accentColorInt())
        }
        topBar.addView(brandTv)
        topBar.addView(brandSub)

        val statusPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(11), dp(4))
            background = pillBg(Color.parseColor("#0D1524"), Color.parseColor("#1F304A"), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(14) }
            setOnClickListener { onConnectObdClick() }
        }
        statusDot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentColorInt())
            }
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(6) }
        }
        statusLabel = TextView(ctx).apply {
            text = "GPS Mode • OBD-II"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
        }
        statusPill.addView(statusDot)
        statusPill.addView(statusLabel)
        topBar.addView(statusPill)

        topBar.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))

        clockLabel = TextView(ctx).apply {
            text = clockFmt.format(Date())
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, dp(14), 0)
        }
        topBar.addView(clockLabel)

        val btnSettings = TextView(ctx).apply {
            text = "⚙ Cockpit"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillBg(Color.parseColor("#111B2D"), accentColorInt(), dp(14))
            setOnClickListener { toggleSettingsDrawer(true) }
        }
        topBar.addView(btnSettings, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) })

        val btnClose = TextView(ctx).apply {
            text = "✕ Exit"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillBg(Color.parseColor("#1B2433"), Color.parseColor("#334155"), dp(14))
            setOnClickListener { onCloseClick() }
        }
        topBar.addView(btnClose)

        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Dedicated Slide-Over Cockpit Settings Drawer
        settingsDrawerScrim = FrameLayout(ctx).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            visibility = GONE
            isClickable = true
            setOnClickListener { toggleSettingsDrawer(false) }
        }
        settingsDrawerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(20))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#090F1A"))
                setStroke(dp(1), Color.parseColor("#233552"))
                cornerRadii = floatArrayOf(
                    dp(18).toFloat(), dp(18).toFloat(),
                    0f, 0f,
                    0f, 0f,
                    dp(18).toFloat(), dp(18).toFloat()
                )
            }
            isClickable = true
        }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(settingsDrawerCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        settingsDrawerScrim.addView(scroll, LayoutParams(dp(340), LayoutParams.MATCH_PARENT, Gravity.END))
        addView(settingsDrawerScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        rebuildSettingsDrawer()
    }

    private fun toggleSettingsDrawer(show: Boolean) {
        if (show) {
            rebuildSettingsDrawer()
            settingsDrawerScrim.visibility = VISIBLE
            settingsDrawerScrim.alpha = 0f
            settingsDrawerScrim.animate().alpha(1f).setDuration(150).start()
        } else {
            settingsDrawerScrim.animate().alpha(0f).setDuration(120).withEndAction {
                settingsDrawerScrim.visibility = GONE
            }.start()
        }
    }

    private fun rebuildSettingsDrawer() {
        settingsDrawerCard.removeAllViews()

        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val title = TextView(ctx).apply {
            text = "Cockpit Settings"
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val doneBtn = TextView(ctx).apply {
            text = "Done"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColorInt())
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = pillBg(Color.parseColor("#142033"), accentColorInt(), dp(12))
            setOnClickListener { toggleSettingsDrawer(false) }
        }
        hdr.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(doneBtn)
        settingsDrawerCard.addView(hdr)

        addSectionLabel("CLUSTER LAYOUT")
        addChipRow(
            listOf("nline" to "Sport Dual", "audirs" to "RS Center", "hud" to "Track HUD"),
            AppConfig.getCockpitTheme(ctx)
        ) { sel ->
            AppConfig.setCockpitTheme(ctx, sel)
            clusterView.invalidate()
            rebuildSettingsDrawer()
        }

        // LIVE UI Scale Slider (75% - 125%)
        addLiveSlider(
            label = "UI SCALE (GAUGES & CAR)",
            minVal = 75, maxVal = 125,
            initialVal = (AppConfig.getCockpitUiScale(ctx) * 100f).roundToInt().coerceIn(75, 125),
            unit = "%"
        ) { v ->
            AppConfig.setCockpitUiScale(ctx, v / 100f)
            clusterView.invalidate()
        }

        // LIVE Text Scale Slider (75% - 135%)
        addLiveSlider(
            label = "TEXT SCALE",
            minVal = 75, maxVal = 135,
            initialVal = (AppConfig.getCockpitTextScale(ctx) * 100f).roundToInt().coerceIn(75, 135),
            unit = "%"
        ) { v ->
            AppConfig.setCockpitTextScale(ctx, v / 100f)
            clusterView.invalidate()
        }

        addSectionLabel("ACCENT COLOR")
        addChipRow(
            listOf(
                "cyan" to "Ice Cyan",
                "amgred" to "GT Red",
                "nblue" to "N-Blue",
                "amber" to "Lambo Gold",
                "acid" to "Track Green"
            ),
            AppConfig.getCockpitAccent(ctx)
        ) { sel ->
            AppConfig.setCockpitAccent(ctx, sel)
            clusterView.invalidate()
            rebuildSettingsDrawer()
        }

        addSectionLabel("CENTER STAGE")
        addChipRow(
            listOf("car3d" to "3D Elite i20", "nav" to "Nav & Trip", "gforce" to "G-Force", "cng" to "CNG & Fuel", "media" to "Media"),
            AppConfig.getCockpitMidWidget(ctx)
        ) { sel ->
            AppConfig.setCockpitMidWidget(ctx, sel)
            clusterView.invalidate()
            rebuildSettingsDrawer()
        }

        addSectionLabel("SHIFT-LIGHT RPM")
        addChipRow(
            listOf("4500" to "4.5k", "5000" to "5.0k", "5500" to "5.5k", "6000" to "6.0k", "6500" to "6.5k"),
            AppConfig.getCockpitShiftRpm(ctx).toString()
        ) { sel ->
            AppConfig.setCockpitShiftRpm(ctx, sel.toIntOrNull() ?: 5500)
            clusterView.invalidate()
            rebuildSettingsDrawer()
        }

        val flashRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        val flashLbl = TextView(ctx).apply {
            text = "Redline Shift Flash"
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        val flashSw = Switch(ctx).apply {
            isChecked = AppConfig.isCockpitRedlineFlash(ctx)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setCockpitRedlineFlash(ctx, checked)
                clusterView.invalidate()
            }
        }
        flashRow.addView(flashLbl, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        flashRow.addView(flashSw)
        settingsDrawerCard.addView(flashRow)

        addSectionLabel("OBD-II TELEMETRY")
        val obdBtn = TextView(ctx).apply {
            text = if (obdConnected) "OBD-II Live ($obdDeviceName) • Manage" else "Connect Bluetooth ELM327 OBD-II"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = pillBg(
                if (obdConnected) Color.parseColor("#0F3D2E") else Color.parseColor("#1D4ED8"),
                if (obdConnected) Color.parseColor("#10B981") else Color.parseColor("#3B82F6"),
                dp(12)
            )
            setOnClickListener {
                toggleSettingsDrawer(false)
                onConnectObdClick()
            }
        }
        settingsDrawerCard.addView(obdBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
    }

    private fun addLiveSlider(
        label: String, minVal: Int, maxVal: Int, initialVal: Int, unit: String,
        onLiveChange: (Int) -> Unit
    ) {
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(2))
        }
        val lblTv = TextView(ctx).apply {
            text = label
            textSize = 10f
            typeface = Typeface.create("sans-serif-bold", Typeface.BOLD)
            letterSpacing = 0.14f
            setTextColor(Color.parseColor("#64748B"))
        }
        val valTv = TextView(ctx).apply {
            text = "$initialVal$unit"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColorInt())
        }
        header.addView(lblTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(valTv)
        settingsDrawerCard.addView(header)

        val sb = SeekBar(ctx).apply {
            max = maxVal - minVal
            progress = (initialVal - minVal).coerceIn(0, maxVal - minVal)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = minVal + progress
                    valTv.text = "$v$unit"
                    if (fromUser) onLiveChange(v)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        settingsDrawerCard.addView(sb, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun addSectionLabel(text: String) {
        val tv = TextView(ctx).apply {
            this.text = text
            textSize = 10f
            typeface = Typeface.create("sans-serif-bold", Typeface.BOLD)
            letterSpacing = 0.14f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, dp(11), 0, dp(5))
        }
        settingsDrawerCard.addView(tv)
    }

    private fun addChipRow(options: List<Pair<String, String>>, activeKey: String, onSelect: (String) -> Unit) {
        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var row: LinearLayout? = null
        options.forEachIndexed { idx, (key, label) ->
            if (idx % 3 == 0) {
                row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 0, 0, dp(5))
                }
                wrap.addView(row)
            }
            val selected = (key == activeKey)
            val chip = TextView(ctx).apply {
                text = label
                textSize = 11f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                gravity = Gravity.CENTER
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
                setPadding(dp(7), dp(6), dp(7), dp(6))
                background = pillBg(
                    if (selected) Color.parseColor("#162842") else Color.parseColor("#0F1725"),
                    if (selected) accentColorInt() else Color.parseColor("#202E44"),
                    dp(9)
                )
                setOnClickListener { onSelect(key) }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx % 3 != 2) marginEnd = dp(5)
            }
            row?.addView(chip, lp)
        }
        settingsDrawerCard.addView(wrap)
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
        gForceLat = (gForce * 0.45f).coerceIn(-1.2f, 1.2f)
        speedLimitKmh = speedLimit
        if (navHintText.isNotBlank()) navHint = navHintText
        if (mediaTitle.isNotBlank()) nowPlayingTitle = mediaTitle
        headlightsBeamLevel = AppConfig.getEffectiveHeadlightBeam(ctx)

        clockLabel.text = clockFmt.format(Date())
        (statusDot.background as? GradientDrawable)?.setColor(
            if (obdConnected) Color.parseColor("#10B981") else accentColorInt()
        )
        statusLabel.text = if (obdConnected) "OBD-II • $obdDeviceName" else "GPS Mode • OBD-II"
        clusterView.invalidate()
    }

    private fun estimateGear(speedKmh: Float): String = when {
        speedKmh < 2f -> "N"
        speedKmh < 22f -> "1"
        speedKmh < 44f -> "2"
        speedKmh < 70f -> "3"
        speedKmh < 102f -> "4"
        else -> "5"
    }

    private fun accentColorInt(): Int = when (AppConfig.getCockpitAccent(ctx)) {
        "nblue" -> Color.parseColor("#60A5FA")
        "amgred" -> Color.parseColor("#F43F5E")
        "amber" -> Color.parseColor("#F59E0B")
        "acid" -> Color.parseColor("#22C55E")
        else -> Color.parseColor("#38BDF8")
    }

    private fun pillBg(fill: Int, stroke: Int, radiusPx: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1), stroke)
        cornerRadius = radiusPx.toFloat()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    // =========================================================================
    // AGGRESSIVE SPORT COCKPIT RENDERER + SWIPEABLE 360° 3D SILVER ELITE i20
    // =========================================================================
    private inner class SportCockpitCanvasView(context: Context) : View(context) {
        private var animSpeed = 0f
        private var animRpm = 800f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val rectF = RectF()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.x
                    isDraggingCar = true
                    carYawVelocity = 0f
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isDraggingCar) {
                        val dx = event.x - lastTouchX
                        lastTouchX = event.x
                        carYawDeg = (carYawDeg + dx * 0.55f) % 360f
                        carYawVelocity = dx * 0.35f
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDraggingCar = false
                    postInvalidateOnAnimation()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w < 100f || h < 100f) return

            animSpeed += (targetSpeed - animSpeed) * 0.22f
            animRpm += (targetRpm - animRpm) * 0.22f
            if (!isDraggingCar && abs(carYawVelocity) > 0.08f) {
                carYawDeg = (carYawDeg + carYawVelocity) % 360f
                carYawVelocity *= 0.92f
            }

            val accent = accentColorInt()
            val theme = AppConfig.getCockpitTheme(ctx)
            val uiScale = AppConfig.getCockpitUiScale(ctx).coerceIn(0.75f, 1.25f)
            val txtScale = AppConfig.getCockpitTextScale(ctx).coerceIn(0.75f, 1.35f)
            val shiftRpm = AppConfig.getCockpitShiftRpm(ctx).toFloat()
            val redlineFlash = AppConfig.isCockpitRedlineFlash(ctx) && animRpm >= shiftRpm
            val rpmHeat = ((animRpm - 1800f) / 4800f).coerceIn(0f, 1f)

            // 1. Aggressive Motorsport Backdrop with RPM-Reactive Ambient Glow
            val glowCol = when {
                redlineFlash -> Color.parseColor("#3B0A14")
                rpmHeat > 0.6f -> Color.parseColor("#28130B")
                else -> Color.parseColor("#0D182B")
            }
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                w * 0.5f, h * 0.45f, w * 0.65f,
                intArrayOf(glowCol, Color.parseColor("#060A13"), Color.parseColor("#020408")),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null

            // Subtle carbon-diagonal racing mesh texture
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.parseColor("#0DFFFFFF")
            val step = dp(26).toFloat()
            var x = -h
            while (x < w + h) {
                canvas.drawLine(x, 0f, x + h * 0.5f, h, paint)
                x += step
            }

            // 2. Top F1 / GT3 Segmented LED Shift-Light Bar
            drawTopShiftLedBar(canvas, w, dp(48).toFloat(), accent, shiftRpm, redlineFlash)

            when (theme) {
                "audirs" -> drawAudiRsLayout(canvas, w, h, uiScale, txtScale, accent, redlineFlash)
                "hud" -> drawMinimalHudLayout(canvas, w, h, uiScale, txtScale, accent, redlineFlash)
                else -> drawSportDualLayout(canvas, w, h, uiScale, txtScale, accent, redlineFlash)
            }

            drawBottomTelemetryStrip(canvas, w, h, txtScale, accent)

            if (abs(targetSpeed - animSpeed) > 0.15f || abs(targetRpm - animRpm) > 8f || abs(carYawVelocity) > 0.08f || redlineFlash) {
                postInvalidateOnAnimation()
            }
        }

        private fun drawTopShiftLedBar(
            canvas: Canvas, w: Float, y: Float, accent: Int, shiftRpm: Float, redlineFlash: Boolean
        ) {
            val barW = w * 0.42f
            val startX = (w - barW) * 0.5f
            val leds = 20
            val gap = dp(4).toFloat()
            val ledW = (barW - gap * (leds - 1)) / leds
            val ledH = dp(6).toFloat()
            val litCount = ((animRpm / shiftRpm) * leds).roundToInt().coerceIn(1, leds)
            paint.style = Paint.Style.FILL
            for (i in 0 until leds) {
                val f = i.toFloat() / leds
                val on = (i < litCount) || redlineFlash
                paint.color = when {
                    !on -> Color.parseColor("#131D2E")
                    redlineFlash -> Color.parseColor("#FF2E4C")
                    f > 0.78f -> Color.parseColor("#EF4444")
                    f > 0.58f -> Color.parseColor("#F59E0B")
                    f > 0.35f -> Color.parseColor("#10B981")
                    else -> accent
                }
                val lx = startX + i * (ledW + gap)
                canvas.drawRoundRect(lx, y, lx + ledW, y + ledH, dp(2).toFloat(), dp(2).toFloat(), paint)
            }
        }

        // ---------------------------------------------------------------------
        // INTERACTIVE 360° SWIPEABLE 3D SILVER ELITE i20 ON HOLOGRAPHIC TURNTABLE
        // ---------------------------------------------------------------------
        private fun drawInteractiveSilverI20Stage(
            canvas: Canvas, cx: Float, cy: Float, boxW: Float, boxH: Float,
            uiScale: Float, accent: Int
        ) {
            val hlOn = headlightsBeamLevel > 0

            // Glowing Holographic Turntable Rings
            val ringW = boxW * 0.46f
            val ringH = boxH * 0.17f
            val ringCy = cy + boxH * 0.16f

            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, ringCy, ringW * 1.15f,
                intArrayOf(
                    if (hlOn) Color.parseColor("#28FEF08A") else ((accent and 0x00FFFFFF) or 0x26000000),
                    Color.TRANSPARENT
                ),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawOval(cx - ringW * 1.1f, ringCy - ringH * 1.2f, cx + ringW * 1.1f, ringCy + ringH * 1.2f, paint)
            paint.shader = null

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2).toFloat()
            paint.color = (accent and 0x00FFFFFF) or 0x77000000
            canvas.drawOval(cx - ringW, ringCy - ringH, cx + ringW, ringCy + ringH, paint)
            paint.strokeWidth = dp(1).toFloat()
            paint.color = (accent and 0x00FFFFFF) or 0x33000000
            canvas.drawOval(cx - ringW * 0.72f, ringCy - ringH * 0.72f, cx + ringW * 0.72f, ringCy + ringH * 0.72f, paint)

            // User's real GLB-faithful Silver 2015 Hyundai Elite i20 with 360° swipe yaw & volumetric 3D headlights!
            val mesh = CarAvatarRenderer.getMesh(ctx, CarAvatarStyle.HYUNDAI_I20)
            val scalePx = (min(boxW * 0.34f, boxH * 0.42f) * uiScale).coerceIn(dp(30).toFloat(), dp(96).toFloat())
            CarAvatarRenderer.drawMesh3D(
                canvas = canvas,
                mesh = mesh,
                paintColor = CarPaintColor.STOCK_ORIGINAL,
                centerX = cx,
                centerY = cy + boxH * 0.04f,
                scalePx = scalePx,
                camPos = CarAvatarRenderer.Vec3(0f, 3.2f, 9.2f),
                camTarget = CarAvatarRenderer.Vec3(0f, 0.48f, 0.0f),
                yawDeg = carYawDeg,
                pitchDeg = 0f,
                rollDeg = 0f,
                isNight = true,
                isBraking = false,
                drawHeadlightBeams = hlOn,
                focalMult = 4.6f,
                headlightBeamLevel = headlightsBeamLevel
            )
        }

        // ---------------------------------------------------------------------
        // THEME 1: AGGRESSIVE SPORT DUAL (Italic Racing Dials + 360° i20 Stage)
        // ---------------------------------------------------------------------
        private fun drawSportDualLayout(
            canvas: Canvas, w: Float, h: Float, uiScale: Float, txtScale: Float,
            accent: Int, redlineFlash: Boolean
        ) {
            val cy = h * 0.51f
            val r = (min(h * 0.285f, w * 0.160f) * uiScale).coerceIn(dp(64).toFloat(), h * 0.34f)
            val leftCx = w * 0.205f
            val rightCx = w * 0.795f

            drawMotorsportGauge(
                canvas, leftCx, cy, r, txtScale,
                value = animSpeed, maxVal = 200f, redZoneStart = 150f,
                majorStep = 20, minorDivs = 4, labelDiv = 1f,
                mainText = animSpeed.roundToInt().toString(),
                unitText = "KM/H  •  G${estimateGear(animSpeed)}",
                subText = "LIMIT $speedLimitKmh  •  MAX $peakSpeed",
                accent = accent,
                isWarning = animSpeed > speedLimitKmh + 5
            )

            drawMotorsportGauge(
                canvas, rightCx, cy, r, txtScale,
                value = animRpm, maxVal = 8000f, redZoneStart = 6000f,
                majorStep = 1000, minorDivs = 4, labelDiv = 1000f,
                mainText = String.format(Locale.US, "%.1f", animRpm / 1000f),
                unitText = "x1000 RPM",
                subText = if (redlineFlash) "SHIFT NOW!" else if (obdConnected) "OBD-II LIVE" else "ESTIMATED RPM",
                accent = if (redlineFlash) Color.parseColor("#FF2E4C") else Color.parseColor("#10B981"),
                isWarning = redlineFlash
            )

            val midW = (rightCx - leftCx - r * 2.12f).coerceAtLeast(dp(190).toFloat())
            val midH = (h * 0.58f).coerceAtLeast(dp(185).toFloat())
            drawCenterMidPanel(canvas, w * 0.5f, cy, midW, midH, uiScale, txtScale, accent)
        }

        // ---------------------------------------------------------------------
        // THEME 2: RS CENTER DIAL + 360° SILVER i20 RIGHT WING
        // ---------------------------------------------------------------------
        private fun drawAudiRsLayout(
            canvas: Canvas, w: Float, h: Float, uiScale: Float, txtScale: Float,
            accent: Int, redlineFlash: Boolean
        ) {
            val cy = h * 0.51f
            val r = (min(h * 0.325f, w * 0.185f) * uiScale).coerceIn(dp(74).toFloat(), h * 0.35f)
            val cx = w * 0.50f

            drawMotorsportGauge(
                canvas, cx, cy, r, txtScale,
                value = animRpm, maxVal = 8000f, redZoneStart = 6000f,
                majorStep = 1000, minorDivs = 5, labelDiv = 1000f,
                mainText = animSpeed.roundToInt().toString(),
                unitText = "KM/H  •  GEAR ${estimateGear(animSpeed)}",
                subText = if (redlineFlash) "SHIFT NOW!" else "RS SPORT  •  ${String.format(Locale.US, "%.1fk", animRpm / 1000f)}",
                accent = if (redlineFlash) Color.parseColor("#FF2E4C") else accent,
                isWarning = redlineFlash
            )

            val wingXLeft = w * 0.17f
            val podR = (min(r * 0.35f, dp(48).toFloat()) * uiScale).coerceIn(dp(28).toFloat(), dp(56).toFloat())
            drawWingHeader(canvas, wingXLeft, cy - r * 0.84f, "ENGINE TELEMETRY", accent, txtScale)
            drawMiniPod(
                canvas, wingXLeft - podR * 1.25f, cy - dp(10), podR, txtScale,
                (engineLoadPct ?: (animRpm / 80f).roundToInt()).coerceIn(0, 100).toFloat(), 100f,
                "${engineLoadPct ?: "--"}%", "LOAD", accent
            )
            drawMiniPod(
                canvas, wingXLeft + podR * 1.25f, cy - dp(10), podR, txtScale,
                (throttlePct ?: (animSpeed / 2f).roundToInt()).coerceIn(0, 100).toFloat(), 100f,
                "${throttlePct ?: "--"}%", "THROTTLE", Color.parseColor("#10B981")
            )
            drawMiniBar(
                canvas, wingXLeft - podR * 2.1f, cy + podR * 1.50f, podR * 4.2f, txtScale,
                "COOLANT", coolantC?.let { "$it°C" } ?: "--°C",
                ((coolantC ?: 88) / 120f).coerceIn(0f, 1f),
                if ((coolantC ?: 88) > 102) Color.parseColor("#EF4444") else accent
            )

            val wingXRight = w * 0.83f
            drawWingHeader(canvas, wingXRight, cy - r * 0.84f, "ELITE i20 • 360°", accent, txtScale)
            drawInteractiveSilverI20Stage(canvas, wingXRight, cy - dp(12), w * 0.25f, r * 1.15f, uiScale, accent)
            val hlTxt = if (headlightsBeamLevel >= 2) "HIGH BEAM ON" else if (headlightsBeamLevel == 1) "HEADLIGHTS ON" else "SWIPE TO ROTATE"
            textPaint.color = if (headlightsBeamLevel > 0) Color.parseColor("#FDE047") else Color.parseColor("#64748B")
            textPaint.textSize = dp(9.5f.toInt()) * txtScale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(hlTxt, wingXRight, cy + podR * 0.98f, textPaint)

            drawMiniBar(
                canvas, wingXRight - podR * 2.1f, cy + podR * 1.50f, podR * 4.2f, txtScale,
                "CNG RANGE", "~$cngRemainKm km",
                (cngRemainKm / 220f).coerceIn(0f, 1f),
                if (cngRemainKm < 35) Color.parseColor("#F59E0B") else Color.parseColor("#10B981")
            )
        }

        // ---------------------------------------------------------------------
        // THEME 3: TRACK HUD
        // ---------------------------------------------------------------------
        private fun drawMinimalHudLayout(
            canvas: Canvas, w: Float, h: Float, uiScale: Float, txtScale: Float,
            accent: Int, redlineFlash: Boolean
        ) {
            textPaint.textSkewX = -0.14f
            textPaint.color = if (animSpeed > speedLimitKmh + 5) Color.parseColor("#F59E0B") else Color.WHITE
            textPaint.textSize = (min(h * 0.30f, dp(142).toFloat()) * txtScale).coerceIn(dp(68).toFloat(), h * 0.38f)
            textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            canvas.drawText(animSpeed.roundToInt().toString(), w * 0.5f, h * 0.58f, textPaint)
            textPaint.textSkewX = 0f

            textPaint.color = accent
            textPaint.textSize = dp(16).toFloat() * txtScale
            textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            canvas.drawText("KM/H  •  GEAR ${estimateGear(animSpeed)}  •  ${String.format(Locale.US, "%.1f", animRpm / 1000f)}k RPM", w * 0.5f, h * 0.68f, textPaint)
        }

        // ---------------------------------------------------------------------
        // AGGRESSIVE MOTORSPORT DIAL (Beveled Ring + Italic Numerals + Needle Glow Trail)
        // ---------------------------------------------------------------------
        private fun drawMotorsportGauge(
            canvas: Canvas, cx: Float, cy: Float, radius: Float, txtScale: Float,
            value: Float, maxVal: Float, redZoneStart: Float,
            majorStep: Int, minorDivs: Int, labelDiv: Float,
            mainText: String, unitText: String, subText: String,
            accent: Int, isWarning: Boolean
        ) {
            val startAngle = 135f
            val sweepTotal = 270f

            // Multi-layered metallic recessed sports dial
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, cy, radius * 1.08f,
                intArrayOf(Color.parseColor("#101A2C"), Color.parseColor("#070C15"), Color.parseColor("#020408")),
                floatArrayOf(0f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 1.06f, paint)
            paint.shader = null

            // Outer sport metallic bevel
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2).toFloat()
            paint.shader = LinearGradient(
                cx - radius, cy - radius, cx + radius, cy + radius,
                intArrayOf(Color.parseColor("#64748B"), Color.parseColor("#1E293B"), (accent and 0x00FFFFFF) or 0x88000000.toInt()),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 1.06f, paint)
            paint.shader = null

            // Recessed track + redline
            val arcStroke = (radius * 0.082f).coerceIn(dp(6).toFloat(), dp(12).toFloat())
            rectF.set(cx - radius, cy - radius, cx + radius, cy + radius)
            paint.strokeWidth = arcStroke
            paint.strokeCap = Paint.Cap.BUTT
            paint.color = Color.parseColor("#142034")
            canvas.drawArc(rectF, startAngle, sweepTotal, false, paint)

            val redFrac = (redZoneStart / maxVal).coerceIn(0f, 1f)
            paint.color = Color.parseColor("#66F43F5E")
            canvas.drawArc(rectF, startAngle + sweepTotal * redFrac, sweepTotal * (1f - redFrac), false, paint)

            // Luminous active sweep + dynamic trailing energy glow
            val valFrac = (value / maxVal).coerceIn(0f, 1f)
            if (valFrac > 0.005f) {
                paint.strokeWidth = arcStroke * 1.9f
                paint.color = (accent and 0x00FFFFFF) or 0x30000000
                canvas.drawArc(rectF, startAngle, sweepTotal * valFrac, false, paint)

                paint.strokeWidth = arcStroke
                paint.color = if (isWarning) Color.parseColor("#FF2E4C") else accent
                canvas.drawArc(rectF, startAngle, sweepTotal * valFrac, false, paint)
            }

            // Sharp motorsport ticks & italic numerals
            val totalMajors = (maxVal / majorStep).roundToInt()
            val totalMinors = totalMajors * minorDivs
            for (i in 0..totalMinors) {
                val frac = i.toFloat() / totalMinors
                val rad = Math.toRadians((startAngle + frac * sweepTotal).toDouble())
                val isMajor = (i % minorDivs == 0)
                val inRed = (frac * maxVal) >= redZoneStart

                val outerR = radius - arcStroke * 0.65f
                val innerR = outerR - if (isMajor) radius * 0.115f else radius * 0.052f

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = if (isMajor) dp(2).toFloat() else dp(1).toFloat()
                paint.color = when {
                    inRed -> Color.parseColor("#FB7185")
                    isMajor -> Color.parseColor("#E2E8F0")
                    else -> Color.parseColor("#334155")
                }
                canvas.drawLine(
                    cx + cos(rad).toFloat() * innerR, cy + sin(rad).toFloat() * innerR,
                    cx + cos(rad).toFloat() * outerR, cy + sin(rad).toFloat() * outerR,
                    paint
                )

                if (isMajor) {
                    val numR = innerR - radius * 0.145f
                    textPaint.textSkewX = -0.12f
                    textPaint.textSize = (radius * 0.112f * txtScale).coerceIn(dp(9).toFloat(), dp(16).toFloat())
                    textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
                    textPaint.color = if (inRed) Color.parseColor("#FB7185") else Color.parseColor("#94A3B8")
                    canvas.drawText(
                        ((frac * maxVal) / labelDiv).roundToInt().toString(),
                        cx + cos(rad).toFloat() * numR,
                        cy + sin(rad).toFloat() * numR + dp(4),
                        textPaint
                    )
                    textPaint.textSkewX = 0f
                }
            }

            // Aggressive Crimson/White Glowing Racing Needle
            val needleRad = Math.toRadians((startAngle + valFrac * sweepTotal).toDouble())
            val nOuter = radius - arcStroke * 0.12f
            val nInner = radius * 0.56f
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = dp(5).toFloat()
            paint.color = (accent and 0x00FFFFFF) or 0x44000000
            canvas.drawLine(
                cx + cos(needleRad).toFloat() * nInner, cy + sin(needleRad).toFloat() * nInner,
                cx + cos(needleRad).toFloat() * nOuter, cy + sin(needleRad).toFloat() * nOuter,
                paint
            )
            paint.strokeWidth = dp(2.5f.toInt().coerceAtLeast(2)).toFloat()
            paint.color = if (isWarning) Color.parseColor("#FF2E4C") else Color.WHITE
            canvas.drawLine(
                cx + cos(needleRad).toFloat() * nInner, cy + sin(needleRad).toFloat() * nInner,
                cx + cos(needleRad).toFloat() * nOuter, cy + sin(needleRad).toFloat() * nOuter,
                paint
            )

            // Italic Bold Motorsport Center Readout
            textPaint.textSkewX = -0.14f
            textPaint.color = Color.WHITE
            textPaint.textSize = (radius * 0.42f * txtScale).coerceIn(dp(24).toFloat(), dp(62).toFloat())
            textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            canvas.drawText(mainText, cx, cy + radius * 0.11f, textPaint)
            textPaint.textSkewX = 0f

            textPaint.color = accent
            textPaint.textSize = (radius * 0.105f * txtScale).coerceIn(dp(9).toFloat(), dp(15).toFloat())
            textPaint.typeface = Typeface.create("sans-serif-bold", Typeface.BOLD)
            canvas.drawText(unitText, cx, cy + radius * 0.29f, textPaint)

            textPaint.color = if (isWarning) Color.parseColor("#FB7185") else Color.parseColor("#94A3B8")
            textPaint.textSize = (radius * 0.092f * txtScale).coerceIn(dp(8).toFloat(), dp(13).toFloat())
            canvas.drawText(subText, cx, cy + radius * 0.78f, textPaint)
        }

        private fun drawCenterMidPanel(
            canvas: Canvas, cx: Float, cy: Float, midW: Float, midH: Float,
            uiScale: Float, txtScale: Float, accent: Int
        ) {
            val left = cx - midW * 0.5f
            val right = cx + midW * 0.5f
            val top = cy - midH * 0.5f
            val bottom = cy + midH * 0.5f

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#B0070D17")
            canvas.drawRoundRect(left, top, right, bottom, dp(14).toFloat(), dp(14).toFloat(), paint)

            // Aggressive corner accent brackets
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2).toFloat()
            paint.color = accent
            val bLen = dp(18).toFloat()
            canvas.drawLine(left + dp(8), top, left + dp(8) + bLen, top, paint)
            canvas.drawLine(right - dp(8) - bLen, top, right - dp(8), top, paint)
            canvas.drawLine(left + dp(8), bottom, left + dp(8) + bLen, bottom, paint)
            canvas.drawLine(right - dp(8) - bLen, bottom, right - dp(8), bottom, paint)

            when (AppConfig.getCockpitMidWidget(ctx)) {
                "gforce" -> {
                    drawWingHeader(canvas, cx, top + dp(20), "G-FORCE RADAR", accent, txtScale)
                    val gr = min(midW, midH) * 0.27f * uiScale.coerceAtMost(1.1f)
                    val gcy = cy + dp(4)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp(1).toFloat()
                    paint.color = Color.parseColor("#24334A")
                    canvas.drawCircle(cx, gcy, gr, paint)
                    canvas.drawCircle(cx, gcy, gr * 0.5f, paint)
                    canvas.drawLine(cx - gr, gcy, cx + gr, gcy, paint)
                    canvas.drawLine(cx, gcy - gr, cx, gcy + gr, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = accent
                    canvas.drawCircle(cx + gForceLat.coerceIn(-1f, 1f) * gr * 0.8f, gcy - gForceVal.coerceIn(-1f, 1f) * gr * 0.8f, dp(5).toFloat(), paint)
                    textPaint.color = Color.WHITE
                    textPaint.textSize = dp(13).toFloat() * txtScale
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    canvas.drawText(String.format(Locale.US, "%.2f G", abs(gForceVal)), cx, bottom - dp(16), textPaint)
                }
                "cng" -> {
                    drawWingHeader(canvas, cx, top + dp(20), "CNG & FUEL", accent, txtScale)
                    textPaint.color = Color.parseColor("#10B981")
                    textPaint.textSize = dp(28).toFloat() * txtScale
                    textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
                    canvas.drawText("~$cngRemainKm", cx, cy - dp(4), textPaint)
                    textPaint.color = Color.parseColor("#94A3B8")
                    textPaint.textSize = dp(10.5f.toInt()).toFloat() * txtScale
                    canvas.drawText("KM REMAINING", cx, cy + dp(14), textPaint)
                    drawMiniBar(
                        canvas, left + dp(18), cy + dp(36), midW - dp(36), txtScale,
                        "TANK LEVEL", "${((cngRemainKm / 200f) * 100).roundToInt().coerceIn(0, 100)}%",
                        (cngRemainKm / 200f).coerceIn(0f, 1f),
                        if (cngRemainKm < 35) Color.parseColor("#F59E0B") else Color.parseColor("#10B981")
                    )
                }
                "media" -> {
                    drawWingHeader(canvas, cx, top + dp(20), "NOW PLAYING", accent, txtScale)
                    textPaint.color = Color.WHITE
                    textPaint.textSize = dp(13).toFloat() * txtScale
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    canvas.drawText(nowPlayingTitle.ifBlank { "No Active Media" }.take(22), cx, cy - dp(4), textPaint)
                }
                "nav" -> {
                    drawWingHeader(canvas, cx, top + dp(20), "DRIVE ASSIST", accent, txtScale)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp(3).toFloat()
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.color = accent
                    val ay = cy - dp(20)
                    canvas.drawLine(cx, ay - dp(14), cx, ay + dp(14), paint)
                    canvas.drawLine(cx - dp(10), ay - dp(4), cx, ay - dp(14), paint)
                    canvas.drawLine(cx + dp(10), ay - dp(4), cx, ay - dp(14), paint)
                    textPaint.color = Color.WHITE
                    textPaint.textSize = dp(13).toFloat() * txtScale
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    canvas.drawText(navHint.ifBlank { "Ready to Navigate" }.take(22), cx, cy + dp(14), textPaint)
                    textPaint.color = Color.parseColor("#94A3B8")
                    textPaint.textSize = dp(11).toFloat() * txtScale
                    canvas.drawText(String.format(Locale.US, "TRIP %.1f km • CNG ~%d km", tripKm, cngRemainKm), cx, bottom - dp(16), textPaint)
                }
                else -> {
                    // DEFAULT: Interactive 360° Swipeable 3D Silver Hyundai Elite i20!
                    drawWingHeader(canvas, cx, top + dp(19), "ELITE i20 • 360° STAGE", accent, txtScale)
                    drawInteractiveSilverI20Stage(canvas, cx, cy - dp(6), midW * 0.94f, midH * 0.68f, uiScale, accent)

                    val hlLabel = when {
                        headlightsBeamLevel >= 2 -> "HIGH BEAM ACTIVE"
                        headlightsBeamLevel == 1 -> "HEADLIGHTS ACTIVE"
                        else -> "⟷ SWIPE CAR TO ROTATE"
                    }
                    textPaint.color = if (headlightsBeamLevel > 0) Color.parseColor("#FDE047") else Color.parseColor("#64748B")
                    textPaint.textSize = dp(10).toFloat() * txtScale
                    textPaint.typeface = Typeface.DEFAULT_BOLD
                    canvas.drawText(hlLabel, cx, bottom - dp(28), textPaint)

                    textPaint.color = Color.parseColor("#94A3B8")
                    textPaint.textSize = dp(10.5f.toInt()).toFloat() * txtScale
                    textPaint.typeface = Typeface.DEFAULT
                    canvas.drawText(
                        String.format(Locale.US, "TRIP %.1f km  •  CNG ~%d km", tripKm, cngRemainKm),
                        cx, bottom - dp(12), textPaint
                    )
                }
            }
        }

        private fun drawWingHeader(canvas: Canvas, cx: Float, y: Float, label: String, accent: Int, txtScale: Float) {
            textPaint.color = accent
            textPaint.textSize = (dp(9.5f.toInt()) * txtScale).coerceIn(dp(8).toFloat(), dp(14).toFloat())
            textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            textPaint.letterSpacing = 0.16f
            canvas.drawText(label, cx, y, textPaint)
            textPaint.letterSpacing = 0f
        }

        private fun drawMiniPod(
            canvas: Canvas, cx: Float, cy: Float, r: Float, txtScale: Float,
            v: Float, maxV: Float, valTxt: String, lbl: String, col: Int
        ) {
            rectF.set(cx - r, cy - r, cx + r, cy + r)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(5).toFloat()
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.parseColor("#131E30")
            canvas.drawArc(rectF, 135f, 270f, false, paint)
            paint.color = col
            canvas.drawArc(rectF, 135f, 270f * (v / maxV).coerceIn(0f, 1f), false, paint)
            textPaint.color = Color.WHITE
            textPaint.textSize = dp(13).toFloat() * txtScale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(valTxt, cx, cy + dp(4), textPaint)
            textPaint.color = Color.parseColor("#64748B")
            textPaint.textSize = dp(8.5f.toInt().coerceAtLeast(8)).toFloat() * txtScale
            canvas.drawText(lbl, cx, cy + r + dp(11), textPaint)
        }

        private fun drawMiniBar(
            canvas: Canvas, x: Float, y: Float, barW: Float, txtScale: Float,
            label: String, valueText: String, frac: Float, col: Int
        ) {
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = Color.parseColor("#64748B")
            textPaint.textSize = dp(9).toFloat() * txtScale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(label, x, y - dp(6), textPaint)
            textPaint.textAlign = Paint.Align.RIGHT
            textPaint.color = Color.WHITE
            canvas.drawText(valueText, x + barW, y - dp(6), textPaint)
            textPaint.textAlign = Paint.Align.CENTER
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#131E30")
            val bh = dp(5).toFloat()
            canvas.drawRoundRect(x, y, x + barW, y + bh, dp(3).toFloat(), dp(3).toFloat(), paint)
            paint.color = col
            canvas.drawRoundRect(x, y, x + barW * frac.coerceIn(0.04f, 1f), y + bh, dp(3).toFloat(), dp(3).toFloat(), paint)
        }

        private fun drawBottomTelemetryStrip(canvas: Canvas, w: Float, h: Float, txtScale: Float, accent: Int) {
            val stripH = dp(44).toFloat()
            val top = h - stripH - dp(8)
            val left = dp(18).toFloat()
            val right = w - dp(18).toFloat()

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#C8080E18")
            canvas.drawRoundRect(left, top, right, top + stripH, dp(10).toFloat(), dp(10).toFloat(), paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = (accent and 0x00FFFFFF) or 0x44000000
            canvas.drawRoundRect(left, top, right, top + stripH, dp(10).toFloat(), dp(10).toFloat(), paint)

            val items = listOf(
                "COOLANT" to (coolantC?.let { "$it°C" } ?: "--"),
                "LOAD" to (engineLoadPct?.let { "$it%" } ?: "--"),
                "THROTTLE" to (throttlePct?.let { "$it%" } ?: "--"),
                "BATTERY" to (batteryV?.let { String.format(Locale.US, "%.1fV", it) } ?: "--"),
                "CNG RANGE" to "~$cngRemainKm km",
                "G-FORCE" to String.format(Locale.US, "%.2f G", abs(gForceVal))
            )
            val cellW = (right - left) / items.size
            items.forEachIndexed { idx, (lbl, vStr) ->
                val cx = left + cellW * (idx + 0.5f)
                if (idx > 0) {
                    paint.style = Paint.Style.STROKE
                    paint.color = Color.parseColor("#182438")
                    canvas.drawLine(left + cellW * idx, top + dp(9), left + cellW * idx, top + stripH - dp(9), paint)
                }
                textPaint.color = Color.parseColor("#64748B")
                textPaint.textSize = (dp(8.5f.toInt().coerceAtLeast(8)) * txtScale).coerceIn(dp(7).toFloat(), dp(12).toFloat())
                textPaint.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText(lbl, cx, top + dp(15), textPaint)

                textPaint.color = if (lbl == "CNG RANGE" && cngRemainKm < 35) Color.parseColor("#F59E0B") else Color.WHITE
                textPaint.textSize = (dp(12.5f.toInt()) * txtScale).coerceIn(dp(10).toFloat(), dp(17).toFloat())
                textPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
                canvas.drawText(vStr, cx, top + dp(33), textPaint)
            }
        }
    }
}
