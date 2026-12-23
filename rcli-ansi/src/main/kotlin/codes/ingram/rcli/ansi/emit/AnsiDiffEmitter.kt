package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellChange
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.UnderlineStyle
import kotlin.math.abs

/**
 * Emits minimal ANSI VT100/xterm wire escape sequences for full frames and incremental diffs of
 * [CellGridSnapshot] instances.
 *
 * Combines delta SGR changes into one `CSI ... m` sequence per transition (with SGR `22` bold/dim
 * coupling and concise `CSI 0 m` reset), skips adjacent cursor moves and wide-character
 * continuations, sanitizes ISO control characters in cell graphemes, and supports both absolute
 * `CUP` (`[originCol], [originRow]`) and relative [inlineMode] cursor kinematics (parking at
 * `(rows - 1, 0)` after every non-empty inline frame). [originRow] applies only in absolute `CUP`
 * mode (`inlineMode = false`) and is ignored when `inlineMode = true`, while [originCol] applies in
 * both modes.
 */
class AnsiDiffEmitter(
  val ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
  val originCol: Int = 0,
  val originRow: Int = 0,
  val inlineMode: Boolean = false,
  val extendedUnderlines: Boolean = true,
) {
  init {
    require(originCol >= 0) { "originCol must be >= 0, was $originCol" }
    require(originRow >= 0) { "originRow must be >= 0, was $originRow" }
  }

  /** Emits the complete ANSI wire stream for every visible cell in [snapshot]. */
  fun emitFull(snapshot: CellGridSnapshot): String {
    if (snapshot.columns == 0 || snapshot.rows == 0) return ""
    val writer = FrameWriter(snapshot.columns, snapshot.rows, isDiff = false)
    for (row in 0 until snapshot.rows) {
      if (inlineMode && row > 0) writer.newInlineRow(row)
      for (col in 0 until snapshot.columns) {
        val cell = snapshot[col, row]
        if (cell.isContinuation && hasWideLeader(snapshot, col, row)) continue
        writer.emitCell(col, row, cell)
      }
    }
    return writer.finish()
  }

  /**
   * Emits the minimal ANSI delta transforming [previous] into [current].
   *
   * Returns `""` when [current] is empty or no wire-visible cell changed; delegates to [emitFull]
   * when [previous] is `null` or has different dimensions.
   */
  fun emitDiff(previous: CellGridSnapshot?, current: CellGridSnapshot): String {
    if (current.columns == 0 || current.rows == 0) return ""
    if (previous == null || previous.columns != current.columns || previous.rows != current.rows) {
      return emitFull(current)
    }
    val changes = current.diffFrom(previous)
    if (changes.isEmpty()) return ""

    val writer = FrameWriter(current.columns, current.rows, isDiff = true)
    for (change in changes) emitDiffChange(writer, previous, current, change)
    return if (writer.emittedAny) writer.finish() else ""
  }

  private fun emitDiffChange(
    writer: FrameWriter,
    prev: CellGridSnapshot,
    curr: CellGridSnapshot,
    change: CellChange,
  ) {
    val (col, row, cell) = change
    if (cell.isContinuation && hasWideLeader(curr, col, row)) {
      val lc = col - 1
      val unchanged =
        prev[col, row].isContinuation &&
          targetSgr(prev[col, row]) == targetSgr(cell) &&
          isWireEquivalent(prev[lc, row], curr[lc, row], lc, curr.columns)
      if (!writer.alreadyCovered(row, col) && !unchanged) writer.emitCell(lc, row, curr[lc, row])
      return
    }
    if (writer.alreadyCovered(row, col)) return
    if (!cell.isContinuation && isWireEquivalent(prev[col, row], cell, col, curr.columns)) return
    writer.emitCell(col, row, cell)
  }

  private fun isWireEquivalent(prev: Cell, curr: Cell, col: Int, cols: Int): Boolean =
    !prev.isContinuation &&
      !curr.isContinuation &&
      effectiveWidth(prev, col, cols) == effectiveWidth(curr, col, cols) &&
      resolvedText(prev, col, cols) == resolvedText(curr, col, cols) &&
      targetSgr(prev) == targetSgr(curr)

  private fun targetSgr(cell: Cell): SgrState {
    val a = cell.attrs
    val underline =
      if (!extendedUnderlines && a.underlineStyle != UnderlineStyle.NONE) UnderlineStyle.SINGLE
      else a.underlineStyle
    return SgrState(
      fg = AnsiColorQuantizer.quantize(cell.fg, ansiLevel),
      bg = AnsiColorQuantizer.quantize(cell.bg, ansiLevel),
      bold = a.bold,
      dim = a.dim,
      italic = a.italic,
      underline = underline,
      strikethrough = a.strikethrough,
      reverse = a.reverse,
    )
  }

  private inner class FrameWriter(private val cols: Int, private val rows: Int, isDiff: Boolean) {
    private val sb = StringBuilder()
    private var curRow: Int = if (inlineMode) (if (isDiff) rows - 1 else 0) else -1
    private var curCol: Long = if (inlineMode) 0L else -1L
    private var activeSgr: SgrState = DEFAULT_SGR
    private var lastRow: Int = -1
    private var lastEndCol: Int = -1
    var emittedAny: Boolean = false
      private set

    fun alreadyCovered(row: Int, col: Int): Boolean = lastRow == row && lastEndCol > col

    fun newInlineRow(row: Int) {
      if (activeSgr != DEFAULT_SGR) {
        sb.append(SGR_RESET)
        activeSgr = DEFAULT_SGR
      }
      sb.append("\r\n")
      curRow = row
      curCol = 0L
    }

    fun emitCell(col: Int, row: Int, cell: Cell) {
      moveCursorTo(row, originCol.toLong() + col.toLong())
      applySgr(targetSgr(cell))
      val width = effectiveWidth(cell, col, cols)
      sb.append(resolvedText(cell, col, cols))
      curCol += width.toLong()
      lastRow = row
      lastEndCol = col + width
      emittedAny = true
    }

    fun finish(): String {
      if (activeSgr != DEFAULT_SGR) sb.append(SGR_RESET)
      if (inlineMode) {
        if (curRow < rows - 1) sb.append("$CSI${rows - 1 - curRow}B")
        if (curCol > 0L) sb.append('\r')
      }
      return sb.toString()
    }

    private fun moveCursorTo(targetRow: Int, targetCol: Long) {
      if (!inlineMode) {
        if (curRow != targetRow || curCol != targetCol) {
          sb.append("$CSI${originRow.toLong() + targetRow + 1L};${targetCol + 1L}H")
          curRow = targetRow
          curCol = targetCol
        }
        return
      }
      if (targetRow != curRow) {
        val dir = if (targetRow < curRow) 'A' else 'B'
        sb.append("$CSI${abs(targetRow - curRow)}$dir")
        curRow = targetRow
      }
      if (targetCol != curCol) {
        moveInlineHorizontal(targetCol)
        curCol = targetCol
      }
    }

    private fun moveInlineHorizontal(targetCol: Long) {
      val atRightEdge = curCol >= originCol.toLong() + cols.toLong()
      val move =
        when {
          targetCol == 0L -> "\r"
          atRightEdge -> "\r$CSI${targetCol}C"
          targetCol > curCol -> "$CSI${targetCol - curCol}C"
          else -> {
            val back = curCol - targetCol
            if (back.toString().length <= 1 + targetCol.toString().length) "$CSI${back}D"
            else "\r$CSI${targetCol}C"
          }
        }
      sb.append(move)
    }

    private fun applySgr(target: SgrState) {
      if (activeSgr == target) return
      if (target == DEFAULT_SGR) sb.append(SGR_RESET) else appendSgrDelta(sb, activeSgr, target)
      activeSgr = target
    }
  }
}

