package codes.ingram.rcli.core.player

import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.operations.ClickArea
import androidx.compose.remote.core.operations.HapticFeedback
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
import androidx.compose.remote.core.operations.layout.modifiers.HostActionMetadataOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.ScrollModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.types.IntegerConstant
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerInputTest {
  @Test
  fun dispatchPointer_actionsClickAreasAndHaptics_dispatchesEveryCallbackExactlyOnce() {
    val actions = mutableListOf<HostActionEvent>()
    val haptics = mutableListOf<Int>()
    val player =
      TerminalDocumentPlayer(
        profile = RecordingProfile(),
        onHostAction = { actions.add(it) },
        onHaptic = { haptics.add(it) },
      )
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      TextData.apply(wb, 42, "metaPayload")
      TextData.apply(wb, 43, "submitForm")
      TextData.apply(wb, 44, "clickAreaMeta")
      IntegerConstant.apply(wb, 45, 77)
      HapticFeedback.apply(wb, 3)
      ClickArea.apply(wb, 900, 0, 80f, 0f, 160f, 40f, 44)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 64f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 101)
      HostActionMetadataOperation.apply(wb, 102, 42)
      HostNamedActionOperation.apply(wb, 43, HostNamedActionOperation.INT_TYPE, 45)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    assertThat(haptics).containsExactly(3)

    // Tap inside BoxLayout (cell 2,1 -> center (20, 24) inside [0..64)x[0..32)).
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    val boxClicked =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))

    assertThat(boxClicked).isTrue()
    assertThat(actions)
      .containsExactly(
        HostActionEvent.IdAction(101, ""),
        HostActionEvent.IdAction(102, "metaPayload"),
        HostActionEvent.NamedAction("submitForm", 77),
      )
      .inOrder()

    // Tap inside ClickArea [80..160)x[0..40) via cell (12, 1) -> center (100, 24).
    actions.clear()
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 1))
    val areaClicked =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 12, row = 1))

    assertThat(areaClicked).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(900, "clickAreaMeta"))

    // Negative control: tapping outside both targets fires zero actions.
    actions.clear()
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 15, row = 4))
    val missed =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 15, row = 4))
    assertThat(missed).isFalse()
    assertThat(actions).isEmpty()
  }

  @Test
  fun dispatchPointer_slopRightButtonCancelAndPixels_enforcesTapRules() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0)),
      )
      .isFalse()

    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      ClickArea.apply(wb, 50, 0, 0f, 0f, 40f, 40f, 0)
    }

    player.load(bytes)
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1)),
      )
      .isFalse()

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.renderFrame()

    // Drag beyond touch slop then return inside ClickArea -> must NOT fire click.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, pixelX = 10f, pixelY = 10f),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, col = 5, row = 1, pixelX = 40f, pixelY = 10f),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, pixelX = 10f, pixelY = 10f),
    )
    assertThat(actions).isEmpty()

    // Right-button click -> must NOT fire primary onClick.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.RIGHT),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, button = MouseButton.RIGHT),
    )
    assertThat(actions).isEmpty()

    // CANCEL suppresses click.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 1, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1))
    assertThat(actions).isEmpty()

    // Explicit pixel coordinates hit ClickArea even when cell (10, 4) is outside.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 10, row = 4, pixelX = 20f, pixelY = 20f),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 10, row = 4, pixelX = 20f, pixelY = 20f),
    )
    assertThat(actions).containsExactly(HostActionEvent.IdAction(50, ""))
  }

  @Test
  fun dispatchPointer_hoverOrphanAndExtremeCoords_returnsFalseSafely() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      ClickArea.apply(wb, 50, 0, 0f, 0f, 40f, 40f, 0)
    }
    player.setViewport(
      TerminalMetrics(columns = 2, rows = 2, cellPixelWidth = 1e35f, cellPixelHeight = 1e35f),
    )
    player.load(bytes)
    player.renderFrame()

    // Passive hover MOVE and orphan UP/CANCEL without DOWN must return false without firing clicks.
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, col = 0, row = 0)),
      )
      .isFalse()
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 0, row = 0)),
      )
      .isFalse()
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 0, row = 0)),
      )
      .isFalse()

    // Coordinates overflowing to non-finite float values must return false safely.
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, col = Int.MAX_VALUE, row = 0),
        ),
      )
      .isFalse()
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            col = 0,
            row = 0,
            scrollDeltaY = Int.MIN_VALUE,
          ),
        ),
      )
      .isFalse()
    assertThat(actions).isEmpty()
  }

  @Test
  fun dispatchPointer_scrollGestureAndZeroDelta_scrollsScrollableContainerOnly() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 40f)
      ScrollModifierOperation.apply(wb, 0, 0f, 100f, 0f)
      LayoutComponentContent.apply(wb, 3)
      BoxLayout.apply(wb, 4, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 120f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = 0),
        ),
      )
      .isFalse()
    val scrolled =
      player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = 2),
      )
    assertThat(scrolled).isTrue()
    val column = player.activeDocument!!.getComponent(2) as ColumnLayout
    assertThat(column.scrollY).isLessThan(0f)

    // Negative control: scroll outside scrollable column returns false.
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 18, row = 4, scrollDeltaY = 2),
        ),
      )
      .isFalse()
  }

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
}
