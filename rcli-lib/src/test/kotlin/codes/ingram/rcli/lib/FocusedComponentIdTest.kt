package codes.ingram.rcli.lib

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.TerminalInputEvent
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class FocusedComponentIdTest {
  @Test
  fun focusedComponentId_beforeLoadDuringTraversalAndAfterClose_tracksFocusedComponent() {
    val player = RcliPlayer.standard()
    val view = player.openEmbeddedView(EmbeddedViewport.of(columns = 40, rows = 10))
    try {
      // Negative control: before loadDocument, focusedComponentId is null.
      assertThat(view.focusedComponentId).isNull()

      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()
      assertThat(view.focusedComponentId).isNull()

      // First Tab moves focus to the first focusable component.
      view.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))
      val firstFocused = view.focusedComponentId
      assertThat(firstFocused).isNotNull()

      // Second Tab advances focus to a distinct component.
      view.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))
      val secondFocused = view.focusedComponentId
      assertThat(secondFocused).isNotNull()
      assertThat(secondFocused).isNotEqualTo(firstFocused)
    } finally {
      view.close()
    }
    // Negative control: after close(), focusedComponentId returns null.
    assertThat(view.focusedComponentId).isNull()
  }
}
