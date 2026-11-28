package com.picoflasher.app

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.IOException

/**
 * Talks to a board running MicroPython over its USB serial port using the "raw REPL"
 * (the same protocol as mpremote / Thonny). No compiling: code is sent as text.
 */
class MicroPython private constructor(
    private val conn: UsbDeviceConnection,
    private val control: UsbInterface?,
    private val data: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : Closeable {

    private val pending = StringBuilder()

    private fun write(s: String) = write(s.toByteArray())

    private fun write(bytes: ByteArray) {
        var off = 0
        while (off < bytes.size) {
            val n = conn.bulkTransfer(epOut, bytes, off, minOf(256, bytes.size - off), 2000)
            if (n < 0) throw IOException("USB write failed.")
            off += n
        }
    }

    /** Reads until [marker] appears (returns text before it) or the timeout passes. */
    private fun readUntil(marker: String, timeoutMs: Long, onText: ((String) -> Unit)? = null): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(512)
        while (true) {
            val idx = pending.indexOf(marker)
            if (idx >= 0) {
                val before = pending.substring(0, idx)
                pending.delete(0, idx + marker.length)
                return before
            }
            if (System.currentTimeMillis() > deadline) throw IOException("No reply from MicroPython (waiting for ${marker.trim()}).")
            val n = conn.bulkTransfer(epIn, buf, buf.size, 200)
            if (n > 0) {
                val text = String(buf, 0, n, Charsets.UTF_8)
                pending.append(text)
                onText?.invoke(text.replace("\u0004", ""))
            }
        }
    }

    private fun enterRawRepl() {
        write("\r\u0003\u0003") // Ctrl-C twice: stop whatever is running
        Thread.sleep(100)
        drain()
        write("\r\u0001") // Ctrl-A: raw REPL
        readUntil("raw REPL; CTRL-B to exit\r\n>", 3000)
    }

    private fun drain() {
        val buf = ByteArray(512)
        while (conn.bulkTransfer(epIn, buf, buf.size, 100) > 0) Unit
        pending.clear()
    }

    /** Runs [code] and returns (output, error). Streams output to [onOutput] as it arrives. */
    private fun exec(code: String, timeoutMs: Long, onOutput: ((String) -> Unit)? = null): Pair<String, String> {
        write(code)
        write("\u0004") // Ctrl-D: execute
        readUntil("OK", 3000)
        val out = readUntil("\u0004", timeoutMs, onOutput)
        val err = readUntil("\u0004", 3000)
        readUntil(">", 1000)
        return out to err
    }

    /** Runs [code] once (not saved). Output streams to [onOutput]; stops waiting after [timeoutMs]. */
    fun run(code: String, timeoutMs: Long, onOutput: (String) -> Unit): String {
        enterRawRepl()
        return try {
            val (_, err) = exec(code, timeoutMs, onOutput)
            if (err.isNotBlank()) "Error:\n${err.trim()}" else "Finished."
        } catch (e: IOException) {
            "Still running (stopped waiting for output). Tap Stop or Save to change it."
        } finally {
            runCatching { write("\u0002") } // Ctrl-B: back to normal REPL
        }
    }

    /** Saves [code] as main.py (runs at every power-up), then soft-resets so it starts now. */
    fun saveAsMain(code: String) {
        enterRawRepl()
        val (_, err0) = exec("f=open('main.py','wb')", 3000)
        if (err0.isNotBlank()) throw IOException(err0.trim())
        val bytes = code.toByteArray()
        var off = 0
        while (off < bytes.size) {
            val chunk = bytes.copyOfRange(off, minOf(bytes.size, off + 256))
            val lit = chunk.joinToString("") { "\\x%02x".format(it.toInt() and 0xFF) }
            val (_, err) = exec("f.write(b'$lit')", 3000)
            if (err.isNotBlank()) throw IOException(err.trim())
            off += chunk.size
        }
        exec("f.close()", 3000)
        write("\u0002") // normal REPL
        Thread.sleep(100)
        write("\u0004") // Ctrl-D in normal REPL: soft reset, which runs main.py
    }

    /** Sends a line of text to the running program's input (e.g. an event word), returns what it printed back. */
    fun send(line: String): String {
        write(line + "\r\n")
        val buf = ByteArray(512)
        val out = StringBuilder()
        val deadline = System.currentTimeMillis() + 600
        while (System.currentTimeMillis() < deadline) {
            val n = conn.bulkTransfer(epIn, buf, buf.size, 100)
            if (n > 0) out.append(String(buf, 0, n, Charsets.UTF_8))
        }
        return out.toString()
    }

    /** Stops the running program (Ctrl-C). */
    fun stop() {
        write("\r\u0003\u0003")
    }

    override fun close() {
        runCatching { conn.releaseInterface(data) }
        control?.let { runCatching { conn.releaseInterface(it) } }
        conn.close()
    }

    companion object {
        fun hasSerial(device: UsbDevice) = findData(device) != null

        private fun findData(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }

        fun open(manager: UsbManager, device: UsbDevice): MicroPython {
            val data = findData(device) ?: throw IOException("This device has no USB serial port. Is MicroPython installed?")
            val control = (0 until device.interfaceCount).map { device.getInterface(it) }
                .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until data.endpointCount) {
                val ep = data.getEndpoint(i)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            val conn = manager.openDevice(device) ?: throw IOException("Could not open the device (permission?).")
            if (epIn == null || epOut == null || !conn.claimInterface(data, true)) {
                conn.close()
                throw IOException("Could not open the serial port.")
            }
            control?.let {
                conn.claimInterface(it, true)
                // 115200 8N1 (not 1200, which would reboot the board into BOOTSEL), then raise DTR and RTS.
                val lineCoding = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0, 0, 8)
                conn.controlTransfer(0x21, 0x20, 0, it.id, lineCoding, 7, 1000)
                conn.controlTransfer(0x21, 0x22, 0x03, it.id, null, 0, 1000)
            }
            return MicroPython(conn, control, data, epIn, epOut)
        }
    }
}
