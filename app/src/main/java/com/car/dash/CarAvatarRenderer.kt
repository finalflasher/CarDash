package com.car.dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * Ultra-fast, zero-lag Low-Poly 3D Top-Down Vehicle Avatar Renderer.
 * Generates high-DPI faceted 3D-shaded bitmaps pointing North (0 deg) so osmdroid
 * smoothly rotates them with GPS bearing at 60fps on Android 9 headunits.
 */
object CarAvatarRenderer {

    private fun poly(c: Canvas, p: Paint, vararg pts: Float) {
        val path = Path()
        path.moveTo(pts[0], pts[1])
        var i = 2
        while (i + 1 < pts.size) {
            path.lineTo(pts[i], pts[i + 1])
            i += 2
        }
        path.close()
        c.drawPath(path, p)
    }

    fun render(ctx: Context, style: CarAvatarStyle): Bitmap {
        val sz = AppConfig.dp(ctx, 56, applyUiScale = false).coerceAtLeast(88)
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = sz.toFloat()

        when (style) {
            CarAvatarStyle.ARROW -> drawNavArrow(c, s)
            CarAvatarStyle.HATCHBACK -> drawLowPolyCar(
                c, s,
                bodyBase = 0xFFE2E8F0.toInt(),      // Pearl Silver-White (i20-inspired)
                bodyLight = 0xFFF8FAFC.toInt(),
                bodyMid = 0xFFCBD5E1.toInt(),
                bodyDark = 0xFF94A3B8.toInt(),
                accent = 0xFF2563EB.toInt(),
                halfW = 0.23f,
                frontY = 0.14f,
                rearY = 0.86f,
                windshieldTop = 0.34f,
                windshieldBot = 0.47f,
                roofBot = 0.72f,
                rearGlassBot = 0.81f,
                hasWing = false,
                hasRoofRails = false,
                hasRacingStripe = false
            )
            CarAvatarStyle.SPORTS_COUPE -> drawLowPolyCar(
                c, s,
                bodyBase = 0xFFEF4444.toInt(),      // Crimson Sports Coupe
                bodyLight = 0xFFF87171.toInt(),
                bodyMid = 0xFFDC2626.toInt(),
                bodyDark = 0xFF991B1B.toInt(),
                accent = 0xFFFDE047.toInt(),
                halfW = 0.24f,
                frontY = 0.10f,
                rearY = 0.89f,
                windshieldTop = 0.39f,
                windshieldBot = 0.51f,
                roofBot = 0.67f,
                rearGlassBot = 0.80f,
                hasWing = true,
                hasRoofRails = false,
                hasRacingStripe = true
            )
            CarAvatarStyle.SEDAN -> drawLowPolyCar(
                c, s,
                bodyBase = 0xFF3B82F6.toInt(),      // Metallic Sapphire Sedan
                bodyLight = 0xFF60A5FA.toInt(),
                bodyMid = 0xFF2563EB.toInt(),
                bodyDark = 0xFF1E40AF.toInt(),
                accent = 0xFF38BDF8.toInt(),
                halfW = 0.22f,
                frontY = 0.10f,
                rearY = 0.90f,
                windshieldTop = 0.34f,
                windshieldBot = 0.46f,
                roofBot = 0.66f,
                rearGlassBot = 0.77f,
                hasWing = false,
                hasRoofRails = false,
                hasRacingStripe = false
            )
            CarAvatarStyle.SUV -> drawLowPolyCar(
                c, s,
                bodyBase = 0xFF64748B.toInt(),      // Titanium Graphite SUV
                bodyLight = 0xFF94A3B8.toInt(),
                bodyMid = 0xFF475569.toInt(),
                bodyDark = 0xFF334155.toInt(),
                accent = 0xFF38BDF8.toInt(),
                halfW = 0.26f,
                frontY = 0.11f,
                rearY = 0.89f,
                windshieldTop = 0.33f,
                windshieldBot = 0.44f,
                roofBot = 0.78f,
                rearGlassBot = 0.85f,
                hasWing = false,
                hasRoofRails = true,
                hasRacingStripe = false
            )
        }
        return bmp
    }

