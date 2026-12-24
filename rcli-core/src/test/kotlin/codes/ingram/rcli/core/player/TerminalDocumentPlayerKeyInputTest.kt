package codes.ingram.rcli.core.player

import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerKeyInputTest {
  @Test
  fun dispatchKey_textInputSessionTypingSurrogatesCaretAndEscape_editsAndEndsSession() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('a'.code)))).isFalse()

    val bytes = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 160,
        height = 80,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      TextData.apply(wb, 42, "")
      RootLayoutComponent.apply(wb, 1)
      TextInputLayout.apply(wb, 2, -1, 42, 0, 0, 0, 0, 0, 0, 0)
      WidthModifierOperation.apply(wb, 0, 120f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    // Negative control: typing before starting session does nothing.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('Z'.code)))).isFalse()
    assertThat(player.activeContext!!.getText(42)).isEmpty()

    // Click TextInputLayout to start TextInputSession.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    val started =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    assertThat(started).isTrue()

    val rocket = 0x1F680 // supplementary plane code point (UTF-16 surrogate pair)
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('H'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('i'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(rocket)))).isTrue()

    // Negative controls: RELEASE event and Ctrl-modified char are NOT appended.
    assertThat(
        player.dispatchKey(
          TerminalInputEvent.Key(KeyCode.Char('Q'.code), type = KeyEventType.RELEASE),
        ),
      )
      .isFalse()
    assertThat(
        player.dispatchKey(
          TerminalInputEvent.Key(KeyCode.Char('a'.code), modifiers = KeyModifiers(ctrl = true)),
        ),
      )
      .isFalse()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("Hi\uD83D\uDE80")

    // Left moves across full surrogate pair; Delete removes it cleanly without a lone surrogate.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Left))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Delete))).isTrue()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("Hi")

    // Home/Right/End caret navigation and mid-string insertion + multi-line Enter.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Home))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('!'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.End))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('2'.code)))).isTrue()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("!Hi\n2")

    // Backspace deletes last char; Escape ends session; subsequent char is not appended.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Backspace))).isTrue()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("!Hi\n")
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Escape))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('X'.code)))).isFalse()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("!Hi\n")

    // Re-open session then reload document -> previous session must be cleanly ended.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val oldInputLayout = player.activeDocument!!.getComponent(2) as TextInputLayout
    val oldSession = checkNotNull(oldInputLayout.session)
    assertThat(oldSession.isActive).isTrue()

    player.load(bytes)
    assertThat(oldSession.isActive).isFalse()
  }

  @Test
  fun dispatchKey_textInputSingleLineMaxLengthAndTabExit_commitsLimitsAndMovesFocus() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    val bytes = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 160,
        height = 128,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      TextData.apply(wb, 42, "")
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 3)

      TextInputLayout.apply(
        wb,
        10,
        -1,
        42,
        0,
        0,
        TextInputLayout.FLAG_SINGLE_LINE,
        3,
        0,
        0,
        0,
      )
      WidthModifierOperation.apply(wb, 0, 120f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ContainerEnd.apply(wb)

      BoxLayout.apply(wb, 20, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 32f)
      PropertyBundleModifierOperation.apply(wb, 200, -1, intArrayOf(1, 34), intArrayOf(0, 1))
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 707)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)

      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(bytes)
    player.renderFrame()

    // Start single-line session with maxLength = 3; 4th character is ignored.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('A'.code)))
    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('B'.code)))
    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('C'.code)))
    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('D'.code)))
    assertThat(player.activeContext!!.getText(42)).isEqualTo("ABC")

    // Single-line Enter commits and ends session instead of inserting newline.
    val inputLayout = player.activeDocument!!.getComponent(10) as TextInputLayout
    val firstSession = checkNotNull(inputLayout.session)
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
    assertThat(firstSession.isActive).isFalse()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("ABC")

    // Re-open session then press Tab: session ends cleanly AND focus moves to focusable BoxLayout.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val secondSession = checkNotNull(inputLayout.session)
    assertThat(secondSession.isActive).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
    assertThat(secondSession.isActive).isFalse()

    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(707, ""))
  }

  @Test
  fun dispatchKey_focusNavigationAndActivation_traversesAndClicksFocusedComponent() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    val bytes = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 160,
        height = 128,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 3)

      BoxLayout.apply(wb, 10, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 32f)
      PropertyBundleModifierOperation.apply(wb, 100, -1, intArrayOf(1, 34), intArrayOf(0, 1))
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 101)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)

      BoxLayout.apply(wb, 20, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 32f)
      PropertyBundleModifierOperation.apply(wb, 200, -1, intArrayOf(1, 34), intArrayOf(0, 1))
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 102)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)

      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(bytes)
    player.renderFrame()

    // Negative control: Enter and Escape before focusing anything return false and fire no actions.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isFalse()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Escape))).isFalse()
    assertThat(actions).isEmpty()

    // Tab focuses first box; Enter activates it.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))

    // Down moves focus to second box; Space activates it.
    actions.clear()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Down))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(' '.code)))).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(102, ""))

    // Shift+Tab moves back to first box; Enter activates it again.
    actions.clear()
    assertThat(
        player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab, KeyModifiers(shift = true))),
      )
      .isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))

    // Escape clears focus; subsequent Enter fires no actions.
    actions.clear()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Escape))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isFalse()
    assertThat(actions).isEmpty()
  }

  @Test
  fun dispatchKey_activeTextInputArrowsAndModifiedEscape_preservesFocusInvariant() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    val docWithButton = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 160,
        height = 128,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      TextData.apply(wb, 42, "")
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 3)

      TextInputLayout.apply(wb, 10, -1, 42, 0, 0, 0, 0, 0, 0, 0)
      WidthModifierOperation.apply(wb, 0, 120f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ContainerEnd.apply(wb)

      BoxLayout.apply(wb, 20, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 32f)
      PropertyBundleModifierOperation.apply(wb, 200, -1, intArrayOf(1, 34), intArrayOf(0, 1))
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 707)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)

      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(docWithButton)
    player.renderFrame()

    // Focus button first; Ctrl/Alt/Meta+Escape must NOT clear focus.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
    val focusManager = player.activeDocument!!.focusManager
    val ctx = player.activeContext!!
    assertThat(focusManager.hasFocusedComponent(ctx)).isTrue()
    val commandMods =
      listOf(KeyModifiers(ctrl = true), KeyModifiers(alt = true), KeyModifiers(meta = true))
    for (mods in commandMods) {
      assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Escape, mods))).isFalse()
      assertThat(focusManager.hasFocusedComponent(ctx)).isTrue()
    }

    // Start TextInputSession: Up/Down/PageUp/PageDown are consumed without desyncing focus,
    // and command-modified Escape returns false without ending the session.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Escape))).isTrue()
    assertThat(focusManager.hasFocusedComponent(ctx)).isFalse()
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val session =
      checkNotNull((player.activeDocument!!.getComponent(10) as TextInputLayout).session)
    assertThat(session.isActive).isTrue()

    for (navKey in listOf(KeyCode.Down, KeyCode.Up, KeyCode.PageDown, KeyCode.PageUp)) {
      assertThat(player.dispatchKey(TerminalInputEvent.Key(navKey))).isTrue()
      assertThat(session.isActive).isTrue()
      assertThat(focusManager.hasFocusedComponent(ctx)).isFalse()
    }
    for (mods in commandMods) {
      assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Escape, mods))).isFalse()
      assertThat(session.isActive).isTrue()
    }
    assertThat(actions).isEmpty()
  }

  @Test
  fun dispatchKey_standaloneTextInputTab_endsSessionAndReturnsTrue() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val standaloneDoc = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 160,
        height = 80,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      TextData.apply(wb, 42, "")
      RootLayoutComponent.apply(wb, 1)
      TextInputLayout.apply(wb, 10, -1, 42, 0, 0, 0, 0, 0, 0, 0)
      WidthModifierOperation.apply(wb, 0, 120f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(standaloneDoc)
    player.renderFrame()

    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val inputLayout = player.activeDocument!!.getComponent(10) as TextInputLayout
    val firstSession = checkNotNull(inputLayout.session)
    assertThat(firstSession.isActive).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
    assertThat(firstSession.isActive).isFalse()

    // Shift+Tab on a standalone text input also ends session and returns true.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val secondSession = checkNotNull(inputLayout.session)
    assertThat(secondSession.isActive).isTrue()
    assertThat(
        player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab, KeyModifiers(shift = true))),
      )
      .isTrue()
    assertThat(secondSession.isActive).isFalse()
  }

  @Test
  fun dispatchKey_charNewlineAndCarriageReturn_commitsSingleLineAndInsertsOnMultiline() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val bytes = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 160,
        height = 128,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      TextData.apply(wb, 42, "")
      TextData.apply(wb, 43, "")
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 3)

      // Single-line field at y=[0..32)
      TextInputLayout.apply(
        wb,
        10,
        -1,
        42,
        0,
        0,
        TextInputLayout.FLAG_SINGLE_LINE,
        0,
        0,
        0,
        0,
      )
      WidthModifierOperation.apply(wb, 0, 120f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ContainerEnd.apply(wb)

      // Multi-line field at y=[32..64)
      TextInputLayout.apply(wb, 20, -1, 43, 0, 0, 0, 0, 0, 0, 0)
      WidthModifierOperation.apply(wb, 0, 120f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ContainerEnd.apply(wb)

      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(bytes)
    player.renderFrame()

    val singleLine = player.activeDocument!!.getComponent(10) as TextInputLayout
    val multiLine = player.activeDocument!!.getComponent(20) as TextInputLayout

    // Single-line field: KeyCode.Char('\n') ends session without inserting a newline.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val session1 = checkNotNull(singleLine.session)
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('A'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('\n'.code)))).isTrue()
    assertThat(session1.isActive).isFalse()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("A")

    // Single-line field: KeyCode.Char('\r') also ends session without inserting a CR/newline.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))
    val session2 = checkNotNull(singleLine.session)
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('B'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('\r'.code)))).isTrue()
    assertThat(session2.isActive).isFalse()
    assertThat(player.activeContext!!.getText(42)).isEqualTo("AB")

    // Negative control: multi-line field keeps session active and normalizes '\n' / '\r' to "\n".
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 3))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 3))
    val multiSession = checkNotNull(multiLine.session)
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('X'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('\n'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('Y'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('\r'.code)))).isTrue()
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char('Z'.code)))).isTrue()
    assertThat(multiSession.isActive).isTrue()
    assertThat(player.activeContext!!.getText(43)).isEqualTo("X\nY\nZ")
  }
}
