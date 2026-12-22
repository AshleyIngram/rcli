package dev.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalMetricsTest {
  @Test
  fun pixelAndCellConversionsHandleBoundariesAndOverflowToInfinity() {
    val metrics =
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 8f, cellPixelHeight = 16f)

    assertThat(metrics.viewportPixelWidth).isEqualTo(640f)
    assertThat(metrics.viewportPixelHeight).isEqualTo(384f)
    assertThat(metrics.pxToCol(0f)).isEqualTo(0)
    assertThat(metrics.pxToCol(7.99f)).isEqualTo(0)
    assertThat(metrics.pxToCol(8f)).isEqualTo(1)
    assertThat(metrics.pxToCol(-0.1f)).isEqualTo(-1)
    assertThat(metrics.pxToRow(31.99f)).isEqualTo(1)
    assertThat(metrics.pxToRow(32f)).isEqualTo(2)

    // Non-finite coordinates and finite coordinates overflowing division must return 0.
    assertThat(metrics.pxToCol(Float.NaN)).isEqualTo(0)
    assertThat(metrics.pxToRow(Float.POSITIVE_INFINITY)).isEqualTo(0)
    val subPixel =
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 0.5f, cellPixelHeight = 0.5f)
    assertThat(subPixel.pxToCol(Float.MAX_VALUE)).isEqualTo(0)
    assertThat(subPixel.pxToRow(-Float.MAX_VALUE)).isEqualTo(0)

    assertThat(metrics.cellCenterX(2)).isEqualTo(20f)
    assertThat(metrics.cellCenterY(1)).isEqualTo(24f)
  }

  @Test
  fun pxRectToCellRectClampsToViewportAndRejectsDegenerateOrOutsideRects() {
    val metrics =
      TerminalMetrics(columns = 10, rows = 5, cellPixelWidth = 8f, cellPixelHeight = 16f)

    assertThat(metrics.pxRectToCellRect(-4f, 15f, 17f, 96f)).isEqualTo(CellRect(0, 0, 3, 5))

    // Negative controls: degenerate, inverted, non-finite, and completely off-screen rects.
    assertThat(metrics.pxRectToCellRect(10f, 10f, 10f, 20f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(20f, 10f, 10f, 20f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(Float.NaN, 0f, 10f, 10f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(80f, 0f, 100f, 16f)).isEqualTo(CellRect.EMPTY)
  }

  @Test
  fun fromTerminalSizeRequiresBothPixelDimensionsToAvoidAspectDistortion() {
    val hidpi =
      TerminalMetrics.fromTerminalSize(
        columns = 100,
        rows = 40,
        pixelWidth = 1600,
        pixelHeight = 1280,
      )
    assertThat(hidpi.cellPixelWidth).isEqualTo(16f)
    assertThat(hidpi.cellPixelHeight).isEqualTo(32f)
    assertThat(hidpi.density).isEqualTo(2f)

    // Partial pixel size (only width reported) falls back to default dimensions on both axes.
    val partial = TerminalMetrics.fromTerminalSize(columns = 80, rows = 24, pixelWidth = 1600)
    assertThat(partial.cellPixelWidth).isEqualTo(TerminalMetrics.DEFAULT_CELL_PIXEL_WIDTH)
    assertThat(partial.cellPixelHeight).isEqualTo(TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT)
    assertThat(partial.density).isEqualTo(1f)
  }

  @Test
  fun rejectsInvalidDimensions() {
    assertFailsWith<IllegalArgumentException> { TerminalMetrics(columns = 0, rows = 24) }
    assertFailsWith<IllegalArgumentException> { TerminalMetrics(columns = 80, rows = -1) }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = Float.NaN)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics(columns = 80, rows = 24, density = 0f)
    }
  }
}
