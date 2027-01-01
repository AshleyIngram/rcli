package codes.ingram.rcli.demos

import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AGSL_SHADER_CANVAS_ID
import codes.ingram.rcli.demos.pack.AMBER
import codes.ingram.rcli.demos.pack.BG_CANVAS
import codes.ingram.rcli.demos.pack.CYAN
import codes.ingram.rcli.demos.pack.EMERALD
import codes.ingram.rcli.demos.pack.FG_MUTED
import codes.ingram.rcli.demos.pack.OFFSCREEN_STAMP_ID
import codes.ingram.rcli.demos.pack.ROSE
import codes.ingram.rcli.demos.pack.TEXTURE_TILED_ID
import codes.ingram.rcli.demos.pack.VIOLET
import codes.ingram.rcli.kitty.KittyTerminalProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ShadersAndOffscreenDemoTest {
  @Test
  fun offscreenAndTextureDemo_standardProfile_rendersStampedAndTiledProceduralTile() {
    val bytes = DemoCatalog.default.findDemoById("bitmaps-offscreen-texture")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isFalse()

    val grid = rendered.frame.grid
    val nodes = parseLayoutNodes(rendered.layoutTree).associateBy { it.id }
    val stampCells = cardCanvasCells(grid, "Offscreen Stamp", nodes.getValue(OFFSCREEN_STAMP_ID))
    val tiledCells = cardCanvasCells(grid, "Tiled TextureShader", nodes.getValue(TEXTURE_TILED_ID))

    assertThat(cellColors(stampCells)).containsAtLeast(rgb(CYAN), rgb(ROSE), rgb(AMBER))
    assertThat(cellColors(tiledCells)).containsAtLeast(rgb(CYAN), rgb(ROSE), rgb(AMBER))
    // REPEAT tiling repeats the top-left CYAN quadrant into the right half (unlike single stamp).
    val tiledMidCol = (tiledCells.minOf { it.first } + tiledCells.maxOf { it.first }) / 2
    val tiledRightHalf = tiledCells.filter { it.first > tiledMidCol }
    val stampMidCol = (stampCells.minOf { it.first } + stampCells.maxOf { it.first }) / 2
    val stampRightHalf = stampCells.filter { it.first > stampMidCol }
    assertThat(cellColors(tiledRightHalf)).contains(rgb(CYAN))
    assertThat(cellColors(stampRightHalf)).doesNotContain(rgb(CYAN))

    // Negative control: setShader(0) resets TextureShader so downstream footer stays FG_MUTED.
    val (footerCol, footerRow) = checkNotNull(grid.findTextPosition("REPEAT sampler"))
    assertThat(grid[footerCol, footerRow].fg).isEqualTo(rgb(FG_MUTED))
    assertThat(grid[0, 0].bg).isEqualTo(rgb(BG_CANVAS))
  }

  @Test
  fun agslShaderDemo_kittyAndStandardProfiles_animatesOnKittyAndDegradesCleanlyOnStandard() {
    val bytes = DemoCatalog.default.findDemoById("bitmaps-agsl-shader")!!.buildDocument()

    // Standard ANSI reports ShaderData unsupported, falls back to VIOLET, and preserves reset fg.
    val standard = renderDemo(bytes)
    assertThat(standard.report.unsupportedOpcodeCount).isGreaterThan(0)
    val stdNodes = parseLayoutNodes(standard.layoutTree).associateBy { it.id }
    val stdCanvasCells =
      cardCanvasCells(
        standard.frame.grid,
        "Live AGSL Plasma (uTime)",
        stdNodes.getValue(AGSL_SHADER_CANVAS_ID),
      )
    assertThat(cellColors(stdCanvasCells)).contains(rgb(VIOLET))
    val (stdResetCol, stdResetRow) =
      checkNotNull(standard.frame.grid.findTextPosition("Shader reset check"))
    assertThat(standard.frame.grid[stdResetCol, stdResetRow].fg).isEqualTo(rgb(EMERALD))

    // Kitty/Skiko profile executes AGSL ShaderData with zero unsupported opcodes and animates.
    val clock = DemoTestClock()
    val kittyPlayer = TerminalDocumentPlayer(profile = KittyTerminalProfile(), clock = clock)
    kittyPlayer.setViewport(TerminalMetrics(columns = 80, rows = 24))
    kittyPlayer.setTheme(TerminalTheme.DARK)
    val loadReport = kittyPlayer.load(bytes)
    assertThat(loadReport.unsupportedOpcodeCount).isEqualTo(0)

    val frame0 = kittyPlayer.renderFrame()
    assertThat(frame0.needsRepaint).isTrue()
    assertThat(frame0.frame.graphicsLayers).isNotEmpty()
    // Negative control: setShader(0) restores normal EMERALD text after active Skia RuntimeEffect.
    val (kittyResetCol, kittyResetRow) =
      checkNotNull(frame0.frame.grid.findTextPosition("Shader reset check"))
    assertThat(frame0.frame.grid[kittyResetCol, kittyResetRow].fg).isEqualTo(rgb(EMERALD))

    val rgba0 = frame0.frame.graphicsLayers.first().copyRgbaPixels()
    val distinctColors0 =
      (0 until rgba0.size step 4)
        .map { i ->
          ((rgba0[i].toInt() and 0xFF) shl 16) or
            ((rgba0[i + 1].toInt() and 0xFF) shl 8) or
            (rgba0[i + 2].toInt() and 0xFF)
        }
        .toSet()
    assertThat(distinctColors0.size).isGreaterThan(8)
    val hash0 = frame0.frame.graphicsLayers.map { it.contentHash }

    // Negative control: zero time delta produces identical shader pixels.
    assertThat(kittyPlayer.renderFrame().frame.graphicsLayers.map { it.contentHash })
      .isEqualTo(hash0)

    // Positive time advance mutates the live AGSL plasma output.
    clock.advanceByMillis(750L)
    val hash1 = kittyPlayer.renderFrame().frame.graphicsLayers.map { it.contentHash }
    assertThat(hash1).isNotEqualTo(hash0)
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

  private fun cellColors(cells: List<Triple<Int, Int, Cell>>): Set<TerminalColor> =
    cells.flatMap { (_, _, cell) -> listOf(cell.fg, cell.bg) }.toSet()

  private fun rgb(argb: Int): TerminalColor.Rgb = TerminalColor.Rgb(argb)
}
