package codes.ingram.rcli.demos

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.context.SystemColorPalette
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AMBER
import codes.ingram.rcli.demos.pack.CYAN
import codes.ingram.rcli.demos.pack.MATERIAL_FALLBACK_DARK
import codes.ingram.rcli.demos.pack.MATERIAL_FALLBACK_LIGHT
import codes.ingram.rcli.demos.pack.TEXT_PATH_CANVAS_ID
import codes.ingram.rcli.kitty.KittyTerminalProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TypographyAndPaletteDemoTest {
  @Test
  fun sizedAndPathTextDemo_standardAndKittyProfiles_scalesHeadlineAndDrawsPathText() {
    val bytes = DemoCatalog.default.findDemoById("text-sizing-and-path")!!.buildDocument()
    val standard = renderDemo(bytes)
    assertThat(standard.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(standard.result.needsRepaint).isFalse()

    val grid = standard.frame.grid
    assertThat(grid.findTextPosition("Display 32px Headline")).isNotNull()
    assertThat(grid.findTextPosition("Title 24px Subheading")).isNotNull()
    assertThat(grid.findTextPosition("Body 16px")).isNotNull()
    assertThat(grid.findTextPosition("Caption 12px")).isNotNull()
    // Negative control: Standard ANSI profile keeps all cells at TextScale.NORMAL.
    assertThat(grid.allCells().all { (_, _, cell) -> cell.textScale == TextScale.NORMAL }).isTrue()

    // Verify drawTextOnPath actually renders AMBER & CYAN non-Braille text (not just Braille
    // paths).
    val nodes = parseLayoutNodes(standard.layoutTree).associateBy { it.id }
    val pathNode = nodes.getValue(TEXT_PATH_CANVAS_ID)
    val (titleCol, titleRow) = checkNotNull(grid.findTextPosition("Text on Path"))
    val widthCols = (pathNode.w / 8f).toInt().coerceAtLeast(1)
    val heightRows = (pathNode.h / 16f).toInt().coerceAtLeast(1)
    val pathCells =
      grid.cellsInRect(titleCol, titleRow + 1, titleCol + widthCols, titleRow + 1 + heightRows)
    val nonBrailleText = pathCells.filter { (_, _, cell) ->
      cell.grapheme.isNotBlank() &&
        !(cell.grapheme.length == 1 && cell.grapheme[0] in '\u2801'..'\u28FF')
    }
    assertThat(nonBrailleText.map { it.third.fg })
      .containsAtLeast(TerminalColor.Rgb(AMBER), TerminalColor.Rgb(CYAN))

    // Narrow viewport still renders cleanly with zero unsupported opcodes.
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(columns = 40, rows = 24))
    assertThat(narrow.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(narrow.frame.grid.findTextPosition("Display 32px")).isNotNull()

    // Kitty scales the 32px headline (2x OSC 66), keeps 16px body at 1x, and rasterizes path text.
    val kitty = TerminalDocumentPlayer(profile = KittyTerminalProfile(), clock = DemoTestClock())
    kitty.setViewport(TerminalMetrics(columns = 80, rows = 24))
    kitty.setTheme(TerminalTheme.DARK)
    assertThat(kitty.load(bytes).unsupportedOpcodeCount).isEqualTo(0)
    val kittyFrame = kitty.renderFrame().frame
    assertThat(kittyFrame.graphicsLayers).isNotEmpty()
    val scaledCells =
      kittyFrame.grid
        .allCells()
        .filter { (_, _, cell) -> cell.textScale != TextScale.NORMAL }
        .toList()
    assertThat(scaledCells).isNotEmpty()
    assertThat(scaledCells.map { it.third.grapheme }.joinToString("")).contains("Display 32px")
    assertThat(scaledCells.any { (_, _, cell) -> cell.textScale == TextScale(2f) }).isTrue()
    val bodyPos = checkNotNull(kittyFrame.grid.findTextPosition("Body 16px"))
    assertThat(kittyFrame.grid[bodyPos.first, bodyPos.second].textScale).isEqualTo(TextScale.NORMAL)
  }

  @Test
  fun materialPaletteDemo_liveThemeSwapAndNonePaletteFallback_resolvesMaterialTokens() {
    val bytes = DemoCatalog.default.findDemoById("themes-material-palette")!!.buildDocument()
    val player =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        clock = DemoTestClock(),
      )
    player.setViewport(TerminalMetrics(columns = 80, rows = 24))
    player.setTheme(TerminalTheme.DARK)
    assertThat(player.load(bytes).unsupportedOpcodeCount).isEqualTo(0)

    val darkGrid = player.renderFrame().frame.grid
    val darkPrimaryPos = checkNotNull(darkGrid.findTextPosition("Primary"))
    val darkErrorPos = checkNotNull(darkGrid.findTextPosition("Error"))
    assertThat(darkGrid[darkPrimaryPos.first, darkPrimaryPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(0xFFD0BCFF.toInt()))
    assertThat(darkGrid[darkPrimaryPos.first, darkPrimaryPos.second].fg)
      .isEqualTo(TerminalColor.Rgb(0xFF381E72.toInt()))
    assertThat(darkGrid[darkErrorPos.first, darkErrorPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(0xFFF2B8B5.toInt()))
    assertThat(darkGrid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFF141218.toInt()))

    // Live theme hot-swap on the same player switches to Light Material 3 tokens.
    player.setTheme(TerminalTheme.LIGHT)
    val lightGrid = player.renderFrame().frame.grid
    val lightPrimaryPos = checkNotNull(lightGrid.findTextPosition("Primary"))
    val lightErrorPos = checkNotNull(lightGrid.findTextPosition("Error"))
    assertThat(lightGrid[lightPrimaryPos.first, lightPrimaryPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(0xFF6750A4.toInt()))
    assertThat(lightGrid[lightPrimaryPos.first, lightPrimaryPos.second].fg)
      .isEqualTo(TerminalColor.Rgb(0xFFFFFFFF.toInt()))
    assertThat(lightGrid[lightErrorPos.first, lightErrorPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(0xFFB3261E.toInt()))
    assertThat(lightGrid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFEF7FF.toInt()))

    // Negative control: SystemColorPalette.NONE falls back to document fallback colors.
    val noPalettePlayer =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        clock = DemoTestClock(),
        systemColorPalette = SystemColorPalette.NONE,
      )
    noPalettePlayer.setViewport(TerminalMetrics(columns = 40, rows = 24))
    noPalettePlayer.setTheme(TerminalTheme.DARK)
    assertThat(noPalettePlayer.load(bytes).unsupportedOpcodeCount).isEqualTo(0)
    val fallbackDarkGrid = noPalettePlayer.renderFrame().frame.grid
    val fallbackDarkPos = checkNotNull(fallbackDarkGrid.findTextPosition("Primary"))
    assertThat(fallbackDarkGrid[fallbackDarkPos.first, fallbackDarkPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(MATERIAL_FALLBACK_DARK))

    noPalettePlayer.setTheme(TerminalTheme.LIGHT)
    val fallbackLightGrid = noPalettePlayer.renderFrame().frame.grid
    val fallbackLightPos = checkNotNull(fallbackLightGrid.findTextPosition("Primary"))
    assertThat(fallbackLightGrid[fallbackLightPos.first, fallbackLightPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(MATERIAL_FALLBACK_LIGHT))
  }
}
