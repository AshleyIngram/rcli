package codes.ingram.rcli.ansi.canvas

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class BoxDrawingPainterTest {
  @Test
  fun drawBorder_allFourStyles_paintsExactCornersEdgesAndLeavesInteriorUntouched() {
    val styles =
      listOf(
        BoxBorderStyle.SHARP,
        BoxBorderStyle.ROUNDED,
        BoxBorderStyle.HEAVY,
        BoxBorderStyle.DOUBLE,
      )
    val fg = TerminalColor.Rgb.of(200, 220, 255)
    for (style in styles) {
      val grid = CellGrid(columns = 6, rows = 5)
      val sentinel = Cell("X", fg = TerminalColor.Rgb.of(255, 0, 0))
      grid[2, 2] = sentinel

      BoxDrawingPainter.drawBorder(grid, CellRect(1, 1, 5, 4), style = style, fg = fg)

      assertThat(grid[1, 1].grapheme).isEqualTo(style.topLeft)
      assertThat(grid[4, 1].grapheme).isEqualTo(style.topRight)
      assertThat(grid[1, 3].grapheme).isEqualTo(style.bottomLeft)
      assertThat(grid[4, 3].grapheme).isEqualTo(style.bottomRight)
      assertThat(grid[2, 1].grapheme).isEqualTo(style.horizontal)
      assertThat(grid[3, 3].grapheme).isEqualTo(style.horizontal)
      assertThat(grid[1, 2].grapheme).isEqualTo(style.vertical)
      assertThat(grid[4, 2].grapheme).isEqualTo(style.vertical)
      assertThat(grid[1, 1].fg).isEqualTo(fg)
      // Negative control: interior and exterior cells must remain untouched.
      assertThat(grid[2, 2]).isEqualTo(sentinel)
      assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    }
  }

  @Test
  fun drawBorder_nullVsExplicitBackground_preservesOrOverridesCellBg() {
    val grid = CellGrid(columns = 4, rows = 3)
    val existingBg = TerminalColor.Rgb.of(20, 30, 40)
    val explicitBg = TerminalColor.Rgb.of(80, 90, 100)
    grid[0, 0] = Cell(" ", bg = existingBg)
    grid[3, 2] = Cell(" ", bg = existingBg)

    BoxDrawingPainter.drawBorder(grid, CellRect(0, 0, 4, 3), bg = null)
    assertThat(grid[0, 0].bg).isEqualTo(existingBg)
    assertThat(grid[3, 2].bg).isEqualTo(existingBg)

    BoxDrawingPainter.drawBorder(grid, CellRect(0, 0, 4, 3), bg = explicitBg)
    assertThat(grid[0, 0].bg).isEqualTo(explicitBg)
    assertThat(grid[3, 2].bg).isEqualTo(explicitBg)
  }

  @Test
  fun drawBorder_degenerateRectSizes_rendersExpectedFallbackGlyphs() {
    val grid = CellGrid(columns = 5, rows = 5)
    // Empty and inverted rects are no-ops.
    BoxDrawingPainter.drawBorder(grid, CellRect.EMPTY)
    BoxDrawingPainter.drawBorder(grid, CellRect(3, 3, 1, 1))
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)

    // 1x1 renders single-cell marker.
    BoxDrawingPainter.drawBorder(grid, CellRect(0, 0, 1, 1))
    assertThat(grid[0, 0].grapheme).isEqualTo("▪")

    // Nx1 renders horizontal edge.
    BoxDrawingPainter.drawBorder(grid, CellRect(1, 1, 4, 2), style = BoxBorderStyle.DOUBLE)
    assertThat(grid[1, 1].grapheme).isEqualTo("═")
    assertThat(grid[2, 1].grapheme).isEqualTo("═")
    assertThat(grid[3, 1].grapheme).isEqualTo("═")

    // 1xN renders vertical edge.
    BoxDrawingPainter.drawBorder(grid, CellRect(4, 1, 5, 4), style = BoxBorderStyle.HEAVY)
    assertThat(grid[4, 1].grapheme).isEqualTo("┃")
    assertThat(grid[4, 2].grapheme).isEqualTo("┃")
    assertThat(grid[4, 3].grapheme).isEqualTo("┃")
  }

  @Test
  fun fillRect_customGraphemeAndAttrs_fillsOnlyInsideRect() {
    val grid = CellGrid(columns = 5, rows = 4)
    val bg = TerminalColor.Rgb.of(15, 25, 35)
    val fg = TerminalColor.Rgb.of(240, 240, 240)
    val attrs = CellAttrs(dim = true)

    BoxDrawingPainter.fillRect(
      grid = grid,
      rect = CellRect(1, 1, 4, 3),
      bg = bg,
      fg = fg,
      fillGrapheme = "·",
      attrs = attrs,
    )

    val expected = Cell("·", fg = fg, bg = bg, attrs = attrs)
    for (r in 1 until 3) {
      for (c in 1 until 4) {
        assertThat(grid[c, r]).isEqualTo(expected)
      }
    }
    // Negative control: cells outside half-open [1, 4) x [1, 3) are untouched.
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[4, 2]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 3]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawFilledBox_standardRect_fillsInteriorAndDrawsBorderWithFillBg() {
    val grid = CellGrid(columns = 5, rows = 4)
    val borderFg = TerminalColor.Rgb.of(100, 200, 255)
    val fillBg = TerminalColor.Rgb.of(18, 22, 32)
    BoxDrawingPainter.drawFilledBox(
      grid = grid,
      rect = CellRect(1, 0, 5, 3),
      style = BoxBorderStyle.ROUNDED,
      borderFg = borderFg,
      fillBg = fillBg,
    )

    assertThat(grid[1, 0]).isEqualTo(Cell("╭", fg = borderFg, bg = fillBg))
    assertThat(grid[4, 2]).isEqualTo(Cell("╯", fg = borderFg, bg = fillBg))
    assertThat(grid[2, 1]).isEqualTo(Cell(" ", fg = borderFg, bg = fillBg))
    // Negative control: exterior remains empty.
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 3]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawBorder_offScreenHugeAndClippedRects_executesFastAndRespectsClip() {
    val grid = CellGrid(columns = 6, rows = 4)
    // Huge rect spanning Int.MIN_VALUE..Int.MAX_VALUE must clamp cleanly in O(grid).
    BoxDrawingPainter.drawBorder(
      grid,
      CellRect(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE),
    )
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)

    // Partially off-screen rect draws only visible edges.
    BoxDrawingPainter.drawBorder(grid, CellRect(-100, -100, 4, 3), style = BoxBorderStyle.SHARP)
    assertThat(grid[3, 2].grapheme).isEqualTo("┘")
    assertThat(grid[0, 2].grapheme).isEqualTo("─")
    assertThat(grid[3, 0].grapheme).isEqualTo("│")
    assertThat(grid[2, 1]).isEqualTo(Cell.EMPTY)

    // Active CellGrid clip restricts both fillRect and drawBorder.
    grid.reset()
    val bg = TerminalColor.Rgb.of(30, 60, 90)
    grid.pushClip(CellRect(2, 1, 5, 3))
    BoxDrawingPainter.drawFilledBox(grid, CellRect(0, 0, 6, 4), fillBg = bg)
    grid.popClip()

    assertThat(grid[2, 1].bg).isEqualTo(bg)
    // Negative control: cells outside active clip remain empty.
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[5, 3]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawBorder_wideCharsWithNullBackground_preservesAllColumnsBackgrounds() {
    val red = TerminalColor.Rgb.of(220, 40, 40)
    val green = TerminalColor.Rgb.of(40, 200, 80)
    val blue = TerminalColor.Rgb.of(30, 80, 220)
    val grid = CellGrid(columns = 6, rows = 4)
    for (row in listOf(0, 3)) {
      grid[0, row] = Cell(grapheme = "漢", bg = red, displayWidth = 2)
      grid[2, row] = Cell(grapheme = "字", bg = green, displayWidth = 2)
      grid[4, row] = Cell(grapheme = "文", bg = blue, displayWidth = 2)
    }

    BoxDrawingPainter.drawBorder(grid, CellRect(0, 0, 6, 4), bg = null)

    val expectedRowBgs = listOf(red, red, green, green, blue, blue)
    for (row in listOf(0, 3)) {
      for (col in 0 until 6) {
        assertThat(grid[col, row].bg).isEqualTo(expectedRowBgs[col])
      }
    }

    // 2-wide box vertical border preserves both halves of a wide character on middle rows.
    val narrow = CellGrid(columns = 4, rows = 3)
    narrow[0, 1] = Cell(grapheme = "漢", bg = red, displayWidth = 2)
    BoxDrawingPainter.drawBorder(narrow, CellRect(0, 0, 2, 3), bg = null)
    assertThat(narrow[0, 1].grapheme).isEqualTo("│")
    assertThat(narrow[1, 1].grapheme).isEqualTo("│")
    assertThat(narrow[0, 1].bg).isEqualTo(red)
    assertThat(narrow[1, 1].bg).isEqualTo(red)

    // Nx1 degenerate span also preserves wide-char continuation backgrounds.
    val singleRow = CellGrid(columns = 4, rows = 1)
    singleRow[0, 0] = Cell(grapheme = "漢", bg = green, displayWidth = 2)
    BoxDrawingPainter.drawBorder(singleRow, CellRect(0, 0, 4, 1), bg = null)
    assertThat(singleRow[0, 0].bg).isEqualTo(green)
    assertThat(singleRow[1, 0].bg).isEqualTo(green)
  }

  @Test
  fun fillRect_invalidFillGrapheme_throwsIllegalArgument() {
    val grid = CellGrid(columns = 4, rows = 2)
    val bg = TerminalColor.Rgb.of(20, 40, 60)
    val invalid = listOf("", "漢", "😀", "AB", "\u200B", "\u0301", "\n", "\u001b[31m")
    for (grapheme in invalid) {
      assertFailsWith<IllegalArgumentException> {
        BoxDrawingPainter.fillRect(grid, CellRect(0, 0, 2, 1), bg = bg, fillGrapheme = grapheme)
      }
      assertFailsWith<IllegalArgumentException> {
        BoxDrawingPainter.fillRect(grid, CellRect.EMPTY, bg = bg, fillGrapheme = grapheme)
      }
    }

    // Positive controls: single printable 1-column graphemes including combining marks succeed.
    BoxDrawingPainter.fillRect(grid, CellRect(0, 0, 2, 1), bg = bg, fillGrapheme = "·")
    BoxDrawingPainter.fillRect(grid, CellRect(2, 0, 4, 1), bg = bg, fillGrapheme = "e\u0301")
    assertThat(grid[0, 0].grapheme).isEqualTo("·")
    assertThat(grid[2, 0].grapheme).isEqualTo("e\u0301")
    assertThat(grid[2, 0].displayWidth).isEqualTo(1)
  }
}
