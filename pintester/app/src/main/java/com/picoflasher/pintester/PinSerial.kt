package com.picoflasher.pintester

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.IOException

/**
 * USB serial link to the tester firmware: one text line out, one reply line back ("OK ..." or "ERR ...").
 * The command list is at the top of firmware/pintester/pintester.ino.
 * Not thread safe: use it from one thread only.
 */
class PinSerial private constructor(
    private val conn: UsbDeviceConnection,
    private val control: UsbInterface?,
    private val data: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : Closeable {

    private val pending = StringBuilder()
    private val buf = ByteArray(512)

    /** Sends [line] and returns the reply line without its line ending. */
    fun command(line: String, timeoutMs: Long = 1000): String {
        // Throw away anything left over, so the reply we read belongs to this command.
        while (conn.bulkTransfer(epIn, buf, buf.size, 5) > 0) Unit
        pending.clear()
        val bytes = (line + "\n").toByteArray()
        if (conn.bulkTransfer(epOut, bytes, bytes.size, 1000) != bytes.size) throw IOException("USB write failed.")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val nl = pending.indexOf("\n")
            if (nl >= 0) return pending.substring(0, nl).trim()
            if (System.currentTimeMillis() > deadline) throw IOException("No reply to \"$line\".")
            val n = conn.bulkTransfer(epIn, buf, buf.size, 100)
            if (n > 0) pending.append(String(buf, 0, n, Charsets.US_ASCII))
        }
    }

    override fun close() {
        runCatching { conn.releaseInterface(data) }
        control?.let { runCatching { conn.releaseInterface(it) } }
        conn.close()
    }

    companion object {
        fun hasSerial(device: UsbDevice) = findData(device) != null

        private fun interfaces(device: UsbDevice) = (0 until device.interfaceCount).map { device.getInterface(it) }

        private fun findData(device: UsbDevice): UsbInterface? =
            interfaces(device).firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }

        fun open(manager: UsbManager, device: UsbDevice): PinSerial {
            val data = findData(device) ?: throw IOException("This device has no USB serial port.")
            val control = interfaces(device).firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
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
                // 115200 8N1 (never 1200, which reboots the board into BOOTSEL), then raise DTR and RTS.
                // The firmware only sends replies while DTR is up.
                val lineCoding = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0, 0, 8)
                conn.controlTransfer(0x21, 0x20, 0, it.id, lineCoding, 7, 1000)
                conn.controlTransfer(0x21, 0x22, 0x03, it.id, null, 0, 1000)
            }
            return PinSerial(conn, control, data, epIn, epOut)
        }

        /**
         * Asks a board that runs other firmware to reboot into BOOTSEL: 1200 baud, then DTR down.
         * pico-sdk (USB serial) and Arduino-Pico firmware do this; MicroPython does not.
         */
        fun touch1200(manager: UsbManager, device: UsbDevice) {
            val control = interfaces(device).firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
                ?: throw IOException("This board has no USB serial control port.")
            val conn = manager.openDevice(device) ?: throw IOException("Could not open the device (permission?).")
            try {
                conn.claimInterface(control, true)
                val lineCoding = byteArrayOf(0xB0.toByte(), 0x04, 0, 0, 0, 0, 8) // 1200 = 0x04B0
                conn.controlTransfer(0x21, 0x20, 0, control.id, lineCoding, lineCoding.size, 1000)
                conn.controlTransfer(0x21, 0x22, 0, control.id, null, 0, 1000)
            } finally {
                conn.close()
            }
        }
    }
}
