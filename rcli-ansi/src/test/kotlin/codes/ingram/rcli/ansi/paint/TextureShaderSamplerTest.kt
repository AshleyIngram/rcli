package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.ColorFilterSpec
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TextureShaderSpec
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

class TextureShaderSamplerTest {
  @Test
  fun mapTileCoord_allTileModesAndNegativeCoords_mapsAccurately() {
    // CLAMP (0)
    assertThat(TextureShaderSampler.mapTileCoord(-5.0, 4, 0)).isEqualTo(0)
    assertThat(TextureShaderSampler.mapTileCoord(2.0, 4, 0)).isEqualTo(2)
    assertThat(TextureShaderSampler.mapTileCoord(9.0, 4, 0)).isEqualTo(3)

    // REPEAT (1)
    assertThat(TextureShaderSampler.mapTileCoord(-1.0, 4, 1)).isEqualTo(3)
    assertThat(TextureShaderSampler.mapTileCoord(5.0, 4, 1)).isEqualTo(1)

    // MIRROR (2): 0,1,2,3, 3,2,1,0, 0,1,...
    assertThat(TextureShaderSampler.mapTileCoord(4.0, 4, 2)).isEqualTo(3)
    assertThat(TextureShaderSampler.mapTileCoord(5.0, 4, 2)).isEqualTo(2)
    assertThat(TextureShaderSampler.mapTileCoord(-1.0, 4, 2)).isEqualTo(0)
    assertThat(TextureShaderSampler.mapTileCoord(-2.0, 4, 2)).isEqualTo(1)

    // DECAL (3): out-of-bounds returns -1
    assertThat(TextureShaderSampler.mapTileCoord(-1.0, 4, 3)).isEqualTo(-1)
    assertThat(TextureShaderSampler.mapTileCoord(0.0, 4, 3)).isEqualTo(0)
    assertThat(TextureShaderSampler.mapTileCoord(3.0, 4, 3)).isEqualTo(3)
    assertThat(TextureShaderSampler.mapTileCoord(4.0, 4, 3)).isEqualTo(-1)

    // Non-finite coords and non-positive size negative controls
    assertThat(TextureShaderSampler.mapTileCoord(Double.NaN, 4, 0)).isEqualTo(-1)
    assertThat(TextureShaderSampler.mapTileCoord(Double.POSITIVE_INFINITY, 4, 1)).isEqualTo(-1)
    assertThat(TextureShaderSampler.mapTileCoord(1.0, 0, 0)).isEqualTo(-1)
  }

  @Test
  fun sampleEffectiveColor_alphaAndColorFilter_modulatesAndTintsPixel() {
    val white = 0xFFFFFFFF.toInt()
    val bitmap = DecodedBitmap(width = 1, height = 1, argbPixels = intArrayOf(white))
    val resolved = ResolvedTextureShader(bitmap, tileX = 0, tileY = 0)
    val paint =
      PaintState(
        alpha = 0.5f,
        colorFilter = ColorFilterSpec(0xFF00FF00.toInt(), PaintBundle.BLEND_MODE_SRC_IN),
      )

    val sampled = TextureShaderSampler.sampleEffectiveColor(resolved, paint, 0.5, 0.5)
    assertThat(sampled).isEqualTo(TerminalColor.Rgb(0x8000FF00.toInt()))

    // Negative control: DECAL outside bitmap returns null; gradient takes precedence in resolve().
    val decalResolved = ResolvedTextureShader(bitmap, tileX = 3, tileY = 3)
    assertThat(TextureShaderSampler.sampleEffectiveColor(decalResolved, paint, 5.0, 0.0)).isNull()

    val gradient =
      GradientSpec.Linear(
        colors = listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        stops = null,
        startX = 0f,
        startY = 0f,
        endX = 10f,
        endY = 0f,
        tileMode = 0,
      )
    val withBoth = PaintState(gradient = gradient, textureShader = TextureShaderSpec(1, 0, 0, 0, 1))
    assertThat(TextureShaderSampler.resolve(withBoth) { bitmap }).isNull()
  }

