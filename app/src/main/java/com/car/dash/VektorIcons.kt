package com.car.dash

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

enum class IconFamily(val id: Int, val label: String, val tagline: String) {
    MINIMAL_LINE(0, "Minimal Line", "Clean rounded outline (SF / Lucide)"),
    MATERIAL_FILLED(1, "Material Filled", "Solid high-contrast icons"),
    METRO_SHARP(2, "Sharp Metro", "Crisp geometric square strokes"),
    BOLD_AUTO(3, "Bold Auto", "Thick glanceable car strokes"),
    DUOTONE(4, "Soft Duotone", "Tinted soft fill + crisp outline");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: MINIMAL_LINE
    }
}

object VektorIcons {
    private const val TAG_ICON_RES = 0x564B5401 // "VKT\x01"

    fun set(iv: ImageView, resId: Int) {
        iv.setTag(TAG_ICON_RES, resId)
        iv.setImageDrawable(drawable(iv.context, resId))
    }

    fun clear(iv: ImageView) {
        iv.setTag(TAG_ICON_RES, null)
    }

    fun drawable(ctx: Context, resId: Int): Drawable =
        VektorIconDrawable(resId, AppConfig.getIconFamily(ctx))

    fun drawableForFamily(resId: Int, family: IconFamily): Drawable =
        VektorIconDrawable(resId, family)

