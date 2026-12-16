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
import android.widget.FrameLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Vektor v2.5.0 Real 3D Sketchfab Mesh Engine (.vmesh binary loader) + Telephoto Same-Plane Road Renderer.
 *
 * Key upgrades:
 * - Loads all 18 real low-poly 3D Sketchfab vehicles from compact binary `assets/cars/<id>.vmesh`
 *   (replacing old procedural box cars, keeping `3D Arrow` as lightweight nav fallback).
 * - Zero-allocation flat-array vertex transform/projection + in-place primitive depth sort
 *   -> transforms each unique vertex ONCE per frame and draws with single-pass FILL_AND_STROKE
 *   anti-seam triangles at buttery 60 FPS on Android 9 headunits and tablets.
 * - Supports authentic Stock/Original Sketchfab textures & liveries OR live custom repainting
 *   across Vektor's 8 paint colors while preserving glass, tires, rims, grilles, headlights & taillights.
 */
object CarAvatarRenderer {

    private const val FLAG_EMISSIVE: Int = 0x01
    private const val FLAG_PAINTABLE: Int = 0x02
    private const val FLAG_GLASS: Int = 0x04
    private const val FLAG_DOUBLE_SIDED: Int = 0x08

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

    /**
     * Compact flat-array triangle mesh decoded from `assets/cars/<name>.vmesh` (or built for 3D Arrow).
     */
    class BinaryCarMesh(
        val vx: FloatArray,
        val vy: FloatArray,
        val vz: FloatArray,
        val i0: IntArray,
        val i1: IntArray,
        val i2: IntArray,
        val r: IntArray,
        val g: IntArray,
        val b: IntArray,
        val flags: ByteArray,
        val shadowHalfW: Float,
        val shadowHalfL: Float,
        val rearLeftWheel: Vec3,
        val rearRightWheel: Vec3,
        val exhaustTips: List<Vec3>,
        val headlightPositions: List<Vec3>,
        val isArrow: Boolean = false
    ) {
        val vertCount: Int get() = vx.size
        val triCount: Int get() = i0.size
    }

    data class ProjectedAnchor(
        val rearLeftX: Float, val rearLeftY: Float,
        val rearRightX: Float, val rearRightY: Float,
        val exhaustPts: List<Pair<Float, Float>>,
        val headlightPts: List<Pair<Float, Float>>
    )

    @Volatile
    private var appContext: Context? = null
    private val meshCache = HashMap<CarAvatarStyle, BinaryCarMesh>(24)

    // Pre-allocated zero-GC scratch buffers (shared on main/UI render thread)
    private var bufWx = FloatArray(2048)
    private var bufWy = FloatArray(2048)
    private var bufWz = FloatArray(2048)
    private var bufSx = FloatArray(2048)
    private var bufSy = FloatArray(2048)
    private var bufSz = FloatArray(2048)

    private var visIdx = IntArray(3200)
    private var visDepth = FloatArray(3200)
    private var visColor = IntArray(3200)

    private val triPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.BEVEL
        strokeWidth = 0.65f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val reusableShadowPath = Path()
    private val reusableBeamPath = Path()
    private val reusableTriPath = Path()

    // Warm overhead-rear sun direction for crisp low-poly facet contrast
    private val sunDir = Vec3(0.38f, 0.85f, -0.36f).normalized()

    fun init(ctx: Context) {
        if (appContext == null) {
            appContext = ctx.applicationContext
        }
    }

    fun getMesh(ctx: Context?, style: CarAvatarStyle): BinaryCarMesh {
        if (ctx != null && appContext == null) {
            appContext = ctx.applicationContext
        }
        synchronized(meshCache) {
            meshCache[style]?.let { return it }
            val loaded = if (style.assetFile != null) {
                loadBinaryVmesh(appContext ?: ctx, style.assetFile) ?: build3DArrowMesh()
            } else {
                build3DArrowMesh()
            }
            meshCache[style] = loaded
            return loaded
        }
    }

