package com.picoflasher.app

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Random-access view of a firmware image's memory (from a UF2 file or the Pico's flash). */
interface MemoryReader {
    /** Returns [len] bytes at [addr], or null if not available. */
    fun read(addr: Long, len: Int): ByteArray?
}

/**
 * pico-sdk "binary info": metadata embedded in firmware (what `picotool info` shows), including the
 * PICO_BOARD the firmware was built for. Firmware not built with pico-sdk (or with binary info turned off)
 * has none, so every field can be null.
 */
data class BinaryInfo(
    val programName: String?,
    val version: String?,
    val board: String?,
    val sdkVersion: String?,
    val buildDate: String?,
    val description: String?,
) {
    fun summary(): String = listOfNotNull(
        programName?.let { "program: $it" + (version?.let { v -> " $v" } ?: "") },
        board?.let { "board: $it" },
        sdkVersion?.let { "SDK $it" },
    ).joinToString(", ").ifEmpty { "no details" }

    companion object {
        private const val MARKER_START = 0x7188EBF2L
        private const val MARKER_END = 0xE71AA390L
        private const val TAG_RASPBERRY_PI = 0x5052 // 'R','P'
        private const val TYPE_ID_AND_STRING = 6

        private const val ID_PROGRAM_NAME = 0x02031C86L
        private const val ID_PROGRAM_VERSION = 0x11A9BC3AL
        private const val ID_BUILD_DATE = 0x9DA22254L
        private const val ID_DESCRIPTION = 0xB6A07C19L
        private const val ID_SDK_VERSION = 0x5360B3ABL
        private const val ID_PICO_BOARD = 0xB63CFFBBL

        /** Looks for binary info in an image that starts at [base] (0x10000000 for flash). */
        fun parse(mem: MemoryReader, base: Long): BinaryInfo? {
            val scanLen = 0x2000
            val head = mem.read(base, scanLen) ?: return null
            val hb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            var hdr = -1
            var i = 0
            while (i + 20 <= head.size) {
                if (u32(hb, i) == MARKER_START && u32(hb, i + 16) == MARKER_END) { hdr = i; break }
                i += 4
            }
            if (hdr < 0) return null
            val start = u32(hb, hdr + 4)
            val end = u32(hb, hdr + 8)
            val mapTable = u32(hb, hdr + 12)
            if (end <= start || end - start > 4 * 512) return null

            // Copy table: data that lives in flash but is addressed in RAM at runtime.
            val mappings = mutableListOf<Triple<Long, Long, Long>>()
            for (n in 0 until 10) {
                val row = mem.read(mapTable + n * 12L, 12) ?: break
                val rb = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN)
                val src = u32(rb, 0)
                if (src == 0L) break
                mappings += Triple(src, u32(rb, 4), u32(rb, 8))
            }
            fun map(addr: Long): Long {
                for ((src, dst, dstEnd) in mappings) if (addr in dst until dstEnd) return src + (addr - dst)
                return addr
            }
            fun readU32(addr: Long): Long? = mem.read(map(addr), 4)?.let { u32(ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN), 0) }
            fun readString(addr: Long): String? {
                val out = StringBuilder()
                var a = map(addr)
                while (out.length < 256) {
                    val chunk = mem.read(a, 16) ?: (mem.read(a, 1) ?: return out.toString().ifEmpty { null })
                    for (b in chunk) {
                        if (b.toInt() == 0) return out.toString()
                        out.append((b.toInt() and 0xFF).toChar())
                    }
                    a += chunk.size
                }
                return out.toString()
            }

            val strings = mutableMapOf<Long, String>()
            var p = start
            while (p < end) {
                val entry = readU32(p)
                p += 4
                if (entry == null) continue
                val core = mem.read(map(entry), 12) ?: continue
                val cb = ByteBuffer.wrap(core).order(ByteOrder.LITTLE_ENDIAN)
                val type = cb.getShort(0).toInt() and 0xFFFF
                val tag = cb.getShort(2).toInt() and 0xFFFF
                if (type != TYPE_ID_AND_STRING || tag != TAG_RASPBERRY_PI) continue
                val id = u32(cb, 4)
                if (id in strings) continue
                readString(u32(cb, 8))?.takeIf { it.isNotBlank() }?.let { strings[id] = it }
            }
            if (strings.isEmpty()) return null
            return BinaryInfo(
                programName = strings[ID_PROGRAM_NAME],
                version = strings[ID_PROGRAM_VERSION],
                board = strings[ID_PICO_BOARD],
                sdkVersion = strings[ID_SDK_VERSION],
                buildDate = strings[ID_BUILD_DATE],
                description = strings[ID_DESCRIPTION],
            )
        }

        private fun u32(b: ByteBuffer, off: Int): Long = b.getInt(off).toLong() and 0xFFFFFFFFL
    }
}
