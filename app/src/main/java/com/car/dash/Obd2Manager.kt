package com.car.dash

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID

data class ObdLiveData(
    val connected: Boolean = false,
    val status: String = "Disconnected",
    val deviceName: String = "",
    val coolantTempC: Int? = null,
    val batteryVolts: Float? = null,
    val rpm: Int? = null,
    val throttlePct: Int? = null,
    val engineLoadPct: Int? = null,
    val lastUpdateMs: Long = 0L
)

data class ObdDtc(
    val code: String,
    val description: String
)

data class ObdPairedDevice(
    val name: String,
    val address: String,
    val likelyObd: Boolean
)

/**
 * Pure Android Bluetooth Classic (SPP) ELM327 OBD-II Engine Telemetry & DTC Scanner.
 * Works with standard ELM327 v1.5 / v2.1 / V-Link / Konnwei adapters on Android 9+ headunits.
 */
object Obd2Manager {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    @Volatile private var connectionGen = 0
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private val ioLock = Any()

    @Volatile
    var latest: ObdLiveData = ObdLiveData()
        private set

    @Volatile
    private var onUpdateListener: ((ObdLiveData) -> Unit)? = null

    private val COMMON_DTCS: Map<String, String> = mapOf(
        "P0101" to "Mass Air Flow (MAF) Sensor Range/Performance",
        "P0105" to "Manifold Absolute Pressure (MAP) Circuit",
        "P0106" to "MAP / Barometric Pressure Range/Performance",
        "P0107" to "MAP Sensor Circuit Low Input",
        "P0108" to "MAP Sensor Circuit High Input",
        "P0113" to "Intake Air Temp (IAT) Sensor High Input",
        "P0115" to "Engine Coolant Temp Circuit Malfunction",
        "P0117" to "Engine Coolant Temp Sensor Low Input",
        "P0118" to "Engine Coolant Temp Sensor High Input",
        "P0121" to "Throttle Position Sensor (TPS) Range/Performance",
        "P0122" to "Throttle Position Sensor Low Input",
        "P0128" to "Coolant Thermostat Below Regulating Temp",
        "P0130" to "O2 Sensor Circuit (Bank 1 Sensor 1)",
        "P0131" to "O2 Sensor Low Voltage (Bank 1 Sensor 1)",
        "P0132" to "O2 Sensor High Voltage (Bank 1 Sensor 1)",
        "P0133" to "O2 Sensor Slow Response (Bank 1 Sensor 1)",
        "P0134" to "O2 Sensor No Activity (Bank 1 Sensor 1)",
        "P0135" to "O2 Sensor Heater Circuit (Bank 1 Sensor 1)",
        "P0136" to "O2 Sensor Circuit (Bank 1 Sensor 2)",
        "P0141" to "O2 Sensor Heater Circuit (Bank 1 Sensor 2)",
        "P0171" to "System Too Lean (Bank 1 — check CNG/vacuum leak)",
        "P0172" to "System Too Rich (Bank 1 — check CNG tuning/O2)",
        "P0201" to "Injector Circuit Open — Cylinder 1",
        "P0202" to "Injector Circuit Open — Cylinder 2",
        "P0203" to "Injector Circuit Open — Cylinder 3",
        "P0204" to "Injector Circuit Open — Cylinder 4",
        "P0300" to "Random / Multiple Cylinder Misfire Detected",
        "P0301" to "Cylinder 1 Misfire (check spark plug / coil)",
        "P0302" to "Cylinder 2 Misfire (check spark plug / coil)",
        "P0303" to "Cylinder 3 Misfire (check spark plug / coil)",
        "P0304" to "Cylinder 4 Misfire (check spark plug / coil)",
        "P0325" to "Knock Sensor 1 Circuit Malfunction",
        "P0335" to "Crankshaft Position Sensor A Circuit",
        "P0340" to "Camshaft Position Sensor A Circuit",
        "P0420" to "Catalyst System Efficiency Below Threshold",
        "P0441" to "EVAP Emission Control Incorrect Purge Flow",
        "P0442" to "EVAP System Small Leak Detected",
        "P0455" to "EVAP System Large Leak Detected",
        "P0500" to "Vehicle Speed Sensor (VSS) Malfunction",
        "P0505" to "Idle Air Control System Malfunction",
        "P0506" to "Idle Control System RPM Lower Than Expected",
        "P0507" to "Idle Control System RPM Higher Than Expected",
        "P0562" to "System Voltage Low (check battery / alternator)",
        "P0563" to "System Voltage High (check alternator regulator)",
        "P0606" to "ECM / PCM Processor Fault",
        "U0100" to "Lost Communication With ECM / PCM"
    )

