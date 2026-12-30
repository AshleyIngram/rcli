package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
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

class HalfBlockBitmapColorFilterTest {

  @Test
  fun drawBitmap_srcInColorFilter_tintsOpaquePixelsAndPreservesTransparentPixels() {
    val harness = createHarness(columns = 2, rows = 1)
    val backdrop = TerminalColor.Rgb(0xFF102030.toInt())
    harness.grid[0, 0] = Cell(grapheme = " ", bg = backdrop)
    harness.grid[1, 0] = Cell(grapheme = " ", bg = backdrop)
    loadRawBitmap(
      harness.context,
      id = 1,
      width = 2,
      height = 1,
      argbPixels = intArrayOf(0xFFFFFFFF.toInt(), 0x00000000),
    )

    val tint = 0xFF00CC44.toInt()
    harness.applyPaint { setColorFilter(tint, PaintBundle.BLEND_MODE_SRC_IN) }
    harness.paint.drawBitmap(1, 0f, 0f, 16f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(tint))
    assertThat(harness.grid[1, 0].bg).isEqualTo(backdrop)
  }

  @Test
  fun drawBitmap_srcInColorFilterWithPaintAlpha_blendsTintedPixelsOverBackdrop() {
    val harness = createHarness(columns = 1, rows = 1)
    val backdrop = TerminalColor.Rgb(0xFF0000FF.toInt())
    harness.grid[0, 0] = Cell(grapheme = " ", bg = backdrop)
    loadRawBitmap(
      harness.context,
      id = 2,
      width = 1,
      height = 1,
      argbPixels = intArrayOf(0xFF112233.toInt()),
    )

    harness.applyPaint {
      setColorFilter(0xFFFF0000.toInt(), PaintBundle.BLEND_MODE_SRC_IN)
      setAlpha(0.5f)
    }
    harness.paint.drawBitmap(2, 0f, 0f, 8f, 16f)

    val blended = harness.grid[0, 0].bg as TerminalColor.Rgb
    assertThat(blended.red).isIn(127..128)
    assertThat(blended.green).isEqualTo(0)
    assertThat(blended.blue).isIn(127..128)
  }

  @Test
  fun drawBitmap_srcAtopColorFilter_blendsTintOverPixelPreservingTransparentPixels() {
    val harness = createHarness(columns = 2, rows = 1)
    val backdrop = TerminalColor.Rgb(0xFF102030.toInt())
    harness.grid[0, 0] = Cell(grapheme = " ", bg = backdrop)
    harness.grid[1, 0] = Cell(grapheme = " ", bg = backdrop)
    loadRawBitmap(
      harness.context,
      id = 3,
      width = 2,
      height = 1,
      argbPixels = intArrayOf(0xFF0000FF.toInt(), 0x00FF0000),
    )

    harness.applyPaint { setColorFilter(0x80FF0000.toInt(), PaintBundle.BLEND_MODE_SRC_ATOP) }
    harness.paint.drawBitmap(3, 0f, 0f, 16f, 16f)

    val tinted = harness.grid[0, 0].bg as TerminalColor.Rgb
    assertThat(tinted.red).isIn(127..128)
    assertThat(tinted.green).isEqualTo(0)
    assertThat(tinted.blue).isIn(127..128)
    assertThat(harness.grid[1, 0].bg).isEqualTo(backdrop)
  }

  @Test
  fun drawBitmap_srcColorFilter_replacesPixelsIncludingTransparentRegions() {
    val harness = createHarness(columns = 2, rows = 1)
    loadRawBitmap(
      harness.context,
      id = 4,
      width = 2,
      height = 1,
      argbPixels = intArrayOf(0xFF112233.toInt(), 0x00000000),
    )

    val replacement = 0xFF44AA88.toInt()
    harness.applyPaint { setColorFilter(replacement, PaintBundle.BLEND_MODE_SRC) }
    harness.paint.drawBitmap(4, 0f, 0f, 16f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(replacement))
    assertThat(harness.grid[1, 0].bg).isEqualTo(TerminalColor.Rgb(replacement))
  }

  @Test
  fun drawBitmap_unsupportedColorFilterMode_leavesBitmapPixelsUnchanged() {
    val harness = createHarness(columns = 1, rows = 1)
    val original = 0xFF336699.toInt()
    loadRawBitmap(harness.context, id = 5, width = 1, height = 1, argbPixels = intArrayOf(original))

    harness.applyPaint { setColorFilter(0xFFFF0000.toInt(), PaintBundle.BLEND_MODE_DST) }
    harness.paint.drawBitmap(5, 0f, 0f, 8f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(original))
  }

