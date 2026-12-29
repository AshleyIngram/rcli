package codes.ingram.rcli.kitty

import codes.ingram.rcli.ansi.emit.AnsiColorQuantizer
import codes.ingram.rcli.ansi.emit.AnsiDiffEmitter
import codes.ingram.rcli.ansi.emit.QuantizedColor
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.UnderlineStyle
import codes.ingram.rcli.kitty.protocol.KittyGraphicsEncoder
import codes.ingram.rcli.kitty.protocol.KittyTextSizingEncoder
import codes.ingram.rcli.kitty.protocol.TextSizeSpec
import kotlin.math.abs

/** Configuration for [KittyFrameEmitter]. */
data class KittyFrameEmitterConfig(
  val ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
  val originCol: Int = 0,
  val originRow: Int = 0,
  val inlineMode: Boolean = false,
  val extendedUnderlines: Boolean = true,
  val synchronizedOutput: Boolean = true,
  val variableTextSizing: Boolean = true,
  val allowFractionalTextSizing: Boolean = true,
) {
  init {
    require(originCol >= 0) { "originCol must be >= 0, was $originCol" }
    require(originRow >= 0) { "originRow must be >= 0, was $originRow" }
  }
}

/**
 * Kitty Hybrid [TerminalFrameEmitter] integrating ANSI/OSC 66 cell diff emission, Kitty Graphics
 * Protocol (`APC G`) layer diffing via [KittyGraphicsEncoder], explicit cursor positioning, and
 * Mode 2026 synchronized output framing (`CSI ? 2026 h` / `CSI ? 2026 l`).
 */
