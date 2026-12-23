package codes.ingram.rcli.ansi.canvas

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor

/** Unicode box-drawing border styles for terminal rectangles. */
enum class BoxBorderStyle(
  val topLeft: String,
  val topRight: String,
  val bottomLeft: String,
  val bottomRight: String,
  val horizontal: String,
  val vertical: String,
) {
  SHARP("┌", "┐", "└", "┘", "─", "│"),
  ROUNDED("╭", "╮", "╰", "╯", "─", "│"),
  HEAVY("┏", "┓", "┗", "┛", "━", "┃"),
  DOUBLE("╔", "╗", "╚", "╝", "═", "║"),
}

/** Paints solid rectangle fills and Unicode box-drawing borders onto a [CellGrid]. */
object BoxDrawingPainter {
  private const val SINGLE_CELL_BORDER = "▪"

  /** Fills [rect] on [grid] with [fillGrapheme], clamping bounds safely to grid dimensions. */
  fun fillRect(
    grid: CellGrid,
    rect: CellRect,
    bg: TerminalColor,
    fg: TerminalColor = TerminalColor.Default,
    fillGrapheme: String = " ",
    attrs: CellAttrs = CellAttrs.NONE,
  ) {
    Cell(grapheme = fillGrapheme, fg = fg, bg = bg, attrs = attrs)
    if (rect.isEmpty || grid.columns == 0 || grid.rows == 0) return
    fillSpan(grid, rect, fillGrapheme, BorderPaint(fg, bg, attrs))
  }

  /**
   * Draws a box-drawing border around [rect] on [grid] without overwriting interior cells.
   *
   * Empty rects are no-ops; `1x1` draws `"▪"`; `Nx1` draws [BoxBorderStyle.horizontal]; `1xN` draws
   * [BoxBorderStyle.vertical]. When [bg] is `null`, existing cell backgrounds are preserved.
   */
  fun drawBorder(
    grid: CellGrid,
    rect: CellRect,
    style: BoxBorderStyle = BoxBorderStyle.SHARP,
    fg: TerminalColor = TerminalColor.Default,
    bg: TerminalColor? = null,
    attrs: CellAttrs = CellAttrs.NONE,
  ) {
    if (rect.isEmpty || grid.columns == 0 || grid.rows == 0) return
    val width = rect.right.toLong() - rect.left.toLong()
    val height = rect.bottom.toLong() - rect.top.toLong()
    val paint = BorderPaint(fg, bg, attrs)
    when {
      width == 1L && height == 1L -> fillSpan(grid, rect, SINGLE_CELL_BORDER, paint)
      height == 1L -> fillSpan(grid, rect, style.horizontal, paint)
      width == 1L -> fillSpan(grid, rect, style.vertical, paint)
      else -> {
        val l = rect.left
        val t = rect.top
        val r = rect.right
        val b = rect.bottom
        fillSpan(grid, CellRect(l, t, l + 1, t + 1), style.topLeft, paint)
        fillSpan(grid, CellRect(r - 1, t, r, t + 1), style.topRight, paint)
        fillSpan(grid, CellRect(l, b - 1, l + 1, b), style.bottomLeft, paint)
        fillSpan(grid, CellRect(r - 1, b - 1, r, b), style.bottomRight, paint)
        fillSpan(grid, CellRect(l + 1, t, r - 1, t + 1), style.horizontal, paint)
        fillSpan(grid, CellRect(l + 1, b - 1, r - 1, b), style.horizontal, paint)
        fillSpan(grid, CellRect(l, t + 1, l + 1, b - 1), style.vertical, paint)
        fillSpan(grid, CellRect(r - 1, t + 1, r, b - 1), style.vertical, paint)
      }
    }
  }

  /**
   * Fills [rect] with [fillBg] and paints a [style] border on top using [borderFg] and [fillBg].
   */
  fun drawFilledBox(
    grid: CellGrid,
    rect: CellRect,
    style: BoxBorderStyle = BoxBorderStyle.SHARP,
    borderFg: TerminalColor = TerminalColor.Default,
    fillBg: TerminalColor = TerminalColor.Default,
    attrs: CellAttrs = CellAttrs.NONE,
  ) {
    fillRect(grid = grid, rect = rect, bg = fillBg, fg = borderFg, attrs = attrs)
    drawBorder(grid = grid, rect = rect, style = style, fg = borderFg, bg = fillBg, attrs = attrs)
  }

  private fun fillSpan(grid: CellGrid, rect: CellRect, glyph: String, paint: BorderPaint) {
    val startCol = maxOf(rect.left, 0)
    val endCol = minOf(rect.right, grid.columns)
    val startRow = maxOf(rect.top, 0)
    val endRow = minOf(rect.bottom, grid.rows)
    if (startCol >= endCol || startRow >= endRow) return
    for (row in startRow until endRow) {
      for (col in startCol until endCol) {
        val resolvedBg = paint.bg ?: grid[col, row].bg
        grid[col, row] = Cell(grapheme = glyph, fg = paint.fg, bg = resolvedBg, attrs = paint.attrs)
      }
    }
  }

  private class BorderPaint(val fg: TerminalColor, val bg: TerminalColor?, val attrs: CellAttrs)
}
