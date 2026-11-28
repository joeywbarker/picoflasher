package com.picoflasher.app

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A parsed and validated UF2 firmware image.
 * Spec: https://github.com/microsoft/uf2
 */
class Uf2File private constructor(
    val bytes: ByteArray,
    val blockCount: Int,
    val families: Set<Long>,
    val payloadBytes: Long,
    private val pages: Map<Long, ByteArray>,
    private val lowestAddress: Long,
) : MemoryReader {
    /** pico-sdk metadata embedded in the firmware (null if the firmware has none). */
    val binaryInfo: BinaryInfo? by lazy { runCatching { BinaryInfo.parse(this, lowestAddress) }.getOrNull() }

    override fun read(addr: Long, len: Int): ByteArray? {
        val out = ByteArray(len)
        var done = 0
        while (done < len) {
            val a = addr + done
            val page = a - (a % 256)
            val data = pages[page] ?: return if (done > 0) out.copyOf(done) else null
            val off = (a - page).toInt()
            val n = minOf(256 - off, len - done)
            if (off >= data.size) return if (done > 0) out.copyOf(done) else null
            System.arraycopy(data, off, out, done, minOf(n, data.size - off))
            done += n
        }
        return out
    }

    val sectorCount: Int get() = bytes.size / BLOCK_SIZE

    /** Chip this file is for, from its family ID (UNKNOWN if absent or mixed). */
    val chip: Chip get() {
        val rp2040 = FAMILY_RP2040 in families
        val rp2350 = families.any { it in RP2350_FAMILIES }
        return when {
            rp2040 && !rp2350 -> Chip.RP2040
            rp2350 && !rp2040 -> Chip.RP2350
            else -> Chip.UNKNOWN
        }
    }

    fun familyNames(): String =
        if (families.isEmpty()) "none (no family ID)" else families.joinToString { familyName(it) }

    /** Returns a warning if this image looks meant for a different chip, else null. */
    fun compatibilityWarning(chip: Chip): String? {
        if (families.isEmpty() || chip == Chip.UNKNOWN) return null
        val rp2040 = FAMILY_RP2040 in families
        val rp2350 = families.any { it in RP2350_FAMILIES }
        return when {
            chip == Chip.RP2040 && !rp2040 ->
                "This file targets ${familyNames()}, but the device is an RP2040 (Pico / Pico W). It will probably be ignored."
            chip == Chip.RP2350 && !rp2350 && FAMILY_ABSOLUTE !in families ->
                "This file targets ${familyNames()}, but the device is an RP2350 (Pico 2 / Pico 2 W). It will probably be ignored."
            else -> null
        }
    }

    companion object {
        const val BLOCK_SIZE = 512
        private const val MAGIC_START0 = 0x0A324655L
        private const val MAGIC_START1 = 0x9E5D5157L
        private const val MAGIC_END = 0x0AB16F30L
        private const val FLAG_NOT_MAIN_FLASH = 0x00000001L
        private const val FLAG_FAMILY_ID_PRESENT = 0x00002000L

        const val FAMILY_RP2040 = 0xE48BFF56L
        const val FAMILY_ABSOLUTE = 0xE48BFF57L
        const val FAMILY_DATA = 0xE48BFF58L
        const val FAMILY_RP2350_ARM_S = 0xE48BFF59L
        const val FAMILY_RP2350_RISCV = 0xE48BFF5AL
        const val FAMILY_RP2350_ARM_NS = 0xE48BFF5BL
        private val RP2350_FAMILIES = setOf(FAMILY_RP2350_ARM_S, FAMILY_RP2350_RISCV, FAMILY_RP2350_ARM_NS)

        fun familyName(id: Long): String = when (id) {
            FAMILY_RP2040 -> "RP2040"
            FAMILY_ABSOLUTE -> "absolute"
            FAMILY_DATA -> "data"
            FAMILY_RP2350_ARM_S -> "RP2350 Arm (secure)"
            FAMILY_RP2350_RISCV -> "RP2350 RISC-V"
            FAMILY_RP2350_ARM_NS -> "RP2350 Arm (non-secure)"
            else -> "0x%08X".format(id)
        }

        /** Parses [bytes]; throws IllegalArgumentException with a readable message if it is not a valid UF2. */
        fun parse(bytes: ByteArray): Uf2File {
            require(bytes.isNotEmpty()) { "The file is empty." }
            require(bytes.size % BLOCK_SIZE == 0) {
                "Not a UF2 file: size ${bytes.size} is not a multiple of 512 bytes."
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val families = mutableSetOf<Long>()
            var payload = 0L
            var blocks = 0
            val pages = HashMap<Long, ByteArray>()
            var lowest = Long.MAX_VALUE
            for (i in 0 until bytes.size / BLOCK_SIZE) {
                val o = i * BLOCK_SIZE
                val m0 = buf.getInt(o).toLong() and 0xFFFFFFFFL
                val m1 = buf.getInt(o + 4).toLong() and 0xFFFFFFFFL
                val mEnd = buf.getInt(o + 508).toLong() and 0xFFFFFFFFL
                require(m0 == MAGIC_START0 && m1 == MAGIC_START1 && mEnd == MAGIC_END) {
                    "Not a UF2 file: block $i has bad magic numbers."
                }
                val flags = buf.getInt(o + 8).toLong() and 0xFFFFFFFFL
                if (flags and FLAG_NOT_MAIN_FLASH != 0L) continue
                val size = buf.getInt(o + 16).toLong() and 0xFFFFFFFFL
                require(size <= 476) { "Corrupt UF2: block $i claims $size payload bytes." }
                if (flags and FLAG_FAMILY_ID_PRESENT != 0L) {
                    families += buf.getInt(o + 28).toLong() and 0xFFFFFFFFL
                }
                val target = buf.getInt(o + 12).toLong() and 0xFFFFFFFFL
                if (target % 256 == 0L && size == 256L) {
                    pages[target] = bytes.copyOfRange(o + 32, o + 32 + 256)
                }
                if (target < lowest) lowest = target
                payload += size
                blocks++
            }
            require(blocks > 0) { "The UF2 file has no blocks for main flash." }
            return Uf2File(bytes, blocks, families, payload, pages, lowest)
        }
    }
}

enum class Chip(val label: String) {
    RP2040("RP2040 (Pico / Pico W)"),
    RP2350("RP2350 (Pico 2 / Pico 2 W)"),
    UNKNOWN("unknown chip"),
}
