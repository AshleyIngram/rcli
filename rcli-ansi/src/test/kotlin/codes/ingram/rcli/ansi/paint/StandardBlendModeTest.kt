package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class StandardBlendModeTest {
  private val metrics =
    TerminalMetrics(columns = 16, rows = 12, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun drawCircle_transparentSrcOutOnMainAndOffscreenBitmap_erasesMainAndPunchesOffscreenHole() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val backdrop = TerminalColor.Rgb(0xFF10141C.toInt())
    val ctx = StandardPaintContext(remote, metrics, surface, defaultBackdrop = backdrop)

    // 1. Main canvas draws gray circle, then erases it with transparent SRC_OUT (mirrors
    // bit_draw2).
    ctx.replacePaint(PaintBundle().apply { setColor(0xFF888888.toInt()) })
    ctx.drawCircle(64f, 96f, 40f)
    assertThat(surface.grid[8, 6].bg).isEqualTo(TerminalColor.Rgb(0xFF888888.toInt()))

    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0x00000000)
        setBlendMode(PaintBundle.BLEND_MODE_SRC_OUT)
      },
    )
    ctx.drawCircle(64f, 96f, 48f)
    assertThat(surface.grid[8, 6].bg).isEqualTo(TerminalColor.Default)

    // 2. Offscreen bitmap initialized yellow, then circular hole punched with transparent SRC_OUT.
    remote.loadBitmap(
      47,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      32,
      32,
      ByteArray(32 * 32 * 4),
    )
    ctx.drawToBitmap(47, 0, 0xFFFFFF00.toInt())
    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0x00000000)
        setBlendMode(PaintBundle.BLEND_MODE_SRC_OUT)
      },
    )
    ctx.drawCircle(16f, 16f, 10f)
    ctx.drawToBitmap(0, 0, 0)

    // Center of offscreen bitmap must be transparent (0); corner remains opaque yellow.
    val snapshot = checkNotNull(ctx.resolveBitmap(47))
    assertThat(ArgbBlending.alpha(snapshot.getPixel(16, 16))).isEqualTo(0)
    assertThat(snapshot.getPixel(1, 1)).isEqualTo(0xFFFFFF00.toInt())

    // Blitting onto main canvas leaves center at Default (transparent) and corner yellow.
    ctx.replacePaint(PaintBundle().apply { setBlendMode(PaintBundle.BLEND_MODE_SRC_OVER) })
    ctx.drawBitmap(47, 0f, 0f, 64f, 64f)
    assertThat(surface.grid[4, 2].bg).isEqualTo(TerminalColor.Default)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFFFF00.toInt()))
  }

  @Test
  fun drawRect_clearAndDstOutOnscreenVsOffscreen_restoresDefaultAndPunchesTransparentHole() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    // Onscreen: CLEAR and DST_OUT restore TerminalColor.Default.
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 32f, 32f)
    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0xFF00FF00.toInt())
        setBlendMode(PaintBundle.BLEND_MODE_CLEAR)
      },
    )
    ctx.drawRect(0f, 0f, 16f, 32f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Default)
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))

    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0xFF0000FF.toInt())
        setBlendMode(PaintBundle.BLEND_MODE_DST_OUT)
      },
    )
    ctx.drawRect(16f, 0f, 32f, 32f)
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Default)

    // Offscreen: CLEAR and DST_OUT punch transparent (alpha 0) pixels into the offscreen snapshot.
    remote.loadBitmap(
      50,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      16,
      16,
      ByteArray(16 * 16 * 4),
    )
    ctx.drawToBitmap(50, 0, 0xFFFF0000.toInt())
    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0xFF00FF00.toInt())
        setBlendMode(PaintBundle.BLEND_MODE_DST_OUT)
      },
    )
    ctx.drawRect(0f, 0f, 8f, 16f)
    ctx.drawToBitmap(0, 0, 0)
    val snap = checkNotNull(ctx.resolveBitmap(50))
    assertThat(ArgbBlending.alpha(snap.getPixel(2, 8))).isEqualTo(0)
    assertThat(snap.getPixel(12, 8)).isEqualTo(0xFFFF0000.toInt())
  }

  @Test
  fun drawRect_dstModeAndDstOverMode_preservesDestinationOrPaintsBehind() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    // Left half red, right half Default.
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 16f, 32f)

    // BLEND_MODE_DST is a complete no-op everywhere.
    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0xFF00FF00.toInt())
        setBlendMode(PaintBundle.BLEND_MODE_DST)
      },
    )
    ctx.drawRect(0f, 0f, 32f, 32f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Default)

    // BLEND_MODE_DST_OVER keeps opaque red on the left and fills Default cells on the right.
    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0xFF0000FF.toInt())
        setBlendMode(PaintBundle.BLEND_MODE_DST_OVER)
      },
    )
    ctx.drawRect(0f, 0f, 32f, 32f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
    assertThat(surface.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF0000FF.toInt()))
  }

  @Test
  fun drawRect_strokeAndFillAndStrokeWithClearOrTransparentSrcOut_doesNotPaintBlackBorder() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00FF00.toInt()) })
    ctx.drawRect(0f, 0f, 32f, 48f)

    // STYLE_FILL_AND_STROKE with CLEAR + transparent color clears the rect without a black border.
    ctx.replacePaint(
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
        setColor(0x00000000)
        setBlendMode(PaintBundle.BLEND_MODE_CLEAR)
      },
    )
    ctx.drawRect(0f, 0f, 32f, 48f)
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[3, 2]).isEqualTo(Cell.EMPTY)

    // STYLE_STROKE with transparent SRC_OUT clears border cells rather than drawing black glyphs.
    ctx.replacePaint(
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_FILL)
        setColor(0xFF00FF00.toInt())
        setBlendMode(PaintBundle.BLEND_MODE_SRC_OVER)
      },
    )
    ctx.drawRect(0f, 0f, 32f, 48f)
    ctx.replacePaint(
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_STROKE)
        setColor(0x00000000)
        setBlendMode(PaintBundle.BLEND_MODE_SRC_OUT)
      },
    )
    ctx.drawRect(0f, 0f, 32f, 48f)
    assertThat(surface.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(surface.grid[1, 1].bg).isEqualTo(TerminalColor.Rgb(0xFF00FF00.toInt()))
  }

  @Test
  fun drawBitmap_porterDuffPartialHalfBlockClearAndSrc_emitsUpperHalfBlockAndPreservesOutside() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    // Fill entire canvas with opaque red.
    ctx.replacePaint(PaintBundle().apply { setColor(0xFFFF0000.toInt()) })
    ctx.drawRect(0f, 0f, 64f, 64f)

    // 2x2 fully transparent bitmap drawn with SRC at (0, 0, 16, 16) clears only inside dst.
    remote.loadBitmap(
      10,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      2,
      2,
      ByteArray(16),
    )
    ctx.replacePaint(PaintBundle().apply { setBlendMode(PaintBundle.BLEND_MODE_SRC) })
    ctx.drawBitmap(10, 0f, 0f, 16f, 16f)
    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Default)
    // Negative control: cells outside dst remain opaque red.
    assertThat(surface.grid[3, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))

    // Partial half-block clear: top half of row 1 is untouched (red), bottom half (y=24..32)
    // cleared via CLEAR -> must emit UPPER_HALF_BLOCK ("▀") with fg=red, bg=Default.
    ctx.replacePaint(PaintBundle().apply { setBlendMode(PaintBundle.BLEND_MODE_CLEAR) })
    ctx.drawBitmap(10, 16f, 24f, 32f, 32f)
    val partial = surface.grid[2, 1]
    assertThat(partial.grapheme).isEqualTo("\u2580")
    assertThat(partial.fg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
    assertThat(partial.bg).isEqualTo(TerminalColor.Default)
  }

  @Test
  fun drawOps_zeroAlphaSrcOver_leavesExistingCellsUntouched() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.replacePaint(PaintBundle().apply { setColor(0xFF112233.toInt()) })
    ctx.drawRect(0f, 0f, 32f, 32f)
    val before = surface.grid.snapshot()

    remote.loadBitmap(
      11,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8888,
      2,
      2,
      ByteArray(16) { 0xFF.toByte() },
    )
    ctx.replacePaint(
      PaintBundle().apply {
        setColor(0x00FF0000)
        setAlpha(0f)
        setBlendMode(PaintBundle.BLEND_MODE_SRC_OVER)
      },
    )
    ctx.drawRect(0f, 0f, 32f, 32f)
    ctx.drawCircle(16f, 16f, 12f)
    ctx.drawBitmap(11, 0f, 0f, 32f, 32f)

    assertThat(surface.grid.snapshot()).isEqualTo(before)
  }

  @Test
  fun drawRect_gradientWithDstOut_punchesTransparentRegion() {
    val remote = TerminalRemoteContext()
    val surface = MutableTerminalSurface(metrics.columns, metrics.rows)
    val ctx = StandardPaintContext(remote, metrics, surface)

    ctx.replacePaint(PaintBundle().apply { setColor(0xFF00AAFF.toInt()) })
    ctx.drawRect(0f, 0f, 32f, 32f)

    ctx.replacePaint(
      PaintBundle().apply {
        setLinearGradient(
          intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
          0,
          floatArrayOf(0f, 1f),
          0f,
          0f,
          32f,
          0f,
          0,
        )
        setBlendMode(PaintBundle.BLEND_MODE_DST_OUT)
      },
    )
    ctx.drawRect(0f, 0f, 16f, 32f)

    assertThat(surface.grid[0, 0].bg).isEqualTo(TerminalColor.Default)
    assertThat(surface.grid[3, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF00AAFF.toInt()))
  }
}
