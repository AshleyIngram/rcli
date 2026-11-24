package rcli.play

/**
 * A character cell plus optional 24-bit colors. A negative color means "leave the terminal default".
 */
class CellGrid(
    val columns: Int,
    val rows: Int,
) {
    class Cell(
        var ch: Char = ' ',
        var fg: Int = DEFAULT,
        var bg: Int = DEFAULT,
        var reverse: Boolean = false,
    )

    private val cells = Array(rows) { Array(columns) { Cell() } }

    fun clear() {
        for (row in cells) {
            for (cell in row) {
                cell.ch = ' '
                cell.fg = DEFAULT
                cell.bg = DEFAULT
                cell.reverse = false
            }
        }
    }

    fun put(column: Int, row: Int, ch: Char, fg: Int) {
        val cell = at(column, row) ?: return
        if (ch == ' ' && cell.ch != ' ') {
            return
        }
        cell.ch = if (ch == '\u0000') ' ' else ch
        if (fg != DEFAULT) {
            cell.fg = fg
        }
    }

    fun fill(column: Int, row: Int, bg: Int) {
        val cell = at(column, row) ?: return
        cell.bg = bg
    }

    fun reverse(column: Int, row: Int) {
        at(column, row)?.reverse = true
    }

    fun plain(): String = buildString {
        for (row in 0 until rows) {
            val line = cells[row].joinToString("") { it.ch.toString() }.trimEnd()
            if (row > 0) append('\n')
            append(line)
        }
    }.trimEnd()

    fun ansi(): String = buildString {
        for (row in 0 until rows) {
            if (row > 0) append('\n')
            var lastFg = Int.MIN_VALUE
            var lastBg = Int.MIN_VALUE
            var lastReverse = false
            append(RESET)
            for (cell in cells[row]) {
                if (cell.reverse != lastReverse || cell.fg != lastFg || cell.bg != lastBg) {
                    append(RESET)
                    if (cell.reverse) append(REVERSE)
                    if (cell.fg != DEFAULT) append(fg(cell.fg))
                    if (cell.bg != DEFAULT) append(bg(cell.bg))
                    lastFg = cell.fg
                    lastBg = cell.bg
                    lastReverse = cell.reverse
                }
                append(if (cell.ch.code < 32) ' ' else cell.ch)
            }
            append(RESET)
        }
    }

    private fun at(column: Int, row: Int): Cell? {
        if (column !in 0 until columns || row !in 0 until rows) return null
        return cells[row][column]
    }

    companion object {
        const val DEFAULT: Int = -1
        private const val RESET = "\u001B[0m"
        private const val REVERSE = "\u001B[7m"

        private fun fg(color: Int) = "\u001B[38;2;${red(color)};${green(color)};${blue(color)}m"
        private fun bg(color: Int) = "\u001B[48;2;${red(color)};${green(color)};${blue(color)}m"
        private fun red(color: Int) = (color shr 16) and 0xFF
        private fun green(color: Int) = (color shr 8) and 0xFF
        private fun blue(color: Int) = color and 0xFF
    }
}
