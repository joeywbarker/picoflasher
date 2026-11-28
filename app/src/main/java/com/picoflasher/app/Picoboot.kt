package com.picoflasher.app

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Read-only client for the boot ROM's PICOBOOT interface (the one picotool uses), available in BOOTSEL mode.
 * Used to read the firmware currently in flash so we can tell which board it was built for.
 */
class Picoboot private constructor(
    private val conn: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : Closeable, MemoryReader {

    private var token = 1
    private val cache = HashMap<Long, ByteArray?>()

    private fun reset() {
        // PICOBOOT_IF_RESET: clears any half-finished command.
        conn.controlTransfer(0x41, 0x41, 0, intf.id, null, 0, 1000)
    }

    private fun command(id: Int, argSize: Int, transferLength: Int, args: ByteArray, dataIn: ByteArray?): Boolean {
        val cmd = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x431FD10B)
            putInt(token++)
            put(id.toByte())
            put(argSize.toByte())
            putShort(0)
            putInt(transferLength)
            put(args.copyOf(16))
        }.array()
        if (conn.bulkTransfer(epOut, cmd, 32, TIMEOUT) != 32) return false
        if (dataIn != null && transferLength > 0) {
            var got = 0
            while (got < transferLength) {
                val n = conn.bulkTransfer(epIn, dataIn, got, minOf(16384, transferLength - got), TIMEOUT)
                if (n <= 0) return false
                got += n
            }
            // Acknowledge with a zero-length OUT packet.
            return conn.bulkTransfer(epOut, ByteArray(0), 0, TIMEOUT) >= 0
        }
        // No data phase: device acknowledges with a zero-length IN packet.
        return conn.bulkTransfer(epIn, ByteArray(1), 1, TIMEOUT) >= 0
    }

    fun exitXip() {
        command(0x06, 0, 0, ByteArray(0), null)
    }

    private fun readPage(page: Long): ByteArray? = cache.getOrPut(page) {
        val args = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(page.toInt()).putInt(PAGE).array()
        val buf = ByteArray(PAGE)
        if (command(0x84, 8, PAGE, args, buf)) buf else { reset(); null }
    }

    override fun read(addr: Long, len: Int): ByteArray? {
        if (addr < FLASH_BASE || addr + len > FLASH_BASE + MAX_FLASH) return null
        val out = ByteArray(len)
        var done = 0
        while (done < len) {
            val a = addr + done
            val page = a - (a % PAGE)
            val data = readPage(page) ?: return null
            val off = (a - page).toInt()
            val n = minOf(PAGE - off, len - done)
            System.arraycopy(data, off, out, done, n)
            done += n
        }
        return out
    }

    override fun close() {
        runCatching { conn.releaseInterface(intf) }
        conn.close()
    }

    companion object {
        const val FLASH_BASE = 0x10000000L
        private const val MAX_FLASH = 16L * 1024 * 1024
        private const val PAGE = 1024
        private const val TIMEOUT = 3000

        fun findInterface(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull {
                it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && it.interfaceSubclass == 0 &&
                    it.interfaceProtocol == 0 && it.endpointCount == 2
            }

        fun open(manager: UsbManager, device: UsbDevice): Picoboot {
            val intf = findInterface(device) ?: throw IOException("No PICOBOOT interface.")
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(i)
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            val conn = manager.openDevice(device) ?: throw IOException("Could not open the device.")
            if (epIn == null || epOut == null || !conn.claimInterface(intf, true)) {
                conn.close()
                throw IOException("Could not claim PICOBOOT interface.")
            }
            return Picoboot(conn, intf, epIn, epOut).apply { reset() }
        }
    }
}
