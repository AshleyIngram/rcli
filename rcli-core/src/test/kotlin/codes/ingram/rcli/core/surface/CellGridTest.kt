package codes.ingram.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class CellGridTest {
  @Test
  fun cellGrid_negativeOverflowAndZeroDims_validatesBounds() {
    assertFailsWith<IllegalArgumentException> { CellGrid(columns = -1, rows = 4) }
    assertFailsWith<IllegalArgumentException> { CellGrid(columns = 4, rows = -1) }
    assertFailsWith<IllegalArgumentException> { CellGrid(columns = 65_536, rows = 65_536) }
    assertFailsWith<IllegalArgumentException> { CellGrid(columns = 50_000, rows = 50_000) }

    val zeroByZero = CellGrid(columns = 0, rows = 0)
    assertThat(zeroByZero.currentClip.isEmpty).isTrue()
    assertThat(zeroByZero.snapshot().diffFrom(null)).isEmpty()
    assertFailsWith<IndexOutOfBoundsException> { zeroByZero[0, 0] }

    val threeByZero = CellGrid(columns = 3, rows = 0)
    threeByZero[0, 0] = Cell("A") // clipped no-op
    assertThat(threeByZero.diffFrom(null)).isEmpty()
  }

  @Test
  fun get_outOfBoundsCoordinates_throwsIndexOutOfBounds() {
    val grid = CellGrid(columns = 3, rows = 2)
    assertFailsWith<IndexOutOfBoundsException> { grid[-1, 0] }
    assertFailsWith<IndexOutOfBoundsException> { grid[3, 0] }
    assertFailsWith<IndexOutOfBoundsException> { grid[0, 2] }
    val snap = grid.snapshot()
    assertFailsWith<IndexOutOfBoundsException> { snap[3, 0] }
  }

  @Test
  fun pushClip_nestedIntersectingRects_blocksOutOfClipWrites() {
    val grid = CellGrid(columns = 6, rows = 4)
    grid.pushClip(CellRect(1, 1, 5, 4))
    // Nested clip expands beyond parent on top/right, but intersection must never widen parent.
    grid.pushClip(CellRect(2, 0, 6, 3))
    assertThat(grid.currentClip).isEqualTo(CellRect(2, 1, 5, 3))

    val cell = Cell("X")
    grid[2, 1] = cell // inside clip
    grid[1, 1] = cell // outside inner clip (negative control)
    grid[5, 2] = cell // right boundary exclusive (negative control)
    grid[2, 3] = cell // bottom boundary exclusive (negative control)

    assertThat(grid[2, 1]).isEqualTo(cell)
    assertThat(grid[1, 1]).isEqualTo(Cell.EMPTY)
    assertThat(grid[5, 2]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 3]).isEqualTo(Cell.EMPTY)

    grid.popClip()
    assertThat(grid.currentClip).isEqualTo(CellRect(1, 1, 5, 4))
    grid[1, 1] = cell
    assertThat(grid[1, 1]).isEqualTo(cell)

    grid.popClip()
    assertThat(grid.currentClip).isEqualTo(CellRect(0, 0, 6, 4))
    assertFailsWith<IllegalStateException> { grid.popClip() }
  }

  @Test
  fun set_wideCharOverlaps_clearsOrphanedPartnerCells() {
    val grid = CellGrid(columns = 5, rows = 1)
    val bg = TerminalColor.Rgb.of(10, 20, 30)
    val wideA = Cell(grapheme = "漢", bg = bg, displayWidth = 2)
    val wideB = Cell(grapheme = "字", displayWidth = 2)

    grid[1, 0] = wideA
    assertThat(grid[1, 0]).isEqualTo(wideA)
    assertThat(grid[2, 0]).isEqualTo(Cell.continuation(bg = bg))

    // Passing a continuation cell directly must be a no-op (negative control).
    grid[1, 0] = Cell.continuation()
    assertThat(grid[1, 0]).isEqualTo(wideA)

    // Overwriting the leading cell with a 1-column cell must clear the orphaned continuation cell.
    grid[1, 0] = Cell("L")
    assertThat(grid[1, 0]).isEqualTo(Cell("L"))
    assertThat(grid[2, 0]).isEqualTo(Cell.EMPTY)

    // Overwriting the trailing continuation cell must clear the orphaned leading cell.
    grid[1, 0] = wideA
    grid[2, 0] = Cell("A")
    assertThat(grid[1, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 0]).isEqualTo(Cell("A"))

    // Two adjacent wide chars [0..1] and [2..3]; writing a wide char at [1..2] clears both halves.
    grid[0, 0] = wideA
    grid[2, 0] = wideB
    grid[1, 0] = Cell(grapheme = "語", displayWidth = 2)
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[1, 0]).isEqualTo(Cell(grapheme = "語", displayWidth = 2))
    assertThat(grid[2, 0]).isEqualTo(Cell.continuation())
    assertThat(grid[3, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun set_wideCharExceedsClip_dropsWriteWithoutClobbering() {
    val grid = CellGrid(columns = 4, rows = 1)
    val existingEdge = Cell("X")
    val existingClip = Cell("Y")
    val outsideClip = Cell("Z")
    grid[3, 0] = existingEdge
    grid[1, 0] = existingClip
    grid[2, 0] = outsideClip

    val wide = Cell(grapheme = "漢", displayWidth = 2)

    grid[3, 0] = wide
    assertThat(grid[3, 0]).isEqualTo(existingEdge)

    grid.pushClip(CellRect(0, 0, 2, 1))
    grid[1, 0] = wide
    assertThat(grid[1, 0]).isEqualTo(existingClip)
    assertThat(grid[2, 0]).isEqualTo(outsideClip)
  }

  @Test
  fun diffFrom_sameNullAndResizedGrids_emitsMinimalOrFullDiff() {
    val grid = CellGrid(columns = 3, rows = 2)
    grid[1, 0] = Cell("H")
    val previous = grid.snapshot()

    // Null previous emits every cell in row-major order.
    assertThat(previous.diffFrom(null)).hasSize(6)

    // Negative control: identical snapshot yields no changes.
    assertThat(grid.diffFrom(previous)).isEmpty()
    assertThat(grid.snapshot().diffFrom(previous)).isEmpty()

    grid[2, 1] = Cell("!")
    assertThat(grid.diffFrom(previous)).containsExactly(CellChange(2, 1, Cell("!")))
    assertThat(previous[2, 1]).isEqualTo(Cell.EMPTY)

    // Resized grid triggers full row-major diff.
    val resized = CellGrid(columns = 2, rows = 2)
    resized[0, 1] = Cell("Z")
    val fullDiff = resized.diffFrom(previous)
    assertThat(fullDiff)
      .containsExactly(
        CellChange(0, 0, Cell.EMPTY),
        CellChange(1, 0, Cell.EMPTY),
        CellChange(0, 1, Cell("Z")),
        CellChange(1, 1, Cell.EMPTY),
      )
      .inOrder()
  }

  @Test
  fun clearClippedAndReset_clipEdgesAndInvalidFills_clearsAndValidates() {
    val grid = CellGrid(columns = 4, rows = 1)
    grid[0, 0] = Cell("漢", displayWidth = 2) // occupies 0..1
    grid[2, 0] = Cell("字", displayWidth = 2) // occupies 2..3

    // Clip [1, 3) splits BOTH the left wide char (col 1) and right wide char (col 2).
    grid.pushClip(CellRect(1, 0, 3, 1))
    grid.clearClipped(Cell("."))
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[1, 0]).isEqualTo(Cell("."))
    assertThat(grid[2, 0]).isEqualTo(Cell("."))
    assertThat(grid[3, 0]).isEqualTo(Cell.EMPTY)

    // Empty clip must be a no-op (negative control).
    grid.pushClip(CellRect.EMPTY)
    grid.clearClipped(Cell("#"))
    assertThat(grid[1, 0]).isEqualTo(Cell("."))

    // Invalid fills must fail fast.
    assertFailsWith<IllegalArgumentException> { grid.clearClipped(Cell("漢", displayWidth = 2)) }
    assertFailsWith<IllegalArgumentException> { grid.clearClipped(Cell.continuation()) }
    assertFailsWith<IllegalArgumentException> { grid.reset(Cell("漢", displayWidth = 2)) }

    // reset() clears the entire clip stack back to root and fills all cells.
    grid.reset(Cell("_"))
    assertThat(grid.currentClip).isEqualTo(CellRect(0, 0, 4, 1))
    assertThat(grid[0, 0]).isEqualTo(Cell("_"))
    assertThat(grid[3, 0]).isEqualTo(Cell("_"))
  }
}
