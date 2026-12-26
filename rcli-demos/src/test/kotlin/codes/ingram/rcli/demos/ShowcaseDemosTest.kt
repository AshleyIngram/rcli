package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.ShowcaseDemos
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ShowcaseDemosTest {
  @Test
  fun telemetryShowcaseDemo_themeSwapClockTickAndModeToggle_updatesLiveWidgetsCoherently() {
    val bytes = DemoCatalog.default.findDemoById("showcase-telemetry-card")!!.buildDocument()
    val clock = DemoTestClock()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, clock = clock, onHostAction = actions::add)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isTrue()
    assertThat(rendered.frame.grid.brailleCells()).isNotEmpty()
    assertThat(rendered.frame.grid.allText()).contains("Mode: LIVE")
    assertThat(rendered.frame.grid[0, 0].bg).isEqualTo(rgb(ShowcaseDemos.TELEMETRY_DARK_BG))

    // Negative control: clicking outer margin (0, 0) does not toggle mode or emit actions
    assertThat(
        rendered.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, 0, 0, MouseButton.LEFT),
        ),
      )
      .isFalse()
    assertThat(actions).isEmpty()

    // Click mode toggle -> Mode: PEAK + telemetry_mode action
    assertThat(rendered.player.clickText(rendered.frame.grid, "Mode: LIVE")).isTrue()
    val afterToggle = rendered.player.renderSettled()
    assertThat(afterToggle.allText()).contains("Mode: PEAK")
    assertThat(actions).containsExactly(HostActionEvent.NamedAction("telemetry_mode", 1))

    // Clock advance updates animated Braille widgets
    clock.advanceByMillis(1_000L)
    val afterTick = rendered.player.renderFrame().frame.grid
    assertThat(afterTick.diffFrom(afterToggle)).isNotEmpty()

    // Hot-swap theme DARK -> LIGHT updates canvas background
    rendered.player.setTheme(TerminalTheme.LIGHT)
    val lightGrid = rendered.player.renderFrame().frame.grid
    assertThat(lightGrid[0, 0].bg).isEqualTo(rgb(ShowcaseDemos.TELEMETRY_LIGHT_BG))
    assertThat(lightGrid.allText()).contains("Mode: PEAK")

    // Narrow 40x14 renders coherently with Braille ink and mode badge
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(columns = 40, rows = 14))
    assertThat(narrow.frame.grid.allText()).contains("Mode: LIVE")
    assertThat(narrow.frame.grid.brailleCells()).isNotEmpty()
  }

  @Test
  fun mediaPlayerShowcaseDemo_playPauseToggleAndTransportActions_switchesStateAndEmitsEvents() {
    val bytes = DemoCatalog.default.findDemoById("showcase-media-player")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = actions::add)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.frame.grid.allText()).contains("Synthwave #04")
    assertThat(rendered.frame.grid.allText()).contains("Paused")
    val halfBlocks = rendered.frame.grid.halfBlockCells()
    assertThat(halfBlocks).isNotEmpty()
    assertThat(halfBlocks.any { (_, _, c) -> c.fg != c.bg }).isTrue()

    // Click [ Play ] -> Playing + [ Pause ] + media_toggle(1)
    assertThat(rendered.player.clickText(rendered.frame.grid, "[ Play ]")).isTrue()
    val playingGrid = rendered.player.renderSettled()
    assertThat(playingGrid.allText()).contains("Playing")
    assertThat(playingGrid.allText()).contains("[ Pause ]")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("media_toggle", 1))

    // Click [ Next ] -> media_next
    assertThat(rendered.player.clickText(playingGrid, "[ Next ]")).isTrue()
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("media_next", null))

    // Negative control: clicking outer margin (0, 0) returns false and preserves Playing state
    val countBefore = actions.size
    assertThat(
        rendered.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, 0, 0, MouseButton.LEFT),
        ),
      )
      .isFalse()
    assertThat(actions).hasSize(countBefore)
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Playing")

    // Narrow 40x14 renders cover art and transport cleanly
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(columns = 40, rows = 14))
    assertThat(narrow.frame.grid.allText()).contains("Synthwave #04")
    assertThat(narrow.frame.grid.halfBlockCells()).isNotEmpty()
  }

  private fun rgb(argb: Int): TerminalColor.Rgb = TerminalColor.Rgb(argb)
}
