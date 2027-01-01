package codes.ingram.rcli.kitty

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.kitty.protocol.KittyUnicodePlaceholders
import codes.ingram.rcli.kitty.protocol.ResolvedVirtualPlacement
import codes.ingram.rcli.kitty.protocol.encodeFullVirtualLayers
import codes.ingram.rcli.kitty.protocol.encodeVirtualLayerDiff

internal data class PlaceholderCell(
  val imageId: Int,
  val placementId: Int,
  val localRow: Int,
  val localCol: Int,
)

/**
 * Stateful emitter for Kitty Unicode Placeholder (`U=1`) cell grids (`U+10EEEE` + diacritics),
 * supporting both fullscreen (`CUP`) and inline (`DECSC`/`DECRC` relative) positioning as well as
 * minimal diff updates that cleanly erase vacated placeholder cells.
 */
internal class KittyPlaceholderEmitter {
  private var lastGrid: Array<PlaceholderCell?>? = null
  private var lastCols: Int = 0
  private var lastRows: Int = 0

  fun reset() {
    lastGrid = null
    lastCols = 0
    lastRows = 0
  }

  fun matchesDimensions(cols: Int, rows: Int): Boolean =
    lastGrid != null && lastCols == cols && lastRows == rows

  fun emitFull(
    grid: CellGridSnapshot,
    placements: List<ResolvedVirtualPlacement>,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ): String {
    val cols = grid.columns
    val rows = grid.rows
    val curr = resolveGrid(grid, placements)
    storeGrid(curr, cols, rows)
    if (cols == 0 || rows == 0 || placements.isEmpty()) return ""
    val mask = BooleanArray(cols * rows) { idx -> curr[idx] != null }
    return emitPlaceholderRuns(curr, mask, cols, rows, appendPosition)
  }

  private class DiffContext(
    val previousGrid: CellGridSnapshot,
    val currentGrid: CellGridSnapshot,
    val prev: Array<PlaceholderCell?>?,
    val curr: Array<PlaceholderCell?>,
    val config: KittyFrameEmitterConfig,
    val appendPosition: (StringBuilder, Int, Int) -> Unit,
  ) {
    val sb: StringBuilder = StringBuilder()
    val emitMask: BooleanArray = BooleanArray(currentGrid.columns * currentGrid.rows)
  }

  fun emitDiff(
    previousGrid: CellGridSnapshot,
    currentGrid: CellGridSnapshot,
    placements: List<ResolvedVirtualPlacement>,
    config: KittyFrameEmitterConfig,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ): String {
    val cols = currentGrid.columns
    val rows = currentGrid.rows
    val curr = resolveGrid(currentGrid, placements)
    val prev = lastGrid?.takeIf { lastCols == cols && lastRows == rows }
    storeGrid(curr, cols, rows)
    if (cols == 0 || rows == 0) return ""

    val ctx = DiffContext(previousGrid, currentGrid, prev, curr, config, appendPosition)
    for (row in 0 until rows) {
      for (col in 0 until cols) {
        processDiffCell(ctx, row, col)
      }
    }
    ctx.sb.append(emitPlaceholderRuns(curr, ctx.emitMask, cols, rows, appendPosition))
    return ctx.sb.toString()
  }

  private fun processDiffCell(ctx: DiffContext, row: Int, col: Int) {
    val idx = row * ctx.currentGrid.columns + col
    val prevPh = ctx.prev?.get(idx)
    val currPh = ctx.curr[idx]
    if (prevPh != null && currPh == null) {
      eraseVacatedCell(ctx, row, col)
    } else if (currPh != null && (currPh != prevPh || isCellChanged(ctx, col, row))) {
      ctx.emitMask[idx] = true
    }
  }

  private fun isCellChanged(ctx: DiffContext, col: Int, row: Int): Boolean {
    if (ctx.previousGrid[col, row] != ctx.currentGrid[col, row]) return true
    return ctx.currentGrid[col, row].isContinuation &&
      col > 0 &&
      ctx.previousGrid[col - 1, row] != ctx.currentGrid[col - 1, row]
  }

