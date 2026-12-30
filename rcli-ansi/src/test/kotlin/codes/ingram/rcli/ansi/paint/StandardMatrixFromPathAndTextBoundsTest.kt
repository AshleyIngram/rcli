package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.operations.MatrixFromPath
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StandardMatrixFromPathAndTextBoundsTest {

  @Test
  fun getTextBounds_emptyTextWithFontHeightFlag_returnsCellHeightOrZeroWithoutFlag() {
    val harness = createHarness()
    harness.context.loadText(1, "")
    val withFlag = FloatArray(4)
    val withoutFlag = FloatArray(4)

    harness.paint.getTextBounds(1, 0, -1, PaintContext.TEXT_MEASURE_FONT_HEIGHT, withFlag)
    harness.paint.getTextBounds(1, 0, -1, 0, withoutFlag)

    assertThat(withFlag).isEqualTo(floatArrayOf(0f, -16f, 0f, 0f))
    // Negative control: without TEXT_MEASURE_FONT_HEIGHT, empty text returns all-zero bounds.
    assertThat(withoutFlag).isEqualTo(floatArrayOf(0f, 0f, 0f, 0f))
  }

  @Test
  fun matrixFromPath_positionTangentAndVOffset_concatsExpectedTransform() {
    val harness = createHarness()
    // Horizontal segment (0, 10) -> (100, 10), then vertical segment (100, 10) -> (100, 110).
    val path =
      floatArrayOf(
        Utils.asNan(PathData.MOVE),
        0f,
        10f,
        Utils.asNan(PathData.LINE),
        0f,
        0f,
        100f,
        10f,
        Utils.asNan(PathData.LINE),
        0f,
        0f,
        100f,
        110f,
        Utils.asNan(PathData.DONE),
      )
    harness.context.loadPathData(1, 0, path)

    // Fraction 0.25 -> midpoint of first segment (50, 10), tangent (1, 0), vOffset +5 -> (50, 15).
    harness.paint.save()
    harness.paint.matrixFromPath(
      pathId = 1,
      fraction = 0.25f,
      vOffset = 5f,
      flags = MatrixFromPath.POSITION_MATRIX_FLAG or MatrixFromPath.TANGENT_MATRIX_FLAG,
    )
    val m1 = harness.paint.matrixStack.current
    assertThat(m1.mapX(0f, 0f)).isWithin(1e-3f).of(50f)
    assertThat(m1.mapY(0f, 0f)).isWithin(1e-3f).of(15f)
    assertThat(m1.mapX(10f, 0f)).isWithin(1e-3f).of(60f)
    harness.paint.restore()

    // Fraction 0.75 -> midpoint of vertical segment (100, 60), tangent (0, 1) (90 deg CW),
    // vOffset +5 -> normal (-1, 0) * 5 -> (95, 60), and local +X rotates to +Y.
    harness.paint.save()
    harness.paint.matrixFromPath(
      pathId = 1,
      fraction = 0.75f,
      vOffset = 5f,
      flags = MatrixFromPath.POSITION_MATRIX_FLAG or MatrixFromPath.TANGENT_MATRIX_FLAG,
    )
    val m2 = harness.paint.matrixStack.current
    assertThat(m2.mapX(0f, 0f)).isWithin(1e-3f).of(95f)
    assertThat(m2.mapY(0f, 0f)).isWithin(1e-3f).of(60f)
    assertThat(m2.mapX(10f, 0f)).isWithin(1e-3f).of(95f)
    assertThat(m2.mapY(10f, 0f)).isWithin(1e-3f).of(70f)
    harness.paint.restore()

    // Position-only flag translates without rotating.
    harness.paint.save()
    harness.paint.matrixFromPath(
      pathId = 1,
      fraction = 0.75f,
      vOffset = 0f,
      flags = MatrixFromPath.POSITION_MATRIX_FLAG,
    )
    val posOnly = harness.paint.matrixStack.current
    assertThat(posOnly.mapX(10f, 0f)).isWithin(1e-3f).of(110f)
    assertThat(posOnly.mapY(10f, 0f)).isWithin(1e-3f).of(60f)
    harness.paint.restore()

    // Tangent-only flag rotates and applies vOffset normal shift without path position translation.
    harness.paint.save()
    harness.paint.matrixFromPath(
      pathId = 1,
      fraction = 0.75f,
      vOffset = 5f,
      flags = MatrixFromPath.TANGENT_MATRIX_FLAG,
    )
    val tanOnly = harness.paint.matrixStack.current
    assertThat(tanOnly.mapX(0f, 0f)).isWithin(1e-3f).of(-5f)
    assertThat(tanOnly.mapY(0f, 0f)).isWithin(1e-3f).of(0f)
    assertThat(tanOnly.mapX(10f, 0f)).isWithin(1e-3f).of(-5f)
    assertThat(tanOnly.mapY(10f, 0f)).isWithin(1e-3f).of(10f)
    harness.paint.restore()
  }

  @Test
  fun matrixFromPath_clampingMultiContourZeroSegmentAndConcat_handlesAllEdgeCases() {
    val harness = createHarness()
    // Contour 1: zero-length LINE (0, 0)->(0, 0) then LINE (0, 0)->(40, 0) (length 40).
    // Contour 2: MOVE (10, 50) -> LINE (10, 90) (length 40; total length 80).
    val multiContour =
      floatArrayOf(
        Utils.asNan(PathData.MOVE),
        0f,
        0f,
        Utils.asNan(PathData.LINE),
        0f,
        0f,
        0f,
        0f,
        Utils.asNan(PathData.LINE),
        0f,
        0f,
        40f,
        0f,
        Utils.asNan(PathData.MOVE),
        10f,
        50f,
        Utils.asNan(PathData.LINE),
        0f,
        0f,
        10f,
        90f,
        Utils.asNan(PathData.DONE),
      )
    harness.context.loadPathData(3, 0, multiContour)

    // Fraction < 0 clamps to start of first non-zero segment (0, 0).
    harness.paint.save()
    harness.paint.matrixFromPath(3, -0.5f, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
    assertThat(harness.paint.matrixStack.current.mapX(0f, 0f)).isWithin(1e-3f).of(0f)
    assertThat(harness.paint.matrixStack.current.mapY(0f, 0f)).isWithin(1e-3f).of(0f)
    harness.paint.restore()

    // Fraction > 1 clamps to end of second contour (10, 90).
    harness.paint.save()
    harness.paint.matrixFromPath(3, 2.0f, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
    assertThat(harness.paint.matrixStack.current.mapX(0f, 0f)).isWithin(1e-3f).of(10f)
    assertThat(harness.paint.matrixStack.current.mapY(0f, 0f)).isWithin(1e-3f).of(90f)
    harness.paint.restore()

    // Post-concatenates onto an existing non-identity translation (100, 200) into contour 2.
    harness.paint.save()
    harness.paint.translate(100f, 200f)
    harness.paint.matrixFromPath(3, 0.75f, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
    assertThat(harness.paint.matrixStack.current.mapX(0f, 0f)).isWithin(1e-3f).of(110f)
    assertThat(harness.paint.matrixStack.current.mapY(0f, 0f)).isWithin(1e-3f).of(270f)
    harness.paint.restore()
  }

  @Test
  fun matrixFromPath_invalidMissingOrZeroLengthPath_leavesMatrixUnchanged() {
    val harness = createHarness()
    // Valid non-zero-length path so NaN/Infinity guards are genuinely exercised.
    harness.context.loadPathData(
      1,
      0,
      floatArrayOf(
        Utils.asNan(PathData.MOVE),
        0f,
        0f,
        Utils.asNan(PathData.LINE),
        0f,
        0f,
        100f,
        0f,
        Utils.asNan(PathData.DONE),
      ),
    )
    // Zero-length single-point path.
    harness.context.loadPathData(
      2,
      0,
      floatArrayOf(Utils.asNan(PathData.MOVE), 10f, 20f, Utils.asNan(PathData.DONE)),
    )

    harness.paint.matrixFromPath(999, 0.5f, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
    harness.paint.matrixFromPath(2, 0.5f, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
    harness.paint.matrixFromPath(1, Float.NaN, 0f, MatrixFromPath.POSITION_MATRIX_FLAG)
    harness.paint.matrixFromPath(
      1,
      0.5f,
      Float.POSITIVE_INFINITY,
      MatrixFromPath.POSITION_MATRIX_FLAG,
    )

    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)
  }

  private fun createHarness(): TestHarness {
    val metrics =
      TerminalMetrics(columns = 10, rows = 6, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val context = TerminalRemoteContext()
    val surface = TestSurfaceWriter(10, 6)
    val paint = StandardPaintContext(context, metrics, surface)
    return TestHarness(context, paint)
  }

  private class TestHarness(
    val context: TerminalRemoteContext,
    val paint: StandardPaintContext,
  )

  private class TestSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
    override val grid: CellGrid = CellGrid(columns, rows)
    private var cursorState: CursorState? = null

    override fun setCursor(cursor: CursorState?) {
      cursorState = cursor
    }

    override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

    override fun buildFrame(): TerminalFrame =
      TerminalFrame(grid.snapshot(), emptyList(), cursorState)
  }
}
