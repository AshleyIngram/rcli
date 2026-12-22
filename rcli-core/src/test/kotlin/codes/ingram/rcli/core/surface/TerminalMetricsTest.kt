package codes.ingram.rcli.core.surface

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalMetricsTest {
  @Test
  fun pxToColAndRow_boundariesNaNAndExtremes_floorsAndSaturates() {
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

    // NaN returns 0 (safe fallback for unresolved RemoteCompose IDs); ±Infinity and extreme
    // finite values saturate monotonically to Int.MAX_VALUE / Int.MIN_VALUE so they clip safely.
    assertThat(metrics.pxToCol(Float.NaN)).isEqualTo(0)
    assertThat(metrics.pxToRow(Float.NaN)).isEqualTo(0)
    assertThat(metrics.pxToCol(Float.POSITIVE_INFINITY)).isEqualTo(Int.MAX_VALUE)
    assertThat(metrics.pxToCol(Float.NEGATIVE_INFINITY)).isEqualTo(Int.MIN_VALUE)
    assertThat(metrics.pxToRow(Float.POSITIVE_INFINITY)).isEqualTo(Int.MAX_VALUE)
    assertThat(metrics.pxToRow(Float.NEGATIVE_INFINITY)).isEqualTo(Int.MIN_VALUE)

    val subPixel =
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 0.5f, cellPixelHeight = 0.5f)
    assertThat(subPixel.pxToCol(Float.MAX_VALUE)).isEqualTo(Int.MAX_VALUE)
    assertThat(subPixel.pxToRow(-Float.MAX_VALUE)).isEqualTo(Int.MIN_VALUE)

    assertThat(metrics.cellCenterX(2)).isEqualTo(20f)
    assertThat(metrics.cellCenterY(1)).isEqualTo(24f)
  }

  @Test
  fun pxRectToCellRect_alignedTinyAndOutsideRects_clampsToViewport() {
    val metrics =
      TerminalMetrics(columns = 10, rows = 5, cellPixelWidth = 8f, cellPixelHeight = 16f)

    assertThat(metrics.pxRectToCellRect(-4f, 15f, 17f, 96f)).isEqualTo(CellRect(0, 0, 3, 5))
    // Exact cell-boundary-aligned rect must not bleed into adjacent columns/rows.
    assertThat(metrics.pxRectToCellRect(8f, 16f, 16f, 32f)).isEqualTo(CellRect(1, 1, 2, 2))
    // Tiny positive rect must not underflow to empty under Double division.
    assertThat(metrics.pxRectToCellRect(0f, 0f, Float.MIN_VALUE, Float.MIN_VALUE))
      .isEqualTo(CellRect(0, 0, 1, 1))

    // Negative controls: degenerate, inverted, non-finite, and completely off-screen rects.
    assertThat(metrics.pxRectToCellRect(10f, 10f, 10f, 20f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(20f, 10f, 10f, 20f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(Float.NaN, 0f, 10f, 10f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(80f, 0f, 100f, 16f)).isEqualTo(CellRect.EMPTY)
    assertThat(metrics.pxRectToCellRect(-20f, 0f, 0f, 16f)).isEqualTo(CellRect.EMPTY)
  }

  @Test
  fun fromTerminalSize_fullPartialAndInvalidSizes_computesOrFallsBack() {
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

    // Partial pixel size on either axis falls back to default dimensions on both axes.
    val widthOnly = TerminalMetrics.fromTerminalSize(columns = 80, rows = 24, pixelWidth = 1600)
    assertThat(widthOnly.cellPixelWidth).isEqualTo(TerminalMetrics.DEFAULT_CELL_PIXEL_WIDTH)
    assertThat(widthOnly.cellPixelHeight).isEqualTo(TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT)

    val heightOnly = TerminalMetrics.fromTerminalSize(columns = 80, rows = 24, pixelHeight = 600)
    assertThat(heightOnly.cellPixelWidth).isEqualTo(TerminalMetrics.DEFAULT_CELL_PIXEL_WIDTH)
    assertThat(heightOnly.cellPixelHeight).isEqualTo(TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT)

    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics.fromTerminalSize(columns = 0, rows = 24)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics.fromTerminalSize(columns = 80, rows = 0)
    }
  }

  @Test
  fun terminalMetrics_invalidOrOverflowingDims_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { TerminalMetrics(columns = 0, rows = 24) }
    assertFailsWith<IllegalArgumentException> { TerminalMetrics(columns = 80, rows = -1) }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = Float.NaN)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics(columns = 80, rows = 24, density = 0f)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = Float.MAX_VALUE)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalMetrics(columns = 80, rows = 24, cellPixelHeight = Float.MAX_VALUE)
    }
  }
}