  private fun eraseVacatedCell(ctx: DiffContext, row: Int, col: Int) {
    val grid = ctx.currentGrid
    val cols = grid.columns
    val cell = grid[col, row]
    when {
      cell.isContinuation -> {
        val leaderIdx = row * cols + (col - 1)
        if (hasWideLeader(grid, col, row) && ctx.curr[leaderIdx] == null) {
          if (ctx.prev?.get(leaderIdx) == null) {
            appendFormattedCell(ctx, grid[col - 1, row], row, col - 1)
          }
        } else {
          appendFormattedCell(ctx, Cell.EMPTY, row, col)
        }
      }
      cell.displayWidth == 2 -> {
        val rightClear = col + 1 < cols && ctx.curr[row * cols + col + 1] == null
        appendFormattedCell(ctx, if (rightClear) cell else Cell.EMPTY, row, col)
      }
      else -> appendFormattedCell(ctx, cell, row, col)
    }
  }

  private fun appendFormattedCell(ctx: DiffContext, cell: Cell, row: Int, col: Int) {
    ctx.appendPosition(ctx.sb, row, col)
    val sgr = formatCellSgr(cell, ctx.config.ansiLevel, ctx.config.extendedUnderlines)
    ctx.sb.append(sgr).append(resolvedText(cell, col, ctx.currentGrid.columns))
    if (sgr != SGR_RESET) ctx.sb.append(SGR_RESET)
  }

  private fun storeGrid(grid: Array<PlaceholderCell?>, cols: Int, rows: Int) {
    lastGrid = grid
    lastCols = cols
    lastRows = rows
  }

  private fun resolveGrid(
    grid: CellGridSnapshot,
    placements: List<ResolvedVirtualPlacement>,
  ): Array<PlaceholderCell?> {
    val cols = grid.columns
    val rows = grid.rows
    val result = arrayOfNulls<PlaceholderCell>(cols * rows)
    if (cols == 0 || rows == 0 || placements.isEmpty()) return result
    val viewport = CellRect(0, 0, cols, rows)
    for (placement in placements.sortedBy { it.zIndex }) {
      val clipped = placement.bounds.intersect(viewport)
      if (clipped.isEmpty) continue
      writePlacementCells(result, grid, placement, clipped, cols)
    }
    return result
  }

  private fun writePlacementCells(
    result: Array<PlaceholderCell?>,
    grid: CellGridSnapshot,
    placement: ResolvedVirtualPlacement,
    clipped: CellRect,
    cols: Int,
  ) {
    val maxDiacritic = KittyUnicodePlaceholders.MAX_DIACRITIC_COUNT
    for (row in clipped.top until clipped.bottom) {
      val localRow = row - placement.bounds.top
      if (localRow !in 0 until maxDiacritic) continue
      for (col in clipped.left until clipped.right) {
        val localCol = col - placement.bounds.left
        val occludedByText = placement.zIndex < 0 && grid[col, row] != Cell.EMPTY
        if (localCol in 0 until maxDiacritic && !occludedByText) {
          result[row * cols + col] =
            PlaceholderCell(placement.imageId, placement.placementId, localRow, localCol)
        }
      }
    }
  }

  private fun emitPlaceholderRuns(
    curr: Array<PlaceholderCell?>,
    mask: BooleanArray,
    cols: Int,
    rows: Int,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ): String {
    val sb = StringBuilder()
    for (row in 0 until rows) {
      emitPlaceholderRow(sb, curr, mask, cols, row, appendPosition)
    }
    return sb.toString()
  }

  private fun emitPlaceholderRow(
    sb: StringBuilder,
    curr: Array<PlaceholderCell?>,
    mask: BooleanArray,
    cols: Int,
    row: Int,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ) {
    var col = 0
    while (col < cols) {
      val startIdx = row * cols + col
      val first = if (mask[startIdx]) curr[startIdx] else null
      if (first == null) {
        col++
      } else {
        val runLen = measureContiguousRun(curr, mask, cols, row, col, first)
        appendPosition(sb, row, col)
        sb.append(
          KittyUnicodePlaceholders.encodeRow(
            row = first.localRow,
            cols = runLen,
            imageId = first.imageId,
            placementId = first.placementId,
            startCol = first.localCol,
            compact = true,
          ),
        )
        col += runLen
      }
    }
  }

  private fun measureContiguousRun(
    curr: Array<PlaceholderCell?>,
    mask: BooleanArray,
    cols: Int,
    row: Int,
    startCol: Int,
    first: PlaceholderCell,
  ): Int {
    var runLen = 1
    while (startCol + runLen < cols) {
      val nextIdx = row * cols + startCol + runLen
      val next = if (mask[nextIdx]) curr[nextIdx] else null
      val matches =
        next != null &&
          next.imageId == first.imageId &&
          next.placementId == first.placementId &&
          next.localRow == first.localRow &&
          next.localCol == first.localCol + runLen
      if (!matches) return runLen
      runLen++
    }
    return runLen
  }

