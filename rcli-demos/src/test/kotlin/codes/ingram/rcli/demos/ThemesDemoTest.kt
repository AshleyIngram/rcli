package codes.ingram.rcli.demos

import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.ThemesDemos
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ThemesDemoTest {
  @Test
  fun adaptiveThemeDemo_hotSwapLightAndDark_updatesThemedPaletteBadgeAndPreservesStaticSwatch() {
    val bytes = DemoCatalog.default.findDemoById("themes-adaptive-light-dark")!!.buildDocument()
    val rendered = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24), TerminalTheme.DARK)
    val darkGrid = rendered.frame.grid
    val darkText = darkGrid.allText()

    assertThat(darkText).contains("Active Theme: DARK")
    assertThat(darkText).doesNotContain("Active Theme: LIGHT")
    assertThat(darkGrid[0, 0].bg).isEqualTo(TerminalColor.Rgb(ThemesDemos.DARK_CANVAS_BG))
    val darkTitlePos = darkGrid.findTextPosition("Adaptive Theme")!!
    assertThat(darkGrid[darkTitlePos.first, darkTitlePos.second].fg)
      .isEqualTo(TerminalColor.Rgb(ThemesDemos.DARK_PRIMARY_FG))
    val darkBrandPos = darkGrid.findTextPosition("BRAND")!!
    assertThat(darkGrid[darkBrandPos.first, darkBrandPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(ThemesDemos.STATIC_BRAND_BG))

    // Hot-swap to LIGHT without reloading
    rendered.player.setTheme(TerminalTheme.LIGHT)
    val lightGrid = rendered.player.renderFrame().frame.grid
    val lightText = lightGrid.allText()

    assertThat(lightGrid.diffFrom(darkGrid)).isNotEmpty()
    assertThat(lightText).contains("Active Theme: LIGHT")
    assertThat(lightText).doesNotContain("Active Theme: DARK")
    assertThat(lightGrid[0, 0].bg).isEqualTo(TerminalColor.Rgb(ThemesDemos.LIGHT_CANVAS_BG))
    val lightTitlePos = lightGrid.findTextPosition("Adaptive Theme")!!
    assertThat(lightGrid[lightTitlePos.first, lightTitlePos.second].fg)
      .isEqualTo(TerminalColor.Rgb(ThemesDemos.LIGHT_PRIMARY_FG))

    // Negative control: static brand swatch stays identical across DARK and LIGHT
    val lightBrandPos = lightGrid.findTextPosition("BRAND")!!
    assertThat(lightGrid[lightBrandPos.first, lightBrandPos.second].bg)
      .isEqualTo(TerminalColor.Rgb(ThemesDemos.STATIC_BRAND_BG))

    // Hot-swap back to DARK restores exact DARK frame
    rendered.player.setTheme(TerminalTheme.DARK)
    val restoredDark = rendered.player.renderFrame().frame.grid
    assertThat(restoredDark).isEqualTo(darkGrid)
  }

  @Test
  fun adaptiveThemeDemo_themeConfiguredBeforeVsAfterLoad_producesIdenticalFrames() {
    val bytes = DemoCatalog.default.findDemoById("themes-adaptive-light-dark")!!.buildDocument()
    val metrics = TerminalMetrics(columns = 80, rows = 24)

    val lightBeforeLoad = renderDemo(bytes, metrics, TerminalTheme.LIGHT).frame.grid
    val darkBeforeLoad = renderDemo(bytes, metrics, TerminalTheme.DARK)
    darkBeforeLoad.player.setTheme(TerminalTheme.LIGHT)
    val lightAfterSwap = darkBeforeLoad.player.renderFrame().frame.grid

    assertThat(lightBeforeLoad).isEqualTo(lightAfterSwap)
  }
}
