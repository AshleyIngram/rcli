package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.BG_CARD
import codes.ingram.rcli.demos.pack.InteractivityDemos
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class InteractivityAndFormsDemoTest {
  @Test
  fun counterButtonsDemo_clicksKeyboardNegativeControlsAndNarrow_updatesOnFrameOne() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-counter-buttons")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = { actions += it })
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    var grid = rendered.frame.grid
    assertThat(grid.allText()).contains("Count: 0")

    // 0 -> -1 must render unclipped on Frame 1
    assertThat(rendered.player.clickText(grid, "[ - ]")).isTrue()
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: -1")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_decrement", -1))

    // -1 -> -10: verify -9 -> -10 renders unclipped on Frame 1
    repeat(9) {
      assertThat(rendered.player.clickText(grid, "[ - ]")).isTrue()
      grid = rendered.player.renderFrame().frame.grid
    }
    assertThat(grid.allText()).contains("Count: -10")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_decrement", -10))

    // Reset back to 0
    assertThat(rendered.player.clickText(grid, "[ Reset ]")).isTrue()
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: 0")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_reset", null))

    // 0 -> 10: verify 9 -> 10 renders unclipped on Frame 1
    repeat(10) {
      assertThat(rendered.player.clickText(grid, "[ + ]")).isTrue()
      grid = rendered.player.renderFrame().frame.grid
    }
    assertThat(grid.allText()).contains("Count: 10")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_increment", 10))

    // Keyboard activation (Tab focuses [ - ], Enter activates)
    assertThat(rendered.player.pressKey(KeyCode.Tab)).isTrue()
    assertThat(rendered.player.pressKey(KeyCode.Enter)).isTrue()
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: 9")

    // Negative control: clicking outer margin returns false and emits zero actions
    val actionCountBefore = actions.size
    assertThat(rendered.player.clickCell(0, 0)).isFalse()
    assertThat(actions).hasSize(actionCountBefore)
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Count: 9")

    // Narrow 36x12 viewport keeps all 3 buttons visible and clickable
    val narrowActions = mutableListOf<HostActionEvent>()
    val narrow =
      renderDemo(bytes, metrics = TerminalMetrics(36, 12), onHostAction = { narrowActions += it })
    val narrowText = narrow.frame.grid.allText()
    assertThat(narrowText).contains("[ - ]")
    assertThat(narrowText).contains("[ + ]")
    assertThat(narrowText).contains("[ Reset ]")
    assertThat(narrow.player.clickText(narrow.frame.grid, "[ + ]")).isTrue()
    assertThat(narrow.player.renderFrame().frame.grid.allText()).contains("Count: 1")
    assertThat(narrowActions.last()).isEqualTo(HostActionEvent.NamedAction("counter_increment", 1))
  }

  @Test
  fun focusGridDemo_tabArrowsEnterEscapeAndNegativeControls_movesHighlightAndActivates() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-focus-grid")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = { actions += it })
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    val initialGrid = rendered.frame.grid
    assertThat(initialGrid.allText()).doesNotContain("▶ ")
    assertThat(tileBg(initialGrid, "Alpha")).isEqualTo(argbToRgb(BG_CARD))

    // Negative controls before focus: unfocused Enter and KeyEventType.RELEASE are no-ops
    assertThat(rendered.player.pressKey(KeyCode.Enter)).isFalse()
    assertThat(actions).isEmpty()
    assertThat(rendered.player.pressKey(KeyCode.Tab, type = KeyEventType.RELEASE)).isFalse()
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(initialGrid)).isEmpty()

    // Tab -> Alpha focused, Beta remains BG_CARD (negative control)
    assertThat(rendered.player.pressKey(KeyCode.Tab)).isTrue()
    val afterTab = rendered.player.renderFrame().frame.grid
    assertThat(afterTab.allText()).contains("▶ Alpha")
    assertThat(tileBg(afterTab, "Alpha")).isEqualTo(argbToRgb(InteractivityDemos.FOCUS_ACTIVE_BG))
    assertThat(tileBg(afterTab, "Beta")).isEqualTo(argbToRgb(BG_CARD))

    // Right -> Beta focused, Alpha reverts
    assertThat(rendered.player.pressKey(KeyCode.Right)).isTrue()
    val afterRight = rendered.player.renderFrame().frame.grid
    assertThat(afterRight.allText()).contains("▶ Beta")
    assertThat(tileBg(afterRight, "Beta")).isEqualTo(argbToRgb(InteractivityDemos.FOCUS_ACTIVE_BG))
    assertThat(tileBg(afterRight, "Alpha")).isEqualTo(argbToRgb(BG_CARD))

    // Down -> Delta focused
    assertThat(rendered.player.pressKey(KeyCode.Down)).isTrue()
    val afterDown = rendered.player.renderFrame().frame.grid
    assertThat(afterDown.allText()).contains("▶ Delta")
    assertThat(tileBg(afterDown, "Delta")).isEqualTo(argbToRgb(InteractivityDemos.FOCUS_ACTIVE_BG))

    // Shift+Tab -> Gamma focused
    assertThat(rendered.player.pressKey(KeyCode.Tab, KeyModifiers(shift = true))).isTrue()
    val afterShiftTab = rendered.player.renderFrame().frame.grid
    assertThat(afterShiftTab.allText()).contains("▶ Gamma")

    // Right -> Delta, Enter -> emits focus_tile_4
    assertThat(rendered.player.pressKey(KeyCode.Right)).isTrue()
    assertThat(rendered.player.pressKey(KeyCode.Enter)).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.NamedAction("focus_tile_4", null))

    // Escape clears focus back to exact initial grid; subsequent Enter is ignored
    assertThat(rendered.player.pressKey(KeyCode.Escape)).isTrue()
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(initialGrid)).isEmpty()
    assertThat(rendered.player.pressKey(KeyCode.Enter)).isFalse()
    assertThat(actions).hasSize(1)
  }

  @Test
  fun textInputFormDemo_typingMaxLengthCommitAndNegativeControls_editsEchoAndSubmits() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-text-input")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = { actions += it })
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    val initialGrid = rendered.frame.grid
    assertThat(initialGrid.allText()).contains("Type text...")
    assertThat(initialGrid.allText()).contains("Live value:")

    // Negative control: unfocused typing returns false and does not mutate grid
    assertThat(rendered.player.pressKey(KeyCode.Char('Z'.code))).isFalse()
    assertThat(rendered.player.renderFrame().frame.grid.allText()).doesNotContain("Z")

    // Focus input, type "rcli!", verify live echo while editing, then Backspace
    assertThat(rendered.player.clickText(initialGrid, "Type text...")).isTrue()
    for (ch in "rcli!") {
      assertThat(rendered.player.pressKey(KeyCode.Char(ch.code))).isTrue()
    }
    val editingGrid = rendered.player.renderFrame().frame.grid
    assertThat(editingGrid.allText()).contains("Live value: rcli!")

    assertThat(rendered.player.pressKey(KeyCode.Backspace)).isTrue()
    val afterBackspace = rendered.player.renderFrame().frame.grid
    assertThat(afterBackspace.allText()).contains("Live value: rcli")
    assertThat(afterBackspace.allText()).doesNotContain("rcli!")

    // Clear remaining 4 chars and type 26 chars (clamped to maxLength = 24)
    repeat(4) { rendered.player.pressKey(KeyCode.Backspace) }
    for (ch in "abcdefghijklmnopqrstuvwx99") {
      rendered.player.pressKey(KeyCode.Char(ch.code))
    }
    val maxLenGrid = rendered.player.renderFrame().frame.grid
    val expected24 = "abcdefghijklmnopqrstuvwx"
    assertThat(maxLenGrid.allText()).contains("Live value: $expected24")
    assertThat(maxLenGrid.allText()).doesNotContain("99")

    // Enter commits editing session; text renders in box too; post-commit typing is ignored
    assertThat(rendered.player.pressKey(KeyCode.Enter)).isTrue()
    val committed = rendered.player.renderFrame().frame.grid
    assertThat(committed.allText()).contains("Live value: $expected24")
    assertThat(rendered.player.pressKey(KeyCode.Char('Z'.code))).isFalse()
    assertThat(rendered.player.renderFrame().frame.grid.allText()).doesNotContain("Z")

    // Submit emits exact 24-char payload
    assertThat(rendered.player.clickText(committed, "[ Submit ]")).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.NamedAction("submit_form", expected24))

    // Narrow 36x12 viewport keeps input, Live value, and [ Submit ] visible and clickable
    val narrowActions = mutableListOf<HostActionEvent>()
    val narrow =
      renderDemo(bytes, metrics = TerminalMetrics(36, 12), onHostAction = { narrowActions += it })
    val narrowText = narrow.frame.grid.allText()
    assertThat(narrowText).contains("Type text...")
    assertThat(narrowText).contains("Live value:")
    assertThat(narrowText).contains("[ Submit ]")
    assertThat(narrow.player.clickText(narrow.frame.grid, "[ Submit ]")).isTrue()
    assertThat(narrowActions).containsExactly(HostActionEvent.NamedAction("submit_form", ""))
  }

  private fun tileBg(grid: CellGridSnapshot, label: String) =
    checkNotNull(grid.findTextPosition(label)).let { (col, row) -> grid[col, row].bg }
}
