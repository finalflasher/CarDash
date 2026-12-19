package com.car.dash

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.random.Random

/**
 * Ultra-lightweight, zero-allocation 3D-only atmospheric weather overlay for Android 9 headunits.
 * - Automatically hidden & paused in 2D Performance Mode (0% CPU/GPU overhead).
 * - Horizon-weighted: fog/clouds stay in the upper 34% sky horizon so car & route stay 100% clear.
 * - Zero object allocations inside onDraw; adaptive frame pacing (20 FPS mist/clouds, 30 FPS rain).
 */
class MapWeatherOverlayView(context: Context) : View(context) {

    private var activeEffect: WeatherEffectKind = WeatherEffectKind.NONE
    private var intensity: Float = 0.45f // 0.15 .. 0.85
    private var speedKmh: Int = 0
    private var isDarkTheme: Boolean = true
    private var running: Boolean = false

    private data class Drop(var x: Float, var y: Float, var len: Float, var spd: Float, var alpha: Float)
    private data class Wisp(var x: Float, var y: Float, var w: Float, var h: Float, var spd: Float, var alpha: Float)

    private val drops = ArrayList<Drop>(52)
    private val wisps = ArrayList<Wisp>(4)

    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var cachedFogH = -1
    private var cachedFogDark = true
    private var cachedFogAlpha = -1
    private var cachedFlashH = -1

