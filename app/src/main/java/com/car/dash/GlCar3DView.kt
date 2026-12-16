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
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vektor v4.9.0 Direct Multi-Mesh .GLB Native OpenGL ES 2.0 Renderer for Hyundai Elite i20.
 * - Loads `assets/cars/i20.glb` directly with ZERO conversion or decimation.
 * - Walks full glTF scene graph to extract car body + all 4 separate wheel objects with exact axle pivots.
 * - Spins all 4 wheels around their exact +X axle proportional to live `speedKmh` (forward rolling).
 * - Decodes embedded JPEG/PNG texture directly from the GLB with mipmaps + automotive clearcoat lighting.
 * - 1:1 natural touch swipe 360° rotation with inertia.
 */
class GlCar3DView(context: Context) : GLSurfaceView(context) {

    @Volatile var headlightLevel: Int = 0
    @Volatile var isBraking: Boolean = false
    @Volatile var paintColorHex: Int = 0xFFCBD5E1.toInt()
    @Volatile var accentColorHex: Int = 0xFF0A84FF.toInt()
    @Volatile var speedKmh: Float = 0f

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

    fun syncState(beamLevel: Int, braking: Boolean, paintHex: Int, accentHex: Int, currentSpeedKmh: Float = speedKmh) {
        headlightLevel = beamLevel
        isBraking = braking
        paintColorHex = paintHex
        accentColorHex = accentHex
        speedKmh = currentSpeedKmh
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

    private data class WheelPart(
        val buf: FloatBuffer,
        val vertCount: Int,
        val pivotX: Float,
        val pivotY: Float,
        val pivotZ: Float
    )

    private inner class CarGlRenderer(private val appCtx: Context) : Renderer {

        private var carProgram = 0
        private var beamProgram = 0
        private var carTexId = 0

        private var bodyVertBuf: FloatBuffer? = null
        private var bodyVertCount = 0
        private val wheelParts = ArrayList<WheelPart>(4)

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
        private val wheelModelMat = FloatArray(16)
        private val wheelMvMat = FloatArray(16)
        private val wheelMvpMat = FloatArray(16)

        private var lastFrameNs = 0L
        private var wheelSpinDeg = 0f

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
            Matrix.perspectiveM(projMat, 0, 33f, aspect, 0.25f, 45f)
            Matrix.setLookAtM(
                viewMat, 0,
                0f, 2.25f, 7.35f,
                0f, 0.56f, 0.0f,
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

            // Real-world wheel spin: Elite i20 tire radius ~0.31m => deg/s = (kmh/3.6 / 0.31) * (180/PI)
            val spd = speedKmh
            if (spd > 0.3f) {
                val degPerSec = (spd / 3.6f / 0.31f) * (180f / PI.toFloat())
                wheelSpinDeg = (wheelSpinDeg + degPerSec * dt) % 360f
            }

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            Matrix.setIdentityM(modelMat, 0)
            Matrix.rotateM(modelMat, 0, yawDeg, 0f, 1f, 0f)
            Matrix.multiplyMM(mvMat, 0, viewMat, 0, modelMat, 0)
            Matrix.multiplyMM(mvpMat, 0, projMat, 0, mvMat, 0)

            drawFloorDisc()
            drawCarAndWheels()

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

        private fun drawBufferWithMatrices(
            buf: FloatBuffer,
            vertCount: Int,
            mvp: FloatArray,
            model: FloatArray,
            uMvp: Int,
            uModel: Int,
            aPos: Int,
            aNorm: Int,
            aUv: Int
        ) {
            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0)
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
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertCount)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aNorm)
            GLES20.glDisableVertexAttribArray(aUv)
        }