    private fun drawNavArrow(c: Canvas, s: Float) {
        val cx = s * 0.5f
        val cy = s * 0.5f
        val r = s * 0.42f

        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, r, 0x6638BDF8, 0x001A73E8, Shader.TileMode.CLAMP)
        }
        c.drawCircle(cx, cy, r, halo)

        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
        poly(c, shadow,
            cx, cy - r * 0.82f + s * 0.03f,
            cx + r * 0.66f, cy + r * 0.64f + s * 0.03f,
            cx, cy + r * 0.28f + s * 0.03f,
            cx - r * 0.66f, cy + r * 0.64f + s * 0.03f
        )

        // Left bright cyan facet
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF38BDF8.toInt() }
        poly(c, leftPaint,
            cx, cy - r * 0.84f,
            cx, cy + r * 0.26f,
            cx - r * 0.66f, cy + r * 0.62f
        )
        // Right deep cobalt facet
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1D4ED8.toInt() }
        poly(c, rightPaint,
            cx, cy - r * 0.84f,
            cx + r * 0.66f, cy + r * 0.62f,
            cx, cy + r * 0.26f
        )
        // Crisp white edge
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = s * 0.045f
            strokeJoin = Paint.Join.ROUND
        }
        val outline = Path().apply {
            moveTo(cx, cy - r * 0.84f)
            lineTo(cx + r * 0.66f, cy + r * 0.62f)
            lineTo(cx, cy + r * 0.26f)
            lineTo(cx - r * 0.66f, cy + r * 0.62f)
            close()
        }
        c.drawPath(outline, stroke)
    }

    private fun drawLowPolyCar(
        c: Canvas,
        s: Float,
        bodyBase: Int,
        bodyLight: Int,
        bodyMid: Int,
        bodyDark: Int,
        accent: Int,
        halfW: Float,
        frontY: Float,
        rearY: Float,
        windshieldTop: Float,
        windshieldBot: Float,
        roofBot: Float,
        rearGlassBot: Float,
        hasWing: Boolean,
        hasRoofRails: Boolean,
        hasRacingStripe: Boolean
    ) {
        val cx = s * 0.5f
        val hw = s * halfW
        val fy = s * frontY
        val ry = s * rearY
        val noseW = hw * 0.72f
        val rearW = hw * 0.84f
        val shoulderFrontY = fy + (ry - fy) * 0.14f
        val shoulderRearY = ry - (ry - fy) * 0.12f

        // 1. Soft Ambient Ground Shadow + Headlight Cone Glow
        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(cx, fy, cx, fy - s * 0.13f, 0x66FEF9C3, 0x00FEF9C3, Shader.TileMode.CLAMP)
        }
        poly(c, beamPaint,
            cx - noseW * 0.92f, fy + s * 0.01f,
            cx - noseW * 1.45f, (fy - s * 0.12f).coerceAtLeast(1f),
            cx - noseW * 0.18f, (fy - s * 0.12f).coerceAtLeast(1f),
            cx - noseW * 0.28f, fy + s * 0.01f
        )
        poly(c, beamPaint,
            cx + noseW * 0.28f, fy + s * 0.01f,
            cx + noseW * 0.18f, (fy - s * 0.12f).coerceAtLeast(1f),
            cx + noseW * 1.45f, (fy - s * 0.12f).coerceAtLeast(1f),
            cx + noseW * 0.92f, fy + s * 0.01f
        )

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
        c.drawRoundRect(
            RectF(cx - hw * 1.12f, fy + s * 0.02f, cx + hw * 1.16f, ry + s * 0.045f),
            hw * 0.42f, hw * 0.42f, shadowPaint
        )

        // 2. Wheels / Subtle Side Mirror Low-Poly Protrusions
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bodyDark }
        val mirrorY = s * (windshieldTop + 0.03f)
        poly(c, mirrorPaint,
            cx - hw * 0.96f, mirrorY,
            cx - hw * 1.24f, mirrorY + s * 0.025f,
            cx - hw * 1.16f, mirrorY + s * 0.06f,
            cx - hw * 0.96f, mirrorY + s * 0.045f
        )
        poly(c, mirrorPaint,
            cx + hw * 0.96f, mirrorY,
            cx + hw * 1.24f, mirrorY + s * 0.025f,
            cx + hw * 1.16f, mirrorY + s * 0.06f,
            cx + hw * 0.96f, mirrorY + s * 0.045f
        )

        // 3. Base Low-Poly Chassis Silhouette
        val pBase = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bodyBase }
        poly(c, pBase,
            cx - noseW, fy,
            cx + noseW, fy,
            cx + hw, shoulderFrontY,
            cx + hw, shoulderRearY,
            cx + rearW, ry,
            cx - rearW, ry,
            cx - hw, shoulderRearY,
            cx - hw, shoulderFrontY
        )

        // 4. Faceted 3D Directional Shading (Left sunlit facets vs Right shaded facets)
        val pLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bodyLight }
        val pMid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bodyMid }
        val pDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bodyDark }

        // Hood left facet (bright)
        poly(c, pLight,
            cx - noseW, fy,
            cx, fy,
            cx, s * windshieldTop,
            cx - hw * 0.84f, s * windshieldTop,
            cx - hw, shoulderFrontY
        )
        // Hood right facet (medium)
        poly(c, pMid,
            cx, fy,
            cx + noseW, fy,
            cx + hw, shoulderFrontY,
            cx + hw * 0.84f, s * windshieldTop,
            cx, s * windshieldTop
        )
        // Left side fender bevel (bright)
        poly(c, pLight,
            cx - hw, shoulderFrontY,
            cx - hw * 0.78f, s * windshieldTop,
            cx - hw * 0.78f, s * rearGlassBot,
            cx - hw, shoulderRearY
        )
        // Right side fender bevel (dark 3D shadow)
        poly(c, pDark,
            cx + hw, shoulderFrontY,
            cx + hw, shoulderRearY,
            cx + hw * 0.78f, s * rearGlassBot,
            cx + hw * 0.78f, s * windshieldTop
        )
        // Rear deck facet
        poly(c, pDark,
            cx - hw * 0.82f, s * rearGlassBot,
            cx + hw * 0.82f, s * rearGlassBot,
            cx + rearW, ry,
            cx - rearW, ry
        )

        // Optional racing stripe on Sports Coupe hood & roof
        if (hasRacingStripe) {
            val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
            val sw = hw * 0.14f
            c.drawRect(cx - sw * 1.4f, fy + s * 0.01f, cx - sw * 0.25f, ry - s * 0.01f, stripePaint)
            c.drawRect(cx + sw * 0.25f, fy + s * 0.01f, cx + sw * 1.4f, ry - s * 0.01f, stripePaint)
        }

        // 5. Low-Poly Cabin Glass (Dark Smoked Panoramic Windshield + Side Windows + Rear Glass)
        val glassMain = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0F172A.toInt() }
        val glassSpec = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF334155.toInt() }

        // Front Windshield (trapezoid)
        poly(c, glassMain,
            cx - hw * 0.78f, s * windshieldTop,
            cx + hw * 0.78f, s * windshieldTop,
            cx + hw * 0.64f, s * windshieldBot,
            cx - hw * 0.64f, s * windshieldBot
        )
        // Low-poly diagonal specular reflection on left windshield
        poly(c, glassSpec,
            cx - hw * 0.74f, s * windshieldTop,
            cx - hw * 0.08f, s * windshieldTop,
            cx - hw * 0.22f, s * windshieldBot,
            cx - hw * 0.61f, s * windshieldBot
        )
        // Side glass strips
        poly(c, glassMain,
            cx - hw * 0.79f, s * (windshieldTop + 0.03f),
            cx - hw * 0.66f, s * windshieldBot,
            cx - hw * 0.66f, s * roofBot,
            cx - hw * 0.78f, s * (rearGlassBot - 0.02f)
        )
        poly(c, glassMain,
            cx + hw * 0.79f, s * (windshieldTop + 0.03f),
            cx + hw * 0.78f, s * (rearGlassBot - 0.02f),
            cx + hw * 0.66f, s * roofBot,
            cx + hw * 0.66f, s * windshieldBot
        )
        // Rear glass
        poly(c, glassMain,
            cx - hw * 0.64f, s * roofBot,
            cx + hw * 0.64f, s * roofBot,
            cx + hw * 0.74f, s * rearGlassBot,
            cx - hw * 0.74f, s * rearGlassBot
        )

        // 6. Roof Crown (Faceted Two-Tone 3D Roof)
        val roofW = hw * 0.62f
        poly(c, pLight,
            cx - roofW, s * windshieldBot,
            cx, s * windshieldBot,
            cx, s * roofBot,
            cx - roofW * 0.96f, s * roofBot
        )
        poly(c, pBase,
            cx, s * windshieldBot,
            cx + roofW, s * windshieldBot,
            cx + roofW * 0.96f, s * roofBot,
            cx, s * roofBot
        )

        // Optional SUV roof rails
        if (hasRoofRails) {
            val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFCBD5E1.toInt()
                strokeWidth = s * 0.024f
                strokeCap = Paint.Cap.ROUND
            }
            c.drawLine(cx - roofW * 0.85f, s * (windshieldBot + 0.02f), cx - roofW * 0.85f, s * (roofBot - 0.02f), railPaint)
            c.drawLine(cx + roofW * 0.85f, s * (windshieldBot + 0.02f), cx + roofW * 0.85f, s * (roofBot - 0.02f), railPaint)
        }

        // Optional Sports Coupe Rear Aero Wing
        if (hasWing) {
            val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF111827.toInt() }
            c.drawRoundRect(
                RectF(cx - hw * 0.96f, ry - s * 0.075f, cx + hw * 0.96f, ry - s * 0.02f),
                s * 0.015f, s * 0.015f, wingPaint
            )
        }

        // 7. Glowing LED Headlights & Red Tail-lights
        val headLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFEF9C3.toInt() }
        c.drawRoundRect(RectF(cx - noseW * 0.94f, fy, cx - noseW * 0.34f, fy + s * 0.045f), 4f, 4f, headLight)
        c.drawRoundRect(RectF(cx + noseW * 0.34f, fy, cx + noseW * 0.94f, fy + s * 0.045f), 4f, 4f, headLight)

        val tailLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF1E1E.toInt() }
        c.drawRoundRect(RectF(cx - rearW * 0.92f, ry - s * 0.032f, cx - rearW * 0.30f, ry), 4f, 4f, tailLight)
        c.drawRoundRect(RectF(cx + rearW * 0.30f, ry - s * 0.032f, cx + rearW * 0.92f, ry), 4f, 4f, tailLight)

        // Subtle crisp perimeter rim highlight so car pops on both dark & light maps
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent))
            style = Paint.Style.STROKE
            strokeWidth = s * 0.016f
            strokeJoin = Paint.Join.ROUND
        }
        val outline = Path().apply {
            moveTo(cx - noseW, fy)
            lineTo(cx + noseW, fy)
            lineTo(cx + hw, shoulderFrontY)
            lineTo(cx + hw, shoulderRearY)
            lineTo(cx + rearW, ry)
            lineTo(cx - rearW, ry)
            lineTo(cx - hw, shoulderRearY)
            lineTo(cx - hw, shoulderFrontY)
            close()
        }
        c.drawPath(outline, rimPaint)
    }
}
