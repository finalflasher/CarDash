package com.car.dash

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

/**
 * Vektor v4.0.0 Minimal Cool Cold-Boot Splash Overlay.
 * Draws a sleek minimalist Hyundai Elite i20 hatchback silhouette with glowing headlamp sweep,
 * crisp VEKTOR wordmark, and an animated progress light bar while the launcher initializes.
 */
class BootSplashOverlay(context: Context) : View(context) {

    private var sweepPhase: Float = 0f
    private var glowAlpha: Float = 0f
    private var animator: ValueAnimator? = null
    private var dismissed = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 800, false)
        letterSpacing = 0.28f
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        letterSpacing = 0.14f
    }
    private val carPath = Path()
    private val windowPath = Path()

    init {
        isClickable = true
        isFocusable = true
        elevation = 48f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                sweepPhase = it.animatedValue as Float
                if (glowAlpha < 1f) glowAlpha = (glowAlpha + 0.08f).coerceAtMost(1f)
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    fun dismissSmoothly() {
        if (dismissed) return
        dismissed = true
        animate()
            .alpha(0f)
            .scaleX(1.03f)
            .scaleY(1.03f)
            .setDuration(420L)
            .withEndAction {
                animator?.cancel()
                visibility = GONE
                (parent as? android.view.ViewGroup)?.removeView(this)
            }
            .start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        // Deep obsidian studio backdrop
        bgPaint.shader = RadialGradient(
            w * 0.5f, h * 0.44f, min(w, h) * 0.78f,
            0xFF121826.toInt(), 0xFF07090E.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        bgPaint.shader = null

        val cx = w * 0.5f
        val cy = h * 0.43f
        val scale = min(w * 0.46f, h * 0.68f).coerceIn(180f, 440f)
        val halfW = scale * 0.5f
        val carH = scale * 0.29f
        val left = cx - halfW
        val baseY = cy + carH * 0.42f

        // Subtle cyan/blue ambient ground glow
        fillPaint.shader = RadialGradient(
            cx, baseY + carH * 0.08f, halfW * 1.15f,
            0x3638BDF8, 0x0038BDF8, Shader.TileMode.CLAMP
        )
        canvas.drawOval(cx - halfW * 1.1f, baseY - carH * 0.14f, cx + halfW * 1.1f, baseY + carH * 0.28f, fillPaint)
        fillPaint.shader = null

        // Elite i20 sleek hatchback profile silhouette (facing right)
        carPath.reset()
        carPath.moveTo(left + scale * 0.06f, baseY - carH * 0.18f)
        // Rear bumper -> hatch tail
        carPath.lineTo(left + scale * 0.04f, baseY - carH * 0.44f)
        carPath.quadTo(left + scale * 0.07f, baseY - carH * 0.78f, left + scale * 0.17f, baseY - carH * 0.96f)
        // Sleek sloping roofline
        carPath.cubicTo(
            left + scale * 0.34f, baseY - carH * 1.03f,
            left + scale * 0.52f, baseY - carH * 0.99f,
            left + scale * 0.65f, baseY - carH * 0.64f
        )
        // Sculpted hood -> hexagonal nose
        carPath.cubicTo(
            left + scale * 0.78f, baseY - carH * 0.60f,
            left + scale * 0.92f, baseY - carH * 0.50f,
            left + scale * 0.96f, baseY - carH * 0.28f
        )
        carPath.quadTo(left + scale * 0.97f, baseY - carH * 0.14f, left + scale * 0.90f, baseY - carH * 0.14f)

        // Glowing metallic sweep across car silhouette
        val sweepX = left + scale * (sweepPhase * 1.4f - 0.2f)
        linePaint.strokeWidth = (scale * 0.013f).coerceIn(2.5f, 4.5f)
        linePaint.shader = LinearGradient(
            sweepX - scale * 0.28f, baseY - carH,
            sweepX + scale * 0.28f, baseY,
            intArrayOf(0xFF475569.toInt(), 0xFF38BDF8.toInt(), 0xFFFFFFFF.toInt(), 0xFF38BDF8.toInt(), 0xFF475569.toInt()),
            floatArrayOf(0f, 0.32f, 0.5f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(carPath, linePaint)

        // Greenhouse window arc
        windowPath.reset()
        windowPath.moveTo(left + scale * 0.22f, baseY - carH * 0.62f)
        windowPath.quadTo(left + scale * 0.36f, baseY - carH * 0.92f, left + scale * 0.58f, baseY - carH * 0.62f)
        windowPath.close()
        linePaint.strokeWidth = (scale * 0.008f).coerceIn(1.8f, 3.0f)
        linePaint.shader = null
        linePaint.color = 0x8894A3B8.toInt()
        canvas.drawPath(windowPath, linePaint)

        // Wheels (rear & front)
        val wheelR = carH * 0.27f
        val rearWx = left + scale * 0.21f
        val frontWx = left + scale * 0.77f
        val wheelY = baseY - wheelR * 0.55f
        wheelPaint.strokeWidth = (scale * 0.012f).coerceIn(2.2f, 4.0f)
        wheelPaint.color = 0xFFCBD5E1.toInt()
        canvas.drawCircle(rearWx, wheelY, wheelR, wheelPaint)
        canvas.drawCircle(frontWx, wheelY, wheelR, wheelPaint)
        wheelPaint.strokeWidth = (scale * 0.006f).coerceIn(1.4f, 2.2f)
        wheelPaint.color = 0xFF38BDF8.toInt()
        canvas.drawCircle(rearWx, wheelY, wheelR * 0.45f, wheelPaint)
        canvas.drawCircle(frontWx, wheelY, wheelR * 0.45f, wheelPaint)

        // Headlight glow beam at front nose
        val hlX = left + scale * 0.94f
        val hlY = baseY - carH * 0.34f
        fillPaint.shader = RadialGradient(hlX, hlY, scale * 0.16f, 0xCCFEF08A.toInt(), 0x00FEF08A, Shader.TileMode.CLAMP)
        canvas.drawCircle(hlX, hlY, scale * 0.16f, fillPaint)
        fillPaint.shader = null

        // VEKTOR Wordmark
        titlePaint.textSize = (scale * 0.125f).coerceIn(24f, 48f)
        titlePaint.color = Color.argb((255 * glowAlpha).toInt(), 248, 250, 252)
        canvas.drawText("VEKTOR", cx, baseY + carH * 0.62f, titlePaint)

        subPaint.textSize = (scale * 0.044f).coerceIn(11f, 16f)
        subPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText("INITIALIZING COCKPIT", cx, baseY + carH * 0.88f, subPaint)

        // Minimal sleek animated loading bar
        val barW = scale * 0.56f
        val barH = (scale * 0.011f).coerceIn(3f, 5f)
        val barL = cx - barW * 0.5f
        val barT = baseY + carH * 1.04f
        fillPaint.color = 0x33FFFFFF
        canvas.drawRoundRect(barL, barT, barL + barW, barT + barH, barH, barH, fillPaint)

        val segW = barW * 0.36f
        val segL = barL + (barW - segW) * sweepPhase
        fillPaint.shader = LinearGradient(
            segL, barT, segL + segW, barT,
            intArrayOf(0x0038BDF8, 0xFF38BDF8.toInt(), 0xFFFFFFFF.toInt(), 0x0038BDF8),
            floatArrayOf(0f, 0.3f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(segL, barT, segL + segW, barT + barH, barH, barH, fillPaint)
        fillPaint.shader = null
    }
}
