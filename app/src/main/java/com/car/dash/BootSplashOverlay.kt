package com.car.dash

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

/**
 * Vektor v10.0.0 Ultra-Minimal Flat Boot Splash Overlay.
 * Pure flat charcoal backdrop, geometric white V emblem, VEKTOR wordmark, and minimal loading bar.
 */
class BootSplashOverlay(context: Context) : View(context) {

    private var sweepPhase: Float = 0f
    private var fadeInAlpha: Float = 0f
    private var animator: ValueAnimator? = null
    private var dismissed = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF0D1117.toInt()
    }
    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26FFFFFF
    }
    private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = AppConfig.getTypeface(context, extraBold = true)
        letterSpacing = 0.28f
    }
    private val vPath = Path()

    init {
        isClickable = true
        isFocusable = true
        elevation = 48f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                sweepPhase = it.animatedValue as Float
                if (fadeInAlpha < 1f) fadeInAlpha = (fadeInAlpha + 0.12f).coerceAtMost(1f)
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
            .setDuration(300L)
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

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w * 0.5f
        val cy = h * 0.44f
        val size = min(w, h).coerceIn(180f, 360f) * 0.28f

        // Crisp flat geometric V emblem
        val topY = cy - size * 0.55f
        val botY = cy + size * 0.55f
        val outerX = size * 0.62f
        val stroke = size * 0.24f
        vPath.reset()
        vPath.moveTo(cx - outerX, topY)
        vPath.lineTo(cx - outerX + stroke, topY)
        vPath.lineTo(cx, botY - stroke * 0.85f)
        vPath.lineTo(cx + outerX - stroke, topY)
        vPath.lineTo(cx + outerX, topY)
        vPath.lineTo(cx + stroke * 0.42f, botY)
        vPath.lineTo(cx - stroke * 0.42f, botY)
        vPath.close()
        logoPaint.alpha = (255 * fadeInAlpha).toInt()
        canvas.drawPath(vPath, logoPaint)

        // VEKTOR Wordmark
        titlePaint.textSize = (size * 0.34f).coerceIn(22f, 38f)
        titlePaint.color = Color.argb((240 * fadeInAlpha).toInt(), 248, 250, 252)
        canvas.drawText("VEKTOR", cx, botY + size * 0.58f, titlePaint)

        // Minimal flat progress track
        val barW = size * 1.9f
        val barH = 4f
        val barL = cx - barW * 0.5f
        val barT = botY + size * 0.86f
        canvas.drawRoundRect(barL, barT, barL + barW, barT + barH, barH, barH, barTrackPaint)

        val segW = barW * 0.34f
        val segL = barL + (barW - segW) * sweepPhase
        canvas.drawRoundRect(segL, barT, segL + segW, barT + barH, barH, barH, barFillPaint)
    }
}
