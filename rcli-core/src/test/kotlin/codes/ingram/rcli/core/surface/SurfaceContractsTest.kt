package codes.ingram.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class SurfaceContractsTest {
  @Test
  fun rgbOf_validAndOutOfRangeChannels_packsUnsignedAndRejectsInvalid() {
    val opaque = TerminalColor.Rgb.of(red = 0x12, green = 0x34, blue = 0x56, alpha = 255)
    assertThat(opaque.alpha).isEqualTo(255)
    assertThat(opaque.red).isEqualTo(0x12)
    assertThat(opaque.green).isEqualTo(0x34)
    assertThat(opaque.blue).isEqualTo(0x56)
    assertThat(opaque.argb).isEqualTo(0xFF123456.toInt())

    val translucent = TerminalColor.Rgb.of(red = 0, green = 255, blue = 128, alpha = 0)
    assertThat(translucent.alpha).isEqualTo(0)
    assertThat(translucent.green).isEqualTo(255)
    assertThat(translucent.blue).isEqualTo(128)

    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(-1, 0, 0) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(256, 0, 0) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(0, -1, 0) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(0, 256, 0) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(0, 0, -1) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(0, 0, 256) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(0, 0, 0, alpha = -1) }
    assertFailsWith<IllegalArgumentException> { TerminalColor.Rgb.of(0, 0, 0, alpha = 256) }
  }

  @Test
  fun cell_invalidGraphemeOrContinuation_throwsIllegalArgument() {
    assertThat(Cell.continuation().isContinuation).isTrue()
    assertFailsWith<IllegalArgumentException> {
      Cell(grapheme = "X", displayWidth = 0, isContinuation = true)
    }
    assertFailsWith<IllegalArgumentException> {
      Cell(grapheme = "", displayWidth = 1, isContinuation = true)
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
  fun cellRect_intersectionsAndExtremes_clampsWithoutOverflow() {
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
  fun graphicsLayer_mutatedInputAndOutput_preservesValueEquality() {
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
    assertThat(layerA.toString()).contains("id=1")
    assertThat(layerA.toString()).contains("zIndex=-10")
  }

  @Test
  fun graphicsLayer_invalidBoundsOrDimensions_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> {
      GraphicsLayer(
        id = 2,
        zIndex = 0,
        bounds = CellRect.EMPTY,
        pixelWidth = 1,
        pixelHeight = 1,
        contentHash = 0L,
        rgbaPixels = ByteArray(4),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      GraphicsLayer(
        id = 2,
        zIndex = 0,
        bounds = CellRect(0, 0, 1, 1),
        pixelWidth = 0,
        pixelHeight = 1,
        contentHash = 0L,
        rgbaPixels = ByteArray(0),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      GraphicsLayer(
        id = 2,
        zIndex = 0,
        bounds = CellRect(0, 0, 1, 1),
        pixelWidth = 1,
        pixelHeight = -1,
        contentHash = 0L,
        rgbaPixels = ByteArray(4),
      )
    }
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
  fun cursorState_negativeCoordinates_throwsIllegalArgument() {
    val valid = CursorState(col = 0, row = 0, visible = false)
    assertThat(valid.col).isEqualTo(0)
    assertFailsWith<IllegalArgumentException> { CursorState(col = -1, row = 0, visible = true) }
    assertFailsWith<IllegalArgumentException> { CursorState(col = 0, row = -1, visible = true) }
  }

  @Test
  fun terminalFrame_unsortedMutableLayers_stablyZOrdersAndIsolates() {
    val grid = CellGrid(columns = 2, rows = 1)
    grid[0, 0] = Cell("A")
    val topLayer = layer(id = 10, zIndex = 5)
    val sameZFirst = layer(id = 1, zIndex = -1)
    val sameZSecond = layer(id = 2, zIndex = -1)
    val bottomLayer = layer(id = 3, zIndex = -10)
    val mutableLayers = mutableListOf(topLayer, sameZFirst, bottomLayer, sameZSecond)

    val frameA = TerminalFrame(grid.snapshot(), mutableLayers, CursorState(0, 0, visible = true))
    val frameB =
      TerminalFrame(
        grid.snapshot(),
        listOf(bottomLayer, sameZFirst, sameZSecond, topLayer),
        CursorState(0, 0, visible = true),
      )

    // Subsequent mutations to source grid and caller's list must not leak into frameA.
    grid[0, 0] = Cell("Z")
    mutableLayers.clear()

    // Layers must be stably sorted by zIndex (preserving insertion order for equal zIndex).
    assertThat(frameA.graphicsLayers)
      .containsExactly(bottomLayer, sameZFirst, sameZSecond, topLayer)
      .inOrder()
    assertThat(frameA).isEqualTo(frameB)
    assertThat(frameA.hashCode()).isEqualTo(frameB.hashCode())
    assertThat(frameA.grid[0, 0]).isEqualTo(Cell("A"))

    val frameC =
      TerminalFrame(grid.snapshot(), listOf(bottomLayer), CursorState(0, 0, visible = true))
    assertThat(frameA).isNotEqualTo(frameC)
  }

  @Test
  fun textScale_positiveAndInvalidFactors_validatesAndDetectsNormal() {
    assertThat(TextScale.NORMAL.isNormal).isTrue()
    assertThat(TextScale(1.0f)).isEqualTo(TextScale.NORMAL)
    assertThat(TextScale(0.5f).isNormal).isFalse()
    assertThat(TextScale(2.0f).isNormal).isFalse()

    assertFailsWith<IllegalArgumentException> { TextScale(0f) }
    assertFailsWith<IllegalArgumentException> { TextScale(-0.0f) }
    assertFailsWith<IllegalArgumentException> { TextScale(-1.5f) }
    assertFailsWith<IllegalArgumentException> { TextScale(Float.NaN) }
    assertFailsWith<IllegalArgumentException> { TextScale(Float.POSITIVE_INFINITY) }
    assertFailsWith<IllegalArgumentException> { TextScale(Float.NEGATIVE_INFINITY) }
  }

  private fun layer(id: Int, zIndex: Int): GraphicsLayer =
    GraphicsLayer(
      id = id,
      zIndex = zIndex,
      bounds = CellRect(0, 0, 1, 1),
      pixelWidth = 1,
      pixelHeight = 1,
      contentHash = id.toLong(),
      rgbaPixels = ByteArray(4),
    )
}
