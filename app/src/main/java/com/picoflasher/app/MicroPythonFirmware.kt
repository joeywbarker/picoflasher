package com.picoflasher.app

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Finds and downloads the latest official MicroPython .uf2 for a board from micropython.org. */
object MicroPythonFirmware {
    private const val SITE = "https://micropython.org"

    /** Our board id -> MicroPython board ids to try, best first. The chip's generic build is always tried last. */
    private val ids = mapOf(
        "pico" to listOf("RPI_PICO"),
        "pico_w" to listOf("RPI_PICO_W"),
        "pico2" to listOf("RPI_PICO2"),
        "pico2_w" to listOf("RPI_PICO2_W"),
        "xiao_rp2040" to listOf("SEEED_XIAO_RP2040"),
        "xiao_rp2350" to listOf("SEEED_XIAO_RP2350"),
        "rp2040_zero" to listOf("WAVESHARE_RP2040_ZERO"),
        "rp2350_zero" to listOf("WAVESHARE_RP2350_ZERO"),
        "tiny2040" to listOf("PIMORONI_TINY2040"),
        "tiny2350" to listOf("PIMORONI_TINY2350"),
        "picolipo" to listOf("PIMORONI_PICOLIPO_16MB", "PIMORONI_PICOLIPO_4MB"),
        "pico_plus2" to listOf("PIMORONI_PICO_PLUS2"),
        "qtpy_rp2040" to listOf("ADAFRUIT_QTPY_RP2040"),
        "feather_rp2040" to listOf("ADAFRUIT_FEATHER_RP2040"),
        "feather_rp2350" to listOf("ADAFRUIT_FEATHER_RP2350"),
        "promicro_rp2040" to listOf("SPARKFUN_PROMICRO"),
        "promicro_rp2350" to listOf("SPARKFUN_PROMICRO_RP2350"),
        "thingplus_rp2040" to listOf("SPARKFUN_THINGPLUS"),
        "thingplus_rp2350" to listOf("SPARKFUN_THINGPLUS_RP2350"),
    )

    fun candidates(board: Board?, chip: Chip): List<String> {
        val generic = if ((board?.chip ?: chip) == Chip.RP2350) "RPI_PICO2" else "RPI_PICO"
        return ((board?.let { ids[it.id] } ?: emptyList()) + generic).distinct()
    }

    /** Downloads into [dir]; returns the file. [status] gets short progress lines. */
    fun download(board: Board?, chip: Chip, dir: File, status: (String) -> Unit): File {
        var lastError: Exception? = null
        for (id in candidates(board, chip)) {
            try {
                status("Looking up MicroPython for $id…")
                val page = get("$SITE/download/$id/").toString(Charsets.UTF_8)
                val path = Regex("""/resources/firmware/${Regex.escape(id)}-\d{8}-v[0-9][0-9.]*\.uf2""")
                    .find(page)?.value ?: throw IllegalStateException("No release found for $id")
                val name = path.substringAfterLast('/')
                val file = File(dir, name)
                if (!file.exists() || file.length() == 0L) {
                    status("Downloading $name…")
                    val tmp = File(dir, "$name.part")
                    tmp.writeBytes(get(SITE + path))
                    tmp.renameTo(file)
                }
                return file
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("Could not download MicroPython (${lastError?.message}). Check the phone's internet connection.")
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "PicoFlasher")
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode} for $url")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
