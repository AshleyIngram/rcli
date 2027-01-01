package codes.ingram.rcli.kitty

import codes.ingram.rcli.ansi.emit.AnsiColorQuantizer
import codes.ingram.rcli.ansi.emit.AnsiDiffEmitter
import codes.ingram.rcli.ansi.emit.QuantizedColor
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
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
  val tmuxPassthrough: Boolean = false,
  val useUnicodePlaceholders: Boolean = false,
) {
  init {
    require(originCol >= 0) { "originCol must be >= 0, was $originCol" }
    require(originRow >= 0) { "originRow must be >= 0, was $originRow" }
  }
}

/**
 * Kitty Hybrid [TerminalFrameEmitter] integrating ANSI/OSC 66 cell diff emission, Kitty Graphics
 * Protocol (`APC G`) layer diffing via [KittyGraphicsEncoder] (direct `C=1` or `U=1` Unicode
 * placeholders), explicit cursor positioning, and Mode 2026 synchronized output framing.
 */
class KittyFrameEmitter(
  val config: KittyFrameEmitterConfig = KittyFrameEmitterConfig(),
  internal val graphicsEncoder: KittyGraphicsEncoder =
    KittyGraphicsEncoder(tmuxPassthrough = config.tmuxPassthrough),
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

  internal val ansiEmitter =
    AnsiDiffEmitter(
      config.ansiLevel,
      config.originCol,
      config.originRow,
      config.inlineMode,
      config.extendedUnderlines,
    )
  internal val placeholderEmitter = KittyPlaceholderEmitter()

  internal data class LayerSyncKey(
    val id: Int,
    val zIndex: Int,
    val bounds: CellRect,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val contentHash: Long,
  )

  internal var lastEmittedLayerKeys: List<LayerSyncKey>? = null
  internal var wasReset: Boolean = false
  private var cursorHidden: Boolean = false

  override fun emitFull(frame: TerminalFrame): String {
    if (config.useUnicodePlaceholders) return emitFullWithPlaceholders(frame)
    val cellSeq = emitFullCells(frame.grid)
    val graphicsSeq = emitFullGraphics(frame)
    val hasBody = cellSeq.isNotEmpty() || graphicsSeq.isNotEmpty()
    val cursorSeq = emitCursor(null, frame, isFull = true, hasBody = hasBody)
    lastEmittedLayerKeys = layerKeys(frame.graphicsLayers)
    wasReset = false
    return assembleFrame(cellSeq, graphicsSeq, cursorSeq)
  }

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String {
    if (
      previous == null ||
        previous.grid.columns != current.grid.columns ||
        previous.grid.rows != current.grid.rows
    ) {
      if (previous?.cursor?.visible == false) cursorHidden = true
      return emitFull(current)
    }
    if (config.useUnicodePlaceholders) return emitDiffWithPlaceholders(previous, current)
    val cellSeq = emitDiffCells(previous.grid, current.grid)
    val graphicsSeq = emitDiffGraphics(previous, current)
    val hasBody = cellSeq.isNotEmpty() || graphicsSeq.isNotEmpty()
    val cursorSeq = emitCursor(previous, current, isFull = false, hasBody = hasBody)
    lastEmittedLayerKeys = layerKeys(current.graphicsLayers)
    wasReset = false
    return assembleFrame(cellSeq, graphicsSeq, cursorSeq)
  }

  /** Clears cached and active Kitty image placements and returns the wire cleanup sequence. */
  fun reset(): String {
    val cursorSeq = if (cursorHidden && !config.inlineMode) CURSOR_SHOW else ""
    lastEmittedLayerKeys = null
    wasReset = true
    cursorHidden = false
    placeholderEmitter.reset()
    return graphicsEncoder.reset() + cursorSeq
  }

  private fun emitFullGraphics(frame: TerminalFrame): String {
    if (!config.inlineMode) {
      return graphicsEncoder.encodeFullLayers(
        frame.graphicsLayers,
        offsetCol = config.originCol,
        offsetRow = config.originRow,
        clearExisting = true,
      )
    }
    val rows = frame.grid.rows
    val cols = frame.grid.columns
    val clearSeq =
      if (graphicsEncoder.activePlacementCount > 0) {
        graphicsEncoder.encodeLayerDiff(emptyList(), offsetCol = config.originCol, offsetRow = 0) {
          _,
          _,
          _ ->
        }
      } else {
        ""
      }
    if (rows == 0 || cols == 0 || frame.graphicsLayers.isEmpty()) return clearSeq
    val placeSeq =
      graphicsEncoder.encodeFullLayers(
        frame.graphicsLayers,
        offsetCol = config.originCol,
        offsetRow = 0,
        clearExisting = false,
      ) { sb, row, col ->
        appendInlinePosition(sb, rows, row, col)
      }
    return clearSeq + placeSeq
  }

  private fun emitDiffGraphics(previous: TerminalFrame, current: TerminalFrame): String {
    val prevKeys = layerKeys(previous.graphicsLayers)
    val diverged =
      !wasReset &&
        when (val last = lastEmittedLayerKeys) {
          null -> prevKeys.isNotEmpty()
          else -> last != prevKeys
        }
    if (!config.inlineMode) {
      return if (diverged) {
        graphicsEncoder.encodeFullLayers(
          current.graphicsLayers,
          offsetCol = config.originCol,
          offsetRow = config.originRow,
          clearExisting = true,
        )
      } else {
        graphicsEncoder.encodeLayerDiff(
          current.graphicsLayers,
          offsetCol = config.originCol,
          offsetRow = config.originRow,
        )
      }
    }
    val rows = current.grid.rows
    val cols = current.grid.columns
    if (rows == 0 || cols == 0) {
      return if (graphicsEncoder.activePlacementCount > 0) {
        graphicsEncoder.encodeLayerDiff(emptyList(), offsetCol = config.originCol, offsetRow = 0) {
          _,
          _,
          _ ->
        }
      } else {
        ""
      }
    }
    return if (diverged) {
      emitFullGraphics(current)
    } else {
      graphicsEncoder.encodeLayerDiff(
        current.graphicsLayers,
        offsetCol = config.originCol,
        offsetRow = 0,
      ) { sb, row, col ->
        appendInlinePosition(sb, rows, row, col)
      }
    }
  }

  internal fun appendInlinePosition(sb: StringBuilder, rows: Int, row: Int, col: Int) {
    sb.append(DECRC)
    val up = (rows - 1) - row.coerceIn(0, rows - 1)
    if (up > 0) sb.append(CSI).append(up).append('A')
    sb.append('\r')
    val right = config.originCol.toLong() + col.coerceAtLeast(0).toLong()
    if (right > 0L) sb.append(CSI).append(right).append('C')
  }

  internal fun layerKeys(layers: List<GraphicsLayer>): List<LayerSyncKey> =
    layers
      .map {
        LayerSyncKey(
          id = it.id,
          zIndex = it.zIndex,
          bounds = it.bounds,
          pixelWidth = it.pixelWidth,
          pixelHeight = it.pixelHeight,
          contentHash = it.contentHash,
        )
      }
      .sortedBy { it.id }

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

  internal fun emitCursor(
    previous: TerminalFrame?,
    current: TerminalFrame,
    isFull: Boolean,
    hasBody: Boolean,
  ): String {
    if (config.inlineMode) return ""
    val wasHidden = cursorHidden || previous?.cursor?.visible == false
    val cursor = current.cursor
    if (cursor == null) {
      cursorHidden = false
      return if (wasHidden) CURSOR_SHOW else ""
    }
    return emitNonNullCursor(previous?.cursor, cursor, current.grid, isFull, hasBody, wasHidden)
  }

  private fun emitNonNullCursor(
    previousCursor: CursorState?,
    cursor: CursorState,
    grid: CellGridSnapshot,
    isFull: Boolean,
    hasBody: Boolean,
    wasHidden: Boolean,
  ): String {
    val canSkipDiff = !isFull && !hasBody
    return when {
      !cursor.visible -> {
        cursorHidden = true
        if (canSkipDiff && wasHidden) "" else CURSOR_HIDE
      }
      grid.isZeroSized() -> {
        cursorHidden = false
        if (wasHidden) CURSOR_SHOW else ""
      }
      canSkipDiff && !cursorHidden && previousCursor == cursor -> ""
      else -> {
        cursorHidden = false
        val row1 = config.originRow.toLong() + cursor.row.coerceIn(0, grid.rows - 1) + 1L
        val col1 = config.originCol.toLong() + cursor.col.coerceIn(0, grid.columns - 1) + 1L
        "$CSI$row1;${col1}H$CURSOR_SHOW"
      }
    }
  }

  internal fun emitFullCells(snapshot: CellGridSnapshot): String {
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

  internal fun emitDiffCells(previous: CellGridSnapshot, current: CellGridSnapshot): String {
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
    val rows = curr.rows
    val idx = row * cols + col
    val currCell = curr[col, row]
    if (isCoveredEmpty(currCovered, idx, currCell)) return
    val prevCell = prev[col, row]
    if (currCell.isContinuation && hasWideLeader(curr, col, row)) {
      emitContinuationDiffCell(writer, prev, curr, col, row)
      return
    }
    if (writer.alreadyCovered(row, col)) return
    val forceClobbered =
      writer.isClobbered(row, col) && currCell != Cell.EMPTY && !currCell.isContinuation
    val cellChanged =
      isCoveredEmpty(prevCovered, idx, prevCell) ||
        !isWireEquivalent(prevCell, currCell, col, row, cols, rows)
    if (forceClobbered || cellChanged || scaledFootprintCleared(col, row, prev, curr)) {
      writer.emitCell(col, row, currCell)
    }
  }

  private fun emitContinuationDiffCell(
    writer: Osc66CellWriter,
    prev: CellGridSnapshot,
    curr: CellGridSnapshot,
    col: Int,
    row: Int,
  ) {
    val lc = col - 1
    val prevCell = prev[col, row]
    val currCell = curr[col, row]
    val sameSgr = sameStyle(prevCell, currCell) || cellSgr(prevCell) == cellSgr(currCell)
    val unchanged =
      prevCell.isContinuation &&
        sameSgr &&
        isWireEquivalent(prev[lc, row], curr[lc, row], lc, row, curr.columns, curr.rows)
    if (!writer.alreadyCovered(row, col) && (!unchanged || writer.isClobbered(row, col))) {
      writer.emitCell(lc, row, curr[lc, row])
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
    val spec = quantizeCell(cell, col, row, curr.columns, curr.rows)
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
        val spec = quantizeCell(cell, col, row, cols, rows)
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

  private fun quantizeCell(cell: Cell, col: Int, row: Int, cols: Int, rows: Int): TextSizeSpec {
    if (cell.isContinuation || cell.textScale.isNormal) return TextSizeSpec.NORMAL
    val width = effectiveWidth(cell, col, cols)
    val spec = KittyTextSizingEncoder.quantize(cell.textScale, config.allowFractionalTextSizing)
    return when {
      spec.isDefault -> TextSizeSpec.NORMAL
      col + width * spec.scale > cols || row + spec.scale > rows -> TextSizeSpec.NORMAL
      width > 1 -> spec.copy(width = width)
      else -> spec
    }
  }

  private fun isWireEquivalent(
    prev: Cell,
    curr: Cell,
    col: Int,
    row: Int,
    cols: Int,
    rows: Int,
  ): Boolean =
    !prev.isContinuation &&
      !curr.isContinuation &&
      effectiveWidth(prev, col, cols) == effectiveWidth(curr, col, cols) &&
      resolvedText(prev, col, cols) == resolvedText(curr, col, cols) &&
      quantizeCell(prev, col, row, cols, rows) == quantizeCell(curr, col, row, cols, rows) &&
      (sameStyle(prev, curr) || cellSgr(prev) == cellSgr(curr))

  private fun cellSgr(cell: Cell): String =
    formatCellSgr(cell, config.ansiLevel, config.extendedUnderlines)

  private inner class Osc66CellWriter(
    private val cols: Int,
    private val rows: Int,
    private val isDiff: Boolean,
  ) {
    private val sb = StringBuilder()
    private var curRow: Int = if (config.inlineMode) (if (isDiff) rows - 1 else 0) else -1
    private var curCol: Long = if (config.inlineMode) 0L else -1L
    private var activeSgr: String = SGR_RESET
    private var lastRow: Int = -1
    private var lastEndCol: Int = -1
    private var clobbered: BooleanArray? = null
    var emittedAny: Boolean = false
      private set

    fun alreadyCovered(row: Int, col: Int): Boolean = lastRow == row && lastEndCol > col

    fun isClobbered(row: Int, col: Int): Boolean = clobbered?.get(row * cols + col) == true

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
      val spec = quantizeCell(cell, col, row, cols, rows)
      if (!spec.isDefault) {
        sb.append(
          KittyTextSizingEncoder.encode(
            text,
            spec,
            tmuxPassthrough = config.tmuxPassthrough,
          ),
        )
        curCol = if (config.inlineMode) curCol + width.toLong() * spec.scale.toLong() else -1L
        if (isDiff) {
          val mask = clobbered ?: BooleanArray(cols * rows).also { clobbered = it }
          markFootprint(mask, cols, rows, col, row, width * spec.scale, spec.scale)
        }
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

internal fun formatCellSgr(cell: Cell, level: AnsiLevel, extendedUnderlines: Boolean): String {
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

internal fun CellGridSnapshot.isZeroSized(): Boolean = columns == 0 || rows == 0

private fun sameStyle(prev: Cell, curr: Cell): Boolean =
  prev.fg == curr.fg && prev.bg == curr.bg && prev.attrs == curr.attrs

internal fun hasWideLeader(snapshot: CellGridSnapshot, col: Int, row: Int): Boolean =
  col > 0 && snapshot[col - 1, row].let { !it.isContinuation && it.displayWidth == 2 }

private fun effectiveWidth(cell: Cell, col: Int, cols: Int): Int =
  if (cell.isContinuation || (cell.displayWidth == 2 && col + 1 >= cols)) 1 else cell.displayWidth

internal fun resolvedText(cell: Cell, col: Int, cols: Int): String {
  if (cell.isContinuation || (cell.displayWidth == 2 && col + 1 >= cols)) return " "
  var i = 0
  while (i < cell.grapheme.length) {
    val cp = cell.grapheme.codePointAt(i)
    if (Character.isISOControl(cp)) return if (cell.displayWidth == 2) "  " else " "
    i += Character.charCount(cp)
  }
  return cell.grapheme
}
