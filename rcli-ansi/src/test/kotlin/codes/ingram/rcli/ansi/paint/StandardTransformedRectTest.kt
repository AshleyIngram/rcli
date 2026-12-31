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

class StandardTransformedRectTest {
  @Test
  fun drawRect_rotatedAndSkewed_rasterizesPolygonWithoutFillingAabbCorners() {
    val (grid, paint) = newContext(columns = 16, rows = 8)
    val orange = 0xFFFF8800.toInt()
    val cyan = 0xFF00CCFF.toInt()

    // Thin horizontal bar rotated 45 deg around center (64, 64) -> diagonal ~(36,36)..(92,92).
    // Its AABB covers x=[36..92], y=[36..92], so top-right (10, 2) and bottom-left (5, 5) are
    // inside the AABB but outside the rotated bar.
    paint.applySolid(orange, PaintBundle.STYLE_FILL)
    paint.save()
    paint.matrixRotate(45f, 64f, 64f)
    paint.drawRect(24f, 58f, 104f, 70f)
    paint.restore()

    val centerCell = grid[8, 4]
    assertThat(centerCell).isNotEqualTo(Cell.EMPTY)
    assertThat(
        centerCell.bg == TerminalColor.Rgb(orange) || centerCell.fg == TerminalColor.Rgb(orange),
      )
      .isTrue()
    assertThat(grid[10, 2]).isEqualTo(Cell.EMPTY)
    assertThat(grid[5, 5]).isEqualTo(Cell.EMPTY)

    // Rotated stroked drawRoundRect rasterizes along its rotated outline without filling interior.
    val (roundGrid, roundPaint) = newContext(columns = 16, rows = 8)
    roundPaint.applySolid(cyan, PaintBundle.STYLE_STROKE)
    roundPaint.save()
    roundPaint.matrixRotate(45f, 64f, 64f)
    roundPaint.drawRoundRect(32f, 32f, 96f, 96f, 12f, 12f)
    roundPaint.restore()
    assertThat(roundGrid[8, 4]).isEqualTo(Cell.EMPTY)
    var paintedEdgeCells = 0
    for (row in 0 until 8) {
      for (col in 0 until 16) {
        if (roundGrid[col, row] != Cell.EMPTY) paintedEdgeCells++
      }
    }
    assertThat(paintedEdgeCells).isGreaterThan(0)

    // Skewed rect: (0,0)-(32,48) sheared by kx=1.0 -> corners (0,0),(32,0),(80,48),(48,48).
    // Its AABB covers x=[0..80], y=[0..48], so bottom-left (0, 2) and top-right (9, 0) stay empty.
    val (skewGrid, skewPaint) = newContext(columns = 12, rows = 4)
    skewPaint.applySolid(orange, PaintBundle.STYLE_FILL)
    skewPaint.save()
    skewPaint.matrixSkew(1.0f, 0f)
    skewPaint.drawRect(0f, 0f, 32f, 48f)
    skewPaint.restore()
    assertThat(skewGrid[5, 1]).isNotEqualTo(Cell.EMPTY)
    assertThat(skewGrid[0, 2]).isEqualTo(Cell.EMPTY)
    assertThat(skewGrid[9, 0]).isEqualTo(Cell.EMPTY)

    // Filled rotated drawRoundRect with oversized radii clamps cleanly without inverting polygon.
    val (filledRoundGrid, filledRoundPaint) = newContext(columns = 16, rows = 8)
    filledRoundPaint.applySolid(cyan, PaintBundle.STYLE_FILL)
    filledRoundPaint.save()
    filledRoundPaint.matrixRotate(45f, 64f, 64f)
    filledRoundPaint.drawRoundRect(32f, 32f, 96f, 96f, 100f, 100f)
    filledRoundPaint.restore()
    assertThat(filledRoundGrid[8, 4].bg).isEqualTo(TerminalColor.Rgb(cyan))
    assertThat(filledRoundGrid[3, 1]).isEqualTo(Cell.EMPTY)
    assertThat(filledRoundGrid[12, 1]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun isRectScreenAxisAligned_quarterTurnAndShear_preservesBoxDrawingOnlyWhenAligned() {
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY)).isTrue()
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY.rotate(90f, 0f, 0f))).isTrue()
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY.rotate(180f, 0f, 0f))).isTrue()
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY.rotate(270f, 0f, 0f))).isTrue()
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY.scale(-2f, 3f))).isTrue()
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY.rotate(45f, 0f, 0f))).isFalse()
    assertThat(isRectScreenAxisAligned(Matrix2D.IDENTITY.rotate(90f, 0f, 0f).skew(0.5f, 0f)))
      .isFalse()

    // Negative control: 90-degree rotated STYLE_STROKE rect still uses BoxDrawingPainter.
    val (grid, paint) = newContext(columns = 10, rows = 6)
    paint.applySolid(0xFF00FF00.toInt(), PaintBundle.STYLE_STROKE)
    paint.save()
    paint.translate(48f, 16f)
    paint.matrixRotate(90f, 0f, 0f)
    paint.drawRect(0f, 0f, 48f, 32f)
    paint.restore()
    assertThat(grid[2, 1].grapheme).isEqualTo("┌")
    assertThat(grid[5, 1].grapheme).isEqualTo("┐")
  }

  private fun newContext(columns: Int, rows: Int): Pair<CellGrid, StandardPaintContext> {
    val grid = CellGrid(columns, rows)
    val surface =
      object : TerminalSurfaceWriter {
        override val grid: CellGrid = grid

        override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

        override fun setCursor(cursor: CursorState?) = Unit

        override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot())
      }
    val metrics =
      TerminalMetrics(columns = columns, rows = rows, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val paint = StandardPaintContext(TerminalRemoteContext(), metrics, surface)
    return grid to paint
  }

  private fun StandardPaintContext.applySolid(argb: Int, style: Int) {
    val bundle = PaintBundle()
    bundle.setStyle(style)
    bundle.setColor(argb)
    applyPaint(bundle)
  }
}
