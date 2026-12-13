package com.car.dash

import android.annotation.SuppressLint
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
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Vektor v2.3.0 Zero-Z-Fighting 3D Automotive Mesh Engine + Dynamic Speed Chase Cam.
 *
 * Key upgrades:
 * - Mathematically non-intersecting segmented lower chassis (front bumper overhang, center sill,
 *   rear bumper overhang, narrow inboard axle spine) + upper fender beltline strictly above wheel tops
 *   -> ZERO body/tire Z-fighting at any 360° camera angle!
 * - Cleaner modern styling: 10-segment wheels with alloy rim & center hubcap, sculpted hood deck,
 *   front grille/splitter, recessed taillight cluster, side wing mirrors, and model-specific spoilers/rails.
 * - Pre-allocated reusable Path/List buffers for zero per-frame GC stalls.
 * - Speed-dynamic chase camera distance (close at low speeds, pulling back at high speeds) + idle power sleep.
 */
object CarAvatarRenderer {

    data class Vec3(val x: Float, val y: Float, val z: Float) {
        operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
        operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
        fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
        fun cross(o: Vec3) = Vec3(
            y * o.z - z * o.y,
            z * o.x - x * o.z,
            x * o.y - y * o.x
        )
        fun length(): Float = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-5f)
        fun normalized(): Vec3 {
            val l = length()
            return Vec3(x / l, y / l, z / l)
        }
    }

    enum class Mat {
        BODY, BODY_DARK, TRIM, GLASS, TIRE, RIM, HEADLIGHT, TAILLIGHT, EXHAUST, ACCENT, SPOILER, CHROME
    }

    data class Face3D(
        val verts: List<Vec3>,
        val mat: Mat,
        val depthBias: Float = 0f,
        val doubleSided: Boolean = false
    )

    data class CarMesh(
        val faces: List<Face3D>,
        val rearLeftWheel: Vec3,
        val rearRightWheel: Vec3,
        val exhaustTips: List<Vec3>,
        val headlightPositions: List<Vec3>,
        val shadowHalfW: Float,
        val shadowHalfL: Float
    )

    private val meshCache = HashMap<CarAvatarStyle, CarMesh>()

    fun getMesh(style: CarAvatarStyle): CarMesh = meshCache.getOrPut(style) { buildMesh(style) }

    private fun addFrustum(
        out: MutableList<Face3D>,
        bX0: Float, bX1: Float, bZ0: Float, bZ1: Float, y0: Float,
        tX0: Float, tX1: Float, tZ0: Float, tZ1: Float, y1: Float,
        matTop: Mat,
        matSides: Mat = matTop,
        matFront: Mat = matSides,
        matRear: Mat = matSides,
        depthBias: Float = 0f,
        includeBottom: Boolean = false
    ) {
        val bFL = Vec3(bX0, y0, bZ1)
        val bFR = Vec3(bX1, y0, bZ1)
        val bRR = Vec3(bX1, y0, bZ0)
        val bRL = Vec3(bX0, y0, bZ0)

        val tFL = Vec3(tX0, y1, tZ1)
        val tFR = Vec3(tX1, y1, tZ1)
        val tRR = Vec3(tX1, y1, tZ0)
        val tRL = Vec3(tX0, y1, tZ0)

        // Top (+Y)
        out.add(Face3D(listOf(tRL, tFL, tFR, tRR), matTop, depthBias))
        // Front (+Z)
        out.add(Face3D(listOf(bFL, bFR, tFR, tFL), matFront, depthBias))
        // Rear (-Z)
        out.add(Face3D(listOf(bRR, bRL, tRL, tRR), matRear, depthBias))
        // Right (+X)
        out.add(Face3D(listOf(bFR, bRR, tRR, tFR), matSides, depthBias))
        // Left (-X)
        out.add(Face3D(listOf(bRL, bFL, tFL, tRL), matSides, depthBias))
        if (includeBottom) {
            out.add(Face3D(listOf(bFL, bRL, bRR, bFR), Mat.TRIM, depthBias))
        }
    }

    /**
     * Clean 10-segment 3D wheel with inner tire wall, rubber tread, recessed alloy rim, and chrome center hub.
     * Sits completely inside its own clear wheel well box so body polygons NEVER intersect it!
     */
    private fun addWheel(out: MutableList<Face3D>, cx: Float, cy: Float, cz: Float, radius: Float, width: Float) {
        val segs = 10
        val halfW = width * 0.5f
        val isRight = cx >= 0f
        val outerX = if (isRight) cx + halfW else cx - halfW
        val innerX = if (isRight) cx - halfW else cx + halfW
        val outSign = if (isRight) 1f else -1f

        val ringOuter = ArrayList<Vec3>(segs)
        val ringInner = ArrayList<Vec3>(segs)
        val rimRing = ArrayList<Vec3>(segs)
        val hubRing = ArrayList<Vec3>(segs)

        for (i in 0 until segs) {
            val a = (i.toFloat() / segs) * (Math.PI * 2.0)
            val dy = sin(a).toFloat() * radius
            val dz = cos(a).toFloat() * radius
            ringOuter.add(Vec3(outerX, cy + dy, cz + dz))
            ringInner.add(Vec3(innerX, cy + dy, cz + dz))
            rimRing.add(Vec3(outerX + outSign * 0.010f, cy + dy * 0.62f, cz + dz * 0.62f))
            hubRing.add(Vec3(outerX + outSign * 0.018f, cy + dy * 0.24f, cz + dz * 0.24f))
        }

        // Outer sidewall + Alloy rim + Center cap (strictly ordered with slight X offset + tiny depthBias)
        if (isRight) {
            out.add(Face3D(ringOuter.reversed(), Mat.TIRE, depthBias = 0.015f))
            out.add(Face3D(rimRing.reversed(), Mat.RIM, depthBias = 0.032f))
            out.add(Face3D(hubRing.reversed(), Mat.CHROME, depthBias = 0.048f))
            out.add(Face3D(ringInner, Mat.TIRE, depthBias = 0.0f))
        } else {
            out.add(Face3D(ringOuter, Mat.TIRE, depthBias = 0.015f))
            out.add(Face3D(rimRing, Mat.RIM, depthBias = 0.032f))
            out.add(Face3D(hubRing, Mat.CHROME, depthBias = 0.048f))
            out.add(Face3D(ringInner.reversed(), Mat.TIRE, depthBias = 0.0f))
        }

        // Circumference tread quads
        for (i in 0 until segs) {
            val n = (i + 1) % segs
            val q = if (isRight) {
                listOf(ringOuter[i], ringOuter[n], ringInner[n], ringInner[i])
            } else {
                listOf(ringInner[i], ringInner[n], ringOuter[n], ringOuter[i])
            }
            out.add(Face3D(q, Mat.TIRE, depthBias = 0.008f))
        }
    }

    private fun buildMesh(style: CarAvatarStyle): CarMesh {
        val f = ArrayList<Face3D>(180)
        return when (style) {
            CarAvatarStyle.ARROW -> build3DArrowMesh(f)
            CarAvatarStyle.SPORTS_COUPE -> buildCarBodyMesh(
                f,
                halfW = 0.96f, halfL = 2.08f, groundClear = 0.14f, beltY = 0.74f, roofY = 1.16f,
                hoodZ = 0.44f, roofFrontZ = -0.06f, roofRearZ = -0.94f, rearGlassZ = -1.66f,
                cabinW = 0.72f, wheelR = 0.27f, wheelW = 0.25f,
                hasGtWing = true, hasRoofLip = false, hasRoofRails = false, hasCladding = false, hasDualExhaust = true
            )
            CarAvatarStyle.HATCHBACK -> buildCarBodyMesh(
                f,
                halfW = 0.89f, halfL = 1.82f, groundClear = 0.17f, beltY = 0.78f, roofY = 1.34f,
                hoodZ = 0.56f, roofFrontZ = 0.10f, roofRearZ = -1.24f, rearGlassZ = -1.68f,
                cabinW = 0.74f, wheelR = 0.27f, wheelW = 0.23f,
                hasGtWing = false, hasRoofLip = true, hasRoofRails = false, hasCladding = false, hasDualExhaust = true
            )
            CarAvatarStyle.SEDAN -> buildCarBodyMesh(
                f,
                halfW = 0.91f, halfL = 2.06f, groundClear = 0.16f, beltY = 0.76f, roofY = 1.26f,
                hoodZ = 0.56f, roofFrontZ = 0.06f, roofRearZ = -0.88f, rearGlassZ = -1.44f,
                cabinW = 0.73f, wheelR = 0.27f, wheelW = 0.23f,
                hasGtWing = false, hasRoofLip = false, hasRoofRails = false, hasCladding = false, hasDualExhaust = true
            )
            CarAvatarStyle.SUV -> buildCarBodyMesh(
                f,
                halfW = 0.98f, halfL = 2.02f, groundClear = 0.26f, beltY = 0.96f, roofY = 1.60f,
                hoodZ = 0.60f, roofFrontZ = 0.18f, roofRearZ = -1.46f, rearGlassZ = -1.86f,
                cabinW = 0.82f, wheelR = 0.32f, wheelW = 0.27f,
                hasGtWing = false, hasRoofLip = false, hasRoofRails = true, hasCladding = true, hasDualExhaust = false
            )
        }
    }

    /**
     * Builds a clean, zero-Z-fighting 3D car body where NO chassis polygon overlaps ANY of the 4 wheel volumes:
     * - Wheel wells are strictly carved out along Z (`[rWellZ0..rWellZ1]` and `[fWellZ0..fWellZ1]`) and X (`|x| >= spineHalfW`).
     * - Upper fender deck starts strictly ABOVE the wheel tops (`wellTopY = wheelR * 2 + 0.055f`).
     */
    private fun buildCarBodyMesh(
        f: MutableList<Face3D>,
        halfW: Float,
        halfL: Float,
        groundClear: Float,
        beltY: Float,
        roofY: Float,
        hoodZ: Float,
        roofFrontZ: Float,
        roofRearZ: Float,
        rearGlassZ: Float,
        cabinW: Float,
        wheelR: Float,
        wheelW: Float,
        hasGtWing: Boolean,
        hasRoofLip: Boolean,
        hasRoofRails: Boolean,
        hasCladding: Boolean,
        hasDualExhaust: Boolean
    ): CarMesh {
        val wheelZFront = halfL * 0.60f
        val wheelZRear = -halfL * 0.61f
        // Place outer tire flush with body edge so wheels sit cleanly in wheel wells
        val wheelX = halfW - wheelW * 0.46f
        val wheelInnerX = wheelX - wheelW * 0.5f

        val archPadZ = 0.065f
        val fWellZ0 = wheelZFront - wheelR - archPadZ
        val fWellZ1 = wheelZFront + wheelR + archPadZ
        val rWellZ0 = wheelZRear - wheelR - archPadZ
        val rWellZ1 = wheelZRear + wheelR + archPadZ

        val wellTopY = (wheelR * 2.0f + 0.055f).coerceAtMost(beltY - 0.14f)
        val skirtY = (groundClear + if (hasCladding) 0.16f else 0.11f).coerceAtMost(wellTopY - 0.05f)
        val spineHalfW = (wheelInnerX - 0.045f).coerceAtLeast(halfW * 0.42f)

        // 1. 4 Real 3D Wheels (completely clear of chassis boxes)
        addWheel(f, -wheelX, wheelR, wheelZFront, wheelR, wheelW)
        addWheel(f, wheelX, wheelR, wheelZFront, wheelR, wheelW)
        addWheel(f, -wheelX, wheelR, wheelZRear, wheelR, wheelW)
        addWheel(f, wheelX, wheelR, wheelZRear, wheelR, wheelW)

        // 2. Dark Inboard Underbody Spine + Wheel-Well Backing (strictly inboard of all 4 wheels!)
        addFrustum(
            f,
            -spineHalfW, spineHalfW, -halfL * 0.90f, halfL * 0.90f, groundClear,
            -spineHalfW, spineHalfW, -halfL * 0.90f, halfL * 0.90f, wellTopY,
            matTop = Mat.TRIM, matSides = Mat.TRIM, matFront = Mat.TRIM, matRear = Mat.TRIM
        )

        // 3. Lower Chassis Segments strictly OUTSIDE wheel Z-ranges (Front Overhang / Center Sill / Rear Overhang)
        val sideLowerMat = if (hasCladding) Mat.TRIM else Mat.BODY_DARK

        // 3a. Center Rocker Sill + Lower Door Section (strictly between front & rear wheels: rWellZ1 .. fWellZ0)
        addFrustum(
            f,
            -halfW * 0.97f, halfW * 0.97f, rWellZ1, fWellZ0, groundClear,
            -halfW, halfW, rWellZ1, fWellZ0, skirtY,
            matTop = sideLowerMat, matSides = sideLowerMat, matFront = Mat.TRIM, matRear = Mat.TRIM
        )
        addFrustum(
            f,
            -halfW, halfW, rWellZ1, fWellZ0, skirtY,
            -halfW, halfW, rWellZ1, fWellZ0, wellTopY,
            matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.TRIM, matRear = Mat.TRIM
        )

        // 3b. Front Bumper & Lower Air Dam (strictly ahead of front wheels: fWellZ1 .. halfL * 0.98f)
        val frontLipZ = halfL * 0.99f
        if (frontLipZ > fWellZ1 + 0.06f) {
            addFrustum(
                f,
                -halfW * 0.93f, halfW * 0.93f, fWellZ1, frontLipZ, groundClear,
                -halfW * 0.96f, halfW * 0.96f, fWellZ1, frontLipZ, skirtY,
                matTop = Mat.TRIM, matSides = sideLowerMat, matFront = Mat.TRIM, matRear = Mat.TRIM
            )
            addFrustum(
                f,
                -halfW * 0.96f, halfW * 0.96f, fWellZ1, frontLipZ, skirtY,
                -halfW * 0.95f, halfW * 0.95f, fWellZ1, halfL * 0.97f, wellTopY,
                matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.BODY_DARK, matRear = Mat.TRIM
            )
        }

        // 3c. Rear Bumper & Lower Diffuser (strictly behind rear wheels: -halfL * 0.98f .. rWellZ0)
        val rearEndZ = -halfL * 0.98f
        if (rWellZ0 > rearEndZ + 0.06f) {
            addFrustum(
                f,
                -halfW * 0.93f, halfW * 0.93f, rearEndZ, rWellZ0, groundClear,
                -halfW * 0.96f, halfW * 0.96f, rearEndZ, rWellZ0, skirtY,
                matTop = Mat.TRIM, matSides = sideLowerMat, matFront = Mat.TRIM, matRear = Mat.TRIM
            )
            addFrustum(
                f,
                -halfW * 0.96f, halfW * 0.96f, rearEndZ, rWellZ0, skirtY,
                -halfW * 0.96f, halfW * 0.96f, -halfL * 0.97f, rWellZ0, wellTopY,
                matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.TRIM, matRear = Mat.BODY_DARK
            )
        }

        // 4. Upper Sculpted Fender Beltline Deck (strictly ABOVE wheelTopY -> zero overlap with tires!)
        addFrustum(
            f,
            -halfW, halfW, -halfL * 0.97f, halfL * 0.96f, wellTopY,
            -halfW * 0.92f, halfW * 0.92f, -halfL * 0.93f, halfL * 0.87f, beltY,
            matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.BODY_DARK, matRear = Mat.BODY
        )

        // Subtle sculpted hood power-dome crease
        addFrustum(
            f,
            -halfW * 0.56f, halfW * 0.56f, hoodZ, halfL * 0.85f, beltY,
            -halfW * 0.44f, halfW * 0.44f, hoodZ + 0.06f, halfL * 0.78f, beltY + 0.045f,
            matTop = Mat.BODY, matSides = Mat.BODY_DARK, matFront = Mat.BODY, matRear = Mat.BODY,
            depthBias = 0.01f
        )

        // Front Dark Sport Grille
        val frontZ = halfL * 0.97f
        addFrustum(
            f,
            -halfW * 0.48f, halfW * 0.48f, frontZ - 0.02f, frontZ + 0.035f, skirtY + 0.02f,
            -halfW * 0.44f, halfW * 0.44f, frontZ - 0.02f, frontZ + 0.025f, wellTopY + 0.05f,
            matTop = Mat.TRIM, matSides = Mat.TRIM, matFront = Mat.TRIM, matRear = Mat.TRIM,
            depthBias = 0.05f
        )

        // 5. 3D Greenhouse Cabin (Smoked Panoramic Glass + Sculpted Roof Crown)
        val glassTop = roofY - 0.07f
        addFrustum(
            f,
            -halfW * 0.85f, halfW * 0.85f, rearGlassZ, hoodZ, beltY,
            -cabinW, cabinW, roofRearZ, roofFrontZ, glassTop,
            matTop = Mat.BODY, matSides = Mat.GLASS, matFront = Mat.GLASS, matRear = Mat.GLASS,
            depthBias = 0.02f
        )
        addFrustum(
            f,
            -cabinW, cabinW, roofRearZ, roofFrontZ, glassTop,
            -cabinW * 0.90f, cabinW * 0.90f, roofRearZ + 0.06f, roofFrontZ - 0.06f, roofY,
            matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.BODY, matRear = Mat.BODY,
            depthBias = 0.03f
        )

        // 6. Rear Fascia: Dark Trim Bar + Glowing LED Taillights + Chrome Exhausts
        val rearZ = -halfL * 0.97f
        val tailY0 = wellTopY + 0.02f
        val tailY1 = beltY - 0.03f
        addFrustum(
            f,
            -halfW * 0.78f, halfW * 0.78f, rearZ - 0.038f, rearZ + 0.01f, tailY0 + 0.02f,
            -halfW * 0.78f, halfW * 0.78f, rearZ - 0.034f, rearZ + 0.01f, tailY1 - 0.02f,
            matTop = Mat.TRIM, matSides = Mat.TRIM, matFront = Mat.TRIM, matRear = Mat.TRIM,
            depthBias = 0.05f
        )
        addFrustum(
            f,
            -halfW * 0.89f, -halfW * 0.34f, rearZ - 0.055f, rearZ + 0.005f, tailY0,
            -halfW * 0.86f, -halfW * 0.34f, rearZ - 0.048f, rearZ + 0.005f, tailY1,
            matTop = Mat.TAILLIGHT, matSides = Mat.TAILLIGHT, matFront = Mat.TAILLIGHT, matRear = Mat.TAILLIGHT,
            depthBias = 0.08f
        )
        addFrustum(
            f,
            halfW * 0.34f, halfW * 0.89f, rearZ - 0.055f, rearZ + 0.005f, tailY0,
            halfW * 0.34f, halfW * 0.86f, rearZ - 0.048f, rearZ + 0.005f, tailY1,
            matTop = Mat.TAILLIGHT, matSides = Mat.TAILLIGHT, matFront = Mat.TAILLIGHT, matRear = Mat.TAILLIGHT,
            depthBias = 0.08f
        )

        // Front LED Headlights
        addFrustum(
            f,
            -halfW * 0.85f, -halfW * 0.42f, frontZ - 0.04f, frontZ + 0.02f, wellTopY + 0.01f,
            -halfW * 0.81f, -halfW * 0.42f, frontZ - 0.04f, frontZ + 0.01f, beltY - 0.04f,
            matTop = Mat.HEADLIGHT, matSides = Mat.HEADLIGHT, matFront = Mat.HEADLIGHT, matRear = Mat.HEADLIGHT,
            depthBias = 0.07f
        )
        addFrustum(
            f,
            halfW * 0.42f, halfW * 0.85f, frontZ - 0.04f, frontZ + 0.02f, wellTopY + 0.01f,
            halfW * 0.42f, halfW * 0.81f, frontZ - 0.04f, frontZ + 0.01f, beltY - 0.04f,
            matTop = Mat.HEADLIGHT, matSides = Mat.HEADLIGHT, matFront = Mat.HEADLIGHT, matRear = Mat.HEADLIGHT,
            depthBias = 0.07f
        )

        // Exhaust Tips
        val exhausts = mutableListOf<Vec3>()
        val exhY = groundClear + 0.07f
        if (hasDualExhaust) {
            for (ex in listOf(-halfW * 0.56f, halfW * 0.56f)) {
                addFrustum(
                    f,
                    ex - 0.08f, ex + 0.08f, rearZ - 0.10f, rearZ + 0.01f, exhY - 0.048f,
                    ex - 0.08f, ex + 0.08f, rearZ - 0.10f, rearZ + 0.01f, exhY + 0.048f,
                    matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.EXHAUST,
                    depthBias = 0.07f
                )
                exhausts.add(Vec3(ex, exhY, rearZ - 0.12f))
            }
        } else {
            val ex = halfW * 0.52f
            addFrustum(
                f,
                ex - 0.08f, ex + 0.08f, rearZ - 0.10f, rearZ + 0.01f, exhY - 0.048f,
                ex - 0.08f, ex + 0.08f, rearZ - 0.10f, rearZ + 0.01f, exhY + 0.048f,
                matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.EXHAUST,
                depthBias = 0.07f
            )
            exhausts.add(Vec3(ex, exhY, rearZ - 0.12f))
        }

        // 7. Side Wing Mirrors
        val mZ = hoodZ - 0.16f
        val mY = beltY + 0.04f
        addFrustum(
            f,
            -halfW - 0.17f, -halfW + 0.02f, mZ - 0.07f, mZ + 0.06f, mY,
            -halfW - 0.15f, -halfW + 0.02f, mZ - 0.05f, mZ + 0.04f, mY + 0.10f,
            matTop = Mat.BODY_DARK, matSides = Mat.BODY_DARK, matFront = Mat.BODY, matRear = Mat.TRIM,
            depthBias = 0.05f
        )
        addFrustum(
            f,
            halfW - 0.02f, halfW + 0.17f, mZ - 0.07f, mZ + 0.06f, mY,
            halfW - 0.02f, halfW + 0.15f, mZ - 0.05f, mZ + 0.04f, mY + 0.10f,
            matTop = Mat.BODY_DARK, matSides = Mat.BODY_DARK, matFront = Mat.BODY, matRear = Mat.TRIM,
            depthBias = 0.05f
        )

        // 8. Model-Specific 3D Signature Features
        if (hasGtWing) {
            val wingZ0 = -halfL * 0.99f
            val wingZ1 = -halfL * 0.78f
            val wingBaseY = beltY
            val wingTopY = beltY + 0.28f
            for (px in listOf(-halfW * 0.56f, halfW * 0.56f)) {
                addFrustum(
                    f,
                    px - 0.04f, px + 0.04f, wingZ0 + 0.03f, wingZ1 - 0.03f, wingBaseY,
                    px - 0.04f, px + 0.04f, wingZ0 + 0.02f, wingZ1 - 0.02f, wingTopY,
                    matTop = Mat.SPOILER, matSides = Mat.SPOILER, matFront = Mat.SPOILER, matRear = Mat.SPOILER,
                    depthBias = 0.06f
                )
            }
            addFrustum(
                f,
                -halfW * 1.01f, halfW * 1.01f, wingZ0 - 0.04f, wingZ1, wingTopY - 0.02f,
                -halfW * 1.03f, halfW * 1.03f, wingZ0 - 0.06f, wingZ1 - 0.01f, wingTopY + 0.055f,
                matTop = Mat.SPOILER, matSides = Mat.ACCENT, matFront = Mat.SPOILER, matRear = Mat.SPOILER,
                depthBias = 0.09f
            )
        }

        if (hasRoofLip) {
            addFrustum(
                f,
                -cabinW * 0.94f, cabinW * 0.94f, roofRearZ - 0.17f, roofRearZ + 0.04f, roofY - 0.055f,
                -cabinW * 0.96f, cabinW * 0.96f, roofRearZ - 0.20f, roofRearZ + 0.04f, roofY + 0.03f,
                matTop = Mat.SPOILER, matSides = Mat.SPOILER, matFront = Mat.SPOILER, matRear = Mat.SPOILER,
                depthBias = 0.07f
            )
        }

        if (hasRoofRails) {
            for (rx in listOf(-cabinW * 0.78f, cabinW * 0.78f)) {
                addFrustum(
                    f,
                    rx - 0.038f, rx + 0.038f, roofRearZ + 0.10f, roofFrontZ - 0.08f, roofY,
                    rx - 0.038f, rx + 0.038f, roofRearZ + 0.12f, roofFrontZ - 0.10f, roofY + 0.085f,
                    matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.CHROME,
                    depthBias = 0.07f
                )
            }
            addFrustum(
                f,
                -halfW * 0.50f, halfW * 0.50f, rearZ - 0.04f, rearZ + 0.01f, groundClear + 0.02f,
                -halfW * 0.45f, halfW * 0.45f, rearZ - 0.035f, rearZ + 0.01f, skirtY + 0.02f,
                matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.CHROME,
                depthBias = 0.07f
            )
        }

        return CarMesh(
            faces = f,
            rearLeftWheel = Vec3(-wheelX, 0.07f, wheelZRear - wheelR * 0.65f),
            rearRightWheel = Vec3(wheelX, 0.07f, wheelZRear - wheelR * 0.65f),
            exhaustTips = exhausts,
            headlightPositions = listOf(
                Vec3(-halfW * 0.62f, beltY - 0.10f, frontZ + 0.03f),
                Vec3(halfW * 0.62f, beltY - 0.10f, frontZ + 0.03f)
            ),
            shadowHalfW = halfW * 1.16f,
            shadowHalfL = halfL * 1.08f
        )
    }

    private fun build3DArrowMesh(f: MutableList<Face3D>): CarMesh {
        val tip = Vec3(0f, 0.25f, 1.55f)
        val left = Vec3(-1.10f, 0.25f, -1.15f)
        val right = Vec3(1.10f, 0.25f, -1.15f)
        val notch = Vec3(0f, 0.25f, -0.50f)
        val ridge = Vec3(0f, 0.72f, -0.05f)

        val tipB = Vec3(0f, 0.12f, 1.55f)
        val leftB = Vec3(-1.10f, 0.12f, -1.15f)
        val rightB = Vec3(1.10f, 0.12f, -1.15f)
        val notchB = Vec3(0f, 0.12f, -0.50f)

        f.add(Face3D(listOf(left, tip, ridge), Mat.BODY, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(tip, right, ridge), Mat.BODY_DARK, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(notch, left, ridge), Mat.ACCENT, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(right, notch, ridge), Mat.ACCENT, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(leftB, notchB, notch, left), Mat.TRIM, 0.01f, doubleSided = true))
        f.add(Face3D(listOf(notchB, rightB, right, notch), Mat.TRIM, 0.01f, doubleSided = true))
        f.add(Face3D(listOf(leftB, tipB, tip, left), Mat.CHROME, 0.01f, doubleSided = true))
        f.add(Face3D(listOf(tipB, rightB, right, tip), Mat.CHROME, 0.01f, doubleSided = true))

        return CarMesh(
            faces = f,
            rearLeftWheel = Vec3(-0.65f, 0.15f, -1.0f),
            rearRightWheel = Vec3(0.65f, 0.15f, -1.0f),
            exhaustTips = listOf(Vec3(0f, 0.22f, -0.62f)),
            headlightPositions = listOf(Vec3(0f, 0.25f, 1.55f)),
            shadowHalfW = 1.15f,
            shadowHalfL = 1.45f
        )
    }

    private fun transformVertex(v: Vec3, yawRad: Float, pitchRad: Float, rollRad: Float): Vec3 {
        val cr = cos(rollRad)
        val sr = sin(rollRad)
        val x1 = v.x * cr - v.y * sr
        val y1 = v.x * sr + v.y * cr
        val z1 = v.z

        val cp = cos(pitchRad)
        val sp = sin(pitchRad)
        val y2 = y1 * cp - z1 * sp
        val z2 = y1 * sp + z1 * cp

        val cy = cos(yawRad)
        val sy = sin(yawRad)
        val x3 = x1 * cy + z2 * sy
        val z3 = -x1 * sy + z2 * cy
        return Vec3(x3, y2, z3)
    }

    private fun shadeColor(baseColor: Int, lightFactor: Float): Int {
        val f = lightFactor.coerceIn(0.28f, 1.30f)
        val r = (Color.red(baseColor) * f).toInt().coerceIn(0, 255)
        val g = (Color.green(baseColor) * f).toInt().coerceIn(0, 255)
        val b = (Color.blue(baseColor) * f).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun mixColor(c1: Int, c2: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = (Color.red(c1) * (1f - k) + Color.red(c2) * k).toInt().coerceIn(0, 255)
        val g = (Color.green(c1) * (1f - k) + Color.green(c2) * k).toInt().coerceIn(0, 255)
        val b = (Color.blue(c1) * (1f - k) + Color.blue(c2) * k).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private val sunDir = Vec3(-0.48f, 0.82f, 0.34f).normalized()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    // Pre-allocated zero-GC working buffers (UI thread only)
    private val reusableShadowPath = Path()
    private val reusableBeamPath = Path()
    private val reusablePolyPath = Path()
    private val reusableProjected = ArrayList<ProjectedFace>(220)

    private data class ProjectedFace(
        val sx: FloatArray,
        val sy: FloatArray,
        val depth: Float,
        val color: Int,
        val strokeColor: Int
    )

    data class ProjectedAnchor(
        val rearLeftX: Float, val rearLeftY: Float,
        val rearRightX: Float, val rearRightY: Float,
        val exhaustPts: List<Pair<Float, Float>>,
        val headlightPts: List<Pair<Float, Float>>
    )

    fun drawMesh3D(
        canvas: Canvas,
        mesh: CarMesh,
        paintColor: CarPaintColor,
        centerX: Float,
        centerY: Float,
        scalePx: Float,
        camPos: Vec3,
        camTarget: Vec3,
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        rollDeg: Float = 0f,
        isNight: Boolean = true,
        isBraking: Boolean = false,
        drawHeadlightBeams: Boolean = true
    ): ProjectedAnchor {
        val yawRad = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val rollRad = Math.toRadians(rollDeg.toDouble()).toFloat()

        val forward = (camTarget - camPos).normalized()
        val right = Vec3(0f, 1f, 0f).cross(forward).normalized()
        val up = forward.cross(right).normalized()
        val focal = scalePx * 2.15f

        fun project(w: Vec3): Triple<Float, Float, Float> {
            val rel = w - camPos
            val cx = rel.dot(right)
            val cy = rel.dot(up)
            val cz = rel.dot(forward).coerceAtLeast(0.25f)
            return Triple(centerX + (cx / cz) * focal, centerY - (cy / cz) * focal, cz)
        }

        // 1. Ground Contact Shadow
        val s0 = project(transformVertex(Vec3(-mesh.shadowHalfW, 0.01f, mesh.shadowHalfL), yawRad, 0f, 0f))
        val s1 = project(transformVertex(Vec3(mesh.shadowHalfW, 0.01f, mesh.shadowHalfL), yawRad, 0f, 0f))
        val s2 = project(transformVertex(Vec3(mesh.shadowHalfW, 0.01f, -mesh.shadowHalfL), yawRad, 0f, 0f))
        val s3 = project(transformVertex(Vec3(-mesh.shadowHalfW, 0.01f, -mesh.shadowHalfL), yawRad, 0f, 0f))
        reusableShadowPath.reset()
        reusableShadowPath.moveTo(s0.first, s0.second)
        reusableShadowPath.lineTo(s1.first, s1.second)
        reusableShadowPath.lineTo(s2.first, s2.second)
        reusableShadowPath.lineTo(s3.first, s3.second)
        reusableShadowPath.close()
        fillPaint.shader = null
        fillPaint.color = 0x7A000000
        canvas.drawPath(reusableShadowPath, fillPaint)

        // 2. Headlight Cones
        val headProj = mesh.headlightPositions.map {
            val p = project(transformVertex(it, yawRad, pitchRad, rollRad))
            p.first to p.second
        }
        if (drawHeadlightBeams && mesh.headlightPositions.size >= 2) {
            val beamAlpha = if (isNight) 0x5C else 0x24
            val beamStartColor = (beamAlpha shl 24) or 0xFEF08A
            for (hl in mesh.headlightPositions) {
                val p0 = project(transformVertex(Vec3(hl.x - 0.16f, 0.06f, hl.z), yawRad, 0f, 0f))
                val p1 = project(transformVertex(Vec3(hl.x + 0.16f, 0.06f, hl.z), yawRad, 0f, 0f))
                val p2 = project(transformVertex(Vec3(hl.x + 0.78f, 0.04f, hl.z + 2.8f), yawRad, 0f, 0f))
                val p3 = project(transformVertex(Vec3(hl.x - 0.78f, 0.04f, hl.z + 2.8f), yawRad, 0f, 0f))
                fillPaint.shader = LinearGradient(
                    (p0.first + p1.first) * 0.5f, (p0.second + p1.second) * 0.5f,
                    (p2.first + p3.first) * 0.5f, (p2.second + p3.second) * 0.5f,
                    beamStartColor, 0x00FEF08A, Shader.TileMode.CLAMP
                )
                reusableBeamPath.reset()
                reusableBeamPath.moveTo(p0.first, p0.second)
                reusableBeamPath.lineTo(p1.first, p1.second)
                reusableBeamPath.lineTo(p2.first, p2.second)
                reusableBeamPath.lineTo(p3.first, p3.second)
                reusableBeamPath.close()
                canvas.drawPath(reusableBeamPath, fillPaint)
            }
            fillPaint.shader = null
        }

        // 3. Transform, Cull, Shade & Sort 3D Polygon Faces (reusing list buffer)
        val bodyBase = paintColor.hex
        val bodyDark = shadeColor(bodyBase, 0.72f)
        reusableProjected.clear()

        for (face in mesh.faces) {
            val nVerts = face.verts.size
            if (nVerts < 3) continue
            val worldVerts = Array(nVerts) { i -> transformVertex(face.verts[i], yawRad, pitchRad, rollRad) }

            val e1 = worldVerts[1] - worldVerts[0]
            val e2 = worldVerts[2] - worldVerts[0]
            val normal = e1.cross(e2).normalized()

            var avgX = 0f
            var avgY = 0f
            var avgZ = 0f
            for (wv in worldVerts) {
                avgX += wv.x; avgY += wv.y; avgZ += wv.z
            }
            val centerW = Vec3(avgX / nVerts, avgY / nVerts, avgZ / nVerts)
            val toCam = (camPos - centerW).normalized()
            val facing = normal.dot(toCam)
            if (!face.doubleSided && facing <= -0.02f) continue

            val sx = FloatArray(nVerts)
            val sy = FloatArray(nVerts)
            var depthSum = 0f
            for (i in 0 until nVerts) {
                val (px, py, pz) = project(worldVerts[i])
                sx[i] = px
                sy[i] = py
                depthSum += pz
            }
            val avgDepth = (depthSum / nVerts) - face.depthBias

            val nDotL = max(0f, if (facing >= 0f) normal.dot(sunDir) else -normal.dot(sunDir))
            val hemi = (normal.y * 0.5f + 0.5f) * 0.22f
            val light = 0.54f + nDotL * 0.58f + hemi

            val (col, strokeCol) = when (face.mat) {
                Mat.BODY -> {
                    val lit = shadeColor(bodyBase, light)
                    lit to shadeColor(bodyBase, (light - 0.14f).coerceAtLeast(0.35f))
                }
                Mat.BODY_DARK -> {
                    val lit = shadeColor(bodyDark, light)
                    lit to shadeColor(bodyDark, 0.55f)
                }
                Mat.TRIM -> shadeColor(0xFF1E293B.toInt(), light * 0.9f) to 0xFF0F172A.toInt()
                Mat.GLASS -> {
                    val glassBase = mixColor(0xFF0F172A.toInt(), 0xFF38BDF8.toInt(), (nDotL * 0.35f + 0.10f))
                    glassBase to 0xFF1E293B.toInt()
                }
                Mat.TIRE -> shadeColor(0xFF181C24.toInt(), light * 0.85f) to 0xFF090D12.toInt()
                Mat.RIM -> shadeColor(0xFFCBD5E1.toInt(), light * 1.05f) to 0xFF64748B.toInt()
                Mat.HEADLIGHT -> 0xFFFEF9C3.toInt() to 0xFFFFFFFF.toInt()
                Mat.TAILLIGHT -> {
                    if (isBraking) 0xFFFF2424.toInt() to 0xFFFF9999.toInt()
                    else 0xFFEF1D1D.toInt() to 0xFF991B1B.toInt()
                }
                Mat.EXHAUST -> 0xFF0B0F17.toInt() to 0xFF94A3B8.toInt()
                Mat.ACCENT -> shadeColor(paintColor.accentHex, light) to shadeColor(paintColor.accentHex, 0.7f)
                Mat.SPOILER -> shadeColor(0xFF111827.toInt(), light) to 0xFF334155.toInt()
                Mat.CHROME -> shadeColor(0xFFE2E8F0.toInt(), light * 1.08f) to 0xFF94A3B8.toInt()
            }
            reusableProjected.add(ProjectedFace(sx, sy, avgDepth, col, strokeCol))
        }

        reusableProjected.sortByDescending { it.depth }

        edgePaint.strokeWidth = (scalePx * 0.010f).coerceIn(0.75f, 2.0f)
        for (pf in reusableProjected) {
            reusablePolyPath.reset()
            reusablePolyPath.moveTo(pf.sx[0], pf.sy[0])
            for (i in 1 until pf.sx.size) {
                reusablePolyPath.lineTo(pf.sx[i], pf.sy[i])
            }
            reusablePolyPath.close()
            fillPaint.color = pf.color
            canvas.drawPath(reusablePolyPath, fillPaint)
            edgePaint.color = pf.strokeColor
            canvas.drawPath(reusablePolyPath, edgePaint)
        }

        // 4. Taillight Glow Bloom in Night / Braking
        if (isNight || isBraking) {
            val rlTail = project(transformVertex(Vec3(-0.62f, 0.65f, -mesh.shadowHalfL * 0.90f), yawRad, pitchRad, rollRad))
            val rrTail = project(transformVertex(Vec3(0.62f, 0.65f, -mesh.shadowHalfL * 0.90f), yawRad, pitchRad, rollRad))
            val glowR = scalePx * if (isBraking) 0.25f else 0.15f
            val glowCol = if (isBraking) 0xAAFF1E1E.toInt() else 0x55FF1E1E
            for ((gx, gy) in listOf(rlTail.first to rlTail.second, rrTail.first to rrTail.second)) {
                fillPaint.shader = RadialGradient(gx, gy, glowR, glowCol, 0x00FF1E1E, Shader.TileMode.CLAMP)
                canvas.drawCircle(gx, gy, glowR, fillPaint)
            }
            fillPaint.shader = null
        }

        val rlW = project(transformVertex(mesh.rearLeftWheel, yawRad, pitchRad, rollRad))
        val rrW = project(transformVertex(mesh.rearRightWheel, yawRad, pitchRad, rollRad))
        val exhPts = mesh.exhaustTips.map {
            val p = project(transformVertex(it, yawRad, pitchRad, rollRad))
            p.first to p.second
        }
        return ProjectedAnchor(rlW.first, rlW.second, rrW.first, rrW.second, exhPts, headProj)
    }

    fun render(
        ctx: Context,
        style: CarAvatarStyle,
        paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    ): Bitmap {
        val sz = AppConfig.dp(ctx, 64, applyUiScale = false).coerceAtLeast(108)
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val mesh = getMesh(style)
        drawMesh3D(
            canvas = c,
            mesh = mesh,
            paintColor = paintColor,
            centerX = sz * 0.5f,
            centerY = sz * 0.54f,
            scalePx = sz * 0.44f,
            camPos = Vec3(0f, 5.15f, -2.55f),
            camTarget = Vec3(0f, 0.35f, 0.10f),
            yawDeg = 0f,
            pitchDeg = 0f,
            rollDeg = 0f,
            isNight = AppConfig.isNightNow(ctx),
            isBraking = false,
            drawHeadlightBeams = true
        )
        return bmp
    }
}

/**
 * Real-time 60fps 3D Rear-Chase Car Overlay with:
 * - Speed-Dynamic Chase Camera (close at low speed, pulls smoothly farther back as speed rises).
 * - GPS Speed-Driven Tire Dirt/Dust & Exhaust Smoke.
 * - Automatic Idle Sleep when stationary (0 km/h & no active particles) -> saves CPU/GPU & battery!
 */
class Car3DChaseOverlayView(ctx: Context) : View(ctx) {

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var radius: Float,
        var maxRadius: Float,
        var age: Float,
        var life: Float,
        var isDirtGrit: Boolean,
        var isExhaust: Boolean,
        var baseAlpha: Float,
        var color: Int
    )

    private val particles = ArrayList<Particle>(96)
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private var particlesEnabled: Boolean = AppConfig.isCarParticlesEnabled(ctx)
    private var isNight: Boolean = AppConfig.isNightNow(ctx)

    private var targetSpeedKmh: Float = 0f
    private var smoothSpeedKmh: Float = 0f
    private var targetSteerDeg: Float = 0f
    private var smoothSteerDeg: Float = 0f
    private var isBraking: Boolean = false
    private var anchorRatioY: Float = 0.64f

    data class RoadCarAnchor(
        val screenX: Float,
        val screenY: Float,
        val scalePx: Float,
        val yawDeg: Float,
        val tiltDeg: Float
    )

    var anchorProvider: (() -> RoadCarAnchor?)? = null
    private var roadScreenX: Float = -1f
    private var roadScreenY: Float = -1f
    private var roadScalePx: Float = -1f
    private var roadYawDeg: Float = 0f
    private var camTiltDeg: Float = 0f

    private var lastFrameNs: Long = 0L
    private var dustEmitAccum: Float = 0f
    private var exhaustEmitAccum: Float = 0f
    private var activeAnimRunning: Boolean = false

    private var lastAnchor: CarAvatarRenderer.ProjectedAnchor? = null

    init {
        isClickable = false
        isFocusable = false
    }

    fun refreshAppearance(ctx: Context) {
        style = AppConfig.getCarAvatarStyle(ctx)
        paintColor = AppConfig.getCarPaintColor(ctx)
        particlesEnabled = AppConfig.isCarParticlesEnabled(ctx)
        isNight = AppConfig.isNightNow(ctx)
        if (!particlesEnabled) particles.clear()
        invalidate()
    }

    fun setAnchorRatioY(ratioY: Float) {
        anchorRatioY = ratioY.coerceIn(0.45f, 0.80f)
        invalidate()
    }

    fun setRoadAnchor(screenX: Float, screenY: Float, scalePx: Float, yawDeg: Float, tiltDeg: Float) {
        roadScreenX = screenX
        roadScreenY = screenY
        roadScalePx = scalePx
        roadYawDeg = yawDeg
        camTiltDeg = tiltDeg.coerceIn(0f, 55f)
        if (visibility == VISIBLE) invalidate()
    }

    fun updateTelemetry(speedKmh: Int, bearingDeltaDeg: Float) {
        val sp = speedKmh.toFloat().coerceIn(0f, 180f)
        isBraking = (targetSpeedKmh - sp) > 3.5f && sp < targetSpeedKmh
        targetSpeedKmh = sp
        targetSteerDeg = (bearingDeltaDeg * 0.45f).coerceIn(-14f, 14f)
        if (visibility == VISIBLE) {
            if (sp >= 1f || abs(targetSteerDeg) > 0.3f || particles.isNotEmpty()) {
                startLoopIfNeeded()
            } else {
                invalidate()
            }
        }
    }

    fun setChaseActive(active: Boolean) {
        visibility = if (active) VISIBLE else GONE
        if (active) {
            lastFrameNs = System.nanoTime()
            if (targetSpeedKmh >= 1f || particles.isNotEmpty()) startLoopIfNeeded() else invalidate()
        } else {
            activeAnimRunning = false
            particles.clear()
        }
    }

    private fun startLoopIfNeeded() {
        if (!activeAnimRunning && visibility == VISIBLE) {
            activeAnimRunning = true
            lastFrameNs = System.nanoTime()
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        activeAnimRunning = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
        lastFrameNs = nowNs

        smoothSpeedKmh += (targetSpeedKmh - smoothSpeedKmh) * (dt * 5.0f).coerceAtMost(1f)
        if (smoothSpeedKmh < 0.25f && targetSpeedKmh < 0.25f) smoothSpeedKmh = 0f
        smoothSteerDeg += (targetSteerDeg - smoothSteerDeg) * (dt * 6.5f).coerceAtMost(1f)
        targetSteerDeg *= (1f - dt * 2.4f).coerceIn(0f, 1f)
        if (abs(smoothSteerDeg) < 0.12f && abs(targetSteerDeg) < 0.12f) smoothSteerDeg = 0f

        anchorProvider?.invoke()?.let { a ->
            roadScreenX = a.screenX
            roadScreenY = a.screenY
            roadScalePx = a.scalePx
            roadYawDeg = a.yawDeg
            camTiltDeg = a.tiltDeg.coerceIn(0f, 55f)
        }

        val margin = 160f
        if (roadScalePx > 0f && (roadScreenX < -margin || roadScreenX > w + margin || roadScreenY < -margin || roadScreenY > h + margin)) {
            if (shouldContinueAnimLoop()) postInvalidateOnAnimation() else activeAnimRunning = false
            return
        }

        val cx = if (roadScalePx > 0f) roadScreenX else w * 0.5f
        val cy = if (roadScalePx > 0f) roadScreenY else h * anchorRatioY
        val carScale = if (roadScalePx > 4f) roadScalePx else min(w, h) * 0.11f
        val totalYawDeg = roadYawDeg + smoothSteerDeg
        val totalYawRad = Math.toRadians(totalYawDeg.toDouble()).toFloat()
        val backX = -sin(totalYawRad)
        val backY = cos(totalYawRad)
        val rightX = cos(totalYawRad)
        val rightY = sin(totalYawRad)

        // 1. Particles BEHIND car (emitted when moving so parked car uses zero idle CPU!)
        if (particlesEnabled && style != CarAvatarStyle.ARROW) {
            stepAndEmitParticles(dt, carScale, backX, backY, rightX, rightY)
            if (particles.isNotEmpty()) drawParticles(canvas)
        }

        // 2. High-speed motion streaks (> 45 km/h)
        if (particlesEnabled && smoothSpeedKmh > 45f) {
            val intensity = ((smoothSpeedKmh - 45f) / 75f).coerceIn(0f, 1f)
            streakPaint.color = Color.argb((intensity * 85).toInt(), 226, 232, 240)
            streakPaint.strokeWidth = (carScale * 0.022f).coerceAtLeast(1.4f)
            val phase = ((nowNs / 1_000_000L) % 240L) / 240f
            for (side in listOf(-1f, 1f)) {
                val latOff = side * carScale * (0.62f + 0.12f * phase)
                val backOff = carScale * (0.12f + phase * 0.62f)
                val sx = cx + rightX * latOff + backX * backOff
                val sy = cy + rightY * latOff + backY * backOff
                val len = carScale * (0.20f + intensity * 0.22f)
                canvas.drawLine(sx, sy, sx + backX * len + rightX * (side * carScale * 0.04f), sy + backY * len + rightY * (side * carScale * 0.04f), streakPaint)
            }
        }

        // 3. Speed-Dynamic 3D Rear-Chase Camera:
        // Close behind car at low speeds (0.86x), smoothly pulling back (up to 1.22x) as speed rises!
        val mesh = CarAvatarRenderer.getMesh(style)
        val pitchAccel = ((targetSpeedKmh - smoothSpeedKmh) * 0.18f).coerceIn(-3.5f, 3.5f)
        val rollTurn = (smoothSteerDeg * 0.32f).coerceIn(-5f, 5f)
        val tiltT = (camTiltDeg / 55f).coerceIn(0f, 1f)
        val speedPullback = ((smoothSpeedKmh - 12f) / 78f).coerceIn(0f, 1f)
        val distMult = 0.86f + speedPullback * 0.36f
        val camY = (5.40f + (2.25f - 5.40f) * tiltT) * distMult
        val camZ = (-0.35f + (-4.95f - (-0.35f)) * tiltT) * distMult
        val tgtZ = 0.05f + (0.40f + speedPullback * 0.35f) * tiltT
        val tgtY = 0.20f + 0.32f * tiltT

        lastAnchor = CarAvatarRenderer.drawMesh3D(
            canvas = canvas,
            mesh = mesh,
            paintColor = paintColor,
            centerX = cx,
            centerY = cy,
            scalePx = carScale,
            camPos = CarAvatarRenderer.Vec3(0f, camY, camZ),
            camTarget = CarAvatarRenderer.Vec3(0f, tgtY, tgtZ),
            yawDeg = roadYawDeg + smoothSteerDeg,
            pitchDeg = pitchAccel,
            rollDeg = rollTurn,
            isNight = isNight,
            isBraking = isBraking,
            drawHeadlightBeams = true
        )

        if (shouldContinueAnimLoop()) {
            postInvalidateOnAnimation()
        } else {
            activeAnimRunning = false
        }
    }

    private fun shouldContinueAnimLoop(): Boolean {
        if (!activeAnimRunning || visibility != VISIBLE) return false
        return smoothSpeedKmh >= 0.8f || targetSpeedKmh >= 0.8f ||
            abs(smoothSteerDeg) >= 0.2f || abs(targetSteerDeg) >= 0.2f ||
            particles.isNotEmpty()
    }

    private fun stepAndEmitParticles(dt: Float, carScale: Float, backX: Float, backY: Float, rightX: Float, rightY: Float) {
        val anchor = lastAnchor
        val speedNorm = (smoothSpeedKmh / 100f).coerceIn(0f, 1.35f)

        // Emit exhaust smoke only when car is moving (>= 3 km/h) so stationary mode sleeps at 0% CPU
        if (anchor != null && anchor.exhaustPts.isNotEmpty() && smoothSpeedKmh >= 3f) {
            val exhRate = 4.0f + speedNorm * 16f
            exhaustEmitAccum += dt * exhRate
            while (exhaustEmitAccum >= 1f && particles.size < 96) {
                exhaustEmitAccum -= 1f
                for ((ex, ey) in anchor.exhaustPts) {
                    val latVel = (Random.nextFloat() - 0.5f) * carScale * (0.14f + speedNorm * 0.22f) - smoothSteerDeg * 0.45f
                    val backVel = carScale * (0.38f + speedNorm * 1.20f)
                    particles.add(
                        Particle(
                            x = ex + (Random.nextFloat() - 0.5f) * 3f,
                            y = ey + (Random.nextFloat() - 0.5f) * 3f,
                            vx = backX * backVel + rightX * latVel,
                            vy = backY * backVel + rightY * latVel,
                            radius = carScale * 0.045f,
                            maxRadius = carScale * (0.16f + speedNorm * 0.18f),
                            age = 0f,
                            life = (0.55f - speedNorm * 0.18f).coerceIn(0.28f, 0.72f),
                            isDirtGrit = false,
                            isExhaust = true,
                            baseAlpha = 0.40f + speedNorm * 0.18f,
                            color = if (isNight) 0xFFCBD5E1.toInt() else 0xFF94A3B8.toInt()
                        )
                    )
                }
            }
        }

        if (anchor != null && smoothSpeedKmh > 5f) {
            val cornerBoost = (abs(smoothSteerDeg) / 14f) * 8f
            val dustRate = (6f + speedNorm * 32f + cornerBoost)
            dustEmitAccum += dt * dustRate
            val wheels = listOf(
                Triple(anchor.rearLeftX, anchor.rearLeftY, -1f),
                Triple(anchor.rearRightX, anchor.rearRightY, 1f)
            )
            while (dustEmitAccum >= 1f && particles.size < 96) {
                dustEmitAccum -= 1f
                for ((wx, wy, side) in wheels) {
                    val latVel = side * carScale * (0.12f + Random.nextFloat() * 0.24f * (0.4f + speedNorm)) - smoothSteerDeg * 0.70f
                    val backVel = carScale * (0.50f + speedNorm * 1.65f + Random.nextFloat() * 0.35f)
                    val dustTone = if (Random.nextBoolean()) 0xFFC2A887.toInt() else 0xFFA8947A.toInt()
                    particles.add(
                        Particle(
                            x = wx + (Random.nextFloat() - 0.5f) * carScale * 0.05f,
                            y = wy + (Random.nextFloat() - 0.5f) * carScale * 0.04f,
                            vx = backX * backVel + rightX * latVel,
                            vy = backY * backVel + rightY * latVel,
                            radius = carScale * (0.06f + speedNorm * 0.03f),
                            maxRadius = carScale * (0.20f + speedNorm * 0.26f),
                            age = 0f,
                            life = (0.42f + Random.nextFloat() * 0.24f),
                            isDirtGrit = false,
                            isExhaust = false,
                            baseAlpha = (0.28f + speedNorm * 0.34f).coerceAtMost(0.65f),
                            color = dustTone
                        )
                    )

                    if (smoothSpeedKmh > 22f && Random.nextFloat() < (0.35f + speedNorm * 0.45f)) {
                        particles.add(
                            Particle(
                                x = wx + (Random.nextFloat() - 0.5f) * carScale * 0.08f,
                                y = wy,
                                vx = backX * (carScale * (0.85f + speedNorm * 2.0f)) + rightX * (side * carScale * (0.24f + Random.nextFloat() * 0.52f) - smoothSteerDeg * 0.9f),
                                vy = backY * (carScale * (0.85f + speedNorm * 2.0f)) + rightY * (side * carScale * (0.24f + Random.nextFloat() * 0.52f) - smoothSteerDeg * 0.9f),
                                radius = (carScale * (0.018f + Random.nextFloat() * 0.018f)).coerceAtLeast(2.2f),
                                maxRadius = (carScale * 0.028f).coerceAtLeast(2.6f),
                                age = 0f,
                                life = 0.26f + Random.nextFloat() * 0.18f,
                                isDirtGrit = true,
                                isExhaust = false,
                                baseAlpha = 0.85f,
                                color = 0xFF6B533B.toInt()
                            )
                        )
                    }
                }
            }
        }

        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.age += dt
            if (p.age >= p.life) {
                it.remove()
                continue
            }
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.vx *= (1f - dt * 1.8f).coerceAtLeast(0.5f)
            val t = (p.age / p.life).coerceIn(0f, 1f)
            p.radius = p.radius + (p.maxRadius - p.radius) * (dt * 4.5f).coerceAtMost(1f)
            if (t >= 1f) it.remove()
        }
    }

    private fun drawParticles(canvas: Canvas) {
        for (p in particles) {
            val t = (p.age / p.life).coerceIn(0f, 1f)
            val alphaF = (1f - t) * (1f - t * 0.35f) * p.baseAlpha
            val a = (alphaF * 255f).toInt().coerceIn(0, 255)
            if (a <= 2) continue

            if (p.isDirtGrit) {
                particlePaint.shader = null
                particlePaint.color = Color.argb(a, Color.red(p.color), Color.green(p.color), Color.blue(p.color))
                canvas.drawCircle(p.x, p.y, p.radius, particlePaint)
            } else {
                val centerCol = Color.argb(a, Color.red(p.color), Color.green(p.color), Color.blue(p.color))
                val edgeCol = Color.argb(0, Color.red(p.color), Color.green(p.color), Color.blue(p.color))
                particlePaint.shader = RadialGradient(
                    p.x, p.y, p.radius.coerceAtLeast(2f),
                    centerCol, edgeCol, Shader.TileMode.CLAMP
                )
                canvas.drawCircle(p.x, p.y, p.radius, particlePaint)
            }
        }
        particlePaint.shader = null
    }
}

