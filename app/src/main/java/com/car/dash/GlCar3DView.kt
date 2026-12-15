package com.car.dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.MotionEvent
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vektor v4.8.0 Direct .GLB Native OpenGL ES 2.0 Renderer for Hyundai Elite i20.
 * - Loads `assets/cars/i20.glb` directly with ZERO conversion or decimation.
 * - Extracts original POSITION, smooth NORMAL, TEXCOORD_0, indices, and embedded PNG texture directly from the GLB.
 * - Renders smooth clearcoat studio automotive lighting + true 3D volumetric cylindrical headlight beams.
 * - 1:1 natural touch swipe 360° rotation with inertia (swipe left -> rotates left, swipe right -> rotates right).
 */
class GlCar3DView(context: Context) : GLSurfaceView(context) {

    @Volatile var headlightLevel: Int = 0
    @Volatile var isBraking: Boolean = false
    @Volatile var paintColorHex: Int = 0xFFCBD5E1.toInt()
    @Volatile var accentColorHex: Int = 0xFF0A84FF.toInt()

    @Volatile private var yawDeg: Float = 28f
    @Volatile private var yawVel: Float = 0f
    @Volatile private var isDragging: Boolean = false
    private var lastTouchX: Float = 0f

    private val renderer: CarGlRenderer

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderMediaOverlay(true)
        renderer = CarGlRenderer(context.applicationContext)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun syncState(beamLevel: Int, braking: Boolean, paintHex: Int, accentHex: Int) {
        headlightLevel = beamLevel
        isBraking = braking
        paintColorHex = paintHex
        accentColorHex = accentHex
    }

    fun resetAngle() {
        yawDeg = 28f
        yawVel = 0f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                yawVel = 0f
                lastTouchX = event.x
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                val delta = dx * 0.55f
                yawDeg = (yawDeg + delta) % 360f
                yawVel = delta * 0.78f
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

    private inner class CarGlRenderer(private val appCtx: Context) : Renderer {

        private var carProgram = 0
        private var beamProgram = 0
        private var carTexId = 0

        private var carVertBuf: FloatBuffer? = null
        private var carVertCount = 0

        private var floorVertBuf: FloatBuffer? = null
        private var floorVertCount = 0

        private var lowBeamBuf: FloatBuffer? = null
        private var lowBeamVertCount = 0
        private var highBeamBuf: FloatBuffer? = null
        private var highBeamVertCount = 0

        private val projMat = FloatArray(16)
        private val viewMat = FloatArray(16)
        private val modelMat = FloatArray(16)
        private val mvMat = FloatArray(16)
        private val mvpMat = FloatArray(16)

        private var lastFrameNs = 0L

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0.039f, 0.055f, 0.094f, 1.0f)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            GLES20.glDisable(GLES20.GL_CULL_FACE)

            carProgram = buildProgram(CAR_VS, CAR_FS)
            beamProgram = buildProgram(BEAM_VS, BEAM_FS)

            loadDirectGlb("cars/i20.glb")
            buildFloorDisc()
            lowBeamBuf = buildCylindricalBeams(isHigh = false).also { lowBeamVertCount = it.capacity() / 6 }
            highBeamBuf = buildCylindricalBeams(isHigh = true).also { highBeamVertCount = it.capacity() / 6 }
            lastFrameNs = System.nanoTime()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            GLES20.glViewport(0, 0, width, height)
            val aspect = width.toFloat() / height.toFloat()
            Matrix.perspectiveM(projMat, 0, 32f, aspect, 0.25f, 40f)
            Matrix.setLookAtM(
                viewMat, 0,
                0f, 2.05f, 6.45f,
                0f, 0.62f, 0.0f,
                0f, 1f, 0f
            )
        }

        override fun onDrawFrame(gl: GL10?) {
            val now = System.nanoTime()
            val dt = if (lastFrameNs == 0L) 0.016f else ((now - lastFrameNs) / 1e9f).coerceIn(0.004f, 0.05f)
            lastFrameNs = now

            if (!isDragging) {
                if (abs(yawVel) > 0.04f) {
                    yawDeg = (yawDeg + yawVel) % 360f
                    yawVel *= 0.92f
                } else {
                    yawVel = 0f
                    yawDeg = (yawDeg + dt * 5.5f) % 360f
                }
            }

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            Matrix.setIdentityM(modelMat, 0)
            Matrix.rotateM(modelMat, 0, yawDeg, 0f, 1f, 0f)
            Matrix.multiplyMM(mvMat, 0, viewMat, 0, modelMat, 0)
            Matrix.multiplyMM(mvpMat, 0, projMat, 0, mvMat, 0)

            drawFloorDisc()
            drawCarMesh()

            val beamLvl = headlightLevel
            if (beamLvl > 0) {
                drawHeadlightBeams(beamLvl >= 2)
            }
        }