    fun refreshTree(root: View?, ctx: Context) {
        if (root == null) return
        val fam = AppConfig.getIconFamily(ctx)
        fun walk(v: View) {
            if (v is ImageView) {
                val resId = v.getTag(TAG_ICON_RES) as? Int
                if (resId != null && resId != 0) {
                    val cur = v.drawable as? VektorIconDrawable
                    if (cur == null || cur.resId != resId || cur.family != fam) {
                        v.setImageDrawable(VektorIconDrawable(resId, fam))
                    }
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i))
                }
            }
        }
        walk(root)
    }

    private class VektorIconDrawable(
        val resId: Int,
        val family: IconFamily
    ) : Drawable() {

        private var alphaVal: Int = 255
        private var colorFilterVal: ColorFilter? = null

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = when (family) {
                IconFamily.METRO_SHARP -> Paint.Cap.SQUARE
                else -> Paint.Cap.ROUND
            }
            strokeJoin = when (family) {
                IconFamily.METRO_SHARP -> Paint.Join.MITER
                else -> Paint.Join.ROUND
            }
            strokeMiter = 4f
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val scratchRect = RectF()

        override fun getIntrinsicWidth(): Int = 72
        override fun getIntrinsicHeight(): Int = 72

        override fun setAlpha(alpha: Int) {
            alphaVal = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            colorFilterVal = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 1f || h <= 1f) return
            val sz = minOf(w, h)
            val scale = sz / 24f
            val dx = b.left + (w - sz) * 0.5f
            val dy = b.top + (h - sz) * 0.5f

            val baseStroke = when (family) {
                IconFamily.MINIMAL_LINE -> 1.85f
                IconFamily.MATERIAL_FILLED -> 1.95f
                IconFamily.METRO_SHARP -> 1.75f
                IconFamily.BOLD_AUTO -> 2.55f
                IconFamily.DUOTONE -> 1.85f
            }
            strokePaint.strokeWidth = baseStroke
            strokePaint.colorFilter = colorFilterVal
            strokePaint.alpha = alphaVal

            fillPaint.colorFilter = colorFilterVal
            val isFilled = (family == IconFamily.MATERIAL_FILLED)
            val isDuotone = (family == IconFamily.DUOTONE)
            val sharp = (family == IconFamily.METRO_SHARP)
            val cr = if (sharp) 0f else 2.2f

            fun bodyFillAlpha(): Int = when {
                isFilled -> alphaVal
                isDuotone -> (alphaVal * 0.24f).toInt()
                else -> 0
            }

            fun drawShape(p: Path, allowFill: Boolean = true, forceFill: Boolean = false) {
                if (forceFill) {
                    fillPaint.alpha = alphaVal
                    canvas.drawPath(p, fillPaint)
                    return
                }
                val fa = if (allowFill) bodyFillAlpha() else 0
                if (fa > 0) {
                    fillPaint.alpha = fa
                    canvas.drawPath(p, fillPaint)
                }
                if (!isFilled || !allowFill) {
                    canvas.drawPath(p, strokePaint)
                }
            }

            fun drawRectShape(l: Float, t: Float, r: Float, bt: Float, rad: Float = cr, allowFill: Boolean = true) {
                val rr = if (sharp) 0f else rad
                scratchRect.set(l, t, r, bt)
                val fa = if (allowFill) bodyFillAlpha() else 0
                if (fa > 0) {
                    fillPaint.alpha = fa
                    canvas.drawRoundRect(scratchRect, rr, rr, fillPaint)
                }
                if (!isFilled || !allowFill) {
                    canvas.drawRoundRect(scratchRect, rr, rr, strokePaint)
                }
            }

            fun drawCircleShape(cx: Float, cy: Float, rad: Float, allowFill: Boolean = true, forceFill: Boolean = false) {
                if (forceFill) {
                    fillPaint.alpha = alphaVal
                    canvas.drawCircle(cx, cy, rad, fillPaint)
                    return
                }
                val fa = if (allowFill) bodyFillAlpha() else 0
                if (fa > 0) {
                    fillPaint.alpha = fa
                    canvas.drawCircle(cx, cy, rad, fillPaint)
                }
                if (!isFilled || !allowFill) {
                    canvas.drawCircle(cx, cy, rad, strokePaint)
                }
            }

            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)

            when (resId) {
                // ===== DOCK ICONS =====
                R.drawable.ic_split -> {
                    drawRectShape(3f, 4f, 21f, 20f, 2.5f)
                    if (isFilled) {
                        // Draw crisp divider cutout gap via two separate panes
                        canvas.restore()
                        canvas.save()
                        canvas.translate(dx, dy)
                        canvas.scale(scale, scale)
                        fillPaint.alpha = alphaVal
                        val rr = if (sharp) 0f else 2f
                        canvas.drawRoundRect(RectF(3f, 4f, 11f, 20f), rr, rr, fillPaint)
                        canvas.drawRoundRect(RectF(13f, 4f, 21f, 20f), rr, rr, fillPaint)
                    } else {
                        canvas.drawLine(12f, 4f, 12f, 20f, strokePaint)
                    }
                }

                R.drawable.ic_map -> {
                    val p = Path().apply {
                        moveTo(3f, 6f); lineTo(9f, 4f); lineTo(15f, 6.5f); lineTo(21f, 4.5f)
                        lineTo(21f, 18f); lineTo(15f, 20f); lineTo(9f, 17.5f); lineTo(3f, 19.5f); close()
                    }
                    drawShape(p)
                    if (!isFilled) {
                        canvas.drawLine(9f, 4f, 9f, 17.5f, strokePaint)
                        canvas.drawLine(15f, 6.5f, 15f, 20f, strokePaint)
                    }
                }

                R.drawable.ic_media -> {
                    val p = Path().apply {
                        moveTo(7f, 5.2f); lineTo(19f, 12f); lineTo(7f, 18.8f); close()
                    }
                    drawShape(p)
                }

                R.drawable.ic_apps -> {
                    val r = if (sharp) 0f else 1.5f
                    drawRectShape(4f, 4f, 10.2f, 10.2f, r)
                    drawRectShape(13.8f, 4f, 20f, 10.2f, r)
                    drawRectShape(4f, 13.8f, 10.2f, 20f, r)
                    drawRectShape(13.8f, 13.8f, 20f, 20f, r)
                }

                R.drawable.ic_speedometer -> {
                    val arc = Path().apply {
                        addArc(RectF(3.2f, 4.5f, 20.8f, 22.1f), 165f, 210f)
                    }
                    if (isDuotone) {
                        val fillArc = Path(arc).apply { lineTo(12f, 15f); close() }
                        fillPaint.alpha = (alphaVal * 0.22f).toInt()
                        canvas.drawPath(fillArc, fillPaint)
                    }
                    canvas.drawPath(arc, strokePaint)
                    canvas.drawLine(12f, 14.5f, 16.8f, 9.6f, strokePaint)
                    drawCircleShape(12f, 14.5f, 1.8f, forceFill = true)
                    // Base ticks
                    canvas.drawLine(5.5f, 18.2f, 18.5f, 18.2f, strokePaint)
                }

                R.drawable.ic_download -> {
                    canvas.drawLine(12f, 4f, 12f, 15f, strokePaint)
                    val chev = Path().apply {
                        moveTo(7.5f, 10.8f); lineTo(12f, 15.3f); lineTo(16.5f, 10.8f)
                    }
                    canvas.drawPath(chev, strokePaint)
                    val tray = Path().apply {
                        moveTo(4f, 16.5f); lineTo(4f, 19.5f); lineTo(20f, 19.5f); lineTo(20f, 16.5f)
                    }
                    canvas.drawPath(tray, strokePaint)
                }

                R.drawable.ic_settings -> {
                    drawCircleShape(12f, 12f, 3.2f, allowFill = false)
                    val gear = Path()
                    val teeth = 8
                    for (i in 0 until teeth * 2) {
                        val ang = Math.toRadians(i * (360.0 / (teeth * 2)) - 90.0)
                        val rad = if (i % 2 == 0) 9.4f else 6.8f
                        val x = 12f + (rad * kotlin.math.cos(ang)).toFloat()
                        val y = 12f + (rad * kotlin.math.sin(ang)).toFloat()
                        if (i == 0) gear.moveTo(x, y) else gear.lineTo(x, y)
                    }
                    gear.close()
                    if (isFilled) {
                        gear.fillType = Path.FillType.EVEN_ODD
                        gear.addCircle(12f, 12f, 3.4f, Path.Direction.CCW)
                        fillPaint.alpha = alphaVal
                        canvas.drawPath(gear, fillPaint)
                    } else {
                        drawShape(gear)
                        drawCircleShape(12f, 12f, 3.1f, allowFill = false)
                    }
                }

                R.drawable.ic_chevron_left -> {
                    val p = Path().apply { moveTo(15f, 5.5f); lineTo(8.5f, 12f); lineTo(15f, 18.5f) }
                    canvas.drawPath(p, strokePaint)
                }

                R.drawable.ic_chevron_right -> {
                    val p = Path().apply { moveTo(9f, 5.5f); lineTo(15.5f, 12f); lineTo(9f, 18.5f) }
                    canvas.drawPath(p, strokePaint)
                }

                // ===== MAP RIGHT RAIL & NAVIGATION =====
                R.drawable.ic_gps -> {
                    drawCircleShape(12f, 12f, 6.2f, allowFill = !isFilled)
                    drawCircleShape(12f, 12f, 2.2f, forceFill = true)
                    canvas.drawLine(12f, 2.5f, 12f, 5.5f, strokePaint)
                    canvas.drawLine(12f, 18.5f, 12f, 21.5f, strokePaint)
                    canvas.drawLine(2.5f, 12f, 5.5f, 12f, strokePaint)
                    canvas.drawLine(18.5f, 12f, 21.5f, 12f, strokePaint)
                }

                R.drawable.ic_traffic -> {
                    drawRectShape(7.2f, 3f, 16.8f, 21f, 3.5f, allowFill = !isFilled)
                    if (isFilled) {
                        // Solid housing + clean side ribs
                        val housing = Path().apply {
                            val rr = if (sharp) 0f else 3.5f
                            addRoundRect(RectF(7.2f, 3f, 16.8f, 21f), rr, rr, Path.Direction.CW)
                            addCircle(12f, 7.5f, 1.6f, Path.Direction.CCW)
                            addCircle(12f, 12f, 1.6f, Path.Direction.CCW)
                            addCircle(12f, 16.5f, 1.6f, Path.Direction.CCW)
                            fillType = Path.FillType.EVEN_ODD
                        }
                        fillPaint.alpha = alphaVal
                        canvas.drawPath(housing, fillPaint)
                    } else {
                        drawCircleShape(12f, 7.5f, 1.35f, forceFill = true)
                        drawCircleShape(12f, 12f, 1.35f, forceFill = true)
                        drawCircleShape(12f, 16.5f, 1.35f, forceFill = true)
                    }
                    canvas.drawLine(4.5f, 7.5f, 6.5f, 7.5f, strokePaint)
                    canvas.drawLine(17.5f, 7.5f, 19.5f, 7.5f, strokePaint)
                    canvas.drawLine(4.5f, 12f, 6.5f, 12f, strokePaint)
                    canvas.drawLine(17.5f, 12f, 19.5f, 12f, strokePaint)
                }

                R.drawable.ic_pin_add -> {
                    val pin = Path().apply {
                        moveTo(12f, 21f)
                        cubicTo(12f, 21f, 18.5f, 14.8f, 18.5f, 9.8f)
                        arcTo(RectF(5.5f, 3.3f, 18.5f, 16.3f), 0f, -180f, false)
                        cubicTo(5.5f, 14.8f, 12f, 21f, 12f, 21f)
                        close()
                    }
                    if (isFilled) {
                        val cutout = Path(pin).apply {
                            fillType = Path.FillType.EVEN_ODD
                            addRect(11.1f, 6.8f, 12.9f, 12.6f, Path.Direction.CCW)
                            addRect(9.1f, 8.8f, 14.9f, 10.6f, Path.Direction.CCW)
                        }
                        fillPaint.alpha = alphaVal
                        canvas.drawPath(cutout, fillPaint)
                    } else {
                        drawShape(pin)
                        canvas.drawLine(12f, 7.2f, 12f, 12.2f, strokePaint)
                        canvas.drawLine(9.5f, 9.7f, 14.5f, 9.7f, strokePaint)
                    }
                }

                R.drawable.ic_theme_moon -> {
                    val moon = Path().apply {
                        moveTo(19.5f, 14.8f)
                        arcTo(RectF(4.2f, 4.2f, 19.8f, 19.8f), 20f, 250f, false)
                        arcTo(RectF(8.6f, 3.5f, 20.6f, 15.5f), 220f, -155f, false)
                        close()
                    }
                    drawShape(moon)
                }

                R.drawable.ic_weather -> {
                    val cloud = Path().apply {
                        moveTo(6.8f, 18.2f)
                        lineTo(17.6f, 18.2f)
                        cubicTo(19.9f, 18.2f, 21.4f, 16.5f, 21.4f, 14.4f)
                        cubicTo(21.4f, 12.5f, 20.0f, 10.9f, 18.1f, 10.7f)
                        cubicTo(17.5f, 7.8f, 15.0f, 5.8f, 12.0f, 5.8f)
                        cubicTo(9.3f, 5.8f, 7.0f, 7.5f, 6.2f, 10.0f)
                        cubicTo(4.0f, 10.4f, 2.6f, 12.1f, 2.6f, 14.2f)
                        cubicTo(2.6f, 16.4f, 4.4f, 18.2f, 6.8f, 18.2f)
                        close()
                    }
                    drawShape(cloud)
                }

                R.drawable.ic_theme_grey -> {
                    canvas.drawCircle(12f, 12f, 8.5f, strokePaint)
                    val half = android.graphics.RectF(3.5f, 3.5f, 20.5f, 20.5f)
                    canvas.drawArc(half, -90f, 180f, true, fillPaint)
                }
                R.drawable.ic_theme_sun -> {
                    drawCircleShape(12f, 12f, 4.2f)
                    for (i in 0 until 8) {
                        val ang = Math.toRadians(i * 45.0)
                        val c = kotlin.math.cos(ang).toFloat()
                        val s = kotlin.math.sin(ang).toFloat()
                        canvas.drawLine(12f + 7.0f * c, 12f + 7.0f * s, 12f + 9.4f * c, 12f + 9.4f * s, strokePaint)
                    }
                }

                R.drawable.ic_voice_full -> {
                    val spk = Path().apply {
                        moveTo(4f, 9.2f); lineTo(8f, 9.2f); lineTo(12.5f, 5.2f)
                        lineTo(12.5f, 18.8f); lineTo(8f, 14.8f); lineTo(4f, 14.8f); close()
                    }
                    drawShape(spk)
                    canvas.drawArc(RectF(12.5f, 8.2f, 16.8f, 15.8f), -50f, 100f, false, strokePaint)
                    canvas.drawArc(RectF(13.2f, 5.4f, 20.2f, 18.6f), -50f, 100f, false, strokePaint)
                }

                R.drawable.ic_voice_alerts -> {
                    val spk = Path().apply {
                        moveTo(4f, 9.2f); lineTo(8f, 9.2f); lineTo(12.5f, 5.2f)
                        lineTo(12.5f, 18.8f); lineTo(8f, 14.8f); lineTo(4f, 14.8f); close()
                    }
                    drawShape(spk)
                    canvas.drawLine(18f, 7.2f, 18f, 13.0f, strokePaint)
                    drawCircleShape(18f, 16.5f, 1.15f, forceFill = true)
                }

                R.drawable.ic_voice_muted -> {
                    val spk = Path().apply {
                        moveTo(4f, 9.2f); lineTo(8f, 9.2f); lineTo(12.5f, 5.2f)
                        lineTo(12.5f, 18.8f); lineTo(8f, 14.8f); lineTo(4f, 14.8f); close()
                    }
                    drawShape(spk)
                    canvas.drawLine(16f, 9.2f, 20.5f, 14.8f, strokePaint)
                    canvas.drawLine(20.5f, 9.2f, 16f, 14.8f, strokePaint)
                }

                R.drawable.ic_fullscreen -> {
                    val p = Path().apply {
                        moveTo(4.5f, 9f); lineTo(4.5f, 4.5f); lineTo(9f, 4.5f)
                        moveTo(15f, 4.5f); lineTo(19.5f, 4.5f); lineTo(19.5f, 9f)
                        moveTo(19.5f, 15f); lineTo(19.5f, 19.5f); lineTo(15f, 19.5f)
                        moveTo(9f, 19.5f); lineTo(4.5f, 19.5f); lineTo(4.5f, 15f)
                    }
                    canvas.drawPath(p, strokePaint)
                }

                R.drawable.ic_fullscreen_exit -> {
                    val p = Path().apply {
                        moveTo(9f, 4.5f); lineTo(9f, 9f); lineTo(4.5f, 9f)
                        moveTo(15f, 4.5f); lineTo(15f, 9f); lineTo(19.5f, 9f)
                        moveTo(19.5f, 15f); lineTo(15f, 15f); lineTo(15f, 19.5f)
                        moveTo(4.5f, 15f); lineTo(9f, 15f); lineTo(9f, 19.5f)
                    }
                    canvas.drawPath(p, strokePaint)
                }

                // ===== SEARCH / QUICK / COMMON =====
                R.drawable.ic_search -> {
                    drawCircleShape(10.8f, 10.8f, 6.2f, allowFill = !isFilled)
                    canvas.drawLine(15.5f, 15.5f, 20f, 20f, strokePaint)
                }

                R.drawable.ic_mic -> {
                    drawRectShape(9f, 3.5f, 15f, 13.5f, 3f)
                    canvas.drawArc(RectF(6f, 7.5f, 18f, 17f), 0f, 180f, false, strokePaint)
                    canvas.drawLine(12f, 17f, 12f, 20.5f, strokePaint)
                    canvas.drawLine(8.8f, 20.5f, 15.2f, 20.5f, strokePaint)
                }

                R.drawable.ic_close -> {
                    canvas.drawLine(6.2f, 6.2f, 17.8f, 17.8f, strokePaint)
                    canvas.drawLine(17.8f, 6.2f, 6.2f, 17.8f, strokePaint)
                }

                R.drawable.ic_swap -> {
                    val p = Path().apply {
                        moveTo(7.5f, 4.5f); lineTo(7.5f, 19.5f)
                        moveTo(4.5f, 7.5f); lineTo(7.5f, 4.5f); lineTo(10.5f, 7.5f)
                        moveTo(16.5f, 19.5f); lineTo(16.5f, 4.5f)
                        moveTo(13.5f, 16.5f); lineTo(16.5f, 19.5f); lineTo(19.5f, 16.5f)
                    }
                    canvas.drawPath(p, strokePaint)
                }

                R.drawable.ic_home -> {
                    val hPath = Path().apply {
                        moveTo(4f, 10.5f); lineTo(12f, 4f); lineTo(20f, 10.5f)
                        lineTo(20f, 19.5f); lineTo(4f, 19.5f); close()
                    }
                    drawShape(hPath)
                    if (!isFilled) {
                        val door = Path().apply {
                            moveTo(9.8f, 19.5f); lineTo(9.8f, 14f); lineTo(14.2f, 14f); lineTo(14.2f, 19.5f)
                        }
                        canvas.drawPath(door, strokePaint)
                    }
                }

                R.drawable.ic_work -> {
                    drawRectShape(3.5f, 7.5f, 20.5f, 19.5f, 2.2f)
                    val handle = Path().apply {
                        moveTo(8.5f, 7.5f); lineTo(8.5f, 5f); lineTo(15.5f, 5f); lineTo(15.5f, 7.5f)
                    }
                    canvas.drawPath(handle, strokePaint)
                }

                R.drawable.ic_fuel -> {
                    drawRectShape(4.5f, 4.5f, 14.5f, 19.5f, 1.8f)
                    val hose = Path().apply {
                        moveTo(14.5f, 9f); lineTo(17.5f, 9f); lineTo(17.5f, 16.5f)
                        arcTo(RectF(17.5f, 14.5f, 20.5f, 17.5f), 180f, -180f, false)
                        lineTo(20.5f, 8.5f); lineTo(18f, 6f)
                    }
                    canvas.drawPath(hose, strokePaint)
                }

                // ===== PIN ROAD ALERT ICONS =====
                R.drawable.ic_camera_radar -> {
                    drawRectShape(3.5f, 7f, 20.5f, 19f, 2.5f)
                    val top = Path().apply {
                        moveTo(8.2f, 7f); lineTo(9.6f, 4.5f); lineTo(14.4f, 4.5f); lineTo(15.8f, 7f)
                    }
                    canvas.drawPath(top, strokePaint)
                    if (isFilled) {
                        val lens = Path().apply {
                            addRoundRect(RectF(3.5f, 7f, 20.5f, 19f), cr, cr, Path.Direction.CW)
                            addCircle(12f, 13f, 3.2f, Path.Direction.CCW)
                            fillType = Path.FillType.EVEN_ODD
                        }
                        fillPaint.alpha = alphaVal
                        canvas.drawPath(lens, fillPaint)
                    } else {
                        drawCircleShape(12f, 13f, 3.0f, allowFill = false)
                    }
                }

                R.drawable.ic_checkpost -> {
                    val shield = Path().apply {
                        moveTo(12f, 3.5f); lineTo(19f, 6.2f); lineTo(19f, 12f)
                        cubicTo(19f, 16.4f, 15.8f, 19.4f, 12f, 20.8f)
                        cubicTo(8.2f, 19.4f, 5f, 16.4f, 5f, 12f)
                        lineTo(5f, 6.2f); close()
                    }
                    drawShape(shield)
                    if (!isFilled) {
                        val chk = Path().apply { moveTo(9.2f, 12f); lineTo(11.2f, 14f); lineTo(15f, 10f) }
                        canvas.drawPath(chk, strokePaint)
                    }
                }

                R.drawable.ic_speed_breaker -> {
                    val bump = Path().apply {
                        moveTo(3f, 17f); lineTo(6.5f, 17f)
                        cubicTo(8.2f, 17f, 9.2f, 11.2f, 12f, 11.2f)
                        cubicTo(14.8f, 11.2f, 15.8f, 17f, 17.5f, 17f)
                        lineTo(21f, 17f)
                    }
                    if (isFilled || isDuotone) {
                        val fillBump = Path(bump).apply { lineTo(21f, 19f); lineTo(3f, 19f); close() }
                        fillPaint.alpha = bodyFillAlpha()
                        canvas.drawPath(fillBump, fillPaint)
                    }
                    canvas.drawPath(bump, strokePaint)
                    canvas.drawLine(12f, 5f, 12f, 8.2f, strokePaint)
                }

                R.drawable.ic_railway -> {
                    canvas.drawLine(6.5f, 4.5f, 17.5f, 19.5f, strokePaint)
                    canvas.drawLine(17.5f, 4.5f, 6.5f, 19.5f, strokePaint)
                    canvas.drawLine(4.5f, 12f, 19.5f, 12f, strokePaint)
                }

                R.drawable.ic_toll -> {
                    drawRectShape(4f, 10f, 10f, 19.5f, 1.5f)
                    canvas.drawLine(10f, 11.5f, 20f, 6.5f, strokePaint)
                    canvas.drawLine(3f, 19.5f, 21f, 19.5f, strokePaint)
                }

                R.drawable.ic_avg_zone -> {
                    drawCircleShape(12f, 13f, 6.8f)
                    canvas.drawLine(9.5f, 3.5f, 14.5f, 3.5f, strokePaint)
                    canvas.drawLine(12f, 3.5f, 12f, 6.2f, strokePaint)
                    canvas.drawLine(12f, 13f, 15.2f, 10.2f, strokePaint)
                }

                R.drawable.ic_trash_pin -> {
                    canvas.drawLine(4.5f, 6.5f, 19.5f, 6.5f, strokePaint)
                    val lid = Path().apply { moveTo(9f, 6.5f); lineTo(9.8f, 4f); lineTo(14.2f, 4f); lineTo(15f, 6.5f) }
                    canvas.drawPath(lid, strokePaint)
                    val bin = Path().apply {
                        moveTo(6.5f, 6.5f); lineTo(7.5f, 19.5f); lineTo(16.5f, 19.5f); lineTo(17.5f, 6.5f); close()
                    }
                    drawShape(bin)
                    if (!isFilled) {
                        canvas.drawLine(10.2f, 10f, 10.2f, 16.2f, strokePaint)
                        canvas.drawLine(13.8f, 10f, 13.8f, 16.2f, strokePaint)
                    }
                }

                // ===== MEDIA & PLAYER CONTROLS =====
                R.drawable.ic_prev -> {
                    canvas.drawLine(6f, 6f, 6f, 18f, strokePaint)
                    val tri = Path().apply { moveTo(18f, 6f); lineTo(9.2f, 12f); lineTo(18f, 18f); close() }
                    drawShape(tri)
                }

                R.drawable.ic_next -> {
                    val tri = Path().apply { moveTo(6f, 6f); lineTo(14.8f, 12f); lineTo(6f, 18f); close() }
                    drawShape(tri)
                    canvas.drawLine(18f, 6f, 18f, 18f, strokePaint)
                }

                R.drawable.ic_pause -> {
                    val r = if (sharp) 0f else 1.2f
                    drawRectShape(6.5f, 5.5f, 10.2f, 18.5f, r)
                    drawRectShape(13.8f, 5.5f, 17.5f, 18.5f, r)
                }

                R.drawable.ic_music_note -> {
                    val stem = Path().apply {
                        moveTo(9.5f, 17f); lineTo(9.5f, 6.5f); lineTo(18.5f, 4.5f); lineTo(18.5f, 15f)
                    }
                    canvas.drawPath(stem, strokePaint)
                    drawCircleShape(7.3f, 17f, 2.3f)
                    drawCircleShape(16.3f, 15f, 2.3f)
                }

                R.drawable.ic_shuffle -> {
                    val p1 = Path().apply {
                        moveTo(4f, 7f); lineTo(8.5f, 7f); lineTo(15.5f, 17f); lineTo(20f, 17f)
                    }
                    val p2 = Path().apply {
                        moveTo(4f, 17f); lineTo(8.5f, 17f); lineTo(15.5f, 7f); lineTo(20f, 7f)
                    }
                    canvas.drawPath(p1, strokePaint)
                    canvas.drawPath(p2, strokePaint)
                    // Arrowheads
                    val a1 = Path().apply { moveTo(17.2f, 4.5f); lineTo(20f, 7f); lineTo(17.2f, 9.5f) }
                    val a2 = Path().apply { moveTo(17.2f, 14.5f); lineTo(20f, 17f); lineTo(17.2f, 19.5f) }
                    canvas.drawPath(a1, strokePaint)
                    canvas.drawPath(a2, strokePaint)
                }

                R.drawable.ic_lyrics -> {
                    // Clean synced-lyrics text lines + small note dot
                    canvas.drawLine(4.5f, 6.5f, 19.5f, 6.5f, strokePaint)
                    canvas.drawLine(4.5f, 11.5f, 16.5f, 11.5f, strokePaint)
                    canvas.drawLine(4.5f, 16.5f, 12.5f, 16.5f, strokePaint)
                    drawCircleShape(17.5f, 16.5f, 2.1f)
                }

                R.drawable.ic_thumb_up -> {
                    val cuff = Path().apply {
                        moveTo(4.5f, 10.5f); lineTo(7.8f, 10.5f); lineTo(7.8f, 19.5f); lineTo(4.5f, 19.5f); close()
                    }
                    val hand = Path().apply {
                        moveTo(8.5f, 10.5f)
                        lineTo(12.2f, 4.5f)
                        quadTo(14.6f, 4.5f, 14.2f, 7.6f)
                        lineTo(13.6f, 10f)
                        lineTo(18.2f, 10f)
                        quadTo(20f, 10f, 19.6f, 12.2f)
                        lineTo(18.5f, 17.8f)
                        quadTo(18.1f, 19.5f, 16.2f, 19.5f)
                        lineTo(8.5f, 19.5f)
                        close()
                    }
                    drawShape(cuff)
                    drawShape(hand)
                }

                R.drawable.ic_thumb_down -> {
                    val cuff = Path().apply {
                        moveTo(19.5f, 13.5f); lineTo(16.2f, 13.5f); lineTo(16.2f, 4.5f); lineTo(19.5f, 4.5f); close()
                    }
                    val hand = Path().apply {
                        moveTo(15.5f, 13.5f)
                        lineTo(11.8f, 19.5f)
                        quadTo(9.4f, 19.5f, 9.8f, 16.4f)
                        lineTo(10.4f, 14f)
                        lineTo(5.8f, 14f)
                        quadTo(4f, 14f, 4.4f, 11.8f)
                        lineTo(5.5f, 6.2f)
                        quadTo(5.9f, 4.5f, 7.8f, 4.5f)
                        lineTo(15.5f, 4.5f)
                        close()
                    }
                    drawShape(cuff)
                    drawShape(hand)
                }

                R.drawable.ic_car_mode -> {
                    // Front-view car icon (roof/cabin + body + headlights + tires)
                    val cabin = Path().apply {
                        moveTo(5.6f, 11.2f)
                        lineTo(7.4f, 6.4f)
                        quadTo(8.0f, 5.2f, 9.4f, 5.2f)
                        lineTo(14.6f, 5.2f)
                        quadTo(16.0f, 5.2f, 16.6f, 6.4f)
                        lineTo(18.4f, 11.2f)
                        close()
                    }
                    drawShape(cabin, allowFill = isDuotone)
                    drawRectShape(4.0f, 11.0f, 20.0f, 16.6f, 2.0f)
                    drawCircleShape(7.2f, 13.8f, 1.15f, forceFill = !isFilled)
                    drawCircleShape(16.8f, 13.8f, 1.15f, forceFill = !isFilled)
                    canvas.drawLine(6.2f, 16.8f, 6.2f, 19.2f, strokePaint)
                    canvas.drawLine(17.8f, 16.8f, 17.8f, 19.2f, strokePaint)
                }

                R.drawable.ic_nav_arrow_mode -> {
                    // Crisp navigation chevron arrow pointing upward
                    val arrow = Path().apply {
                        moveTo(12f, 3.6f)
                        lineTo(19.2f, 19.6f)
                        lineTo(12f, 16.0f)
                        lineTo(4.8f, 19.6f)
                        close()
                    }
                    drawShape(arrow)
                }

                R.drawable.ic_cube_3d -> {
                    // Isometric 3D cube (outer hexagon + inner Y-edges)
                    val hex = Path().apply {
                        moveTo(12f, 3.2f)
                        lineTo(19.6f, 7.6f)
                        lineTo(19.6f, 16.4f)
                        lineTo(12f, 20.8f)
                        lineTo(4.4f, 16.4f)
                        lineTo(4.4f, 7.6f)
                        close()
                    }
                    drawShape(hex, allowFill = isDuotone)
                    canvas.drawLine(4.4f, 7.6f, 12f, 12f, strokePaint)
                    canvas.drawLine(19.6f, 7.6f, 12f, 12f, strokePaint)
                    canvas.drawLine(12f, 12f, 12f, 20.8f, strokePaint)
                }

                R.drawable.ic_radio -> {
                    // Center broadcast dot + symmetric radio waves (Mix / Radio)
                    fillPaint.color = fgColor
                    canvas.drawCircle(12f, 12f, 2.0f, fillPaint)
                    canvas.drawArc(RectF(7.2f, 7.2f, 16.8f, 16.8f), 135f, 90f, false, strokePaint)
                    canvas.drawArc(RectF(7.2f, 7.2f, 16.8f, 16.8f), -45f, 90f, false, strokePaint)
                    canvas.drawArc(RectF(3.2f, 3.2f, 20.8f, 20.8f), 135f, 90f, false, strokePaint)
                    canvas.drawArc(RectF(3.2f, 3.2f, 20.8f, 20.8f), -45f, 90f, false, strokePaint)
                }

                else -> {
                    drawCircleShape(12f, 12f, 6f)
                }
            }

            canvas.restore()
        }
    }
}
