package com.picoflasher.app

/**
 * A supported board. [keywords] are token sequences (split on _ - space .) matched against
 * pico-sdk PICO_BOARD names, firmware file names and USB product strings.
 * [base] is the official board whose plain firmware is generally fine on this one (same pinout).
 */
data class Board(
    val id: String,
    val name: String,
    val chip: Chip,
    val keywords: List<String>,
    val base: String? = null,
    val usbVendorIds: Set<Int> = emptySet(),
    val bootButton: String = "BOOT",
) {
    override fun toString() = name
}

object Boards {
    private const val VID_ADAFRUIT = 0x239A
    private const val VID_SEEED = 0x2886
    private const val VID_SPARKFUN = 0x1B4F

    val all: List<Board> = listOf(
        // Official
        Board("pico", "Raspberry Pi Pico", Chip.RP2040, listOf("pico", "rpi_pico", "raspberry_pi_pico"), bootButton = "BOOTSEL"),
        Board("pico_w", "Raspberry Pi Pico W", Chip.RP2040, listOf("pico_w", "picow", "rpi_pico_w", "raspberry_pi_pico_w"), bootButton = "BOOTSEL"),
        Board("pico2", "Raspberry Pi Pico 2", Chip.RP2350, listOf("pico2", "pico_2", "rpi_pico2", "raspberry_pi_pico2"), bootButton = "BOOTSEL"),
        Board("pico2_w", "Raspberry Pi Pico 2 W", Chip.RP2350, listOf("pico2_w", "pico2w", "pico_2_w", "rpi_pico2_w", "raspberry_pi_pico2_w"), bootButton = "BOOTSEL"),
        // Compact & stamp-sized
        Board("xiao_rp2350", "Seeed Studio XIAO RP2350", Chip.RP2350, listOf("xiao_rp2350", "seeed_xiao_rp2350", "xiao"), usbVendorIds = setOf(VID_SEEED), bootButton = "B (BOOT)"),
        Board("xiao_rp2040", "Seeed Studio XIAO RP2040", Chip.RP2040, listOf("xiao_rp2040", "seeed_xiao_rp2040", "xiao"), usbVendorIds = setOf(VID_SEEED), bootButton = "B (BOOT)"),
        Board("rp2350_zero", "Waveshare RP2350-Zero", Chip.RP2350, listOf("rp2350_zero", "rp2350zero", "waveshare_rp2350_zero")),
        Board("rp2040_zero", "Waveshare RP2040-Zero", Chip.RP2040, listOf("rp2040_zero", "rp2040zero", "waveshare_rp2040_zero")),
        Board("tiny2350", "Pimoroni Tiny 2350", Chip.RP2350, listOf("tiny2350", "tiny_2350", "pimoroni_tiny2350")),
        Board("tiny2040", "Pimoroni Tiny 2040", Chip.RP2040, listOf("tiny2040", "tiny_2040", "pimoroni_tiny2040")),
        Board("qtpy_rp2040", "Adafruit QT Py RP2040", Chip.RP2040, listOf("qtpy_rp2040", "qt_py_rp2040", "adafruit_qtpy_rp2040", "qtpy", "qt_py"), usbVendorIds = setOf(VID_ADAFRUIT)),
        // Pro Micro & Feather
        Board("promicro_rp2350", "SparkFun Pro Micro - RP2350", Chip.RP2350, listOf("promicro_rp2350", "pro_micro_rp2350", "sparkfun_promicro_rp2350", "promicro", "pro_micro"), usbVendorIds = setOf(VID_SPARKFUN)),
        Board("promicro_rp2040", "SparkFun Pro Micro - RP2040", Chip.RP2040, listOf("promicro_rp2040", "pro_micro_rp2040", "sparkfun_promicro", "promicro", "pro_micro"), usbVendorIds = setOf(VID_SPARKFUN)),
        Board("feather_rp2350", "Adafruit Feather RP2350", Chip.RP2350, listOf("feather_rp2350", "adafruit_feather_rp2350", "feather"), usbVendorIds = setOf(VID_ADAFRUIT)),
        Board("feather_rp2040", "Adafruit Feather RP2040", Chip.RP2040, listOf("feather_rp2040", "adafruit_feather_rp2040", "feather"), usbVendorIds = setOf(VID_ADAFRUIT)),
        Board("thingplus_rp2350", "SparkFun Thing Plus - RP2350", Chip.RP2350, listOf("thingplus_rp2350", "thing_plus_rp2350", "sparkfun_thingplus_rp2350", "thingplus", "thing_plus"), usbVendorIds = setOf(VID_SPARKFUN)),
        Board("thingplus_rp2040", "SparkFun Thing Plus - RP2040", Chip.RP2040, listOf("thingplus_rp2040", "thing_plus_rp2040", "sparkfun_thingplus", "thingplus", "thing_plus"), usbVendorIds = setOf(VID_SPARKFUN)),
        // Drop-in Pico form factor
        Board("rp2350_plus", "Waveshare RP2350-Plus", Chip.RP2350, listOf("rp2350_plus", "waveshare_rp2350_plus"), base = "pico2"),
        Board("rp2040_plus", "Waveshare RP2040-Plus", Chip.RP2040, listOf("rp2040_plus", "waveshare_rp2040_plus"), base = "pico"),
        Board("pico_plus2", "Pimoroni Pico Plus 2", Chip.RP2350, listOf("pico_plus2", "pico_plus_2", "picoplus2", "pimoroni_pico_plus2", "pimoroni_pico_plus2_rp2350"), base = "pico2"),
        Board("picolipo", "Pimoroni Pico LiPo", Chip.RP2040, listOf("picolipo", "pico_lipo", "pimoroni_picolipo"), base = "pico"),
        // Clones
        Board("purple_rp2040", "Generic \"purple\" RP2040 USB-C board", Chip.RP2040, emptyList(), base = "pico"),
        Board("yd_rp2040", "YD-RP2040 (VCC-GND Studio)", Chip.RP2040, listOf("yd_rp2040", "ydrp2040", "vcc_gnd_yd_rp2040", "vccgnd_yd_rp2040"), base = "pico"),
        // Fallbacks
        Board("other_rp2040", "Other RP2040 board", Chip.RP2040, emptyList()),
        Board("other_rp2350", "Other RP2350 board", Chip.RP2350, emptyList()),
    )