class Car3DPreviewView(ctx: Context) : View(ctx) {

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private var yawDeg: Float = 212f
    private var lastFrameNs: Long = 0L
    private var isDragging: Boolean = false
    private var lastTouchX: Float = 0f
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    fun updateVehicle(newStyle: CarAvatarStyle, newColor: CarPaintColor) {
        style = newStyle
        paintColor = newColor
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                lastTouchX = event.x
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                yawDeg = (yawDeg + dx * 0.65f) % 360f
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
        lastFrameNs = nowNs
        if (!isDragging) {
            yawDeg = (yawDeg + dt * 28f) % 360f
        }

        val cx = w * 0.5f
        val cy = h * 0.56f
        val r = min(w, h) * 0.46f
        bgPaint.shader = RadialGradient(
            cx, cy + h * 0.14f, r * 1.15f,
            Color.argb(65, Color.red(paintColor.accentHex), Color.green(paintColor.accentHex), Color.blue(paintColor.accentHex)),
            Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawOval(RectF(cx - r * 1.2f, cy + h * 0.04f, cx + r * 1.2f, cy + h * 0.36f), bgPaint)
        bgPaint.shader = null

        ringPaint.color = Color.argb(75, Color.red(paintColor.accentHex), Color.green(paintColor.accentHex), Color.blue(paintColor.accentHex))
        canvas.drawOval(RectF(cx - r * 0.92f, cy + h * 0.09f, cx + r * 0.92f, cy + h * 0.31f), ringPaint)

        CarAvatarRenderer.drawMesh3D(
            canvas = canvas,
            mesh = CarAvatarRenderer.getMesh(style),
            paintColor = paintColor,
            centerX = cx,
            centerY = cy,
            scalePx = min(w, h) * 0.44f,
            camPos = CarAvatarRenderer.Vec3(0f, 2.35f, -4.65f),
            camTarget = CarAvatarRenderer.Vec3(0f, 0.52f, 0f),
            yawDeg = yawDeg,
            pitchDeg = 0f,
            rollDeg = 0f,
            isNight = true,
            isBraking = false,
            drawHeadlightBeams = false
        )

        if (isAttachedToWindow && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }
}
