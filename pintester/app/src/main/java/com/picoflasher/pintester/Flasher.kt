package com.picoflasher.pintester

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.IOException

/**
 * Writes the bundled tester firmware to a Pico in BOOTSEL. Same method as Pico Flasher (PicoDevices.flash):
 * the boot ROM flashes every 512-byte UF2 block written to its drive, so the blocks go straight to free sectors,
 * one per write, in file order, and the Pico reboots into the new firmware after the last one.
 */
object Flasher {
    private const val BLOCK = 512

    fun flash(manager: UsbManager, device: UsbDevice, uf2: ByteArray, progress: (Int) -> Unit): String {
        if (uf2.isEmpty() || uf2.size % BLOCK != 0) throw IOException("The bundled firmware file is damaged.")
        val total = uf2.size / BLOCK
        val storage = UsbMassStorage.open(manager, device)
        var written = 0
        try {
            var ready = false
            var info: String? = null
            val deadline = System.currentTimeMillis() + 5000
            while (true) {
                runCatching {
                    if (!ready) { storage.init(); ready = true }
                    info = storage.readInfoUf2()
                }
                if (info != null || System.currentTimeMillis() > deadline) break
                Thread.sleep(250)
            }
            if (!ready) throw IOException("The boot drive did not become ready within 5 s. Unplug the Pico, hold BOOTSEL, plug it in again.")
            if (info?.contains("RP2350") == true) throw IOException("This is a Pico 2 (RP2350). The tester firmware is for the Pico (RP2040).")
            if (total > storage.blockCount / 2) throw IOException("The firmware is larger than the boot drive.")
            val start = storage.blockCount / 2
            while (written < total) {
                storage.writeSectors(start + written, uf2, written * BLOCK, 1)
                written++
                if (written % 16 == 0 || written == total) progress(written * 100 / total)
            }
        } catch (e: IOException) {
            // The boot ROM reboots as soon as it has every block, which can cut off the reply to the last write.
            if (written >= total - 1 && written > 0) return "Flashed $total blocks. The Pico is restarting with the tester firmware."
            if (written == 0) throw e
            throw IOException("Flashing stopped at block $written of $total: ${e.message}", e)
        } finally {
            storage.close()
        }
        return "Flashed $total blocks. The Pico is restarting with the tester firmware."
    }
}