    /** arduino-pico board ids (FQBN rp2040:rp2040:<id>) used by the cloud compile workflow. */
    private val arduinoIds = mapOf(
        "pico" to "rpipico", "pico_w" to "rpipicow", "pico2" to "rpipico2", "pico2_w" to "rpipico2w",
        "xiao_rp2350" to "seeed_xiao_rp2350", "xiao_rp2040" to "seeed_xiao_rp2040",
        "rp2350_zero" to "waveshare_rp2350_zero", "rp2040_zero" to "waveshare_rp2040_zero",
        "tiny2350" to "pimoroni_tiny2350", "tiny2040" to "pimoroni_tiny2040", "qtpy_rp2040" to "adafruit_qtpy",
        "promicro_rp2350" to "sparkfun_promicrorp2350", "promicro_rp2040" to "sparkfun_promicrorp2040",
        "feather_rp2350" to "adafruit_feather_rp2350_hstx", "feather_rp2040" to "adafruit_feather",
        "thingplus_rp2350" to "sparkfun_thingplusrp2350", "thingplus_rp2040" to "sparkfun_thingplusrp2040",
        "rp2350_plus" to "waveshare_rp2350_plus", "rp2040_plus" to "waveshare_rp2040_plus",
        "pico_plus2" to "pimoroni_pico_plus_2", "picolipo" to "rpipico", "purple_rp2040" to "rpipico",
        "yd_rp2040" to "vccgnd_yd_rp2040", "other_rp2040" to "generic", "other_rp2350" to "generic_rp2350",
    )

    fun arduinoId(board: Board): String = arduinoIds[board.id] ?: if (board.chip == Chip.RP2350) "generic_rp2350" else "generic"

    /** A file name that names [board], so the compatibility check recognises compiled firmware. */
    fun firmwareFileName(project: String, board: Board): String =
        "$project-${board.keywords.firstOrNull() ?: byId(board.base)?.keywords?.firstOrNull() ?: board.id}.uf2"

    fun byId(id: String?): Board? = all.firstOrNull { it.id == id }

    private fun tokens(text: String): List<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    /**
     * Finds the board named in [text] (a PICO_BOARD value, file name or USB product string).
     * The longest keyword match wins; [chip] (if known) rules out boards with the other chip.
     */
    fun match(text: String?, chip: Chip = Chip.UNKNOWN): Board? {
        if (text.isNullOrBlank()) return null
        val t = tokens(text)
        var best: Board? = null
        var bestLen = 0
        for (board in all) {
            if (chip != Chip.UNKNOWN && board.chip != chip) continue
            for (kw in board.keywords) {
                val k = tokens(kw)
                if (k.size > bestLen && containsRun(t, k)) {
                    best = board
                    bestLen = k.size
                }
            }
        }
        return best
    }

    /** Boards whose firmware typically reports this USB vendor ID. */
    fun byVendor(vendorId: Int, chip: Chip): List<Board> =
        all.filter { vendorId in it.usbVendorIds && (chip == Chip.UNKNOWN || it.chip == chip) }

    private fun containsRun(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (i in 0..haystack.size - needle.size) {
            if (haystack.subList(i, i + needle.size) == needle) return true
        }
        return false
    }

    /** Files that are meant for any board with the right chip. */
    fun isUniversal(fileName: String?): Boolean {
        val t = tokens(fileName ?: return false)
        return "nuke" in t || "flash_nuke" in t
    }
}
