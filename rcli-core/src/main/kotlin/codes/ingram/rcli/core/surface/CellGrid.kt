package codes.ingram.rcli.core.surface

/** Single changed cell emitted by [CellGridSnapshot.diffFrom] or [CellGrid.diffFrom]. */
public data class CellChange(public val col: Int, public val row: Int, public val cell: Cell)

/**
 * Immutable 2D character-cell snapshot with value-based equality and minimal frame diffing.
 *
 * Instances are created via [CellGrid.snapshot].
 */
public class CellGridSnapshot
internal constructor(
  public val columns: Int,
  public val rows: Int,
  private val cells: Array<Cell>,
) {
  /** Returns the cell at `(col, row)`. Throws [IndexOutOfBoundsException] if out of bounds. */
  public operator fun get(col: Int, row: Int): Cell {
    if (col !in 0 until columns || row !in 0 until rows) {
      throw IndexOutOfBoundsException(
        "($col, $row) out of bounds for ${columns}x$rows CellGridSnapshot",
      )
    }
    return cells[row * columns + col]
  }

  /**
   * Computes row-major cell differences from [previous] to this snapshot.
   *
   * If [previous] is `null` or has different dimensions, every cell in this snapshot is returned.
   */
  public fun diffFrom(previous: CellGridSnapshot?): List<CellChange> =
    previous?.diffTo(columns, rows, cells) ?: diffCellArrays(columns, rows, null, cells)

  internal fun diffTo(
    targetColumns: Int,
    targetRows: Int,
    targetCells: Array<Cell>,
  ): List<CellChange> {
    val prevCells = if (columns == targetColumns && rows == targetRows) cells else null
    return diffCellArrays(targetColumns, targetRows, prevCells, targetCells)
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is CellGridSnapshot) return false
    return columns == other.columns && rows == other.rows && cells.contentEquals(other.cells)
  }

  override fun hashCode(): Int {
    var result = columns
    result = 31 * result + rows
    result = 31 * result + cells.contentHashCode()
    return result
  }

  override fun toString(): String = "CellGridSnapshot(${columns}x$rows)"
}

/**
 * Mutable 2D character-cell buffer supporting nested clipping, wide-character consistency, and
 * immutable snapshots via [snapshot].
 */
public class CellGrid(public val columns: Int, public val rows: Int) {
  private val cells: Array<Cell>

  init {
    require(columns >= 0) { "columns must be >= 0, was $columns" }
    require(rows >= 0) { "rows must be >= 0, was $rows" }
    val totalCells = columns.toLong() * rows.toLong()
    require(totalCells <= Int.MAX_VALUE) {
      "grid size ${columns}x$rows ($totalCells cells) exceeds Int.MAX_VALUE"
    }
    cells = Array(totalCells.toInt()) { Cell.EMPTY }
  }

  private val bounds: CellRect = CellRect(0, 0, columns, rows)
  private val clipStack: ArrayDeque<CellRect> = ArrayDeque<CellRect>().apply { addLast(bounds) }

  /** Active half-open clipping rectangle. Always bounded by `[0, columns) x [0, rows)`. */
  public val currentClip: CellRect
    get() = clipStack.last()

  /** Returns the cell at `(col, row)`. Throws [IndexOutOfBoundsException] if out of bounds. */
  public operator fun get(col: Int, row: Int): Cell {
    checkBounds(col, row)
    return cells[indexOf(col, row)]
  }

