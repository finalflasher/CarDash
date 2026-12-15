package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class SpeedometerClusterOverlay(
    ctx: Context,
    private val onConnectObdClick: () -> Unit,
    private val onCloseClick: () -> Unit
) : FrameLayout(ctx) {

    private var gpsSpeedKmh: Float = 0f
    private var speedLimitKmh: Int = 60
    private var tripKm: Double = 0.0
    private var cngRemKm: Int = 180
    private var mcuVoltageV: Float = 0f
    private var cpuTempC: Float = 0f
    private var gForce: Float = 0f
    private var obd: ClusterObdData = ClusterObdData()

    private val gaugeView: ClusterGaugeCanvasView
    private val obdStatusTv: TextView
    private val btnObdConnect: Button
    private val cardValues = LinkedHashMap<String, TextView>()

    init {
        val p = AppConfig.getPalette(ctx)
        setBackgroundColor(if (AppConfig.isNightNow(ctx)) 0xFF060A12.toInt() else 0xFFF1F5F9.toInt())
        isClickable = true
        isFocusable = true

        val mainCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(AppConfig.dp(ctx, 20, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 20, false), AppConfig.dp(ctx, 14, false))
        }

        // Top Bar
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(ctx).apply {
            text = "VEKTOR COCKPIT"
            textSize = AppConfig.sp(ctx, 15f)
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            letterSpacing = 0.14f
            setTextColor(p.primary)
        }
        obdStatusTv = TextView(ctx).apply {
            text = obd.statusText
            textSize = AppConfig.sp(ctx, 12f)
            setTextColor(p.textSecondary)
            setPadding(AppConfig.dp(ctx, 14, false), 0, 0, 0)
        }
        btnObdConnect = Button(ctx).apply {
            text = "Connect OBD-II"
            isAllCaps = false
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            textSize = AppConfig.sp(ctx, 12.5f)
            background = AppConfig.roundedBg(ctx, p.primary, 12)
            setTextColor(p.onPrimary)
            setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 6, false))
            setOnClickListener { onConnectObdClick() }
        }
        val btnClose = Button(ctx).apply {
            text = "✕ Dashboard"
            isAllCaps = false
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            textSize = AppConfig.sp(ctx, 12.5f)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 6, false))
            setOnClickListener { onCloseClick() }
        }
        topBar.addView(titleTv)
        topBar.addView(obdStatusTv, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(btnObdConnect, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        topBar.addView(btnClose)
        mainCol.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // Center Animated Dual-Gauge Canvas
        gaugeView = ClusterGaugeCanvasView(ctx)
        mainCol.addView(gaugeView, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = AppConfig.dp(ctx, 6, false)
            bottomMargin = AppConfig.dp(ctx, 8, false)
        })

        // Bottom 6 Telemetry Cards
        val strip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val metrics = listOf(
            "coolant" to "COOLANT",
            "load" to "ENGINE LOAD",
            "throttle" to "THROTTLE",
            "voltage" to "BATTERY",
            "cng" to "CNG RANGE",
            "gforce" to "G-FORCE"
        )
        metrics.forEachIndexed { idx, (key, label) ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false))
            }
            val lblTv = TextView(ctx).apply {
                text = label
                textSize = AppConfig.sp(ctx, 10f)
                typeface = AppConfig.getTypeface(ctx, extraBold = true)
                setTextColor(p.textSecondary)
                letterSpacing = 0.08f
            }
            val valTv = TextView(ctx).apply {
                text = "--"
                textSize = AppConfig.sp(ctx, 17f)
                typeface = AppConfig.getTypeface(ctx, extraBold = true)
                setTextColor(p.textPrimary)
                setPadding(0, AppConfig.dp(ctx, 2, false), 0, 0)
            }
            cardValues[key] = valTv
            card.addView(lblTv)
            card.addView(valTv)
            strip.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (idx > 0) marginStart = AppConfig.dp(ctx, 8, false)
            })
        }
        mainCol.addView(strip, LinearLayout.LayoutParams(-1, -2))
        addView(mainCol, LayoutParams(-1, -1))
    }

    fun updateLiveTelemetry(
        gpsSpeed: Float,
        limitKmh: Int,
        tripDistKm: Double,
        cngKm: Int,
        volts: Float,
        cpuC: Float,
        g: Float,
        obdData: ClusterObdData
    ) {
        gpsSpeedKmh = gpsSpeed
        speedLimitKmh = limitKmh
        tripKm = tripDistKm
        cngRemKm = cngKm
        mcuVoltageV = volts
        cpuTempC = cpuC
        gForce = g
        obd = obdData

        val effSpeed = if (obd.connected && obd.speedKmh >= 0) obd.speedKmh.toFloat() else gpsSpeedKmh
        val effRpm = if (obd.connected) obd.rpm.toFloat() else (800f + effSpeed * 32f).coerceIn(800f, 5500f)
        gaugeView.setTargets(effSpeed, effRpm, speedLimitKmh, tripKm, obd.connected)

        obdStatusTv.text = obd.statusText
        btnObdConnect.text = if (obd.connected) "OBD Connected ✓" else "Connect OBD-II"

        cardValues["coolant"]?.text = if (obd.connected && obd.coolantC > -100) "${obd.coolantC}°C" else if (cpuTempC > 0f) "${cpuTempC.roundToInt()}°C CPU" else "--"
        cardValues["load"]?.text = if (obd.connected && obd.engineLoadPct >= 0) "${obd.engineLoadPct}%" else "--"
        cardValues["throttle"]?.text = if (obd.connected && obd.throttlePct >= 0) "${obd.throttlePct}%" else "--"
        val effV = if (obd.connected && obd.voltageV > 5f) obd.voltageV else mcuVoltageV
        cardValues["voltage"]?.text = if (effV > 5f) String.format(Locale.US, "%.1f V", effV) else "--"
        cardValues["cng"]?.text = "~${cngRemKm} km"
        cardValues["gforce"]?.text = String.format(Locale.US, "%.2f G", gForce)
    }

    private class ClusterGaugeCanvasView(ctx: Context) : View(ctx) {
        private var targetSpeed = 0f
        private var displaySpeed = 0f
        private var targetRpm = 800f
        private var displayRpm = 800f
        private var limitKmh = 60
        private var tripKm = 0.0
        private var isObdLive = false

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val oval = RectF()

        fun setTargets(speed: Float, rpm: Float, limit: Int, trip: Double, obdLive: Boolean) {
            targetSpeed = speed.coerceIn(0f, 220f)
            targetRpm = rpm.coerceIn(0f, 8000f)
            limitKmh = limit
            tripKm = trip
            isObdLive = obdLive
            postInvalidateOnAnimation()
        }

        @SuppressLint("DrawAllocation")
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w < 40f || h < 40f) return

            // Smooth spring easing
            displaySpeed += (targetSpeed - displaySpeed) * 0.18f
            displayRpm += (targetRpm - displayRpm) * 0.18f
            val needMore = kotlin.math.abs(targetSpeed - displaySpeed) > 0.15f || kotlin.math.abs(targetRpm - displayRpm) > 15f

            val dark = AppConfig.isNightNow(context)
            val p = AppConfig.getPalette(context)
            val radius = minOf(w * 0.21f, h * 0.43f)
            val cy = h * 0.54f
            val leftCx = w * 0.30f
            val rightCx = w * 0.70f

            // Draw Speedometer Gauge (Left)
            drawGauge(
                canvas = canvas,
                cx = leftCx,
                cy = cy,
                r = radius,
                value = displaySpeed,
                maxVal = 200f,
                majorSteps = 10,
                stepLabelMul = 20,
                centerText = "${displaySpeed.roundToInt()}",
                unitText = "km/h",
                footerText = "Trip ${String.format(Locale.US, "%.1f", tripKm)} km • Limit $limitKmh",
                accentColor = if (displaySpeed > limitKmh + 5) 0xFFEF4444.toInt() else p.primary,
                redlineStartFrac = 0.80f,
                dark = dark,
                textPrimary = p.textPrimary,
                textSecondary = p.textSecondary
            )

            // Draw RPM Tachometer Gauge (Right)
            drawGauge(
                canvas = canvas,
                cx = rightCx,
                cy = cy,
                r = radius,
                value = displayRpm,
                maxVal = 8000f,
                majorSteps = 8,
                stepLabelMul = 1,
                centerText = String.format(Locale.US, "%.1f", displayRpm / 1000f),
                unitText = "x1000 RPM",
                footerText = if (isObdLive) "OBD-II Live" else "Est. RPM (No OBD)",
                accentColor = if (displayRpm >= 6200f) 0xFFEF4444.toInt() else 0xFF10B981.toInt(),
                redlineStartFrac = 0.78f,
                dark = dark,
                textPrimary = p.textPrimary,
                textSecondary = p.textSecondary
            )

            if (needMore) postInvalidateOnAnimation()
        }

        private fun drawGauge(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            r: Float,
            value: Float,
            maxVal: Float,
            majorSteps: Int,
            stepLabelMul: Int,
            centerText: String,
            unitText: String,
            footerText: String,
            accentColor: Int,
            redlineStartFrac: Float,
            dark: Boolean,
            textPrimary: Int,
            textSecondary: Int
        ) {
            val startAngle = 135f
            val sweepTotal = 270f
            val strokeW = r * 0.115f
            oval.set(cx - r, cy - r, cx + r, cy + r)

            // Background arc
            trackPaint.strokeWidth = strokeW
            trackPaint.color = if (dark) 0xFF1E293B.toInt() else 0xFFCBD5E1.toInt()
            canvas.drawArc(oval, startAngle, sweepTotal, false, trackPaint)

            // Redline zone
            trackPaint.color = 0x55EF4444
            canvas.drawArc(oval, startAngle + sweepTotal * redlineStartFrac, sweepTotal * (1f - redlineStartFrac), false, trackPaint)

            // Active progress arc
            val frac = (value / maxVal).coerceIn(0f, 1f)
            arcPaint.strokeWidth = strokeW
            arcPaint.color = accentColor
            if (frac > 0.005f) {
                canvas.drawArc(oval, startAngle, sweepTotal * frac, false, arcPaint)
            }

            // Ticks & Numbers
            tickPaint.strokeWidth = 3f
            subPaint.textSize = r * 0.125f
            for (i in 0..majorSteps) {
                val f = i.toFloat() / majorSteps.toFloat()
                val deg = startAngle + sweepTotal * f
                val rad = Math.toRadians(deg.toDouble())
                val innerR = r - strokeW * 0.85f
                val outerR = r + strokeW * 0.15f
                tickPaint.color = if (f >= redlineStartFrac) 0xFFEF4444.toInt() else textSecondary
                canvas.drawLine(
                    cx + (cos(rad) * innerR).toFloat(),
                    cy + (sin(rad) * innerR).toFloat(),
                    cx + (cos(rad) * outerR).toFloat(),
                    cy + (sin(rad) * outerR).toFloat(),
                    tickPaint
                )
                val lblR = r - strokeW * 1.75f
                subPaint.color = if (f >= redlineStartFrac) 0xFFEF4444.toInt() else textSecondary
                canvas.drawText(
                    "${i * stepLabelMul}",
                    cx + (cos(rad) * lblR).toFloat(),
                    cy + (sin(rad) * lblR).toFloat() + subPaint.textSize * 0.35f,
                    subPaint
                )
            }

            // Animated Needle Tip
            val needleDeg = startAngle + sweepTotal * frac
            val nRad = Math.toRadians(needleDeg.toDouble())
            needlePaint.strokeWidth = 5f
            needlePaint.color = accentColor
            canvas.drawLine(
                cx + (cos(nRad) * (r * 0.54f)).toFloat(),
                cy + (sin(nRad) * (r * 0.54f)).toFloat(),
                cx + (cos(nRad) * (r * 0.96f)).toFloat(),
                cy + (sin(nRad) * (r * 0.96f)).toFloat(),
                needlePaint
            )

            // Center Digital Readout
            textPaint.color = textPrimary
            textPaint.textSize = r * 0.44f
            canvas.drawText(centerText, cx, cy + r * 0.12f, textPaint)

            subPaint.color = textSecondary
            subPaint.textSize = r * 0.135f
            canvas.drawText(unitText, cx, cy + r * 0.32f, subPaint)

            subPaint.color = accentColor
            subPaint.textSize = r * 0.12f
            canvas.drawText(footerText, cx, cy + r * 0.84f, subPaint)
        }
    }
}
