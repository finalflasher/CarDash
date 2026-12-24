package com.car.dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * Vektor v10.0.0 Zero-OpenGL Minimal Vehicle Preview (100% pure Canvas).
 * Displays the actual 12-angle baked Hyundai Elite i20 3D orbit sprites with drag-to-rotate,
 * or the minimal navigation chevron when Arrow is selected.
 */
class Car3DPreviewView(ctx: Context) : FrameLayout(ctx) {
    private val previewView = MinimalVehicleCanvas(ctx)

    init {
        addView(previewView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateVehicle(AppConfig.getCarAvatarStyle(ctx), AppConfig.getCarPaintColor(ctx))
    }

    fun updateVehicle(newStyle: CarAvatarStyle, @Suppress("UNUSED_PARAMETER") newColor: CarPaintColor) {
        previewView.style = newStyle
        previewView.accentColor = AppConfig.getPalette(context).primary
        previewView.invalidate()
    }

    fun setHeadlightsOn(@Suppress("UNUSED_PARAMETER") on: Boolean) {}

    private class MinimalVehicleCanvas(ctx: Context) : View(ctx) {
        var style: CarAvatarStyle = CarAvatarStyle.HYUNDAI_I20
        var accentColor: Int = 0xFF0A84FF.toInt()
        private var yawDeg: Float = 30f
        private var lastTouchX: Float = 0f

        private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.WHITE
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 24f
            color = 0xCCFFFFFF.toInt()
        }
        private val path = Path()
        private val dst = RectF()
        private val sprites3D: Array<Bitmap?> by lazy {
            Array(12) { idx ->
                try {
                    context.assets.open("cars/i20_3d_mid_${idx}.png").use { BitmapFactory.decodeStream(it) }
                } catch (_: Exception) {
                    null
                }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastTouchX = event.x
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - lastTouchX
                    lastTouchX = event.x
                    yawDeg = ((yawDeg - dx * 0.7f) % 360f + 360f) % 360f
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.44f
            if (style == CarAvatarStyle.ARROW) {
                val r = minOf(width, height) * 0.22f
                fillPaint.color = accentColor
                path.reset()
                path.moveTo(cx, cy - r * 1.25f)
                path.lineTo(cx + r * 0.95f, cy + r * 0.95f)
                path.lineTo(cx, cy + r * 0.50f)
                path.lineTo(cx - r * 0.95f, cy + r * 0.95f)
                path.close()
                canvas.drawPath(path, fillPaint)
                canvas.drawPath(path, strokePaint)
            } else {
                val idx = ((yawDeg / 30f).roundToInt() % 12 + 12) % 12
                val bmp = sprites3D[idx] ?: sprites3D[0]
                if (bmp != null) {
                    val half = minOf(width, height) * 0.40f
                    dst.set(cx - half, cy - half, cx + half, cy + half)
                    canvas.drawBitmap(bmp, null, dst, spritePaint)
                }
            }
            canvas.drawText(style.label, cx, height * 0.88f, textPaint)
        }
    }
}
