package com.car.dash

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Vektor v4.5.0 Native OpenGL ES 2.0 Automotive 3D Visualizer for Hyundai Elite i20.
 * - Renders the exact untouched 2,176-triangle GLB geometry with smooth per-vertex normals.
 * - Zero image textures: dedicated procedural PBR-style material shading per surface:
 *   0 = Metallic Clearcoat Body Paint (Sleek Silver / custom paint)
 *   1 = Glossy Tinted Windshield & Windows
 *   2 = Matte Charcoal Rubber Tires
 *   3 = Brushed Metallic Silver Alloy Rims
 *   4 = Satin Black Grille & Lower Trim
 *   5 = Crystal LED Headlights (blazing emissive when ON)
 *   6 = Ruby LED Taillights (glowing red when ON / braking)
 * - True 3D volumetric tapered cylindrical headlight beams rotating with the car.
 * - Direct 1:1 touch swipe 360° rotation with smooth inertia (swipe left -> rotates left, swipe right -> rotates right).
 */
class GlCar3DView(context: Context) : GLSurfaceView(context) {

    @Volatile var headlightLevel: Int = 0
    @Volatile var isBraking: Boolean = false
    @Volatile var paintColorHex: Int = 0xFFC8D3E0.toInt()
    @Volatile var accentColorHex: Int = 0xFF38BDF8.toInt()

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
                // Camera sits at +Z looking toward origin -> +yaw rotates front (+Z) toward +X (right on screen).
                // So +dx (swipe right) -> +yawDeg (car front follows finger right); -dx (swipe left) -> -yawDeg (follows finger left).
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