        private fun drawCarAndWheels() {
            val bodyBuf = bodyVertBuf ?: return
            if (bodyVertCount <= 0 || carProgram == 0) return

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

            GLES20.glUniform1f(uHeadlightOn, headlightLevel.toFloat())
            if (carTexId != 0) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, carTexId)
                GLES20.glUniform1i(uTex, 0)
                GLES20.glUniform1f(uHasTex, 1.0f)
            } else {
                GLES20.glUniform1f(uHasTex, 0.0f)
            }

            // 1. Draw Car Body
            drawBufferWithMatrices(bodyBuf, bodyVertCount, mvpMat, modelMat, uMvp, uModel, aPos, aNorm, aUv)

            // 2. Draw all 4 separate Wheel objects rotating forward (+X axis) around their exact axles
            for (i in 0 until wheelParts.size) {
                val wp = wheelParts[i]
                System.arraycopy(modelMat, 0, wheelModelMat, 0, 16)
                Matrix.translateM(wheelModelMat, 0, wp.pivotX, wp.pivotY, wp.pivotZ)
                Matrix.rotateM(wheelModelMat, 0, wheelSpinDeg, 1f, 0f, 0f)
                Matrix.multiplyMM(wheelMvMat, 0, viewMat, 0, wheelModelMat, 0)
                Matrix.multiplyMM(wheelMvpMat, 0, projMat, 0, wheelMvMat, 0)
                drawBufferWithMatrices(wp.buf, wp.vertCount, wheelMvpMat, wheelModelMat, uMvp, uModel, aPos, aNorm, aUv)
            }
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

        private data class RawNodeMesh(
            val pos: FloatArray,
            val norm: FloatArray,
            val uv: FloatArray,
            val indices: IntArray,
            val tx: Float,
            val ty: Float,
            val tz: Float,
            val zSpan: Float
        )

        private fun loadDirectGlb(assetPath: String) {
            try {
                wheelParts.clear()
                val bytes = appCtx.assets.open(assetPath).use { it.readBytes() }
                if (bytes.size < 28) return
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (bb.int != 0x46546C67) return // "glTF"
                bb.int // version
                bb.int // total length
                val jsonLen = bb.int
                bb.int // JSON chunk type
                val jsonStr = String(bytes, 20, jsonLen, Charsets.UTF_8)
                val gltf = JSONObject(jsonStr)

                val binHeaderOff = 20 + jsonLen
                val binStart = binHeaderOff + 8

                val bufferViews = gltf.getJSONArray("bufferViews")
                val accessors = gltf.getJSONArray("accessors")
                val meshes = gltf.getJSONArray("meshes")
                val nodes = gltf.optJSONArray("nodes")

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

                val collected = ArrayList<RawNodeMesh>()

                fun addMesh(meshIdx: Int, wx: Float, wy: Float, wz: Float) {
                    val mObj = meshes.getJSONObject(meshIdx)
                    val prims = mObj.getJSONArray("primitives")
                    for (pi in 0 until prims.length()) {
                        val prim = prims.getJSONObject(pi)
                        val attrs = prim.getJSONObject("attributes")
                        val pos = readFloats(attrs.getInt("POSITION"), 3)
                        val norm = if (attrs.has("NORMAL")) readFloats(attrs.getInt("NORMAL"), 3) else FloatArray(pos.size)
                        val uv = if (attrs.has("TEXCOORD_0")) readFloats(attrs.getInt("TEXCOORD_0"), 2) else FloatArray((pos.size / 3) * 2)
                        val indices = if (prim.has("indices")) {
                            readIndices(prim.getInt("indices"))
                        } else {
                            IntArray(pos.size / 3) { it }
                        }
                        var lMinZ = Float.MAX_VALUE; var lMaxZ = -Float.MAX_VALUE
                        for (i in 0 until pos.size / 3) {
                            val z = pos[i * 3 + 2]
                            if (z < lMinZ) lMinZ = z
                            if (z > lMaxZ) lMaxZ = z
                        }
                        collected.add(RawNodeMesh(pos, norm, uv, indices, wx, wy, wz, lMaxZ - lMinZ))
                    }
                }

                fun walkNode(nodeIdx: Int, px: Float, py: Float, pz: Float) {
                    if (nodes == null || nodeIdx < 0 || nodeIdx >= nodes.length()) return
                    val n = nodes.getJSONObject(nodeIdx)
                    val tArr: JSONArray? = n.optJSONArray("translation")
                    val wx = px + (tArr?.optDouble(0, 0.0)?.toFloat() ?: 0f)
                    val wy = py + (tArr?.optDouble(1, 0.0)?.toFloat() ?: 0f)
                    val wz = pz + (tArr?.optDouble(2, 0.0)?.toFloat() ?: 0f)
                    if (n.has("mesh")) {
                        addMesh(n.getInt("mesh"), wx, wy, wz)
                    }
                    val children = n.optJSONArray("children")
                    if (children != null) {
                        for (ci in 0 until children.length()) {
                            walkNode(children.getInt(ci), wx, wy, wz)
                        }
                    }
                }

                val scenes = gltf.optJSONArray("scenes")
                if (scenes != null && scenes.length() > 0 && nodes != null) {
                    val rootNodes = scenes.getJSONObject(0).optJSONArray("nodes")
                    if (rootNodes != null) {
                        for (ri in 0 until rootNodes.length()) {
                            walkNode(rootNodes.getInt(ri), 0f, 0f, 0f)
                        }
                    }
                }
                if (collected.isEmpty()) {
                    for (mi in 0 until meshes.length()) addMesh(mi, 0f, 0f, 0f)
                }
                if (collected.isEmpty()) return

                // Compute global bounding box across body + all 4 wheels
                var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
                for (rm in collected) {
                    val vc = rm.pos.size / 3
                    for (i in 0 until vc) {
                        val x = rm.pos[i * 3] + rm.tx
                        val y = rm.pos[i * 3 + 1] + rm.ty
                        val z = rm.pos[i * 3 + 2] + rm.tz
                        if (x < minX) minX = x; if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
                    }
                }
                val cx = (minX + maxX) * 0.5f
                val cz = (minZ + maxZ) * 0.5f
                val totalLen = (maxZ - minZ).coerceAtLeast(0.01f)
                val scale = 3.90f / totalLen

                // Separate body meshes from wheel meshes (wheels are compact ~18% of car length)
                val bodyMeshes = ArrayList<RawNodeMesh>()
                val wheelMeshes = ArrayList<RawNodeMesh>()
                if (collected.size == 1) {
                    bodyMeshes.add(collected[0])
                } else {
                    for (rm in collected) {
                        if (rm.zSpan < totalLen * 0.35f) wheelMeshes.add(rm) else bodyMeshes.add(rm)
                    }
                }

                // Pack combined body mesh in car-normalized space
                val totalBodyIndices = bodyMeshes.sumOf { it.indices.size }
                if (totalBodyIndices > 0) {
                    val interleaved = FloatArray(totalBodyIndices * 8)
                    var o = 0
                    for (rm in bodyMeshes) {
                        for (vi in rm.indices) {
                            interleaved[o] = (rm.pos[vi * 3] + rm.tx - cx) * scale
                            interleaved[o + 1] = (rm.pos[vi * 3 + 1] + rm.ty - minY) * scale
                            interleaved[o + 2] = (rm.pos[vi * 3 + 2] + rm.tz - cz) * scale
                            val nx = rm.norm[vi * 3]; val ny = rm.norm[vi * 3 + 1]; val nz = rm.norm[vi * 3 + 2]
                            val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
                            interleaved[o + 3] = nx / nl
                            interleaved[o + 4] = ny / nl
                            interleaved[o + 5] = nz / nl
                            interleaved[o + 6] = rm.uv[vi * 2]
                            interleaved[o + 7] = rm.uv[vi * 2 + 1]
                            o += 8
                        }
                    }
                    val fb = ByteBuffer.allocateDirect(interleaved.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    fb.put(interleaved).position(0)
                    bodyVertBuf = fb
                    bodyVertCount = totalBodyIndices
                }

                // Pack each wheel centered at its exact local axle pivot (0,0,0) with world normalized pivot
                for (wm in wheelMeshes) {
                    val wArr = FloatArray(wm.indices.size * 8)
                    var o = 0
                    for (vi in wm.indices) {
                        wArr[o] = wm.pos[vi * 3] * scale
                        wArr[o + 1] = wm.pos[vi * 3 + 1] * scale
                        wArr[o + 2] = wm.pos[vi * 3 + 2] * scale
                        val nx = wm.norm[vi * 3]; val ny = wm.norm[vi * 3 + 1]; val nz = wm.norm[vi * 3 + 2]
                        val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
                        wArr[o + 3] = nx / nl
                        wArr[o + 4] = ny / nl
                        wArr[o + 5] = nz / nl
                        wArr[o + 6] = wm.uv[vi * 2]
                        wArr[o + 7] = wm.uv[vi * 2 + 1]
                        o += 8
                    }
                    val fb = ByteBuffer.allocateDirect(wArr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    fb.put(wArr).position(0)
                    wheelParts.add(
                        WheelPart(
                            buf = fb,
                            vertCount = wm.indices.size,
                            pivotX = (wm.tx - cx) * scale,
                            pivotY = (wm.ty - minY) * scale,
                            pivotZ = (wm.tz - cz) * scale
                        )
                    )
                }

                // Decode embedded JPEG/PNG texture directly from GLB bufferView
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
            val segs = 16
            val length = if (isHigh) 3.4f else 2.2f
            val startR = if (isHigh) 0.14f else 0.12f
            val endR = if (isHigh) 0.72f else 0.52f
            val yStart = 0.64f
            val yEnd = if (isHigh) 0.42f else 0.18f
            val zStart = 1.88f
            val xOffsets = floatArrayOf(-0.62f, 0.62f)
            val data = FloatArray(xOffsets.size * segs * 6 * 6)
            var o = 0
            for (hx in xOffsets) {
                for (s in 0 until segs) {
                    val a0 = (s.toFloat() / segs) * (Math.PI * 2.0)
                    val a1 = ((s + 1).toFloat() / segs) * (Math.PI * 2.0)
                    val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat()
                    val c1 = cos(a1).toFloat(); val s1 = sin(a1).toFloat()
                    val p0x = hx + c0 * startR; val p0y = yStart + s0 * startR; val p0z = zStart
                    val p1x = hx + c1 * startR; val p1y = yStart + s1 * startR; val p1z = zStart
                    val p2x = hx + c0 * endR;   val p2y = yEnd + s0 * endR;     val p2z = zStart + length
                    val p3x = hx + c1 * endR;   val p3y = yEnd + s1 * endR;     val p3z = zStart + length

                    fun putV(x: Float, y: Float, z: Float, t: Float, radial: Float) {
                        data[o++] = x; data[o++] = y; data[o++] = z
                        data[o++] = t; data[o++] = radial; data[o++] = 0f
                    }
                    putV(p0x, p0y, p0z, 0f, 1f); putV(p1x, p1y, p1z, 0f, 1f); putV(p2x, p2y, p2z, 1f, 1f)
                    putV(p1x, p1y, p1z, 0f, 1f); putV(p3x, p3y, p3z, 1f, 1f); putV(p2x, p2y, p2z, 1f, 1f)
                }
            }
            val fb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            fb.put(data).position(0)
            return fb
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }

        private fun buildProgram(vs: String, fs: String): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, compileShader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, compileShader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            return p
        }
    }

    companion object {
        private const val CAR_VS = """
            uniform mat4 uMvp;
            uniform mat4 uModel;
            attribute vec3 aPos;
            attribute vec3 aNorm;
            attribute vec2 aUv;
            varying vec3 vNormW;
            varying vec3 vPosW;
            varying vec2 vUv;
            void main() {
                vec4 pw = uModel * vec4(aPos, 1.0);
                vPosW = pw.xyz;
                vNormW = normalize(mat3(uModel) * aNorm);
                vUv = aUv;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val CAR_FS = """
            precision mediump float;
            uniform sampler2D uTex;
            uniform float uHasTex;
            uniform float uHeadlightLevel;
            varying vec3 vNormW;
            varying vec3 vPosW;
            varying vec2 vUv;
            void main() {
                vec3 N = normalize(vNormW);
                vec3 V = normalize(vec3(0.0, 2.25, 7.35) - vPosW);
                vec3 L1 = normalize(vec3(0.45, 0.85, 0.55));
                vec3 L2 = normalize(vec3(-0.55, 0.45, -0.50));
                float d1 = max(dot(N, L1), 0.0);
                float d2 = max(dot(N, L2), 0.0);
                float hemi = clamp(N.y * 0.5 + 0.5, 0.0, 1.0);

                vec3 base = (uHasTex > 0.5) ? texture2D(uTex, vUv).rgb : vec3(0.80, 0.84, 0.89);
                vec3 H = normalize(L1 + V);
                float spec = pow(max(dot(N, H), 0.0), 36.0) * 0.28;
                float rim = pow(1.0 - max(dot(N, V), 0.0), 3.0) * 0.14;

                vec3 col = base * (0.44 + 0.34 * hemi + 0.50 * d1 + 0.16 * d2) + vec3(spec) + vec3(0.42, 0.68, 0.96) * rim;
                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """

        private const val BEAM_VS = """
            uniform mat4 uMvp;
            attribute vec3 aPos;
            attribute vec3 aData;
            varying vec3 vData;
            void main() {
                vData = aData;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val BEAM_FS = """
            precision mediump float;
            uniform vec3 uColor;
            uniform float uAlpha;
            uniform float uMode;
            varying vec3 vData;
            void main() {
                if (uMode > 0.5) {
                    float r = length(vData.xy);
                    float ring = smoothstep(0.92, 0.97, r) * (1.0 - smoothstep(0.97, 1.0, r));
                    float glow = (1.0 - smoothstep(0.0, 0.95, r)) * 0.14;
                    float a = (ring * 0.65 + glow) * uAlpha;
                    gl_FragColor = vec4(uColor, a);
                } else {
                    float t = clamp(vData.x, 0.0, 1.0);
                    float fade = pow(1.0 - t, 1.8);
                    gl_FragColor = vec4(uColor, fade * uAlpha);
                }
            }
        """
    }
}
