package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.demos.catalog.DemoNode
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class DemoKeyBindingsTest {
  private val demoEntry =
    DemoNode.DemoEntry("sample-demo", "Sample", "Sample demo") { ByteArray(0) }
  private val rootCategory = DemoNode.Category("root", "Root", "Root menu", listOf(demoEntry))
  private val menuScreen =
    DemoScreen.Menu(category = rootCategory, selectedIndex = 0, breadcrumb = listOf(rootCategory))
  private val demoScreen =
    DemoScreen.Demo(entry = demoEntry, breadcrumb = listOf(rootCategory, demoEntry))

  @Test
  fun intentFor_menuMovementKeys_mapsToSelectionIntents() {
    assertThat(intent(KeyCode.Up, menuScreen)).isEqualTo(NavIntent.MoveSelection(-1))
    assertThat(intent(char('k'), menuScreen)).isEqualTo(NavIntent.MoveSelection(-1))
    assertThat(intent(KeyCode.Tab, menuScreen, KeyModifiers(shift = true)))
      .isEqualTo(NavIntent.MoveSelection(-1))

    assertThat(intent(KeyCode.Down, menuScreen)).isEqualTo(NavIntent.MoveSelection(1))
    assertThat(intent(char('j'), menuScreen)).isEqualTo(NavIntent.MoveSelection(1))
    assertThat(intent(KeyCode.Tab, menuScreen)).isEqualTo(NavIntent.MoveSelection(1))

    assertThat(intent(KeyCode.Home, menuScreen)).isEqualTo(NavIntent.SelectFirst)
    assertThat(intent(KeyCode.End, menuScreen)).isEqualTo(NavIntent.SelectLast)
  }

  @Test
  fun intentFor_menuActivationKeys_mapsToActivateSelected() {
    val keys = listOf(KeyCode.Enter, KeyCode.Right, char(' '), char('l'))
    for (key in keys) {
      assertThat(intent(key, menuScreen)).isEqualTo(NavIntent.ActivateSelected)
    }
  }

  @Test
  fun intentFor_menuBackKeys_mapsToBack() {
    val keys = listOf(KeyCode.Escape, KeyCode.Backspace, KeyCode.Left, char('h'))
    for (key in keys) {
      assertThat(intent(key, menuScreen)).isEqualTo(NavIntent.Back)
    }
  }

  @Test
  fun intentFor_menuPlainQ_mapsToQuit() {
    assertThat(intent(char('q'), menuScreen)).isEqualTo(NavIntent.Quit)
  }

  @Test
  fun intentFor_ctrlQAndCtrlCOnAnyScreen_mapsToQuitEvenWhenTextInputActive() {
    val ctrl = KeyModifiers(ctrl = true)
    for (key in listOf(char('q'), char('c'))) {
      assertThat(intent(key, menuScreen, ctrl, textInputActive = false)).isEqualTo(NavIntent.Quit)
      assertThat(intent(key, demoScreen, ctrl, textInputActive = false)).isEqualTo(NavIntent.Quit)
      assertThat(intent(key, demoScreen, ctrl, textInputActive = true)).isEqualTo(NavIntent.Quit)
    }
  }

  @Test
  fun intentFor_releaseEvents_returnsNull() {
    val ctrl = KeyModifiers(ctrl = true)
    assertThat(intent(KeyCode.Down, menuScreen, type = KeyEventType.RELEASE)).isNull()
    assertThat(intent(KeyCode.Enter, menuScreen, type = KeyEventType.RELEASE)).isNull()
    assertThat(intent(char('q'), menuScreen, type = KeyEventType.RELEASE)).isNull()
    assertThat(intent(char('q'), menuScreen, ctrl, KeyEventType.RELEASE)).isNull()
    assertThat(intent(KeyCode.Escape, demoScreen, type = KeyEventType.RELEASE)).isNull()
    assertThat(intent(char('c'), demoScreen, ctrl, KeyEventType.RELEASE)).isNull()
  }

  @Test
  fun intentFor_repeatEvents_allowsMovementAndIgnoresActions() {
    assertThat(intent(KeyCode.Down, menuScreen, type = KeyEventType.REPEAT))
      .isEqualTo(NavIntent.MoveSelection(1))
    assertThat(intent(KeyCode.Up, menuScreen, type = KeyEventType.REPEAT))
      .isEqualTo(NavIntent.MoveSelection(-1))
    assertThat(intent(char('j'), menuScreen, type = KeyEventType.REPEAT))
      .isEqualTo(NavIntent.MoveSelection(1))
    assertThat(intent(KeyCode.Tab, menuScreen, KeyModifiers(shift = true), KeyEventType.REPEAT))
      .isEqualTo(NavIntent.MoveSelection(-1))
    assertThat(intent(KeyCode.Home, menuScreen, type = KeyEventType.REPEAT))
      .isEqualTo(NavIntent.SelectFirst)
    assertThat(intent(KeyCode.End, menuScreen, type = KeyEventType.REPEAT))
      .isEqualTo(NavIntent.SelectLast)

    // Non-movement actions must NOT fire on REPEAT
    assertThat(intent(KeyCode.Enter, menuScreen, type = KeyEventType.REPEAT)).isNull()
    assertThat(intent(KeyCode.Escape, menuScreen, type = KeyEventType.REPEAT)).isNull()
    assertThat(intent(char('q'), menuScreen, type = KeyEventType.REPEAT)).isNull()
    assertThat(intent(char('q'), menuScreen, KeyModifiers(ctrl = true), KeyEventType.REPEAT))
      .isNull()
    assertThat(intent(KeyCode.Escape, demoScreen, type = KeyEventType.REPEAT)).isNull()
  }

  @Test
  fun intentFor_modifiedMenuKeys_returnsNull() {
    assertThat(intent(char('j'), menuScreen, KeyModifiers(alt = true))).isNull()
    assertThat(intent(char('k'), menuScreen, KeyModifiers(ctrl = true))).isNull()
    assertThat(intent(char('q'), menuScreen, KeyModifiers(alt = true))).isNull()
    assertThat(intent(char('q'), menuScreen, KeyModifiers(meta = true))).isNull()
    assertThat(intent(char('q'), menuScreen, KeyModifiers(shift = true))).isNull()
    assertThat(intent(char('q'), menuScreen, KeyModifiers(ctrl = true, shift = true))).isNull()
    assertThat(intent(KeyCode.Escape, menuScreen, KeyModifiers(alt = true))).isNull()
    assertThat(intent(KeyCode.Tab, menuScreen, KeyModifiers(ctrl = true))).isNull()
  }

  @Test
  fun intentFor_demoEscapeWithoutTextInput_mapsToBack() {
    assertThat(intent(KeyCode.Escape, demoScreen, textInputActive = false))
      .isEqualTo(NavIntent.Back)
  }

  @Test
  fun intentFor_demoEscapeWithTextInputActive_returnsNull() {
    assertThat(intent(KeyCode.Escape, demoScreen, textInputActive = true)).isNull()
  }

  @Test
  fun intentFor_demoNonEscapeKeys_returnsNull() {
    val forwardedKeys =
      listOf(
        char('q'),
        char('j'),
        char('t'),
        char('p'),
        KeyCode.Backspace,
        KeyCode.Enter,
        KeyCode.Up,
        KeyCode.Down,
        KeyCode.Left,
        KeyCode.Right,
        KeyCode.Tab,
      )
    for (key in forwardedKeys) {
      assertThat(intent(key, demoScreen, textInputActive = false)).isNull()
    }
    assertThat(intent(KeyCode.Escape, demoScreen, KeyModifiers(alt = true))).isNull()
  }

  private fun char(ch: Char): KeyCode.Char = KeyCode.Char(ch.code)

  private fun intent(
    code: KeyCode,
    screen: DemoScreen,
    modifiers: KeyModifiers = KeyModifiers.NONE,
    type: KeyEventType = KeyEventType.PRESS,
    textInputActive: Boolean = false,
  ): NavIntent? =
    DemoKeyBindings.intentFor(
      event = TerminalInputEvent.Key(code = code, modifiers = modifiers, type = type),
      screen = screen,
      textInputActive = textInputActive,
    )
}
