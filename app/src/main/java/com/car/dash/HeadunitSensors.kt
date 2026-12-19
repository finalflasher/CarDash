package com.car.dash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Vektor v4.0.0 No-OBD Headunit Hardware & Vehicle Sensor Bridge (Topway TS9 / Android 9+).
 *
 * Reads live vehicle signals available natively on aftermarket Android car headunits without OBD:
 * 1. 12V Car Battery Voltage & Alternator health (Topway MCU props, sysfs, broadcasts, BatteryManager)
 * 2. Headlight / Illumination (ILL wire) via MCU broadcasts + automatic brightness-drop observer
 * 3. Ignition (ACC) auto-pause & auto-resume
 * 4. Reverse gear audio ducking
 * 5. Headunit CPU thermal monitoring
 * 6. Accelerometer G-Force & hard-braking detection
 */
class HeadunitSensors(
    private val context: Context,
    private val onVoltageChanged: (volts: Float?, label: String) -> Unit,
    private val onHeadlightChanged: (headlightsOn: Boolean) -> Unit,
    private val onReverseChanged: (inReverse: Boolean) -> Unit,
    private val onAccPowerChanged: (accOn: Boolean) -> Unit,
    private val onThermalChanged: (tempC: Int, hotWarning: Boolean) -> Unit,
    private val onGForceChanged: (gForce: Float, hardBraking: Boolean) -> Unit
) : SensorEventListener {

    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var receiverRegistered = false
    private var brightnessObserverRegistered = false

    @Volatile var currentVoltage: Float? = null
        private set
    @Volatile var headlightsOn: Boolean = false
        private set
    @Volatile var inReverse: Boolean = false
        private set
    @Volatile var cpuTempC: Int = 0
        private set
    @Volatile var currentGForce: Float = 0f
        private set
    @Volatile var isHardBraking: Boolean = false
        private set

    private var dayBrightnessBaseline: Int = -1
    private var lastBrightnessValue: Int = -1
    private var illExplicitFromBroadcast: Boolean = false
    private var lastGNotifyMs: Long = 0L
    private var lastEmittedG: Float = -1f
    private var lastEmittedHardBrake: Boolean = false
    private var lastEmittedVoltage: Float? = null
    private var lastEmittedTempC: Int = -1
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 9.81f
    private var sensorManager: SensorManager? = null

    private val pollExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "VektorSensors").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val deniedSysPaths = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    @Volatile private var workingVoltagePath: String? = null
    @Volatile private var workingThermalPath: String? = null
    @Volatile private var sysPropsUnavailable: Boolean = false
    private val sysPropGetMethod: java.lang.reflect.Method? by lazy {
        try {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
        } catch (_: Exception) {
            sysPropsUnavailable = true
            null
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            pollExecutor.execute {
                if (!started) return@execute
                val hasActiveSource = pollVoltageAndThermal()
                val nextDelay = if (hasActiveSource) 10_000L else 30_000L
                if (started) handler.postDelayed(this, nextDelay)
            }
        }
    }

    private val brightnessObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            checkBrightnessForHeadlights()
        }
    }

    private val mcuReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val lower = action.lowercase()

            // 1. Battery / Voltage updates
            if (action == Intent.ACTION_BATTERY_CHANGED) {
                val mv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                if (mv in 8000..18000) {
                    emitVoltage(mv / 1000f)
                }
            } else if (lower.contains("voltage") || lower.contains("batt")) {
                val vf = extractFloatExtra(intent, listOf("voltage", "volt", "val", "value", "batt"))
                if (vf != null) {
                    val normalized = when {
                        vf in 8.0f..18.0f -> vf
                        vf in 80f..180f -> vf / 10f
                        vf in 8000f..18000f -> vf / 1000f
                        else -> null
                    }
                    if (normalized != null) emitVoltage(normalized)
                }
            }

            // 2. Headlight / ILL wire broadcasts (Topway / FYT / TS9)
            if (lower.contains(".ill") || lower.contains("headlight") || lower.contains("backlight_ill")) {
                val on = extractBoolExtra(intent, listOf("ill", "state", "status", "on", "value", "val"))
                if (on != null) {
                    illExplicitFromBroadcast = true
                    headlightsOn = on
                    onHeadlightChanged(on)
                }
            }

            // 3. Reverse gear broadcasts
            if (lower.contains("reverse") || lower.contains("backcar") || lower.contains("ccd")) {
                val rev = extractBoolExtra(intent, listOf("reverse", "backcar", "state", "status", "on", "value", "val"))
                if (rev != null && inReverse != rev) {
                    inReverse = rev
                    onReverseChanged(rev)
                }
            }

            // 4. ACC / Ignition broadcasts
            when (action) {
                Intent.ACTION_SCREEN_OFF -> onAccPowerChanged(false)
                Intent.ACTION_SCREEN_ON -> onAccPowerChanged(true)
                else -> if (lower.contains(".acc") || lower.contains("ignition")) {
                    val acc = extractBoolExtra(intent, listOf("acc", "state", "status", "on", "value", "val"))
                    if (acc != null) onAccPowerChanged(acc)
                }
            }
        }
    }

    fun start() {
        if (started) return
        started = true

        // Register MCU & Android system broadcasts
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            // Topway / TS9 / FYT / Allwinner common MCU broadcasts
            addAction("com.tw.car.voltage")
            addAction("com.ts.MainUI.voltage")
            addAction("com.syu.ms.voltage")
            addAction("com.tw.car.ill")
            addAction("com.ts.MainUI.ill")
            addAction("com.syu.ms.ill")
            addAction("android.intent.action.CAR_ILL")
            addAction("com.tw.car.reverse")
            addAction("com.ts.MainUI.reverse")
            addAction("com.syu.ms.reverse")
            addAction("com.tw.car.backcar")
            addAction("android.intent.action.CAR_REVERSE")
            addAction("com.tw.car.acc")
            addAction("com.ts.MainUI.acc")
            addAction("com.syu.ms.acc")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(mcuReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(mcuReceiver, filter)
            }
            receiverRegistered = true
        } catch (_: Exception) {
        }

        // Observe screen brightness drops (Topway dims screen immediately when headlight ILL wire is ON)
        try {
            lastBrightnessValue = readSystemBrightness()
            if (lastBrightnessValue > 100) dayBrightnessBaseline = lastBrightnessValue
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false,
                brightnessObserver
            )
            brightnessObserverRegistered = true
        } catch (_: Exception) {
        }

        // Lightweight Accelerometer for G-Force & Hard Braking
        try {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            sensorManager = sm
            val accel = sm?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
                ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (accel != null) {
                sm?.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL)
            }
        } catch (_: Exception) {
        }

        handler.postDelayed(pollRunnable, 1_500L)
    }

    fun stop() {
        started = false
        handler.removeCallbacks(pollRunnable)
        if (receiverRegistered) {
            try { context.unregisterReceiver(mcuReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        if (brightnessObserverRegistered) {
            try { context.contentResolver.unregisterContentObserver(brightnessObserver) } catch (_: Exception) {}
            brightnessObserverRegistered = false
        }
        try { sensorManager?.unregisterListener(this) } catch (_: Exception) {}
    }

    private fun readSystemBrightness(): Int {
        return try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        } catch (_: Exception) {
            -1
        }
    }

    private fun checkBrightnessForHeadlights() {
        if (illExplicitFromBroadcast) return
        val cur = readSystemBrightness()
        if (cur < 0) return
        val prev = lastBrightnessValue
        lastBrightnessValue = cur

        if (prev > 0) {
            val delta = cur - prev
            // Sudden drop >= 28 steps (or below 45% of day baseline) = Headlight ILL dim triggered
            if (delta <= -28 && cur <= 140) {
                if (dayBrightnessBaseline < prev) dayBrightnessBaseline = prev
                if (!headlightsOn) {
                    headlightsOn = true
                    onHeadlightChanged(true)
                }
            } else if (delta >= 28 && cur >= 110) {
                if (headlightsOn) {
                    headlightsOn = false
                    onHeadlightChanged(false)
                }
            }
        }
    }

    private fun pollVoltageAndThermal(): Boolean {
        var anySource = false
        // 1. Poll 12V Voltage from Topway system properties or readable sysfs (zero SELinux spam)
        val v = readSystemVoltage()
        if (v != null) {
            anySource = true
            val prev = lastEmittedVoltage
            if (prev == null || abs(v - prev) >= 0.05f) {
                lastEmittedVoltage = v
                handler.post { if (started) emitVoltage(v) }
            }
        }

        // 2. Poll CPU / Headunit Thermal
        val temp = readCpuTempC()
        if (temp in 15..125) {
            anySource = true
            cpuTempC = temp
            if (temp != lastEmittedTempC) {
                lastEmittedTempC = temp
                handler.post { if (started) onThermalChanged(temp, temp >= 78) }
            }
        }
        return anySource
    }

    private fun emitVoltage(v: Float) {
        currentVoltage = v
        val tag = when {
            v < 11.8f -> String.format(java.util.Locale.US, "%.1fV LOW", v)
            v >= 13.1f -> String.format(java.util.Locale.US, "%.1fV ALT", v)
            else -> String.format(java.util.Locale.US, "%.1fV", v)
        }
        onVoltageChanged(v, tag)
    }

    private fun parseVoltageVal(raw: Float): Float? = when {
        raw in 8.0f..18.0f -> raw
        raw in 80f..180f -> raw / 10f
        raw in 8000f..18000f -> raw / 1000f
        raw in 8_000_000f..18_000_000f -> raw / 1_000_000f
        else -> null
    }

    private fun readSystemVoltage(): Float? {
        // Check Topway / Android car system properties via cached reflection
        if (!sysPropsUnavailable) {
            val getMethod = sysPropGetMethod
            if (getMethod != null) {
                val propKeys = arrayOf(
                    "persist.sys.voltage",
                    "sys.car.voltage",
                    "persist.tw.voltage",
                    "persist.ts.voltage",
                    "ro.car.voltage",
                    "sys.mcu.voltage"
                )
                try {
                    for (key in propKeys) {
                        val raw = (getMethod.invoke(null, key, "") as? String)?.trim().orEmpty()
                        val parsed = raw.replace("V", "", ignoreCase = true).trim().toFloatOrNull()
                        if (parsed != null) {
                            parseVoltageVal(parsed)?.let { return it }
                        }
                    }
                } catch (_: Exception) {
                    sysPropsUnavailable = true
                }
            }
        }

        // Fast path if we already found a readable sysfs node
        workingVoltagePath?.let { path ->
            try {
                val raw = File(path).readText().trim().toFloatOrNull()
                if (raw != null) parseVoltageVal(raw)?.let { return it }
            } catch (_: Exception) {
                deniedSysPaths.add(path)
                workingVoltagePath = null
            }
            return currentVoltage
        }

        // Probe sysfs paths ONCE; permanently blacklist missing/SELinux-denied paths
        val sysPaths = arrayOf(
            "/sys/class/power_supply/battery/voltage_now",
            "/sys/class/power_supply/car_battery/voltage_now",
            "/sys/class/power_supply/ac/voltage_now",
            "/sys/devices/platform/mcu/voltage"
        )
        for (path in sysPaths) {
            if (deniedSysPaths.contains(path)) continue
            try {
                val f = File(path)
                if (!f.exists() || !f.canRead()) {
                    deniedSysPaths.add(path)
                    continue
                }
                val raw = f.readText().trim().toFloatOrNull()
                if (raw != null) {
                    parseVoltageVal(raw)?.let {
                        workingVoltagePath = path
                        return it
                    }
                }
            } catch (_: Exception) {
                deniedSysPaths.add(path)
            }
        }
        return currentVoltage
    }

    private fun readCpuTempC(): Int {
        workingThermalPath?.let { path ->
            try {
                val raw = File(path).readText().trim().toIntOrNull()
                if (raw != null) return if (raw > 1000) raw / 1000 else raw
            } catch (_: Exception) {
                deniedSysPaths.add(path)
                workingThermalPath = null
            }
            return 0
        }

        val paths = arrayOf(
            "/sys/class/thermal/thermal_zone0/temp",
            "/sys/class/thermal/thermal_zone1/temp",
            "/sys/devices/virtual/thermal/thermal_zone0/temp"
        )
        for (p in paths) {
            if (deniedSysPaths.contains(p)) continue
            try {
                val f = File(p)
                if (!f.exists() || !f.canRead()) {
                    deniedSysPaths.add(p)
                    continue
                }
                val raw = f.readText().trim().toIntOrNull()
                if (raw != null) {
                    workingThermalPath = p
                    return if (raw > 1000) raw / 1000 else raw
                }
            } catch (_: Exception) {
                deniedSysPaths.add(p)
            }
        }
        return 0
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val ax: Float
        val ay: Float
        val az: Float
        if (event.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
            ax = event.values[0]; ay = event.values[1]; az = event.values[2]
        } else {
            val alpha = 0.82f
            gravityX = alpha * gravityX + (1f - alpha) * event.values[0]
            gravityY = alpha * gravityY + (1f - alpha) * event.values[1]
            gravityZ = alpha * gravityZ + (1f - alpha) * event.values[2]
            ax = event.values[0] - gravityX
            ay = event.values[1] - gravityY
            az = event.values[2] - gravityZ
        }
        val g = sqrt(ax * ax + ay * ay + az * az) / 9.81f
        val hardBrake = (abs(az) / 9.81f > 0.52f || abs(ay) / 9.81f > 0.55f) && g > 0.55f
        currentGForce = g
        isHardBraking = hardBrake

        val now = System.currentTimeMillis()
        val changedSignificantly = (hardBrake != lastEmittedHardBrake) || abs(g - lastEmittedG) >= 0.06f
        if (hardBrake || (changedSignificantly && now - lastGNotifyMs >= 500L)) {
            lastGNotifyMs = now
            lastEmittedG = g
            lastEmittedHardBrake = hardBrake
            onGForceChanged(g, hardBrake)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun extractFloatExtra(intent: Intent, keys: List<String>): Float? {
        val extras = intent.extras ?: return null
        for (k in keys) {
            if (!extras.containsKey(k)) continue
            val v = extras.get(k)
            when (v) {
                is Float -> return v
                is Double -> return v.toFloat()
                is Int -> return v.toFloat()
                is String -> v.replace("V", "", ignoreCase = true).trim().toFloatOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun extractBoolExtra(intent: Intent, keys: List<String>): Boolean? {
        val extras = intent.extras ?: return null
        for (k in keys) {
            if (!extras.containsKey(k)) continue
            val v = extras.get(k)
            when (v) {
                is Boolean -> return v
                is Int -> return v != 0
                is String -> return v == "1" || v.equals("true", ignoreCase = true) || v.equals("on", ignoreCase = true)
            }
        }
        return null
    }
}