  @Test
  fun drawRect_textureShaderStripedBitmap_emitsHalfBlockCellsAndFallsBackWhenMissing() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val green = 0xFF00FF00.toInt()
    // 1x16 bitmap: top 8 rows red, bottom 8 rows blue -> maps to ▀ (fg=red, bg=blue) in row 0.
    val pixels = IntArray(16) { y -> if (y < 8) red else blue }
    val context = TerminalRemoteContext()
    loadArgbBitmap(context, 7, 1, 16, pixels)
    val (grid, paint) = newContext(context, columns = 6, rows = 2)

    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setColor(green)
    bundle.setTextureShader(7, 1, 1, 0, 1) // REPEAT x/y
    paint.applyPaint(bundle)
    paint.drawRect(0f, 0f, 16f, 16f)

    assertThat(grid[0, 0].grapheme).isEqualTo("▀")
    assertThat(grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(grid[1, 0].grapheme).isEqualTo("▀")

    // Negative control: missing bitmap ID gracefully falls back to solid paint.color (green).
    val missingBundle = PaintBundle()
    missingBundle.setStyle(PaintBundle.STYLE_FILL)
    missingBundle.setColor(green)
    missingBundle.setTextureShader(999, 1, 1, 0, 1)
    paint.applyPaint(missingBundle)
    paint.drawRect(24f, 0f, 40f, 16f)
    assertThat(grid[3, 0].bg).isEqualTo(TerminalColor.Rgb(green))
    assertThat(grid[3, 0].grapheme).isEqualTo(" ")
  }

