package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class StandardPathClipTest {
  private val metrics =
    TerminalMetrics(columns = 10, rows = 6, cellPixelWidth = 8f, cellPixelHeight = 16f)

  private fun rectPath(left: Float, top: Float, right: Float, bottom: Float): FloatArray =
    floatArrayOf(
      PathData.MOVE_NAN,
      left,
      top,
      PathData.LINE_NAN,
      0f,
      0f,
      right,
      top,
      PathData.LINE_NAN,
      0f,
      0f,
      right,
      bottom,
      PathData.LINE_NAN,
      0f,
      0f,
      left,
      bottom,
      PathData.CLOSE_NAN,
    )

  @Test
  fun clipPath_intersectPolygonPath_clipsDrawRectAndTextToPathBounds() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)
    // Path covers cols 2..5 (x=16..48), rows 1..3 (y=16..64).
    remote.loadPathData(1, 0, rectPath(16f, 16f, 48f, 64f))
    remote.loadText(10, "ABCDEFGHIJ")

    ctx.clipPath(1, ClipPath.INTERSECT)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00AAFF.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 96f)

    assertThat(surface.grid[1, 1]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(0xFF00AAFF.toInt()))
    assertThat(surface.grid[5, 3].bg).isEqualTo(TerminalColor.Rgb(0xFF00AAFF.toInt()))
    assertThat(surface.grid[6, 1]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 4]).isEqualTo(Cell.EMPTY)

    // Text outside clip is culled; inside clip is painted.
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
    ctx.drawTextRun(10, 0, 10, 0, 10, 0f, 32f, false)
    assertThat(surface.grid[1, 1].grapheme).isEqualTo(" ")
    assertThat(surface.grid[2, 1].grapheme).isEqualTo("C")
    assertThat(surface.grid[6, 1].grapheme).isEqualTo(" ")
  }

  @Test
  fun clipPath_saveAndRestore_restoresPreviousClipWithoutLeaking() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)
    remote.loadPathData(1, 0, rectPath(16f, 16f, 32f, 32f))

    ctx.matrixSave()
    ctx.clipPath(1, ClipPath.INTERSECT)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 96f)
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
    ctx.matrixRestore()

    // After restore, full canvas is writable again.
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
    ctx.drawRect(0f, 0f, 8f, 16f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF00FF00.toInt()))
  }

  @Test
  fun clipPath_rotatedPathUnderTransform_usesTightTransformedBounds() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)
    // Horizontal bar 32x16 at origin; rotate 90 deg around (0,0) and translate to (40, 16)
    // -> vertical bar x in [24, 40] (cols 3..4), y in [16, 48] (rows 1..2).
    remote.loadPathData(2, 0, rectPath(0f, 0f, 32f, 16f))

    ctx.matrixSave()
    ctx.matrixTranslate(40f, 16f)
    ctx.matrixRotate(90f, 0f, 0f)
    ctx.clipPath(2, ClipPath.INTERSECT)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF112233.toInt()) })
    // Draw oversized local rect; only cols 3..4, rows 1..2 should be painted.
    ctx.drawRect(-100f, -100f, 100f, 100f)
    ctx.matrixRestore()

    assertThat(surface.grid[2, 1]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[3, 1].bg).isEqualTo(TerminalColor.Rgb(0xFF112233.toInt()))
    assertThat(surface.grid[4, 2].bg).isEqualTo(TerminalColor.Rgb(0xFF112233.toInt()))
    assertThat(surface.grid[5, 1]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[3, 3]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun clipPath_emptyDegenerateOrSingularMatrix_clipsIntersectAndIgnoresDifference() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)
    // 1. Degenerate zero-area line path with INTERSECT clips everything out.
    remote.loadPathData(
      3,
      0,
      floatArrayOf(PathData.MOVE_NAN, 10f, 10f, PathData.LINE_NAN, 0f, 0f, 10f, 10f),
    )
    ctx.matrixSave()
    ctx.clipPath(3, ClipPath.INTERSECT)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 96f)
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    ctx.matrixRestore()

    // 2. Empty FloatArray(0) with INTERSECT clips everything out, but DIFFERENCE is a no-op.
    remote.loadPathData(6, 0, FloatArray(0))
    ctx.matrixSave()
    ctx.clipPath(6, ClipPath.DIFFERENCE)
    ctx.drawRect(0f, 0f, 8f, 16f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
    ctx.clipPath(6, ClipPath.INTERSECT)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 96f)
    assertThat(surface.grid[1, 0]).isEqualTo(Cell.EMPTY)
    ctx.matrixRestore()

    // 3. Singular matrix with INTERSECT clips everything out; DIFFERENCE leaves clip unchanged.
    remote.loadPathData(7, 0, rectPath(0f, 0f, 40f, 40f))
    ctx.matrixSave()
    ctx.matrixScale(0f, 1f, 0f, 0f)
    ctx.clipPath(7, ClipPath.DIFFERENCE)
    assertThat(surface.grid.currentClip).isEqualTo(CellRect(0, 0, metrics.columns, metrics.rows))
    ctx.matrixRestore()
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF0000FF.toInt()) })
    ctx.drawRect(16f, 0f, 24f, 16f)
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF0000FF.toInt()))

    ctx.matrixSave()
    ctx.matrixScale(0f, 1f, 0f, 0f)
    ctx.clipPath(7, ClipPath.INTERSECT)
    assertThat(surface.grid.currentClip.isEmpty).isTrue()
    ctx.matrixRestore()
  }

  @Test
  fun clipPath_differenceExactEdgesAndNonExactNotch_shrinksOrLeavesUnchanged() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    // Non-exact DIFFERENCE (interior notch, corner cut, disjoint) leaves clip unchanged.
    remote.loadPathData(10, 0, rectPath(16f, 16f, 32f, 32f)) // interior notch
    remote.loadPathData(11, 0, rectPath(0f, 0f, 16f, 16f)) // corner cut
    remote.loadPathData(12, 0, rectPath(200f, 200f, 240f, 240f)) // disjoint
    ctx.clipPath(10, ClipPath.DIFFERENCE)
    ctx.clipPath(11, ClipPath.DIFFERENCE)
    ctx.clipPath(12, ClipPath.DIFFERENCE)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF224466.toInt()) })
    ctx.drawRect(0f, 0f, 8f, 16f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF224466.toInt()))

    // Exact top-edge trim (y=0..32) + left-edge trim (x=0..16) inside save/restore.
    surface.reset()
    remote.loadPathData(4, 0, rectPath(0f, 0f, 80f, 32f))
    remote.loadPathData(8, 0, rectPath(0f, 0f, 16f, 96f))
    ctx.matrixSave()
    ctx.clipPath(4, ClipPath.DIFFERENCE)
    ctx.clipPath(8, ClipPath.DIFFERENCE)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00CC66.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 96f)
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[1, 2]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 2].bg).isEqualTo(TerminalColor.Rgb(0xFF00CC66.toInt()))

    // Full-coverage DIFFERENCE empties the clip completely.
    remote.loadPathData(5, 0, rectPath(0f, 0f, 80f, 96f))
    ctx.clipPath(5, ClipPath.DIFFERENCE)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 96f)
    assertThat(surface.grid[2, 2].bg).isEqualTo(TerminalColor.Rgb(0xFF00CC66.toInt()))
    ctx.matrixRestore()

    // Restoring unwinds all DIFFERENCE clips cleanly.
    ctx.drawRect(0f, 0f, 8f, 16f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
  }

  @Test
  fun clipPath_unknownOrMalformedPathData_leavesClipUnchanged() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    // Negative control: unknown pathId and truncated/malformed path data are safe no-ops.
    remote.loadPathData(998, 0, floatArrayOf(PathData.MOVE_NAN, 10f))
    ctx.clipPath(999, ClipPath.INTERSECT)
    ctx.clipPath(998, ClipPath.INTERSECT)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF336699.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF336699.toInt()))
  }
}
