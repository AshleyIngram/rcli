package dev.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class SurfaceContractsTest {
  @Test
  fun graphicsLayerDefensivelyCopiesPixelsAndValidatesByteLength() {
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

    // Mutating caller's input array or returned copy must not corrupt layer state.
    source[0] = 99
    val copy = layerA.copyRgbaPixels()
    copy[1] = 88

    assertThat(layerA).isEqualTo(layerB)
    assertThat(layerA.hashCode()).isEqualTo(layerB.hashCode())
    assertThat(layerA.copyRgbaPixels()[0]).isEqualTo(0)
    assertThat(layerA.copyRgbaPixels()[1]).isEqualTo(1)

    // Wrong buffer size or empty/negative bounds must fail fast.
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

  @Test
  fun cellRectIntersectionHandlesOverlapDisjointAndTouchingEdges() {
    val a = CellRect(2, 2, 6, 6)
    assertThat(a.intersect(CellRect(4, 3, 8, 5))).isEqualTo(CellRect(4, 3, 6, 5))
    // Touching edge (right == other.left) has zero overlap in half-open coordinates.
    assertThat(a.intersect(CellRect(6, 2, 10, 6))).isEqualTo(CellRect.EMPTY)
    assertThat(a.intersect(CellRect(0, 0, 1, 1))).isEqualTo(CellRect.EMPTY)
  }
}
