package com.picoflasher.pintester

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
 * Minimal USB Mass Storage driver: Bulk-Only Transport carrying SCSI commands.
 *
 * Android does not let apps mount a USB drive, and the Pico's boot drive is FAT16, which common
 * Android FAT libraries do not write. We don't need a file system anyway: the RP2040/RP2350 boot ROM
 * inspects every 512-byte sector written to its drive and flashes any sector that is a UF2 block.
 * So we write the UF2 file's blocks straight to free sectors of the drive, like a raw copy.
 */
class UsbMassStorage private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : Closeable {

    private var tag = 1
    var blockSize = 512
        private set
    var blockCount = 0L
        private set

    /** Prepares the drive and reads its size. */
    fun init() {
        // The device can report "not ready" right after enumeration; retry a few times.
        var ready = false
        for (attempt in 0 until 5) {
            if (runCatching { command(byteArrayOf(0x00, 0, 0, 0, 0, 0), null, 0, true) }.getOrDefault(false)) {
                ready = true
                break
            }
            requestSense()
            Thread.sleep(200)
        }
        if (!ready) throw IOException("Drive did not become ready.")

        val cap = ByteArray(8)
        val cdb = byteArrayOf(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0) // READ CAPACITY(10)
        if (!command(cdb, cap, 8, true)) throw IOException("READ CAPACITY failed.")
        val bb = ByteBuffer.wrap(cap).order(ByteOrder.BIG_ENDIAN)
        blockCount = (bb.getInt(0).toLong() and 0xFFFFFFFFL) + 1
        blockSize = bb.getInt(4)
        if (blockSize != 512) throw IOException("Unexpected sector size $blockSize (expected 512).")
    }

    /** Writes [count] sectors from [data] (starting at [offset]) to logical block [lba]. */
    fun writeSectors(lba: Long, data: ByteArray, offset: Int, count: Int) {
        val len = count * blockSize
        val cdb = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x2A) // WRITE(10)
            put(0)
            putInt(lba.toInt())
            put(0)
            putShort(count.toShort())
            put(0)
        }.array()
        val chunk = if (offset == 0 && len == data.size) data else data.copyOfRange(offset, offset + len)
        if (!command(cdb, chunk, len, false)) throw IOException("WRITE failed at sector $lba.")
    }

    /** Reads [count] sectors starting at logical block [lba]. */
    fun readSectors(lba: Long, count: Int): ByteArray {
        val len = count * blockSize
        val cdb = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x28) // READ(10)
            put(0)
            putInt(lba.toInt())
            put(0)
            putShort(count.toShort())
            put(0)
        }.array()
        val data = ByteArray(len)
        if (!command(cdb, data, len, true)) throw IOException("READ failed at sector $lba.")
        return data
    }

    /**
     * Reads INFO_UF2.TXT from the boot drive's FAT16 root directory (the boot ROM's virtual drive has an MBR
     * on sector 0 or starts straight with the FAT boot sector). Returns null if the file isn't there.
     */
    fun readInfoUf2(): String? {
        var boot = readSectors(0, 1)
        val le = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        var volumeLba = 0L
        val isBootSector = (boot[0].toInt() and 0xFF) in setOf(0xEB, 0xE9) && le.getShort(11).toInt() == 512
        if (!isBootSector) {
            if ((boot[510].toInt() and 0xFF) != 0x55 || (boot[511].toInt() and 0xFF) != 0xAA) return null
            volumeLba = le.getInt(0x1C6).toLong() and 0xFFFFFFFFL // first partition's start sector
            boot = readSectors(volumeLba, 1)
        }
        val bpb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        if (bpb.getShort(11).toInt() != 512) return null
        val perCluster = boot[13].toInt() and 0xFF
        val reserved = bpb.getShort(14).toInt() and 0xFFFF
        val fats = boot[16].toInt() and 0xFF
        val rootEntries = bpb.getShort(17).toInt() and 0xFFFF
        val fatSectors = bpb.getShort(22).toInt() and 0xFFFF
        if (perCluster == 0 || rootEntries == 0) return null
        val rootLba = volumeLba + reserved + fats.toLong() * fatSectors
        val rootSectors = (rootEntries * 32 + 511) / 512
        val dataLba = rootLba + rootSectors
        val root = readSectors(rootLba, minOf(rootSectors, 32))
        val dir = ByteBuffer.wrap(root).order(ByteOrder.LITTLE_ENDIAN)
        for (e in 0 until root.size / 32) {
            val o = e * 32
            if (root[o].toInt() == 0) break
            if (String(root, o, 11, Charsets.US_ASCII) != "INFO_UF2TXT") continue
            val cluster = dir.getShort(o + 26).toInt() and 0xFFFF
            val size = dir.getInt(o + 28).coerceIn(0, perCluster * 512)
            if (cluster < 2 || size == 0) return null
            val data = readSectors(dataLba + (cluster - 2).toLong() * perCluster, (size + 511) / 512)
            return String(data, 0, size, Charsets.US_ASCII)
        }
        return null
    }

    private fun requestSense() {
        runCatching { command(byteArrayOf(0x03, 0, 0, 0, 18, 0), ByteArray(18), 18, true) }
    }

    /** Sends one SCSI command. Returns true when the device reports success. */
    private fun command(cdb: ByteArray, data: ByteArray?, dataLength: Int, dataIn: Boolean): Boolean {
        val myTag = tag++
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x43425355) // "USBC"
            putInt(myTag)
            putInt(dataLength)
            put(if (dataIn) 0x80.toByte() else 0)
            put(0) // LUN
            put(cdb.size.toByte())
            put(cdb)
        }.array()
        bulk(epOut, cbw, 0, cbw.size)

        if (dataLength > 0 && data != null) {
            var done = 0
            while (done < dataLength) {
                val n = minOf(MAX_TRANSFER, dataLength - done)
                val got = bulk(if (dataIn) epIn else epOut, data, done, n)
                if (dataIn && got < n) break // short read is allowed
                done += got
            }
        }

        val csw = ByteArray(13)
        val got = bulk(epIn, csw, 0, 13)
        if (got != 13) throw IOException("Bad status reply ($got bytes).")
        val bb = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(0) != 0x53425355) throw IOException("Bad status signature.")
        if (bb.getInt(4) != myTag) throw IOException("Status tag mismatch.")
        return csw[12].toInt() == 0
    }

    private fun bulk(ep: UsbEndpoint, buf: ByteArray, offset: Int, length: Int): Int {
        val n = connection.bulkTransfer(ep, buf, offset, length, TIMEOUT_MS)
        if (n < 0) throw IOException("USB transfer failed (device disconnected?).")
        return n
    }

    override fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        connection.close()
    }

    companion object {
        private const val TIMEOUT_MS = 5000
        private const val MAX_TRANSFER = 16384 // safe limit for bulkTransfer on all Android versions

        fun findInterface(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull {
                it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE &&
                    it.interfaceSubclass == 6 && // SCSI transparent
                    it.interfaceProtocol == 0x50 // bulk-only
            }

        fun open(manager: UsbManager, device: UsbDevice): UsbMassStorage {
            val intf = findInterface(device) ?: throw IOException("Device has no USB drive interface.")
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(i)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            if (epIn == null || epOut == null) throw IOException("USB drive endpoints not found.")
            val conn = manager.openDevice(device) ?: throw IOException("Could not open the device (permission?).")
            if (!conn.claimInterface(intf, true)) {
                conn.close()
                throw IOException("Could not claim the USB drive interface.")
            }
            return UsbMassStorage(conn, intf, epIn, epOut)
        }
    }
}
