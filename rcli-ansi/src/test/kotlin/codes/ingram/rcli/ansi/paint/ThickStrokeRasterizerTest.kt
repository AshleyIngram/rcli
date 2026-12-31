package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ThickStrokeRasterizerTest {
  private val metrics =
    TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun resolveDotRadii_hairlineAndWideAndScaled_thresholdsAccurately() {
    // Hairlines (< 6px on 8x16 cells -> < 0.75 dot radius) return null.
    assertThat(ThickStrokeRasterizer.resolveDotRadii(0f, Matrix2D.IDENTITY, metrics)).isNull()
    assertThat(ThickStrokeRasterizer.resolveDotRadii(2f, Matrix2D.IDENTITY, metrics)).isNull()
    assertThat(ThickStrokeRasterizer.resolveDotRadii(5f, Matrix2D.IDENTITY, metrics)).isNull()
    assertThat(ThickStrokeRasterizer.resolveDotRadii(Float.NaN, Matrix2D.IDENTITY, metrics))
      .isNull()
    assertThat(
        ThickStrokeRasterizer.resolveDotRadii(16f, Matrix2D.IDENTITY.scale(0f, 1f), metrics),
      )
      .isNull()

    // 16px wide stroke on 8x16 cells -> 8px radius -> 2.0 Braille dots in X and Y.
    val radii = ThickStrokeRasterizer.resolveDotRadii(16f, Matrix2D.IDENTITY, metrics)
    assertThat(radii).isNotNull()
    assertThat(radii!!.rx).isWithin(1e-6).of(2.0)
    assertThat(radii.ry).isWithin(1e-6).of(2.0)

    // 2x uniform scale turns a 4px stroke into an 8px stroke (1.0 dot radius).
    val scaled = ThickStrokeRasterizer.resolveDotRadii(4f, Matrix2D.IDENTITY.scale(2f, 2f), metrics)
    assertThat(scaled).isNotNull()
    assertThat(scaled!!.rx).isWithin(1e-6).of(1.0)
    assertThat(scaled.ry).isWithin(1e-6).of(1.0)

    // Non-uniform scale(4, 1) scales X and Y dot radii independently (4.0 vs 1.0).
    val nonUniform =
      ThickStrokeRasterizer.resolveDotRadii(8f, Matrix2D.IDENTITY.scale(4f, 1f), metrics)
    assertThat(nonUniform).isNotNull()
    assertThat(nonUniform!!.rx).isWithin(1e-6).of(4.0)
    assertThat(nonUniform.ry).isWithin(1e-6).of(1.0)
  }

  @Test
  fun drawLine_thickStrokeWidth_emitsSolidBandAndHairlineStaysSingleBrailleRow() {
    val red = 0xFFFF0000.toInt()
    val (grid, paint) = newContext(columns = 12, rows = 6)

    // Wide 24px horizontal line centered at y = 40 (row 2..3): must emit solid bg cells.
    val thick = PaintBundle()
    thick.setStyle(PaintBundle.STYLE_STROKE)
    thick.setColor(red)
    thick.setStrokeWidth(24f)
    paint.applyPaint(thick)
    paint.drawLine(16f, 40f, 80f, 40f)

    assertThat(grid[5, 2].grapheme).isEqualTo(" ")
    assertThat(grid[5, 2].bg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(grid[5, 0]).isEqualTo(Cell.EMPTY)

    // Negative control: 1px hairline stroke stays a Braille hairline without solid bg blocks.
    val (hairGrid, hairPaint) = newContext(columns = 12, rows = 6)
    val thin = PaintBundle()
    thin.setStyle(PaintBundle.STYLE_STROKE)
    thin.setColor(red)
    thin.setStrokeWidth(1f)
    hairPaint.applyPaint(thin)
    hairPaint.drawLine(16f, 40f, 80f, 40f)

    assertThat(hairGrid[5, 2].bg).isEqualTo(TerminalColor.Default)
    assertThat(hairGrid[5, 2].fg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(hairGrid[5, 2].grapheme[0]).isIn('\u2801'..'\u28FF')
  }

  @Test
  fun drawLine_degenerateZeroLengthAndHugeCoordsAndAnisotropicCells_rendersThickCapsAndBands() {
    val blue = 0xFF0000FF.toInt()

    // Degenerate zero-length thick segment renders a solid cap disk without NaN or empty output.
    val (capGrid, capPaint) = newContext(columns = 10, rows = 6)
    val thick = PaintBundle()
    thick.setStyle(PaintBundle.STYLE_STROKE)
    thick.setColor(blue)
    thick.setStrokeWidth(24f)
    capPaint.applyPaint(thick)
    capPaint.drawLine(40f, 40f, 40f, 40f)
    assertThat(capGrid[5, 2].grapheme).isEqualTo(" ")
    assertThat(capGrid[5, 2].bg).isEqualTo(TerminalColor.Rgb(blue))

    // Huge-coordinate thick segment (> LARGE_COORD_THRESHOLD) still renders as a solid thick band.
    val (hugeGrid, hugePaint) = newContext(columns = 10, rows = 6)
    hugePaint.applyPaint(thick)
    hugePaint.drawLine(-1e15f, 40f, 1e15f, 40f)
    assertThat(hugeGrid[5, 2].grapheme).isEqualTo(" ")
    assertThat(hugeGrid[5, 2].bg).isEqualTo(TerminalColor.Rgb(blue))

    // Anisotropic 16x16 cells (rx = 0.5 * ry) diagonal thick stroke renders solid diagonal cells.
    val (anisoGrid, anisoPaint) = newContext(columns = 10, rows = 8, cellW = 16f, cellH = 16f)
    val wide = PaintBundle()
    wide.setStyle(PaintBundle.STYLE_STROKE)
    wide.setColor(blue)
    wide.setStrokeWidth(32f)
    anisoPaint.applyPaint(wide)
    anisoPaint.drawLine(16f, 16f, 128f, 112f)
    assertThat(anisoGrid[4, 3].grapheme).isEqualTo(" ")
    assertThat(anisoGrid[4, 3].bg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(anisoGrid[9, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawCircle_fillVsFillAndStrokeWithLargeStrokeWidth_expandsOnlyWhenStroked() {
    val cyan = 0xFF00FFFF.toInt()

    // Negative control: STYLE_FILL with huge strokeWidth=32f must NOT expand beyond circle radius.
    // Circle at (64, 64) with radius 16px covers x=[48..80] (cols 6..9), so col 4 (x=[32..40])
    // stays empty even though a 32px stroke would reach x=32.
    val (fillGrid, fillPaint) = newContext(columns = 16, rows = 8)
    val fillBundle = PaintBundle()
    fillBundle.setStyle(PaintBundle.STYLE_FILL)
    fillBundle.setColor(cyan)
    fillBundle.setStrokeWidth(32f)
    fillPaint.applyPaint(fillBundle)
    fillPaint.drawCircle(64f, 64f, 16f)
    assertThat(fillGrid[8, 4].bg).isEqualTo(TerminalColor.Rgb(cyan))
    assertThat(fillGrid[4, 4]).isEqualTo(Cell.EMPTY)

    // Positive control: STYLE_FILL_AND_STROKE expands into col 4 via the 32px thick stroke.
    val (bothGrid, bothPaint) = newContext(columns = 16, rows = 8)
    val bothBundle = PaintBundle()
    bothBundle.setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
    bothBundle.setColor(cyan)
    bothBundle.setStrokeWidth(32f)
    bothPaint.applyPaint(bothBundle)
    bothPaint.drawCircle(64f, 64f, 16f)
    assertThat(bothGrid[8, 4].bg).isEqualTo(TerminalColor.Rgb(cyan))
    assertThat(bothGrid[4, 4]).isNotEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawArc_thickStrokeRing_emitsSolidBandWhileKeepingCenterHollow() {
    val green = 0xFF00FF00.toInt()
    val (grid, paint) = newContext(columns = 20, rows = 10)

    // Thick 20px-wide ring centered at (80, 80) with radius 48px (box 32..128).
    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_STROKE)
    bundle.setColor(green)
    bundle.setStrokeWidth(20f)
    paint.applyPaint(bundle)
    paint.drawArc(32f, 32f, 128f, 128f, 0f, 270f)

    // Center of ring (col 10, row 5 = x [80,88), y [80,96)) must stay hollow.
    assertThat(grid[10, 5]).isEqualTo(Cell.EMPTY)

    // At least one solid bg cell must appear along the thick arc band.
    var solidBandCells = 0
    for (row in 0 until 10) {
      for (col in 0 until 20) {
        if (grid[col, row].grapheme == " " && grid[col, row].bg == TerminalColor.Rgb(green)) {
          solidBandCells++
        }
      }
    }
    assertThat(solidBandCells).isGreaterThan(0)
  }

  private fun newContext(
    columns: Int,
    rows: Int,
    cellW: Float = 8f,
    cellH: Float = 16f,
  ): Pair<CellGrid, StandardPaintContext> {
    val grid = CellGrid(columns, rows)
    val surface =
      object : TerminalSurfaceWriter {
        override val grid: CellGrid = grid

        override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

        override fun setCursor(cursor: CursorState?) = Unit

        override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot())
      }
    val cellMetrics =
      TerminalMetrics(
        columns = columns,
        rows = rows,
        cellPixelWidth = cellW,
        cellPixelHeight = cellH,
      )
    return grid to StandardPaintContext(TerminalRemoteContext(), cellMetrics, surface)
  }
}
