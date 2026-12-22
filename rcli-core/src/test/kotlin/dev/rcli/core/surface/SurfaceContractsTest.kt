package dev.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class SurfaceContractsTest {
  @Test
  fun cellEnforcesGraphemeAndContinuationInvariants() {
    assertThat(Cell.continuation().isContinuation).isTrue()
    assertFailsWith<IllegalArgumentException> {
      Cell(grapheme = "X", displayWidth = 0, isContinuation = true)
    }
    assertFailsWith<IllegalArgumentException> {
      Cell(grapheme = "", displayWidth = 1, isContinuation = false)
    }
    assertFailsWith<IllegalArgumentException> {
      Cell(grapheme = "A", displayWidth = 0, isContinuation = false)
    }
    assertFailsWith<IllegalArgumentException> {
      Cell(grapheme = "A", displayWidth = 3, isContinuation = false)
    }
  }

  @Test
  fun cellRectHandlesOverflowUnderflowAndIntersections() {
    val a = CellRect(2, 2, 6, 6)
    assertThat(a.intersect(CellRect(4, 3, 8, 5))).isEqualTo(CellRect(4, 3, 6, 5))
    // Touching edge (right == other.left) has zero overlap in half-open coordinates.
    assertThat(a.intersect(CellRect(6, 2, 10, 6))).isEqualTo(CellRect.EMPTY)
    assertThat(a.intersect(CellRect(0, 0, 1, 1))).isEqualTo(CellRect.EMPTY)

    // Int.MIN_VALUE right/bottom must not underflow in contains() or overflow in width/height.
    val minRight = CellRect(0, 0, Int.MIN_VALUE, 10)
    assertThat(minRight.isEmpty).isTrue()
    assertThat(minRight.width).isEqualTo(0)
    assertThat(minRight.contains(5, 5)).isFalse()

    // Spans exceeding Int.MAX_VALUE saturate cleanly instead of wrapping negative.
    val hugeSpan = CellRect(-10, -5, Int.MAX_VALUE, Int.MAX_VALUE)
    assertThat(hugeSpan.isEmpty).isFalse()
    assertThat(hugeSpan.width).isEqualTo(Int.MAX_VALUE)
    assertThat(hugeSpan.height).isEqualTo(Int.MAX_VALUE)
  }

  @Test
  fun graphicsLayerDefensivelyCopiesPixelsAndRejectsOverflowOrMismatch() {
    val source = ByteArray(2 * 2 * 4) { it.toByte() }
    val layerA =
      GraphicsLayer(
        id = 1,
        zIndex = -10,
        bounds = CellRect(1, 2, 4, 5),
        pixelWidth = 2,
        pixelHeight = 2,
        contentHash = 42L,
        rgbaPixels = source,
      )
    val layerB =
      GraphicsLayer(
        id = 1,
        zIndex = -10,
        bounds = CellRect(1, 2, 4, 5),
        pixelWidth = 2,
        pixelHeight = 2,
        contentHash = 42L,
        rgbaPixels = source.copyOf(),
      )

    source[0] = 99
    val copy = layerA.copyRgbaPixels()
    copy[1] = 88

    assertThat(layerA).isEqualTo(layerB)
    assertThat(layerA.hashCode()).isEqualTo(layerB.hashCode())
    assertThat(layerA.copyRgbaPixels()[0]).isEqualTo(0)
    assertThat(layerA.copyRgbaPixels()[1]).isEqualTo(1)

    assertFailsWith<IllegalArgumentException> {
      GraphicsLayer(
        id = 2,
        zIndex = 0,
        bounds = CellRect(0, 0, 1, 1),
        pixelWidth = 2,
        pixelHeight = 2,
        contentHash = 0L,
        rgbaPixels = ByteArray(8),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      GraphicsLayer(
        id = 2,
        zIndex = 0,
        bounds = CellRect(-1, 0, 2, 2),
        pixelWidth = 1,
        pixelHeight = 1,
        contentHash = 0L,
        rgbaPixels = ByteArray(4),
      )
    }
    // Huge dimensions must fail cleanly on pixel capacity check without Long overflow.
    assertFailsWith<IllegalArgumentException> {
      GraphicsLayer(
        id = 3,
        zIndex = 0,
        bounds = CellRect(0, 0, 1, 1),
        pixelWidth = 2_000_000_000,
        pixelHeight = 2_000_000_000,
        contentHash = 0L,
        rgbaPixels = ByteArray(4),
      )
    }
  }

  @Test
  fun terminalFrameIsImmutableAndUsesStructuralEquality() {
    val grid = CellGrid(columns = 2, rows = 1)
    grid[0, 0] = Cell("A")
    val layer =
      GraphicsLayer(
        id = 1,
        zIndex = -1,
        bounds = CellRect(0, 0, 1, 1),
        pixelWidth = 1,
        pixelHeight = 1,
        contentHash = 7L,
        rgbaPixels = ByteArray(4),
      )
    val mutableLayers = mutableListOf(layer)

    val frameA = TerminalFrame(grid.snapshot(), mutableLayers, CursorState(0, 0, visible = true))
    val frameB = TerminalFrame(grid.snapshot(), listOf(layer), CursorState(0, 0, visible = true))

    // Subsequent mutations to source grid and caller's list must not leak into frameA.
    grid[0, 0] = Cell("Z")
    mutableLayers.clear()

    assertThat(frameA).isEqualTo(frameB)
    assertThat(frameA.hashCode()).isEqualTo(frameB.hashCode())
    assertThat(frameA.grid[0, 0]).isEqualTo(Cell("A"))
    assertThat(frameA.graphicsLayers).containsExactly(layer)

    val frameC = TerminalFrame(grid.snapshot(), listOf(layer), CursorState(0, 0, visible = true))
    assertThat(frameA).isNotEqualTo(frameC)
  }

  @Test
  fun textScaleEnforcesOsc66Bounds() {
    assertThat(TextScale.NORMAL.isNormal).isTrue()
    assertThat(TextScale(scale = 2).isNormal).isFalse()
    assertThat(TextScale(scale = 7, numerator = 1, denominator = 2).isNormal).isFalse()

    assertFailsWith<IllegalArgumentException> { TextScale(scale = 0) }
    assertFailsWith<IllegalArgumentException> { TextScale(scale = 8) }
    assertFailsWith<IllegalArgumentException> { TextScale(numerator = 3, denominator = 2) }
  }
}