  private companion object {
    const val SGR_RESET: String = "\u001b[0m"
  }
}

internal fun KittyFrameEmitter.emitFullWithPlaceholders(frame: TerminalFrame): String {
  val effectiveLayers = if (frame.grid.isZeroSized()) emptyList() else frame.graphicsLayers
  val batch = graphicsEncoder.encodeFullVirtualLayers(effectiveLayers)
  val cellSeq = emitFullCells(frame.grid)
  val rows = frame.grid.rows
  val placeholderSeq =
    placeholderEmitter.emitFull(frame.grid, batch.placements) { sb, row, col ->
      appendPlaceholderPosition(sb, rows, row, col)
    }
  val hasBody =
    batch.apcSequence.isNotEmpty() || cellSeq.isNotEmpty() || placeholderSeq.isNotEmpty()
  val cursorSeq = emitCursor(null, frame, isFull = true, hasBody = hasBody)
  lastEmittedLayerKeys = layerKeys(effectiveLayers)
  wasReset = false
  return assemblePlaceholderFrame(batch.apcSequence, cellSeq, placeholderSeq, cursorSeq)
}

internal fun KittyFrameEmitter.emitDiffWithPlaceholders(
  previous: TerminalFrame,
  current: TerminalFrame,
): String {
  val prevKeys = layerKeys(previous.graphicsLayers)
  val diverged =
    !wasReset &&
      when (val last = lastEmittedLayerKeys) {
        null -> prevKeys.isNotEmpty()
        else -> last != prevKeys
      }
  val effectiveLayers = if (current.grid.isZeroSized()) emptyList() else current.graphicsLayers
  val batch =
    if (diverged) graphicsEncoder.encodeFullVirtualLayers(effectiveLayers)
    else graphicsEncoder.encodeVirtualLayerDiff(effectiveLayers)
  val cols = current.grid.columns
  val rows = current.grid.rows
  val useFullFallback = diverged && !placeholderEmitter.matchesDimensions(cols, rows)
  val cellSeq =
    if (useFullFallback) emitFullCells(current.grid) else emitDiffCells(previous.grid, current.grid)
  val placeholderSeq =
    if (useFullFallback) {
      placeholderEmitter.emitFull(current.grid, batch.placements) { sb, row, col ->
        appendPlaceholderPosition(sb, rows, row, col)
      }
    } else {
      placeholderEmitter.emitDiff(
        previous.grid,
        current.grid,
        batch.placements,
        config,
      ) { sb, row, col ->
        appendPlaceholderPosition(sb, rows, row, col)
      }
    }
  val hasBody =
    batch.apcSequence.isNotEmpty() || cellSeq.isNotEmpty() || placeholderSeq.isNotEmpty()
  val cursorSeq = emitCursor(previous, current, isFull = useFullFallback, hasBody = hasBody)
  lastEmittedLayerKeys = layerKeys(effectiveLayers)
  wasReset = false
  return assemblePlaceholderFrame(batch.apcSequence, cellSeq, placeholderSeq, cursorSeq)
}

private fun KittyFrameEmitter.appendPlaceholderPosition(
  sb: StringBuilder,
  rows: Int,
  row: Int,
  col: Int,
) {
  if (config.inlineMode) {
    appendInlinePosition(sb, rows, row, col)
  } else {
    val row1 = config.originRow.toLong() + row.toLong() + 1L
    val col1 = config.originCol.toLong() + col.toLong() + 1L
    sb.append("\u001b[").append(row1).append(';').append(col1).append('H')
  }
}

private fun KittyFrameEmitter.assemblePlaceholderFrame(
  apcSeq: String,
  cellSeq: String,
  placeholderSeq: String,
  cursorSeq: String,
): String {
  val body =
    if (config.inlineMode) {
      val ph = if (placeholderSeq.isEmpty()) "" else "\u001b7$placeholderSeq\u001b8"
      "$apcSeq$cellSeq$ph"
    } else {
      "$apcSeq$cellSeq$placeholderSeq$cursorSeq"
    }
  if (body.isEmpty()) return ""
  return if (config.synchronizedOutput) "\u001b[?2026h$body\u001b[?2026l" else body
}