  /**
   * Writes [cell] at `(col, row)` if inside [currentClip].
   *
   * Passing a continuation cell (`cell.isContinuation == true`) is intentionally a no-op so callers
   * blitting raw cells from another grid never overwrite wide-character leaders with dangling
   * continuations. Writing a 2-column cell automatically writes its trailing continuation cell at
   * `(col + 1, row)` (or drops the write if the trailing column falls outside [currentClip]), and
   * overwriting either half of an existing 2-column grapheme clears its partner cell to
   * [Cell.EMPTY].
   */
  public operator fun set(col: Int, row: Int, cell: Cell) {
    val clip = currentClip
    if (!clip.contains(col, row) || cell.isContinuation) {
      return
    }
    if (cell.displayWidth == 2 && !clip.contains(col + 1, row)) {
      return
    }

    clearWideOverlap(col, row)
    if (cell.displayWidth == 2) {
      clearWideOverlap(col + 1, row)
      cells[indexOf(col, row)] = cell
      cells[indexOf(col + 1, row)] = Cell.continuation(bg = cell.bg)
    } else {
      cells[indexOf(col, row)] = cell
    }
  }

  /** Pushes a new clip rectangle intersected with [currentClip]. */
  public fun pushClip(rect: CellRect) {
    clipStack.addLast(currentClip.intersect(rect))
  }

  /** Pops the most recently pushed clip rectangle. Throws if only the root clip remains. */
  public fun popClip() {
    check(clipStack.size > 1) { "Cannot pop root clip rectangle" }
    clipStack.removeLast()
  }

  /** Resets the clip stack to full grid bounds and fills every cell with [fill]. */
  public fun reset(fill: Cell = Cell.EMPTY) {
    require(!fill.isContinuation && fill.displayWidth == 1) {
      "Fill cell must be a 1-column non-continuation cell"
    }
    while (clipStack.size > 1) {
      clipStack.removeLast()
    }
    cells.fill(fill)
  }

  /**
   * Clears all cells within [currentClip] to [fill].
   *
   * Wide graphemes straddling the clip edge have their outside partner cell cleared to [Cell.EMPTY]
   * so no dangling leader or continuation cells remain.
   */
  public fun clearClipped(fill: Cell = Cell.EMPTY) {
    require(!fill.isContinuation && fill.displayWidth == 1) {
      "Fill cell must be a 1-column non-continuation cell"
    }
    val clip = currentClip
    if (clip.isEmpty) return
    for (row in clip.top until clip.bottom) {
      for (col in clip.left until clip.right) {
        clearWideOverlap(col, row)
        cells[indexOf(col, row)] = fill
      }
    }
  }

  /**
   * Computes row-major cell differences from [previous] to this grid.
   *
   * If [previous] is `null` or has different dimensions, every cell in this grid is returned.
   */
  public fun diffFrom(previous: CellGridSnapshot?): List<CellChange> =
    previous?.diffTo(columns, rows, cells) ?: diffCellArrays(columns, rows, null, cells)

  /** Returns an immutable [CellGridSnapshot] isolated from future mutations to this grid. */
  public fun snapshot(): CellGridSnapshot = CellGridSnapshot(columns, rows, cells.copyOf())

  private fun clearWideOverlap(col: Int, row: Int) {
    val idx = indexOf(col, row)
    val existing = cells[idx]
    if (existing.isContinuation && col > 0) {
      cells[idx - 1] = Cell.EMPTY
    } else if (existing.displayWidth == 2 && col + 1 < columns) {
      cells[idx + 1] = Cell.EMPTY
    }
  }

  private fun indexOf(col: Int, row: Int): Int = row * columns + col

  private fun checkBounds(col: Int, row: Int) {
    if (col !in 0 until columns || row !in 0 until rows) {
      throw IndexOutOfBoundsException("($col, $row) out of bounds for ${columns}x$rows CellGrid")
    }
  }
}

private fun diffCellArrays(
  columns: Int,
  rows: Int,
  previous: Array<Cell>?,
  current: Array<Cell>,
): List<CellChange> {
  val changes = ArrayList<CellChange>()
  for (row in 0 until rows) {
    val rowOffset = row * columns
    for (col in 0 until columns) {
      val cell = current[rowOffset + col]
      if (previous == null || cell != previous[rowOffset + col]) {
        changes.add(CellChange(col, row, cell))
      }
    }
  }
  return changes
}
