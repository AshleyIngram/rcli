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
import dev.rcli.core.surface.UnderlineStyle
import kotlin.test.assertFailsWith
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Test

class AnsiToPngRendererTest {
  @Test
  fun rendersDeterministicPngWithExactDimensionsAndZOrderedGraphicsLayers() {
    val grid = CellGrid(columns = 4, rows = 2)
    // Cell (0,0): solid green background, space character.
    grid[0, 0] = Cell(" ", bg = TerminalColor.Rgb.of(0, 200, 0))
    // Cell (1,0): solid red block glyph over negative-z blue layer.
    grid[1, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0), attrs = CellAttrs(bold = true))
    // Cell (2,0): red block glyph covered by positive-z cyan layer.
    grid[2, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0))
    // Cell (3,0): underlined glyph (smoke-tests decoration path).
    grid[3, 0] =
      Cell(
        "U",
        fg = TerminalColor.Rgb.of(255, 255, 255),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.DOUBLE, strikethrough = true),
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

    // Determinism: two renders of identical frame must be byte-for-byte identical.
    assertThat(pngA).isEqualTo(pngB)
    // PNG magic signature.
    assertThat(pngA.take(8).map { it.toInt() and 0xFF })
      .containsExactly(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
      .inOrder()

    Image.makeFromEncoded(pngA).use { image ->
      assertThat(image.width).isEqualTo(40)
      assertThat(image.height).isEqualTo(40)

      val bitmap = Bitmap()
      bitmap.allocPixels(image.imageInfo)
      assertThat(image.readPixels(bitmap, 0, 0)).isTrue()

      // Cell (0,0) center (5, 10) -> green background.
      val cell0 = bitmap.getColor(5, 10)
      assertThat((cell0 ushr 8) and 0xFF).isEqualTo(200)
      assertThat((cell0 ushr 16) and 0xFF).isEqualTo(0)

      // Cell (1,0) center (15, 10) -> red full-block glyph drawn ABOVE negative-z blue layer.
      val cell1 = bitmap.getColor(15, 10)
      assertThat((cell1 ushr 16) and 0xFF).isGreaterThan(200)
      assertThat(cell1 and 0xFF).isLessThan(40)

      // Cell (2,0) center (25, 10) -> positive-z cyan layer drawn ABOVE red glyph.
      val cell2 = bitmap.getColor(25, 10)
      assertThat((cell2 ushr 16) and 0xFF).isEqualTo(0)
      assertThat((cell2 ushr 8) and 0xFF).isEqualTo(220)
      assertThat(cell2 and 0xFF).isEqualTo(220)

      bitmap.close()
    }
  }

  @Test
  fun rejectsEmptyGridAndInvalidCellSizes() {
    val empty = CellGrid(0, 0).snapshot()
    assertFailsWith<IllegalArgumentException> { AnsiToPngRenderer.renderToPng(empty) }

    val small = CellGrid(2, 1).snapshot()
    assertFailsWith<IllegalArgumentException> {
      AnsiToPngRenderer.renderToPng(small, cellWidthPx = 0)
    }
    assertFailsWith<IllegalArgumentException> {
      AnsiToPngRenderer.renderToPng(small, cellHeightPx = -10)
    }
  }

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
