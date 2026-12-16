package com.car.dash

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.widget.FrameLayout

/**
 * Vektor v5.3.0 Lightweight 3D Vehicle Preview.
 * Uses native OpenGL ES 2.0 GlCar3DView directly for Hyundai Elite i20 (`i20.glb`)
 * and a zero-overhead vector canvas for 3D Arrow mode.
 */
class Car3DPreviewView(ctx: Context) : FrameLayout(ctx) {

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private val glPreview: GlCar3DView = GlCar3DView(ctx, zOrderOnTop = true)
    private val arrowPreview: ArrowPreviewView = ArrowPreviewView(ctx)

    init {
        addView(arrowPreview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(glPreview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        syncVisibility()
    }

    fun updateVehicle(newStyle: CarAvatarStyle, newColor: CarPaintColor) {
        style = newStyle
        paintColor = newColor
        arrowPreview.paintHex = if (newColor.isStock) 0xFF38BDF8.toInt() else newColor.hex
        syncVisibility()
    }

    private fun syncVisibility() {
        val useGlb = (style == CarAvatarStyle.HYUNDAI_I20)
        glPreview.visibility = if (useGlb) View.VISIBLE else View.GONE
        arrowPreview.visibility = if (useGlb) View.GONE else View.VISIBLE
        if (useGlb) {
            glPreview.syncState(
                beamLevel = AppConfig.getEffectiveHeadlightBeam(context),
                braking = false,
                paintHex = if (paintColor.isStock) 0xFFCBD5E1.toInt() else paintColor.hex,
                accentHex = paintColor.accentHex,
                currentSpeedKmh = 0f,
                darkTheme = AppConfig.isNightNow(context)
            )
            glPreview.onResume()
        } else {
            glPreview.onPause()
            arrowPreview.invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (style == CarAvatarStyle.HYUNDAI_I20) glPreview.onResume()
    }

    override fun onDetachedFromWindow() {
        glPreview.onPause()
        super.onDetachedFromWindow()
    }

    private class ArrowPreviewView(ctx: Context) : View(ctx) {
        var paintHex: Int = 0xFF38BDF8.toInt()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.WHITE
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val sz = minOf(width, height) * 0.28f
            canvas.drawColor(if (AppConfig.isNightNow(context)) 0xFF0A0D14.toInt() else 0xFFE8ECF2.toInt())
            path.reset()
            path.moveTo(cx, cy - sz)
            path.lineTo(cx + sz * 0.82f, cy + sz * 0.85f)
            path.lineTo(cx, cy + sz * 0.42f)
            path.lineTo(cx - sz * 0.82f, cy + sz * 0.85f)
            path.close()
            fillPaint.color = paintHex
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)
        }
    }
}
