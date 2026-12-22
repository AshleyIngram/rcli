package dev.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class CellGridTest {
  @Test
  fun clipStackIntersectsNestedRectsAndBlocksOutOfBoundsWrites() {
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
  fun wideCharacterWritesContinuationAndCleansUpOverlapsFromEitherHalf() {
    val grid = CellGrid(columns = 5, rows = 1)
    val bg = TerminalColor.Rgb.of(10, 20, 30)
    val wide = Cell(grapheme = "漢", bg = bg, displayWidth = 2)

    grid[1, 0] = wide
    assertThat(grid[1, 0]).isEqualTo(wide)
    assertThat(grid[2, 0]).isEqualTo(Cell.continuation(bg = bg))

    // Overwriting the trailing continuation cell must clear the orphaned leading cell.
    grid[2, 0] = Cell("A")
    assertThat(grid[1, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 0]).isEqualTo(Cell("A"))

    // Write wide again, then overwrite the leading cell; trailing continuation must clear.
    grid[1, 0] = wide
    grid[1, 0] = Cell("B")
    assertThat(grid[1, 0]).isEqualTo(Cell("B"))
    assertThat(grid[2, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun wideCharacterDroppedWhenTrailingColumnExceedsClip() {
    val grid = CellGrid(columns = 4, rows = 1)
    val wide = Cell(grapheme = "漢", displayWidth = 2)

    // Column 3 has no column 4 for the trailing half, so the write must be dropped.
    grid[3, 0] = wide
    assertThat(grid[3, 0]).isEqualTo(Cell.EMPTY)

    grid.pushClip(CellRect(0, 0, 2, 1))
    grid[1, 0] = wide
    assertThat(grid[1, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[2, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun diffFromEmitsMinimalChangesAndFullRedrawOnResize() {
    val previous = CellGrid(columns = 3, rows = 2)
    previous[1, 0] = Cell("H")
    val current = previous.snapshot()

    // Negative control: identical grids yield no changes.
    assertThat(current.diffFrom(previous)).isEmpty()

    current[2, 1] = Cell("!")
    assertThat(current.diffFrom(previous)).containsExactly(CellChange(2, 1, Cell("!")))
    // Snapshot isolation: mutating current must not mutate previous.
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
  fun clearClippedRespectsActiveClipAndCleansWideOverlaps() {
    val grid = CellGrid(columns = 4, rows = 2)
    grid[0, 0] = Cell("漢", displayWidth = 2)
    grid[3, 0] = Cell("K")

    // Clip covers col 1..3 (splitting the wide char at cols 0..1).
    grid.pushClip(CellRect(1, 0, 3, 1))
    grid.clearClipped(Cell("."))

    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(grid[1, 0]).isEqualTo(Cell("."))
    assertThat(grid[2, 0]).isEqualTo(Cell("."))
    assertThat(grid[3, 0]).isEqualTo(Cell("K"))
  }
}