    fun setListener(listener: ((ObdLiveData) -> Unit)?) {
        onUpdateListener = listener
    }

    fun hasBluetoothPermission(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun getBluetoothAdapter(ctx: Context): BluetoothAdapter? {
        return try {
            val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    fun getPairedDevices(ctx: Context): List<ObdPairedDevice> {
        if (!hasBluetoothPermission(ctx)) return emptyList()
        val adapter = getBluetoothAdapter(ctx) ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val bonded: Set<BluetoothDevice> = try {
            adapter.bondedDevices ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
        return bonded.map { dev ->
            val nm = try { dev.name.orEmpty() } catch (_: Exception) { "" }.ifBlank { dev.address }
            val upper = nm.uppercase(Locale.US)
            val likely = upper.contains("OBD") || upper.contains("ELM") || upper.contains("V-LINK") ||
                upper.contains("VLINK") || upper.contains("VGATE") || upper.contains("KONNWEI") ||
                upper.contains("CARISTA") || upper.contains("SCAN") || upper.contains("CHX")
            ObdPairedDevice(nm, dev.address, likely)
        }.sortedWith(compareByDescending<ObdPairedDevice> { it.likelyObd }.thenBy { it.name.lowercase(Locale.US) })
    }

    private fun emit(data: ObdLiveData) {
        latest = data
        onUpdateListener?.invoke(data)
    }

    @SuppressLint("MissingPermission")
    fun startIfEnabled(ctx: Context) {
        val appCtx = ctx.applicationContext
        if (!AppConfig.isObdEnabled(appCtx)) {
            stop()
            return
        }
        val mac = AppConfig.getObdDeviceAddress(appCtx).trim()
        val name = AppConfig.getObdDeviceName(appCtx).ifBlank { mac }
        if (mac.isBlank()) {
            emit(ObdLiveData(connected = false, status = "No OBD-II device selected"))
            return
        }
        if (!hasBluetoothPermission(appCtx)) {
            emit(ObdLiveData(connected = false, status = "Bluetooth permission required", deviceName = name))
            return
        }
        if (pollJob?.isActive == true && latest.connected && latest.deviceName == name) return

        val gen = ++connectionGen
        pollJob?.cancel()
        closeSocketQuietly()
        pollJob = scope.launch {
            var retryDelayMs = 4_000L
            while (isActive && AppConfig.isObdEnabled(appCtx)) {
                val adapter = getBluetoothAdapter(appCtx)
                if (adapter == null || !adapter.isEnabled) {
                    emit(ObdLiveData(connected = false, status = "Bluetooth is OFF", deviceName = name))
                    delay(8_000L)
                    continue
                }
                try {
                    emit(ObdLiveData(connected = false, status = "Connecting to $name...", deviceName = name))
                    val dev = adapter.getRemoteDevice(mac)
                    val sock = try {
                        dev.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                    } catch (_: Exception) {
                        dev.createRfcommSocketToServiceRecord(SPP_UUID)
                    }
                    try { adapter.cancelDiscovery() } catch (_: Exception) {}
                    sock.connect()
                    if (gen != connectionGen || !isActive) {
                        try { sock.close() } catch (_: Exception) {}
                        return@launch
                    }
                    synchronized(ioLock) {
                        socket = sock
                        input = sock.inputStream
                        output = sock.outputStream
                    }

                    // Initialize ELM327 cleanly (works on v1.5, v2.1 & Hyundai ISO 15765-4 CAN)
                    sendRawCommand("ATZ", timeoutMs = 2400L)
                    delay(250L)
                    sendRawCommand("ATE0", timeoutMs = 900L)
                    sendRawCommand("ATL0", timeoutMs = 900L)
                    sendRawCommand("ATS0", timeoutMs = 900L)
                    sendRawCommand("ATH0", timeoutMs = 900L)
                    sendRawCommand("ATSP0", timeoutMs = 1500L)

                    retryDelayMs = 4_000L
                    emit(ObdLiveData(connected = true, status = "Connected", deviceName = name, lastUpdateMs = System.currentTimeMillis()))

                    var tick = 0
                    var lastTemp: Int? = null
                    var lastVolts: Float? = null
                    var lastRpm: Int? = null
                    var lastThrottle: Int? = null
                    var lastLoad: Int? = null

                    while (isActive && AppConfig.isObdEnabled(appCtx) && socket?.isConnected == true) {
                        // Poll RPM every tick (~1.1s)
                        val rpmRaw = sendRawCommand("010C", timeoutMs = 1100L)
                        parseRpm(rpmRaw)?.let { lastRpm = it }

                        // Poll Coolant Temp & Battery Voltage every 2nd tick (~2.2s)
                        if (tick % 2 == 0) {
                            val tempRaw = sendRawCommand("0105", timeoutMs = 1100L)
                            parseCoolantTemp(tempRaw)?.let { lastTemp = it }

                            val voltRaw = sendRawCommand("ATRV", timeoutMs = 900L)
                            parseVoltage(voltRaw)?.let { lastVolts = it }
                        }

                        // Poll Throttle & Load every 3rd tick (~3.3s)
                        if (tick % 3 == 0) {
                            val thrRaw = sendRawCommand("0111", timeoutMs = 1000L)
                            parsePercentPid(thrRaw, "4111")?.let { lastThrottle = it }

                            val loadRaw = sendRawCommand("0104", timeoutMs = 1000L)
                            parsePercentPid(loadRaw, "4104")?.let { lastLoad = it }
                        }

                        emit(
                            ObdLiveData(
                                connected = true,
                                status = "Connected",
                                deviceName = name,
                                coolantTempC = lastTemp,
                                batteryVolts = lastVolts,
                                rpm = lastRpm,
                                throttlePct = lastThrottle,
                                engineLoadPct = lastLoad,
                                lastUpdateMs = System.currentTimeMillis()
                            )
                        )
                        tick++
                        delay(900L)
                    }
                } catch (e: Exception) {
                    if (gen != connectionGen) return@launch
                    closeSocketQuietly()
                    val reason = e.message?.take(42)?.ifBlank { "Adapter unreachable" } ?: "Adapter unreachable"
                    emit(ObdLiveData(connected = false, status = "Reconnecting ($reason)", deviceName = name))
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(20_000L)
                }
            }
            if (gen == connectionGen) {
                closeSocketQuietly()
                emit(ObdLiveData(connected = false, status = "Disconnected", deviceName = name))
            }
        }
    }

    fun stop() {
        connectionGen++
        pollJob?.cancel()
        pollJob = null
        closeSocketQuietly()
        emit(ObdLiveData(connected = false, status = "Disconnected"))
    }

    private fun closeSocketQuietly() {
        synchronized(ioLock) {
            try { input?.close() } catch (_: Exception) {}
            try { output?.close() } catch (_: Exception) {}
            try { socket?.close() } catch (_: Exception) {}
            input = null
            output = null
            socket = null
        }
    }

    private fun sendRawCommand(cmd: String, timeoutMs: Long = 1400L): String {
        synchronized(ioLock) {
            val out = output ?: throw IllegalStateException("OBD socket closed")
            val inp = input ?: throw IllegalStateException("OBD input closed")
            // Drain any stale bytes
            while (inp.available() > 0) {
                inp.read()
            }
            out.write("$cmd\r".toByteArray(Charsets.US_ASCII))
            out.flush()

            val sb = StringBuilder(64)
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(128)
            while (System.currentTimeMillis() < deadline) {
                if (inp.available() > 0) {
                    val n = inp.read(buf)
                    if (n > 0) {
                        val chunk = String(buf, 0, n, Charsets.US_ASCII)
                        sb.append(chunk)
                        if (chunk.contains('>')) break
                    }
                } else {
                    Thread.sleep(25L)
                }
            }
            return sb.toString()
        }
    }

    suspend fun readDtcCodes(): Result<List<ObdDtc>> = withContext(Dispatchers.IO) {
        if (!latest.connected) {
            return@withContext Result.failure(IllegalStateException("OBD-II adapter not connected"))
        }
        try {
            val raw = sendRawCommand("03", timeoutMs = 2600L)
            Result.success(parseDtcs(raw))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun clearDtcCodes(): Result<Boolean> = withContext(Dispatchers.IO) {
        if (!latest.connected) {
            return@withContext Result.failure(IllegalStateException("OBD-II adapter not connected"))
        }
        try {
            val raw = sendRawCommand("04", timeoutMs = 2600L)
            val ok = raw.contains("44") || raw.contains("OK", ignoreCase = true)
            Result.success(ok)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==================== ELM327 HEX PARSERS ====================

    private fun cleanHex(raw: String): String =
        raw.uppercase(Locale.US)
            .replace("SEARCHING...", "")
            .replace("NO DATA", "")
            .replace(Regex("[^0-9A-F]"), "")

    private fun parseCoolantTemp(raw: String): Int? {
        val hex = cleanHex(raw)
        val idx = hex.indexOf("4105")
        if (idx < 0 || idx + 6 > hex.length) return null
        val a = hex.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
        val c = a - 40
        return if (c in -40..160) c else null
    }

    private fun parseRpm(raw: String): Int? {
        val hex = cleanHex(raw)
        val idx = hex.indexOf("410C")
        if (idx < 0 || idx + 8 > hex.length) return null
        val a = hex.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
        val b = hex.substring(idx + 6, idx + 8).toIntOrNull(16) ?: return null
        val rpm = ((a * 256) + b) / 4
        return if (rpm in 0..10000) rpm else null
    }

    private fun parsePercentPid(raw: String, prefix: String): Int? {
        val hex = cleanHex(raw)
        val idx = hex.indexOf(prefix)
        if (idx < 0 || idx + prefix.length + 2 > hex.length) return null
        val a = hex.substring(idx + prefix.length, idx + prefix.length + 2).toIntOrNull(16) ?: return null
        return ((a * 100) / 255).coerceIn(0, 100)
    }

    private fun parseVoltage(raw: String): Float? {
        val m = Regex("(\\d{1,2}\\.\\d{1,2})").find(raw) ?: return null
        val v = m.groupValues[1].toFloatOrNull() ?: return null
        return if (v in 6.0f..20.0f) v else null
    }

    private fun parseDtcs(raw: String): List<ObdDtc> {
        if (raw.contains("NO DATA", ignoreCase = true)) return emptyList()
        val hex = cleanHex(raw)
        val idx = hex.indexOf("43")
        if (idx < 0) return emptyList()
        val payload = hex.substring(idx + 2)
        // CAN responses often have 1 byte DTC count after 43 if length is odd pairs; decode every 4 hex chars
        val startOffset = if (payload.length >= 6 && payload.length % 4 == 2) 2 else 0
        val out = LinkedHashSet<String>()
        var i = startOffset
        while (i + 4 <= payload.length) {
            val chunk = payload.substring(i, i + 4)
            i += 4
            if (chunk == "0000") continue
            val firstNibble = chunk[0].digitToIntOrNull(16) ?: continue
            val sysChar = when ((firstNibble shr 2) and 0x3) {
                0 -> 'P'
                1 -> 'C'
                2 -> 'B'
                else -> 'U'
            }
            val secondDigit = (firstNibble and 0x3).toString()
            val code = "$sysChar$secondDigit${chunk.substring(1)}"
            out.add(code)
        }
        return out.map { code ->
            ObdDtc(code, COMMON_DTCS[code] ?: "Stored Diagnostic Trouble Code ($code)")
        }
    }
}
