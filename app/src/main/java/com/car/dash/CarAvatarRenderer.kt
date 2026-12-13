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
 * Vektor v2.1.0 True 3D Low-Poly Automotive Mesh Engine + Chase-Cam Particle System.
 *
 * Pure Kotlin + Hardware-Accelerated Canvas 3D projection:
 * - Real 3D (x, y, z) multi-part meshes (chassis, cabin, glass, 4 extruded 3D wheels with rims,
 *   side mirrors, rear diffuser, exhaust pipes, headlights, glowing LED tail/brake lights, spoilers, roof rails).
 * - True perspective camera, outward-normal backface culling, directional sun + ambient flat shading,
 *   and Painter's depth sorting — 60fps with zero OpenGL/WebView overhead on Android 9 headunits.
 * - Includes:
 *   1. CarAvatarRenderer.render(...)     -> High-DPI 3D bitmap for 2D / Overview map marker.
 *   2. Car3DChaseOverlayView             -> Live 60fps rear-chase 3D car + GPS speed-driven dirt/dust & exhaust smoke.
 *   3. Car3DPreviewView                  -> Live 360-deg interactive 3D turntable widget for Settings.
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

    // Builds a 6-sided 3D frustum with guaranteed outward CCW normals (verified right-hand rule).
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

    // Adds a 3D octagonal wheel (rubber tread + recessed metallic alloy hubcap on outer face).
    private fun addWheel(out: MutableList<Face3D>, cx: Float, cy: Float, cz: Float, radius: Float, width: Float) {
        val segs = 8
        val halfW = width * 0.5f
        val xIn = cx - halfW
        val xOut = cx + halfW
        val isRight = cx >= 0f
        val outerX = if (isRight) xOut else xIn
        val innerX = if (isRight) xIn else xOut

        val ringOuter = ArrayList<Vec3>(segs)
        val ringInner = ArrayList<Vec3>(segs)
        val hubOuter = ArrayList<Vec3>(segs)
        for (i in 0 until segs) {
            val a = (i.toFloat() / segs) * (Math.PI * 2.0)
            val dy = sin(a).toFloat() * radius
            val dz = cos(a).toFloat() * radius
            ringOuter.add(Vec3(outerX, cy + dy, cz + dz))
            ringInner.add(Vec3(innerX, cy + dy, cz + dz))
            hubOuter.add(Vec3(outerX + (if (isRight) 0.012f else -0.012f), cy + dy * 0.56f, cz + dz * 0.56f))
        }

        // Side outer tire face
        if (isRight) {
            out.add(Face3D(ringOuter.reversed(), Mat.TIRE, depthBias = 0.02f))
            out.add(Face3D(hubOuter.reversed(), Mat.RIM, depthBias = 0.05f))
        } else {
            out.add(Face3D(ringOuter, Mat.TIRE, depthBias = 0.02f))
            out.add(Face3D(hubOuter, Mat.RIM, depthBias = 0.05f))
        }

        // Tread quads around circumference (outward normals verified via right-hand cross product)
        for (i in 0 until segs) {
            val n = (i + 1) % segs
            val q = if (isRight) {
                listOf(ringOuter[i], ringOuter[n], ringInner[n], ringInner[i])
            } else {
                listOf(ringInner[i], ringInner[n], ringOuter[n], ringOuter[i])
            }
            out.add(Face3D(q, Mat.TIRE, depthBias = 0.01f))
        }
    }

    private fun buildMesh(style: CarAvatarStyle): CarMesh {
        val f = ArrayList<Face3D>(140)
        return when (style) {
            CarAvatarStyle.ARROW -> build3DArrowMesh(f)
            CarAvatarStyle.SPORTS_COUPE -> buildCarBodyMesh(
                f,
                halfW = 0.96f, halfL = 2.08f, groundClear = 0.16f, beltY = 0.66f, roofY = 1.10f,
                hoodZ = 0.42f, roofFrontZ = -0.10f, roofRearZ = -0.96f, rearGlassZ = -1.68f,
                cabinW = 0.72f, wheelR = 0.32f, wheelW = 0.28f,
                hasGtWing = true, hasRoofLip = false, hasRoofRails = false, hasCladding = false, hasDualExhaust = true
            )
            CarAvatarStyle.HATCHBACK -> buildCarBodyMesh(
                f,
                halfW = 0.88f, halfL = 1.80f, groundClear = 0.20f, beltY = 0.74f, roofY = 1.32f,
                hoodZ = 0.54f, roofFrontZ = 0.08f, roofRearZ = -1.24f, rearGlassZ = -1.68f,
                cabinW = 0.73f, wheelR = 0.31f, wheelW = 0.24f,
                hasGtWing = false, hasRoofLip = true, hasRoofRails = false, hasCladding = false, hasDualExhaust = true
            )
            CarAvatarStyle.SEDAN -> buildCarBodyMesh(
                f,
                halfW = 0.90f, halfL = 2.06f, groundClear = 0.19f, beltY = 0.72f, roofY = 1.24f,
                hoodZ = 0.56f, roofFrontZ = 0.05f, roofRearZ = -0.88f, rearGlassZ = -1.44f,
                cabinW = 0.72f, wheelR = 0.31f, wheelW = 0.24f,
                hasGtWing = false, hasRoofLip = false, hasRoofRails = false, hasCladding = false, hasDualExhaust = true
            )
            CarAvatarStyle.SUV -> buildCarBodyMesh(
                f,
                halfW = 0.97f, halfL = 2.00f, groundClear = 0.32f, beltY = 0.94f, roofY = 1.58f,
                hoodZ = 0.60f, roofFrontZ = 0.18f, roofRearZ = -1.46f, rearGlassZ = -1.86f,
                cabinW = 0.81f, wheelR = 0.38f, wheelW = 0.29f,
                hasGtWing = false, hasRoofLip = false, hasRoofRails = true, hasCladding = true, hasDualExhaust = false
            )
        }
    }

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
        val wheelZFront = halfL * 0.61f
        val wheelZRear = -halfL * 0.62f
        val wheelX = halfW - wheelW * 0.26f

        // 1. 4 Real 3D Wheels
        addWheel(f, -wheelX, wheelR, wheelZFront, wheelR, wheelW)
        addWheel(f, wheelX, wheelR, wheelZFront, wheelR, wheelW)
        addWheel(f, -wheelX, wheelR, wheelZRear, wheelR, wheelW)
        addWheel(f, wheelX, wheelR, wheelZRear, wheelR, wheelW)

        // 2. Lower Rocker / Cladding Skirt + Rear Diffuser
        val skirtTop = groundClear + if (hasCladding) 0.24f else 0.14f
        addFrustum(
            f,
            -halfW * 0.97f, halfW * 0.97f, -halfL * 0.96f, halfL * 0.96f, groundClear,
            -halfW, halfW, -halfL * 0.99f, halfL * 0.98f, skirtTop,
            matTop = Mat.TRIM, matSides = if (hasCladding) Mat.TRIM else Mat.BODY_DARK,
            matFront = Mat.TRIM, matRear = Mat.TRIM
        )

        // 3. Sculpted Lower Main Body (Hood + Fenders + Rear Bumper Deck)
        addFrustum(
            f,
            -halfW, halfW, -halfL * 0.98f, halfL * 0.97f, skirtTop,
            -halfW * 0.93f, halfW * 0.93f, -halfL * 0.93f, halfL * 0.88f, beltY,
            matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.BODY_DARK, matRear = Mat.BODY
        )

        // Front Sloped Nose Cap
        addFrustum(
            f,
            -halfW * 0.92f, halfW * 0.92f, halfL * 0.82f, halfL * 1.01f, skirtTop + 0.03f,
            -halfW * 0.85f, halfW * 0.85f, halfL * 0.68f, halfL * 0.92f, beltY - 0.04f,
            matTop = Mat.BODY, matSides = Mat.BODY_DARK, matFront = Mat.TRIM, matRear = Mat.BODY
        )

        // 4. 3D Greenhouse Cabin (Smoked Panoramic Glass + Body Roof Crown)
        val glassTop = roofY - 0.07f
        addFrustum(
            f,
            -halfW * 0.86f, halfW * 0.86f, rearGlassZ, hoodZ, beltY - 0.01f,
            -cabinW, cabinW, roofRearZ, roofFrontZ, glassTop,
            matTop = Mat.BODY, matSides = Mat.GLASS, matFront = Mat.GLASS, matRear = Mat.GLASS,
            depthBias = 0.02f
        )

        // Sculpted Roof Cap above glass
        addFrustum(
            f,
            -cabinW, cabinW, roofRearZ, roofFrontZ, glassTop,
            -cabinW * 0.90f, cabinW * 0.90f, roofRearZ + 0.06f, roofFrontZ - 0.06f, roofY,
            matTop = Mat.BODY, matSides = Mat.BODY, matFront = Mat.BODY, matRear = Mat.BODY,
            depthBias = 0.03f
        )

        // 5. Rear Fascia Details: Recessed License Plate / Diffuser + Glowing LED Taillights + Exhaust Tips
        val rearZ = -halfL * 0.97f
        val tailY0 = beltY - 0.19f
        val tailY1 = beltY - 0.04f
        // Center dark rear trim / light-bar bridge
        addFrustum(
            f,
            -halfW * 0.78f, halfW * 0.78f, rearZ - 0.045f, rearZ + 0.02f, tailY0 + 0.02f,
            -halfW * 0.78f, halfW * 0.78f, rearZ - 0.04f, rearZ + 0.02f, tailY1 - 0.02f,
            matTop = Mat.TRIM, matSides = Mat.TRIM, matFront = Mat.TRIM, matRear = Mat.TRIM,
            depthBias = 0.06f
        )
        // Left & Right Glowing Red 3D LED Taillights
        addFrustum(
            f,
            -halfW * 0.89f, -halfW * 0.34f, rearZ - 0.065f, rearZ + 0.01f, tailY0,
            -halfW * 0.86f, -halfW * 0.34f, rearZ - 0.055f, rearZ + 0.01f, tailY1,
            matTop = Mat.TAILLIGHT, matSides = Mat.TAILLIGHT, matFront = Mat.TAILLIGHT, matRear = Mat.TAILLIGHT,
            depthBias = 0.09f
        )
        addFrustum(
            f,
            halfW * 0.34f, halfW * 0.89f, rearZ - 0.065f, rearZ + 0.01f, tailY0,
            halfW * 0.34f, halfW * 0.86f, rearZ - 0.055f, rearZ + 0.01f, tailY1,
            matTop = Mat.TAILLIGHT, matSides = Mat.TAILLIGHT, matFront = Mat.TAILLIGHT, matRear = Mat.TAILLIGHT,
            depthBias = 0.09f
        )

        // Front Glowing LED Headlights
        val frontZ = halfL * 0.96f
        addFrustum(
            f,
            -halfW * 0.84f, -halfW * 0.38f, frontZ - 0.02f, frontZ + 0.05f, beltY - 0.21f,
            -halfW * 0.80f, -halfW * 0.38f, frontZ - 0.02f, frontZ + 0.04f, beltY - 0.07f,
            matTop = Mat.HEADLIGHT, matSides = Mat.HEADLIGHT, matFront = Mat.HEADLIGHT, matRear = Mat.HEADLIGHT,
            depthBias = 0.08f
        )
        addFrustum(
            f,
            halfW * 0.38f, halfW * 0.84f, frontZ - 0.02f, frontZ + 0.05f, beltY - 0.21f,
            halfW * 0.38f, halfW * 0.80f, frontZ - 0.02f, frontZ + 0.04f, beltY - 0.07f,
            matTop = Mat.HEADLIGHT, matSides = Mat.HEADLIGHT, matFront = Mat.HEADLIGHT, matRear = Mat.HEADLIGHT,
            depthBias = 0.08f
        )

        // Chrome Exhaust Pipe(s)
        val exhausts = mutableListOf<Vec3>()
        val exhY = groundClear + 0.08f
        if (hasDualExhaust) {
            for (ex in listOf(-halfW * 0.56f, halfW * 0.56f)) {
                addFrustum(
                    f,
                    ex - 0.09f, ex + 0.09f, rearZ - 0.11f, rearZ + 0.02f, exhY - 0.055f,
                    ex - 0.09f, ex + 0.09f, rearZ - 0.11f, rearZ + 0.02f, exhY + 0.055f,
                    matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.EXHAUST,
                    depthBias = 0.08f
                )
                exhausts.add(Vec3(ex, exhY, rearZ - 0.13f))
            }
        } else {
            val ex = halfW * 0.52f
            addFrustum(
                f,
                ex - 0.09f, ex + 0.09f, rearZ - 0.11f, rearZ + 0.02f, exhY - 0.055f,
                ex - 0.09f, ex + 0.09f, rearZ - 0.11f, rearZ + 0.02f, exhY + 0.055f,
                matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.EXHAUST,
                depthBias = 0.08f
            )
            exhausts.add(Vec3(ex, exhY, rearZ - 0.13f))
        }

        // 6. Side Wing Mirrors
        val mZ = hoodZ - 0.16f
        val mY = beltY + 0.04f
        addFrustum(
            f,
            -halfW - 0.19f, -halfW + 0.02f, mZ - 0.08f, mZ + 0.07f, mY,
            -halfW - 0.16f, -halfW + 0.02f, mZ - 0.06f, mZ + 0.05f, mY + 0.11f,
            matTop = Mat.BODY_DARK, matSides = Mat.BODY_DARK, matFront = Mat.BODY, matRear = Mat.TRIM,
            depthBias = 0.05f
        )
        addFrustum(
            f,
            halfW - 0.02f, halfW + 0.19f, mZ - 0.08f, mZ + 0.07f, mY,
            halfW - 0.02f, halfW + 0.16f, mZ - 0.06f, mZ + 0.05f, mY + 0.11f,
            matTop = Mat.BODY_DARK, matSides = Mat.BODY_DARK, matFront = Mat.BODY, matRear = Mat.TRIM,
            depthBias = 0.05f
        )

        // 7. Model-Specific 3D Signature Features
        if (hasGtWing) {
            // Raised GT Rear Wing Spoiler on dual pedestals
            val wingZ0 = -halfL * 0.99f
            val wingZ1 = -halfL * 0.78f
            val wingBaseY = beltY
            val wingTopY = beltY + 0.30f
            for (px in listOf(-halfW * 0.56f, halfW * 0.56f)) {
                addFrustum(
                    f,
                    px - 0.045f, px + 0.045f, wingZ0 + 0.03f, wingZ1 - 0.03f, wingBaseY,
                    px - 0.045f, px + 0.045f, wingZ0 + 0.02f, wingZ1 - 0.02f, wingTopY,
                    matTop = Mat.SPOILER, matSides = Mat.SPOILER, matFront = Mat.SPOILER, matRear = Mat.SPOILER,
                    depthBias = 0.07f
                )
            }
            addFrustum(
                f,
                -halfW * 1.02f, halfW * 1.02f, wingZ0 - 0.04f, wingZ1, wingTopY - 0.02f,
                -halfW * 1.04f, halfW * 1.04f, wingZ0 - 0.06f, wingZ1 - 0.01f, wingTopY + 0.06f,
                matTop = Mat.SPOILER, matSides = Mat.ACCENT, matFront = Mat.SPOILER, matRear = Mat.SPOILER,
                depthBias = 0.10f
            )
        }

        if (hasRoofLip) {
            // Sporty Hatchback Rear Roof Lip Spoiler
            addFrustum(
                f,
                -cabinW * 0.94f, cabinW * 0.94f, roofRearZ - 0.18f, roofRearZ + 0.04f, roofY - 0.06f,
                -cabinW * 0.96f, cabinW * 0.96f, roofRearZ - 0.21f, roofRearZ + 0.04f, roofY + 0.03f,
                matTop = Mat.SPOILER, matSides = Mat.SPOILER, matFront = Mat.SPOILER, matRear = Mat.SPOILER,
                depthBias = 0.08f
            )
        }

        if (hasRoofRails) {
            // SUV Silver Roof Rails + Rear Silver Skid Plate
            for (rx in listOf(-cabinW * 0.78f, cabinW * 0.78f)) {
                addFrustum(
                    f,
                    rx - 0.04f, rx + 0.04f, roofRearZ + 0.10f, roofFrontZ - 0.08f, roofY,
                    rx - 0.04f, rx + 0.04f, roofRearZ + 0.12f, roofFrontZ - 0.10f, roofY + 0.09f,
                    matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.CHROME,
                    depthBias = 0.08f
                )
            }
            // Rear silver bash/skid plate
            addFrustum(
                f,
                -halfW * 0.52f, halfW * 0.52f, rearZ - 0.05f, rearZ + 0.02f, groundClear + 0.02f,
                -halfW * 0.46f, halfW * 0.46f, rearZ - 0.04f, rearZ + 0.02f, skirtTop + 0.03f,
                matTop = Mat.CHROME, matSides = Mat.CHROME, matFront = Mat.CHROME, matRear = Mat.CHROME,
                depthBias = 0.08f
            )
        }

        return CarMesh(
            faces = f,
            rearLeftWheel = Vec3(-wheelX, 0.08f, wheelZRear - wheelR * 0.65f),
            rearRightWheel = Vec3(wheelX, 0.08f, wheelZRear - wheelR * 0.65f),
            exhaustTips = exhausts,
            headlightPositions = listOf(
                Vec3(-halfW * 0.62f, beltY - 0.14f, frontZ + 0.05f),
                Vec3(halfW * 0.62f, beltY - 0.14f, frontZ + 0.05f)
            ),
            shadowHalfW = halfW * 1.18f,
            shadowHalfL = halfL * 1.10f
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

        // Upper sculpted facets
        f.add(Face3D(listOf(left, tip, ridge), Mat.BODY, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(tip, right, ridge), Mat.BODY_DARK, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(notch, left, ridge), Mat.ACCENT, 0.02f, doubleSided = true))
        f.add(Face3D(listOf(right, notch, ridge), Mat.ACCENT, 0.02f, doubleSided = true))
        // Extruded vertical edge sides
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

    // --- 3D Transform & Lighting Helpers ---
    private fun transformVertex(v: Vec3, yawRad: Float, pitchRad: Float, rollRad: Float): Vec3 {
        // Roll (around Z)
        val cr = cos(rollRad)
        val sr = sin(rollRad)
        val x1 = v.x * cr - v.y * sr
        val y1 = v.x * sr + v.y * cr
        val z1 = v.z

        // Pitch (around X)
        val cp = cos(pitchRad)
        val sp = sin(pitchRad)
        val y2 = y1 * cp - z1 * sp
        val z2 = y1 * sp + z1 * cp

        // Yaw (around Y)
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

    /**
     * Core 3D software rasterizer: projects & draws a CarMesh onto any Canvas with full shading,
     * contact shadow, headlight glow beams, and returns exact projected screen coordinates for
     * rear wheels & exhausts so particles spawn directly from the tires & tailpipes!
     */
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

        // 1. Projected Ground Contact Shadow (4 corners on y = 0.01)
        val shPts = listOf(
            Vec3(-mesh.shadowHalfW, 0.01f, mesh.shadowHalfL),
            Vec3(mesh.shadowHalfW, 0.01f, mesh.shadowHalfL),
            Vec3(mesh.shadowHalfW, 0.01f, -mesh.shadowHalfL),
            Vec3(-mesh.shadowHalfW, 0.01f, -mesh.shadowHalfL)
        ).map { project(transformVertex(it, yawRad, 0f, 0f)) }

        val shadowPath = Path().apply {
            moveTo(shPts[0].first, shPts[0].second)
            lineTo(shPts[1].first, shPts[1].second)
            lineTo(shPts[2].first, shPts[2].second)
            lineTo(shPts[3].first, shPts[3].second)
            close()
        }
        fillPaint.shader = null
        fillPaint.color = 0x7A000000
        canvas.drawPath(shadowPath, fillPaint)

        // 2. Forward Headlight Cones on the road
        val headProj = mesh.headlightPositions.map {
            val p = project(transformVertex(it, yawRad, pitchRad, rollRad))
            p.first to p.second
        }
        if (drawHeadlightBeams && mesh.headlightPositions.size >= 2) {
            val beamAlpha = if (isNight) 0x5C else 0x26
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
                val bp = Path().apply {
                    moveTo(p0.first, p0.second)
                    lineTo(p1.first, p1.second)
                    lineTo(p2.first, p2.second)
                    lineTo(p3.first, p3.second)
                    close()
                }
                canvas.drawPath(bp, fillPaint)
            }
            fillPaint.shader = null
        }

        // 3. Transform, Cull, Shade & Sort 3D Polygon Faces
        val bodyBase = paintColor.hex
        val bodyDark = shadeColor(bodyBase, 0.72f)
        val projected = ArrayList<ProjectedFace>(mesh.faces.size)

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
                    // Cool bluish-slate specular glass reflection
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
            projected.add(ProjectedFace(sx, sy, avgDepth, col, strokeCol))
        }

        // Painter's algorithm: farthest depth drawn first
        projected.sortByDescending { it.depth }

        edgePaint.strokeWidth = (scalePx * 0.011f).coerceIn(0.8f, 2.2f)
        val polyPath = Path()
        for (pf in projected) {
            polyPath.reset()
            polyPath.moveTo(pf.sx[0], pf.sy[0])
            for (i in 1 until pf.sx.size) {
                polyPath.lineTo(pf.sx[i], pf.sy[i])
            }
            polyPath.close()
            fillPaint.color = pf.color
            canvas.drawPath(polyPath, fillPaint)
            edgePaint.color = pf.strokeColor
            canvas.drawPath(polyPath, edgePaint)
        }

        // 4. Soft Red Taillight Bloom in Night / Braking
        if (isNight || isBraking) {
            val rlTail = project(transformVertex(Vec3(-0.62f, 0.62f, -mesh.shadowHalfL * 0.90f), yawRad, pitchRad, rollRad))
            val rrTail = project(transformVertex(Vec3(0.62f, 0.62f, -mesh.shadowHalfL * 0.90f), yawRad, pitchRad, rollRad))
            val glowR = scalePx * if (isBraking) 0.26f else 0.16f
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

    /**
     * Renders a crisp 3D elevated top-down/chase bitmap for osmdroid's 2D & Overview map marker
     * (pointing North so osmdroid rotates it cleanly with bearing).
     */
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
 * Real-time 60fps 3D Rear-Chase Car Overlay + GPS Speed-Driven Tire Dirt/Dust & Exhaust Smoke Engine.
 * Layered above the tilted navigation MapView so the user sees their chosen 3D car from behind
 * just like in racing/driving games, kicking up dynamic dirt & smoke proportional to GPS speed!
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

    private val particles = ArrayList<Particle>(110)
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private var particlesEnabled: Boolean = AppConfig.isCarParticlesEnabled(ctx)
    private var isNight: Boolean = AppConfig.isNightNow(ctx)

    // Live driving telemetry (smoothed for buttery 60fps feel)
    private var targetSpeedKmh: Float = 0f
    private var smoothSpeedKmh: Float = 0f
    private var targetSteerDeg: Float = 0f
    private var smoothSteerDeg: Float = 0f
    private var isBraking: Boolean = false
    private var anchorRatioY: Float = 0.66f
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
        // Map bearing delta to gentle realistic 3D chase yaw & body roll
        targetSteerDeg = (bearingDeltaDeg * 0.45f).coerceIn(-14f, 14f)
        if (visibility == VISIBLE) startLoopIfNeeded()
    }

    fun setChaseActive(active: Boolean) {
        visibility = if (active) VISIBLE else GONE
        if (active) {
            lastFrameNs = System.nanoTime()
            startLoopIfNeeded()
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

        // Smooth telemetry
        smoothSpeedKmh += (targetSpeedKmh - smoothSpeedKmh) * (dt * 5.0f).coerceAtMost(1f)
        smoothSteerDeg += (targetSteerDeg - smoothSteerDeg) * (dt * 6.5f).coerceAtMost(1f)
        targetSteerDeg *= (1f - dt * 2.4f).coerceIn(0f, 1f)

        // Live 60fps road-coordinate sync (eliminates animation lag & center teleport!)
        anchorProvider?.invoke()?.let { a ->
            roadScreenX = a.screenX
            roadScreenY = a.screenY
            roadScalePx = a.scalePx
            roadYawDeg = a.yawDeg
            camTiltDeg = a.tiltDeg.coerceIn(0f, 55f)
        }

        // Stay strictly locked to the road: if panned off-screen, do NOT teleport to center!
        val margin = 160f
        if (roadScalePx > 0f && (roadScreenX < -margin || roadScreenX > w + margin || roadScreenY < -margin || roadScreenY > h + margin)) {
            if (activeAnimRunning && visibility == VISIBLE) postInvalidateOnAnimation()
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

        // 1. Update & Draw Particles BEHIND the car first (aligned to real heading!)
        if (particlesEnabled && style != CarAvatarStyle.ARROW) {
            stepAndEmitParticles(dt, carScale, backX, backY, rightX, rightY)
            drawParticles(canvas)
        }

        // 2. Subtle high-speed ground motion streaks alongside tires (> 45 km/h), aligned with road heading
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

        // 3. Draw True 3D Rear-Chase Car Mesh!
        val mesh = CarAvatarRenderer.getMesh(style)
        val pitchAccel = ((targetSpeedKmh - smoothSpeedKmh) * 0.18f).coerceIn(-3.5f, 3.5f)
        val rollTurn = (smoothSteerDeg * 0.32f).coerceIn(-5f, 5f)
        val tiltT = (camTiltDeg / 55f).coerceIn(0f, 1f)
        val camY = 5.40f + (2.25f - 5.40f) * tiltT
        val camZ = -0.35f + (-4.95f - (-0.35f)) * tiltT
        val tgtZ = 0.05f + 0.40f * tiltT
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

        if (activeAnimRunning && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    private fun stepAndEmitParticles(dt: Float, carScale: Float, backX: Float, backY: Float, rightX: Float, rightY: Float) {
        val anchor = lastAnchor
        val speedNorm = (smoothSpeedKmh / 100f).coerceIn(0f, 1.35f)

        // Emit exhaust smoke from real 3D exhaust tips
        if (anchor != null && anchor.exhaustPts.isNotEmpty()) {
            val exhRate = 3.2f + speedNorm * 16f // idle wisps -> steady stream at speed
            exhaustEmitAccum += dt * exhRate
            while (exhaustEmitAccum >= 1f && particles.size < 110) {
                exhaustEmitAccum -= 1f
                for ((ex, ey) in anchor.exhaustPts) {
                    val isFast = smoothSpeedKmh > 10f
                    val latVel = (Random.nextFloat() - 0.5f) * carScale * (0.14f + speedNorm * 0.22f) - smoothSteerDeg * 0.45f
                    val backVel = if (isFast) carScale * (0.38f + speedNorm * 1.20f) else carScale * 0.14f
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
                            baseAlpha = if (isFast) 0.40f + speedNorm * 0.18f else 0.24f,
                            color = if (isNight) 0xFFCBD5E1.toInt() else 0xFF94A3B8.toInt()
                        )
                    )
                }
            }
        }

        // Emit rear tire dirt & billowing dust clouds when car is moving (> 4 km/h)
        if (anchor != null && smoothSpeedKmh > 4f) {
            val cornerBoost = (abs(smoothSteerDeg) / 14f) * 8f
            val dustRate = (6f + speedNorm * 34f + cornerBoost)
            dustEmitAccum += dt * dustRate
            val wheels = listOf(
                Triple(anchor.rearLeftX, anchor.rearLeftY, -1f),
                Triple(anchor.rearRightX, anchor.rearRightY, 1f)
            )
            while (dustEmitAccum >= 1f && particles.size < 110) {
                dustEmitAccum -= 1f
                for ((wx, wy, side) in wheels) {
                    // 1) Soft volumetric sandy-tan tire dust puff trailing behind rear tires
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

                    // 2) Crisp flying dark dirt/gravel specks at medium-high speed (> 22 km/h)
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

        // Step physics & prune dead particles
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
            // Air drag slows lateral spray while puffs expand
            p.vx *= (1f - dt * 1.8f).coerceAtLeast(0.5f)
            val t = (p.age / p.life).coerceIn(0f, 1f)
            p.radius = p.radius + (p.maxRadius - p.radius) * (dt * 4.5f).coerceAtMost(1f)
            if (p.isExhaust && smoothSpeedKmh < 6f) {
                p.x += sin(p.age * 9f) * 0.4f
            }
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

/**
 * Interactive Live-Spinning 3D Car Turntable Preview for Settings -> Vehicle & 3D.
 * Auto-rotates smoothly and supports touch-drag to inspect the 3D model & paint color from every angle!
 */
class Car3DPreviewView(ctx: Context) : View(ctx) {

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private var yawDeg: Float = 212f // Start at sexy rear-3/4 chase angle!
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

        // Studio pedestal backdrop glow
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