        private fun drawFloorDisc() {
            val buf = floorVertBuf ?: return
            if (floorVertCount <= 0 || beamProgram == 0) return

            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)

            GLES20.glUseProgram(beamProgram)
            val uMvp = GLES20.glGetUniformLocation(beamProgram, "uMvp")
            val uColor = GLES20.glGetUniformLocation(beamProgram, "uColor")
            val uAlpha = GLES20.glGetUniformLocation(beamProgram, "uAlpha")
            val uMode = GLES20.glGetUniformLocation(beamProgram, "uMode")
            val aPos = GLES20.glGetAttribLocation(beamProgram, "aPos")
            val aData = GLES20.glGetAttribLocation(beamProgram, "aData")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            val ac = accentColorHex
            GLES20.glUniform3f(uColor, Color.red(ac) / 255f, Color.green(ac) / 255f, Color.blue(ac) / 255f)
            GLES20.glUniform1f(uAlpha, 0.85f)
            GLES20.glUniform1f(uMode, 1.0f)

            buf.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 6 * 4, buf)
            buf.position(3)
            GLES20.glEnableVertexAttribArray(aData)
            GLES20.glVertexAttribPointer(aData, 3, GLES20.GL_FLOAT, false, 6 * 4, buf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, floorVertCount)

            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aData)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        private fun drawCarMesh() {
            val buf = carVertBuf ?: return
            if (carVertCount <= 0 || carProgram == 0) return

            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDepthMask(true)

            GLES20.glUseProgram(carProgram)
            val uMvp = GLES20.glGetUniformLocation(carProgram, "uMvp")
            val uModel = GLES20.glGetUniformLocation(carProgram, "uModel")
            val uTex = GLES20.glGetUniformLocation(carProgram, "uTex")
            val uHasTex = GLES20.glGetUniformLocation(carProgram, "uHasTex")
            val uHeadlightOn = GLES20.glGetUniformLocation(carProgram, "uHeadlightLevel")
            val aPos = GLES20.glGetAttribLocation(carProgram, "aPos")
            val aNorm = GLES20.glGetAttribLocation(carProgram, "aNorm")
            val aUv = GLES20.glGetAttribLocation(carProgram, "aUv")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            GLES20.glUniformMatrix4fv(uModel, 1, false, modelMat, 0)
            GLES20.glUniform1f(uHeadlightOn, headlightLevel.toFloat())

            if (carTexId != 0) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, carTexId)
                GLES20.glUniform1i(uTex, 0)
                GLES20.glUniform1f(uHasTex, 1.0f)
            } else {
                GLES20.glUniform1f(uHasTex, 0.0f)
            }

            val stride = 8 * 4
            buf.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, stride, buf)
            buf.position(3)
            GLES20.glEnableVertexAttribArray(aNorm)
            GLES20.glVertexAttribPointer(aNorm, 3, GLES20.GL_FLOAT, false, stride, buf)
            buf.position(6)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, stride, buf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, carVertCount)

            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aNorm)
            GLES20.glDisableVertexAttribArray(aUv)
        }

        private fun drawHeadlightBeams(isHigh: Boolean) {
            val buf = if (isHigh) highBeamBuf else lowBeamBuf
            val cnt = if (isHigh) highBeamVertCount else lowBeamVertCount
            if (buf == null || cnt <= 0 || beamProgram == 0) return

            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
            GLES20.glDepthMask(false)

            GLES20.glUseProgram(beamProgram)
            val uMvp = GLES20.glGetUniformLocation(beamProgram, "uMvp")
            val uColor = GLES20.glGetUniformLocation(beamProgram, "uColor")
            val uAlpha = GLES20.glGetUniformLocation(beamProgram, "uAlpha")
            val uMode = GLES20.glGetUniformLocation(beamProgram, "uMode")
            val aPos = GLES20.glGetAttribLocation(beamProgram, "aPos")
            val aData = GLES20.glGetAttribLocation(beamProgram, "aData")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            if (isHigh) {
                GLES20.glUniform3f(uColor, 0.86f, 0.95f, 1.00f)
                GLES20.glUniform1f(uAlpha, 0.34f)
            } else {
                GLES20.glUniform3f(uColor, 1.00f, 0.94f, 0.74f)
                GLES20.glUniform1f(uAlpha, 0.28f)
            }
            GLES20.glUniform1f(uMode, 0.0f)

            buf.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 6 * 4, buf)
            buf.position(3)
            GLES20.glEnableVertexAttribArray(aData)
            GLES20.glVertexAttribPointer(aData, 3, GLES20.GL_FLOAT, false, 6 * 4, buf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, cnt)

            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aData)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        private fun loadDirectGlb(assetPath: String) {
            try {
                val bytes = appCtx.assets.open(assetPath).use { it.readBytes() }
                if (bytes.size < 28) return
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val magic = bb.int
                if (magic != 0x46546C67) return // "glTF"
                bb.int // version
                bb.int // total length
                val jsonLen = bb.int
                bb.int // JSON chunk type
                val jsonStr = String(bytes, 20, jsonLen, Charsets.UTF_8)
                val gltf = JSONObject(jsonStr)

                val binHeaderOff = 20 + jsonLen
                val binLen = ByteBuffer.wrap(bytes, binHeaderOff, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val binStart = binHeaderOff + 8

                val bufferViews = gltf.getJSONArray("bufferViews")
                val accessors = gltf.getJSONArray("accessors")
                val prim = gltf.getJSONArray("meshes").getJSONObject(0)
                    .getJSONArray("primitives").getJSONObject(0)
                val attrs = prim.getJSONObject("attributes")

                fun readFloats(accIdx: Int, nComp: Int): FloatArray {
                    val acc = accessors.getJSONObject(accIdx)
                    val bv = bufferViews.getJSONObject(acc.getInt("bufferView"))
                    val count = acc.getInt("count")
                    val off = binStart + bv.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0)
                    val stride = bv.optInt("byteStride", nComp * 4)
                    val out = FloatArray(count * nComp)
                    val r = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until count) {
                        val base = off + i * stride
                        for (c in 0 until nComp) {
                            out[i * nComp + c] = r.getFloat(base + c * 4)
                        }
                    }
                    return out
                }

                fun readIndices(accIdx: Int): IntArray {
                    val acc = accessors.getJSONObject(accIdx)
                    val bv = bufferViews.getJSONObject(acc.getInt("bufferView"))
                    val count = acc.getInt("count")
                    val ct = acc.getInt("componentType")
                    val off = binStart + bv.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0)
                    val out = IntArray(count)
                    val r = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until count) {
                        out[i] = when (ct) {
                            5123 -> r.getShort(off + i * 2).toInt() and 0xFFFF
                            5125 -> r.getInt(off + i * 4)
                            else -> bytes[off + i].toInt() and 0xFF
                        }
                    }
                    return out
                }

                val pos = readFloats(attrs.getInt("POSITION"), 3)
                val norm = if (attrs.has("NORMAL")) readFloats(attrs.getInt("NORMAL"), 3) else FloatArray(pos.size)
                val uv = if (attrs.has("TEXCOORD_0")) readFloats(attrs.getInt("TEXCOORD_0"), 2) else FloatArray((pos.size / 3) * 2)
                val indices = readIndices(prim.getInt("indices"))

                // Center X=0, ground Y=0, center Z=0, scale length to 3.90m
                var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
                val vCount = pos.size / 3
                for (i in 0 until vCount) {
                    val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
                }
                val cx = (minX + maxX) * 0.5f
                val cz = (minZ + maxZ) * 0.5f
                val scale = 3.90f / (maxZ - minZ).coerceAtLeast(0.01f)

                val interleaved = FloatArray(indices.size * 8)
                for (k in indices.indices) {
                    val vi = indices[k]
                    val o = k * 8
                    interleaved[o] = (pos[vi * 3] - cx) * scale
                    interleaved[o + 1] = (pos[vi * 3 + 1] - minY) * scale
                    interleaved[o + 2] = (pos[vi * 3 + 2] - cz) * scale
                    val nx = norm[vi * 3]; val ny = norm[vi * 3 + 1]; val nz = norm[vi * 3 + 2]
                    val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
                    interleaved[o + 3] = nx / nl
                    interleaved[o + 4] = ny / nl
                    interleaved[o + 5] = nz / nl
                    interleaved[o + 6] = uv[vi * 2]
                    interleaved[o + 7] = uv[vi * 2 + 1]
                }

                val fb = ByteBuffer.allocateDirect(interleaved.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                fb.put(interleaved).position(0)
                carVertBuf = fb
                carVertCount = indices.size

                // Decode embedded PNG texture directly from GLB bufferView
                val images = gltf.optJSONArray("images")
                if (images != null && images.length() > 0) {
                    val imgObj = images.getJSONObject(0)
                    if (imgObj.has("bufferView")) {
                        val ibv = bufferViews.getJSONObject(imgObj.getInt("bufferView"))
                        val imgOff = binStart + ibv.optInt("byteOffset", 0)
                        val imgLen = ibv.getInt("byteLength")
                        val bmp: Bitmap? = BitmapFactory.decodeByteArray(bytes, imgOff, imgLen)
                        if (bmp != null) {
                            val texIds = IntArray(1)
                            GLES20.glGenTextures(1, texIds, 0)
                            carTexId = texIds[0]
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, carTexId)
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
                            bmp.recycle()
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        private fun buildFloorDisc() {
            val segs = 48
            val rad = 2.45f
            val y = -0.01f
            val data = FloatArray(segs * 3 * 6)
            var idx = 0
            for (s in 0 until segs) {
                val a0 = (s.toFloat() / segs) * (Math.PI * 2.0)
                val a1 = ((s + 1).toFloat() / segs) * (Math.PI * 2.0)
                data[idx++] = 0f; data[idx++] = y; data[idx++] = 0f
                data[idx++] = 0f; data[idx++] = 0f; data[idx++] = 0f
                val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat()
                data[idx++] = c0 * rad; data[idx++] = y; data[idx++] = s0 * rad
                data[idx++] = c0; data[idx++] = s0; data[idx++] = 1f
                val c1 = cos(a1).toFloat(); val s1 = sin(a1).toFloat()
                data[idx++] = c1 * rad; data[idx++] = y; data[idx++] = s1 * rad
                data[idx++] = c1; data[idx++] = s1; data[idx++] = 1f
            }
            val fb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            fb.put(data).position(0)
            floorVertBuf = fb
            floorVertCount = segs * 3
        }

        private fun buildCylindricalBeams(isHigh: Boolean): FloatBuffer {
            val originsX = floatArrayOf(-0.56f, 0.56f)
            val zStart = 1.82f
            val reach = if (isHigh) 4.40f else 3.10f
            val yStart = 0.70f
            val yEnd = if (isHigh) 0.42f else 0.24f
            val segs = 16
            val rings = 5
            val shells = floatArrayOf(0.45f, 0.75f, 1.00f)
            val shellWeights = floatArrayOf(0.95f, 0.58f, 0.34f)
            val rStartBase = 0.11f
            val rEndBase = if (isHigh) 0.96f else 0.72f

            val list = ArrayList<Float>(2 * shells.size * rings * segs * 6 * 6)
            fun push(x: Float, y: Float, z: Float, along: Float, radial: Float, weight: Float) {
                list.add(x); list.add(y); list.add(z)
                list.add(along); list.add(radial); list.add(weight)
            }

            for (ox in originsX) {
                for (sh in shells.indices) {
                    val sc = shells[sh]
                    val wt = shellWeights[sh]
                    val r0b = rStartBase * sc
                    val r1b = rEndBase * sc
                    for (rIdx in 0 until rings) {
                        val t0 = rIdx.toFloat() / rings
                        val t1 = (rIdx + 1).toFloat() / rings
                        val z0 = zStart + reach * t0
                        val z1 = zStart + reach * t1
                        val yc0 = yStart + (yEnd - yStart) * t0
                        val yc1 = yStart + (yEnd - yStart) * t1
                        val rad0 = r0b + (r1b - r0b) * t0
                        val rad1 = r0b + (r1b - r0b) * t1
                        for (sIdx in 0 until segs) {
                            val a0 = (sIdx.toFloat() / segs) * (Math.PI * 2.0)
                            val a1 = ((sIdx + 1).toFloat() / segs) * (Math.PI * 2.0)
                            val ca0 = cos(a0).toFloat(); val sa0 = sin(a0).toFloat()
                            val ca1 = cos(a1).toFloat(); val sa1 = sin(a1).toFloat()
                            val e0 = 0.35f + 0.65f * abs(sa0)
                            val e1 = 0.35f + 0.65f * abs(sa1)

                            val x00 = ox + ca0 * rad0
                            val y00 = (yc0 + sa0 * rad0 * 0.68f).coerceAtLeast(0.02f)
                            val x01 = ox + ca1 * rad0
                            val y01 = (yc0 + sa1 * rad0 * 0.68f).coerceAtLeast(0.02f)
                            val x10 = ox + ca0 * rad1
                            val y10 = (yc1 + sa0 * rad1 * 0.68f).coerceAtLeast(0.02f)
                            val x11 = ox + ca1 * rad1
                            val y11 = (yc1 + sa1 * rad1 * 0.68f).coerceAtLeast(0.02f)

                            push(x00, y00, z0, t0, e0, wt)
                            push(x01, y01, z0, t0, e1, wt)
                            push(x10, y10, z1, t1, e0, wt)

                            push(x01, y01, z0, t0, e1, wt)
                            push(x11, y11, z1, t1, e1, wt)
                            push(x10, y10, z1, t1, e0, wt)
                        }
                    }
                }
            }

            val fb = ByteBuffer.allocateDirect(list.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            for (v in list) fb.put(v)
            fb.position(0)
            return fb
        }

        private fun buildProgram(vsSrc: String, fsSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            return p
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }
    }

    companion object {
        private const val CAR_VS = """
            precision highp float;
            attribute vec3 aPos;
            attribute vec3 aNorm;
            attribute vec2 aUv;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            varying vec3 vWorldPos;
            varying vec3 vWorldNorm;
            varying vec2 vUv;
            void main() {
                vec4 wp = uModel * vec4(aPos, 1.0);
                vWorldPos = wp.xyz;
                vWorldNorm = normalize((uModel * vec4(aNorm, 0.0)).xyz);
                vUv = aUv;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val CAR_FS = """
            precision highp float;
            uniform sampler2D uTex;
            uniform float uHasTex;
            uniform float uHeadlightLevel;
            varying vec3 vWorldPos;
            varying vec3 vWorldNorm;
            varying vec2 vUv;

            void main() {
                vec3 N = normalize(vWorldNorm);
                if (!gl_FrontFacing) N = -N;
                vec3 V = normalize(vec3(0.0, 2.05, 6.45) - vWorldPos);

                vec3 Lkey  = normalize(vec3(0.45, 0.85, 0.55));
                vec3 Lfill = normalize(vec3(-0.65, 0.50, 0.35));
                vec3 Lrim  = normalize(vec3(0.0, 0.45, -0.85));

                float diffKey  = max(dot(N, Lkey), 0.0);
                float diffFill = max(dot(N, Lfill), 0.0);
                float diffRim  = max(dot(N, Lrim), 0.0);
                float hemi     = N.y * 0.5 + 0.5;
                float fresnel  = pow(1.0 - max(dot(N, V), 0.0), 3.0);

                vec3 Hkey = normalize(Lkey + V);
                float specClear = pow(max(dot(N, Hkey), 0.0), 64.0) * 0.42;

                vec3 texCol = (uHasTex > 0.5) ? texture2D(uTex, vUv).rgb : vec3(0.78, 0.82, 0.88);
                // Clean studio automotive lighting preserving 100% original GLB PNG texture detail
                vec3 lit = texCol * (0.48 + 0.44 * diffKey + 0.18 * diffFill + 0.10 * hemi)
                         + vec3(specClear)
                         + vec3(0.55, 0.75, 1.0) * diffRim * fresnel * 0.14;

                gl_FragColor = vec4(clamp(lit, 0.0, 1.0), 1.0);
            }
        """

        private const val BEAM_VS = """
            precision highp float;
            attribute vec3 aPos;
            attribute vec3 aData;
            uniform mat4 uMvp;
            varying vec3 vData;
            void main() {
                vData = aData;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val BEAM_FS = """
            precision highp float;
            uniform vec3 uColor;
            uniform float uAlpha;
            uniform float uMode;
            varying vec3 vData;
            void main() {
                if (uMode > 0.5) {
                    float r = length(vData.xy);
                    if (r > 1.0) discard;
                    float shadow = smoothstep(0.86, 0.18, r) * 0.58;
                    float ring = smoothstep(0.92, 0.88, r) * smoothstep(0.82, 0.86, r) * 0.45;
                    vec3 col = mix(vec3(0.01, 0.02, 0.04), uColor, ring / max(shadow + ring, 0.001));
                    float a = clamp((shadow + ring) * uAlpha, 0.0, 0.88);
                    gl_FragColor = vec4(col, a);
                    return;
                }
                float along = clamp(vData.x, 0.0, 1.0);
                float radial = clamp(vData.y, 0.0, 1.0);
                float weight = vData.z;
                float lenFade = pow(1.0 - along, 1.75);
                float hotBulb = pow(1.0 - along, 5.5) * 0.55;
                float a = clamp((lenFade + hotBulb) * radial * weight * uAlpha, 0.0, 0.85);
                if (a <= 0.004) discard;
                gl_FragColor = vec4(uColor, a);
            }
        """
    }
}