class KittyFrameEmitter(
  val config: KittyFrameEmitterConfig = KittyFrameEmitterConfig(),
  private val graphicsEncoder: KittyGraphicsEncoder = KittyGraphicsEncoder(),
) : TerminalFrameEmitter {
  constructor(
    ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
    originCol: Int = 0,
    originRow: Int = 0,
    inlineMode: Boolean = false,
    synchronizedOutput: Boolean = true,
    variableTextSizing: Boolean = true,
    graphicsEncoder: KittyGraphicsEncoder = KittyGraphicsEncoder(),
  ) : this(
    KittyFrameEmitterConfig(
      ansiLevel = ansiLevel,
      originCol = originCol,
      originRow = originRow,
      inlineMode = inlineMode,
      synchronizedOutput = synchronizedOutput,
      variableTextSizing = variableTextSizing,
    ),
    graphicsEncoder,
  )

  private val ansiEmitter =
    AnsiDiffEmitter(
      config.ansiLevel,
      config.originCol,
      config.originRow,
      config.inlineMode,
      config.extendedUnderlines,
    )

  override fun emitFull(frame: TerminalFrame): String {
    val cellSeq = emitFullCells(frame.grid)
    val graphicsSeq =
      graphicsEncoder.encodeFullLayers(
        frame.graphicsLayers,
        offsetCol = config.originCol,
        offsetRow = if (config.inlineMode) 0 else config.originRow,
        clearExisting = true,
      )
    val cursorSeq = emitCursor(null, frame, isFull = true, hasBody = true)
    return assembleFrame(cellSeq, graphicsSeq, cursorSeq)
  }

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String {
    if (
      previous == null ||
        previous.grid.columns != current.grid.columns ||
        previous.grid.rows != current.grid.rows
    ) {
      return emitFull(current)
    }
    val cellSeq = emitDiffCells(previous.grid, current.grid)
    val graphicsSeq =
      graphicsEncoder.encodeLayerDiff(
        current.graphicsLayers,
        offsetCol = config.originCol,
        offsetRow = if (config.inlineMode) 0 else config.originRow,
      )
    val hasBody = cellSeq.isNotEmpty() || graphicsSeq.isNotEmpty()
    val cursorSeq = emitCursor(previous, current, isFull = false, hasBody = hasBody)
    return assembleFrame(cellSeq, graphicsSeq, cursorSeq)
  }

  /** Clears cached and active Kitty image placements and returns the wire cleanup sequence. */
  fun reset(): String = graphicsEncoder.reset()

  private fun assembleFrame(cellSeq: String, graphicsSeq: String, cursorSeq: String): String {
    val body =
      if (config.inlineMode) {
        if (graphicsSeq.isEmpty()) cellSeq else "$cellSeq$DECSC$graphicsSeq$DECRC"
      } else {
        "$graphicsSeq$cellSeq$cursorSeq"
      }
    if (body.isEmpty()) return ""
    return if (config.synchronizedOutput) "$BSU$body$ESU" else body
  }

  private fun emitCursor(
    previous: TerminalFrame?,
    current: TerminalFrame,
    isFull: Boolean,
    hasBody: Boolean,
  ): String {
    if (config.inlineMode) return ""
    val cursor = current.cursor
    if (cursor == null) {
      return if (!isFull && previous?.cursor?.visible == false) CURSOR_SHOW else ""
    }
    if (!isFull && !hasBody && previous?.cursor == cursor) return ""
    if (!cursor.visible) return CURSOR_HIDE
    val row1 =
      config.originRow.toLong() + cursor.row.coerceIn(0, maxOf(0, current.grid.rows - 1)) + 1L
    val col1 =
      config.originCol.toLong() + cursor.col.coerceIn(0, maxOf(0, current.grid.columns - 1)) + 1L
    return "$CSI$row1;${col1}H$CURSOR_SHOW"
  }

  private fun emitFullCells(snapshot: CellGridSnapshot): String {
    if (!config.variableTextSizing) return ansiEmitter.emitFull(snapshot)
    val covered = buildScaledFootprintOrNull(snapshot) ?: return ansiEmitter.emitFull(snapshot)
    val writer = Osc66CellWriter(snapshot.columns, snapshot.rows, isDiff = false)
    for (row in 0 until snapshot.rows) {
      if (config.inlineMode && row > 0) writer.newInlineRow(row)
      emitFullRow(writer, snapshot, covered, row)
    }
    return writer.finish()
  }

  private fun emitFullRow(
    writer: Osc66CellWriter,
    snapshot: CellGridSnapshot,
    covered: BooleanArray,
    row: Int,
  ) {
    val rowOffset = row * snapshot.columns
    for (col in 0 until snapshot.columns) {
      val cell = snapshot[col, row]
      val skip =
        (cell.isContinuation && hasWideLeader(snapshot, col, row)) ||
          (covered[rowOffset + col] && cell == Cell.EMPTY)
      if (!skip) writer.emitCell(col, row, cell)
    }
  }

  private fun emitDiffCells(previous: CellGridSnapshot, current: CellGridSnapshot): String {
    if (!config.variableTextSizing) return ansiEmitter.emitDiff(previous, current)
    val prevCovered = buildScaledFootprintOrNull(previous)
    val currCovered = buildScaledFootprintOrNull(current)
    if (prevCovered == null && currCovered == null) return ansiEmitter.emitDiff(previous, current)
    if (current.columns == 0 || current.rows == 0) return ""
    val writer = Osc66CellWriter(current.columns, current.rows, isDiff = true)
    for (row in 0 until current.rows) {
      for (col in 0 until current.columns) {
        emitOsc66DiffCell(writer, previous, current, prevCovered, currCovered, col, row)
      }
    }
    return if (writer.emittedAny) writer.finish() else ""
  }

  private fun emitOsc66DiffCell(
    writer: Osc66CellWriter,
    prev: CellGridSnapshot,
    curr: CellGridSnapshot,
    prevCovered: BooleanArray?,
    currCovered: BooleanArray?,
    col: Int,
    row: Int,
  ) {
    val cols = curr.columns
    val idx = row * cols + col
    val currCell = curr[col, row]
    if (isCoveredEmpty(currCovered, idx, currCell)) return
    val prevCell = prev[col, row]
    if (currCell.isContinuation && hasWideLeader(curr, col, row)) {
      val lc = col - 1
      val unchanged =
        prevCell.isContinuation &&
          cellSgr(prevCell) == cellSgr(currCell) &&
          isWireEquivalent(prev[lc, row], curr[lc, row], lc, cols)
      if (!writer.alreadyCovered(row, col) && !unchanged) writer.emitCell(lc, row, curr[lc, row])
      return
    }
    if (writer.alreadyCovered(row, col)) return
    if (
      isCoveredEmpty(prevCovered, idx, prevCell) ||
        !isWireEquivalent(prevCell, currCell, col, cols) ||
        scaledFootprintCleared(col, row, prev, curr)
    ) {
      writer.emitCell(col, row, currCell)
    }
  }

  private fun isCoveredEmpty(covered: BooleanArray?, idx: Int, cell: Cell): Boolean =
    covered != null && covered[idx] && cell == Cell.EMPTY

  private fun scaledFootprintCleared(
    col: Int,
    row: Int,
    prev: CellGridSnapshot,
    curr: CellGridSnapshot,
  ): Boolean {
    val cell = curr[col, row]
    val spec = quantizeCell(cell)
    if (spec.isDefault) return false
    val endCol = minOf(curr.columns, col + effectiveWidth(cell, col, curr.columns) * spec.scale)
    val endRow = minOf(curr.rows, row + spec.scale)
    for (r in row until endRow) {
      for (c in col until endCol) {
        val isOther = c != col || r != row
        if (isOther && prev[c, r] != Cell.EMPTY && curr[c, r] == Cell.EMPTY) return true
      }
    }
    return false
  }

  private fun buildScaledFootprintOrNull(snapshot: CellGridSnapshot): BooleanArray? {
    val cols = snapshot.columns
    val rows = snapshot.rows
    var covered: BooleanArray? = null
    for (row in 0 until rows) {
      for (col in 0 until cols) {
        val cell = snapshot[col, row]
        val spec = quantizeCell(cell)
        if (!spec.isDefault) {
          val mask = covered ?: BooleanArray(cols * rows).also { covered = it }
          markFootprint(
            mask,
            cols,
            rows,
            col,
            row,
            effectiveWidth(cell, col, cols) * spec.scale,
            spec.scale,
          )
        }
      }
    }
    return covered
  }

  private fun markFootprint(
    covered: BooleanArray,
    cols: Int,
    rows: Int,
    anchorCol: Int,
    anchorRow: Int,
    spanCols: Int,
    scale: Int,
  ) {
    val endCol = minOf(cols, anchorCol + spanCols)
    val endRow = minOf(rows, anchorRow + scale)
    for (r in anchorRow until endRow) {
      val rowOffset = r * cols
      for (c in anchorCol until endCol) {
        if (c != anchorCol || r != anchorRow) covered[rowOffset + c] = true
      }
    }
  }

  private fun quantizeCell(cell: Cell): TextSizeSpec =
    if (cell.isContinuation || cell.textScale.isNormal) TextSizeSpec.NORMAL
    else KittyTextSizingEncoder.quantize(cell.textScale, config.allowFractionalTextSizing)

  private fun isWireEquivalent(prev: Cell, curr: Cell, col: Int, cols: Int): Boolean =
    !prev.isContinuation &&
      !curr.isContinuation &&
      effectiveWidth(prev, col, cols) == effectiveWidth(curr, col, cols) &&
      resolvedText(prev, col, cols) == resolvedText(curr, col, cols) &&
      cellSgr(prev) == cellSgr(curr) &&
      quantizeCell(prev) == quantizeCell(curr)

  private fun cellSgr(cell: Cell): String =
    formatCellSgr(cell, config.ansiLevel, config.extendedUnderlines)

  private inner class Osc66CellWriter(
    private val cols: Int,
    private val rows: Int,
    isDiff: Boolean,
  ) {
    private val sb = StringBuilder()
    private var curRow: Int = if (config.inlineMode) (if (isDiff) rows - 1 else 0) else -1
    private var curCol: Long = if (config.inlineMode) 0L else -1L
    private var activeSgr: String = SGR_RESET
    private var lastRow: Int = -1
    private var lastEndCol: Int = -1
    var emittedAny: Boolean = false
      private set

    fun alreadyCovered(row: Int, col: Int): Boolean = lastRow == row && lastEndCol > col

    fun newInlineRow(row: Int) {
      if (activeSgr != SGR_RESET) {
        sb.append(SGR_RESET)
        activeSgr = SGR_RESET
      }
      sb.append("\r\n")
      curRow = row
      curCol = 0L
    }

    fun emitCell(col: Int, row: Int, cell: Cell) {
      moveCursorTo(row, config.originCol.toLong() + col.toLong())
      val sgr = cellSgr(cell)
      if (activeSgr != sgr) {
        sb.append(sgr)
        activeSgr = sgr
      }
      val width = effectiveWidth(cell, col, cols)
      val text = resolvedText(cell, col, cols)
      val spec = quantizeCell(cell)
      if (!spec.isDefault) {
        sb.append(KittyTextSizingEncoder.encode(text, spec))
        curCol = if (config.inlineMode) curCol + width.toLong() * spec.scale.toLong() else -1L
      } else {
        sb.append(text)
        curCol += width.toLong()
      }
      lastRow = row
      lastEndCol = col + width
      emittedAny = true
    }

    fun finish(): String {
      if (activeSgr != SGR_RESET) sb.append(SGR_RESET)
      if (config.inlineMode) {
        if (curRow < rows - 1) sb.append("$CSI${rows - 1 - curRow}B")
        if (curCol > 0L) sb.append('\r')
      }
      return sb.toString()
    }

    private fun moveCursorTo(targetRow: Int, targetCol: Long) {
      if (!config.inlineMode) {
        if (curRow != targetRow || curCol != targetCol) {
          sb.append("$CSI${config.originRow.toLong() + targetRow + 1L};${targetCol + 1L}H")
          curRow = targetRow
          curCol = targetCol
        }
        return
      }
      if (targetRow != curRow) {
        sb.append("$CSI${abs(targetRow - curRow)}${if (targetRow < curRow) 'A' else 'B'}")
        curRow = targetRow
      }
      if (targetCol != curCol) {
        val atEdge = curCol >= config.originCol.toLong() + cols.toLong()
        sb.append(
          when {
            targetCol == 0L -> "\r"
            atEdge -> "\r$CSI${targetCol}C"
            targetCol > curCol -> "$CSI${targetCol - curCol}C"
            else -> "$CSI${curCol - targetCol}D"
          },
        )
        curCol = targetCol
      }
    }
  }

  companion object {
    private const val CSI: String = "\u001b["
    private const val SGR_RESET: String = "\u001b[0m"
    private const val BSU: String = "\u001b[?2026h"
    private const val ESU: String = "\u001b[?2026l"
    private const val CURSOR_SHOW: String = "\u001b[?25h"
    private const val CURSOR_HIDE: String = "\u001b[?25l"
    private const val DECSC: String = "\u001b7"
    private const val DECRC: String = "\u001b8"
  }
}

