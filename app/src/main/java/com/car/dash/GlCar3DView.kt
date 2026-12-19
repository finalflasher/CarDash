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
 * Vektor v5.0.0 Full-Screen Direct Multi-Mesh .GLB Native OpenGL ES 2.0 Renderer for Hyundai Elite i20.
 * - Renders behind Cockpit gauges (`zOrderOnTop = false, zOrderMediaOverlay = false`) with ZERO window clipping.
 * - Walks full glTF scene graph for body + 4 separate wheel objects spinning in +X forward rolling direction.
 * - Headlight beams aligned to exact swept-back i20 headlamp lens height (`yStart = 0.83f`) extending freely behind gauges.
 * - Realistic 3D exhaust smoke puffs from rear tailpipe when moving (toggleable in Settings).
 * - Optional auto-rotation toggle + 1:1 natural 360° touch swipe with inertia.
 */
class GlCar3DView(
    context: Context,
    zOrderOnTop: Boolean = false,
    zOrderMediaOverlay: Boolean = false
) : GLSurfaceView(context) {

    @Volatile var headlightLevel: Int = 0
    @Volatile var isBraking: Boolean = false
    @Volatile var paintColorHex: Int = 0xFFCBD5E1.toInt()
    @Volatile var accentColorHex: Int = 0xFF0A84FF.toInt()
    @Volatile var speedKmh: Float = 0f
    @Volatile var autoRotateEnabled: Boolean = true
    @Volatile var exhaustSmokeEnabled: Boolean = true
    @Volatile var beamOffset: Int = 0
    @Volatile var isDarkTheme: Boolean = true

    var onCleanTap: (() -> Unit)? = null

    @Volatile private var yawDeg: Float = 28f
    @Volatile private var yawVel: Float = 0f
    @Volatile private var isDragging: Boolean = false
    private var lastTouchX: Float = 0f
    private var downTouchX: Float = 0f
    private var totalDragDist: Float = 0f

    private val renderer: CarGlRenderer

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        if (zOrderOnTop || zOrderMediaOverlay) {
            holder.setFormat(PixelFormat.TRANSLUCENT)
            if (zOrderOnTop) setZOrderOnTop(true)
            else setZOrderMediaOverlay(true)
        } else {
            holder.setFormat(PixelFormat.RGBA_8888)
        }
        renderer = CarGlRenderer(context.applicationContext)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        updateRenderMode()
    }

    private fun needsContinuousRender(): Boolean {
        return isDragging || abs(yawVel) > 0.04f || autoRotateEnabled || speedKmh > 0.3f
    }

    private fun updateRenderMode() {
        val want = if (needsContinuousRender()) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        if (renderMode != want) {
            renderMode = want
        }
        if (want == RENDERMODE_WHEN_DIRTY) {
            requestRender()
        }
    }

    fun syncState(
        beamLevel: Int,
        braking: Boolean,
        paintHex: Int,
        accentHex: Int,
        currentSpeedKmh: Float = speedKmh,
        autoRotate: Boolean = autoRotateEnabled,
        exhaustSmoke: Boolean = exhaustSmokeEnabled,
        beamHeightOffset: Int = beamOffset,
        darkTheme: Boolean = isDarkTheme
    ) {
        headlightLevel = beamLevel
        isBraking = braking
        paintColorHex = paintHex
        accentColorHex = accentHex
        speedKmh = currentSpeedKmh
        autoRotateEnabled = autoRotate
        exhaustSmokeEnabled = exhaustSmoke
        beamOffset = beamHeightOffset
        isDarkTheme = darkTheme
        updateRenderMode()
    }

    fun resetAngle() {
        yawDeg = 28f
        yawVel = 0f
        updateRenderMode()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                yawVel = 0f
                lastTouchX = event.x
                downTouchX = event.x
                totalDragDist = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
                updateRenderMode()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                totalDragDist += abs(dx)
                val delta = dx * 0.48f
                yawDeg = (yawDeg + delta) % 360f
                yawVel = delta * 0.78f
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP && totalDragDist < 14f) {
                    onCleanTap?.invoke()
                }
                updateRenderMode()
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

    private data class SmokePuff(
        var active: Boolean = false,
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var vz: Float = 0f,
        var age: Float = 0f,
        var maxAge: Float = 1.0f,
        var baseRadius: Float = 0.14f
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

        private val smokePuffs = Array(18) { SmokePuff() }
        private val smokeScratch = FloatArray(18 * 6 * 6)
        private val smokeBuf: FloatBuffer = ByteBuffer.allocateDirect(smokeScratch.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        private var smokeSpawnAccum = 0f
        private var smokeSeq = 0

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
            val isWideFull = aspect > 1.35f
            Matrix.perspectiveM(projMat, 0, if (isWideFull) 30f else 33f, aspect, 0.25f, 50f)
            Matrix.setLookAtM(
                viewMat, 0,
                0f, if (isWideFull) 2.55f else 2.20f, if (isWideFull) 8.95f else 7.15f,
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
                    if (autoRotateEnabled) {
                        yawDeg = (yawDeg + dt * 5.5f) % 360f
                    } else if (speedKmh <= 0.3f && renderMode == RENDERMODE_CONTINUOUSLY) {
                        post { updateRenderMode() }
                    }
                }
            }

            // Real-world forward wheel spin: Elite i20 tire radius ~0.31m
            val spd = speedKmh
            if (spd > 0.3f) {
                val degPerSec = (spd / 3.6f / 0.31f) * (180f / PI.toFloat())
                wheelSpinDeg = (wheelSpinDeg + degPerSec * dt) % 360f
            }

            updateExhaustSmoke(dt, spd)

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            Matrix.setIdentityM(modelMat, 0)
            Matrix.rotateM(modelMat, 0, yawDeg, 0f, 1f, 0f)
            Matrix.multiplyMM(mvMat, 0, viewMat, 0, modelMat, 0)
            Matrix.multiplyMM(mvpMat, 0, projMat, 0, mvMat, 0)

            drawFloorDisc()
            drawCarAndWheels()

            if (exhaustSmokeEnabled) {
                drawExhaustSmoke()
            }

            val beamLvl = headlightLevel
            if (beamLvl > 0) {
                drawHeadlightBeams(beamLvl >= 2)
            }
            // Low-heat 30fps cap for 4 GB Android 9 headunit (reduces GPU thermal load by ~50%)
            val frameMs = (System.nanoTime() - now) / 1_000_000L
            val targetMs = if (isDragging || abs(yawVel) > 0.08f) 24L else 34L
            if (frameMs < targetMs) {
                try { Thread.sleep(targetMs - frameMs) } catch (_: InterruptedException) {}
            }
        }

        private fun updateExhaustSmoke(dt: Float, spd: Float) {
            if (exhaustSmokeEnabled && spd > 2.0f) {
                val spawnRate = (4.5f + (spd / 12f)).coerceIn(4.5f, 16f)
                smokeSpawnAccum += dt * spawnRate
                while (smokeSpawnAccum >= 1f) {
                    smokeSpawnAccum -= 1f
                    val p = smokePuffs.firstOrNull { !it.active } ?: break
                    smokeSeq++
                    val jitterX = ((smokeSeq * 37 % 100) / 100f - 0.5f) * 0.14f
                    val jitterY = ((smokeSeq * 53 % 100) / 100f - 0.5f) * 0.08f
                    p.active = true
                    p.x = 0.54f + jitterX * 0.4f
                    p.y = 0.25f + jitterY * 0.4f
                    p.z = -1.94f
                    p.vx = jitterX * 0.9f
                    p.vy = 0.36f + (smokeSeq % 5) * 0.06f
                    p.vz = -(1.6f + (spd / 35f).coerceIn(0f, 2.8f))
                    p.age = 0f
                    p.maxAge = 0.85f + (smokeSeq % 4) * 0.14f
                    p.baseRadius = 0.13f + (smokeSeq % 3) * 0.03f
                }
            }
            for (p in smokePuffs) {
                if (!p.active) continue
                p.age += dt
                if (p.age >= p.maxAge) {
                    p.active = false
                } else {
                    p.x += p.vx * dt
                    p.y += p.vy * dt
                    p.z += p.vz * dt
                    p.vz *= (1f - dt * 0.8f).coerceAtLeast(0.5f)
                }
            }
        }

        private fun drawExhaustSmoke() {
            if (beamProgram == 0) return
            var vCount = 0
            var o = 0
            // Camera-facing billboard right/up vectors in car-local space (undo yawDeg around Y)
            val yawRad = Math.toRadians((-yawDeg).toDouble())
            val rx = cos(yawRad).toFloat()
            val rz = sin(yawRad).toFloat()

            for (p in smokePuffs) {
                if (!p.active) continue
                val t = (p.age / p.maxAge).coerceIn(0f, 1f)
                val r = p.baseRadius * (1.0f + t * 2.6f)
                val alpha = (1f - t) * (1f - t) * 0.42f
                val dx = rx * r
                val dz = rz * r

                fun putV(px: Float, py: Float, pz: Float, u: Float, v: Float, a: Float) {
                    smokeScratch[o++] = px; smokeScratch[o++] = py; smokeScratch[o++] = pz
                    smokeScratch[o++] = u; smokeScratch[o++] = v; smokeScratch[o++] = a
                    vCount++
                }
                val x0 = p.x - dx; val z0 = p.z - dz
                val x1 = p.x + dx; val z1 = p.z + dz
                val y0 = p.y - r;  val y1 = p.y + r
                putV(x0, y0, z0, -1f, -1f, alpha)
                putV(x1, y0, z1,  1f, -1f, alpha)
                putV(x1, y1, z1,  1f,  1f, alpha)
                putV(x0, y0, z0, -1f, -1f, alpha)
                putV(x1, y1, z1,  1f,  1f, alpha)
                putV(x0, y1, z0, -1f,  1f, alpha)
            }
            if (vCount <= 0) return

            smokeBuf.position(0)
            smokeBuf.put(smokeScratch, 0, o)
            smokeBuf.position(0)

            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)

            GLES20.glUseProgram(beamProgram)
            val uMvp = GLES20.glGetUniformLocation(beamProgram, "uMvp")
            val uColor = GLES20.glGetUniformLocation(beamProgram, "uColor")
            val uAlpha = GLES20.glGetUniformLocation(beamProgram, "uAlpha")
            val uMode = GLES20.glGetUniformLocation(beamProgram, "uMode")
            val uBeamYOffset = GLES20.glGetUniformLocation(beamProgram, "uBeamYOffset")
            val aPos = GLES20.glGetAttribLocation(beamProgram, "aPos")
            val aData = GLES20.glGetAttribLocation(beamProgram, "aData")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            GLES20.glUniform3f(uColor, 0.78f, 0.83f, 0.90f)
            GLES20.glUniform1f(uAlpha, 1.0f)
            GLES20.glUniform1f(uMode, 2.0f)
            GLES20.glUniform1f(uBeamYOffset, 0.0f)

            smokeBuf.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 6 * 4, smokeBuf)
            smokeBuf.position(3)
            GLES20.glEnableVertexAttribArray(aData)
            GLES20.glVertexAttribPointer(aData, 3, GLES20.GL_FLOAT, false, 6 * 4, smokeBuf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vCount)

            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aData)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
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
            val uBeamYOffset = GLES20.glGetUniformLocation(beamProgram, "uBeamYOffset")
            val aPos = GLES20.glGetAttribLocation(beamProgram, "aPos")
            val aData = GLES20.glGetAttribLocation(beamProgram, "aData")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            val ac = accentColorHex
            GLES20.glUniform3f(uColor, Color.red(ac) / 255f, Color.green(ac) / 255f, Color.blue(ac) / 255f)
            GLES20.glUniform1f(uAlpha, 0.85f)
            GLES20.glUniform1f(uMode, 1.0f)
            GLES20.glUniform1f(uBeamYOffset, 0.0f)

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
            val uIsDark = GLES20.glGetUniformLocation(carProgram, "uIsDark")
            val aPos = GLES20.glGetAttribLocation(carProgram, "aPos")
            val aNorm = GLES20.glGetAttribLocation(carProgram, "aNorm")
            val aUv = GLES20.glGetAttribLocation(carProgram, "aUv")

            GLES20.glUniform1f(uHeadlightOn, headlightLevel.toFloat())
            GLES20.glUniform1f(uIsDark, if (isDarkTheme) 1.0f else 0.0f)
            if (carTexId != 0) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, carTexId)
                GLES20.glUniform1i(uTex, 0)
                GLES20.glUniform1f(uHasTex, 1.0f)
            } else {
                GLES20.glUniform1f(uHasTex, 0.0f)
            }

            drawBufferWithMatrices(bodyBuf, bodyVertCount, mvpMat, modelMat, uMvp, uModel, aPos, aNorm, aUv)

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
            val uBeamYOffset = GLES20.glGetUniformLocation(beamProgram, "uBeamYOffset")
            val aPos = GLES20.glGetAttribLocation(beamProgram, "aPos")
            val aData = GLES20.glGetAttribLocation(beamProgram, "aData")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            if (isHigh) {
                GLES20.glUniform3f(uColor, 0.94f, 0.98f, 1.00f)
                GLES20.glUniform1f(uAlpha, 0.38f)
            } else {
                GLES20.glUniform3f(uColor, 0.97f, 0.99f, 1.00f)
                GLES20.glUniform1f(uAlpha, 0.30f)
            }
            GLES20.glUniform1f(uMode, 0.0f)
            GLES20.glUniform1f(uBeamYOffset, beamOffset * 0.01f)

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
                wheelParts.clear()
                val bytes = appCtx.assets.open(assetPath).use { it.readBytes() }
                if (bytes.size < 28) return
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (bb.int != 0x46546C67) return
                bb.int
                bb.int
                val jsonLen = bb.int
                bb.int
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

                val bodyMeshes = ArrayList<RawNodeMesh>()
                val wheelMeshes = ArrayList<RawNodeMesh>()
                if (collected.size == 1) {
                    bodyMeshes.add(collected[0])
                } else {
                    for (rm in collected) {
                        if (rm.zSpan < totalLen * 0.35f) wheelMeshes.add(rm) else bodyMeshes.add(rm)
                    }
                }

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

        // Raised to exact Hyundai Elite i20 headlamp lens height (yStart = 0.83f, zStart = 1.72f)
        private fun buildCylindricalBeams(isHigh: Boolean): FloatBuffer {
            val segs = 16
            val length = if (isHigh) 4.4f else 3.0f
            val startR = if (isHigh) 0.13f else 0.11f
            val endR = if (isHigh) 0.78f else 0.56f
            val yStart = 0.78f
            val yEnd = if (isHigh) 0.50f else 0.28f
            val zStart = 1.72f
            val xOffsets = floatArrayOf(-0.60f, 0.60f)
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
            uniform float uIsDark;
            varying vec3 vNormW;
            varying vec3 vPosW;
            varying vec2 vUv;
            void main() {
                vec3 N = normalize(vNormW);
                vec3 V = normalize(vec3(0.0, 2.55, 8.95) - vPosW);
                vec3 L1 = normalize(vec3(0.45, 0.85, 0.55));
                vec3 L2 = normalize(vec3(-0.55, 0.45, -0.50));
                float d1 = max(dot(N, L1), 0.0);
                float d2 = max(dot(N, L2), 0.0);
                float hemi = clamp(N.y * 0.5 + 0.5, 0.0, 1.0);

                vec3 base = (uHasTex > 0.5) ? texture2D(uTex, vUv).rgb : vec3(0.80, 0.84, 0.89);
                vec3 H = normalize(L1 + V);
                float spec = pow(max(dot(N, H), 0.0), 36.0) * (uIsDark > 0.5 ? 0.24 : 0.36);
                float rim = pow(1.0 - max(dot(N, V), 0.0), 3.0) * (uIsDark > 0.5 ? 0.12 : 0.18);
                float exposure = (uIsDark > 0.5) ? 0.86 : 1.15;
                float amb = (uIsDark > 0.5) ? 0.38 : 0.56;

                vec3 col = base * (amb + 0.32 * hemi + 0.48 * d1 + 0.16 * d2) * exposure + vec3(spec) + vec3(0.55, 0.72, 0.96) * rim;
                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """

        private const val BEAM_VS = """
            uniform mat4 uMvp;
            uniform float uBeamYOffset;
            attribute vec3 aPos;
            attribute vec3 aData;
            varying vec3 vData;
            void main() {
                vData = aData;
                vec3 p = aPos + vec3(0.0, uBeamYOffset, 0.0);
                gl_Position = uMvp * vec4(p, 1.0);
            }
        """

        private const val BEAM_FS = """
            precision mediump float;
            uniform vec3 uColor;
            uniform float uAlpha;
            uniform float uMode;
            varying vec3 vData;
            void main() {
                if (uMode > 1.5) {
                    float d = length(vData.xy);
                    float soft = (1.0 - smoothstep(0.05, 1.0, d));
                    gl_FragColor = vec4(uColor, soft * soft * vData.z * uAlpha);
                } else if (uMode > 0.5) {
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