            loadCarMesh()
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
            // Elevated studio 3/4 camera at +Z looking toward car center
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
                    // Gentle showroom turntable drift
                    yawDeg = (yawDeg + dt * 5.5f) % 360f
                }
            }

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            Matrix.setIdentityM(modelMat, 0)
            Matrix.rotateM(modelMat, 0, yawDeg, 0f, 1f, 0f)
            Matrix.multiplyMM(mvMat, 0, viewMat, 0, modelMat, 0)
            Matrix.multiplyMM(mvpMat, 0, projMat, 0, mvMat, 0)

            // 1. Subtle dark studio contact shadow + glowing turntable rim under tires
            drawFloorDisc()

            // 2. Smooth multi-material Hyundai Elite i20 mesh
            drawCarMesh()

            // 3. True 3D volumetric cylindrical headlight cones when headlights are ON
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
            GLES20.glUniform1f(uMode, 1.0f) // floor mode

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
            val uPaint = GLES20.glGetUniformLocation(carProgram, "uPaintColor")
            val uHeadlightOn = GLES20.glGetUniformLocation(carProgram, "uHeadlightLevel")
            val uBrake = GLES20.glGetUniformLocation(carProgram, "uBraking")
            val aPos = GLES20.glGetAttribLocation(carProgram, "aPos")
            val aNorm = GLES20.glGetAttribLocation(carProgram, "aNorm")
            val aMat = GLES20.glGetAttribLocation(carProgram, "aMatId")

            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMat, 0)
            GLES20.glUniformMatrix4fv(uModel, 1, false, modelMat, 0)
            val pc = paintColorHex
            GLES20.glUniform3f(uPaint, Color.red(pc) / 255f, Color.green(pc) / 255f, Color.blue(pc) / 255f)
            GLES20.glUniform1f(uHeadlightOn, headlightLevel.toFloat())
            GLES20.glUniform1f(uBrake, if (isBraking) 1f else 0f)

            val stride = 7 * 4
            buf.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, stride, buf)
            buf.position(3)
            GLES20.glEnableVertexAttribArray(aNorm)
            GLES20.glVertexAttribPointer(aNorm, 3, GLES20.GL_FLOAT, false, stride, buf)
            buf.position(6)
            GLES20.glEnableVertexAttribArray(aMat)
            GLES20.glVertexAttribPointer(aMat, 1, GLES20.GL_FLOAT, false, stride, buf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, carVertCount)

            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aNorm)
            GLES20.glDisableVertexAttribArray(aMat)
        }

        private fun drawHeadlightBeams(isHigh: Boolean) {
            val buf = if (isHigh) highBeamBuf else lowBeamBuf
            val cnt = if (isHigh) highBeamVertCount else lowBeamVertCount
            if (buf == null || cnt <= 0 || beamProgram == 0) return

            GLES20.glEnable(GLES20.GL_BLEND)
            // Additive volumetric light blending for authentic glowing 3D cylinders!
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
                GLES20.glUniform3f(uColor, 0.86f, 0.95f, 1.00f) // Crisp Xenon Ice-White
                GLES20.glUniform1f(uAlpha, 0.34f)
            } else {
                GLES20.glUniform3f(uColor, 1.00f, 0.94f, 0.74f) // Warm Halogen / LED
                GLES20.glUniform1f(uAlpha, 0.28f)
            }
            GLES20.glUniform1f(uMode, 0.0f) // 3D volumetric beam mode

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

        private fun loadCarMesh() {
            try {
                val bytes = appCtx.assets.open("cars/hyundai_i20_gl.bin").use { it.readBytes() }
                if (bytes.size < 8) return
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (bb.get() != 'V'.code.toByte() || bb.get() != 'K'.code.toByte() ||
                    bb.get() != 'G'.code.toByte() || bb.get() != 'L'.code.toByte()
                ) return
                val triCount = bb.int
                val floatCount = triCount * 3 * 7
                val floats = FloatArray(floatCount)
                for (i in 0 until floatCount) {
                    floats[i] = bb.float
                }
                val fb = ByteBuffer.allocateDirect(floatCount * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                fb.put(floats)
                fb.position(0)
                carVertBuf = fb
                carVertCount = triCount * 3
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
                // Center
                data[idx++] = 0f; data[idx++] = y; data[idx++] = 0f
                data[idx++] = 0f; data[idx++] = 0f; data[idx++] = 0f
                // Edge 0
                val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat()
                data[idx++] = c0 * rad; data[idx++] = y; data[idx++] = s0 * rad
                data[idx++] = c0; data[idx++] = s0; data[idx++] = 1f
                // Edge 1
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
            // 2 headlights x 3 concentric 3D tapered cylindrical shells x 16 segments x 5 rings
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
            attribute float aMatId;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            varying vec3 vWorldPos;
            varying vec3 vWorldNorm;
            varying float vMatId;
            void main() {
                vec4 wp = uModel * vec4(aPos, 1.0);
                vWorldPos = wp.xyz;
                vWorldNorm = normalize((uModel * vec4(aNorm, 0.0)).xyz);
                vMatId = aMatId;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val CAR_FS = """
            precision highp float;
            uniform vec3 uPaintColor;
            uniform float uHeadlightLevel;
            uniform float uBraking;
            varying vec3 vWorldPos;
            varying vec3 vWorldNorm;
            varying float vMatId;

            void main() {
                vec3 N = normalize(vWorldNorm);
                if (!gl_FrontFacing) N = -N;
                vec3 V = normalize(vec3(0.0, 2.05, 6.45) - vWorldPos);

                // Studio 3-point automotive lighting rig
                vec3 Lkey  = normalize(vec3(0.45, 0.85, 0.55));
                vec3 Lfill = normalize(vec3(-0.65, 0.50, 0.35));
                vec3 Lrim  = normalize(vec3(0.0, 0.45, -0.85));

                float diffKey  = max(dot(N, Lkey), 0.0);
                float diffFill = max(dot(N, Lfill), 0.0);
                float diffRim  = max(dot(N, Lrim), 0.0);
                float hemi     = N.y * 0.5 + 0.5;
                float fresnel  = pow(1.0 - max(dot(N, V), 0.0), 3.2);

                vec3 Hkey  = normalize(Lkey + V);
                vec3 Hfill = normalize(Lfill + V);

                int mid = int(vMatId + 0.5);
                vec3 col;

                if (mid == 0) {
                    // BODY PAINT: Metallic Sleek Silver with dual-lobe automotive clearcoat
                    vec3 base = uPaintColor;
                    float specBroad = pow(max(dot(N, Hkey), 0.0), 18.0) * 0.30;
                    float specClear = pow(max(dot(N, Hkey), 0.0), 96.0) * 0.65;
                    float specFill  = pow(max(dot(N, Hfill), 0.0), 28.0) * 0.16;
                    vec3 envSky = mix(vec3(0.08, 0.10, 0.14), vec3(0.75, 0.84, 0.96), smoothstep(-0.2, 0.9, N.y));
                    col = base * (0.28 + 0.52 * diffKey + 0.22 * diffFill + 0.12 * hemi)
                        + vec3(specBroad + specClear + specFill)
                        + envSky * fresnel * 0.42
                        + vec3(0.35, 0.65, 1.0) * diffRim * fresnel * 0.18;
                } else if (mid == 1) {
                    // GLASS: Deep glossy tinted windshield & side windows with crisp sky reflection
                    vec3 base = vec3(0.03, 0.05, 0.09);
                    float specGlass = pow(max(dot(N, Hkey), 0.0), 120.0) * 0.95;
                    float specSky   = pow(max(dot(N, Hfill), 0.0), 42.0) * 0.28;
                    vec3 skyRefl = mix(vec3(0.04, 0.08, 0.15), vec3(0.45, 0.68, 0.95), smoothstep(0.0, 0.85, N.y));
                    col = base * (0.55 + 0.35 * hemi) + skyRefl * (0.18 + 0.68 * fresnel) + vec3(specGlass + specSky);
                } else if (mid == 2) {
                    // TIRES: Pure matte charcoal rubber (zero harsh gloss)
                    vec3 base = vec3(0.075, 0.082, 0.098);
                    float softSheen = pow(max(dot(N, Hkey), 0.0), 6.0) * 0.05;
                    col = base * (0.34 + 0.56 * diffKey + 0.24 * diffFill + 0.12 * hemi) + vec3(softSheen);
                } else if (mid == 3) {
                    // ALLOY RIMS: Brushed machined metallic silver-chrome
                    vec3 base = vec3(0.70, 0.75, 0.82);
                    float specAlloy = pow(max(dot(N, Hkey), 0.0), 54.0) * 0.82;
                    float specRim2  = pow(max(dot(N, Hfill), 0.0), 26.0) * 0.28;
                    col = base * (0.28 + 0.58 * diffKey + 0.24 * diffFill) + vec3(specAlloy + specRim2) + vec3(0.25) * fresnel;
                } else if (mid == 4) {
                    // GRILLE & TRIM: Satin dark obsidian plastic
                    vec3 base = vec3(0.06, 0.07, 0.09);
                    float specTrim = pow(max(dot(N, Hkey), 0.0), 16.0) * 0.12;
                    col = base * (0.38 + 0.52 * diffKey + 0.20 * diffFill) + vec3(specTrim);
                } else if (mid == 5) {
                    // HEADLIGHTS: Crystal lens when OFF, blazing LED emissive when ON
                    if (uHeadlightLevel > 0.5) {
                        vec3 ledCol = (uHeadlightLevel > 1.5) ? vec3(0.88, 0.97, 1.0) : vec3(1.0, 0.96, 0.82);
                        col = ledCol * 1.15;
                    } else {
                        vec3 base = vec3(0.74, 0.80, 0.88);
                        float specL = pow(max(dot(N, Hkey), 0.0), 72.0) * 0.75;
                        col = base * (0.45 + 0.45 * diffKey) + vec3(specL);
                    }
                } else {
                    // TAILLIGHTS: Deep ruby red, blazing LED red when headlights ON or braking
                    if (uBraking > 0.5) {
                        col = vec3(1.0, 0.12, 0.12);
                    } else if (uHeadlightLevel > 0.5) {
                        col = vec3(0.95, 0.14, 0.16);
                    } else {
                        vec3 base = vec3(0.45, 0.06, 0.08);
                        float specT = pow(max(dot(N, Hkey), 0.0), 48.0) * 0.45;
                        col = base * (0.45 + 0.45 * diffKey) + vec3(specT);
                    }
                }

                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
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
                    // Studio floor contact shadow + subtle luminous turntable ring
                    float r = length(vData.xy);
                    if (r > 1.0) discard;
                    float shadow = smoothstep(0.86, 0.18, r) * 0.58;
                    float ring = smoothstep(0.92, 0.88, r) * smoothstep(0.82, 0.86, r) * 0.45;
                    vec3 col = mix(vec3(0.01, 0.02, 0.04), uColor, ring / max(shadow + ring, 0.001));
                    float a = clamp((shadow + ring) * uAlpha, 0.0, 0.88);
                    gl_FragColor = vec4(col, a);
                    return;
                }
                // Volumetric 3D cylindrical headlight beam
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
