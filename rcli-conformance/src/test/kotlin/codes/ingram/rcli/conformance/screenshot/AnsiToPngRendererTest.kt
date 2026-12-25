package codes.ingram.rcli.conformance.screenshot

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.test.assertFailsWith
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.jupiter.api.Test

class AnsiToPngRendererTest {
  @Test
  fun renderToPng_zOrderedAndTranslucentLayers_rendersDeterministicComposite() {
    val grid = CellGrid(columns = 5, rows = 1)
    // Cell (0,0): solid green background.
    grid[0, 0] = Cell(" ", bg = TerminalColor.Rgb.of(0, 200, 0))
    // Cell (1,0): upper-half block '▀' over negative-z blue layer -> top red, bottom blue!
    grid[1, 0] = Cell("▀", fg = TerminalColor.Rgb.of(240, 0, 0))
    // Cell (2,0): red block covered by zIndex == 0 layer (boundary: z == 0 composites above text).
    grid[2, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0))
    // Cell (3,0): overlapping out-of-order positive layers (z=10 before z=2) -> higher z wins.
    grid[3, 0] = Cell(" ")
    // Cell (4,0): semi-transparent UNPREMUL blue layer over solid green background -> blended.
    grid[4, 0] = Cell(" ", bg = TerminalColor.Rgb.of(0, 200, 0))

    val behindBlue =
      solidRgbaLayer(id = 1, zIndex = -5, bounds = CellRect(1, 0, 2, 1), r = 0, g = 0, b = 250)
    val zeroZCyan =
      solidRgbaLayer(id = 2, zIndex = 0, bounds = CellRect(2, 0, 3, 1), r = 0, g = 220, b = 220)
    val highZYellow =
      solidRgbaLayer(id = 3, zIndex = 10, bounds = CellRect(3, 0, 4, 1), r = 240, g = 220, b = 0)
    val lowZMagenta =
      solidRgbaLayer(id = 4, zIndex = 2, bounds = CellRect(3, 0, 4, 1), r = 220, g = 0, b = 220)
    val translucentBlue =
      solidRgbaLayer(
        id = 5,
        zIndex = 3,
        bounds = CellRect(4, 0, 5, 1),
        r = 0,
        g = 0,
        b = 250,
        a = 128,
      )

    // Pass layers intentionally out of z-order to verify z-sorting.
    val frame =
      TerminalFrame(
        grid.snapshot(),
        listOf(highZYellow, translucentBlue, zeroZCyan, lowZMagenta, behindBlue),
      )

    val pngA = AnsiToPngRenderer.renderToPng(frame, TerminalTheme.DARK, 10, 20)
    val pngB = AnsiToPngRenderer.renderToPng(frame, TerminalTheme.DARK, 10, 20)
    assertThat(pngA).isEqualTo(pngB)
    assertThat(pngA.take(8).map { it.toInt() and 0xFF })
      .containsExactly(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
      .inOrder()

    decodeBitmap(pngA) { bitmap ->
      assertThat(bitmap.width).isEqualTo(50)
      assertThat(bitmap.height).isEqualTo(20)

      // Cell (0,0): green background.
      assertThat(green(bitmap.getColor(5, 10))).isEqualTo(200)

      // Cell (1,0): top half red glyph ABOVE negative-z layer; bottom half blue layer visible!
      val topHalf = bitmap.getColor(15, 4)
      val bottomHalf = bitmap.getColor(15, 16)
      assertThat(red(topHalf)).isEqualTo(240)
      assertThat(blue(topHalf)).isEqualTo(0)
      assertThat(blue(bottomHalf)).isEqualTo(250)
      assertThat(red(bottomHalf)).isEqualTo(0)

      // Cell (2,0): zIndex == 0 cyan layer draws ABOVE red block.
      val cell2 = bitmap.getColor(25, 10)
      assertThat(red(cell2)).isEqualTo(0)
      assertThat(green(cell2)).isEqualTo(220)
      assertThat(blue(cell2)).isEqualTo(220)

      // Cell (3,0): z=10 yellow wins over z=2 magenta despite being passed first.
      val cell3 = bitmap.getColor(35, 10)
      assertThat(red(cell3)).isEqualTo(240)
      assertThat(green(cell3)).isEqualTo(220)
      assertThat(blue(cell3)).isEqualTo(0)

      // Cell (4,0): 50% alpha blue over green yields blended green + blue channels.
      val cell4 = bitmap.getColor(45, 10)
      assertThat(green(cell4)).isIn(80..120)
      assertThat(blue(cell4)).isIn(105..145)
    }
  }

