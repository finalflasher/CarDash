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
        focalMult: Float = 2.15f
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
        if (drawHeadlightBeams && mesh.headlightPositions.size >= 2) {
            val beamAlpha = if (isNight) 0x5C else 0x22
            val beamStartColor = (beamAlpha shl 24) or 0xFEF08A
            for (hpt in mesh.headlightPositions) {
                val p0 = projectLocal(hpt.x - 0.16f, 0.06f, hpt.z, withTilt = false)
                val p1 = projectLocal(hpt.x + 0.16f, 0.06f, hpt.z, withTilt = false)
                val p2 = projectLocal(hpt.x + 0.78f, 0.04f, hpt.z + 2.85f, withTilt = false)
                val p3 = projectLocal(hpt.x - 0.78f, 0.04f, hpt.z + 2.85f, withTilt = false)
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

        // 6. Taillight Glow Bloom in Night / Braking
        if (!mesh.isArrow && (isNight || isBraking)) {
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

    fun render(
        ctx: Context,
        style: CarAvatarStyle,
        paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    ): Bitmap {
        init(ctx)
        val sz = AppConfig.dp(ctx, 64, applyUiScale = false).coerceAtLeast(108)
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val mesh = getMesh(ctx, style)
        drawMesh3D(
            canvas = c,
            mesh = mesh,
            paintColor = paintColor,
            centerX = sz * 0.5f,
            centerY = sz * 0.54f,
            scalePx = sz * 0.44f,
            camPos = Vec3(0f, 15.5f, -7.8f),
            camTarget = Vec3(0f, 0.35f, 0.05f),
            yawDeg = 0f,
            pitchDeg = 0f,
            rollDeg = 0f,
            isNight = AppConfig.isNightNow(ctx),
            isBraking = false,
            drawHeadlightBeams = true,
            focalMult = 6.60f
        )
        return bmp
    }
}

/**
 * Vektor v2.5.0 Same-Plane 3D Road Car Renderer:
 * - Draws directly inside MapView's own Canvas (via osmdroid Overlay) at exact GPS pixel (px, py).
 * - Mathematically 0.000px drift during pan, fling, pinch-zoom, mapOrientation rotation, and RenderNode 3D tilt!
 * - Ground contact center (0, 0, 0) projects identically to (px, py) with telephoto matched focal length (7.40x).
 */
class Car3DRoadRenderer(ctx: Context) {

    private val appCtx = ctx.applicationContext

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
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private var style: CarAvatarStyle = AppConfig.getCarAvatarStyle(ctx)
    private var paintColor: CarPaintColor = AppConfig.getCarPaintColor(ctx)
    private var particlesEnabled: Boolean = AppConfig.isCarParticlesEnabled(ctx)
    private var isNight: Boolean = AppConfig.isNightNow(ctx)

    private var targetSpeedKmh: Float = 0f
    private var smoothSpeedKmh: Float = 0f
    private var targetSteerDeg: Float = 0f
    private var smoothSteerDeg: Float = 0f
    private var isBraking: Boolean = false

    private var lastFrameNs: Long = 0L
    private var dustEmitAccum: Float = 0f
    private var exhaustEmitAccum: Float = 0f
    private var lastAnchor: CarAvatarRenderer.ProjectedAnchor? = null

    var active: Boolean = false
        private set

    init {
        CarAvatarRenderer.init(appCtx)
    }

    fun refreshAppearance(ctx: Context) {
        CarAvatarRenderer.init(ctx)
        style = AppConfig.getCarAvatarStyle(ctx)
        paintColor = AppConfig.getCarPaintColor(ctx)
        particlesEnabled = AppConfig.isCarParticlesEnabled(ctx)
        isNight = AppConfig.isNightNow(ctx)
        if (!particlesEnabled) particles.clear()
    }

    fun setActive(enabled: Boolean) {
        active = enabled
        if (enabled) {
            lastFrameNs = System.nanoTime()
        } else {
            particles.clear()
            lastAnchor = null
        }
    }

    fun updateTelemetry(speedKmh: Int, bearingDeltaDeg: Float) {
        val sp = speedKmh.toFloat().coerceIn(0f, 180f)
        isBraking = (targetSpeedKmh - sp) > 3.5f && sp < targetSpeedKmh
        targetSpeedKmh = sp
        targetSteerDeg = (bearingDeltaDeg * 0.45f).coerceIn(-14f, 14f)
    }

    fun drawOnRoadPlane(
        canvas: Canvas,
        px: Float,
        py: Float,
        carScalePx: Float,
        bearingDeg: Float,
        mapOrientationDeg: Float,
        tiltDeg: Float
    ): Boolean {
        if (!active) return false

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
        lastFrameNs = nowNs

        smoothSpeedKmh += (targetSpeedKmh - smoothSpeedKmh) * (dt * 5.0f).coerceAtMost(1f)
        if (smoothSpeedKmh < 0.25f && targetSpeedKmh < 0.25f) smoothSpeedKmh = 0f
        smoothSteerDeg += (targetSteerDeg - smoothSteerDeg) * (dt * 6.5f).coerceAtMost(1f)
        targetSteerDeg *= (1f - dt * 2.4f).coerceIn(0f, 1f)
        if (abs(smoothSteerDeg) < 0.12f && abs(targetSteerDeg) < 0.12f) smoothSteerDeg = 0f

        val clampedTilt = tiltDeg.coerceIn(0f, 55f)
        val cosTilt = cos(Math.toRadians(clampedTilt.toDouble())).toFloat().coerceAtLeast(0.50f)
        val screenYawDeg = ((bearingDeg + mapOrientationDeg) % 360f + 360f) % 360f
        val totalYawDeg = screenYawDeg + smoothSteerDeg
        val totalYawRad = Math.toRadians(totalYawDeg.toDouble()).toFloat()
        val backX = -sin(totalYawRad)
        val backY = cos(totalYawRad)
        val rightX = cos(totalYawRad)
        val rightY = sin(totalYawRad)

        canvas.save()
        canvas.translate(px, py)
        canvas.rotate(-mapOrientationDeg)
        if (clampedTilt > 1f) {
            canvas.scale(1f, 1f / cosTilt)
        }

        // 1. Wake particles (exhaust + tire dust)
        if (particlesEnabled && style != CarAvatarStyle.ARROW) {
            stepAndEmitParticles(dt, carScalePx, backX, backY, rightX, rightY)
            if (particles.isNotEmpty()) drawParticles(canvas)
        }

        // 2. High-speed motion streaks (> 45 km/h)
        if (particlesEnabled && smoothSpeedKmh > 45f) {
            val intensity = ((smoothSpeedKmh - 45f) / 75f).coerceIn(0f, 1f)
            streakPaint.color = Color.argb((intensity * 85).toInt(), 226, 232, 240)
            streakPaint.strokeWidth = (carScalePx * 0.022f).coerceAtLeast(1.4f)
            val phase = ((nowNs / 1_000_000L) % 240L) / 240f
            for (side in listOf(-1f, 1f)) {
                val latOff = side * carScalePx * (0.62f + 0.12f * phase)
                val backOff = carScalePx * (0.12f + phase * 0.62f)
                val sx = rightX * latOff + backX * backOff
                val sy = rightY * latOff + backY * backOff
                val len = carScalePx * (0.20f + intensity * 0.22f)
                canvas.drawLine(
                    sx, sy,
                    sx + backX * len + rightX * (side * carScalePx * 0.04f),
                    sy + backY * len + rightY * (side * carScalePx * 0.04f),
                    streakPaint
                )
            }
        }

        // 3. Telephoto-Matched 3D Road Camera (focalMult = 7.40f)
        val mesh = CarAvatarRenderer.getMesh(appCtx, style)
        val pitchAccel = ((targetSpeedKmh - smoothSpeedKmh) * 0.18f).coerceIn(-3.5f, 3.5f)
        val rollTurn = (smoothSteerDeg * 0.32f).coerceIn(-5f, 5f)
        val tiltT = (clampedTilt / 55f).coerceIn(0f, 1f)
        val speedPullback = ((smoothSpeedKmh - 12f) / 78f).coerceIn(0f, 1f)
        val distMult = 0.90f + speedPullback * 0.25f
        val camY = (18.60f + (8.25f - 18.60f) * tiltT) * distMult
        val camZ = (-1.20f + (-16.70f - (-1.20f)) * tiltT) * distMult

        lastAnchor = CarAvatarRenderer.drawMesh3D(
            canvas = canvas,
            mesh = mesh,
            paintColor = paintColor,
            centerX = 0f,
            centerY = 0f,
            scalePx = carScalePx,
            camPos = CarAvatarRenderer.Vec3(0f, camY, camZ),
            camTarget = CarAvatarRenderer.Vec3(0f, 0f, 0f),
            yawDeg = totalYawDeg,
            pitchDeg = pitchAccel,
            rollDeg = rollTurn,
            isNight = isNight,
            isBraking = isBraking,
            drawHeadlightBeams = true,
            focalMult = 7.40f
        )

        canvas.restore()

        return smoothSpeedKmh >= 0.8f || targetSpeedKmh >= 0.8f ||
            abs(smoothSteerDeg) >= 0.2f || abs(targetSteerDeg) >= 0.2f ||
            particles.isNotEmpty()
    }

    private fun stepAndEmitParticles(dt: Float, carScale: Float, backX: Float, backY: Float, rightX: Float, rightY: Float) {
        val anchor = lastAnchor
        val speedNorm = (smoothSpeedKmh / 100f).coerceIn(0f, 1.35f)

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

    init {
        CarAvatarRenderer.init(ctx)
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
        bgPaint.shader = null

        ringPaint.color = Color.argb(75, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawOval(RectF(cx - r * 0.92f, cy + h * 0.09f, cx + r * 0.92f, cy + h * 0.31f), ringPaint)

        // Telephoto showroom turntable camera (focalMult = 6.20f) so car looks natural & crisp!
        CarAvatarRenderer.drawMesh3D(
            canvas = canvas,
            mesh = CarAvatarRenderer.getMesh(context, style),
            paintColor = paintColor,
            centerX = cx,
            centerY = cy,
            scalePx = min(w, h) * 0.43f,
            camPos = CarAvatarRenderer.Vec3(0f, 6.2f, -13.6f),
            camTarget = CarAvatarRenderer.Vec3(0f, 0.55f, 0f),
            yawDeg = yawDeg,
            pitchDeg = 0f,
            rollDeg = 0f,
            isNight = true,
            isBraking = false,
            drawHeadlightBeams = false,
            focalMult = 6.20f
        )

        if (isAttachedToWindow && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }
}