    private fun loadBinaryVmesh(ctx: Context?, fileName: String): BinaryCarMesh? {
        if (ctx == null) return null
        return try {
            val bytes = ctx.assets.open("cars/$fileName").use { it.readBytes() }
            if (bytes.size < 48) return null
            if (bytes[0] != 'V'.code.toByte() || bytes[1] != 'M'.code.toByte() ||
                bytes[2] != '0'.code.toByte() || bytes[3] != '1'.code.toByte()
            ) return null

            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(4)
            val vc = bb.short.toInt() and 0xFFFF
            val tc = bb.short.toInt() and 0xFFFF

            val halfW = bb.float
            val halfL = bb.float
            val rearWx = bb.float
            val rearWy = bb.float
            val rearWz = bb.float
            val exY = bb.float
            val exZ = bb.float
            val hlX = bb.float
            val hlY = bb.float
            val hlZ = bb.float

            val vx = FloatArray(vc)
            val vy = FloatArray(vc)
            val vz = FloatArray(vc)
            val invScale = 3.2f / 32767.0f
            for (i in 0 until vc) {
                vx[i] = bb.short.toInt() * invScale
                vy[i] = bb.short.toInt() * invScale
                vz[i] = bb.short.toInt() * invScale
            }

            val i0 = IntArray(tc)
            val i1 = IntArray(tc)
            val i2 = IntArray(tc)
            val r = IntArray(tc)
            val g = IntArray(tc)
            val b = IntArray(tc)
            val flags = ByteArray(tc)
            for (t in 0 until tc) {
                i0[t] = bb.short.toInt() and 0xFFFF
                i1[t] = bb.short.toInt() and 0xFFFF
                i2[t] = bb.short.toInt() and 0xFFFF
                r[t] = bb.get().toInt() and 0xFF
                g[t] = bb.get().toInt() and 0xFF
                b[t] = bb.get().toInt() and 0xFF
                flags[t] = bb.get()
            }

            BinaryCarMesh(
                vx = vx, vy = vy, vz = vz,
                i0 = i0, i1 = i1, i2 = i2,
                r = r, g = g, b = b, flags = flags,
                shadowHalfW = halfW * 1.04f,
                shadowHalfL = halfL * 1.03f,
                rearLeftWheel = Vec3(-rearWx, rearWy, rearWz),
                rearRightWheel = Vec3(rearWx, rearWy, rearWz),
                exhaustTips = listOf(Vec3(-halfW * 0.36f, exY, exZ), Vec3(halfW * 0.36f, exY, exZ)),
                headlightPositions = listOf(Vec3(-hlX, hlY, hlZ), Vec3(hlX, hlY, hlZ)),
                isArrow = false
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Sleek 3D floating navigation chevron (kept as optional minimal pointer).
     */
    private fun build3DArrowMesh(): BinaryCarMesh {
        val pts = listOf(
            // Bottom ring (0..3)
            Vec3(0f, 0.24f, 1.85f),
            Vec3(1.18f, 0.24f, -1.25f),
            Vec3(0f, 0.24f, -0.58f),
            Vec3(-1.18f, 0.24f, -1.25f),
            // Top ring (4..7) + raised center ridge (8)
            Vec3(0f, 0.56f, 1.55f),
            Vec3(0.96f, 0.52f, -1.12f),
            Vec3(0f, 0.58f, -0.45f),
            Vec3(-0.96f, 0.52f, -1.12f),
            Vec3(0f, 0.72f, 0.15f)
        )
        val tris = listOf(
            // Top bevels (paintable electric cyan/accent)
            intArrayOf(4, 8, 5, 6, 182, 212, FLAG_PAINTABLE),
            intArrayOf(4, 7, 8, 6, 182, 212, FLAG_PAINTABLE),
            intArrayOf(8, 6, 5, 37, 99, 235, FLAG_PAINTABLE),
            intArrayOf(8, 7, 6, 37, 99, 235, FLAG_PAINTABLE),
            // Sides
            intArrayOf(0, 1, 5, 15, 23, 42, 0),
            intArrayOf(0, 5, 4, 15, 23, 42, 0),
            intArrayOf(0, 4, 7, 15, 23, 42, 0),
            intArrayOf(0, 7, 3, 15, 23, 42, 0),
            intArrayOf(1, 2, 6, 239, 68, 68, FLAG_EMISSIVE),
            intArrayOf(1, 6, 5, 239, 68, 68, FLAG_EMISSIVE),
            intArrayOf(2, 3, 7, 239, 68, 68, FLAG_EMISSIVE),
            intArrayOf(2, 7, 6, 239, 68, 68, FLAG_EMISSIVE)
        )
        val vc = pts.size
        val tc = tris.size
        val vx = FloatArray(vc) { pts[it].x }
        val vy = FloatArray(vc) { pts[it].y }
        val vz = FloatArray(vc) { pts[it].z }
        val i0 = IntArray(tc) { tris[it][0] }
        val i1 = IntArray(tc) { tris[it][1] }
        val i2 = IntArray(tc) { tris[it][2] }
        val r = IntArray(tc) { tris[it][3] }
        val g = IntArray(tc) { tris[it][4] }
        val b = IntArray(tc) { tris[it][5] }
        val fl = ByteArray(tc) { (tris[it][6] or FLAG_DOUBLE_SIDED).toByte() }
        return BinaryCarMesh(
            vx = vx, vy = vy, vz = vz,
            i0 = i0, i1 = i1, i2 = i2,
            r = r, g = g, b = b, flags = fl,
            shadowHalfW = 1.05f,
            shadowHalfL = 1.65f,
            rearLeftWheel = Vec3(-0.65f, 0.1f, -0.95f),
            rearRightWheel = Vec3(0.65f, 0.1f, -0.95f),
            exhaustTips = emptyList(),
            headlightPositions = emptyList(),
            isArrow = true
        )
    }

    private fun ensureVertexCapacity(n: Int) {
        if (bufWx.size < n) {
            val cap = max(n, bufWx.size * 2)
            bufWx = FloatArray(cap)
            bufWy = FloatArray(cap)
            bufWz = FloatArray(cap)
            bufSx = FloatArray(cap)
            bufSy = FloatArray(cap)
            bufSz = FloatArray(cap)
        }
    }

    private fun ensureTriCapacity(n: Int) {
        if (visIdx.size < n) {
            val cap = max(n, visIdx.size * 2)
            visIdx = IntArray(cap)
            visDepth = FloatArray(cap)
            visColor = IntArray(cap)
        }
    }

    /**
     * In-place descending quicksort of visible triangle indices by camera depth (zero object allocations).
     */
    private fun sortVisibleBackToFront(left: Int, right: Int) {
        var i = left
        var j = right
        val pivot = visDepth[(left + right) ushr 1]
        while (i <= j) {
            while (visDepth[i] > pivot) i++
            while (visDepth[j] < pivot) j--
            if (i <= j) {
                val td = visDepth[i]; visDepth[i] = visDepth[j]; visDepth[j] = td
                val ti = visIdx[i]; visIdx[i] = visIdx[j]; visIdx[j] = ti
                val tc = visColor[i]; visColor[i] = visColor[j]; visColor[j] = tc
                i++
                j--
            }
        }
        if (left < j) sortVisibleBackToFront(left, j)
        if (i < right) sortVisibleBackToFront(i, right)
    }

    fun drawMesh3D(
        canvas: Canvas,
        mesh: BinaryCarMesh,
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
        drawHeadlightBeams: Boolean = true,
        focalMult: Float = 2.15f,
        headlightBeamLevel: Int = 0
    ): ProjectedAnchor {
        val yawRad = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val rollRad = Math.toRadians(rollDeg.toDouble()).toFloat()

        // Precompute combined 3x3 rotation matrix: Roll(Z) -> Pitch(X) -> Yaw(Y)
        val cr = cos(rollRad); val sr = sin(rollRad)
        val cp = cos(pitchRad); val sp = sin(pitchRad)
        val cy = cos(yawRad); val sy = sin(yawRad)

        val m00 = cy * cr + sy * sp * sr
        val m01 = -cy * sr + sy * sp * cr
        val m02 = sy * cp
        val m10 = cp * sr
        val m11 = cp * cr
        val m12 = -sp
        val m20 = -sy * cr + cy * sp * sr
        val m21 = sy * sr + cy * sp * cr
        val m22 = cy * cp

        val forward = (camTarget - camPos).normalized()
        val right = Vec3(0f, 1f, 0f).cross(forward).normalized()
        val up = forward.cross(right).normalized()
        val focal = scalePx * focalMult

        val camX = camPos.x; val camY = camPos.y; val camZ = camPos.z
        val rx = right.x; val ry = right.y; val rz = right.z
        val ux = up.x; val uy = up.y; val uz = up.z
        val fx = forward.x; val fy = forward.y; val fz = forward.z

        fun projectWorld(wx: Float, wy: Float, wz: Float): Triple<Float, Float, Float> {
            val dx = wx - camX; val dy = wy - camY; val dz = wz - camZ
            val px = dx * rx + dy * ry + dz * rz
            val py = dx * ux + dy * uy + dz * uz
            val pz = (dx * fx + dy * fy + dz * fz).coerceAtLeast(0.25f)
            return Triple(centerX + (px / pz) * focal, centerY - (py / pz) * focal, pz)
        }

        fun projectLocal(lx: Float, ly: Float, lz: Float, withTilt: Boolean = true): Triple<Float, Float, Float> {
            val wx: Float; val wy: Float; val wz: Float
            if (withTilt) {
                wx = m00 * lx + m01 * ly + m02 * lz
                wy = m10 * lx + m11 * ly + m12 * lz
                wz = m20 * lx + m21 * ly + m22 * lz
            } else {
                wx = cy * lx + sy * lz
                wy = ly
                wz = -sy * lx + cy * lz
            }
            return projectWorld(wx, wy, wz)
        }

        // 1. Ground Contact Shadow
        val hw = mesh.shadowHalfW
        val hl = mesh.shadowHalfL
        val s0 = projectLocal(-hw, 0.01f, hl, withTilt = false)
        val s1 = projectLocal(hw, 0.01f, hl, withTilt = false)
        val s2 = projectLocal(hw, 0.01f, -hl, withTilt = false)
        val s3 = projectLocal(-hw, 0.01f, -hl, withTilt = false)
        reusableShadowPath.reset()
        reusableShadowPath.moveTo(s0.first, s0.second)
        reusableShadowPath.lineTo(s1.first, s1.second)
        reusableShadowPath.lineTo(s2.first, s2.second)
        reusableShadowPath.lineTo(s3.first, s3.second)
        reusableShadowPath.close()
        fillPaint.shader = null
        fillPaint.color = 0x7A000000
        canvas.drawPath(reusableShadowPath, fillPaint)

        // 2. Headlight Cones on Road Plane
        val headProj = mesh.headlightPositions.map {
            val p = projectLocal(it.x, it.y, it.z, withTilt = true)
            p.first to p.second
        }
        val activeBeam = if (headlightBeamLevel > 0) headlightBeamLevel else if (drawHeadlightBeams && isNight) 1 else 0
        if (activeBeam > 0 && mesh.headlightPositions.size >= 2) {
            val isHigh = activeBeam >= 2
            val is3DView = kotlin.math.abs(camPos.z) > 3.5f
            val beamRgb = if (isHigh) 0xE0F2FE else 0xFEF3C7
            val reachZ = if (isHigh) 5.80f else 4.20f
            for (hpt in mesh.headlightPositions) {
                if (is3DView) {
                    // 3D Mode: True volumetric cylindrical/conical headlight beam (rotates in full 3D with car!)
                    val pStart = projectLocal(hpt.x, hpt.y, hpt.z, withTilt = true)
                    val pEnd = projectLocal(hpt.x, (hpt.y - 0.18f).coerceAtLeast(0.10f), hpt.z + reachZ, withTilt = true)
                    val dx = pEnd.first - pStart.first
                    val dy = pEnd.second - pStart.second
                    val lenPx = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
                    val nx = -dy / lenPx
                    val ny = dx / lenPx
                    // 3 concentric cylindrical/conical volumetric shells (outer mist -> mid -> bright core)
                    val shells = arrayOf(
                        floatArrayOf(scalePx * 0.13f, scalePx * (if (isHigh) 0.92f else 0.68f), if (isHigh) 0.24f else 0.17f),
                        floatArrayOf(scalePx * 0.09f, scalePx * (if (isHigh) 0.56f else 0.42f), if (isHigh) 0.34f else 0.25f),
                        floatArrayOf(scalePx * 0.05f, scalePx * (if (isHigh) 0.28f else 0.20f), if (isHigh) 0.46f else 0.34f)
                    )
                    for (sh in shells) {
                        val r0 = sh[0]; val r1 = sh[1]; val aMax = sh[2]
                        val c0 = (((aMax * 255).toInt() and 0xFF) shl 24) or beamRgb
                        val c1 = (((aMax * 0.45f * 255).toInt() and 0xFF) shl 24) or beamRgb
                        val c2 = (((aMax * 0.12f * 255).toInt() and 0xFF) shl 24) or beamRgb
                        val c3 = beamRgb
                        fillPaint.shader = LinearGradient(
                            pStart.first, pStart.second, pEnd.first, pEnd.second,
                            intArrayOf(c0, c1, c2, c3),
                            floatArrayOf(0f, 0.36f, 0.74f, 1f),
                            Shader.TileMode.CLAMP
                        )
                        reusableBeamPath.reset()
                        reusableBeamPath.moveTo(pStart.first - nx * r0, pStart.second - ny * r0)
                        reusableBeamPath.lineTo(pStart.first + nx * r0, pStart.second + ny * r0)
                        reusableBeamPath.lineTo(pEnd.first + nx * r1, pEnd.second + ny * r1)
                        reusableBeamPath.lineTo(pEnd.first - nx * r1, pEnd.second - ny * r1)
                        reusableBeamPath.close()
                        canvas.drawPath(reusableBeamPath, fillPaint)
                    }
                    // Bright circular lens flare glow at the headlight bulb
                    val lensR = (scalePx * 0.26f).coerceAtLeast(8f)
                    fillPaint.shader = RadialGradient(
                        pStart.first, pStart.second, lensR,
                        intArrayOf((0xDD shl 24) or 0xFFFFFF, (0x66 shl 24) or beamRgb, beamRgb),
                        floatArrayOf(0f, 0.42f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(pStart.first, pStart.second, lensR, fillPaint)
                } else {
                    // 2D Top-Down Mode: Dead-straight symmetrical wide forward light fan
                    val aMax = if (isHigh) 0.68f else 0.50f
                    val wide2D = if (isHigh) 2.20f else 1.65f
                    val p0 = projectLocal(hpt.x - 0.22f, 0.08f, hpt.z, withTilt = false)
                    val p1 = projectLocal(hpt.x + 0.22f, 0.08f, hpt.z, withTilt = false)
                    val p2 = projectLocal(hpt.x + wide2D, 0.04f, hpt.z + reachZ * 1.15f, withTilt = false)
                    val p3 = projectLocal(hpt.x - wide2D, 0.04f, hpt.z + reachZ * 1.15f, withTilt = false)
                    val c0 = (((aMax * 255).toInt() and 0xFF) shl 24) or beamRgb
                    val c1 = (((aMax * 0.45f * 255).toInt() and 0xFF) shl 24) or beamRgb
                    val c2 = (((aMax * 0.12f * 255).toInt() and 0xFF) shl 24) or beamRgb
                    val c3 = beamRgb
                    fillPaint.shader = LinearGradient(
                        (p0.first + p1.first) * 0.5f, (p0.second + p1.second) * 0.5f,
                        (p2.first + p3.first) * 0.5f, (p2.second + p3.second) * 0.5f,
                        intArrayOf(c0, c1, c2, c3),
                        floatArrayOf(0f, 0.38f, 0.75f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    reusableBeamPath.reset()
                    reusableBeamPath.moveTo(p0.first, p0.second)
                    reusableBeamPath.lineTo(p1.first, p1.second)
                    reusableBeamPath.lineTo(p2.first, p2.second)
                    reusableBeamPath.lineTo(p3.first, p3.second)
                    reusableBeamPath.close()
                    canvas.drawPath(reusableBeamPath, fillPaint)
                }
            }
            fillPaint.shader = null
        }

        // 3. Transform & Project ALL Unique Vertices ONCE (zero allocations!)
        val vc = mesh.vertCount
        ensureVertexCapacity(vc)
        val mvx = mesh.vx; val mvy = mesh.vy; val mvz = mesh.vz
        val wxArr = bufWx; val wyArr = bufWy; val wzArr = bufWz
        val sxArr = bufSx; val syArr = bufSy; val szArr = bufSz

        for (i in 0 until vc) {
            val lx = mvx[i]; val ly = mvy[i]; val lz = mvz[i]
            val wx = m00 * lx + m01 * ly + m02 * lz
            val wy = m10 * lx + m11 * ly + m12 * lz
            val wz = m20 * lx + m21 * ly + m22 * lz
            wxArr[i] = wx; wyArr[i] = wy; wzArr[i] = wz

            val dx = wx - camX; val dy = wy - camY; val dz = wz - camZ
            val pz = (dx * fx + dy * fy + dz * fz).coerceAtLeast(0.25f)
            val invPz = focal / pz
            sxArr[i] = centerX + (dx * rx + dy * ry + dz * rz) * invPz
            syArr[i] = centerY - (dx * ux + dy * uy + dz * uz) * invPz
            szArr[i] = pz
        }

        // 4. Cull Backfaces, Compute Shading + Paint Recolor, & Collect Visible Triangles
        val tc = mesh.triCount
        ensureTriCapacity(tc)
        val ti0 = mesh.i0; val ti1 = mesh.i1; val ti2 = mesh.i2
        val tr = mesh.r; val tg = mesh.g; val tb = mesh.b; val tfl = mesh.flags

        val customPaint = !paintColor.isStock
        val paintR = Color.red(paintColor.hex).toFloat()
        val paintG = Color.green(paintColor.hex).toFloat()
        val paintB = Color.blue(paintColor.hex).toFloat()

        val sunX = sunDir.x; val sunY = sunDir.y; val sunZ = sunDir.z
        var visCount = 0

        for (t in 0 until tc) {
            val a = ti0[t]; val b = ti1[t]; val c = ti2[t]
            val ax = wxArr[a]; val ay = wyArr[a]; val az = wzArr[a]
            val e1x = wxArr[b] - ax; val e1y = wyArr[b] - ay; val e1z = wzArr[b] - az
            val e2x = wxArr[c] - ax; val e2y = wyArr[c] - ay; val e2z = wzArr[c] - az

            // Cross product normal
            var nx = e1y * e2z - e1z * e2y
            var ny = e1z * e2x - e1x * e2z
            var nz = e1x * e2y - e1y * e2x
            val nLenSq = nx * nx + ny * ny + nz * nz
            if (nLenSq < 1e-10f) continue

            val cxW = (ax + wxArr[b] + wxArr[c]) * 0.33333334f
            val cyW = (ay + wyArr[b] + wyArr[c]) * 0.33333334f
            val czW = (az + wzArr[b] + wzArr[c]) * 0.33333334f
            val facing = nx * (camX - cxW) + ny * (camY - cyW) + nz * (camZ - czW)
            val fl = tfl[t].toInt() and 0xFF
            val isDs = (fl and FLAG_DOUBLE_SIDED) != 0
            if (!isDs && facing <= 0f) continue

            val invLen = 1f / sqrt(nLenSq)
            if (facing < 0f) {
                nx = -nx * invLen; ny = -ny * invLen; nz = -nz * invLen
            } else {
                nx *= invLen; ny *= invLen; nz *= invLen
            }

            var crF = tr[t].toFloat()
            var cgF = tg[t].toFloat()
            var cbF = tb[t].toFloat()

            // Optional dynamic custom paint on body panels
            if (customPaint && (fl and FLAG_PAINTABLE) != 0) {
                val lum = (0.299f * crF + 0.587f * cgF + 0.114f * cbF) * (1f / 255f)
                val gain = (0.76f + lum * 0.44f).coerceIn(0.68f, 1.14f)
                crF = paintR * gain
                cgF = paintG * gain
                cbF = paintB * gain
            }

            val isEmissive = (fl and FLAG_EMISSIVE) != 0
            val finalColor: Int
            if (isEmissive) {
                if (isBraking && crF > 150f && cgF < 80f) {
                    finalColor = 0xFFFF2424.toInt()
                } else {
                    val rr = (crF * 1.06f).toInt().coerceIn(0, 255)
                    val gg = (cgF * 1.06f).toInt().coerceIn(0, 255)
                    val bb = (cbF * 1.06f).toInt().coerceIn(0, 255)
                    finalColor = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            } else {
                // Always-Daylight Studio Automotive Shading (crisp & well-lit in BOTH Day and Night modes!)
                val halfLambert = ((nx * sunX + ny * sunY + nz * sunZ) * 0.5f + 0.5f).coerceIn(0f, 1f)
                val hemi = (ny * 0.5f + 0.5f) * 0.24f
                val shade = 0.70f + hemi + halfLambert * 0.36f
                // Gamma lift on dark linear PBR base colors so paint & body contours stay clearly visible
                val lr = (Math.pow((crF / 255f).coerceIn(0f, 1f).toDouble(), 0.72) * 255.0).toFloat()
                val lg = (Math.pow((cgF / 255f).coerceIn(0f, 1f).toDouble(), 0.72) * 255.0).toFloat()
                val lb = (Math.pow((cbF / 255f).coerceIn(0f, 1f).toDouble(), 0.72) * 255.0).toFloat()
                if ((fl and FLAG_GLASS) != 0) {
                    val skyMix = (0.24f + max(0f, ny) * 0.28f)
                    val invMix = 1f - skyMix
                    val rr = ((lr * invMix + 110f * skyMix) * shade).toInt().coerceIn(0, 255)
                    val gg = ((lg * invMix + 168f * skyMix) * shade).toInt().coerceIn(0, 255)
                    val bb = ((lb * invMix + 218f * skyMix) * shade).toInt().coerceIn(0, 255)
                    finalColor = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                } else {
                    val specBoost = if (halfLambert > 0.86f) ((halfLambert - 0.86f) / 0.14f) * 28f else 0f
                    val rr = (lr * shade + specBoost).toInt().coerceIn(0, 255)
                    val gg = (lg * shade + specBoost).toInt().coerceIn(0, 255)
                    val bb = (lb * shade + specBoost).toInt().coerceIn(0, 255)
                    finalColor = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }

            visIdx[visCount] = t
            visDepth[visCount] = (szArr[a] + szArr[b] + szArr[c]) * 0.33333334f
            visColor[visCount] = finalColor
            visCount++
        }

        if (visCount > 1) {
            sortVisibleBackToFront(0, visCount - 1)
        }

        // 5. Single-pass Anti-Seam Triangle Draw (zero wireframe lines, zero hairline gaps!)
        triPaint.strokeWidth = (scalePx * 0.008f).coerceIn(0.55f, 1.05f)
        val path = reusableTriPath
        for (k in 0 until visCount) {
            val t = visIdx[k]
            val a = ti0[t]; val b = ti1[t]; val c = ti2[t]
            path.reset()
            path.moveTo(sxArr[a], syArr[a])
            path.lineTo(sxArr[b], syArr[b])
            path.lineTo(sxArr[c], syArr[c])
            path.close()
            triPaint.color = visColor[k]
            canvas.drawPath(path, triPaint)
        }

        // 6. Headlight Lens Bloom when Low/High Beam Active + Taillight Glow
        if (!mesh.isArrow && activeBeam > 0 && headProj.isNotEmpty()) {
            val hlR = scalePx * if (activeBeam >= 2) 0.24f else 0.16f
            val hlCore = if (activeBeam >= 2) 0xE6F0F9FF.toInt() else 0xCCFEF9C3.toInt()
            val hlEdge = if (activeBeam >= 2) 0x00BAE6FD else 0x00FEF08A
            for ((hx, hy) in headProj) {
                fillPaint.shader = RadialGradient(hx, hy, hlR, hlCore, hlEdge, Shader.TileMode.CLAMP)
                canvas.drawCircle(hx, hy, hlR, fillPaint)
            }
            fillPaint.shader = null
        }
        if (!mesh.isArrow && (isNight || isBraking || activeBeam > 0)) {
            val rlTail = projectLocal(-mesh.shadowHalfW * 0.65f, 0.62f, -mesh.shadowHalfL * 0.90f, withTilt = true)
            val rrTail = projectLocal(mesh.shadowHalfW * 0.65f, 0.62f, -mesh.shadowHalfL * 0.90f, withTilt = true)
            val glowR = scalePx * if (isBraking) 0.24f else 0.14f
            val glowCol = if (isBraking) 0xAAFF1E1E.toInt() else 0x52FF1E1E
            for ((gx, gy) in listOf(rlTail.first to rlTail.second, rrTail.first to rrTail.second)) {
                fillPaint.shader = RadialGradient(gx, gy, glowR, glowCol, 0x00FF1E1E, Shader.TileMode.CLAMP)
                canvas.drawCircle(gx, gy, glowR, fillPaint)
            }
            fillPaint.shader = null
        }

        val rlW = projectLocal(mesh.rearLeftWheel.x, mesh.rearLeftWheel.y, mesh.rearLeftWheel.z, withTilt = true)
        val rrW = projectLocal(mesh.rearRightWheel.x, mesh.rearRightWheel.y, mesh.rearRightWheel.z, withTilt = true)
        val exhPts = mesh.exhaustTips.map {
            val p = projectLocal(it.x, it.y, it.z, withTilt = true)
            p.first to p.second
        }
        return ProjectedAnchor(rlW.first, rlW.second, rrW.first, rrW.second, exhPts, headProj)
    }

}

class Car3DPreviewView(ctx: Context) : FrameLayout(ctx) {

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private val glPreview: GlCar3DView = GlCar3DView(ctx).apply {
        setZOrderOnTop(true)
    }
    private val canvasPreview: CanvasCarPreviewView = CanvasCarPreviewView(ctx)

    init {
        CarAvatarRenderer.init(ctx)
        addView(canvasPreview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(glPreview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        syncVisibility()
    }

    fun updateVehicle(newStyle: CarAvatarStyle, newColor: CarPaintColor) {
        style = newStyle
        paintColor = newColor
        canvasPreview.updateVehicle(newStyle, newColor)
        syncVisibility()
    }

    private fun syncVisibility() {
        val useGlb = (style == CarAvatarStyle.HYUNDAI_I20)
        glPreview.visibility = if (useGlb) View.VISIBLE else View.GONE
        canvasPreview.visibility = if (useGlb) View.GONE else View.VISIBLE
        if (useGlb) {
            glPreview.syncState(
                beamLevel = AppConfig.getEffectiveHeadlightBeam(context),
                braking = false,
                paintHex = if (paintColor.isStock) 0xFFCBD5E1.toInt() else paintColor.hex,
                accentHex = paintColor.accentHex,
                currentSpeedKmh = 0f
            )
            glPreview.onResume()
        } else {
            glPreview.onPause()
            canvasPreview.invalidate()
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

    override fun invalidate() {
        super.invalidate()
        canvasPreview.invalidate()
    }

    private class CanvasCarPreviewView(ctx: Context) : View(ctx) {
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
                    yawDeg = (yawDeg - dx * 0.65f + 360f) % 360f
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
                yawDeg = (yawDeg + dt * 26f) % 360f
            }

            val cx = w * 0.5f
            val cy = h * 0.58f
            val r = min(w, h) * 0.46f
            val accent = paintColor.accentHex
            bgPaint.shader = RadialGradient(
                cx, cy + h * 0.14f, r * 1.15f,
                Color.argb(65, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            canvas.drawOval(RectF(cx - r * 1.2f, cy + h * 0.04f, cx + r * 1.2f, cy + h * 0.36f), bgPaint)
            ringPaint.color = Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawOval(RectF(cx - r * 1.05f, cy + h * 0.08f, cx + r * 1.05f, cy + h * 0.33f), ringPaint)

            val mesh = CarAvatarRenderer.getMesh(context, style)
            CarAvatarRenderer.drawMesh3D(
                canvas = canvas,
                mesh = mesh,
                paintColor = paintColor,
                centerX = cx,
                centerY = cy,
                scalePx = min(w, h) * 0.85f,
                camPos = CarAvatarRenderer.Vec3(0f, 1.85f, -4.6f),
                camTarget = CarAvatarRenderer.Vec3(0f, 0.35f, 0f),
                yawDeg = yawDeg,
                pitchDeg = 0f,
                rollDeg = 0f,
                isNight = true,
                isBraking = false,
                drawHeadlightBeams = true,
                headlightBeamLevel = AppConfig.getEffectiveHeadlightBeam(context)
            )
            postInvalidateOnAnimation()
        }
    }
}