  @Test
  fun renderToPng_oversizedLayerBounds_clipsCleanlyWithoutOverflow() {
    val grid = CellGrid(columns = 2, rows = 2)
    val hugeLayer =
      solidRgbaLayer(
        id = 1,
        zIndex = 1,
        bounds = CellRect(0, 0, Int.MAX_VALUE, Int.MAX_VALUE),
        r = 10,
        g = 180,
        b = 90,
      )
    val png =
      AnsiToPngRenderer.renderToPng(
        TerminalFrame(grid.snapshot(), listOf(hugeLayer)),
        TerminalTheme.DARK,
        cellWidthPx = 10,
        cellHeightPx = 20,
      )
    decodeBitmap(png) { bitmap ->
      assertThat(bitmap.width).isEqualTo(20)
      assertThat(bitmap.height).isEqualTo(40)
      val pixel = bitmap.getColor(10, 20)
      assertThat(red(pixel)).isEqualTo(10)
      assertThat(green(pixel)).isEqualTo(180)
      assertThat(blue(pixel)).isEqualTo(90)
    }
  }

  @Test
  fun renderToPng_allUnderlineStylesAndSmallCells_rendersDistinctDecorations() {
    val styles =
      listOf(
        UnderlineStyle.NONE,
        UnderlineStyle.SINGLE,
        UnderlineStyle.DOUBLE,
        UnderlineStyle.CURLY,
        UnderlineStyle.DOTTED,
        UnderlineStyle.DASHED,
      )
    val pngsByStyle = styles.associateWith { style ->
      val grid = CellGrid(columns = 2, rows = 1)
      val cell =
        Cell(
          " ",
          fg = TerminalColor.Rgb.of(240, 0, 240),
          attrs =
            CellAttrs(
              underlineStyle = style,
              underlineColor = TerminalColor.Rgb.of(240, 240, 0),
              strikethrough = (style == UnderlineStyle.DOUBLE),
            ),
        )
      grid[0, 0] = cell
      grid[1, 0] = cell
      AnsiToPngRenderer.renderToPng(grid.snapshot(), TerminalTheme.DARK, 12, 20)
    }

    // Every underline style must produce a distinct visual output (and NONE leaves bg untouched).
    val uniquePngHex = pngsByStyle.values.map { it.contentHashCode() }.toSet()
    assertThat(uniquePngHex).hasSize(styles.size)

    decodeBitmap(pngsByStyle.getValue(UnderlineStyle.NONE)) { noneBmp ->
      assertThat(hasNonDefaultPixelInRegion(noneBmp, 0, 0, 24, 20, 0xFF181A1F.toInt())).isFalse()
    }
    decodeBitmap(pngsByStyle.getValue(UnderlineStyle.DOUBLE)) { doubleBmp ->
      // Strikethrough at midline (y=10) is magenta; top (y=3) stays dark bg.
      val strike = doubleBmp.getColor(6, 10)
      assertThat(red(strike)).isGreaterThan(150)
      assertThat(blue(strike)).isGreaterThan(150)
      assertThat(doubleBmp.getColor(6, 3)).isEqualTo(0xFF181A1F.toInt())
    }

    // Small cell height (4px) must render all underline styles cleanly inside cell bounds.
    val tinyGrid = CellGrid(columns = 3, rows = 1)
    tinyGrid[0, 0] = Cell(" ", attrs = CellAttrs(underlineStyle = UnderlineStyle.DOUBLE))
    tinyGrid[1, 0] = Cell(" ", attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY))
    tinyGrid[2, 0] = Cell(" ", attrs = CellAttrs(underlineStyle = UnderlineStyle.DOTTED))
    val tinyPng = AnsiToPngRenderer.renderToPng(tinyGrid.snapshot(), TerminalTheme.DARK, 6, 4)
    decodeBitmap(tinyPng) { tinyBmp ->
      assertThat(tinyBmp.width).isEqualTo(18)
      assertThat(tinyBmp.height).isEqualTo(4)
      assertThat(hasNonDefaultPixelInRegion(tinyBmp, 0, 0, 18, 4, 0xFF181A1F.toInt())).isTrue()
    }
  }

  @Test
  fun renderToPng_boxDrawingBlocksAndDimmedCross_rendersSeamlessUniformPixels() {
    val grid = CellGrid(columns = 4, rows = 3)
    val fg = TerminalColor.Rgb.of(0, 220, 120)
    val bg = TerminalColor.Rgb.of(16, 20, 24)
    val boxLines = listOf("╭─╮█", "│ │▀", "╰─╯▌")
    boxLines.forEachIndexed { row, line ->
      line.forEachIndexed { col, ch -> grid[col, row] = Cell(ch.toString(), fg = fg, bg = bg) }
    }

    val png = AnsiToPngRenderer.renderToPng(grid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(png) { bitmap ->
      val horizMidGreen = green(bitmap.getColor(15, 10))
      assertThat(horizMidGreen).isGreaterThan(150)
      for (x in listOf(9, 10, 19, 20)) {
        assertThat(abs(green(bitmap.getColor(x, 10)) - horizMidGreen)).isAtMost(5)
      }
      val vertMidGreen = green(bitmap.getColor(5, 30))
      assertThat(vertMidGreen).isGreaterThan(150)
      for (y in listOf(19, 20, 39, 40)) {
        assertThat(abs(green(bitmap.getColor(5, y)) - vertMidGreen)).isAtMost(5)
      }
      // Negative control: box interior center stays card background.
      val interior = bitmap.getColor(15, 30)
      assertThat(red(interior)).isEqualTo(16)
      assertThat(green(interior)).isEqualTo(20)
      assertThat(blue(interior)).isEqualTo(24)

      // Block elements: '█' full, '▀' top half, '▌' left half.
      assertThat(green(bitmap.getColor(30, 0))).isEqualTo(220)
      assertThat(green(bitmap.getColor(39, 19))).isEqualTo(220)
      assertThat(green(bitmap.getColor(35, 22))).isEqualTo(220)
      assertThat(green(bitmap.getColor(35, 37))).isEqualTo(20)
      assertThat(green(bitmap.getColor(31, 50))).isEqualTo(220)
      assertThat(green(bitmap.getColor(38, 50))).isEqualTo(20)
    }

    // Dimmed cross junction '┼' must have uniform brightness at center matching its straight arms
    // (proving single-pass non-overlapping fill with zero double-blended bright hotspot).
    val dimCross = CellGrid(columns = 1, rows = 1)
    dimCross[0, 0] =
      Cell(
        "┼",
        fg = TerminalColor.Rgb.of(240, 0, 0),
        bg = TerminalColor.Rgb.of(0, 0, 0),
        attrs = CellAttrs(dim = true),
      )
    val dimCrossPng = AnsiToPngRenderer.renderToPng(dimCross.snapshot(), TerminalTheme.DARK, 20, 20)
    decodeBitmap(dimCrossPng) { bmp ->
      val centerRed = red(bmp.getColor(10, 10))
      val leftArmRed = red(bmp.getColor(3, 10))
      val topArmRed = red(bmp.getColor(10, 3))
      assertThat(centerRed).isGreaterThan(80)
      assertThat(centerRed).isLessThan(160)
      assertThat(abs(centerRed - leftArmRed)).isAtMost(2)
      assertThat(abs(centerRed - topArmRed)).isAtMost(2)
    }
  }

  @Test
  fun renderToPng_reversedWideCharacter_paintsBackgroundAcrossBothColumns() {
    val grid = CellGrid(columns = 3, rows = 1)
    grid[0, 0] =
      Cell(
        grapheme = "漢",
        displayWidth = 2,
        fg = TerminalColor.Rgb.of(0, 210, 0),
        bg = TerminalColor.Rgb.of(0, 0, 200),
        attrs = CellAttrs(reverse = true),
      )
    grid[2, 0] = Cell(" ")

    val png = AnsiToPngRenderer.renderToPng(grid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(png) { bitmap ->
      assertThat(green(bitmap.getColor(1, 1))).isEqualTo(210)
      assertThat(green(bitmap.getColor(18, 1))).isEqualTo(210)
      assertThat(bitmap.getColor(25, 1)).isEqualTo(0xFF181A1F.toInt())
    }
  }

  @Test
  fun renderToPng_themesBoldDimItalicAndTextScale_appliesAttributesAndRestores() {
    val lightEmpty = CellGrid(columns = 1, rows = 1)
    val lightBgPng = AnsiToPngRenderer.renderToPng(lightEmpty.snapshot(), TerminalTheme.LIGHT)
    val darkBgPng = AnsiToPngRenderer.renderToPng(lightEmpty.snapshot(), TerminalTheme.DARK)
    decodeBitmap(lightBgPng) { b -> assertThat(b.getColor(2, 2)).isEqualTo(0xFFFAFAFA.toInt()) }
    decodeBitmap(darkBgPng) { b -> assertThat(b.getColor(2, 2)).isEqualTo(0xFF181A1F.toInt()) }

    // Bold font glyph must differ visually from regular font glyph.
    val regularText = CellGrid(columns = 1, rows = 1).apply { this[0, 0] = Cell("B") }
    val boldText =
      CellGrid(columns = 1, rows = 1).apply {
        this[0, 0] = Cell("B", attrs = CellAttrs(bold = true))
      }
    assertThat(AnsiToPngRenderer.renderToPng(boldText.snapshot(), TerminalTheme.DARK, 10, 20))
      .isNotEqualTo(
        AnsiToPngRenderer.renderToPng(regularText.snapshot(), TerminalTheme.DARK, 10, 20),
      )

    val dimGrid = CellGrid(columns = 2, rows = 1)
    dimGrid[0, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0))
    dimGrid[1, 0] = Cell("█", fg = TerminalColor.Rgb.of(240, 0, 0), attrs = CellAttrs(dim = true))
    val dimPng = AnsiToPngRenderer.renderToPng(dimGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(dimPng) { bitmap ->
      assertThat(red(bitmap.getColor(5, 10))).isEqualTo(240)
      assertThat(red(bitmap.getColor(15, 10))).isIn(80..160)
    }

    // Italic alters cell (0,0) and restores canvas state so cell (2,0) matches upright control.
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
        for (y in 0 until 20) {
          for (x in 20 until 30) {
            assertThat(italicBmp.getColor(x, y)).isEqualTo(uprightBmp.getColor(x, y))
          }
        }
      }
    }

    // Scaled text (2f) spills into row 1; fractional (0.5f) and NORMAL stay inside row 0.
    val scaledGrid = CellGrid(columns = 2, rows = 2)
    scaledGrid[0, 0] = Cell("H", textScale = TextScale(2f))
    val halfGrid = CellGrid(columns = 2, rows = 2)
    halfGrid[0, 0] = Cell("H", textScale = TextScale(0.5f))
    val normalGrid = CellGrid(columns = 2, rows = 2)
    normalGrid[0, 0] = Cell("H", textScale = TextScale.NORMAL)
    val scaledPng = AnsiToPngRenderer.renderToPng(scaledGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    val halfPng = AnsiToPngRenderer.renderToPng(halfGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    val normalPng = AnsiToPngRenderer.renderToPng(normalGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    assertThat(halfPng).isNotEqualTo(normalPng)
    decodeBitmap(scaledPng) { scaledBmp ->
      assertThat(hasNonDefaultPixelInRegion(scaledBmp, 0, 20, 20, 40, 0xFF181A1F.toInt())).isTrue()
    }
    decodeBitmap(halfPng) { halfBmp ->
      assertThat(hasNonDefaultPixelInRegion(halfBmp, 0, 20, 20, 40, 0xFF181A1F.toInt())).isFalse()
    }
    decodeBitmap(normalPng) { normalBmp ->
      assertThat(hasNonDefaultPixelInRegion(normalBmp, 0, 20, 20, 40, 0xFF181A1F.toInt())).isFalse()
    }
  }

  @Test
  fun renderToPng_emptyGridOrInvalidDimensions_throwsIllegalArgument() {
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

  @Test
  fun renderToPng_extremeTextScaleWithDottedUnderline_completesAndClipsCleanly() {
    val grid = CellGrid(columns = 2, rows = 1)
    grid[0, 0] =
      Cell(
        grapheme = "漢",
        displayWidth = 2,
        textScale = TextScale(Float.MAX_VALUE),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.DOTTED),
      )
    // Large cell width + Float.MAX_VALUE scale must clamp in pixels and terminate cleanly.
    val png =
      AnsiToPngRenderer.renderToPng(
        grid.snapshot(),
        theme = TerminalTheme.DARK,
        cellWidthPx = 4097,
        cellHeightPx = 20,
      )
    decodeBitmap(png) { bitmap ->
      assertThat(bitmap.width).isEqualTo(8194)
      assertThat(bitmap.height).isEqualTo(20)
    }
  }

  @Test
  fun renderToPng_brailleDotPatterns_rendersExactSubCellPositionsAndBlankWithoutTofu() {
    // All 8 ISO/TR 11548-1 single-dot Braille chars plus blank U+2800 negative control.
    val singleDots =
      listOf(
        '\u2801' to (0 to 0),
        '\u2802' to (0 to 1),
        '\u2804' to (0 to 2),
        '\u2840' to (0 to 3),
        '\u2808' to (1 to 0),
        '\u2810' to (1 to 1),
        '\u2820' to (1 to 2),
        '\u2880' to (1 to 3),
      )
    val fg = TerminalColor.Rgb.of(240, 40, 20)
    val bg = TerminalColor.Rgb.of(12, 16, 20)
    val bgArgb = bg.argb
    val grid = CellGrid(columns = singleDots.size + 1, rows = 1)
    singleDots.forEachIndexed { col, (ch, _) ->
      grid[col, 0] = Cell(ch.toString(), fg = fg, bg = bg)
    }
    grid[singleDots.size, 0] = Cell("\u2800", fg = fg, bg = bg)

    val png = AnsiToPngRenderer.renderToPng(grid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(png) { bmp ->
      singleDots.forEachIndexed { col, (_, activePos) ->
        for (dotCol in 0..1) {
          for (dotRow in 0..3) {
            val px = col * 10 + dotCol * 5 + 2
            val py = dotRow * 5 + 2
            val color = bmp.getColor(px, py)
            if (dotCol == activePos.first && dotRow == activePos.second) {
              assertThat(red(color)).isGreaterThan(200)
            } else {
              assertThat(color).isEqualTo(bgArgb)
            }
          }
        }
      }
      // Blank Braille U+2800 must leave every pixel in its cell exact background (zero tofu).
      val blankLeft = singleDots.size * 10
      assertThat(hasNonDefaultPixelInRegion(bmp, blankLeft, 0, blankLeft + 10, 20, bgArgb))
        .isFalse()
    }

    // Dimmed full 8-dot U+28FF has uniform dimmed brightness across all 8 dot centers.
    val dimGrid = CellGrid(columns = 1, rows = 1)
    dimGrid[0, 0] = Cell("\u28FF", fg = fg, bg = bg, attrs = CellAttrs(dim = true))
    val dimPng = AnsiToPngRenderer.renderToPng(dimGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    decodeBitmap(dimPng) { bmp ->
      val dotReds = buildList {
        for (dotCol in 0..1) {
          for (dotRow in 0..3) {
            add(red(bmp.getColor(dotCol * 5 + 2, dotRow * 5 + 2)))
          }
        }
      }
      assertThat(dotReds.min()).isIn(80..160)
      assertThat(dotReds.max() - dotReds.min()).isAtMost(2)
    }
  }

  @Test
  fun tryDraw_brailleAndDegenerateBox_preservesPaintStateAndHandlesZeroSize() {
    Surface.makeRasterN32Premul(20, 20).use { surface ->
      Paint().use { paint ->
        val sentinelColor = 0xFF112233.toInt()
        val brailleFg = TerminalColor.Rgb.of(240, 40, 20).argb
        paint.color = sentinelColor
        paint.mode = PaintMode.STROKE
        paint.isAntiAlias = false
        assertThat(
            BoxAndBlockGlyphPainter.tryDraw(
              surface.canvas,
              "\u28FF",
              Rect.makeXYWH(0f, 0f, 10f, 20f),
              brailleFg,
              paint,
            ),
          )
          .isTrue()
        assertThat(paint.color).isEqualTo(sentinelColor)
        assertThat(paint.mode).isEqualTo(PaintMode.STROKE)
        assertThat(paint.isAntiAlias).isFalse()

        // Degenerate zero/negative box is handled cleanly without throwing or leaking Paint state.
        assertThat(
            BoxAndBlockGlyphPainter.tryDraw(
              surface.canvas,
              "\u28FF",
              Rect.makeXYWH(0f, 0f, 0f, 20f),
              brailleFg,
              paint,
            ),
          )
          .isTrue()
        assertThat(paint.color).isEqualTo(sentinelColor)
        assertThat(paint.mode).isEqualTo(PaintMode.STROKE)
        assertThat(paint.isAntiAlias).isFalse()
      }
    }
  }

  @Test
  fun sanitizeUtf16_unpairedSurrogatesAndValidPairs_replacesOnlyUnpairedOnSlowPath() {
    // Negative controls: well-formed inputs return the exact same String instance (zero alloc).
    val validCases =
      listOf("", "A", "e\u0301", "漢", "\uD83D\uDE00", "A\uD83D\uDE00B", "👨‍👩‍👧‍👦")
    for (valid in validCases) {
      assertThat(sanitizeUtf16(valid)).isSameInstanceAs(valid)
    }

    // Unpaired surrogates are replaced individually with U+FFFD while intact pairs survive.
    val invalidCases =
      listOf(
        "\uD800" to "\uFFFD",
        "\uDC00" to "\uFFFD",
        "\uDC00\uD800" to "\uFFFD\uFFFD",
        "A\uD800" to "A\uFFFD",
        "A\uD800B" to "A\uFFFDB",
        "A\uDC00B" to "A\uFFFDB",
        "\uD800\uD83D\uDE00" to "\uFFFD\uD83D\uDE00",
        "\uD83D\uDE00\uD800" to "\uD83D\uDE00\uFFFD",
        "\uD83D\uDE00\uDC00" to "\uD83D\uDE00\uFFFD",
      )
    for ((raw, expected) in invalidCases) {
      assertThat(sanitizeUtf16(raw)).isEqualTo(expected)
    }
  }

  @Test
  fun renderToPng_unpairedUtf16Surrogates_matchesReplacementGlyphWithoutCrash() {
    val cases =
      listOf(
        "\uD800" to "\uFFFD",
        "\uDC00" to "\uFFFD",
        "\uDC00\uD800" to "\uFFFD\uFFFD",
        "A\uD800" to "A\uFFFD",
      )
    val variants =
      listOf(
        CellAttrs.NONE to TextScale.NORMAL,
        CellAttrs(italic = true) to TextScale.NORMAL,
        CellAttrs(bold = true) to TextScale(2f),
      )

    for ((raw, sanitized) in cases) {
      for ((attrs, scale) in variants) {
        val rawGrid =
          CellGrid(columns = 2, rows = 2).apply {
            this[0, 0] = Cell(grapheme = raw, attrs = attrs, textScale = scale)
          }
        val expectedGrid =
          CellGrid(columns = 2, rows = 2).apply {
            this[0, 0] = Cell(grapheme = sanitized, attrs = attrs, textScale = scale)
          }
        val rawPng = AnsiToPngRenderer.renderToPng(rawGrid.snapshot(), TerminalTheme.DARK, 10, 20)
        val expectedPng =
          AnsiToPngRenderer.renderToPng(expectedGrid.snapshot(), TerminalTheme.DARK, 10, 20)

        assertThat(rawPng).isNotEmpty()
        assertThat(rawPng).isEqualTo(expectedPng)
        decodeBitmap(rawPng) { bitmap ->
          assertThat(bitmap.width).isEqualTo(20)
          assertThat(bitmap.height).isEqualTo(40)
        }
      }
    }

    // Negative control: well-formed supplementary code point renders without being replaced by
    // U+FFFD (visually distinct from both single and double U+FFFD).
    val emojiGrid =
      CellGrid(columns = 2, rows = 1).apply {
        this[0, 0] = Cell(grapheme = "\uD83D\uDE00", displayWidth = 2)
      }
    val singleReplacementGrid =
      CellGrid(columns = 2, rows = 1).apply {
        this[0, 0] = Cell(grapheme = "\uFFFD", displayWidth = 2)
      }
    val doubleReplacementGrid =
      CellGrid(columns = 2, rows = 1).apply {
        this[0, 0] = Cell(grapheme = "\uFFFD\uFFFD", displayWidth = 2)
      }
    val emojiPng = AnsiToPngRenderer.renderToPng(emojiGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    val singleReplacementPng =
      AnsiToPngRenderer.renderToPng(singleReplacementGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    val doubleReplacementPng =
      AnsiToPngRenderer.renderToPng(doubleReplacementGrid.snapshot(), TerminalTheme.DARK, 10, 20)
    assertThat(emojiPng).isNotEqualTo(singleReplacementPng)
    assertThat(emojiPng).isNotEqualTo(doubleReplacementPng)
    decodeBitmap(emojiPng) { bitmap ->
      assertThat(bitmap.width).isEqualTo(20)
      assertThat(bitmap.height).isEqualTo(20)
    }
  }

  @Test
  fun renderToPng_midSurrogateDrawTextRunDocument_rendersValidPngWithoutCrash() {
    val docBytes =
      SyntheticFixtureSupport.buildDocument(width = 80, height = 32, contentDescription = "slice") {
        val textId = textCreateId("A\uD83D\uDE00B")
        drawTextRun(textId, 0, 2, 0, 2, 0f, 16f, false)
      }

    val player =
      TerminalDocumentPlayer(profile = StandardTerminalProfile(), clock = FakeRemoteClock()).apply {
        setViewport(
          TerminalMetrics(columns = 10, rows = 2, cellPixelWidth = 8f, cellPixelHeight = 16f),
        )
        load(docBytes)
      }
    val frame = player.renderFrame().frame

    // Confirm the end-to-end .rc pipeline actually produced the unpaired high surrogate cell.
    assertThat(frame.grid[0, 0].grapheme).isEqualTo("A")
    assertThat(frame.grid[1, 0].grapheme).isEqualTo("\uD83D")

    val png = AnsiToPngRenderer.renderToPng(frame, TerminalTheme.DARK, 10, 20)
    assertThat(png).isNotEmpty()
    assertThat(png.take(8).map { it.toInt() and 0xFF })
      .containsExactly(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
      .inOrder()
    decodeBitmap(png) { bitmap ->
      assertThat(bitmap.width).isEqualTo(100)
      assertThat(bitmap.height).isEqualTo(40)
    }

    // Rendered PNG must match an identical frame whose lone surrogate cell is replaced by U+FFFD.
    val expectedGrid = CellGrid(columns = frame.grid.columns, rows = frame.grid.rows)
    for (row in 0 until frame.grid.rows) {
      for (col in 0 until frame.grid.columns) {
        val cell = frame.grid[col, row]
        if (cell.isContinuation) continue
        expectedGrid[col, row] = if (col == 1 && row == 0) cell.copy(grapheme = "\uFFFD") else cell
      }
    }
    val expectedPng =
      AnsiToPngRenderer.renderToPng(
        TerminalFrame(expectedGrid.snapshot(), frame.graphicsLayers, frame.cursor),
        TerminalTheme.DARK,
        10,
        20,
      )
    assertThat(png).isEqualTo(expectedPng)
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
    a: Int = 255,
  ): GraphicsLayer {
    val pixels = byteArrayOf(r.toByte(), g.toByte(), b.toByte(), a.toByte())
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