  @Test
  fun drawBitmap_noColorFilter_leavesBitmapPixelsUnchanged() {
    val harness = createHarness(columns = 1, rows = 1)
    val original = 0xFF224466.toInt()
    loadRawBitmap(harness.context, id = 6, width = 1, height = 1, argbPixels = intArrayOf(original))

    harness.paint.drawBitmap(6, 0f, 0f, 8f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(original))
  }

  @Test
  fun drawBitmap_srcColorFilterWithZeroPaintAlpha_stillAppliesOpaqueReplacement() {
    val harness = createHarness(columns = 1, rows = 1)
    loadRawBitmap(
      harness.context,
      id = 7,
      width = 1,
      height = 1,
      argbPixels = intArrayOf(0xFF112233.toInt()),
    )

    val replacement = 0xFFDD8822.toInt()
    harness.applyPaint {
      setAlpha(0f)
      setColorFilter(replacement, PaintBundle.BLEND_MODE_SRC)
    }
    harness.paint.drawBitmap(7, 0f, 0f, 8f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(replacement))
  }

  @Test
  fun drawBitmap_zeroAlphaTintFilter_leavesBackdropUnchanged() {
    val harness = createHarness(columns = 1, rows = 1)
    val backdrop = TerminalColor.Rgb(0xFF102030.toInt())
    harness.grid[0, 0] = Cell(grapheme = " ", bg = backdrop)
    loadRawBitmap(
      harness.context,
      id = 8,
      width = 1,
      height = 1,
      argbPixels = intArrayOf(0xFFFFFFFF.toInt()),
    )

    harness.applyPaint { setColorFilter(0x00FF0000, PaintBundle.BLEND_MODE_SRC_IN) }
    harness.paint.drawBitmap(8, 0f, 0f, 8f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(backdrop)
  }

  @Test
  fun drawBitmap_srcInColorFilterOnHalfBlockRow_tintsUpperHalfAndPreservesLowerBackdrop() {
    val harness = createHarness(columns = 1, rows = 1)
    val backdrop = TerminalColor.Rgb(0xFF102030.toInt())
    harness.grid[0, 0] = Cell(grapheme = " ", bg = backdrop)
    loadRawBitmap(
      harness.context,
      id = 9,
      width = 1,
      height = 2,
      argbPixels = intArrayOf(0xFFFFFFFF.toInt(), 0x00000000),
    )

    val tint = 0xFF33DD77.toInt()
    harness.applyPaint { setColorFilter(tint, PaintBundle.BLEND_MODE_SRC_IN) }
    harness.paint.drawBitmap(9, 0f, 0f, 8f, 16f)

    val cell = harness.grid[0, 0]
    assertThat(cell.grapheme).isEqualTo("\u2580")
    assertThat(cell.fg).isEqualTo(TerminalColor.Rgb(tint))
    assertThat(cell.bg).isEqualTo(backdrop)
  }

  private fun createHarness(columns: Int, rows: Int): ColorFilterHarness {
    val metrics =
      TerminalMetrics(columns = columns, rows = rows, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val context = TerminalRemoteContext()
    val surface = ColorFilterSurfaceWriter(columns, rows)
    val paint = StandardPaintContext(context = context, metrics = metrics, surface = surface)
    return ColorFilterHarness(context = context, surface = surface, paint = paint)
  }

  private fun loadRawBitmap(
    context: TerminalRemoteContext,
    id: Int,
    width: Int,
    height: Int,
    argbPixels: IntArray,
  ) {
    val bytes = ByteArray(argbPixels.size * 4)
    for (i in argbPixels.indices) {
      val argb = argbPixels[i]
      val base = i * 4
      bytes[base] = ((argb ushr 24) and 0xFF).toByte()
      bytes[base + 1] = ((argb ushr 16) and 0xFF).toByte()
      bytes[base + 2] = ((argb ushr 8) and 0xFF).toByte()
      bytes[base + 3] = (argb and 0xFF).toByte()
    }
    context.loadBitmap(
      id,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      width,
      height,
      bytes,
    )
  }

  private class ColorFilterHarness(
    val context: TerminalRemoteContext,
    val surface: ColorFilterSurfaceWriter,
    val paint: StandardPaintContext,
  ) {
    val grid: CellGrid
      get() = surface.grid

    fun applyPaint(configure: PaintBundle.() -> Unit) {
      val bundle = PaintBundle()
      bundle.configure()
      paint.applyPaint(bundle)
    }
  }

  private class ColorFilterSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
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
