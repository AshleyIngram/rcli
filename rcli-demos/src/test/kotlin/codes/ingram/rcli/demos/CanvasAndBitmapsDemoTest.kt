package codes.ingram.rcli.demos

import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AMBER
import codes.ingram.rcli.demos.pack.BG_CANVAS
import codes.ingram.rcli.demos.pack.BG_CARD
import codes.ingram.rcli.demos.pack.BLEND_CLEAR_ID
import codes.ingram.rcli.demos.pack.BLEND_DST_OUT_ID
import codes.ingram.rcli.demos.pack.BLEND_PLUS_ID
import codes.ingram.rcli.demos.pack.BLEND_SRC_OVER_ID
import codes.ingram.rcli.demos.pack.BitmapsDemos
import codes.ingram.rcli.demos.pack.CLIP_PATH_CANVAS_ID
import codes.ingram.rcli.demos.pack.CYAN
import codes.ingram.rcli.demos.pack.CanvasDemos
import codes.ingram.rcli.demos.pack.EMERALD
import codes.ingram.rcli.demos.pack.LAYER_CARD_BG
import codes.ingram.rcli.demos.pack.ROSE
import codes.ingram.rcli.demos.pack.ROTATED_LAYER_BOX_ID
import codes.ingram.rcli.demos.pack.VIOLET
import codes.ingram.rcli.demos.pack.encodeArgbPng
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CanvasAndBitmapsDemoTest {
  @Test
  fun pieAndRingsDemo_standardAndNarrowViewports_rendersFourSliceColorsAndConcentricArcs() {
    val bytes = DemoCatalog.default.findDemoById("canvas-pie-and-rings")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val pieCells = cardCanvasCells(grid, "Resource Pie", nodes.getValue(CanvasDemos.PIE_CANVAS_ID))
    val ringCells =
      cardCanvasCells(grid, "Progress Rings", nodes.getValue(CanvasDemos.RINGS_CANVAS_ID))
    val pieBraille = pieCells.filter { (_, _, cell) -> isBraille(cell) }
    val ringBraille = ringCells.filter { (_, _, cell) -> isBraille(cell) }

    assertThat(pieBraille).isNotEmpty()
    assertThat(pieBraille.map { it.third.fg })
      .containsAtLeast(rgb(CYAN), rgb(EMERALD), rgb(AMBER), rgb(ROSE))
    assertThat(ringBraille).isNotEmpty()
    assertThat(ringBraille.map { it.third.fg }).containsAtLeast(rgb(CYAN), rgb(EMERALD), rgb(AMBER))

    val narrowMetrics = TerminalMetrics(columns = 40, rows = 14)
    val narrow = renderDemo(bytes, metrics = narrowMetrics)
    val narrowNodes = parseLayoutNodes(narrow.layoutTree).associateBy { it.id }
    val narrowPie =
      cardCanvasCells(
        narrow.frame.grid,
        "Resource Pie",
        narrowNodes.getValue(CanvasDemos.PIE_CANVAS_ID),
      )
    val narrowRing =
      cardCanvasCells(
        narrow.frame.grid,
        "Progress Rings",
        narrowNodes.getValue(CanvasDemos.RINGS_CANVAS_ID),
      )
    assertThat(narrowPie.any { (_, _, cell) -> isBraille(cell) }).isTrue()
    assertThat(narrowRing.any { (_, _, cell) -> isBraille(cell) }).isTrue()
    // Clipping negative control: outer margin cell stays canvas background with no Braille bleed
    val corner = narrow.frame.grid[0, 0]
    assertThat(corner.bg).isEqualTo(rgb(BG_CANVAS))
    assertThat(corner.grapheme.isBlank()).isTrue()
  }

  @Test
  fun sparklineAndBezierDemo_clockAdvance_updatesWaveAndRendersBezierPaths() {
    val bytes = DemoCatalog.default.findDemoById("canvas-sparkline-and-bezier")!!.buildDocument()
    val clock = DemoTestClock()
    val rendered = renderDemo(bytes, clock = clock)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isTrue()

    val grid0 = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val sparkNode = nodes.getValue(CanvasDemos.SPARK_CANVAS_ID)
    val bezierNode = nodes.getValue(CanvasDemos.BEZIER_CANVAS_ID)
    val spark0 = cardCanvasCells(grid0, "Live Sparkline", sparkNode)
    val bezier0 = cardCanvasCells(grid0, "Quad & Cubic Bezier", bezierNode)
    assertThat(spark0.filter { (_, _, cell) -> isBraille(cell) }.map { it.third.fg })
      .containsAtLeast(rgb(CYAN), rgb(AMBER))
    assertThat(bezier0.filter { (_, _, cell) -> isBraille(cell) }.map { it.third.fg })
      .containsAtLeast(rgb(EMERALD), rgb(VIOLET), rgb(ROSE))

    // Negative control: zero time delta produces identical frame
    val sameTime = rendered.player.renderFrame().frame.grid
    assertThat(sameTime.diffFrom(grid0)).isEmpty()

    // Positive time advance mutates live sparkline while static bezier canvas remains identical
    clock.advanceByMillis(750L)
    val advanced = rendered.player.renderFrame().frame.grid
    assertThat(cardCanvasCells(advanced, "Live Sparkline", sparkNode)).isNotEqualTo(spark0)
    assertThat(cardCanvasCells(advanced, "Quad & Cubic Bezier", bezierNode)).isEqualTo(bezier0)
  }

  @Test
  fun gradientsAndColorDemo_standardProfile_rendersMultiStopRampAndThreeShaderPanels() {
    val bytes = DemoCatalog.default.findDemoById("bitmaps-gradients-and-color")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val rampLabelPos = checkNotNull(grid.findTextPosition("Interpolated Color Ramp"))
    val rampColors =
      (1 until grid.columns - 1).map { col -> grid[col, rampLabelPos.second + 1].bg }.toSet()
    assertThat(rampColors.size).isAtLeast(6)
    assertThat(rampColors).containsAtLeast(rgb(CYAN), rgb(ROSE))

    val linearColors =
      shaderColors(cardCanvasCells(grid, "Linear", nodes.getValue(BitmapsDemos.LINEAR_GRAD_ID)))
    val radialColors =
      shaderColors(cardCanvasCells(grid, "Radial", nodes.getValue(BitmapsDemos.RADIAL_GRAD_ID)))
    val sweepColors =
      shaderColors(cardCanvasCells(grid, "Sweep", nodes.getValue(BitmapsDemos.SWEEP_GRAD_ID)))
    assertThat(linearColors.size).isAtLeast(3)
    assertThat(radialColors.size).isAtLeast(3)
    assertThat(sweepColors.size).isAtLeast(3)

    // Negative control: sticky canvas gradient does not corrupt CoreText card titles or outer
    // margin
    val linearTitle = checkNotNull(grid.findTextPosition("Linear"))
    val radialTitle = checkNotNull(grid.findTextPosition("Radial"))
    val sweepTitle = checkNotNull(grid.findTextPosition("Sweep"))
    assertThat(grid[linearTitle.first, linearTitle.second].fg).isEqualTo(rgb(CYAN))
    assertThat(grid[radialTitle.first, radialTitle.second].fg).isEqualTo(rgb(AMBER))
    assertThat(grid[sweepTitle.first, sweepTitle.second].fg).isEqualTo(rgb(EMERALD))
    assertThat(grid[0, 0].bg).isEqualTo(rgb(BG_CANVAS))
  }

  @Test
  fun halfBlockBitmapsDemo_embeddedPngs_rendersHalfBlockGlyphsWithDistinctFgBgAndAlpha() {
    val bytes = DemoCatalog.default.findDemoById("bitmaps-half-block-rgb")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val specCells =
      cardCanvasCells(grid, "RGB Spectrum", nodes.getValue(BitmapsDemos.SPECTRUM_BMP_ID))
    val specHalf = specCells.filter { (_, _, cell) -> cell.grapheme == "\u2580" }
    assertThat(specHalf).isNotEmpty()
    assertThat(specHalf.any { (_, _, cell) -> cell.fg != cell.bg }).isTrue()
    val distinctPalette = specHalf.flatMap { (_, _, cell) -> listOf(cell.fg, cell.bg) }.toSet()
    assertThat(distinctPalette.size).isAtLeast(8)

    val embCells = cardCanvasCells(grid, "ARGB Emblem", nodes.getValue(BitmapsDemos.EMBLEM_BMP_ID))
    val embHalf = embCells.filter { (_, _, cell) ->
      cell.grapheme == "\u2580" || cell.grapheme == "\u2584"
    }
    assertThat(embHalf).isNotEmpty()
    val embColors = embCells.flatMap { (_, _, cell) -> listOf(cell.fg, cell.bg) }.toSet()
    assertThat(embColors).containsAtLeast(rgb(AMBER), rgb(CYAN), rgb(EMERALD))
    // Alpha compositing negative control: transparent corners preserve BG_CARD
    assertThat(embCells.first().third.bg).isEqualTo(rgb(BG_CARD))

    // Truecolor SGR positive check
    val ansi = StandardFrameEmitter().emitFull(rendered.frame)
    assertThat(ansi).contains("\u001B[38;2;")
    assertThat(ansi).contains("\u001B[48;2;")

    // Narrow viewport still renders half-blocks with zero bleed into (0, 0)
    val narrowMetrics = TerminalMetrics(columns = 40, rows = 14)
    val narrow = renderDemo(bytes, metrics = narrowMetrics)
    assertThat(narrow.frame.grid.halfBlockCells()).isNotEmpty()
    assertThat(narrow.frame.grid[0, 0].bg).isEqualTo(rgb(BG_CANVAS))
    assertThat(narrow.frame.grid[0, 0].grapheme.isBlank()).isTrue()
  }

  @Test
  fun encodeArgbPng_diskCacheEnabled_writesValidPngWithoutTempFiles() {
    val previousUseCache = ImageIO.getUseCache()
    val previousCacheDir = ImageIO.getCacheDirectory()
    val cacheDir = Files.createTempDirectory("rcli-imageio-cache-")
    try {
      ImageIO.setUseCache(true)
      ImageIO.setCacheDirectory(cacheDir.toFile())
      // Delete the directory after registering it so any disk-backed ImageIO stream fails
      // portably (even when running as root where read-only permissions can be bypassed).
      Files.delete(cacheDir)

      // Negative control: default ImageIO disk cache fails when the cache directory is unusable
      assertThrows<IllegalArgumentException> {
        ImageIO.createImageOutputStream(ByteArrayOutputStream())
      }

      val png = encodeArgbPng(4, 4) { x, y -> if ((x + y) % 2 == 0) CYAN else ROSE }

      assertThat(png.take(8))
        .containsExactly(
          0x89.toByte(),
          0x50.toByte(),
          0x4E.toByte(),
          0x47.toByte(),
          0x0D.toByte(),
          0x0A.toByte(),
          0x1A.toByte(),
          0x0A.toByte(),
        )
        .inOrder()
      assertThat(Files.exists(cacheDir)).isFalse()

      val decoded =
        checkNotNull(ImageIO.read(MemoryCacheImageInputStream(ByteArrayInputStream(png))))
      assertThat(decoded.width).isEqualTo(4)
      assertThat(decoded.height).isEqualTo(4)
      assertThat(decoded.getRGB(0, 0)).isEqualTo(CYAN)
      assertThat(decoded.getRGB(1, 0)).isEqualTo(ROSE)
    } finally {
      ImageIO.setCacheDirectory(previousCacheDir)
      ImageIO.setUseCache(previousUseCache)
      Files.deleteIfExists(cacheDir)
    }
  }

  @Test
  fun transformsAndClipDemo_clockAdvance_rotatesRotorAndKeepsClippedLayersStatic() {
    val bytes = DemoCatalog.default.findDemoById("canvas-transforms-and-clip")!!.buildDocument()
    val clock = DemoTestClock()
    val rendered = renderDemo(bytes, clock = clock)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isTrue()

    val grid0 = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val rotorNode = nodes.getValue(CanvasDemos.ROTATED_CANVAS_ID)
    val clipNode = nodes.getValue(CanvasDemos.CLIPPED_CANVAS_ID)
    val rotor0 = cardCanvasCells(grid0, "Rotated Rotor", rotorNode)
    val clip0 = cardCanvasCells(grid0, "Clipped Layers", clipNode)
    val rotorBrailleColors = rotor0.filter { (_, _, cell) -> isBraille(cell) }.map { it.third.fg }
    assertThat(rotorBrailleColors).containsAtLeast(rgb(CYAN), rgb(EMERALD), rgb(AMBER), rgb(ROSE))
    assertThat(shaderColors(clip0).size).isAtLeast(3)

    // Clipping negative control: outer margin cell outside 14%..86% clipRect stays card background.
    val outerClipCell = clip0.first().third
    assertThat(outerClipCell.bg).isEqualTo(rgb(BG_CARD))
    assertThat(outerClipCell.grapheme.isBlank()).isTrue()

    // Negative control: zero time delta produces identical frame.
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(grid0)).isEmpty()

    // Positive time advance rotates rotor while static clipped layers remain unchanged.
    clock.advanceByMillis(600L)
    val advanced = rendered.player.renderFrame().frame.grid
    assertThat(cardCanvasCells(advanced, "Rotated Rotor", rotorNode)).isNotEqualTo(rotor0)
    assertThat(cardCanvasCells(advanced, "Clipped Layers", clipNode)).isEqualTo(clip0)
  }

  @Test
  fun tintAndOverlaysDemo_srcInColorFilters_rendersDistinctTintedBadgesAndBlendedOverlays() {
    val bytes = DemoCatalog.default.findDemoById("bitmaps-tint-and-overlays")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val cyanCells = cardCanvasCells(grid, "Cyan Tint", nodes.getValue(BitmapsDemos.TINT_CYAN_ID))
    val amberCells = cardCanvasCells(grid, "Amber Tint", nodes.getValue(BitmapsDemos.TINT_AMBER_ID))
    val roseCells = cardCanvasCells(grid, "Rose Tint", nodes.getValue(BitmapsDemos.TINT_ROSE_ID))
    val overlayCells =
      cardCanvasCells(grid, "Translucent Overlays", nodes.getValue(BitmapsDemos.OVERLAY_CANVAS_ID))

    assertThat(shaderColors(cyanCells)).contains(rgb(CYAN))
    assertThat(shaderColors(amberCells)).contains(rgb(AMBER))
    assertThat(shaderColors(roseCells)).contains(rgb(ROSE))
    // SRC_IN alpha-preservation negative control: transparent corner preserves card background.
    assertThat(cyanCells.first().third.bg).isEqualTo(rgb(BG_CARD))
    // clearColorFilter() negative control: downstream title after Rose Tint keeps its Emerald fg.
    val (overlayTitleCol, overlayTitleRow) =
      checkNotNull(grid.findTextPosition("Translucent Overlays"))
    assertThat(grid[overlayTitleCol, overlayTitleRow].fg).isEqualTo(rgb(EMERALD))
    assertThat(shaderColors(overlayCells).size).isAtLeast(4)
  }

  @Test
  fun blendModesDemo_standardProfile_rendersDistinctCompositedOutputs() {
    val bytes = DemoCatalog.default.findDemoById("canvas-blend-modes")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val srcOver =
      cardCanvasCells(grid, "SRC_OVER", nodes.getValue(BLEND_SRC_OVER_ID)).map { it.third }
    val plus = cardCanvasCells(grid, "PLUS", nodes.getValue(BLEND_PLUS_ID)).map { it.third }
    val dstOut = cardCanvasCells(grid, "DST_OUT", nodes.getValue(BLEND_DST_OUT_ID)).map { it.third }
    val clear = cardCanvasCells(grid, "CLEAR", nodes.getValue(BLEND_CLEAR_ID)).map { it.third }

    // All 4 Porter-Duff modes produce pairwise-distinct cell grids over the same geometry.
    assertThat(setOf(srcOver, plus, dstOut, clear)).hasSize(4)
    // Negative control: blend mode resets cleanly so downstream card titles keep their exact fg.
    val (dstOutCol, dstOutRow) = checkNotNull(grid.findTextPosition("DST_OUT"))
    val (clearCol, clearRow) = checkNotNull(grid.findTextPosition("CLEAR"))
    assertThat(grid[dstOutCol, dstOutRow].fg).isEqualTo(rgb(VIOLET))
    assertThat(grid[clearCol, clearRow].fg).isEqualTo(rgb(ROSE))
  }

  @Test
  fun clipPathAndLayersDemo_narrowTerminal_keepsWrappedTextOffCardBorders() {
    val bytes = DemoCatalog.default.findDemoById("canvas-clip-path-and-layers")!!.buildDocument()
    val grid = renderDemo(bytes, TerminalMetrics(columns = 40, rows = 24)).frame.grid
    val bottomBorders = (0 until 24).map { grid.rowText(it) }.filter { '╰' in it }
    assertThat(bottomBorders).isNotEmpty()
    for (border in bottomBorders) assertThat(border.any { it.isLetter() }).isFalse()
  }

  @Test
  fun clipPathAndLayersDemo_standardProfile_clipsDiamondAndRendersGraphicsLayers() {
    val bytes = DemoCatalog.default.findDemoById("canvas-clip-path-and-layers")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val diamondCells =
      cardCanvasCells(grid, "Diamond ClipPath", nodes.getValue(CLIP_PATH_CANVAS_ID))
    assertThat(shaderColors(diamondCells).size).isAtLeast(3)
    // ClipPath negative control: opposite outer corners stay card background with blank graphemes.
    assertThat(diamondCells.first().third.bg).isEqualTo(rgb(BG_CARD))
    assertThat(diamondCells.first().third.grapheme.isBlank()).isTrue()
    assertThat(diamondCells.last().third.bg).isEqualTo(rgb(BG_CARD))
    assertThat(diamondCells.last().third.grapheme.isBlank()).isTrue()

    // Unscaled alpha GraphicsLayer blends LAYER_CARD_BG over BG_CARD (distinct from both).
    val alphaLabelPos = checkNotNull(grid.findTextPosition("Alpha 0.72 Layer"))
    val blendedBg = grid[alphaLabelPos.first, alphaLabelPos.second].bg
    assertThat(blendedBg).isNotEqualTo(rgb(BG_CARD))
    assertThat(blendedBg).isNotEqualTo(rgb(LAYER_CARD_BG))

    // Transformed (rotate + scale) GraphicsLayer renders non-background content inside its bounds.
    val rotatedNode = nodes.getValue(ROTATED_LAYER_BOX_ID)
    val rotatedCells =
      grid.cellsInRect(
        (rotatedNode.x / 8f).toInt(),
        (rotatedNode.y / 16f).toInt(),
        ((rotatedNode.x + rotatedNode.w) / 8f).toInt(),
        ((rotatedNode.y + rotatedNode.h) / 16f).toInt(),
      )
    assertThat(shaderColors(rotatedCells).any { it != rgb(BG_CARD) && it != rgb(BG_CANVAS) })
      .isTrue()
  }

  private fun cardCanvasCells(
    grid: CellGridSnapshot,
    title: String,
    canvasNode: ParsedLayoutNode,
  ): List<Triple<Int, Int, Cell>> {
    val (titleCol, titleRow) =
      checkNotNull(grid.findTextPosition(title)) { "Title missing: $title" }
    val widthCols = (canvasNode.w / 8f).toInt().coerceAtLeast(1)
    val heightRows = (canvasNode.h / 16f).toInt().coerceAtLeast(1)
    return grid.cellsInRect(titleCol, titleRow + 1, titleCol + widthCols, titleRow + 1 + heightRows)
  }

  private fun isBraille(cell: Cell): Boolean =
    cell.grapheme.length == 1 && cell.grapheme[0] in '\u2801'..'\u28FF'

  private fun shaderColors(cells: List<Triple<Int, Int, Cell>>): Set<TerminalColor> =
    cells.flatMap { (_, _, cell) -> listOf(cell.fg, cell.bg) }.toSet()

  private fun rgb(argb: Int): TerminalColor.Rgb = TerminalColor.Rgb(argb)
}
