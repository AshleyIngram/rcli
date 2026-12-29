package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class EmbeddedRemoteComposeViewEdgeCasesTest {
  @Test
  fun dispatchPointer_adjacentStackedSubViewportsAtExactRowBoundary_avoidsDoubleHit() {
    val player = RcliPlayer.standard()
    val full = TerminalMetrics.fromTerminalSize(80, 24, pixelWidth = 1000, pixelHeight = 500)
    val vpTop =
      EmbeddedViewport(
        TerminalMetrics(20, 5, full.cellPixelWidth, full.cellPixelHeight),
        originCol = 0,
        originRow = 1,
      )
    val vpBottom =
      EmbeddedViewport(
        TerminalMetrics(20, 6, full.cellPixelWidth, full.cellPixelHeight),
        originCol = 0,
        originRow = 6,
      )
    val topActions = mutableListOf<HostActionEvent>()
    val bottomActions = mutableListOf<HostActionEvent>()
    val topView = openTouchLifecycleView(player, vpTop, topActions)
    val bottomView = openTouchLifecycleView(player, vpBottom, bottomActions)
    try {
      // Exact shared boundary pixelY = 125f (row 6): bottomView accepts, topView rejects.
      val seamDown = TerminalInputEvent.Pointer(PointerKind.DOWN, 0, 6, pixelX = 1f, pixelY = 125f)
      assertThat(topView.dispatchPointer(seamDown)).isFalse()
      assertThat(topView.dispatchPointer(seamDown.copy(kind = PointerKind.UP))).isFalse()
      assertThat(topActions).isEmpty()
      assertThat(bottomView.dispatchPointer(seamDown)).isTrue()
      assertThat(bottomView.dispatchPointer(seamDown.copy(kind = PointerKind.UP))).isTrue()
      assertThat(bottomActions).containsExactlyElementsIn(EXPECTED_CLICK_ACTIONS).inOrder()

      // Negative control just above shared boundary (124.99f): topView accepts, bottomView rejects.
      bottomActions.clear()
      val aboveDown = seamDown.copy(row = 5, pixelY = 124.99f)
      assertThat(topView.dispatchPointer(aboveDown)).isTrue()
      assertThat(topView.dispatchPointer(aboveDown.copy(kind = PointerKind.UP))).isTrue()
      assertThat(topActions).containsExactlyElementsIn(EXPECTED_CLICK_ACTIONS).inOrder()
      assertThat(bottomView.dispatchPointer(aboveDown)).isFalse()
      assertThat(bottomActions).isEmpty()
    } finally {
      topView.close()
      bottomView.close()
    }
  }

  @Test
  fun dispatchPointer_adjacentSideBySideSubViewportsAtExactColBoundary_avoidsDeadPixelGap() {
    val player = RcliPlayer.standard()
    val full = TerminalMetrics.fromTerminalSize(100, 29, pixelWidth = 1920, pixelHeight = 1080)
    val vpLeft =
      EmbeddedViewport(
        TerminalMetrics(5, 4, full.cellPixelWidth, full.cellPixelHeight),
        originCol = 20,
        originRow = 0,
      )
    val vpRight =
      EmbeddedViewport(
        TerminalMetrics(4, 4, full.cellPixelWidth, full.cellPixelHeight),
        originCol = 25,
        originRow = 0,
      )
    val leftActions = mutableListOf<HostActionEvent>()
    val rightActions = mutableListOf<HostActionEvent>()
    val leftView = openTouchLifecycleView(player, vpLeft, leftActions)
    val rightView = openTouchLifecycleView(player, vpRight, rightActions)
    try {
      // Exact integer pixelX = 480f (< colToPx(25) = 480.00003f): leftView accepts, right rejects.
      val seamDown = TerminalInputEvent.Pointer(PointerKind.DOWN, 25, 0, pixelX = 480f, pixelY = 1f)
      assertThat(leftView.dispatchPointer(seamDown)).isTrue()
      assertThat(leftView.dispatchPointer(seamDown.copy(kind = PointerKind.UP))).isTrue()
      assertThat(leftActions).containsExactlyElementsIn(EXPECTED_CLICK_ACTIONS).inOrder()
      assertThat(rightView.dispatchPointer(seamDown)).isFalse()
      assertThat(rightView.dispatchPointer(seamDown.copy(kind = PointerKind.UP))).isFalse()
      assertThat(rightActions).isEmpty()

      // Negative control past boundary (481f): rightView accepts, leftView rejects.
      leftActions.clear()
      val rightDown = seamDown.copy(pixelX = 481f)
      assertThat(leftView.dispatchPointer(rightDown)).isFalse()
      assertThat(leftActions).isEmpty()
      assertThat(rightView.dispatchPointer(rightDown)).isTrue()
      assertThat(rightView.dispatchPointer(rightDown.copy(kind = PointerKind.UP))).isTrue()
      assertThat(rightActions).containsExactlyElementsIn(EXPECTED_CLICK_ACTIONS).inOrder()
    } finally {
      leftView.close()
      rightView.close()
    }
  }

  @Test
  fun dispatchPointer_overlappingDownTouchCancelReentrancy_preventsDesyncAndStaleTouchDown() {
    // Case A: TouchCancel re-entrantly calls setViewport().
    runOverlappingDownCancelProbe(
      onCancel = { view ->
        view.setViewport(EmbeddedViewport.of(20, 8, originCol = 2, originRow = 1))
      },
      verifyAfter = { view ->
        assertThat(
            view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 3, row = 2)),
          )
          .isFalse()
        assertThat(
            view.dispatchPointer(
              TerminalInputEvent.Pointer(
                PointerKind.UP,
                col = 3,
                row = 2,
                button = MouseButton.RIGHT,
              ),
            ),
          )
          .isFalse()
      },
    )

    // Case B: TouchCancel re-entrantly calls loadDocument().
    runOverlappingDownCancelProbe(
      onCancel = { view -> view.loadDocument(encodeGreetingDocument("Replaced")) },
      verifyAfter = { view ->
        assertThat(
            view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 1, row = 1)),
          )
          .isFalse()
        assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
          .isEqualTo("Replaced")
      },
    )

    // Case C: TouchCancel re-entrantly calls close().
    runOverlappingDownCancelProbe(
      onCancel = { view -> view.close() },
      verifyAfter = { view -> assertThat(view.isClosed).isTrue() },
    )
  }

  @Test
  fun setViewport_reentrantCloseInsideEmitterFactory_throwsIllegalStateClosesNewEmitterOnce() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    var viewRef: EmbeddedRemoteComposeView? = null
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            if (emitters.isNotEmpty()) {
              viewRef?.close()
            }
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val initialViewport = EmbeddedViewport.of(columns = 10, rows = 4)
    val view = player.openEmbeddedView(initialViewport)
    viewRef = view

    assertFailsWith<IllegalStateException> {
      view.setViewport(EmbeddedViewport.of(columns = 12, rows = 4))
    }

    assertThat(view.isClosed).isTrue()
    assertThat(view.viewport).isEqualTo(initialViewport)
    assertThat(emitters).hasSize(2)
    assertThat(emitters[0].closeCount).isEqualTo(1)
    assertThat(emitters[1].closeCount).isEqualTo(1)
  }

  @Test
  fun loadDocument_reentrantResizeInsideOnHaptic_reconcilesPlayerViewportForSubsequentRender() {
    // Case 1: initial load triggers resize(20, 5) from onHaptic.
    runReentrantResizeLoadProbe(
      preloadDocument = false,
      targetCols = 20,
      targetRows = 5,
    )

    // Case 2: replacing an already-loaded document triggers resize(18, 4) from onHaptic.
    runReentrantResizeLoadProbe(
      preloadDocument = true,
      targetCols = 18,
      targetRows = 4,
    )
  }

  @Test
  fun emitDiffAndEmitFull_reentrantResizeInvalidateOrClose_preservesClearedBaseline() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )

    // Case 1: re-entrant resize() inside emitDiff must not pass stale 10x2 frame to 20x5 emitter.
    val resizeView = player.openEmbeddedView(columns = 10, rows = 2)
    try {
      resizeView.loadDocument(encodeGreetingDocument("Grow"))
      emitters.last().onEmitDiff = {
        emitters.last().onEmitDiff = null
        resizeView.resize(columns = 20, rows = 5)
      }
      resizeView.renderWire()
      assertThat(emitters).hasSize(2)
      resizeView.renderWire()
      assertThat(emitters[1].lastDiffPrevious).isNull()
    } finally {
      resizeView.close()
    }

    // Case 2: re-entrant invalidateDiffBaseline() inside emitDiff and emitFull preserves null.
    val invView = player.openEmbeddedView(columns = 16, rows = 2)
    try {
      val invEmitter = emitters.last()
      invView.loadDocument(encodeGreetingDocument("Reset"))
      invEmitter.onEmitDiff = {
        invEmitter.onEmitDiff = null
        invView.invalidateDiffBaseline()
      }
      invView.renderWire()
      invView.renderWire()
      assertThat(invEmitter.lastDiffPrevious).isNull()

      invEmitter.onEmitFull = {
        invEmitter.onEmitFull = null
        invView.invalidateDiffBaseline()
      }
      invView.renderFullWire()
      invView.renderWire()
      assertThat(invEmitter.lastDiffPrevious).isNull()
    } finally {
      invView.close()
    }

    // Case 3: re-entrant close() inside emitDiff and emitFull closes cleanly and rejects reuse.
    val closeDiffView = player.openEmbeddedView(columns = 12, rows = 2)
    val closeDiffEmitter = emitters.last()
    closeDiffView.loadDocument(encodeGreetingDocument("Bye"))
    val diffFrame = closeDiffView.renderFrame().frame
    closeDiffEmitter.onEmitDiff = { closeDiffView.close() }
    closeDiffView.emitDiff(diffFrame)
    assertThat(closeDiffView.isClosed).isTrue()
    assertThat(closeDiffEmitter.closeCount).isEqualTo(1)
    assertFailsWith<IllegalStateException> { closeDiffView.emitDiff(diffFrame) }

    val closeFullView = player.openEmbeddedView(columns = 12, rows = 2)
    val closeFullEmitter = emitters.last()
    closeFullView.loadDocument(encodeGreetingDocument("ByeFull"))
    val fullFrame = closeFullView.renderFrame().frame
    closeFullEmitter.onEmitFull = { closeFullView.close() }
    closeFullView.emitFull(fullFrame)
    assertThat(closeFullView.isClosed).isTrue()
    assertThat(closeFullEmitter.closeCount).isEqualTo(1)
    assertFailsWith<IllegalStateException> { closeFullView.emitFull(fullFrame) }
  }

  @Test
  fun setViewport_throwingPaintContextAndRollbackClose_propagatesPrimaryWithSuppressedClose() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val profile = FailingPaintContextProfile()
    val player =
      RcliPlayer.custom(
        profile = profile,
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitter ->
              if (emitters.isNotEmpty()) {
                emitter.failOnClose = true
              }
              emitters.add(emitter)
            }
          },
      )
    val initialViewport = EmbeddedViewport.of(columns = 16, rows = 2, originCol = 1, originRow = 1)
    val view = player.openEmbeddedView(initialViewport)
    try {
      view.loadDocument(encodeGreetingDocument("Keep"))
      view.renderWire()
      assertThat(view.renderWire()).isEmpty()

      profile.failNextCreatePaintContext = true
      val primary =
        assertFailsWith<IllegalStateException> {
          view.setViewport(EmbeddedViewport.of(columns = 24, rows = 8))
        }
      assertThat(primary.message).isEqualTo("Simulated createPaintContext failure")
      assertThat(primary.suppressed.map { it.message }).containsExactly("Simulated close failure")

      assertThat(emitters).hasSize(2)
      assertThat(emitters[0].closeCount).isEqualTo(0)
      assertThat(emitters[1].closeCount).isEqualTo(1)
      assertThat(view.viewport).isEqualTo(initialViewport)
      assertThat(view.renderWire()).isEmpty()
    } finally {
      view.close()
    }
  }

  private fun openTouchLifecycleView(
    player: RcliPlayer,
    viewport: EmbeddedViewport,
    actions: MutableList<HostActionEvent>,
  ): EmbeddedRemoteComposeView =
    player.openEmbeddedView(viewport, onHostAction = { actions.add(it) }).apply {
      loadDocument(
        encodeTouchLifecycleDocument(
          boxWidth = viewport.metrics.viewportPixelWidth,
          boxHeight = viewport.metrics.viewportPixelHeight,
        ),
      )
      renderFrame()
    }

  private fun runOverlappingDownCancelProbe(
    onCancel: (EmbeddedRemoteComposeView) -> Unit,
    verifyAfter: (EmbeddedRemoteComposeView) -> Unit,
  ) {
    val actions = mutableListOf<HostActionEvent>()
    var viewRef: EmbeddedRemoteComposeView? = null
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 8),
          onHostAction = { event ->
            actions.add(event)
            if (event == HostActionEvent.IdAction(502, "")) {
              viewRef?.let(onCancel)
            }
          },
        )
    viewRef = view
    try {
      view.loadDocument(encodeTouchLifecycleDocument())
      view.renderFrame()
      val leftDown =
        TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.LEFT)
      val rightDown =
        TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.RIGHT)
      view.dispatchPointer(leftDown)
      assertThat(view.dispatchPointer(rightDown)).isFalse()
      assertThat(actions).containsExactlyElementsIn(EXPECTED_CANCEL_ACTIONS).inOrder()
      verifyAfter(view)
    } finally {
      view.close()
    }
  }

  private fun runReentrantResizeLoadProbe(
    preloadDocument: Boolean,
    targetCols: Int,
    targetRows: Int,
  ) {
    var viewRef: EmbeddedRemoteComposeView? = null
    var resized = false
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 10, rows = 2),
          onHaptic = {
            if (!resized) {
              resized = true
              viewRef?.resize(columns = targetCols, rows = targetRows)
            }
          },
        )
    viewRef = view
    try {
      if (preloadDocument) {
        view.loadDocument(encodeGreetingDocument("Initial"))
        assertThat(view.renderWire()).contains("Initial")
      }
      view.loadDocument(encodeHapticDocument(duringPaint = false))
      assertThat(resized).isTrue()
      assertThat(view.viewport)
        .isEqualTo(EmbeddedViewport.of(columns = targetCols, rows = targetRows))
      assertThat(view.renderWire()).isNotEmpty()
      val rendered = view.renderFrame()
      assertThat(rendered.frame.grid.columns).isEqualTo(targetCols)
      assertThat(rendered.frame.grid.rows).isEqualTo(targetRows)
    } finally {
      view.close()
    }
  }

  private companion object {
    private val EXPECTED_CLICK_ACTIONS: List<HostActionEvent> =
      listOf(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(503, ""))
    private val EXPECTED_CANCEL_ACTIONS: List<HostActionEvent> =
      listOf(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
  }
}
