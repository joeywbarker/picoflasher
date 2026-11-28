package com.picoflasher.app

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.IOException

/** What we know about a plugged-in USB device. */
data class DeviceInfo(
    val device: UsbDevice,
    val chip: Chip,
    val inBootsel: Boolean,
    val hasDrive: Boolean,
    val canRebootToBootsel: Boolean,
) {
    val productText: String
        get() = runCatching { listOfNotNull(device.manufacturerName, device.productName).joinToString(" ") }
            .getOrDefault("")

    val title: String get() = productText.ifBlank { "USB device" }

    val modeText: String
        get() = when {
            inBootsel -> "BOOTSEL mode · ready to flash"
            hasDrive -> "USB drive · UF2 bootloader"
            canRebootToBootsel -> "Running firmware · can enter BOOTSEL"
            else -> "Running firmware · hold BOOT to flash"
        }

    fun describe(): String {
        val name = title
        val ids = "%04X:%04X".format(device.vendorId, device.productId)
        val mode = when {
            inBootsel -> "BOOTSEL mode, boot drive ready to flash"
            hasDrive -> "USB drive (UF2 bootloader?)"
            canRebootToBootsel -> "running firmware, can reboot to BOOTSEL"
            else -> "running firmware, no reset interface (hold BOOTSEL while plugging in)"
        }
        return "$name [$ids]\n${chip.label}, $mode"
    }
}

/** Which board we think is connected, and how we know. */
data class Detection(val board: Board, val how: String, val firmware: BinaryInfo? = null)

object PicoDevices {
    const val VID_RASPBERRY_PI = 0x2E8A
    const val PID_RP2040_BOOTSEL = 0x0003
    const val PID_RP2350_BOOTSEL = 0x000F
    private const val PID_RP2040_STDIO = 0x000A
    private const val PID_RP2350_STDIO = 0x0009

    fun classify(device: UsbDevice): DeviceInfo {
        val rpi = device.vendorId == VID_RASPBERRY_PI
        val chip = when {
            rpi && device.productId in setOf(PID_RP2040_BOOTSEL, PID_RP2040_STDIO) -> Chip.RP2040
            rpi && device.productId in setOf(PID_RP2350_BOOTSEL, PID_RP2350_STDIO) -> Chip.RP2350
            else -> Chip.UNKNOWN
        }
        val bootsel = rpi && device.productId in setOf(PID_RP2040_BOOTSEL, PID_RP2350_BOOTSEL)
        val hasDrive = UsbMassStorage.findInterface(device) != null
        val canReboot = !bootsel && (findResetInterface(device) != null || findCdcControlInterface(device) != null)
        return DeviceInfo(device, chip, bootsel, hasDrive, canReboot)
    }

    /** Picks the most relevant device: a Pico in BOOTSEL first, then any Pi device, then any drive or serial device. */
    fun findBest(manager: UsbManager): DeviceInfo? {
        val all = manager.deviceList.values.map { classify(it) }
        return all.firstOrNull { it.inBootsel }
            ?: all.firstOrNull { it.device.vendorId == VID_RASPBERRY_PI }
            ?: all.firstOrNull { it.hasDrive }
            ?: all.firstOrNull { it.canRebootToBootsel }
    }

    /**
     * Tries to work out which board is connected.
     * Running firmware: from the USB product name, or the maker's USB vendor ID.
     * BOOTSEL: every board looks the same, so we read the firmware already in flash (via PICOBOOT)
     * and use the board name pico-sdk stored in it. Needs USB permission for the BOOTSEL case.
     */
    fun identify(manager: UsbManager, info: DeviceInfo): Detection? {
        if (info.inBootsel) {
            if (!manager.hasPermission(info.device) || Picoboot.findInterface(info.device) == null) return null
            return runCatching {
                Picoboot.open(manager, info.device).use { pb ->
                    pb.exitXip()
                    val bi = BinaryInfo.parse(pb, Picoboot.FLASH_BASE) ?: return null
                    val board = Boards.match(bi.board, info.chip) ?: return null
                    Detection(board, "firmware currently on it (board \"${bi.board}\")", bi)
                }
            }.getOrNull()
        }
        Boards.match(info.productText, info.chip)?.let { return Detection(it, "USB name \"${info.productText}\"") }
        val byVendor = Boards.byVendor(info.device.vendorId, info.chip)
        if (byVendor.size == 1) return Detection(byVendor[0], "maker's USB ID")
        return null
    }

