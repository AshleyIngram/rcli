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

  @Test
  fun dispatchPointer_exactTopEdgePixelWithNonIntegerCellHeight_clicksCleanly() {
    val actions = mutableListOf<HostActionEvent>()
    val fullScreen =
      TerminalMetrics.fromTerminalSize(
        columns = 80,
        rows = 24,
        pixelWidth = 1000,
        pixelHeight = 500,
      )
    val viewport =
      EmbeddedViewport(
        metrics =
          TerminalMetrics(
            columns = 20,
            rows = 8,
            cellPixelWidth = fullScreen.cellPixelWidth,
            cellPixelHeight = fullScreen.cellPixelHeight,
          ),
        originCol = 8,
        originRow = 12,
      )
    val pointerAt: (PointerKind, Float) -> TerminalInputEvent.Pointer = { kind, pixelY ->
      TerminalInputEvent.Pointer(kind, col = 8, row = 12, pixelX = 100f, pixelY = pixelY)
    }
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(viewport = viewport, onHostAction = { actions.add(it) })
    try {
      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()

      val expectedActions =
        listOf(
          HostActionEvent.IdAction(101, ""),
          HostActionEvent.IdAction(102, "metaPayload"),
          HostActionEvent.NamedAction("submitAction", 77),
        )

      // Exact top-left pixel (8 * 12.5 = 100f, 12 * 500 / 24 = 250f) must translate to (0f, 0f).
      view.dispatchPointer(pointerAt(PointerKind.DOWN, 250f))
      assertThat(view.dispatchPointer(pointerAt(PointerKind.UP, 250f))).isTrue()
      assertThat(actions).containsExactlyElementsIn(expectedActions).inOrder()

      // Press 1px inside, release on exact top edge (250f): must click rather than cancel.
      actions.clear()
      view.dispatchPointer(pointerAt(PointerKind.DOWN, 251f))
      assertThat(view.dispatchPointer(pointerAt(PointerKind.UP, 250f))).isTrue()
      assertThat(actions).containsExactlyElementsIn(expectedActions).inOrder()

      // Negative control: pixel strictly above top edge (249.9f) is still rejected.
      actions.clear()
      assertThat(view.dispatchPointer(pointerAt(PointerKind.DOWN, 249.9f))).isFalse()
      assertThat(actions).isEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun dispatchPointer_nonFiniteCellCenterAndScrollDelta_keepsPointerStateSynchronized() {
    val actions = mutableListOf<HostActionEvent>()
    val wideCellViewport =
      EmbeddedViewport(
        metrics =
          TerminalMetrics(columns = 1, rows = 1, cellPixelWidth = 1e35f, cellPixelHeight = 16f),
      )
    val wideView =
      RcliPlayer.standard()
        .openEmbeddedView(viewport = wideCellViewport, onHostAction = { actions.add(it) })
    try {
      wideView.loadDocument(encodeTouchLifecycleDocument(boxWidth = 1e35f, boxHeight = 16f))
      wideView.renderFrame()

      // Non-finite cell-center UP must dispatch finite CANCEL(0, 0) so player resets cleanly.
      wideView.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0))
      wideView.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.UP, col = Int.MAX_VALUE, row = 0),
      )
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()

      // Non-finite cell-center CANCEL must also reset player cleanly (no stranded gesture).
      actions.clear()
      wideView.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0))
      wideView.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.CANCEL, col = Int.MAX_VALUE, row = 0),
      )
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()
      assertThat(
          wideView.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 0, row = 0),
          ),
        )
        .isFalse()
    } finally {
      wideView.close()
    }

    // Non-finite SCROLL delta: PointerGestureTracker rejects it without resetting, so the view
    // must keep pointerActive == true and allow a follow-up CANCEL to reset both cleanly.
    val tallCellViewport =
      EmbeddedViewport(
        metrics =
          TerminalMetrics(columns = 1, rows = 1, cellPixelWidth = 8f, cellPixelHeight = 1e30f),
      )
    actions.clear()
    val tallView =
      RcliPlayer.standard()
        .openEmbeddedView(viewport = tallCellViewport, onHostAction = { actions.add(it) })
    try {
      tallView.loadDocument(encodeTouchLifecycleDocument(boxWidth = 8f, boxHeight = 1e30f))
      tallView.renderFrame()

      tallView.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0))
      assertThat(
          tallView.dispatchPointer(
            TerminalInputEvent.Pointer(
              PointerKind.SCROLL,
              col = 0,
              row = 0,
              scrollDeltaY = Int.MAX_VALUE,
            ),
          ),
        )
        .isFalse()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(501, ""))

      // Subsequent CANCEL succeeds and fires TouchCancel (502), proving capture stayed in sync.
      assertThat(
          tallView.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 0, row = 0),
          ),
        )
        .isTrue()
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()
    } finally {
      tallView.close()
    }
  }

  @Test
  fun dispatchPointer_nonFiniteTranslatedPixelWhileActive_cancelsMatchingButtonAndIgnoresOther() {
    val actions = mutableListOf<HostActionEvent>()
    val viewport =
      EmbeddedViewport(
        metrics =
          TerminalMetrics(columns = 2, rows = 2, cellPixelWidth = 1e35f, cellPixelHeight = 16f),
        originCol = 1,
        originRow = 0,
      )
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(viewport = viewport, onHostAction = { actions.add(it) })
    try {
      view.loadDocument(encodeTouchLifecycleDocument(boxWidth = 2e35f, boxHeight = 32f))
      view.renderFrame()

      // Global pixelX = 1.5e35f with originPxX = 1e35f translates to localPxX = 0.5e35f (in
      // bounds).
      val inBoundsDown =
        TerminalInputEvent.Pointer(
          PointerKind.DOWN,
          col = 1,
          row = 0,
          button = MouseButton.LEFT,
          pixelX = 1.5e35f,
          pixelY = 8f,
        )
      // Global pixelX = -Float.MAX_VALUE minus originPxX = 1e35f overflows to -Infinity -> null.
      val nonFinitePixelUpRight =
        TerminalInputEvent.Pointer(
          PointerKind.UP,
          col = 0,
          row = 0,
          button = MouseButton.RIGHT,
          pixelX = -Float.MAX_VALUE,
          pixelY = 8f,
        )

      view.dispatchPointer(inBoundsDown)
      assertThat(actions).containsExactly(HostActionEvent.IdAction(501, ""))

      // Negative control: non-finite UP for non-active RIGHT button preserves active LEFT drag.
      assertThat(view.dispatchPointer(nonFinitePixelUpRight)).isFalse()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(501, ""))

      // Matching LEFT UP with non-finite pixel cancels without click (502, not 503).
      assertThat(view.dispatchPointer(nonFinitePixelUpRight.copy(button = MouseButton.LEFT)))
        .isTrue()
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()

      // Recovery: subsequent normal tap clicks cleanly, then non-finite CANCEL cancels an active
      // drag.
      actions.clear()
      view.dispatchPointer(inBoundsDown)
      assertThat(view.dispatchPointer(inBoundsDown.copy(kind = PointerKind.UP))).isTrue()
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(503, ""))
        .inOrder()

      actions.clear()
      view.dispatchPointer(inBoundsDown)
      assertThat(
          view.dispatchPointer(
            nonFinitePixelUpRight.copy(kind = PointerKind.CANCEL, button = MouseButton.NONE),
          ),
        )
        .isTrue()
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()
    } finally {
      view.close()
    }
  }

  @Test
  fun dispatchPointer_inBoundsScrollAndCancel_cancelsActiveGestureWithNegativeControls() {
    val actions = mutableListOf<HostActionEvent>()
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 8),
          onHostAction = { actions.add(it) },
        )
    try {
      view.loadDocument(encodeTouchLifecycleDocument())
      view.renderFrame()

      // Negative control: CANCEL with no active gesture returns false and emits zero actions.
      assertThat(
          view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 1, row = 1)),
        )
        .isFalse()
      assertThat(actions).isEmpty()

      // Negative control: in-bounds SCROLL with scrollDeltaY == 0 preserves active drag so UP
      // clicks.
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = 0),
          ),
        )
        .isFalse()
      assertThat(view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1)))
        .isTrue()
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(503, ""))
        .inOrder()

      // In-bounds SCROLL with non-zero delta cancels active drag (502) and runs a synthetic scroll
      // touchDown (501) without clicking (503); subsequent UP returns false.
      actions.clear()
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
      view.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = 1),
      )
      assertThat(actions)
        .containsExactly(
          HostActionEvent.IdAction(501, ""),
          HostActionEvent.IdAction(502, ""),
          HostActionEvent.IdAction(501, ""),
        )
        .inOrder()
      assertThat(view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1)))
        .isFalse()

      // In-bounds CANCEL on active drag cancels cleanly and prevents subsequent UP from clicking.
      actions.clear()
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
      assertThat(
          view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 1, row = 1)),
        )
        .isTrue()
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()
      assertThat(view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1)))
        .isFalse()
    } finally {
      view.close()
    }
  }
}
