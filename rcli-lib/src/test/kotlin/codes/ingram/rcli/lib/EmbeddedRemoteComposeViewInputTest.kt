package codes.ingram.rcli.lib

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class EmbeddedRemoteComposeViewInputTest {
  @Test
  fun dispatchPointer_globalCoordinatesInsideAndOutsideSubViewport_translatesAndFilters() {
    val actions = mutableListOf<HostActionEvent>()
    val haptics = mutableListOf<Int>()
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 8, originCol = 10, originRow = 5),
          onHostAction = { actions.add(it) },
          onHaptic = { haptics.add(it) },
        )
    try {
      // Negative control before loadDocument: returns false without throwing.
      assertThat(
          view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 6)),
        )
        .isFalse()

      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()
      assertThat(haptics).containsExactly(3)

      // Negative controls: exclusive edges, negative coords, and Int.MIN_VALUE underflow rejected.
      val outsideCoords =
        listOf(
          9 to 5,
          10 to 4,
          30 to 5,
          10 to 13,
          -1 to -1,
          Int.MIN_VALUE to Int.MIN_VALUE,
        )
      for ((col, row) in outsideCoords) {
        assertThat(
            view.dispatchPointer(
              TerminalInputEvent.Pointer(PointerKind.DOWN, col = col, row = row),
            ),
          )
          .isFalse()
        assertThat(
            view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = col, row = row)),
          )
          .isFalse()
        assertThat(
            view.dispatchPointer(
              TerminalInputEvent.Pointer(
                PointerKind.SCROLL,
                col = col,
                row = row,
                scrollDeltaY = 1,
              ),
            ),
          )
          .isFalse()
      }
      assertThat(actions).isEmpty()

      // Tap inside BoxLayout: local (2, 1) => host global (12, 6).
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 6))
      val boxClicked =
        view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 12, row = 6))
      assertThat(boxClicked).isTrue()
      assertThat(actions)
        .containsExactly(
          HostActionEvent.IdAction(101, ""),
          HostActionEvent.IdAction(102, "metaPayload"),
          HostActionEvent.NamedAction("submitAction", 77),
        )
        .inOrder()

      // Tap inside ClickArea [80..160)x[0..32) => local (12, 0) => host global (22, 5).
      actions.clear()
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 22, row = 5))
      val areaClicked =
        view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 22, row = 5))
      assertThat(areaClicked).isTrue()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(900, "clickAreaMeta"))
    } finally {
      view.close()
    }
  }

  @Test
  fun dispatchPointer_viewportRelativeMode_usesLocalCoordinatesDirectly() {
    val actions = mutableListOf<HostActionEvent>()
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          columns = 20,
          rows = 8,
          originCol = 10,
          originRow = 5,
          onHostAction = { actions.add(it) },
        )
    try {
      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()

      // Viewport-relative coords bypass origin subtraction and hit ClickArea at local (12, 0).
      view.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 0),
        viewportRelative = true,
      )
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.UP, col = 12, row = 0),
            viewportRelative = true,
          ),
        )
        .isTrue()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(900, "clickAreaMeta"))

      // Negative control: global coord (22, 5) is out of local [0, 20) bounds in relative mode.
      actions.clear()
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.DOWN, col = 22, row = 5),
            viewportRelative = true,
          ),
        )
        .isFalse()
      assertThat(actions).isEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun dispatchPointer_pixelCoordinatesAndNonFiniteOverflow_translatesAndRejectsNonFinite() {
    val actions = mutableListOf<HostActionEvent>()
    val viewport =
      EmbeddedViewport(
        metrics =
          TerminalMetrics(columns = 20, rows = 8, cellPixelWidth = 8f, cellPixelHeight = 16f),
        originCol = 10,
        originRow = 5,
      )
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(viewport = viewport, onHostAction = { actions.add(it) })
    try {
      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()

      // Global pixel coords: origin = (80px, 80px); ClickArea local (100px, 16px) => (180px, 96px).
      val clickDown =
        TerminalInputEvent.Pointer(
          PointerKind.DOWN,
          col = 22,
          row = 6,
          pixelX = 180f,
          pixelY = 96f,
        )
      val clickUp = clickDown.copy(kind = PointerKind.UP)
      view.dispatchPointer(clickDown)
      assertThat(view.dispatchPointer(clickUp)).isTrue()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(900, "clickAreaMeta"))

      // Negative controls: pixel outside viewport (79f < 80f) and non-finite translated pixel.
      actions.clear()
      assertThat(
          view.dispatchPointer(clickDown.copy(col = 10, row = 5, pixelX = 79f, pixelY = 84f)),
        )
        .isFalse()
      assertThat(
          view.dispatchPointer(
            clickDown.copy(col = 10, row = 5, pixelX = -Float.MAX_VALUE, pixelY = 84f),
          ),
        )
        .isFalse()
      assertThat(actions).isEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun dispatchPointer_dragReleasedOutsideSubViewport_cancelsWithoutClickAndRecovers() {
    val actions = mutableListOf<HostActionEvent>()
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          columns = 20,
          rows = 8,
          originCol = 10,
          originRow = 5,
          onHostAction = { actions.add(it) },
        )
    try {
      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()

      // Start press inside BoxLayout (global 12, 6), drag outside (global 2, 1).
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 6))
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, col = 2, row = 1))

      // Mismatched button UP does not cancel or complete the active LEFT gesture.
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(
              PointerKind.UP,
              col = 2,
              row = 1,
              button = MouseButton.RIGHT,
            ),
          ),
        )
        .isFalse()

      // Matching LEFT UP outside bounds converts to CANCEL -> zero HostActionEvents emitted!
      view.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1, button = MouseButton.LEFT),
      )
      assertThat(actions).isEmpty()

      // Subsequent normal click inside ClickArea works cleanly (gesture tracker was NOT left
      // stuck).
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 22, row = 5))
      assertThat(
          view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 22, row = 5)),
        )
        .isTrue()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(900, "clickAreaMeta"))
    } finally {
      view.close()
    }
  }

  @Test
  fun dispatchKey_focusAndActivation_emitsOrderedHostActionsToFlowAndCallback() = runTest {
    val callbackActions = mutableListOf<HostActionEvent>()
    val flowActions = mutableListOf<HostActionEvent>()
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          columns = 20,
          rows = 8,
          onHostAction = { callbackActions.add(it) },
        )
    val job =
      launch(start = CoroutineStart.UNDISPATCHED) {
        view.hostActions.collect { flowActions.add(it) }
      }
    try {
      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()

      // Negative control: pressing Enter before focusing emits zero events on Flow or callback.
      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isFalse()
      testScheduler.runCurrent()
      assertThat(flowActions).isEmpty()
      assertThat(callbackActions).isEmpty()

      // Tab focuses first box; Enter triggers 3 ordered HostActionEvents delivered FIFO to both.
      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
      testScheduler.runCurrent()

      val expected =
        listOf(
          HostActionEvent.IdAction(101, ""),
          HostActionEvent.IdAction(102, "metaPayload"),
          HostActionEvent.NamedAction("submitAction", 77),
        )
      assertThat(flowActions).containsExactlyElementsIn(expected).inOrder()
      assertThat(callbackActions).containsExactlyElementsIn(expected).inOrder()

      // Down moves focus to second box; Space activates action 201.
      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Down))).isTrue()
      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(' '.code)))).isTrue()
      testScheduler.runCurrent()
      assertThat(flowActions.last()).isEqualTo(HostActionEvent.IdAction(201, ""))
    } finally {
      job.cancel()
      view.close()
    }
  }
}