  @Test
  fun drawCircle_textureShaderTiledBitmap_samplesInteriorHalfBlocksAndEdges() {
    val cyan = 0xFF00FFFF.toInt()
    val magenta = 0xFFFF00FF.toInt()
    // 1x16 striped bitmap: top 8 rows cyan, bottom 8 rows magenta.
    val pixels = IntArray(16) { y -> if (y < 8) cyan else magenta }
    val context = TerminalRemoteContext()
    loadArgbBitmap(context, 11, 1, 16, pixels)
    val (grid, paint) = newContext(context, columns = 12, rows = 6)

    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setColor(0xFF000000.toInt())
    bundle.setTextureShader(11, 1, 1, 0, 1)
    paint.applyPaint(bundle)
    paint.drawCircle(48f, 48f, 36f)

    // Center cell (6, 3) is inside the circle and should render as half-block cyan/magenta, not
    // fallback black.
    val center = grid[6, 3]
    assertThat(center.grapheme).isEqualTo("▀")
    assertThat(center.fg).isEqualTo(TerminalColor.Rgb(cyan))
    assertThat(center.bg).isEqualTo(TerminalColor.Rgb(magenta))

    // At least one partial Braille edge cell on the circle perimeter must sample cyan or magenta.
    var texturedBrailleEdges = 0
    for (row in 0 until 6) {
      for (col in 0 until 12) {
        val cell = grid[col, row]
        val isBraille = cell.grapheme.length == 1 && cell.grapheme[0] in '\u2801'..'\u28FF'
        val isTextured = cell.fg == TerminalColor.Rgb(cyan) || cell.fg == TerminalColor.Rgb(magenta)
        if (isBraille && isTextured) texturedBrailleEdges++
      }
    }
    assertThat(texturedBrailleEdges).isGreaterThan(0)
    // Outer corner (0, 0) stays untouched.
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawRect_textureShaderDecalHalfTransparent_emitsLowerHalfBlockAndPreservesBackdrop() {
    val blue = 0xFF0000FF.toInt()
    val yellow = 0xFFFFFF00.toInt()
    // 8x16 bitmap: top 8 rows fully transparent, bottom 8 rows opaque blue.
    val pixels = IntArray(8 * 16) { idx -> if (idx / 8 < 8) 0x00000000 else blue }
    val context = TerminalRemoteContext()
    loadArgbBitmap(context, 12, 8, 16, pixels)
    val (grid, paint) = newContext(context, columns = 4, rows = 2)

    // Pre-fill col 1 with yellow backdrop; leave col 0 at TerminalColor.Default.
    grid[1, 0] = Cell(grapheme = " ", bg = TerminalColor.Rgb(yellow))
    grid[2, 0] = Cell(grapheme = " ", bg = TerminalColor.Rgb(yellow))

    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_FILL)
    bundle.setTextureShader(12, 3, 3, 0, 1) // DECAL x/y
    paint.applyPaint(bundle)
    paint.drawRect(0f, 0f, 24f, 16f)

    // Over TerminalColor.Default, transparent top + opaque bottom emits ▄ (fg=blue, bg=Default).
    assertThat(grid[0, 0].grapheme).isEqualTo("▄")
    assertThat(grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(grid[0, 0].bg).isEqualTo(TerminalColor.Default)

    // Beyond bitmap width (x >= 8 -> cols 1..2) in DECAL mode, existing yellow backdrop stays
    // intact.
    assertThat(grid[1, 0].bg).isEqualTo(TerminalColor.Rgb(yellow))
    assertThat(grid[1, 0].grapheme).isEqualTo(" ")
    assertThat(grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(yellow))

    // Also verify transparent top over an RGB backdrop preserves the RGB backdrop in the top half.
    val (bgGrid, bgPaint) = newContext(context, columns = 2, rows = 1)
    bgGrid[0, 0] = Cell(grapheme = " ", bg = TerminalColor.Rgb(yellow))
    bgPaint.applyPaint(bundle)
    bgPaint.drawRect(0f, 0f, 8f, 16f)
    assertThat(bgGrid[0, 0].grapheme).isEqualTo("▄")
    assertThat(bgGrid[0, 0].fg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(bgGrid[0, 0].bg).isEqualTo(TerminalColor.Rgb(yellow))
  }

  @Test
  fun drawLine_textureShaderWithTranslate_samplesLocalCoordsOnBrailleStroke() {
    val red = 0xFFFF0000.toInt()
    val green = 0xFF00FF00.toInt()
    // 16x1 bitmap: left 8px red, right 8px green.
    val pixels = IntArray(16) { x -> if (x < 8) red else green }
    val context = TerminalRemoteContext()
    loadArgbBitmap(context, 13, 16, 1, pixels)
    val (grid, paint) = newContext(context, columns = 6, rows = 2)

    val bundle = PaintBundle()
    bundle.setStyle(PaintBundle.STYLE_STROKE)
    bundle.setColor(0xFF000000.toInt())
    bundle.setTextureShader(13, 0, 0, 0, 1) // CLAMP
    paint.applyPaint(bundle)

    // Translate right by 16px (2 cols): local x in [0, 8) maps to world col 2 (red),
    // and local x in [8, 16) maps to world col 3 (green).
    paint.save()
    paint.translate(16f, 0f)
    paint.drawLine(0f, 8f, 16f, 8f)
    paint.restore()

    assertThat(grid[2, 0].fg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(grid[3, 0].fg).isEqualTo(TerminalColor.Rgb(green))
    assertThat(grid[0, 0]).isEqualTo(Cell.EMPTY)
  }

  private fun loadArgbBitmap(
    context: TerminalRemoteContext,
    id: Int,
    width: Int,
    height: Int,
    pixels: IntArray,
  ) {
    val bytes = ByteArray(pixels.size * 4)
    pixels.forEachIndexed { index, argb ->
      val base = index * 4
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

  private fun newContext(
    context: TerminalRemoteContext,
    columns: Int,
    rows: Int,
  ): Pair<CellGrid, StandardPaintContext> {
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
    return grid to StandardPaintContext(context, metrics, surface)
  }
}
