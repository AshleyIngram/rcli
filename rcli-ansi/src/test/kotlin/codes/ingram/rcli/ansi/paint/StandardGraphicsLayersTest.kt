package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation as GlOp
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import java.util.HashMap
import kotlin.test.Test

class StandardGraphicsLayersTest {
  private val metrics =
    TerminalMetrics(columns = 12, rows = 8, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun endGraphicsLayer_alignedTranslationAndText_blitsCellsDirectlyToParent() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.startGraphicsLayer(24, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF112233.toInt()) })
    ctx.drawRect(0f, 0f, 24f, 16f)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
    remote.loadText(1, "HI")
    ctx.drawTextRun(1, 0, 2, 0, 2, 0f, 16f, false)
    ctx.setGraphicsLayer(
      hashMapOf(
        GlOp.TRANSLATION_X to 16f, // +2 cols
        GlOp.TRANSLATION_Y to 32f, // +2 rows
      ),
    )
    ctx.endGraphicsLayer()

    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 2].grapheme).isEqualTo("H")
    assertThat(surface.grid[3, 2].grapheme).isEqualTo("I")
    assertThat(surface.grid[2, 2].bg).isEqualTo(TerminalColor.Rgb(0xFF112233.toInt()))
  }

  @Test
  fun endGraphicsLayer_translucentAlpha_blendsOverParentBackground() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.replacePaint(PaintBundle().apply { setColor(0xFF0000FF.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)

    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(hashMapOf(GlOp.ALPHA to 0.5f))
    ctx.endGraphicsLayer()

    val blended = surface.grid[0, 0].bg as TerminalColor.Rgb
    val r = (blended.argb ushr 16) and 0xFF
    val b = blended.argb and 0xFF
    assertThat(r).isIn(120..135)
    assertThat(b).isIn(120..135)
  }

  @Test
  fun endGraphicsLayer_circleAndRoundedRectShapes_clipsCornersOut() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.startGraphicsLayer(48, 48)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
    ctx.drawRect(0f, 0f, 48f, 48f)
    ctx.setGraphicsLayer(hashMapOf(GlOp.SHAPE to GlOp.SHAPE_CIRCLE))
    ctx.endGraphicsLayer()

    // Corner cell (0,0) center (4, 8) is outside circle of radius 24 centered at (24, 24).
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    // Center cell (3,1) center (28, 24) is inside circle.
    assertThat(surface.grid[3, 1].bg).isEqualTo(TerminalColor.Rgb(0xFF00FF00.toInt()))

    // Rounded rect with large corner radius clips outer corner (0,0) while keeping edge midpoint.
    surface.grid.reset()
    ctx.startGraphicsLayer(48, 48)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF0088FF.toInt()) })
    ctx.drawRect(0f, 0f, 48f, 48f)
    ctx.setGraphicsLayer(
      hashMapOf(GlOp.SHAPE to GlOp.SHAPE_ROUND_RECT, GlOp.SHAPE_RADIUS to 22f),
    )
    ctx.endGraphicsLayer()
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF0088FF.toInt()))
    assertThat(surface.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(0xFF0088FF.toInt()))
  }

  @Test
  fun endGraphicsLayer_opaqueLayerTextAndTranslucentFill_blendsAndPreservesBg() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.replacePaint(PaintBundle().apply { setColor(0xFF0000FF.toInt()) })
    ctx.drawRect(0f, 0f, 32f, 16f)

    ctx.startGraphicsLayer(32, 16)
    // Translucent red fill on col 0..1 inside an alpha=1f layer must blend over parent blue.
    ctx.replacePaint(PaintBundle().apply { setColor(0x80FF0000.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    // Text on transparent layer bg at col 2 must preserve parent blue bg.
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
    remote.loadText(2, "A")
    ctx.drawTextRun(2, 0, 1, 0, 1, 16f, 16f, false)
    ctx.setGraphicsLayer(hashMapOf(GlOp.ALPHA to 1f))
    ctx.endGraphicsLayer()

    val blended = surface.grid[0, 0].bg as TerminalColor.Rgb
    assertThat((blended.argb ushr 16) and 0xFF).isIn(120..135)
    assertThat(blended.argb and 0xFF).isIn(120..135)
    assertThat(surface.grid[0, 0].fg).isEqualTo(TerminalColor.Default)
    assertThat(surface.grid[2, 0].grapheme).isEqualTo("A")
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF0000FF.toInt()))
  }

  @Test
  fun endGraphicsLayer_translucentBlitOverWideChar_preservesBothColumnBackdrops() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    val blue = TerminalColor.Rgb(0xFF0000FF.toInt())
    surface.grid[0, 0] =
      Cell(grapheme = "中", fg = TerminalColor.Default, bg = blue, displayWidth = 2)

    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(hashMapOf(GlOp.ALPHA to 0.5f))
    ctx.endGraphicsLayer()

    val col0 = surface.grid[0, 0].bg as TerminalColor.Rgb
    val col1 = surface.grid[1, 0].bg as TerminalColor.Rgb
    assertThat(col0.argb).isEqualTo(col1.argb)
    assertThat(col1.argb and 0xFF).isIn(120..135)
  }

  @Test
  fun endGraphicsLayer_scaledOrRotated_compositesViaHalfBlockDrawer() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF8800.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(
      hashMapOf(
        GlOp.SCALE_X to 2f,
        GlOp.SCALE_Y to 2f,
        GlOp.TRANSFORM_ORIGIN_X to 0f,
        GlOp.TRANSFORM_ORIGIN_Y to 0f,
        GlOp.TRANSLATION_X to 16f,
        GlOp.TRANSLATION_Y to 16f,
      ),
    )
    ctx.endGraphicsLayer()

    // Scaled 2x from (16, 16) covers [16..48) x [16..48) -> cols 2..5, rows 1..2.
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(0xFFFF8800.toInt()))
    assertThat(surface.grid[5, 2].bg).isEqualTo(TerminalColor.Rgb(0xFFFF8800.toInt()))
  }

  @Test
  fun endGraphicsLayer_nestedLayersAndResetWithDrawToBitmap_restoresRootSurfaceCleanly() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx =
      StandardPaintContext(
        remote,
        metrics,
        surface,
        defaultBackdrop = TerminalColor.Rgb(0xFF000000.toInt()),
      )

    ctx.startGraphicsLayer(48, 48)
    assertThat(ctx.activeDefaultBackdrop).isNull()
    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFAA00AA.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(hashMapOf(GlOp.TRANSLATION_X to 8f))
    ctx.endGraphicsLayer()
    ctx.setGraphicsLayer(hashMapOf(GlOp.TRANSLATION_X to 8f))
    ctx.endGraphicsLayer()

    assertThat(ctx.activeDefaultBackdrop).isEqualTo(TerminalColor.Rgb(0xFF000000.toInt()))
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFAA00AA.toInt()))

    // Interleaved startGraphicsLayer + drawToBitmap is cleanly unwound back to root by reset().
    remote.loadBitmap(
      5,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      16,
      16,
      ByteArray(16 * 16 * 4),
    )
    ctx.startGraphicsLayer(16, 16)
    ctx.drawToBitmap(5, 0, 0)
    ctx.reset()
    assertThat(ctx.graphicsLayers.isEmpty).isTrue()
    assertThat(ctx.surface).isSameInstanceAs(surface)
    assertThat(ctx.activeDefaultBackdrop).isEqualTo(TerminalColor.Rgb(0xFF000000.toInt()))
  }

  @Test
  fun startAndEndGraphicsLayer_degenerateDimsZeroAlphaOverflowOrExtraEnd_isSafeNoOp() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    // Extra endGraphicsLayer on empty stack is a safe no-op.
    ctx.endGraphicsLayer()

    // Zero-dimension layer clips draws inside it and does not leak to parent.
    ctx.startGraphicsLayer(0, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 80f, 80f)
    ctx.endGraphicsLayer()
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)

    // Zero alpha or zero scale produces no output.
    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(hashMapOf(GlOp.ALPHA to 0f))
    ctx.endGraphicsLayer()
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)

    // Overflowing finite transform attributes skip compositing safely without throwing.
    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(
      hashMapOf(GlOp.TRANSLATION_X to Float.MAX_VALUE, GlOp.TRANSFORM_ORIGIN_X to Float.MAX_VALUE),
    )
    ctx.endGraphicsLayer()
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)

    // Non-finite attributes fall back safely to defaults (alpha=1, tx=0, ty=0).
    ctx.startGraphicsLayer(16, 16)
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00CCFF.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 16f)
    ctx.setGraphicsLayer(
      HashMap<Int, Any>().apply {
        put(GlOp.TRANSLATION_X, Float.NaN)
        put(GlOp.ALPHA, Float.POSITIVE_INFINITY)
      },
    )
    ctx.endGraphicsLayer()
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF00CCFF.toInt()))
  }
}
