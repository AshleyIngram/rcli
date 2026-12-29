package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class EmbeddedRemoteComposeViewTest {
  @Test
  fun embeddedViewport_invalidOriginDimsOverflowOrInlineOriginRow_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 10, rows = 4, originCol = -1)
    }
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 10, rows = 4, originRow = -1)
    }
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 0, rows = 4)
    }
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 10, rows = 0)
    }
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 10, rows = 4, originRow = 1, inlineMode = true)
    }
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 10, rows = 4, originCol = Int.MAX_VALUE - 5)
    }
    assertFailsWith<IllegalArgumentException> {
      EmbeddedViewport.of(columns = 10, rows = 4, originRow = Int.MAX_VALUE - 2)
    }

    // Positive boundary: inlineMode with positive originCol and originRow == 0 is valid.
    val validInline = EmbeddedViewport.of(columns = 12, rows = 3, originCol = 4, inlineMode = true)
    assertThat(validInline.columns).isEqualTo(12)
    assertThat(validInline.rows).isEqualTo(3)
    assertThat(validInline.originCol).isEqualTo(4)
    assertThat(validInline.originRow).isEqualTo(0)
    assertThat(validInline.inlineMode).isTrue()
  }

  @Test
  fun loadDocument_validThenMalformed_preservesPreviousDocumentReportAndDiffBaseline() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view = player.openEmbeddedView(columns = 20, rows = 4)
    try {
      assertThat(view.hasDocument).isFalse()
      assertThat(view.compatibilityReport).isNull()

      val report = view.loadDocument(encodeGreetingDocument("Original"))
      assertThat(view.hasDocument).isTrue()
      assertThat(view.compatibilityReport).isEqualTo(report)

      val firstWire = view.renderWire()
      assertThat(firstWire).contains("Original")
      assertThat(view.renderWire()).isEmpty()

      // Malformed loads must fail atomically without touching report, state, or diff baseline.
      assertFailsWith<IllegalArgumentException> { view.loadDocument(byteArrayOf()) }
      assertFailsWith<IllegalArgumentException> { view.loadDocument(byteArrayOf(0xFF.toByte())) }

      assertThat(view.hasDocument).isTrue()
      assertThat(view.compatibilityReport).isEqualTo(report)
      assertThat(view.renderWire()).isEmpty()
      assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("Original")
      assertThat(emitters.single().emitDiffCount).isEqualTo(3)
    } finally {
      view.close()
    }
  }

  @Test
  fun renderWire_initialUnchangedAndUpdatedFrames_emitsFullEmptyThenMinimalDelta() {
    val view =
      RcliPlayer.standard().openEmbeddedView(columns = 20, rows = 3, originCol = 5, originRow = 2)
    try {
      view.loadDocument(encodeGreetingDocument("Alpha"))

      val first = view.renderWire()
      assertThat(first).contains("\u001b[3;6H")
      assertThat(first).contains("Alpha")

      // Identical second render emits zero wire bytes.
      assertThat(view.renderWire()).isEmpty()

      // Updating a single variable emits a minimal diff targeting only the changed region.
      view.setVariable("title", "Alpho")
      val delta = view.renderWire()
      assertThat(delta).isNotEmpty()
      assertThat(delta).contains("o")
      assertThat(delta).contains("\u001b[3;10H")
      assertThat(delta).doesNotContain("Alph")
    } finally {
      view.close()
    }
  }

  @Test
  fun renderFrame_withoutWireEmission_doesNotAdvanceDiffBaselineAndSupportsSinglePaintEmit() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val clock = FakeTestClock(initialMillis = 1_000L)
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
        clock = clock,
      )
    val view = player.openEmbeddedView(columns = 20, rows = 3)
    try {
      view.loadDocument(encodeGreetingDocument("FrameOne"))

      // Pure renderFrame updates lastRenderResult but leaves wire baseline null.
      val firstResult = view.renderFrame()
      assertThat(view.lastRenderResult).isEqualTo(firstResult)
      assertThat(emitters.single().emitDiffCount).isEqualTo(0)

      // Single-paint emitDiff receives previous == null because renderFrame did not advance it.
      val firstWire = view.emitDiff(firstResult.frame)
      assertThat(firstWire).contains("FrameOne")
      assertThat(emitters.single().lastDiffPrevious).isNull()

      // Mutate variable, call renderFrame() ONLY, then emitDiff() -> still diffs against FrameOne.
      view.setVariable("title", "FrameTwo")
      val secondResult = view.renderFrame()
      assertThat(extractRowText(secondResult.frame.grid, row = 0).trimEnd()).isEqualTo("FrameTwo")
      val secondWire = view.emitDiff(secondResult.frame)
      assertThat(secondWire).contains("Two")
      assertThat(emitters.single().lastDiffPrevious).isSameInstanceAs(firstResult.frame)
    } finally {
      view.close()
    }
  }

  @Test
  fun renderFullWireAndInvalidateBaseline_afterInitialRender_forcesFullEmitAndResets() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view = player.openEmbeddedView(columns = 16, rows = 2)
    try {
      view.loadDocument(encodeGreetingDocument("Stable"))
      val initial = view.renderWire()
      assertThat(initial).contains("Stable")
      assertThat(view.renderWire()).isEmpty()

      val full = view.renderFullWire()
      assertThat(full).contains("Stable")
      assertThat(emitters.single().emitFullCount).isEqualTo(1)
      // renderFullWire updated the baseline, so an unchanged renderWire returns "".
      assertThat(view.renderWire()).isEmpty()

      // Explicit baseline invalidation forces next renderWire to emit full frame with null prev.
      view.invalidateDiffBaseline()
      val afterInvalidate = view.renderWire()
      assertThat(afterInvalidate).contains("Stable")
      assertThat(emitters.single().lastDiffPrevious).isNull()
    } finally {
      view.close()
    }
  }

  @Test
  fun emitDiff_failingEmitter_preservesPreviousDiffBaseline() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view = player.openEmbeddedView(columns = 16, rows = 2)
    try {
      view.loadDocument(encodeGreetingDocument("Before"))
      val firstFrame = view.renderFrame().frame
      view.emitDiff(firstFrame)

      view.setVariable("title", "Output")
      val secondFrame = view.renderFrame().frame
      emitters.single().failNextEmit = true
      assertFailsWith<IllegalStateException> { view.emitDiff(secondFrame) }

      // Retry must still diff against firstFrame because the failed emit did not advance baseline.
      val retryWire = view.emitDiff(secondFrame)
      assertThat(retryWire).contains("Output")
      assertThat(emitters.single().lastDiffPrevious).isSameInstanceAs(firstFrame)
      assertThat(view.emitDiff(secondFrame)).isEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun setViewport_movedOriginAndResize_offsetsCupInvalidatesBaselineAndClosesOldEmitter() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view = player.openEmbeddedView(columns = 16, rows = 2, originCol = 2, originRow = 1)
    try {
      view.loadDocument(encodeGreetingDocument("Moved"))
      val initialWire = view.renderWire()
      assertThat(initialWire).contains("\u001b[2;3H")
      assertThat(view.renderWire()).isEmpty()

      // Move origin without changing dimensions: must recreate emitter, close old, clear baseline.
      val movedViewport = EmbeddedViewport.of(columns = 16, rows = 2, originCol = 8, originRow = 4)
      view.setViewport(movedViewport)
      assertThat(view.viewport).isEqualTo(movedViewport)
      assertThat(emitters).hasSize(2)
      assertThat(emitters[0].closeCount).isEqualTo(1)
      assertThat(emitters[1].closeCount).isEqualTo(0)

      val movedWire = view.renderWire()
      assertThat(movedWire).contains("\u001b[5;9H")
      assertThat(emitters[1].lastDiffPrevious).isNull()

      // Resize preserves origin and custom cell metrics while closing previous emitter.
      view.resize(columns = 24, rows = 5)
      assertThat(view.viewport.columns).isEqualTo(24)
      assertThat(view.viewport.rows).isEqualTo(5)
      assertThat(view.viewport.originCol).isEqualTo(8)
      assertThat(view.viewport.originRow).isEqualTo(4)
      assertThat(emitters).hasSize(3)
      assertThat(emitters[1].closeCount).isEqualTo(1)
    } finally {
      view.close()
    }
  }

  @Test
  fun setViewport_identicalOrFailingFactory_preservesPreviousViewportEmitterAndBaseline() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    var failNextCreate = false
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            if (failNextCreate) {
              failNextCreate = false
              error("Simulated emitter factory failure")
            }
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val initialViewport = EmbeddedViewport.of(columns = 16, rows = 2, originCol = 1, originRow = 1)
    val view = player.openEmbeddedView(initialViewport)
    try {
      view.loadDocument(encodeGreetingDocument("Steady"))
      view.renderWire()
      assertThat(view.renderWire()).isEmpty()

      // Negative control 1: identical viewport is a pure no-op.
      view.setViewport(initialViewport.copy())
      assertThat(emitters).hasSize(1)
      assertThat(emitters.single().closeCount).isEqualTo(0)
      assertThat(view.renderWire()).isEmpty()

      // Negative control 2: failing factory leaves previous viewport, emitter, and baseline intact.
      failNextCreate = true
      assertFailsWith<IllegalStateException> {
        view.setViewport(EmbeddedViewport.of(columns = 20, rows = 4, originCol = 3, originRow = 2))
      }
      assertThat(view.viewport).isEqualTo(initialViewport)
      assertThat(emitters).hasSize(1)
      assertThat(emitters.single().closeCount).isEqualTo(0)
      assertThat(view.renderWire()).isEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun setViewport_inlineModeWithOriginCol_emitsZeroCupAcrossDiffsAndDocumentSwap() {
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(columns = 20, rows = 3, originCol = 4, originRow = 0, inlineMode = true)
    try {
      view.loadDocument(encodeGreetingDocument("InlineOne"))
      val firstWire = view.renderWire()
      assertThat(firstWire).contains("InlineOne")
      assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(firstWire)).isFalse()

      // Same-size document swap preserves baseline so inline mode diffs in place without extra
      // rows.
      view.loadDocument(encodeGreetingDocument("InlineTwo"))
      val swapDiff = view.renderWire()
      assertThat(swapDiff).contains("Two")
      assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(swapDiff)).isFalse()
      assertThat(swapDiff).doesNotContain("\r\n")
    } finally {
      view.close()
    }
  }

  @Test
  fun setVariableAndSetTheme_liveOverridesAndPolarity_updatesOutputAndRestoresBaseline() {
    val view = RcliPlayer.standard().openEmbeddedView(columns = 20, rows = 4)
    try {
      view.loadDocument(encodeGreetingDocument("BaseTitle"))
      assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("BaseTitle")

      view.setVariable("title", "CustomTitle")
      assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("CustomTitle")

      view.clearVariable("title")
      assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("BaseTitle")

      // Theme switching updates both themed text sections and ColorTheme colors.
      view.loadDocument(encodeThemedTextDocument())
      view.setTheme(TerminalTheme.LIGHT)
      assertThat(view.theme).isEqualTo(TerminalTheme.LIGHT)
      val lightFrame = view.renderFrame().frame
      assertThat(extractRowText(lightFrame.grid, row = 0).trimEnd()).isEqualTo("LIGHT")
      assertThat(lightFrame.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(LIGHT_THEME_ARGB))

      view.setTheme(TerminalTheme.DARK)
      assertThat(view.theme).isEqualTo(TerminalTheme.DARK)
      val darkFrame = view.renderFrame().frame
      assertThat(extractRowText(darkFrame.grid, row = 0).trimEnd()).isEqualTo("DARK")
      assertThat(darkFrame.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(DARK_THEME_ARGB))

      // Also verify dumpLayoutTree and snapshotState delegate cleanly.
      view.loadDocument(encodeInteractiveActionsDocument())
      view.renderFrame()
      assertThat(view.dumpLayoutTree()).contains("BoxLayout")
      assertThat(view.snapshotState()).isNotEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun close_idempotentAndPostCloseCalls_closesEmitterOnceAndThrowsIllegalState() = runTest {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val callbackActions = mutableListOf<HostActionEvent>()
    val flowActions = mutableListOf<HostActionEvent>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view =
      player.openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 20, rows = 8),
        onHostAction = { callbackActions.add(it) },
      )
    val job =
      launch(start = CoroutineStart.UNDISPATCHED) {
        view.hostActions.collect { flowActions.add(it) }
      }
    try {
      val docBytes = encodeInteractiveActionsDocument()
      view.loadDocument(docBytes)
      val frame = view.renderFrame().frame
      assertThat(view.isClosed).isFalse()

      // Idempotent double close invokes emitter.close() exactly once.
      view.close()
      view.close()
      assertThat(view.isClosed).isTrue()
      assertThat(view.lastRenderResult).isNull()
      assertThat(emitters.single().closeCount).isEqualTo(1)

      // Every operational method fails fast with IllegalStateException and emits zero actions.
      assertFailsWith<IllegalStateException> { view.loadDocument(docBytes) }
      assertFailsWith<IllegalStateException> {
        view.setViewport(EmbeddedViewport.of(columns = 10, rows = 4))
      }
      assertFailsWith<IllegalStateException> { view.resize(10, 4) }
      assertFailsWith<IllegalStateException> { view.setTheme(TerminalTheme.DARK) }
      assertFailsWith<IllegalStateException> { view.setVariable("title", "x") }
      assertFailsWith<IllegalStateException> { view.clearVariable("title") }
      assertFailsWith<IllegalStateException> {
        view.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))
      }
      assertFailsWith<IllegalStateException> {
        view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
      }
      assertFailsWith<IllegalStateException> { view.renderFrame() }
      assertFailsWith<IllegalStateException> { view.emitDiff(frame) }
      assertFailsWith<IllegalStateException> { view.emitFull(frame) }
      assertFailsWith<IllegalStateException> { view.renderWire() }
      assertFailsWith<IllegalStateException> { view.renderFullWire() }
      assertFailsWith<IllegalStateException> { view.invalidateDiffBaseline() }
      assertFailsWith<IllegalStateException> { view.dumpLayoutTree() }
      assertFailsWith<IllegalStateException> { view.snapshotState() }

      testScheduler.runCurrent()
      assertThat(flowActions).isEmpty()
      assertThat(callbackActions).isEmpty()
    } finally {
      job.cancel()
    }
  }

  @Test
  fun setViewport_activePointerDragAndThrowingCancel_cancelsGestureAndClosesOldEmitter() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val actions = mutableListOf<HostActionEvent>()
    var throwOnCancelAction = false
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view =
      player.openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 20, rows = 5),
        onHostAction = { event ->
          actions.add(event)
          if (throwOnCancelAction && event == HostActionEvent.IdAction(502, "")) {
            error("TouchCancel callback failure")
          }
        },
      )
    try {
      view.loadDocument(encodeTouchLifecycleDocument())
      view.renderFrame()

      // Normal active drag: setViewport cancels the gesture so subsequent UP does not click.
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
      assertThat(actions).containsExactly(HostActionEvent.IdAction(501, ""))

      view.setViewport(EmbeddedViewport.of(columns = 24, rows = 6))
      assertThat(actions)
        .containsExactly(HostActionEvent.IdAction(501, ""), HostActionEvent.IdAction(502, ""))
        .inOrder()
      assertThat(emitters).hasSize(2)
      assertThat(emitters[0].closeCount).isEqualTo(1)
      assertThat(emitters[1].closeCount).isEqualTo(0)
      assertThat(
          view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1)),
        )
        .isFalse()
      assertThat(actions).doesNotContain(HostActionEvent.IdAction(503, ""))

      // Throwing TouchCancel callback: previousEmitter must STILL be closed unconditionally.
      actions.clear()
      view.renderFrame()
      view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
      throwOnCancelAction = true
      val failure =
        assertFailsWith<IllegalStateException> {
          view.setViewport(EmbeddedViewport.of(columns = 18, rows = 4))
        }
      assertThat(failure.message).isEqualTo("TouchCancel callback failure")
      assertThat(emitters).hasSize(3)
      assertThat(emitters[1].closeCount).isEqualTo(1)
      assertThat(emitters[2].closeCount).isEqualTo(0)
      assertThat(view.viewport).isEqualTo(EmbeddedViewport.of(columns = 18, rows = 4))
    } finally {
      view.close()
    }
  }

  @Test
  fun setViewport_throwingProfilePaintContext_closesNewEmitterAndPreservesState() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val profile = FailingPaintContextProfile()
    val player =
      RcliPlayer.custom(
        profile = profile,
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val initialViewport = EmbeddedViewport.of(columns = 16, rows = 2, originCol = 2, originRow = 1)
    val view = player.openEmbeddedView(initialViewport)
    try {
      view.loadDocument(encodeGreetingDocument("Stable"))
      view.renderWire()
      assertThat(view.renderWire()).isEmpty()

      profile.failNextCreatePaintContext = true
      assertFailsWith<IllegalStateException> {
        view.setViewport(EmbeddedViewport.of(columns = 24, rows = 4, originCol = 0, originRow = 0))
      }

      // Uncommitted newEmitter must be closed; old viewport, emitter, and baseline remain intact.
      assertThat(emitters).hasSize(2)
      assertThat(emitters[0].closeCount).isEqualTo(0)
      assertThat(emitters[1].closeCount).isEqualTo(1)
      assertThat(view.viewport).isEqualTo(initialViewport)
      assertThat(view.renderWire()).isEmpty()
    } finally {
      view.close()
    }
  }

  @Test
  fun emitDiffAndEmitFull_mismatchedFrameDimensions_throwsIllegalArgumentAndPreservesBaseline() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )
    val view =
      player.openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 10, rows = 2, originCol = 2, inlineMode = true),
      )
    try {
      view.loadDocument(encodeGreetingDocument("Fit"))
      view.renderWire()
      assertThat(emitters.single().emitDiffCount).isEqualTo(1)

      val oversizeFrame = MutableTerminalSurface(columns = 20, rows = 5).buildFrame()
      val emptyFrame = TerminalFrame(CellGrid(columns = 0, rows = 0).snapshot())
      assertFailsWith<IllegalArgumentException> { view.emitDiff(oversizeFrame) }
      assertFailsWith<IllegalArgumentException> { view.emitFull(oversizeFrame) }
      assertFailsWith<IllegalArgumentException> { view.emitDiff(emptyFrame) }
      assertFailsWith<IllegalArgumentException> { view.emitFull(emptyFrame) }

      // Failed dimension checks must not invoke emitter or poison the active diff baseline.
      assertThat(emitters.single().emitDiffCount).isEqualTo(1)
      assertThat(emitters.single().emitFullCount).isEqualTo(0)
      assertThat(view.renderWire()).isEmpty()

      // Stale pre-resize frame must also be rejected after resize().
      val stalePreResizeFrame = view.renderFrame().frame
      view.resize(columns = 12, rows = 3)
      assertFailsWith<IllegalArgumentException> { view.emitDiff(stalePreResizeFrame) }
      assertFailsWith<IllegalArgumentException> { view.emitFull(stalePreResizeFrame) }
    } finally {
      view.close()
    }
  }

  @Test
  fun close_reentrantDuringRenderFrameAndLoadDocument_keepsClosedStateClean() {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { emitters.add(it) }
          },
      )

    // Case 1: re-entrant close() triggered by onHaptic during renderFrame().
    var viewDuringRender: EmbeddedRemoteComposeView? = null
    var closeOnPaint = false
    val renderCloseView =
      player.openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 16, rows = 2),
        onHaptic = {
          if (closeOnPaint) {
            viewDuringRender?.close()
          }
        },
      )
    viewDuringRender = renderCloseView
    renderCloseView.loadDocument(encodeHapticDocument(duringPaint = true))
    assertThat(renderCloseView.isClosed).isFalse()
    closeOnPaint = true
    renderCloseView.renderFrame()
    assertThat(renderCloseView.isClosed).isTrue()
    assertThat(renderCloseView.lastRenderResult).isNull()
    assertThat(renderCloseView.hasDocument).isFalse()
    assertThat(renderCloseView.compatibilityReport).isNull()
    assertThat(emitters[0].closeCount).isEqualTo(1)

    // Case 2: re-entrant close() triggered by onHaptic during loadDocument().
    var viewDuringLoad: EmbeddedRemoteComposeView? = null
    val loadCloseView =
      player.openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 16, rows = 2),
        onHaptic = { viewDuringLoad?.close() },
      )
    viewDuringLoad = loadCloseView
    loadCloseView.loadDocument(encodeHapticDocument(duringPaint = false))
    assertThat(loadCloseView.isClosed).isTrue()
    assertThat(loadCloseView.hasDocument).isFalse()
    assertThat(loadCloseView.compatibilityReport).isNull()
    assertThat(loadCloseView.lastRenderResult).isNull()
    assertThat(emitters[1].closeCount).isEqualTo(1)

    // Case 3: re-entrant loadDocument() during renderFrame() must not cache stale RenderResult.
    var viewDuringSwap: EmbeddedRemoteComposeView? = null
    var swapOnPaint = false
    val swapView =
      player.openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 16, rows = 2),
        onHaptic = {
          if (swapOnPaint) {
            swapOnPaint = false
            viewDuringSwap?.loadDocument(encodeGreetingDocument("Swapped"))
          }
        },
      )
    viewDuringSwap = swapView
    try {
      swapView.loadDocument(encodeHapticDocument(duringPaint = true))
      swapOnPaint = true
      swapView.renderFrame()
      assertThat(swapOnPaint).isFalse()
      assertThat(swapView.isClosed).isFalse()
      assertThat(swapView.hasDocument).isTrue()
      assertThat(swapView.lastRenderResult).isNull()
    } finally {
      swapView.close()
    }
  }
}
