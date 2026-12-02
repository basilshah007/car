package com.cardash.dashboard

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Talks to an ELM327 OBD-II adapter over classic Bluetooth (SPP) on its own thread.
 * Reconnects automatically. Callbacks come from the background thread.
 */
class ObdManager(
    private val adapter: BluetoothAdapter,
    private val address: String,
    private val listener: Listener
) {
    enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    data class Data(
        val rpm: Int? = null,
        val speedKmh: Int? = null,
        val coolantC: Int? = null,
        val voltage: Double? = null,
        val fuelPercent: Double? = null,
        val fuelRateLph: Double? = null,
        val lPer100: Double? = null
    )

    interface Listener {
        fun onState(state: State, detail: String)
        fun onData(data: Data)
    }

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var data = Data()

    val isRunning: Boolean get() = running

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "obd-manager").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop() {
        running = false
        closeSocket()
        thread?.interrupt()
    }

    private fun loop() {
        while (running) {
            try {
                listener.onState(State.CONNECTING, "Connecting...")
                connect()
                initElm()
                listener.onState(State.CONNECTED, "Connected")
                poll()
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                if (running) listener.onState(State.DISCONNECTED, e.message ?: "Connection failed")
            } finally {
                closeSocket()
            }
            if (!running) break
            try {
                Thread.sleep(4000)
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    // ---- connection -----------------------------------------------------

    private fun connect() {
        val device = adapter.getRemoteDevice(address)
        try {
            adapter.cancelDiscovery()
        } catch (e: SecurityException) {
            // permission missing: ignore, connect may still work
        }
        var s: BluetoothSocket
        try {
            s = device.createRfcommSocketToServiceRecord(SPP_UUID)
            s.connect()
        } catch (e: IOException) {
            // Fallback used by many cheap ELM327 clones
            val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            s = m.invoke(device, 1) as BluetoothSocket
            s.connect()
        }
        socket = s
        input = s.inputStream
        output = s.outputStream
    }

    private fun closeSocket() {
        try {
            socket?.close()
        } catch (e: IOException) {
        }
        socket = null
        input = null
        output = null
    }

    private fun initElm() {
        send("ATZ", 4000)
        Thread.sleep(300)
        send("ATE0")
        send("ATL0")
        send("ATS0")
        send("ATH0")
        send("ATSP0")
        val r = send("0100", 10000).uppercase()
        if (r.contains("UNABLE") || r.contains("ERROR") || r.contains("STOPPED")) {
            throw IOException("Ignition off or no ECU response")
        }
    }

    // ---- polling --------------------------------------------------------

    private fun poll() {
        var tick = 0
        var failures = 0
        while (running) {
            var d = data

            val rpm = query("010C")
            if (rpm != null && rpm.size >= 2) d = d.copy(rpm = (rpm[0] * 256 + rpm[1]) / 4)
            val spd = query("010D")
            if (spd != null && spd.isNotEmpty()) d = d.copy(speedKmh = spd[0])

            if (rpm == null && spd == null) {
                failures++
                if (failures >= 5) throw IOException("No response from ECU")
            } else {
                failures = 0
            }

            if (tick % 4 == 0) {
                val t = query("0105")
                if (t != null && t.isNotEmpty()) d = d.copy(coolantC = t[0] - 40)

                var volts: Double? = null
                val v42 = query("0142")
                if (v42 != null && v42.size >= 2) volts = (v42[0] * 256 + v42[1]) / 1000.0
                if (volts == null) volts = readAdapterVoltage()
                if (volts != null) d = d.copy(voltage = volts)

                // Fuel flow: direct fuel-rate PID, else estimate from the MAF sensor (petrol)
                var lph: Double? = null
                val fr = query("015E")
                if (fr != null && fr.size >= 2) {
                    lph = (fr[0] * 256 + fr[1]) / 20.0
                } else {
                    val maf = query("0110")
                    if (maf != null && maf.size >= 2) {
                        val gPerS = (maf[0] * 256 + maf[1]) / 100.0
                        lph = gPerS * 3600.0 / (AFR_PETROL * PETROL_G_PER_L)
                    }
                }
                d = d.copy(fuelRateLph = lph)
            }

            if (tick % 20 == 0) {
                val f = query("012F")
                if (f != null && f.isNotEmpty()) d = d.copy(fuelPercent = f[0] * 100.0 / 255.0)
            }

            val lph = d.fuelRateLph
            val speed = d.speedKmh
            val per100 = if (lph != null && speed != null && speed >= 5) lph / speed * 100.0 else null
            d = d.copy(lPer100 = per100)

            data = d
            listener.onData(d)
            tick++
        }
    }

    private fun readAdapterVoltage(): Double? {
        val r = send("ATRV")
        val m = Regex("(\\d+(\\.\\d+)?)\\s*V", RegexOption.IGNORE_CASE).find(r) ?: return null
        return m.groupValues[1].toDoubleOrNull()
    }

    /** Sends a mode-01 PID (e.g. "010C") and returns the data bytes, or null if unsupported. */
    private fun query(cmd: String): IntArray? {
        val r = send(cmd).uppercase().replace(" ", "")
        if (r.contains("NODATA") || r.contains("UNABLE") || r.contains("ERROR") ||
            r.contains("?") || r.contains("STOPPED")
        ) return null
        val header = "41" + cmd.substring(2)
        val idx = r.indexOf(header)
        if (idx < 0) return null
        val bytes = ArrayList<Int>()
        var i = idx + header.length
        while (i + 2 <= r.length) {
            val v = r.substring(i, i + 2).toIntOrNull(16) ?: break
            bytes.add(v)
            i += 2
        }
        return if (bytes.isEmpty()) null else bytes.toIntArray()
    }

    /** Writes a command and reads until the ELM327 '>' prompt (or timeout). */
    private fun send(cmd: String, timeoutMs: Long = 2500): String {
        val out = output ?: throw IOException("Not connected")
        val inp = input ?: throw IOException("Not connected")
        out.write((cmd + "\r").toByteArray())
        out.flush()
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (inp.available() > 0) {
                val b = inp.read()
                if (b < 0) throw IOException("Connection closed")
                val c = b.toChar()
                if (c == '>') break
                sb.append(c)
            } else {
                Thread.sleep(10)
            }
        }
        return sb.toString().replace('\r', ' ').replace('\n', ' ').trim()
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val AFR_PETROL = 14.7
        private const val PETROL_G_PER_L = 745.0
    }
}
