package com.car.dash

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.widget.FrameLayout

/**
 * Vektor v8.0.0 Zero-OpenGL Minimal Vehicle Preview (100% pure Canvas).
 */
class Car3DPreviewView(ctx: Context) : FrameLayout(ctx) {
    private val previewView = MinimalVehicleCanvas(ctx)

    init {
        addView(previewView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateVehicle(AppConfig.getCarAvatarStyle(ctx), AppConfig.getCarPaintColor(ctx))
    }

    fun updateVehicle(newStyle: CarAvatarStyle, newColor: CarPaintColor) {
        previewView.paintHex = if (newColor.isAuto) "#0A84FF" else newColor.hex
        previewView.label = newStyle.label
        previewView.invalidate()
    }

    fun setHeadlightsOn(on: Boolean) {}

    private class MinimalVehicleCanvas(ctx: Context) : View(ctx) {
        var paintHex: String = "#0A84FF"
        var label: String = "Hyundai Elite i20"
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.WHITE
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 26f
            color = 0xCCFFFFFF.toInt()
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.44f
            val r = minOf(width, height) * 0.24f
            fillPaint.color = try { Color.parseColor(paintHex) } catch (_: Exception) { 0xFF0A84FF.toInt() }
            path.reset()
            path.moveTo(cx, cy - r * 1.25f)
            path.lineTo(cx + r * 0.95f, cy + r * 0.95f)
            path.lineTo(cx, cy + r * 0.50f)
            path.lineTo(cx - r * 0.95f, cy + r * 0.95f)
            path.close()
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)
            canvas.drawText(label, cx, height * 0.86f, textPaint)
        }
    }
}