    /** pico-sdk "reset" vendor interface (class 0xFF, subclass 0x00, protocol 0x01), the one picotool uses. */
    private fun findResetInterface(device: UsbDevice) =
        (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull {
            it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && it.interfaceSubclass == 0x00 && it.interfaceProtocol == 0x01
        }

    /** CDC-ACM serial control interface, used for the "1200 baud touch". */
    private fun findCdcControlInterface(device: UsbDevice) =
        (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull {
            it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 0x02
        }

    /**
     * Asks a Pico running firmware to reboot into BOOTSEL, so the button doesn't need to be held.
     * Works with pico-sdk firmware that has USB stdio (the default reset interface and 1200 baud reset),
     * and with Arduino-Pico. The Pico then reappears as a new USB device in BOOTSEL mode.
     */
    fun rebootToBootsel(manager: UsbManager, device: UsbDevice): String {
        val conn = manager.openDevice(device) ?: throw IOException("Could not open the device (permission?).")
        try {
            findResetInterface(device)?.let { intf ->
                conn.claimInterface(intf, true)
                // bmRequestType: host-to-device | vendor | interface. bRequest 0x01 = RESET_REQUEST_BOOTSEL.
                // The device may reboot before acknowledging, so a failed status here is expected.
                conn.controlTransfer(0x41, 0x01, 0, intf.id, null, 0, 1000)
                return "Sent BOOTSEL request via the reset interface."
            }
            findCdcControlInterface(device)?.let { intf ->
                conn.claimInterface(intf, true)
                // SET_LINE_CODING to 1200 baud, 8N1, then drop DTR. pico-sdk and Arduino-Pico reboot to BOOTSEL on this.
                val lineCoding = byteArrayOf(0xB0.toByte(), 0x04, 0, 0, 0, 0, 8) // 1200 = 0x04B0
                conn.controlTransfer(0x21, 0x20, 0, intf.id, lineCoding, lineCoding.size, 1000)
                conn.controlTransfer(0x21, 0x22, 0, intf.id, null, 0, 1000)
                return "Sent 1200 baud reset via the serial port."
            }
            throw IOException("This firmware has no USB reset interface. Unplug, hold BOOTSEL, and plug in again.")
        } finally {
            conn.close()
        }
    }

    /**
     * Writes [uf2] to the boot drive of a device in BOOTSEL mode.
     * [progress] receives values from 0.0 to 1.0. Returns a summary message.
     */
    fun flash(manager: UsbManager, device: UsbDevice, uf2: Uf2File, progress: (Float) -> Unit): String {
        val storage = UsbMassStorage.open(manager, device)
        val total = uf2.sectorCount
        var written = 0
        try {
            storage.init()
            require(total <= storage.blockCount / 2) { "Firmware is larger than the boot drive can take." }
            // Put the blocks in the second half of the drive, well away from the FAT and directory sectors.
            val startLba = storage.blockCount / 2
            val perWrite = 32 // 32 x 512 = 16 KB per USB transfer
            while (written < total) {
                val n = minOf(perWrite, total - written)
                storage.writeSectors(startLba + written, uf2.bytes, written * Uf2File.BLOCK_SIZE, n)
                written += n
                progress(written.toFloat() / total)
            }
        } catch (e: IOException) {
            // The boot ROM reboots into the new firmware as soon as it has every block,
            // which can cut off the reply to the very last write.
            if (written + 32 >= total && written > 0) {
                progress(1f)
                return "All blocks sent; the Pico rebooted into the new firmware."
            }
            throw IOException("Flashing stopped at block $written of $total: ${e.message}", e)
        } finally {
            storage.close()
        }
        return "Wrote $total blocks (${uf2.payloadBytes / 1024} KB). The Pico should now reboot into the new firmware."
    }
}
