package dev.rcli.conformance.screenshot

import com.google.common.truth.Truth.assertThat
import dev.rcli.core.profile.TerminalTheme
import dev.rcli.core.surface.Cell
import dev.rcli.core.surface.CellAttrs
import dev.rcli.core.surface.CellGrid
import dev.rcli.core.surface.CellRect
import dev.rcli.core.surface.GraphicsLayer
import dev.rcli.core.surface.TerminalColor
import dev.rcli.core.surface.TerminalFrame
import dev.rcli.core.surface.TextScale
import dev.rcli.core.surface.UnderlineStyle
import kotlin.test.assertFailsWith
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Test

class AnsiToPngRendererTest {
  @Test
  fun rendersDeterministicPngWithZOrderedLayersAndDecorations() {
    val grid = CellGrid(columns = 4, rows = 2)
    // Cell (0,0): solid green background, space character.
    grid[0, 0] = Cell(" ", bg = TerminalColor.Rgb.of(0, 200, 0))
    // Cell (1,0): solid red block glyph over negative-z blue layer.
    grid[1, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0), attrs = CellAttrs(bold = true))
    // Cell (2,0): red block glyph covered by positive-z cyan layer.
    grid[2, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0))
    // Cell (3,0): double yellow underline + magenta strikethrough on space for clean pixel checks.
    grid[3, 0] =
      Cell(
        " ",
        fg = TerminalColor.Rgb.of(240, 0, 240),
        attrs =
          CellAttrs(
            underlineStyle = UnderlineStyle.DOUBLE,
            underlineColor = TerminalColor.Rgb.of(240, 240, 0),
            strikethrough = true,
          ),
      )

    val blueLayer =
      solidRgbaLayer(id = 1, zIndex = -5, bounds = CellRect(1, 0, 2, 1), r = 0, g = 0, b = 250)
    val cyanLayer =
      solidRgbaLayer(id = 2, zIndex = 5, bounds = CellRect(2, 0, 3, 1), r = 0, g = 220, b = 220)
    val frame = TerminalFrame(grid.snapshot(), listOf(cyanLayer, blueLayer))

    val pngA =
      AnsiToPngRenderer.renderToPng(
        frame,
        theme = TerminalTheme.DARK,
        cellWidthPx = 10,
        cellHeightPx = 20,
      )
    val pngB =
      AnsiToPngRenderer.renderToPng(
        frame,
        theme = TerminalTheme.DARK,
        cellWidthPx = 10,
        cellHeightPx = 20,
      )

    assertThat(pngA).isEqualTo(pngB)
    assertThat(pngA.take(8).map { it.toInt() and 0xFF })
      .containsExactly(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
      .inOrder()

    decodeBitmap(pngA) { bitmap ->
      assertThat(bitmap.width).isEqualTo(40)
      assertThat(bitmap.height).isEqualTo(40)

      // Cell (0,0) center -> green background.
      val cell0 = bitmap.getColor(5, 10)
      assertThat(green(cell0)).isEqualTo(200)
      assertThat(red(cell0)).isEqualTo(0)

      // Cell (1,0) center -> red full-block drawn ABOVE negative-z blue layer.
      val cell1 = bitmap.getColor(15, 10)
      assertThat(red(cell1)).isEqualTo(240)
      assertThat(blue(cell1)).isEqualTo(0)

      // Cell (2,0) center -> positive-z cyan layer drawn ABOVE red glyph.
      val cell2 = bitmap.getColor(25, 10)
      assertThat(red(cell2)).isEqualTo(0)
      assertThat(green(cell2)).isEqualTo(220)
      assertThat(blue(cell2)).isEqualTo(220)

      // Cell (3,0) decorations: strikethrough at midline (y=10), double yellow underline at
      // y=15 and y=18, and negative control untouched dark background at top (y=3).
      val strikePixel = bitmap.getColor(35, 10)
      assertThat(red(strikePixel)).isGreaterThan(150)
      assertThat(blue(strikePixel)).isGreaterThan(150)
      assertThat(green(strikePixel)).isLessThan(50)

      val upperUnderline = bitmap.getColor(35, 15)
      val lowerUnderline = bitmap.getColor(35, 18)
      assertThat(red(upperUnderline)).isGreaterThan(150)
      assertThat(green(upperUnderline)).isGreaterThan(150)
      assertThat(red(lowerUnderline)).isGreaterThan(150)
      assertThat(green(lowerUnderline)).isGreaterThan(150)

      val untouchedTop = bitmap.getColor(35, 3)
      assertThat(untouchedTop).isEqualTo(0xFF181A1F.toInt())
    }
  }

  @Test
  fun rendersEdgeToEdgeBoxDrawingAndBlockElementsWithoutGaps() {
    val grid = CellGrid(columns = 4, rows = 3)
    val fg = TerminalColor.Rgb.of(0, 220, 120)
    val bg = TerminalColor.Rgb.of(16, 20, 24)
    val boxLines = listOf("╭─╮█", "│ │▀", "╰─╯▌")
    boxLines.forEachIndexed { row, line ->
      line.forEachIndexed { col, ch -> grid[col, row] = Cell(ch.toString(), fg = fg, bg = bg) }
    }

    val png =
      AnsiToPngRenderer.renderToPng(
        grid.snapshot(),
        theme = TerminalTheme.DARK,
        cellWidthPx = 10,
        cellHeightPx = 20,
      )
    decodeBitmap(png) { bitmap ->
      // Horizontal seam between '╭' (col 0), '─' (col 1), and '╮' (col 2) at y=10 (centered on
      // 1.5px antialiased stroke -> 75% coverage, matching midpoint brightness identically).
      val horizMidGreen = green(bitmap.getColor(15, 10))
      assertThat(horizMidGreen).isGreaterThan(150)
      for (x in listOf(9, 10, 19, 20)) {
        assertThat(kotlin.math.abs(green(bitmap.getColor(x, 10)) - horizMidGreen)).isAtMost(5)
      }
      // Vertical seam between '╭' (row 0), '│' (row 1), and '╰' (row 2) at x=5.
      val vertMidGreen = green(bitmap.getColor(5, 30))
      assertThat(vertMidGreen).isGreaterThan(150)
      for (y in listOf(19, 20, 39, 40)) {
        assertThat(kotlin.math.abs(green(bitmap.getColor(5, y)) - vertMidGreen)).isAtMost(5)
      }
      // Negative control: box interior center stays card background.
      val interior = bitmap.getColor(15, 30)
      assertThat(red(interior)).isEqualTo(16)
      assertThat(green(interior)).isEqualTo(20)
      assertThat(blue(interior)).isEqualTo(24)

      // Block elements in col 3: '█' covers full cell, '▀' covers top half only, '▌' left half.
      assertThat(green(bitmap.getColor(30, 0))).isEqualTo(220)
      assertThat(green(bitmap.getColor(39, 19))).isEqualTo(220)
      assertThat(green(bitmap.getColor(35, 22))).isEqualTo(220)
      assertThat(green(bitmap.getColor(35, 37))).isEqualTo(20)
      assertThat(green(bitmap.getColor(31, 50))).isEqualTo(220)
      assertThat(green(bitmap.getColor(38, 50))).isEqualTo(20)
    }
  }

  @Test
  fun rendersWideCharacterReversedBackgroundAcrossBothColumns() {
    val grid = CellGrid(columns = 3, rows = 1)
    grid[0, 0] =
      Cell(
        grapheme = "漢",
        displayWidth = 2,
        fg = TerminalColor.Rgb.of(0, 210, 0),
        bg = TerminalColor.Rgb.of(0, 0, 200),
        attrs = CellAttrs(reverse = true),
      )
    grid[1, 0] = Cell.continuation(bg = TerminalColor.Rgb.of(0, 0, 200))
    grid[2, 0] = Cell(" ")

    val png =
      AnsiToPngRenderer.renderToPng(
        grid.snapshot(),
        theme = TerminalTheme.DARK,
        cellWidthPx = 10,
        cellHeightPx = 20,
      )
    decodeBitmap(png) { bitmap ->
      // Reversed background (green) must span col 0 and continuation col 1; col 2 stays default.
      assertThat(green(bitmap.getColor(1, 1))).isEqualTo(210)
      assertThat(green(bitmap.getColor(18, 1))).isEqualTo(210)
      assertThat(bitmap.getColor(25, 1)).isEqualTo(0xFF181A1F.toInt())
    }
  }

  @Test
  fun supportsLightThemeDimItalicAndScaledText() {
    val lightGrid = CellGrid(columns = 2, rows = 1)
    lightGrid[0, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0))
    lightGrid[1, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0), attrs = CellAttrs(dim = true))

    val lightEmpty = CellGrid(columns = 1, rows = 1)
    val lightBgPng = AnsiToPngRenderer.renderToPng(lightEmpty.snapshot(), TerminalTheme.LIGHT)
    val darkBgPng = AnsiToPngRenderer.renderToPng(lightEmpty.snapshot(), TerminalTheme.DARK)
    decodeBitmap(lightBgPng) { b -> assertThat(b.getColor(2, 2)).isEqualTo(0xFFFAFAFA.toInt()) }
    decodeBitmap(darkBgPng) { b -> assertThat(b.getColor(2, 2)).isEqualTo(0xFF181A1F.toInt()) }

    val dimPng = AnsiToPngRenderer.renderToPng(lightGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(dimPng) { bitmap ->
      val fullRed = red(bitmap.getColor(5, 10))
      val dimRed = red(bitmap.getColor(15, 10))
      assertThat(fullRed).isEqualTo(240)
      assertThat(dimRed).isLessThan(160)
      assertThat(dimRed).isGreaterThan(80)
    }

    // Italic must alter cell (0,0) and restore canvas state so cell (2,0) matches upright control.
    val italicGrid = CellGrid(columns = 3, rows = 1)
    italicGrid[0, 0] = Cell("I", attrs = CellAttrs(italic = true))
    italicGrid[2, 0] = Cell("H")
    val uprightGrid = CellGrid(columns = 3, rows = 1)
    uprightGrid[0, 0] = Cell("I")
    uprightGrid[2, 0] = Cell("H")
    val italicPng = AnsiToPngRenderer.renderToPng(italicGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    val uprightPng =
      AnsiToPngRenderer.renderToPng(uprightGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    assertThat(italicPng).isNotEqualTo(uprightPng)
    decodeBitmap(italicPng) { italicBmp ->
      decodeBitmap(uprightPng) { uprightBmp ->
        // Cell (2,0) pixels must be identical, proving canvas.restore() cleared the italic skew.
        for (y in 0 until 20) {
          for (x in 20 until 30) {
            assertThat(italicBmp.getColor(x, y)).isEqualTo(uprightBmp.getColor(x, y))
          }
        }
      }
    }

    // Scaled text (scale = 2) spills into row 1; normal text (negative control) does not.
    val scaledGrid = CellGrid(columns = 2, rows = 2)
    scaledGrid[0, 0] = Cell("H", textScale = TextScale(scale = 2))
    val normalGrid = CellGrid(columns = 2, rows = 2)
    normalGrid[0, 0] = Cell("H", textScale = TextScale.NORMAL)
    val scaledPng = AnsiToPngRenderer.renderToPng(scaledGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    val normalPng = AnsiToPngRenderer.renderToPng(normalGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(scaledPng) { scaledBmp ->
      assertThat(hasNonDefaultPixelInRegion(scaledBmp, 0, 20, 20, 40, 0xFF181A1F.toInt())).isTrue()
    }
    decodeBitmap(normalPng) { normalBmp ->
      assertThat(hasNonDefaultPixelInRegion(normalBmp, 0, 20, 20, 40, 0xFF181A1F.toInt())).isFalse()
    }
  }

  @Test
  fun rejectsEmptyGridInvalidCellSizesAndOversizedDimensions() {
    val empty = CellGrid(0, 0).snapshot()
    assertFailsWith<IllegalArgumentException> { AnsiToPngRenderer.renderToPng(empty) }

    val small = CellGrid(2, 1).snapshot()
    assertFailsWith<IllegalArgumentException> {
      AnsiToPngRenderer.renderToPng(small, cellWidthPx = 0)
    }
    assertFailsWith<IllegalArgumentException> {
      AnsiToPngRenderer.renderToPng(small, cellHeightPx = -10)
    }

    val wide = CellGrid(columns = 2000, rows = 1).snapshot()
    assertFailsWith<IllegalArgumentException> {
      AnsiToPngRenderer.renderToPng(wide, cellWidthPx = 10, cellHeightPx = 20)
    }
  }

  private fun decodeBitmap(png: ByteArray, block: (Bitmap) -> Unit) {
    Image.makeFromEncoded(png).use { image ->
      Bitmap().use { bitmap ->
        bitmap.allocPixels(image.imageInfo)
        assertThat(image.readPixels(bitmap, 0, 0)).isTrue()
        block(bitmap)
      }
    }
  }

  private fun hasNonDefaultPixelInRegion(
    bitmap: Bitmap,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    defaultArgb: Int,
  ): Boolean {
    for (y in top until bottom) {
      for (x in left until right) {
        if (bitmap.getColor(x, y) != defaultArgb) return true
      }
    }
    return false
  }

  private fun red(argb: Int): Int = (argb ushr 16) and 0xFF

  private fun green(argb: Int): Int = (argb ushr 8) and 0xFF

  private fun blue(argb: Int): Int = argb and 0xFF

  private fun solidRgbaLayer(
    id: Int,
    zIndex: Int,
    bounds: CellRect,
    r: Int,
    g: Int,
    b: Int,
  ): GraphicsLayer {
    val pixels = byteArrayOf(r.toByte(), g.toByte(), b.toByte(), 255.toByte())
    return GraphicsLayer(
      id = id,
      zIndex = zIndex,
      bounds = bounds,
      pixelWidth = 1,
      pixelHeight = 1,
      contentHash = id.toLong(),
      rgbaPixels = pixels,
    )
  }
}
