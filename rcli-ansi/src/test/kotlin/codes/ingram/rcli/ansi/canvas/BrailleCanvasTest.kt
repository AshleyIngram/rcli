package codes.ingram.rcli.ansi.canvas

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class BrailleCanvasTest {
  @Test
  fun constructor_validAndZeroDimensions_computesPixelResolution() {
    val canvas = BrailleCanvas(columns = 5, rows = 3)
    assertThat(canvas.pixelWidth).isEqualTo(10)
    assertThat(canvas.pixelHeight).isEqualTo(12)

    val empty = BrailleCanvas(columns = 0, rows = 0)
    assertThat(empty.pixelWidth).isEqualTo(0)
    assertThat(empty.pixelHeight).isEqualTo(0)
    empty.setDot(0, 0)
    assertThat(empty.getDot(0, 0)).isFalse()
  }

  @Test
  fun constructor_negativeOrOverflowDimensions_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { BrailleCanvas(-1, 2) }
    assertFailsWith<IllegalArgumentException> { BrailleCanvas(2, -1) }
    assertFailsWith<IllegalArgumentException> { BrailleCanvas(2_000, 2_000) }
    assertFailsWith<IllegalArgumentException> { BrailleCanvas(Int.MAX_VALUE, 0) }
    assertFailsWith<IllegalArgumentException> { BrailleCanvas(0, Int.MAX_VALUE) }
  }

  @Test
  fun setDot_allEightSubCellPositions_matchesIsoBrailleBitMapping() {
    val expected =
      listOf(
        Triple(0, 0, '\u2801'),
        Triple(0, 1, '\u2802'),
        Triple(0, 2, '\u2804'),
        Triple(0, 3, '\u2840'),
        Triple(1, 0, '\u2808'),
        Triple(1, 1, '\u2810'),
        Triple(1, 2, '\u2820'),
        Triple(1, 3, '\u2880'),
      )
    val canvas = BrailleCanvas(columns = 1, rows = 1)
    for ((x, y, ch) in expected) {
      canvas.clear()
      canvas.setDot(x, y)
      assertThat(canvas.getDot(x, y)).isTrue()
      assertThat(canvas.cellChar(0, 0)).isEqualTo(ch)
    }

    canvas.clear()
    for (x in 0..1) {
      for (y in 0..3) {
        canvas.setDot(x, y)
      }
    }
    assertThat(canvas.cellChar(0, 0)).isEqualTo('\u28FF')
  }

  @Test
  fun setDot_outOfBoundsCoordinates_ignoredSilently() {
    val canvas = BrailleCanvas(columns = 2, rows = 2)
    canvas.setDot(-1, 0)
    canvas.setDot(0, -1)
    canvas.setDot(4, 0)
    canvas.setDot(0, 8)
    assertThat(canvas.getDot(-1, 0)).isFalse()
    assertThat(canvas.getDot(4, 0)).isFalse()
    assertThat(canvas.getDot(0, 8)).isFalse()
    for (r in 0 until 2) {
      for (c in 0 until 2) {
        assertThat(canvas.cellChar(c, r)).isEqualTo('\u2800')
      }
    }
  }

  @Test
  fun clearDot_lastDotCleared_resetsMaskAndCellColor() {
    val red = TerminalColor.Rgb.of(255, 0, 0)
    val blue = TerminalColor.Rgb.of(0, 0, 255)
    val canvas = BrailleCanvas(columns = 1, rows = 1)
    canvas.setDot(0, 0, red)
    canvas.setDot(1, 0)
    canvas.clearDot(0, 0)
    assertThat(canvas.getDot(0, 0)).isFalse()
    assertThat(canvas.getDot(1, 0)).isTrue()

    // Color remains red while at least one dot stays set in the cell.
    val gridWhileSet = CellGrid(1, 1)
    canvas.compositeOnto(gridWhileSet, defaultFg = blue)
    assertThat(gridWhileSet[0, 0].fg).isEqualTo(red)

    // Clearing the last dot resets stored cell color so subsequent uncolored dots use defaultFg.
    canvas.clearDot(1, 0)
    assertThat(canvas.cellChar(0, 0)).isEqualTo('\u2800')
    canvas.setDot(0, 1)
    val gridAfterReset = CellGrid(1, 1)
    canvas.compositeOnto(gridAfterReset, defaultFg = blue)
    assertThat(gridAfterReset[0, 0].fg).isEqualTo(blue)
  }

  @Test
  fun cellChar_outOfBoundsCell_throwsIndexOutOfBounds() {
    val canvas = BrailleCanvas(columns = 2, rows = 2)
    assertFailsWith<IndexOutOfBoundsException> { canvas.cellChar(-1, 0) }
    assertFailsWith<IndexOutOfBoundsException> { canvas.cellChar(2, 0) }
    assertFailsWith<IndexOutOfBoundsException> { canvas.cellChar(0, -1) }
    assertFailsWith<IndexOutOfBoundsException> { canvas.cellChar(0, 2) }
  }

  @Test
  fun compositeOnto_sparseCanvas_preservesEmptyCellsAndBackground() {
    val grid = CellGrid(columns = 3, rows = 2)
    val bgColor = TerminalColor.Rgb.of(10, 20, 30)
    val dotColor = TerminalColor.Rgb.of(240, 200, 40)
    grid[0, 0] = Cell("A", fg = TerminalColor.Default, bg = bgColor)
    grid[1, 0] = Cell("B", fg = TerminalColor.Default, bg = bgColor)

    val canvas = BrailleCanvas(columns = 3, rows = 2)
    canvas.setDot(0, 0, dotColor)
    val attrs = CellAttrs(bold = true)
    canvas.compositeOnto(grid, attrs = attrs, preserveBackground = true)

    assertThat(grid[0, 0]).isEqualTo(Cell("\u2801", fg = dotColor, bg = bgColor, attrs = attrs))
    // Negative control: empty Braille cells must NOT overwrite underlying text.
    assertThat(grid[1, 0]).isEqualTo(Cell("B", fg = TerminalColor.Default, bg = bgColor))

    canvas.compositeOnto(grid, preserveBackground = false)
    assertThat(grid[0, 0].bg).isEqualTo(TerminalColor.Default)
  }

  @Test
  fun compositeOnto_activeClipAndOffsets_respectsClipAndAvoidsOverflow() {
    val grid = CellGrid(columns = 4, rows = 3)
    val canvas = BrailleCanvas(columns = 3, rows = 2)
    canvas.setDot(0, 0)
    canvas.setDot(2, 0)
    canvas.setDot(4, 4)

    grid.pushClip(CellRect(left = 1, top = 0, right = 3, bottom = 2))
    canvas.compositeOnto(grid, originCol = 1, originRow = 0)
    grid.popClip()

    assertThat(grid[1, 0].grapheme).isEqualTo("\u2801")
    assertThat(grid[2, 0].grapheme).isEqualTo("\u2801")
    // Negative control: cell at (3, 1) was outside active clip [1, 3) x [0, 2).
    assertThat(grid[3, 1]).isEqualTo(Cell.EMPTY)

    // Extreme origin offsets must not overflow or throw.
    canvas.compositeOnto(grid, originCol = Int.MAX_VALUE, originRow = 0)
    canvas.compositeOnto(grid, originCol = Int.MIN_VALUE, originRow = 0)
    canvas.compositeOnto(grid, originCol = -2, originRow = -1)
    assertThat(grid[0, 0].grapheme).isEqualTo("\u2801")
  }

  @Test
  fun compositeOnto_overwritingWideCharContinuation_cleansUpWideLeader() {
    val grid = CellGrid(columns = 4, rows = 1)
    val bg = TerminalColor.Rgb.of(40, 50, 60)
    grid[1, 0] = Cell(grapheme = "漢", bg = bg, displayWidth = 2)

    val canvas = BrailleCanvas(columns = 1, rows = 1)
    canvas.setDot(0, 0)
    canvas.compositeOnto(grid, originCol = 2, originRow = 0, preserveBackground = true)

    assertThat(grid[1, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 0].grapheme).isEqualTo("\u2801")
    assertThat(grid[2, 0].bg).isEqualTo(bg)
  }

  @Test
  fun compositeOnto_wideCharBothColumns_preservesBackgroundOnContinuation() {
    val blue = TerminalColor.Rgb.of(30, 80, 220)
    val green = TerminalColor.Rgb.of(40, 190, 90)
    val red = TerminalColor.Rgb.of(220, 40, 40)
    val grid = CellGrid(columns = 6, rows = 1)
    grid[1, 0] = Cell(grapheme = "漢", bg = blue, displayWidth = 2)
    grid[3, 0] = Cell(grapheme = "字", bg = green, displayWidth = 2)

    val canvas = BrailleCanvas(columns = 6, rows = 1)
    for (col in 1..4) canvas.setDot(col * 2, 0, red)
    canvas.compositeOnto(grid, originCol = 0, originRow = 0, preserveBackground = true)

    assertThat(grid[1, 0].bg).isEqualTo(blue)
    assertThat(grid[2, 0].bg).isEqualTo(blue)
    assertThat(grid[3, 0].bg).isEqualTo(green)
    assertThat(grid[4, 0].bg).isEqualTo(green)
    for (col in 1..4) assertThat(grid[col, 0].grapheme).isEqualTo("\u2801")

    // Negative control: preserveBackground = false resets both leader and continuation to Default.
    val resetGrid = CellGrid(columns = 4, rows = 1)
    resetGrid[1, 0] = Cell(grapheme = "漢", bg = blue, displayWidth = 2)
    canvas.compositeOnto(resetGrid, originCol = 0, originRow = 0, preserveBackground = false)
    assertThat(resetGrid[1, 0].bg).isEqualTo(TerminalColor.Default)
    assertThat(resetGrid[2, 0].bg).isEqualTo(TerminalColor.Default)
  }

  @Test
  fun compositeOnto_overlappingBrailleCells_mergesDotMasksWhenPreservingBackground() {
    val red = TerminalColor.Rgb.of(220, 40, 40)
    val blue = TerminalColor.Rgb.of(40, 80, 220)
    val grid = CellGrid(columns = 2, rows = 1)

    val first = BrailleCanvas(columns = 2, rows = 1)
    first.setDot(0, 0, red) // bit 0x01
    first.compositeOnto(grid, preserveBackground = true)

    val second = BrailleCanvas(columns = 2, rows = 1)
    second.setDot(1, 3, blue) // bit 0x80
    second.compositeOnto(grid, preserveBackground = true)

    // Both dots preserved in merged mask (0x01 | 0x80 = 0x81) with incoming fg color.
    assertThat(grid[0, 0].grapheme).isEqualTo("\u2881")
    assertThat(grid[0, 0].fg).isEqualTo(blue)

    // Negative control 1: non-Braille text cell is overwritten normally without corrupting code
    // point.
    grid[1, 0] = Cell(grapheme = "A", fg = red)
    val overText = BrailleCanvas(columns = 2, rows = 1)
    overText.setDot(2, 0, blue) // col 1, bit 0x01
    overText.compositeOnto(grid, preserveBackground = true)
    assertThat(grid[1, 0].grapheme).isEqualTo("\u2801")

    // Negative control 2: preserveBackground = false replaces existing Braille mask instead of
    // merging.
    val replace = BrailleCanvas(columns = 2, rows = 1)
    replace.setDot(1, 0, red) // bit 0x08
    replace.compositeOnto(grid, preserveBackground = false)
    assertThat(grid[0, 0].grapheme).isEqualTo("\u2808")

    // Negative control 3: non-Braille incoming char is returned unchanged over an existing Braille
    // cell.
    assertThat(mergeBrailleChar('X', "\u28FF")).isEqualTo('X')
  }
}
