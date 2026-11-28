package com.picoflasher.app

/** Result of checking a firmware file against the board the user is flashing. */
data class Compatibility(val level: Level, val title: String, val detail: String) {
    enum class Level { OK, NOTE, WARN, DANGER }

    val needsConfirm get() = level == Level.WARN || level == Level.DANGER

    companion object {
        /** Works out which board a firmware file was built for, and how we know. */
        fun fileBoard(uf2: Uf2File, fileName: String?): Pair<Board, String>? {
            uf2.binaryInfo?.board?.let { b -> Boards.match(b, uf2.chip)?.let { return it to "embedded board name \"$b\"" } }
            Boards.match(fileName, uf2.chip)?.let { return it to "file name" }
            return null
        }

        fun check(uf2: Uf2File, fileName: String?, target: Board?, deviceChip: Chip): Compatibility {
            val chip = if (deviceChip != Chip.UNKNOWN) deviceChip else target?.chip ?: Chip.UNKNOWN
            uf2.compatibilityWarning(chip)?.let {
                return Compatibility(Level.DANGER, "Wrong chip", it)
            }
            if (target != null && deviceChip != Chip.UNKNOWN && target.chip != deviceChip) {
                return Compatibility(Level.WARN, "Board doesn't match device",
                    "You picked ${target.name} (${target.chip.label}), but the connected device is an ${deviceChip.label}.")
            }
            if (Boards.isUniversal(fileName)) {
                return Compatibility(Level.OK, "Works on any board", "This utility file isn't tied to one board.")
            }
            if (target == null) {
                return Compatibility(Level.WARN, "Pick your board", "Choose which board you're flashing so the file can be checked.")
            }
            val found = fileBoard(uf2, fileName)
            if (found == null) {
                val embedded = uf2.binaryInfo?.board
                val why = if (embedded != null) "It says it's for \"$embedded\", which isn't in the board list."
                    else "It has no board name inside it and the file name doesn't name a board."
                return Compatibility(Level.WARN, "Unknown board", "$why Make sure it was built for ${target.name}.")
            }
            val (board, how) = found
            return when {
                board.id == target.id ->
                    Compatibility(Level.OK, "Built for ${target.name}", "Matched by $how.")
                target.base == board.id ->
                    Compatibility(Level.NOTE, "Built for ${board.name}",
                        "${target.name} uses the same pinout, so this usually works. Board-specific extras (battery, LEDs, extra flash) may not. Matched by $how.")
                else ->
                    Compatibility(Level.WARN, "Built for a different board",
                        "This file is for ${board.name}, but you're flashing ${target.name}. Pins, LEDs or wireless may not work. Matched by $how.")
            }
        }
    }
}
