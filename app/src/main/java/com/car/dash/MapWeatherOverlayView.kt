package com.car.dash

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight, non-obstructive 3D-only atmospheric weather overlay for the Map.
 * - Automatically hidden & paused in 2D Performance Mode (zero CPU/GPU overhead).
 * - Horizon-weighted: fog/clouds/stars stay in the upper 32% sky horizon so the car & blue route stay 100% clear.
 * - Rain streaks are thin, low-opacity, and subtly slant with vehicle speed.
 */
class MapWeatherOverlayView(context: Context) : View(context) {

    private var activeEffect: WeatherEffectKind = WeatherEffectKind.NONE
    private var intensity: Float = 0.45f // 0.15 .. 0.80
    private var speedKmh: Int = 0
    private var isDarkTheme: Boolean = true
    private var running: Boolean = false

    private data class Drop(var x: Float, var y: Float, var len: Float, var spd: Float, var alpha: Float)
    private data class Wisp(var x: Float, var y: Float, var w: Float, var h: Float, var spd: Float, var alpha: Float)
    private data class Star(val x: Float, val y: Float, val r: Float, val phase: Float)

    private val drops = ArrayList<Drop>(56)
    private val wisps = ArrayList<Wisp>(5)
    private val stars = ArrayList<Star>(26)

    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedFogH = -1
    private var cachedFogDark = true
    private var cachedFogAlpha = -1

    private var lastFrameMs = 0L
    private var nextFlashMs = 0L
    private var flashUntilMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running || visibility != VISIBLE) return
            invalidate()
            postDelayed(this, 33L) // ~30 FPS cap for zero headunit stutter
        }
    }

    init {
        isClickable = false
        isFocusable = false
        val rng = Random(42)
        for (i in 0 until 54) {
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
        for (i in 0 until 26) {
            stars.add(
                Star(
                    x = rng.nextFloat(),
                    y = 0.02f + rng.nextFloat() * 0.20f,
                    r = 1.0f + rng.nextFloat() * 1.4f,
                    phase = rng.nextFloat() * 6.28f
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

        val shouldShow = visibleIn3D && effect != WeatherEffectKind.NONE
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
                // Gentle distant horizon sky glow every 9-14 seconds (never blinding)
                if (now >= nextFlashMs) {
                    flashUntilMs = now + 220L
                    nextFlashMs = now + 9_000L + (now % 5_000L)
                }
                if (now < flashUntilMs) {
                    val fAlpha = ((flashUntilMs - now) / 220f * 0.18f * intensity * 255f).toInt().coerceIn(0, 46)
                    fillPaint.shader = LinearGradient(
                        0f, 0f, 0f, h * 0.35f,
                        Color.argb(fAlpha, 210, 228, 255),
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(0f, 0f, w, h * 0.35f, fillPaint)
                    fillPaint.shader = null
                }
            }
            WeatherEffectKind.CLEAR_NIGHT -> {
                val baseA = (0.65f * intensity).coerceIn(0.18f, 0.60f)
                val tSec = now / 1000f
                for (st in stars) {
                    val tw = 0.55f + 0.45f * sin((tSec * 1.4f + st.phase).toDouble()).toFloat()
                    fillPaint.color = Color.argb((baseA * tw * 255f).toInt().coerceIn(18, 175), 226, 238, 255)
                    canvas.drawCircle(st.x * w, st.y * h, st.r, fillPaint)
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
            val rgb = if (isDarkTheme) Triple(165, 184, 204) else Triple(236, 242, 248)
            fogPaint.shader = LinearGradient(
                0f, 0f, 0f, mistH.toFloat(),
                intArrayOf(
                    Color.argb(topAlpha, rgb.first, rgb.second, rgb.third),
                    Color.argb((topAlpha * 0.45f).toInt(), rgb.first, rgb.second, rgb.third),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, mistH.toFloat(), fogPaint)
    }

    private fun drawDriftingWisps(canvas: Canvas, w: Float, h: Float, dt: Float, baseAlpha: Float) {
        val rgb = if (isDarkTheme) Triple(175, 195, 218) else Triple(220, 230, 242)
        for (ws in wisps) {
            ws.x += ws.spd * dt
            if (ws.x - ws.w * 0.5f > 1.15f) ws.x = -ws.w * 0.5f - 0.1f
            val cx = ws.x * w
            val cy = ws.y * h
            val rx = ws.w * w * 0.5f
            val ry = ws.h * h * 0.5f
            fillPaint.color = Color.argb((baseAlpha * ws.alpha * 255f).toInt().coerceIn(6, 54), rgb.first, rgb.second, rgb.third)
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fillPaint)
        }
    }

    private fun drawRainDrops(canvas: Canvas, w: Float, h: Float, dt: Float, storm: Boolean) {
        val count = if (storm) drops.size else (drops.size * (0.45f + intensity * 0.55f)).toInt().coerceIn(18, drops.size)
        val spdFactor = 1f + (speedKmh / 110f).coerceIn(0f, 0.85f)
        val slantX = (if (storm) 0.18f else 0.08f) + (speedKmh / 240f).coerceIn(0f, 0.25f)
        val baseA = (0.34f * intensity * (if (storm) 1.18f else 1f)).coerceIn(0.08f, 0.38f)

        rainPaint.strokeWidth = if (storm) 1.5f else 1.2f
        val rCol = if (isDarkTheme) Triple(190, 218, 255) else Triple(72, 108, 152)

        for (i in 0 until count) {
            val d = drops[i]
            d.y += d.spd * spdFactor * dt * 1.15f
            d.x -= d.spd * slantX * dt * 0.75f
            if (d.y > 1.05f) {
                d.y = -0.05f
                d.x = ((d.x + 1.37f) % 1f)
            }
            if (d.x < -0.05f) d.x += 1.1f

            // Fade raindrops slightly near the bottom 25% so the car & route stay extra crisp
            val bottomFade = if (d.y > 0.72f) ((1.02f - d.y) / 0.30f).coerceIn(0.25f, 1f) else 1f
            val a = (baseA * d.alpha * bottomFade * 255f).toInt().coerceIn(12, 105)
            rainPaint.color = Color.argb(a, rCol.first, rCol.second, rCol.third)

            val x1 = d.x * w
            val y1 = d.y * h
            val lenPx = d.len * (0.85f + intensity * 0.45f)
            canvas.drawLine(x1, y1, x1 - lenPx * slantX, y1 + lenPx, rainPaint)
        }
    }
}