private const val CSI = "\u001b["
private const val SGR_RESET = "\u001b[0m"
private val DEFAULT_SGR = SgrState()

private data class SgrState(
  val fg: QuantizedColor = QuantizedColor.Default,
  val bg: QuantizedColor = QuantizedColor.Default,
  val bold: Boolean = false,
  val dim: Boolean = false,
  val italic: Boolean = false,
  val underline: UnderlineStyle = UnderlineStyle.NONE,
  val strikethrough: Boolean = false,
  val reverse: Boolean = false,
)

private fun appendSgrDelta(sb: StringBuilder, cur: SgrState, target: SgrState) {
  sb.append(CSI)
  var first = true
  fun sep() {
    if (first) first = false else sb.append(';')
  }
  fun param(code: String) {
    sep()
    sb.append(code)
  }
  appendBoldDimDelta(cur, target, ::param)
  appendAttrFlagsDelta(cur, target, ::param)
  if (cur.fg != target.fg) {
    sep()
    AnsiColorQuantizer.appendFgSgr(sb, target.fg)
  }
  if (cur.bg != target.bg) {
    sep()
    AnsiColorQuantizer.appendBgSgr(sb, target.bg)
  }
  sb.append('m')
}

private inline fun appendBoldDimDelta(cur: SgrState, target: SgrState, param: (String) -> Unit) {
  val boldOff = cur.bold && !target.bold
  val dimOff = cur.dim && !target.dim
  if (boldOff || dimOff) {
    param("22")
    if (target.bold) param("1")
    if (target.dim) param("2")
  } else {
    if (!cur.bold && target.bold) param("1")
    if (!cur.dim && target.dim) param("2")
  }
}

private inline fun appendAttrFlagsDelta(cur: SgrState, target: SgrState, param: (String) -> Unit) {
  if (cur.italic != target.italic) param(if (target.italic) "3" else "23")
  if (cur.underline != target.underline) param(underlineSgrParam(target.underline))
  if (cur.reverse != target.reverse) param(if (target.reverse) "7" else "27")
  if (cur.strikethrough != target.strikethrough) param(if (target.strikethrough) "9" else "29")
}

private fun underlineSgrParam(style: UnderlineStyle): String =
  when (style) {
    UnderlineStyle.NONE -> "24"
    UnderlineStyle.SINGLE -> "4"
    UnderlineStyle.DOUBLE -> "4:2"
    UnderlineStyle.CURLY -> "4:3"
    UnderlineStyle.DOTTED -> "4:4"
    UnderlineStyle.DASHED -> "4:5"
  }

private fun hasWideLeader(snapshot: CellGridSnapshot, col: Int, row: Int): Boolean =
  col > 0 && snapshot[col - 1, row].let { !it.isContinuation && it.displayWidth == 2 }

private fun isFallbackSpace(cell: Cell, col: Int, cols: Int): Boolean =
  cell.isContinuation || (cell.displayWidth == 2 && col + 1 >= cols)

private fun effectiveWidth(cell: Cell, col: Int, cols: Int): Int =
  if (isFallbackSpace(cell, col, cols)) 1 else cell.displayWidth

private fun resolvedText(cell: Cell, col: Int, cols: Int): String =
  if (isFallbackSpace(cell, col, cols)) " " else sanitizeGrapheme(cell.grapheme, cell.displayWidth)

private fun sanitizeGrapheme(grapheme: String, displayWidth: Int): String {
  var i = 0
  while (i < grapheme.length) {
    val cp = grapheme.codePointAt(i)
    if (Character.isISOControl(cp)) return if (displayWidth == 2) "  " else " "
    i += Character.charCount(cp)
  }
  return grapheme
}
