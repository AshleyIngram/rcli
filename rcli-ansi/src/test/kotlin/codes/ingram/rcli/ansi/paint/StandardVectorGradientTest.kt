package codes.ingram.rcli.ansi.paint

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

class StandardVectorGradientTest {

  @Test
  fun drawCircle_verticalLinearGradient_interpolatesPerCellFromTopToBottom() {
    val harness = createHarness(columns = 6, rows = 6)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setLinearGradient(
        intArrayOf(0xFF00FF00.toInt(), 0xFF0000FF.toInt()),
        0,
        null,
        0f,
        0f,
        0f,
        96f,
        0,
      )
    }

    harness.paint.drawCircle(24f, 48f, 24f)

    // Row 1 is the top Braille edge (color in fg); rows 2..3 are solid interior cells (color in
    // bg).
    val topEdgeColor = harness.grid[3, 1].fg as TerminalColor.Rgb
    val upperInterior = harness.grid[3, 2]
    val lowerInterior = harness.grid[3, 3]
    assertThat(upperInterior.grapheme).isEqualTo(" ")
    assertThat(lowerInterior.grapheme).isEqualTo(" ")
    val upperBg = upperInterior.bg as TerminalColor.Rgb
    val lowerBg = lowerInterior.bg as TerminalColor.Rgb
    assertThat(topEdgeColor.green).isGreaterThan(upperBg.green)
    assertThat(upperBg.green).isGreaterThan(lowerBg.green)
    assertThat(lowerBg.blue).isGreaterThan(topEdgeColor.blue)
  }

  @Test
  fun drawLine_translatedHorizontalGradient_mapsLocalCoordinatesPerCell() {
    val harness = createHarness(columns = 6, rows = 2)
    harness.paint.save()
    harness.paint.translate(16f, 0f)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setLinearGradient(
        intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        0,
        null,
        0f,
        0f,
        32f,
        0f,
        0,
      )
    }
    harness.paint.drawLine(0f, 8f, 32f, 8f)
    harness.paint.restore()

    val startFg = harness.grid[2, 0].fg as TerminalColor.Rgb
    val endFg = harness.grid[5, 0].fg as TerminalColor.Rgb
    // Col 2 maps to localX = 4 (t = 0.125 -> R=223, B=32); world space would yield R=96, B=159.
    assertThat(startFg.red).isGreaterThan(200)
    assertThat(startFg.red).isGreaterThan(startFg.blue)
    assertThat(startFg.red).isGreaterThan(endFg.red)
    assertThat(endFg.blue).isGreaterThan(startFg.blue)
    assertThat(harness.grid[0, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawLine_offsetClipRect_clipsOutsideAndSamplesAtDestinationCellCoords() {
    val harness = createHarness(columns = 6, rows = 3)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setLinearGradient(
        intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        0,
        null,
        0f,
        0f,
        48f,
        0f,
        0,
      )
    }

    harness.paint.save()
    harness.paint.clipRect(24f, 16f, 48f, 32f)
    harness.paint.drawLine(0f, 24f, 48f, 24f)
    harness.paint.restore()

    // Outside clip stays untouched.
    assertThat(harness.grid[2, 1]).isEqualTo(Cell.EMPTY)
    // Col 3 is at world x = 28 (t = 28/48 = 0.583 -> B > R); un-offset canvas col 0 would be R > B.
    val col3Fg = harness.grid[3, 1].fg as TerminalColor.Rgb
    assertThat(col3Fg.blue).isGreaterThan(col3Fg.red)
  }

  @Test
  fun drawLine_gradientAcrossWideGrapheme_preservesBothColumnsBackdrop() {
    val harness = createHarness(columns = 4, rows = 1)
    val backdrop = TerminalColor.Rgb(0xFF102030.toInt())
    harness.applyPaint { setColor(0xFF102030.toInt()) }
    harness.paint.drawRect(0f, 0f, 32f, 16f)
    harness.grid[1, 0] =
      Cell(grapheme = "界", fg = TerminalColor.Default, bg = backdrop, displayWidth = 2)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setLinearGradient(
        intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        0,
        null,
        0f,
        0f,
        32f,
        0f,
        0,
      )
    }
    harness.paint.drawLine(0f, 8f, 32f, 8f)

    assertThat(harness.grid[1, 0].bg).isEqualTo(backdrop)
    assertThat(harness.grid[2, 0].bg).isEqualTo(backdrop)
  }

  @Test
  fun drawLine_transparentToOpaqueGradient_skipsTransparentStartAndDrawsOpaqueEnd() {
    val harness = createHarness(columns = 4, rows = 1)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setLinearGradient(
        intArrayOf(0x00FF0000, 0x00FF0000, 0xFFFF0000.toInt()),
        0,
        floatArrayOf(0f, 0.5f, 1f),
        0f,
        0f,
        32f,
        0f,
        0,
      )
    }

    harness.paint.drawLine(0f, 8f, 32f, 8f)

    assertThat(harness.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[3, 0].fg).isInstanceOf(TerminalColor.Rgb::class.java)
    assertThat((harness.grid[3, 0].fg as TerminalColor.Rgb).red).isEqualTo(255)
  }

  @Test
  fun drawCircle_translucentGradientOverBackdrop_blendsInteriorWithBackdrop() {
    val harness = createHarness(columns = 4, rows = 4)
    val white = TerminalColor.Rgb(0xFFFFFFFF.toInt())
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    harness.paint.drawRect(0f, 0f, 32f, 64f)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setLinearGradient(
        intArrayOf(0x80FF0000.toInt(), 0x800000FF.toInt()),
        0,
        null,
        0f,
        0f,
        0f,
        64f,
        0,
      )
    }
    harness.paint.drawCircle(16f, 32f, 16f)

    val center = harness.grid[2, 2]
    assertThat(center.grapheme).isEqualTo(" ")
    val bg = center.bg as TerminalColor.Rgb
    // Blended over white backdrop: green channel is lifted above 100 (unblended is 0).
    assertThat(bg.green).isGreaterThan(100)
    assertThat(bg).isNotEqualTo(white)
  }

  @Test
  fun drawCircle_filledVsStroked_usesSolidBgForInteriorAndBrailleForEdgesAndStroke() {
    val filledHarness = createHarness(columns = 8, rows = 6)
    val strokedHarness = createHarness(columns = 8, rows = 6)
    val cyan = 0xFF00CCDD.toInt()

    filledHarness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(cyan)
    }
    filledHarness.paint.drawCircle(32f, 48f, 28f)

    strokedHarness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(cyan)
    }
    strokedHarness.paint.drawCircle(32f, 48f, 28f)

    // Filled circle interior cell is a solid space cell with fill color in bg.
    assertThat(filledHarness.grid[4, 3])
      .isEqualTo(Cell(grapheme = " ", bg = TerminalColor.Rgb(cyan)))
    // Filled circle boundary retains Braille edge cells.
    val hasBrailleEdge =
      (0 until 6).any { r ->
        (0 until 8).any { c ->
          val g = filledHarness.grid[c, r].grapheme
          g.length == 1 && g[0] in '\u2801'..'\u28FE'
        }
      }
    assertThat(hasBrailleEdge).isTrue()
    // Negative control: stroked circle never converts any cell to a solid space fill.
    val strokeHasSolidFill =
      (0 until 6).any { r ->
        (0 until 8).any { c ->
          val cell = strokedHarness.grid[c, r]
          cell.grapheme == " " && cell.bg != TerminalColor.Default
        }
      }
    assertThat(strokeHasSolidFill).isFalse()
  }

  @Test
  fun drawCircle_translucentSolidFillOverBackdrop_blendsInteriorOverBackdrop() {
    val harness = createHarness(columns = 6, rows = 4)
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    harness.paint.drawRect(0f, 0f, 24f, 64f)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(0x80FF0000.toInt())
    }
    harness.paint.drawCircle(24f, 32f, 20f)

    // Left of center (col 2, row 2) is over white backdrop -> blended pink (255, 127, 127).
    val blended = harness.grid[2, 2].bg as TerminalColor.Rgb
    assertThat(blended.red).isEqualTo(255)
    assertThat(blended.green).isIn(127..128)
    assertThat(blended.blue).isIn(127..128)
    // Negative control: right of center (col 3, row 2) is over unknown default backdrop -> raw
    // source.
    assertThat(harness.grid[3, 2].bg).isEqualTo(TerminalColor.Rgb(0x80FF0000.toInt()))
  }

  @Test
  fun drawLine_translucentSolidOverBackdrop_blendsFgAndPreservesBackdrop() {
    val harness = createHarness(columns = 4, rows = 1)
    val white = TerminalColor.Rgb(0xFFFFFFFF.toInt())
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    harness.paint.drawRect(0f, 0f, 16f, 16f)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0x80FF0000.toInt())
    }
    harness.paint.drawLine(0f, 8f, 32f, 8f)

    // Col 0 over white backdrop stays Braille, preserves white bg, and blends fg to pink.
    val overWhite = harness.grid[0, 0]
    assertThat(overWhite.grapheme.length).isEqualTo(1)
    assertThat(overWhite.grapheme[0]).isIn('\u2801'..'\u28FF')
    assertThat(overWhite.bg).isEqualTo(white)
    val blendedFg = overWhite.fg as TerminalColor.Rgb
    assertThat(blendedFg.red).isEqualTo(255)
    assertThat(blendedFg.green).isIn(127..128)
    assertThat(blendedFg.blue).isIn(127..128)

    // Negative control: col 3 over unknown default backdrop stays Braille with unblended fg.
    val overDefault = harness.grid[3, 0]
    assertThat(overDefault.grapheme[0]).isIn('\u2801'..'\u28FF')
    assertThat(overDefault.bg).isEqualTo(TerminalColor.Default)
    assertThat(overDefault.fg).isEqualTo(TerminalColor.Rgb(0x80FF0000.toInt()))
  }

  @Test
  fun drawCircle_zeroAlphaGradient_drawsNothing() {
    val harness = createHarness(columns = 4, rows = 4)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setAlpha(0f)
      setLinearGradient(
        intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        0,
        null,
        0f,
        0f,
        0f,
        64f,
        0,
      )
    }

    harness.paint.drawCircle(16f, 32f, 16f)

    assertThat(harness.grid[2, 2]).isEqualTo(Cell.EMPTY)
  }

  private fun createHarness(columns: Int, rows: Int): VectorGradientHarness {
    val metrics =
      TerminalMetrics(columns = columns, rows = rows, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val context = TerminalRemoteContext()
    val surface = VectorGradientSurfaceWriter(columns, rows)
    val paint = StandardPaintContext(context, metrics, surface)
    return VectorGradientHarness(surface, paint)
  }

  private class VectorGradientHarness(
    val surface: VectorGradientSurfaceWriter,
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

  private class VectorGradientSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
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
