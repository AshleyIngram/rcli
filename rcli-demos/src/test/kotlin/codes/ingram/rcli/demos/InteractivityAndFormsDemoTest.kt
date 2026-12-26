package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.BG_CARD
import codes.ingram.rcli.demos.pack.InteractivityDemos
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class InteractivityAndFormsDemoTest {
  @Test
  fun counterButtonsDemo_pointerClicksKeyboardAndNegativeControls_updatesCountAndEmitsActions() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-counter-buttons")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = actions::add)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.frame.grid.allText()).contains("Count: 0")

    // Negative control: clicking outer margin (0, 0) leaves state unchanged and emits zero actions
    assertThat(
        rendered.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, 0, 0, MouseButton.LEFT),
        ),
      )
      .isFalse()
    assertThat(actions).isEmpty()
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Count: 0")

    // Click [ + ] twice -> Count: 2
    assertThat(rendered.player.clickText(rendered.frame.grid, "[ + ]")).isTrue()
    var grid = rendered.player.renderFrame().frame.grid
    assertThat(rendered.player.clickText(grid, "[ + ]")).isTrue()
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: 2")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_increment", 2))

    // Click [ - ] once -> Count: 1
    assertThat(rendered.player.clickText(grid, "[ - ]")).isTrue()
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: 1")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_decrement", 1))

    // Keyboard activation (Tab + Enter) mutates count visibly
    assertThat(rendered.player.dispatchKey(key(KeyCode.Tab))).isTrue()
    assertThat(rendered.player.dispatchKey(key(KeyCode.Enter))).isTrue()
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: 0")

    // Click [ + ] then [ Reset ] -> Count: 0 + counter_reset event
    rendered.player.clickText(grid, "[ + ]")
    grid = rendered.player.renderFrame().frame.grid
    assertThat(grid.allText()).contains("Count: 1")
    assertThat(rendered.player.clickText(grid, "[ Reset ]")).isTrue()
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Count: 0")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("counter_reset", null))

    // Narrow 40x14 renders and updates immediately on frame 1
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(columns = 40, rows = 14))
    assertThat(narrow.frame.grid.allText()).contains("Count: 0")
    assertThat(narrow.player.clickText(narrow.frame.grid, "[ + ]")).isTrue()
    assertThat(narrow.player.renderFrame().frame.grid.allText()).contains("Count: 1")
  }

  @Test
  fun focusGridDemo_tabAnd2dArrowNavigation_movesFocusHighlightAndActivatesWithEnter() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-focus-grid")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = actions::add)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    val initialGrid = rendered.frame.grid
    val alphaPos = checkNotNull(initialGrid.findTextPosition("Alpha"))
    val betaPos = checkNotNull(initialGrid.findTextPosition("Beta"))
    val deltaPos = checkNotNull(initialGrid.findTextPosition("Delta"))
    assertThat(initialGrid.allText()).doesNotContain("▶ ")
    assertThat(initialGrid[alphaPos.first, alphaPos.second].bg).isEqualTo(rgb(BG_CARD))

    // Negative controls: Enter without focus & key release return false
    assertThat(rendered.player.dispatchKey(key(KeyCode.Enter))).isFalse()
    assertThat(rendered.player.dispatchKey(key(KeyCode.Tab, KeyEventType.RELEASE))).isFalse()
    assertThat(actions).isEmpty()

    // Tab focuses tile 1 (Alpha) while tile 2 (Beta) stays unfocused
    assertThat(rendered.player.dispatchKey(key(KeyCode.Tab))).isTrue()
    val afterTab = rendered.player.renderFrame().frame.grid
    assertThat(afterTab.allText()).contains("▶ Alpha")
    assertThat(afterTab[alphaPos.first, alphaPos.second].bg)
      .isEqualTo(rgb(InteractivityDemos.FOCUS_ACTIVE_BG))
    assertThat(afterTab[betaPos.first, betaPos.second].bg).isEqualTo(rgb(BG_CARD))

    // Right moves focus to tile 2 (Beta), Down moves focus to tile 4 (Delta)
    assertThat(rendered.player.dispatchKey(key(KeyCode.Right))).isTrue()
    val afterRight = rendered.player.renderFrame().frame.grid
    assertThat(afterRight.allText()).contains("▶ Beta")
    assertThat(afterRight[alphaPos.first, alphaPos.second].bg).isEqualTo(rgb(BG_CARD))
    assertThat(afterRight[betaPos.first, betaPos.second].bg)
      .isEqualTo(rgb(InteractivityDemos.FOCUS_ACTIVE_BG))

    assertThat(rendered.player.dispatchKey(key(KeyCode.Down))).isTrue()
    val afterDown = rendered.player.renderFrame().frame.grid
    assertThat(afterDown.allText()).contains("▶ Delta")
    assertThat(afterDown[deltaPos.first, deltaPos.second].bg)
      .isEqualTo(rgb(InteractivityDemos.FOCUS_ACTIVE_BG))

    // Enter activates focused tile 4
    assertThat(rendered.player.dispatchKey(key(KeyCode.Enter))).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.NamedAction("focus_tile_4", null))

    // Negative control: Escape clears focus back to unfocused state and subsequent Enter is ignored
    assertThat(rendered.player.dispatchKey(key(KeyCode.Escape))).isTrue()
    val afterEsc = rendered.player.renderFrame().frame.grid
    assertThat(afterEsc.allText()).doesNotContain("▶ ")
    assertThat(afterEsc.diffFrom(initialGrid)).isEmpty()
    assertThat(rendered.player.dispatchKey(key(KeyCode.Enter))).isFalse()
    assertThat(actions).hasSize(1)
  }

  @Test
  fun textInputFormDemo_typingBackspaceCommitAndNegativeControls_editsFieldAndSubmitsText() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-text-input")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val metrics = TerminalMetrics(columns = 80, rows = 24)
    val rendered = renderDemo(bytes, metrics = metrics, onHostAction = actions::add)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.frame.grid.allText()).contains("Type text...")
    assertThat(rendered.frame.grid.allText()).contains("Live value:")

    // Negative control: typing before focusing the field is ignored
    assertThat(rendered.player.dispatchKey(key(KeyCode.Char('Z'.code)))).isFalse()
    assertThat(rendered.player.renderFrame().frame.grid.allText()).doesNotContain("Z")

    // Click inside TextInputLayout to begin editing
    val hintPos = checkNotNull(rendered.frame.grid.findTextPosition("Type text..."))
    assertThat(rendered.player.clickText(rendered.frame.grid, "Type text...")).isTrue()

    for (ch in "rcli!") {
      assertThat(rendered.player.dispatchKey(key(KeyCode.Char(ch.code)))).isTrue()
    }
    val whileEditing = rendered.player.renderSettled().allText()
    assertThat(whileEditing).contains("Live value: rcli!")

    // Backspace deletes trailing '!'
    assertThat(rendered.player.dispatchKey(key(KeyCode.Backspace))).isTrue()
    val afterBackspace = rendered.player.renderSettled().allText()
    assertThat(afterBackspace).contains("Live value: rcli")
    assertThat(afterBackspace).doesNotContain("rcli!")

    // Enter commits single-line input and ends session; further typing is ignored
    assertThat(rendered.player.dispatchKey(key(KeyCode.Enter))).isTrue()
    val committedGrid = rendered.player.renderSettled()
    assertThat(committedGrid.rowText(hintPos.second)).contains("rcli")
    assertThat(rendered.player.dispatchKey(key(KeyCode.Char('x'.code)))).isFalse()
    assertThat(rendered.player.renderFrame().frame.grid.allText()).doesNotContain("rclix")

    // Click [ Submit ] emits submit_form action with committed string
    assertThat(rendered.player.clickText(committedGrid, "[ Submit ]")).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.NamedAction("submit_form", "rcli"))
  }

  private fun key(code: KeyCode, type: KeyEventType = KeyEventType.PRESS): TerminalInputEvent.Key =
    TerminalInputEvent.Key(code, KeyModifiers.NONE, type)

  private fun rgb(argb: Int): TerminalColor.Rgb = TerminalColor.Rgb(argb)
}