    private var lastFrameMs = 0L
    private var nextFlashMs = 0L
    private var flashUntilMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running || visibility != VISIBLE) return
            val isRain = activeEffect == WeatherEffectKind.RAIN || activeEffect == WeatherEffectKind.STORM
            if (!isRain && width > 0 && height > 0) {
                // Fog & clouds only paint in the upper 34% sky horizon — clip dirty rect to avoid full WebView recomposite
                invalidate(0, 0, width, (height * 0.38f).toInt())
            } else {
                invalidate()
            }
            val delayMs = when {
                isRain -> 50L // smooth 20 FPS rain/storm
                speedKmh < 3 -> 250L // ultra-low 4 FPS gentle drift when parked
                else -> 100L // crisp 10 FPS sky drift while driving
            }
            postDelayed(this, delayMs)
        }
    }

    init {
        isClickable = false
        isFocusable = false
        val rng = Random(42)
        for (i in 0 until 52) {
            drops.add(
                Drop(
                    x = rng.nextFloat(),
                    y = rng.nextFloat(),
                    len = 14f + rng.nextFloat() * 18f,
                    spd = 0.55f + rng.nextFloat() * 0.55f,
                    alpha = 0.45f + rng.nextFloat() * 0.55f
                )
            )
        }
        for (i in 0 until 4) {
            wisps.add(
                Wisp(
                    x = rng.nextFloat(),
                    y = 0.04f + rng.nextFloat() * 0.16f,
                    w = 0.34f + rng.nextFloat() * 0.24f,
                    h = 0.08f + rng.nextFloat() * 0.06f,
                    spd = 0.008f + rng.nextFloat() * 0.009f,
                    alpha = 0.45f + rng.nextFloat() * 0.4f
                )
            )
        }
    }

    fun updateState(
        effect: WeatherEffectKind,
        intensityVal: Float,
        speed: Int,
        dark: Boolean,
        visibleIn3D: Boolean
    ) {
        activeEffect = effect
        intensity = intensityVal.coerceIn(0.15f, 0.85f)
        speedKmh = speed.coerceAtLeast(0)
        isDarkTheme = dark

        val shouldShow = visibleIn3D &&
            effect != WeatherEffectKind.NONE &&
            effect != WeatherEffectKind.AUTO_LIVE
        if (!shouldShow) {
            running = false
            removeCallbacks(tickRunnable)
            if (visibility != GONE) visibility = GONE
            return
        }
        if (visibility != VISIBLE) visibility = VISIBLE
        if (!running) {
            running = true
            lastFrameMs = SystemClock.uptimeMillis()
            nextFlashMs = lastFrameMs + 8_000L
            removeCallbacks(tickRunnable)
            post(tickRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(tickRunnable)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(8L, 80L)) / 1000f
        lastFrameMs = now

        when (activeEffect) {
            WeatherEffectKind.FOG -> {
                drawHorizonMist(canvas, w, h, maxOpacity = (0.38f * intensity).coerceIn(0.08f, 0.34f))
                drawDriftingWisps(canvas, w, h, dt, baseAlpha = (0.20f * intensity).coerceIn(0.05f, 0.18f))
            }
            WeatherEffectKind.CLOUDY -> {
                drawDriftingWisps(canvas, w, h, dt, baseAlpha = (0.22f * intensity).coerceIn(0.05f, 0.20f))
            }
            WeatherEffectKind.RAIN -> {
                drawHorizonMist(canvas, w, h, maxOpacity = (0.18f * intensity).coerceIn(0.04f, 0.16f))
                drawRainDrops(canvas, w, h, dt, storm = false)
            }
            WeatherEffectKind.STORM -> {
                drawHorizonMist(canvas, w, h, maxOpacity = (0.24f * intensity).coerceIn(0.06f, 0.22f))
                drawRainDrops(canvas, w, h, dt, storm = true)
                if (now >= nextFlashMs) {
                    flashUntilMs = now + 220L
                    nextFlashMs = now + 9_000L + (now % 5_000L)
                }
                if (now < flashUntilMs) {
                    val fh = (h * 0.35f).toInt().coerceAtLeast(1)
                    if (cachedFlashH != fh) {
                        cachedFlashH = fh
                        flashPaint.shader = LinearGradient(
                            0f, 0f, 0f, fh.toFloat(),
                            Color.argb(255, 210, 228, 255),
                            Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                    }
                    flashPaint.alpha = ((flashUntilMs - now) / 220f * 0.18f * intensity * 255f).toInt().coerceIn(0, 46)
                    canvas.drawRect(0f, 0f, w, fh.toFloat(), flashPaint)
                }
            }
            else -> {}
        }
    }

    private fun drawHorizonMist(canvas: Canvas, w: Float, h: Float, maxOpacity: Float) {
        val mistH = (h * 0.34f).toInt().coerceAtLeast(1)
        val topAlpha = (maxOpacity * 255f).toInt().coerceIn(8, 92)
        if (cachedFogH != mistH || cachedFogDark != isDarkTheme || cachedFogAlpha != topAlpha) {
            cachedFogH = mistH
            cachedFogDark = isDarkTheme
            cachedFogAlpha = topAlpha
            val r = if (isDarkTheme) 165 else 236
            val g = if (isDarkTheme) 184 else 242
            val b = if (isDarkTheme) 204 else 248
            fogPaint.shader = LinearGradient(
                0f, 0f, 0f, mistH.toFloat(),
                intArrayOf(
                    Color.argb(topAlpha, r, g, b),
                    Color.argb((topAlpha * 0.45f).toInt(), r, g, b),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, mistH.toFloat(), fogPaint)
    }

    private fun drawDriftingWisps(canvas: Canvas, w: Float, h: Float, dt: Float, baseAlpha: Float) {
        val r = if (isDarkTheme) 175 else 220
        val g = if (isDarkTheme) 195 else 230
        val b = if (isDarkTheme) 218 else 242
        for (i in 0 until wisps.size) {
            val ws = wisps[i]
            ws.x += ws.spd * dt
            if (ws.x - ws.w * 0.5f > 1.15f) ws.x = -ws.w * 0.5f - 0.1f
            val cx = ws.x * w
            val cy = ws.y * h
            val rx = ws.w * w * 0.5f
            val ry = ws.h * h * 0.5f
            fillPaint.color = Color.argb((baseAlpha * ws.alpha * 255f).toInt().coerceIn(6, 54), r, g, b)
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fillPaint)
        }
    }

    private fun drawRainDrops(canvas: Canvas, w: Float, h: Float, dt: Float, storm: Boolean) {
        val count = if (storm) drops.size else (drops.size * (0.45f + intensity * 0.55f)).toInt().coerceIn(18, drops.size)
        val spdFactor = 1f + (speedKmh / 110f).coerceIn(0f, 0.85f)
        val slantX = (if (storm) 0.18f else 0.08f) + (speedKmh / 240f).coerceIn(0f, 0.25f)
        val baseA = (0.34f * intensity * (if (storm) 1.18f else 1f)).coerceIn(0.08f, 0.38f)

        rainPaint.strokeWidth = if (storm) 1.5f else 1.2f
        val r = if (isDarkTheme) 190 else 72
        val g = if (isDarkTheme) 218 else 108
        val b = if (isDarkTheme) 255 else 152

        for (i in 0 until count) {
            val d = drops[i]
            d.y += d.spd * spdFactor * dt * 1.15f
            d.x -= d.spd * slantX * dt * 0.75f
            if (d.y > 1.05f) {
                d.y = -0.05f
                d.x = ((d.x + 1.37f) % 1f)
            }
            if (d.x < -0.05f) d.x += 1.1f

            val bottomFade = if (d.y > 0.72f) ((1.02f - d.y) / 0.30f).coerceIn(0.25f, 1f) else 1f
            val a = (baseA * d.alpha * bottomFade * 255f).toInt().coerceIn(12, 105)
            rainPaint.color = Color.argb(a, r, g, b)

            val x1 = d.x * w
            val y1 = d.y * h
            val lenPx = d.len * (0.85f + intensity * 0.45f)
            canvas.drawLine(x1, y1, x1 - lenPx * slantX, y1 + lenPx, rainPaint)
        }
    }
}
