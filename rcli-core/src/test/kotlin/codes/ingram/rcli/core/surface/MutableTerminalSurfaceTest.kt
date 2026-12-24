package codes.ingram.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class MutableTerminalSurfaceTest {
  @Test
  fun buildFrame_afterGridLayersAndCursorWrites_returnsIsolatedZSortedSnapshot() {
    val surface = MutableTerminalSurface(columns = 4, rows = 2)
    val cellA = Cell("A", fg = TerminalColor.Rgb.of(255, 0, 0))
    surface.grid[1, 0] = cellA
    val layerHigh = sampleLayer(id = 1, zIndex = 2)
    val layerLow = sampleLayer(id = 2, zIndex = -1)
    val layerMid = sampleLayer(id = 3, zIndex = 0)
    surface.addGraphicsLayer(layerHigh)
    surface.addGraphicsLayer(layerLow)
    surface.addGraphicsLayer(layerMid)
    val cursor = CursorState(col = 2, row = 1, visible = true)
    surface.setCursor(cursor)

    val frame = surface.buildFrame()

    // Mutate and reset the surface after capturing the frame.
    surface.grid[1, 0] = Cell("Z")
    surface.addGraphicsLayer(sampleLayer(id = 4, zIndex = 5))
    surface.setCursor(CursorState(col = 0, row = 0, visible = false))
    surface.reset()

    assertThat(frame.grid[1, 0]).isEqualTo(cellA)
    assertThat(frame.graphicsLayers).containsExactly(layerLow, layerMid, layerHigh).inOrder()
    assertThat(frame.cursor).isEqualTo(cursor)
  }

  @Test
  fun reset_validFillCell_resetsGridClipLayersAndCursor() {
    val surface = MutableTerminalSurface(columns = 3, rows = 2)
    val fill = Cell(".", bg = TerminalColor.Rgb.of(10, 20, 30))
    surface.grid.pushClip(CellRect(0, 0, 1, 1))
    surface.grid[0, 0] = Cell("X")
    surface.addGraphicsLayer(sampleLayer(id = 10, zIndex = 0))
    surface.setCursor(CursorState(col = 1, row = 1, visible = true))

    surface.reset(fill)
    val frame = surface.buildFrame()

    assertThat(surface.grid.currentClip).isEqualTo(CellRect(0, 0, 3, 2))
    assertThat(frame.grid[0, 0]).isEqualTo(fill)
    assertThat(frame.grid[2, 1]).isEqualTo(fill)
    assertThat(frame.graphicsLayers).isEmpty()
    assertThat(frame.cursor).isNull()
  }

  @Test
  fun reset_invalidContinuationOrWideFill_throwsAndPreservesSurfaceState() {
    val surface = MutableTerminalSurface(columns = 4, rows = 2)
    val originalCell = Cell("K")
    val clip = CellRect(0, 0, 2, 1)
    val layer = sampleLayer(id = 7, zIndex = 1)
    val cursor = CursorState(col = 1, row = 0, visible = true)
    surface.grid[0, 0] = originalCell
    surface.grid.pushClip(clip)
    surface.addGraphicsLayer(layer)
    surface.setCursor(cursor)

    assertFailsWith<IllegalArgumentException> { surface.reset(Cell.continuation()) }
    assertFailsWith<IllegalArgumentException> { surface.reset(Cell("界", displayWidth = 2)) }

    // Negative control: failed reset must leave grid, clip stack, layers, and cursor untouched.
    val frame = surface.buildFrame()
    assertThat(surface.grid.currentClip).isEqualTo(clip)
    assertThat(frame.grid[0, 0]).isEqualTo(originalCell)
    assertThat(frame.graphicsLayers).containsExactly(layer)
    assertThat(frame.cursor).isEqualTo(cursor)
  }

  @Test
  fun constructor_negativeOrZeroDimensions_rejectsNegativeAndAcceptsZero() {
    assertFailsWith<IllegalArgumentException> { MutableTerminalSurface(-1, 2) }
    assertFailsWith<IllegalArgumentException> { MutableTerminalSurface(2, -1) }

    val empty = MutableTerminalSurface(0, 0)
    val frame = empty.buildFrame()
    assertThat(frame.grid.columns).isEqualTo(0)
    assertThat(frame.grid.rows).isEqualTo(0)
    assertThat(frame.graphicsLayers).isEmpty()
    assertThat(frame.cursor).isNull()
  }
}

private fun sampleLayer(id: Int, zIndex: Int): GraphicsLayer =
  GraphicsLayer(
    id = id,
    zIndex = zIndex,
    bounds = CellRect(0, 0, 1, 1),
    pixelWidth = 1,
    pixelHeight = 1,
    contentHash = id.toLong(),
    rgbaPixels = byteArrayOf(1, 2, 3, 4),
  )