private fun formatCellSgr(cell: Cell, level: AnsiLevel, extendedUnderlines: Boolean): String {
  val fg = AnsiColorQuantizer.quantize(cell.fg, level)
  val bg = AnsiColorQuantizer.quantize(cell.bg, level)
  val a = cell.attrs
  val underline =
    if (!extendedUnderlines && a.underlineStyle != UnderlineStyle.NONE) UnderlineStyle.SINGLE
    else a.underlineStyle
  return buildString {
    append("\u001b[0")
    if (a.bold) append(";1")
    if (a.dim) append(";2")
    if (a.italic) append(";3")
    if (underline != UnderlineStyle.NONE) append(';').append(underlineSgrParam(underline))
    if (a.reverse) append(";7")
    if (a.strikethrough) append(";9")
    if (fg != QuantizedColor.Default) {
      append(';')
      AnsiColorQuantizer.appendFgSgr(this, fg)
    }
    if (bg != QuantizedColor.Default) {
      append(';')
      AnsiColorQuantizer.appendBgSgr(this, bg)
    }
    append('m')
  }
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

private fun effectiveWidth(cell: Cell, col: Int, cols: Int): Int =
  if (cell.isContinuation || (cell.displayWidth == 2 && col + 1 >= cols)) 1 else cell.displayWidth

private fun resolvedText(cell: Cell, col: Int, cols: Int): String {
  if (cell.isContinuation || (cell.displayWidth == 2 && col + 1 >= cols)) return " "
  var i = 0
  while (i < cell.grapheme.length) {
    val cp = cell.grapheme.codePointAt(i)
    if (Character.isISOControl(cp)) return if (cell.displayWidth == 2) "  " else " "
    i += Character.charCount(cp)
  }
  return cell.grapheme
}
