package codes.ingram.rcli.conformance.tier4

import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.tty.TerminalSize
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class InteractiveFocusAndInputTest {
  @Test
  fun focusNavigation_tabArrowsEnterSpaceAndKittyCsiU_movesFocusSkipsDisabledAndFiresActions() =
    runBlocking {
      Tier4SessionHarness().use { harness ->
        harness.start(this, Tier4Fixtures.focusGridDocument())

        // Negative control: Enter before any focus and Kitty key-release fire zero actions.
        harness.backend.pushInput("\r\u001B[13;1:3u")
        harness.sendInputAndAwaitFrame("\t")
        assertThat(harness.actions).isEmpty()
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_LEFT)

        // TAB skips disabled component 19 (CAN_FOCUS_FALSE) and focuses top-right (12).
        harness.sendInputAndAwaitFrame("\t")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_RIGHT)

        // Shift+TAB returns to top-left (11), still skipping disabled component 19.
        harness.sendInputAndAwaitFrame("\u001B[Z")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_LEFT)

        // 2D arrows: Right skips disabled (19) -> 12, Down -> 22, Left -> 21, Up -> 11.
        harness.sendInputAndAwaitFrame("\u001B[C")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_RIGHT)
        harness.sendInputAndAwaitFrame("\u001B[B")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_BOTTOM_RIGHT)
        harness.sendInputAndAwaitFrame("\u001B[D")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_BOTTOM_LEFT)
        harness.sendInputAndAwaitFrame("\u001B[A")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_LEFT)

        // Raw VT Enter activates 11; Kitty CSI-u Tab -> 12; Kitty CSI-u Space activates 12;
        // Kitty CSI-u Shift+Tab -> 11; Kitty CSI-u Enter activates 11.
        harness.sendInputAndAwaitFrame("\r")
        harness.sendInputAndAwaitFrame("\u001B[9u")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_RIGHT)
        harness.sendInputAndAwaitFrame("\u001B[32u")
        harness.sendInputAndAwaitFrame("\u001B[9;2u")
        assertFocusedLookup(harness, Tier4Fixtures.LOOKUP_TOP_LEFT)
        harness.sendInputAndAwaitFrame("\u001B[13u")

        assertThat(harness.actions)
          .containsExactly(
            HostActionEvent.IdAction(Tier4Fixtures.ACTION_TOP_LEFT, ""),
            HostActionEvent.IdAction(Tier4Fixtures.ACTION_TOP_RIGHT, ""),
            HostActionEvent.IdAction(Tier4Fixtures.ACTION_TOP_LEFT, ""),
          )
          .inOrder()
        assertThat(harness.focusedPropertyValue(Tier4Fixtures.LOOKUP_DISABLED)).isEqualTo(0)

        harness.stopAndJoin { harness.backend.pushEof() }
      }
    }

  @Test
  fun pointerInput_sgr1006ClickDragScrollAndOutOfBounds_mapsCoordinatesAndScrollsContainer() =
    runBlocking {
      Tier4SessionHarness().use { harness ->
        harness.start(this, Tier4Fixtures.pointerAndScrollDocument())
        val scrollColumn = harness.component(Tier4Fixtures.SCROLL_COLUMN_ID) as ColumnLayout
        assertThat(scrollColumn.scrollY).isEqualTo(0f)

        // Negative control: out-of-bounds SGR 1006 press/release & scroll are ignored.
        harness.backend.pushInput("\u001B[<0;99;99M\u001B[<0;99;99m\u001B[<65;99;99M")
        // SGR 1006 primary press + release inside button [0..64)x[0..32) (1-based cell 3,2).
        harness.sendInputAndAwaitFrame("\u001B[<0;3;2M")
        harness.sendInputAndAwaitFrame("\u001B[<0;3;2m")
        assertThat(harness.actions)
          .containsExactly(HostActionEvent.IdAction(Tier4Fixtures.BUTTON_ACTION_ID, ""))
        assertThat(scrollColumn.scrollY).isEqualTo(0f)

        // Negative control: drag beyond touch slop suppresses onClick.
        harness.actions.clear()
        harness.sendInputAndAwaitFrame("\u001B[<0;3;2M")
        harness.sendInputAndAwaitFrame("\u001B[<32;12;2M")
        harness.sendInputAndAwaitFrame("\u001B[<0;3;2m")
        assertThat(harness.actions).isEmpty()

        // SGR 1006 vertical drag inside scrollable column [0..80)x[32..80) (1-based rows 3..5).
        harness.sendInputAndAwaitFrame("\u001B[<0;3;5M")
        harness.sendInputAndAwaitFrame("\u001B[<32;3;3M")
        harness.sendInputAndAwaitFrame("\u001B[<0;3;3m")
        val afterDragScrollY = scrollColumn.scrollY
        assertThat(afterDragScrollY).isLessThan(0f)
        assertThat(harness.actions).isEmpty()

        // SGR 1006 wheel down (cb=65) scrolls further, wheel up (cb=64) scrolls back.
        harness.sendInputAndAwaitFrame("\u001B[<65;3;4M")
        val afterWheelDown = scrollColumn.scrollY
        assertThat(afterWheelDown).isLessThan(afterDragScrollY)

        harness.sendInputAndAwaitFrame("\u001B[<64;3;4M")
        assertThat(scrollColumn.scrollY).isGreaterThan(afterWheelDown)

        harness.stopAndJoin { harness.backend.pushEof() }
      }
    }

  @Test
  fun dynamicEnvironment_mode2048SigwinchAndMode2031Theme_relayoutsAndReevaluatesColorTheme() =
    runBlocking {
      Tier4SessionHarness(
          initialSize = TerminalSize(columns = 20, rows = 8),
          initialTheme = TerminalTheme.LIGHT,
        )
        .use { harness ->
          harness.start(this, Tier4Fixtures.dynamicResizeAndThemeDocument())
          val box = harness.component(Tier4Fixtures.RESIZE_BOX_ID)
          assertThat(box.width).isEqualTo(160f)
          assertThat(box.height).isEqualTo(128f)
          assertThat(harness.context().getColor(Tier4Fixtures.THEME_COLOR_ID))
            .isEqualTo(Tier4Fixtures.LIGHT_THEME_ARGB)
          assertThat(harness.latestFrameText()).contains("LIGHT_LABEL")

          // Mode 2048 in-band resize: 10 rows x 30 cols, 160px height x 240px width.
          harness.sendInputAndAwaitFrame("\u001B[48;10;30;160;240t")
          assertThat(harness.session.currentMetrics.columns).isEqualTo(30)
          assertThat(harness.session.currentMetrics.rows).isEqualTo(10)
          assertThat(box.width).isEqualTo(240f)
          assertThat(box.height).isEqualTo(160f)

          // SIGWINCH resize via TestTerminalBackend updates metrics and triggers relayout.
          harness.performAndAwaitFrame { harness.backend.resize(25, 12, emitSignal = true) }
          assertThat(harness.session.currentMetrics.columns).isEqualTo(25)
          assertThat(harness.session.currentMetrics.rows).isEqualTo(12)
          assertThat(box.width).isEqualTo(25f * harness.session.currentMetrics.cellPixelWidth)
          assertThat(box.height).isEqualTo(12f * harness.session.currentMetrics.cellPixelHeight)

          // Negative control: unknown Mode 2031 polarity (9) is ignored; Dark (1) switches theme.
          harness.backend.pushInput("\u001B[?997;9n")
          harness.sendInputAndAwaitFrame("\u001B[?997;1n")
          assertThat(harness.session.currentTheme).isEqualTo(TerminalTheme.DARK)
          assertThat(harness.context().getColor(Tier4Fixtures.THEME_COLOR_ID))
            .isEqualTo(Tier4Fixtures.DARK_THEME_ARGB)
          assertThat(harness.latestFrameText()).contains("DARK_LABEL")

          // Mode 2031 Light (2) re-evaluates ColorTheme back to LIGHT_THEME_ARGB.
          harness.sendInputAndAwaitFrame("\u001B[?997;2n")
          assertThat(harness.session.currentTheme).isEqualTo(TerminalTheme.LIGHT)
          assertThat(harness.context().getColor(Tier4Fixtures.THEME_COLOR_ID))
            .isEqualTo(Tier4Fixtures.LIGHT_THEME_ARGB)
          assertThat(harness.latestFrameText()).contains("LIGHT_LABEL")

          harness.stopAndJoin { harness.backend.pushEof() }
        }
    }

  @Test
  fun sessionTeardown_ctrlCEofAndExitOnInterruptFalse_restoresRawModeAndVtExitSequences() =
    runBlocking {
      val triggers =
        listOf<Pair<String, (Tier4SessionHarness) -> Unit>>(
          "raw-ctrl-c" to { it.backend.pushInput("\u0003") },
          "kitty-ctrl-c" to { it.backend.pushInput("\u001B[99;5u") },
          "eof" to { it.backend.pushEof() },
        )
      for ((_, trigger) in triggers) {
        Tier4SessionHarness().use { harness ->
          harness.start(this, Tier4Fixtures.dynamicResizeAndThemeDocument())
          assertThat(harness.backend.isRawMode).isTrue()
          harness.stopAndJoin { trigger(harness) }
          assertCleanTeardown(harness)
        }
      }

      // Negative control: exitOnInterrupt = false ignores Ctrl-C until explicit requestExit().
      Tier4SessionHarness(exitOnInterrupt = false).use { harness ->
        harness.start(this, Tier4Fixtures.focusGridDocument())
        harness.backend.pushInput("\u0003")
        harness.sendInputAndAwaitFrame("\t")
        assertThat(harness.session.isRunning).isTrue()
        assertThat(harness.backend.isRawMode).isTrue()
        harness.stopAndJoin { harness.session.requestExit() }
        assertCleanTeardown(harness)
      }
    }

  private fun assertFocusedLookup(harness: Tier4SessionHarness, expectedLookupId: Int) {
    val allLookups =
      listOf(
        Tier4Fixtures.LOOKUP_TOP_LEFT,
        Tier4Fixtures.LOOKUP_DISABLED,
        Tier4Fixtures.LOOKUP_TOP_RIGHT,
        Tier4Fixtures.LOOKUP_BOTTOM_LEFT,
        Tier4Fixtures.LOOKUP_BOTTOM_RIGHT,
      )
    for (lookupId in allLookups) {
      val expected = if (lookupId == expectedLookupId) 1 else 0
      assertThat(harness.focusedPropertyValue(lookupId)).isEqualTo(expected)
    }
    assertThat(harness.focusedBounds()).isNotNull()
  }

  private fun assertCleanTeardown(harness: Tier4SessionHarness) {
    assertThat(harness.backend.isRawMode).isFalse()
    assertThat(harness.backend.rawModeTransitions).isEqualTo(2)
    val out = harness.backend.writtenText()
    val kittyOff = out.indexOf("\u001B[<u")
    val resizeOff = out.indexOf("\u001B[?2048l")
    val themeOff = out.indexOf("\u001B[?2031l")
    val pasteOff = out.indexOf("\u001B[?2004l")
    val mouseOff = out.indexOf("\u001B[?1006l\u001B[?1002l\u001B[?1000l")
    val restore = out.indexOf("\u001B[0m\u001B[?25h\u001B[?1049l")
    assertThat(kittyOff).isAtLeast(0)
    assertThat(resizeOff).isGreaterThan(kittyOff)
    assertThat(themeOff).isGreaterThan(resizeOff)
    assertThat(pasteOff).isGreaterThan(themeOff)
    assertThat(mouseOff).isGreaterThan(pasteOff)
    assertThat(restore).isGreaterThan(mouseOff)
  }
}
