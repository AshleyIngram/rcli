package dev.rcli.core.surface

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Viewport geometry and coordinate mapping between RemoteCompose's continuous pixel/dp space and a
 * terminal's discrete character-cell grid.
 */
public data class TerminalMetrics(
  public val columns: Int,
  public val rows: Int,
  public val cellPixelWidth: Float = DEFAULT_CELL_PIXEL_WIDTH,
  public val cellPixelHeight: Float = DEFAULT_CELL_PIXEL_HEIGHT,
  public val density: Float = cellPixelHeight / DEFAULT_CELL_PIXEL_HEIGHT,
) {
  init {
    require(columns > 0) { "columns must be > 0, was $columns" }
    require(rows > 0) { "rows must be > 0, was $rows" }
    require(cellPixelWidth.isFinite() && cellPixelWidth > 0f) {
      "cellPixelWidth must be finite and > 0, was $cellPixelWidth"
    }
    require(cellPixelHeight.isFinite() && cellPixelHeight > 0f) {
      "cellPixelHeight must be finite and > 0, was $cellPixelHeight"
    }
    require(density.isFinite() && density > 0f) { "density must be finite and > 0, was $density" }
  }

  /** Total viewport width in RemoteCompose pixels. */
  public val viewportPixelWidth: Float
    get() = columns * cellPixelWidth

  /** Total viewport height in RemoteCompose pixels. */
  public val viewportPixelHeight: Float
    get() = rows * cellPixelHeight

  /**
   * Converts a pixel X coordinate to a 0-based column index via floor division. Returns `0` if [x]
   * or the scaled cell coordinate is non-finite (`NaN` or `±Infinity`).
   */
  public fun pxToCol(x: Float): Int {
    val scaled = x / cellPixelWidth
    if (!scaled.isFinite()) return 0
    return floor(scaled).toInt()
  }

  /**
   * Converts a pixel Y coordinate to a 0-based row index via floor division. Returns `0` if [y] or
   * the scaled cell coordinate is non-finite (`NaN` or `±Infinity`).
   */
  public fun pxToRow(y: Float): Int {
    val scaled = y / cellPixelHeight
    if (!scaled.isFinite()) return 0
    return floor(scaled).toInt()
  }

  /** Returns the pixel X coordinate of the left edge of [col]. */
  public fun colToPx(col: Int): Float = col * cellPixelWidth

  /** Returns the pixel Y coordinate of the top edge of [row]. */
  public fun rowToPx(row: Int): Float = row * cellPixelHeight

  /** Returns the pixel X coordinate of the horizontal center of [col]. */
  public fun cellCenterX(col: Int): Float = (col + 0.5f) * cellPixelWidth

  /** Returns the pixel Y coordinate of the vertical center of [row]. */
  public fun cellCenterY(row: Int): Float = (row + 0.5f) * cellPixelHeight

  /**
   * Maps a continuous pixel rectangle `[left, right) x [top, bottom)` to a half-open [CellRect]
   * clamped to `[0, columns) x [0, rows)`. Returns [CellRect.EMPTY] if the rectangle is degenerate,
   * non-finite, or completely outside the viewport.
   */
  public fun pxRectToCellRect(left: Float, top: Float, right: Float, bottom: Float): CellRect {
    val horizontalValid = left.isFinite() && right.isFinite() && left < right
    val verticalValid = top.isFinite() && bottom.isFinite() && top < bottom
    if (!horizontalValid || !verticalValid) {
      return CellRect.EMPTY
    }
    val cellLeft = floor(left / cellPixelWidth).toInt()
    val cellTop = floor(top / cellPixelHeight).toInt()
    val cellRight = ceil(right / cellPixelWidth).toInt()
    val cellBottom = ceil(bottom / cellPixelHeight).toInt()
    return CellRect(cellLeft, cellTop, cellRight, cellBottom)
      .intersect(CellRect(0, 0, columns, rows))
  }

  public companion object {
    public const val DEFAULT_CELL_PIXEL_WIDTH: Float = 8f
    public const val DEFAULT_CELL_PIXEL_HEIGHT: Float = 16f

    /**
     * Constructs [TerminalMetrics] from live terminal cell and pixel dimensions. Both [pixelWidth]
     * and [pixelHeight] must be positive to use live pixel dimensions; otherwise logical defaults
     * are used for both axes to preserve cell aspect ratio.
     */
    public fun fromTerminalSize(
      columns: Int,
      rows: Int,
      pixelWidth: Int = 0,
      pixelHeight: Int = 0,
    ): TerminalMetrics {
      require(columns > 0) { "columns must be > 0, was $columns" }
      require(rows > 0) { "rows must be > 0, was $rows" }
      val hasPixelSize = pixelWidth > 0 && pixelHeight > 0
      val cellW = if (hasPixelSize) pixelWidth.toFloat() / columns else DEFAULT_CELL_PIXEL_WIDTH
      val cellH = if (hasPixelSize) pixelHeight.toFloat() / rows else DEFAULT_CELL_PIXEL_HEIGHT
      return TerminalMetrics(
        columns = columns,
        rows = rows,
        cellPixelWidth = cellW,
        cellPixelHeight = cellH,
      )
    }
  }
}
