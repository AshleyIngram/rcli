package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StandardDefaultBackdropTest {
  private val darkBackdrop = TerminalColor.Rgb(0xFF181A1F.toInt())

  @Test
  fun drawRectAndCircle_translucentOverDefaultWithBackdrop_blendsAgainstDefaultBackdrop() {
    val translucentBlue = 0x800000FF.toInt()
    val expected = TerminalColor.Rgb(ArgbBlending.over(translucentBlue, darkBackdrop.argb))
    val (grid, paint) = newContext(defaultBackdrop = darkBackdrop)

    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setColor(translucentBlue)
    paint.applyPaint(bundle)
    paint.drawRect(0f, 0f, 16f, 16f)
    paint.drawCircle(48f, 32f, 20f)

    assertThat(grid[0, 0].bg).isEqualTo(expected)
    assertThat(grid[6, 2].bg).isEqualTo(expected)

    // Negative control: when defaultBackdrop is null, translucent fill over Default stays
    // unblended.
    val (nullGrid, nullPaint) = newContext(defaultBackdrop = null)
    nullPaint.applyPaint(bundle)
    nullPaint.drawRect(0f, 0f, 16f, 16f)
    assertThat(nullGrid[0, 0].bg).isEqualTo(TerminalColor.Rgb(translucentBlue))
  }

  @Test
  fun drawRect_translucentRadialGradientOverDefault_fadesIntoDefaultBackdrop() {
    val (grid, paint) = newContext(defaultBackdrop = darkBackdrop)
    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setRadialGradient(
      intArrayOf(0xFFFFFFFF.toInt(), 0x00FFFFFF),
      0,
      floatArrayOf(0f, 1f),
      4f,
      8f,
      32f,
      0,
    )
    paint.applyPaint(bundle)
    paint.drawRect(0f, 0f, 32f, 16f)

    // Cell (2, 0) center at x=20 (distance 16 / 32 = 0.5) has ~50% white blended over darkBackdrop,
    // so its RGB must be noticeably darker than unblended pure white (0xFFFFFF).
    val blended = grid[2, 0].bg as TerminalColor.Rgb
    val r = (blended.argb ushr 16) and 0xFF
    assertThat(r).isIn(120..160)
    assertThat(ArgbBlending.isOpaque(blended.argb)).isTrue()
  }

  @Test
  fun drawTextRun_translucentTextOverDefault_blendsOverDefaultBackdropAndPreservesRgbCells() {
    val translucentRed = 0x80FF0000.toInt()
    val green = 0xFF00FF00.toInt()
    val context = TerminalRemoteContext()
    context.loadText(1, "AB")
    val (grid, paint) = newContext(context = context, defaultBackdrop = darkBackdrop)

    // Paint green RGB backdrop only on col 1; leave col 0 as TerminalColor.Default.
    val bgBundle = PaintBundle()
    bgBundle.setStyle(PaintBundle.STYLE_FILL)
    bgBundle.setColor(green)
    paint.applyPaint(bgBundle)
    paint.drawRect(8f, 0f, 16f, 16f)

    val textBundle = PaintBundle()
    textBundle.setStyle(PaintBundle.STYLE_FILL)
    textBundle.setColor(translucentRed)
    paint.applyPaint(textBundle)
    paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)

    // Col 0 (Default bg) blends over darkBackdrop; col 1 (RGB green bg) blends over green.
    assertThat(grid[0, 0].fg)
      .isEqualTo(TerminalColor.Rgb(ArgbBlending.over(translucentRed, darkBackdrop.argb)))
    assertThat(grid[1, 0].fg).isEqualTo(TerminalColor.Rgb(ArgbBlending.over(translucentRed, green)))
  }

  @Test
  fun standardTerminalProfile_defaultBackdropEqualityAndContextWiring_propagatesBackdrop() {
    val withDark = StandardTerminalProfile(defaultBackdrop = darkBackdrop)
    val withSame = StandardTerminalProfile(defaultBackdrop = darkBackdrop)
    val withoutBackdrop = StandardTerminalProfile()

    assertThat(withDark).isEqualTo(withSame)
    assertThat(withDark.hashCode()).isEqualTo(withSame.hashCode())
    assertThat(withDark).isNotEqualTo(withoutBackdrop)

    val grid = CellGrid(4, 2)
    val surface = testSurface(grid)
    val metrics = TerminalMetrics(columns = 4, rows = 2, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val ctx = withDark.createPaintContext(TerminalRemoteContext(), metrics, surface)
    assertThat((ctx as StandardPaintContext).defaultBackdrop).isEqualTo(darkBackdrop)
  }

  @Test
  fun drawToBitmap_withDefaultBackdrop_preservesUnblendedTranslucentOffscreenPixels() {
    val translucentBlue = 0x800000FF.toInt()
    val context = TerminalRemoteContext()
    context.putObject(30, BitmapData(30, 16, 16, ByteArray(0)))
    val (_, paint) = newContext(context = context, defaultBackdrop = darkBackdrop)

    paint.drawToBitmap(30, 0, 0x00000000)
    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setColor(translucentBlue)
    paint.applyPaint(bundle)
    paint.drawRect(0f, 0f, 16f, 16f)
    paint.drawToBitmap(0, 0, 0)

    // Offscreen bitmap must retain its unblended translucent alpha instead of blending with
    // darkBackdrop.
    assertThat(paint.resolveBitmap(30)!!.getPixel(4, 4)).isEqualTo(translucentBlue)
  }

  @Test
  fun drawBitmapAndTextureShader_translucentOverDefault_blendsAgainstDefaultBackdrop() {
    val lightBackdrop = TerminalColor.Rgb(0xFFFAFAFA.toInt())
    val translucentBlue = 0x800000FF.toInt()
    val context = TerminalRemoteContext()
    val bytes = ByteArray(4 * 4 * 4)
    for (i in 0 until 16) {
      val base = i * 4
      bytes[base] = 0x80.toByte()
      bytes[base + 1] = 0x00.toByte()
      bytes[base + 2] = 0x00.toByte()
      bytes[base + 3] = 0xFF.toByte()
    }
    context.loadBitmap(40, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8888, 4, 4, bytes)

    // Translucent drawBitmap over TerminalColor.Default blends with lightBackdrop (r ~ 125),
    // not black (r == 0).
    val (bmpGrid, bmpPaint) = newContext(context = context, defaultBackdrop = lightBackdrop)
    bmpPaint.drawBitmap(40, 0, 0, 4, 4, 0, 0, 16, 16, -1)
    val bmpBg = bmpGrid[0, 0].bg as TerminalColor.Rgb
    assertThat(bmpBg.red).isIn(115..135)
    assertThat(bmpBg.blue).isIn(245..255)

    // Negative control: defaultBackdrop == null blends translucent bitmap over black (r == 0).
    val (nullGrid, nullPaint) = newContext(context = context, defaultBackdrop = null)
    nullPaint.drawBitmap(40, 0, 0, 4, 4, 0, 0, 16, 16, -1)
    assertThat((nullGrid[0, 0].bg as TerminalColor.Rgb).red).isEqualTo(0)

    // Translucent textureShader over TerminalColor.Default blends with lightBackdrop.
    val (texGrid, texPaint) = newContext(context = context, defaultBackdrop = lightBackdrop)
    val texBundle = PaintBundle()
    texBundle.setStyle(PaintBundle.STYLE_FILL)
    texBundle.setTextureShader(40, 1, 1, 0, 1)
    texPaint.applyPaint(texBundle)
    texPaint.drawRect(0f, 0f, 16f, 16f)
    assertThat(texGrid[0, 0].bg)
      .isEqualTo(TerminalColor.Rgb(ArgbBlending.over(translucentBlue, lightBackdrop.argb)))
  }

  private fun newContext(
    context: TerminalRemoteContext = TerminalRemoteContext(),
    defaultBackdrop: TerminalColor.Rgb?,
  ): Pair<CellGrid, StandardPaintContext> {
    val grid = CellGrid(10, 5)
    val metrics =
      TerminalMetrics(columns = 10, rows = 5, cellPixelWidth = 8f, cellPixelHeight = 16f)
    return grid to StandardPaintContext(context, metrics, testSurface(grid), defaultBackdrop)
  }

  private fun testSurface(grid: CellGrid): TerminalSurfaceWriter =
    object : TerminalSurfaceWriter {
      override val grid: CellGrid = grid

      override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

      override fun setCursor(cursor: CursorState?) = Unit

      override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot())
    }
}
