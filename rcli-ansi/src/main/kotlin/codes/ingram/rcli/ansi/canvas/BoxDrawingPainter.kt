package codes.ingram.rcli.ansi.canvas

import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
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

  /**
   * Fills [rect] on [grid] with [fillGrapheme], clamping bounds safely to [grid]'s active clip.
   *
   * [fillGrapheme] must be a single printable 1-column grapheme cluster (for example `" "`, `"·"`,
   * `"░"`, or `"e\u0301"`). Empty, multi-grapheme, zero-width, 2-column wide, and ISO control
   * strings are rejected with [IllegalArgumentException], even when [rect] is empty.
   */
  fun fillRect(
    grid: CellGrid,
    rect: CellRect,
    bg: TerminalColor,
    fg: TerminalColor = TerminalColor.Default,
    fillGrapheme: String = " ",
    attrs: CellAttrs = CellAttrs.NONE,
  ) {
    validateFillGrapheme(fillGrapheme)
    if (rect.isEmpty || grid.currentClip.isEmpty) return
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
    if (rect.isEmpty || grid.currentClip.isEmpty) return
    val width = rect.right.toLong() - rect.left.toLong()
    val height = rect.bottom.toLong() - rect.top.toLong()
    val paint = BorderPaint(fg, bg, attrs)
    when {
      width == 1L && height == 1L -> fillSpan(grid, rect, SINGLE_CELL_BORDER, paint)
      height == 1L -> fillSpan(grid, rect, style.horizontal, paint)
      width == 1L -> fillSpan(grid, rect, style.vertical, paint)
      else -> {
        paintHorizontalBorder(grid, rect.top, rect, style, isTop = true, paint = paint)
        paintVerticalBorders(grid, rect, style, paint)
        paintHorizontalBorder(grid, rect.bottom - 1, rect, style, isTop = false, paint = paint)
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

  private fun validateFillGrapheme(fillGrapheme: String) {
    if (fillGrapheme == " ") return
    require(fillGrapheme.isNotEmpty()) { "fillGrapheme must not be empty" }
    require(fillGrapheme.codePoints().noneMatch(Character::isISOControl)) {
      "fillGrapheme must not contain control characters"
    }
    val clusters = UnicodeTextMeasurer.graphemes(fillGrapheme)
    require(clusters.size == 1 && clusters[0].displayWidth == 1) {
      "fillGrapheme must be a single 1-column grapheme cluster, was '$fillGrapheme'"
    }
  }

  private fun fillSpan(grid: CellGrid, rect: CellRect, glyph: String, paint: BorderPaint) {
    val clip = grid.currentClip
    if (clip.isEmpty) return
    val startCol = maxOf(rect.left, clip.left)
    val endCol = minOf(rect.right, clip.right)
    val startRow = maxOf(rect.top, clip.top)
    val endRow = minOf(rect.bottom, clip.bottom)
    if (startCol >= endCol || startRow >= endRow) return
    val fixedBg = paint.bg
    if (fixedBg != null) {
      val cell = Cell(grapheme = glyph, fg = paint.fg, bg = fixedBg, attrs = paint.attrs)
      for (row in startRow until endRow) {
        for (col in startCol until endCol) {
          grid[col, row] = cell
        }
      }
      return
    }
    for (row in startRow until endRow) {
      paintRowPreservingBg(grid, row, startCol, endCol, paint) { glyph }
    }
  }

  private fun paintHorizontalBorder(
    grid: CellGrid,
    row: Int,
    rect: CellRect,
    style: BoxBorderStyle,
    isTop: Boolean,
    paint: BorderPaint,
  ) {
    val clip = grid.currentClip
    if (row !in clip.top until clip.bottom) return
    val startCol = maxOf(rect.left, clip.left)
    val endCol = minOf(rect.right, clip.right)
    if (startCol >= endCol) return
    val leftCorner = if (isTop) style.topLeft else style.bottomLeft
    val rightCorner = if (isTop) style.topRight else style.bottomRight
    val fixedBg = paint.bg
    if (fixedBg != null) {
      val edge = Cell(grapheme = style.horizontal, fg = paint.fg, bg = fixedBg, attrs = paint.attrs)
      for (col in startCol until endCol) {
        grid[col, row] =
          when (col) {
            rect.left -> Cell(leftCorner, fg = paint.fg, bg = fixedBg, attrs = paint.attrs)
            rect.right - 1 -> Cell(rightCorner, fg = paint.fg, bg = fixedBg, attrs = paint.attrs)
            else -> edge
          }
      }
      return
    }
    paintRowPreservingBg(grid, row, startCol, endCol, paint) { col ->
      when (col) {
        rect.left -> leftCorner
        rect.right - 1 -> rightCorner
        else -> style.horizontal
      }
    }
  }

  private fun paintVerticalBorders(
    grid: CellGrid,
    rect: CellRect,
    style: BoxBorderStyle,
    paint: BorderPaint,
  ) {
    val clip = grid.currentClip
    val startRow = maxOf(rect.top + 1, clip.top)
    val endRow = minOf(rect.bottom - 1, clip.bottom)
    if (startRow >= endRow) return
    val leftCol = rect.left
    val rightCol = rect.right - 1
    val hasLeft = leftCol in clip.left until clip.right
    val hasRight = rightCol in clip.left until clip.right
    if (!hasLeft && !hasRight) return
    val fixedBg = paint.bg
    if (fixedBg != null) {
      val cell = Cell(grapheme = style.vertical, fg = paint.fg, bg = fixedBg, attrs = paint.attrs)
      for (row in startRow until endRow) {
        if (hasLeft) grid[leftCol, row] = cell
        if (hasRight) grid[rightCol, row] = cell
      }
      return
    }
    for (row in startRow until endRow) {
      val leftBg = if (hasLeft) grid[leftCol, row].bg else TerminalColor.Default
      val rightBg = if (hasRight) grid[rightCol, row].bg else TerminalColor.Default
      if (hasLeft) {
        grid[leftCol, row] = Cell(style.vertical, fg = paint.fg, bg = leftBg, attrs = paint.attrs)
      }
      if (hasRight) {
        grid[rightCol, row] = Cell(style.vertical, fg = paint.fg, bg = rightBg, attrs = paint.attrs)
      }
    }
  }

  private inline fun paintRowPreservingBg(
    grid: CellGrid,
    row: Int,
    startCol: Int,
    endCol: Int,
    paint: BorderPaint,
    glyphAt: (Int) -> String,
  ) {
    var savedContCol = -1
    var savedContBg: TerminalColor = TerminalColor.Default
    for (col in startCol until endCol) {
      val existing = grid[col, row]
      val resolvedBg = if (col == savedContCol) savedContBg else existing.bg
      if (existing.displayWidth == 2 && col + 1 < grid.columns) {
        savedContCol = col + 1
        savedContBg = grid[col + 1, row].bg
      }
      grid[col, row] =
        Cell(grapheme = glyphAt(col), fg = paint.fg, bg = resolvedBg, attrs = paint.attrs)
    }
  }

  private class BorderPaint(val fg: TerminalColor, val bg: TerminalColor?, val attrs: CellAttrs)
}
