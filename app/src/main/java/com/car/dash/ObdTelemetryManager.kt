package com.car.dash

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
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

data class ClusterObdData(
    val connected: Boolean = false,
    val deviceName: String = "",
    val statusText: String = "GPS Mode • Tap to connect OBD-II",
    val rpm: Int = 0,
    val speedKmh: Int = -1,
    val coolantC: Int = -999,
    val engineLoadPct: Int = -1,
    val throttlePct: Int = -1,
    val intakeAirC: Int = -999,
    val voltageV: Float = 0f
)

class ObdTelemetryManager(
    private val onUpdate: (ClusterObdData) -> Unit
) {
    private val sppUuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var socket: BluetoothSocket? = null
    @Volatile var latest: ClusterObdData = ClusterObdData()
        private set

    @SuppressLint("MissingPermission")
    fun listPairedDevices(): List<BluetoothDevice> {
        return try {
            @Suppress("DEPRECATION")
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
            if (!adapter.isEnabled) return emptyList()
            adapter.bondedDevices?.toList()?.sortedByDescending { d ->
                val n = (d.name ?: "").lowercase(Locale.US)
                if (n.contains("obd") || n.contains("elm") || n.contains("vlink") || n.contains("v-link") || n.contains("vgate") || n.contains("car")) 1 else 0
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        disconnect()
        val devName = try { device.name ?: device.address } catch (_: Exception) { "OBD-II" }
        emit(ClusterObdData(connected = false, deviceName = devName, statusText = "Connecting to $devName..."))
        pollJob = scope.launch {
            try {
                @Suppress("DEPRECATION")
                try { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() } catch (_: Exception) {}
                val sock = device.createRfcommSocketToServiceRecord(sppUuid)
                socket = sock
                sock.connect()
                val inp = sock.inputStream
                val out = sock.outputStream

                // Initialize ELM327
                for (cmd in listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) {
                    sendCommand(inp, out, cmd, 900)
                    delay(120)
                }

                var data = ClusterObdData(connected = true, deviceName = devName, statusText = "OBD-II Live • $devName")
                emit(data)

                while (isActive && sock.isConnected) {
                    val rpmResp = sendCommand(inp, out, "010C", 450)
                    parsePidBytes(rpmResp, "410C")?.let { b ->
                        if (b.size >= 2) data = data.copy(rpm = ((b[0] * 256) + b[1]) / 4)
                    }
                    val spdResp = sendCommand(inp, out, "010D", 450)
                    parsePidBytes(spdResp, "410D")?.let { b ->
                        if (b.isNotEmpty()) data = data.copy(speedKmh = b[0])
                    }
                    val coolResp = sendCommand(inp, out, "0105", 450)
                    parsePidBytes(coolResp, "4105")?.let { b ->
                        if (b.isNotEmpty()) data = data.copy(coolantC = b[0] - 40)
                    }
                    val loadResp = sendCommand(inp, out, "0104", 450)
                    parsePidBytes(loadResp, "4104")?.let { b ->
                        if (b.isNotEmpty()) data = data.copy(engineLoadPct = (b[0] * 100) / 255)
                    }
                    val thrResp = sendCommand(inp, out, "0111", 450)
                    parsePidBytes(thrResp, "4111")?.let { b ->
                        if (b.isNotEmpty()) data = data.copy(throttlePct = (b[0] * 100) / 255)
                    }
                    val voltResp = sendCommand(inp, out, "0142", 450)
                    parsePidBytes(voltResp, "4142")?.let { b ->
                        if (b.size >= 2) data = data.copy(voltageV = ((b[0] * 256) + b[1]) / 1000f)
                    }
                    emit(data)
                    delay(180)
                }
            } catch (e: Exception) {
                emit(ClusterObdData(connected = false, deviceName = devName, statusText = "OBD disconnected (${e.message?.take(28) ?: "retry"})"))
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                socket = null
            }
        }
    }

    fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        emit(ClusterObdData())
    }

    private fun sendCommand(inp: InputStream, out: OutputStream, cmd: String, timeoutMs: Long): String {
        return try {
            while (inp.available() > 0) inp.read()
            out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
").toByteArray(Charsets.US_ASCII))
            out.flush()
            val sb = StringBuilder()
            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < timeoutMs) {
                if (inp.available() > 0) {
                    val ch = inp.read()
                    if (ch < 0) break
                    if (ch.toChar() == '>') break
                    sb.append(ch.toChar())
                } else {
                    Thread.sleep(15)
                }
            }
            sb.toString().replace(Regex("\\s+"), "").uppercase(Locale.US)
        } catch (_: Exception) {
            ""
        }
    }

    private fun parsePidBytes(raw: String, headerHex: String): IntArray? {
        val idx = raw.indexOf(headerHex)
        if (idx < 0) return null
        val hex = raw.substring(idx + headerHex.length).takeWhile { it in '0'..'9' || it in 'A'..'F' }
        val count = hex.length / 2
        if (count <= 0) return null
        return IntArray(count) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16) }
    }

    private fun emit(d: ClusterObdData) {
        latest = d
        scope.launch(Dispatchers.Main) { onUpdate(d) }
    }
}
