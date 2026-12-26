package codes.ingram.rcli.lib

import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.ScrollModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class EmbeddedRemoteComposeViewRollbackAndVariableTest {
  @Test
  fun setViewport_originOrInlineModeChange_skipsCreatePaintContextAndUpdatesEmitter() {
    val profile = FailingPaintContextProfile()
    var createPaintContextCalls = 0
    val view =
      RcliPlayer.custom(
          profile = profile,
          emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
        )
        .openEmbeddedView(EmbeddedViewport.of(columns = 12, rows = 4, originCol = 0, originRow = 0))
    try {
      view.loadDocument(encodeGreetingDocument("OriginMove"))
      profile.onCreatePaintContext = { createPaintContextCalls += 1 }

      // Pure origin move preserves TerminalMetrics and skips player.setViewport /
      // createPaintContext.
      val shifted = EmbeddedViewport.of(columns = 12, rows = 4, originCol = 5, originRow = 2)
      view.setViewport(shifted)
      assertThat(createPaintContextCalls).isEqualTo(0)
      assertThat(view.viewport).isEqualTo(shifted)
      val shiftedWire = view.renderWire()
      assertThat(shiftedWire).contains("\u001b[3;6H")
      assertThat(shiftedWire).contains("OriginMove")

      // Pure inlineMode toggle also preserves TerminalMetrics and skips createPaintContext.
      val inline =
        EmbeddedViewport.of(columns = 12, rows = 4, originCol = 0, originRow = 0, inlineMode = true)
      view.setViewport(inline)
      assertThat(createPaintContextCalls).isEqualTo(0)
      assertThat(view.viewport).isEqualTo(inline)
      val inlineWire = view.renderWire()
      assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(inlineWire)).isFalse()
      assertThat(inlineWire).contains("OriginMove")

      // Negative control: changing dimensions DOES recreate PaintContext via player.setViewport.
      val resized =
        EmbeddedViewport.of(columns = 16, rows = 4, originCol = 0, originRow = 0, inlineMode = true)
      view.setViewport(resized)
      assertThat(createPaintContextCalls).isEqualTo(1)
      assertThat(view.renderFrame().frame.grid.columns).isEqualTo(16)
    } finally {
      profile.onCreatePaintContext = null
      view.close()
    }
  }

  @Test
  fun setViewport_reentrantSameMetricsLoadBeforeFailureOrCap_rollsBackAndRendersLoadedDoc() {
    val vp1 = EmbeddedViewport.of(columns = 10, rows = 4)
    val vp2 = EmbeddedViewport.of(columns = 20, rows = 6)
    val vp2Shifted = EmbeddedViewport.of(columns = 20, rows = 6, originCol = 5, originRow = 0)

    // Case 1: Attempt 1 commits setViewport(vp2) + loadDocument(Doc2Reent), Attempt 2 throws.
    runSameMetricsSetViewportFailureCase(
      vp1 = vp1,
      targetViewport = vp2,
      reentrantViewport = vp2,
      docTitle = "Doc2Reent",
      exceedCap = false,
      expectedWireFragment = "Doc2Reent",
    )

    // Case 2: Attempt 1 commits setViewport(vp2Shifted) + loadDocument(Doc2Shift), Attempt 2
    // throws.
    runSameMetricsSetViewportFailureCase(
      vp1 = vp1,
      targetViewport = vp2,
      reentrantViewport = vp2Shifted,
      docTitle = "Doc2Shift",
      exceedCap = false,
      expectedWireFragment = "\u001b[1;6H",
    )

    // Case 3: Attempt 1 commits setViewport(vp2), repeated loads exceed MAX_REENTRANT_RETRIES cap.
    runSameMetricsSetViewportFailureCase(
      vp1 = vp1,
      targetViewport = vp2,
      reentrantViewport = vp2,
      docTitle = "DocCap",
      exceedCap = true,
      expectedWireFragment = "DocCap9",
    )
  }

  @Test
  fun loadDocument_reconciliationRetryFailureOrCap_rollsBackAndRendersInnerDoc() {
    // Case 1: Retry 1 loads InnerRecon, Retry 2 throws -> rollback rebinds InnerRecon at 20x5.
    runLoadReconciliationRollbackCase(exceedCap = false, expectedRow0 = "InnerRecon")

    // Case 2: Re-entrant loads hit retry cap -> rollback rebinds last InnerCap doc at 20x5.
    runLoadReconciliationRollbackCase(exceedCap = true, expectedRow0 = "InnerCap8")

    // Negative control: normal onHaptic resize without re-entrant load renders OuterDoc at 20x5.
    var viewRef: EmbeddedRemoteComposeView? = null
    var resized = false
    val controlView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 10, rows = 4),
          onHaptic = {
            if (!resized) {
              resized = true
              viewRef?.resize(columns = 20, rows = 5)
            }
          },
        )
    viewRef = controlView
    try {
      controlView.loadDocument(encodeHapticGreetingDocument(initialTitle = "OuterDoc"))
      val rendered = controlView.renderFrame()
      assertThat(rendered.frame.grid.columns).isEqualTo(20)
      assertThat(rendered.frame.grid.rows).isEqualTo(5)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("OuterDoc")
    } finally {
      controlView.close()
    }
  }

  @Test
  fun loadDocument_baselinelessVariablesMutatedInCallbacks_neverPoisonsUnappliedChannels() {
    val baselinelessDoc = encodeBaselinelessHapticVariablesDocument(includeStringBaseline = false)

    // Case 1: Transient set (all 5 types) + clear inside onHaptic leaves all channels absent.
    var transientRef: EmbeddedRemoteComposeView? = null
    val transientView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 2),
          onHaptic = {
            transientRef?.setVariable("hostVal", "POISON")
            transientRef?.setVariable("hostVal", 999)
            transientRef?.setVariable("hostVal", 3.25f)
            transientRef?.setVariable("hostVal", TerminalColor.Rgb(0xFFFF0000.toInt()))
            transientRef?.setVariable("hostVal", 123456L)
            transientRef?.clearVariable("hostVal")
          },
        )
    transientRef = transientView
    try {
      transientView.loadDocument(baselinelessDoc)
      assertThat(extractRowText(transientView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEmpty()
      val state = transientView.snapshotState()
      for (id in listOf(42, 43, 44, 45, 47)) {
        assertThat(state).doesNotContainKey(id)
      }
    } finally {
      transientView.close()
    }

    // Case 2: Cross-type String -> Int inside onHaptic never poisons baseline-less STRING channel.
    var crossRef: EmbeddedRemoteComposeView? = null
    val crossView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 2),
          onHaptic = {
            crossRef?.setVariable("hostVal", "POISON_STR")
            crossRef?.setVariable("hostVal", 42)
          },
        )
    crossRef = crossView
    try {
      crossView.loadDocument(baselinelessDoc)
      assertThat(extractRowText(crossView.renderFrame().frame.grid, row = 0).trimEnd()).isEmpty()
      val state = crossView.snapshotState()
      assertThat(state).doesNotContainKey(42)
      assertThat(state[43]).isEqualTo(42)
    } finally {
      crossView.close()
    }

    // Case 3: Pre-load String + onHaptic Int + clear restores STRING baseline, leaves INT clean.
    runPreloadCrossTypeAndBitmapLoaderChecks()
  }

  private fun runPreloadCrossTypeAndBitmapLoaderChecks() {
    val hybridDoc = encodeBaselinelessHapticVariablesDocument(includeStringBaseline = true)
    var hybridRef: EmbeddedRemoteComposeView? = null
    val hybridView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 2),
          onHaptic = {
            hybridRef?.setVariable("hostVal", 777)
            hybridRef?.clearVariable("hostVal")
          },
        )
    hybridRef = hybridView
    try {
      hybridView.setVariable("hostVal", "PreApplied")
      hybridView.loadDocument(hybridDoc)
      assertThat(extractRowText(hybridView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("BaselineText")
      assertThat(hybridView.snapshotState()).doesNotContainKey(43)
    } finally {
      hybridView.close()
    }

    // Case 4 (bitmapLoader callback): transient set+clear does not poison; pre-load clear restores.
    val bitmapVarDoc = encodeBaselinelessBitmapVariablesDocument(includeStringBaseline = true)
    var bmpRef: EmbeddedRemoteComposeView? = null
    var bmpMode = 0
    val bmpView =
      RcliPlayer.standard(
          bitmapLoader =
            BitmapLoader { encoding, type, width, height, data ->
              if (bmpMode == 1) {
                bmpRef?.setVariable("hostVal", 888)
                bmpRef?.clearVariable("hostVal")
              } else if (bmpMode == 2) {
                bmpRef?.setVariable("hostVal", "FromBitmapLoader")
              }
              DefaultBitmapLoader.decode(encoding, type, width, height, data)
            },
        )
        .openEmbeddedView(viewport = EmbeddedViewport.of(columns = 20, rows = 2))
    bmpRef = bmpView
    try {
      bmpMode = 1
      bmpView.setVariable("hostVal", "PreBmp")
      bmpView.loadDocument(bitmapVarDoc)
      assertThat(extractRowText(bmpView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("BmpBaseline")
      assertThat(bmpView.snapshotState()).doesNotContainKey(43)

      // Negative control: active variable set inside bitmapLoader IS applied onto loaded doc.
      bmpMode = 2
      bmpView.loadDocument(bitmapVarDoc)
      assertThat(extractRowText(bmpView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("FromBitmapLoader")
    } finally {
      bmpView.close()
    }
  }

  @Test
  fun loadDocument_oldDocCallbacksDuringCreatePaintContext_doNotPrematurelyLatchVariables() {
    // Case 1: TouchCancel during createPaintContext clears pre-load String on baseline-less doc.
    runTouchCancelDuringCreatePaintContextClearCase()

    // Case 2: TouchCancel replaces INT with String during createPaintContext; new-doc onHaptic
    // clears -> restores BaselineText without poisoning baseline-less INT channel 43.
    runTouchCancelReplaceThenNewDocClearCase()

    // Case 3: Old-doc paint-time onHaptic sets override during createPaintContext with no pre-load
    // overrides; new-doc onHaptic clears -> BaselineText restored (stale override not stuck).
    runOldDocPaintHapticSetsStaleOverrideThenNewDocClearsCase()

    // Case 4: Nested resize (depth 1->2->1) + old-doc renderFrame onHaptic inside
    // createPaintContext must not prematurely latch, plus positive negative-control override.
    runNestedResizeAndOldDocHapticInCreatePaintContextCase()
  }

  @Test
  fun loadDocument_reconciliationRetry1Throws_recoversOnRenderResizeAndOriginMove() {
    // Case A: renderFrame(), renderWire(), and renderFullWire() self-heal cleanly to 20x5.
    withDesyncedRetry1View { view, _ ->
      val rendered = view.renderFrame()
      assertThat(rendered.frame.grid.columns).isEqualTo(20)
      assertThat(rendered.frame.grid.rows).isEqualTo(5)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("OuterDoc")
      assertThat(view.renderWire()).contains("OuterDoc")
      assertThat(view.renderFullWire()).contains("OuterDoc")
    }

    // Case B: resize(20, 5) reconciles instead of no-oping; subsequent resize(20, 5) is a no-op.
    withDesyncedRetry1View { view, profile ->
      var paintContextCalls = 0
      profile.onCreatePaintContext = { paintContextCalls += 1 }
      view.resize(columns = 20, rows = 5)
      assertThat(paintContextCalls).isEqualTo(1)
      // Negative control: already synced resize(20, 5) and renderFrame() skip createPaintContext.
      view.resize(columns = 20, rows = 5)
      val rendered = view.renderFrame()
      assertThat(paintContextCalls).isEqualTo(1)
      assertThat(rendered.frame.grid.columns).isEqualTo(20)
      assertThat(rendered.frame.grid.rows).isEqualTo(5)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("OuterDoc")
      assertThat(view.renderWire()).contains("OuterDoc")
    }

    // Case C: same-metrics origin move heals instead of taking same-metrics fast path.
    withDesyncedRetry1View { view, profile ->
      var paintContextCalls = 0
      profile.onCreatePaintContext = { paintContextCalls += 1 }
      val shifted = EmbeddedViewport.of(columns = 20, rows = 5, originCol = 4, originRow = 0)
      view.setViewport(shifted)
      assertThat(paintContextCalls).isEqualTo(1)
      val rendered = view.renderFrame()
      assertThat(rendered.frame.grid.columns).isEqualTo(20)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("OuterDoc")
      val wire = view.renderWire()
      assertThat(wire).contains("\u001b[1;5H")
      assertThat(wire).contains("OuterDoc")
      // Negative control: once synced, subsequent origin move DOES skip createPaintContext.
      view.setViewport(EmbeddedViewport.of(columns = 20, rows = 5, originCol = 6, originRow = 0))
      assertThat(paintContextCalls).isEqualTo(1)
    }

    // Case D (negative control): while fault persists, renderFrame/resize/origin-move still throw
    // without corrupting viewport or sync tracking, then self-heal once the fault clears.
    runPersistentFaultAfterRetry1NegativeControlCase()
  }

  @Test
  fun dispatchPointer_failedRollbackDesync_reconcilesBeforeCellClickAndKeyDispatch() {
    val docB = encodeTwoButtonRowDocument()
    // Probe 5A: cell-only click after failed rollback reconciles to vp1 (8x16) -> hits button 101
    // (x=28px in [0, 40)), NOT stale vp2 (16x32) button 102 (x=56px in [40, 80)).
    withFailedRollbackDesyncedView(docB) { view, profile, actions, vp1, _ ->
      val observedMetrics = mutableListOf<TerminalMetrics>()
      profile.onCreatePaintContext = { observedMetrics += it }

      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(
              PointerKind.DOWN,
              col = 3,
              row = 1,
              button = MouseButton.LEFT,
            ),
          ),
        )
        .isTrue()
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.UP, col = 3, row = 1, button = MouseButton.LEFT),
          ),
        )
        .isTrue()
      assertThat(observedMetrics).containsExactly(vp1.metrics)
      assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))

      // Negative control: synced cell-only click incurs zero extra createPaintContext calls.
      actions.clear()
      observedMetrics.clear()
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(
              PointerKind.DOWN,
              col = 3,
              row = 1,
              button = MouseButton.LEFT,
            ),
          ),
        )
        .isTrue()
      assertThat(
          view.dispatchPointer(
            TerminalInputEvent.Pointer(PointerKind.UP, col = 3, row = 1, button = MouseButton.LEFT),
          ),
        )
        .isTrue()
      assertThat(observedMetrics).isEmpty()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))
    }

    // dispatchKey also reconciles once when desynced and is a zero-allocation no-op when synced.
    withFailedRollbackDesyncedView(docB) { view, profile, actions, vp1, _ ->
      val observedMetrics = mutableListOf<TerminalMetrics>()
      profile.onCreatePaintContext = { observedMetrics += it }

      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
      assertThat(view.dispatchKey(TerminalInputEvent.Key(KeyCode.Enter))).isTrue()
      assertThat(observedMetrics).containsExactly(vp1.metrics)
      assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))
    }

    // Re-entrant close() during dispatchPointer reconciliation throws IllegalStateException.
    withFailedRollbackDesyncedView(docB) { view, profile, _, _, _ ->
      profile.onCreatePaintContext = { view.close() }
      assertFailsWith<IllegalStateException> {
        view.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, col = 3, row = 1, button = MouseButton.LEFT),
        )
      }
      assertThat(view.isClosed).isTrue()
    }
  }

  @Test
  fun dispatchPointer_scrollAfterFailedRollbackDesync_scrollsByActiveViewportCellHeight() {
    val docB = encodeScrollableButtonsDocument()
    // Probe 5B: explicit-pixel SCROLL reconciles to vp1 (cellPixelHeight = 16f) so scrollDeltaY=1
    // scrolls -16px and click hits button 202 (NOT stale vp2 -32px -> button 203).
    withFailedRollbackDesyncedView(docB) { view, profile, actions, vp1, _ ->
      val observedMetrics = mutableListOf<TerminalMetrics>()
      profile.onCreatePaintContext = { observedMetrics += it }

      scrollOnceAndClickTopRow(view)
      assertThat(observedMetrics).containsExactly(vp1.metrics)
      assertThat(actions).containsExactly(HostActionEvent.IdAction(202, ""))
    }

    // Negative control: synced vp1 view scrolls -16px -> button 202 with 0 createPaintContext
    // calls.
    val profile = FailingPaintContextProfile()
    val actions = mutableListOf<HostActionEvent>()
    val vp1 =
      EmbeddedViewport(
        TerminalMetrics(
          columns = 10,
          rows = 4,
          cellPixelWidth = 8f,
          cellPixelHeight = 16f,
          density = 1f,
        ),
      )
    val controlView =
      RcliPlayer.custom(
          profile = profile,
          emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
        )
        .openEmbeddedView(viewport = vp1, onHostAction = { actions += it })
    try {
      controlView.loadDocument(docB)
      controlView.renderFrame()
      var createCalls = 0
      profile.onCreatePaintContext = { createCalls += 1 }
      scrollOnceAndClickTopRow(controlView)
      assertThat(createCalls).isEqualTo(0)
      assertThat(actions).containsExactly(HostActionEvent.IdAction(202, ""))
    } finally {
      profile.onCreatePaintContext = null
      controlView.close()
    }
  }

  @Test
  fun loadDocument_afterFailedRollbackDesync_reconcilesBeforeLoadingReplacementDoc() {
    // Probe 5C: loadDocument(DocC) reconciles fieldMetrics to vp1 BEFORE player.load(DocC), so
    // DocC never observes stale vp2 metrics.
    withFailedRollbackDesyncedView(encodeGreetingDocument("DocB")) { view, profile, _, vp1, vp2 ->
      val observedMetrics = mutableListOf<TerminalMetrics>()
      profile.onCreatePaintContext = { observedMetrics += it }

      view.loadDocument(encodeGreetingDocument("DocC"))
      assertThat(observedMetrics).doesNotContain(vp2.metrics)
      assertThat(observedMetrics).containsExactly(vp1.metrics, vp1.metrics)

      val rendered = view.renderFrame()
      assertThat(observedMetrics).hasSize(2)
      assertThat(rendered.frame.grid.columns).isEqualTo(vp1.columns)
      assertThat(rendered.frame.grid.rows).isEqualTo(vp1.rows)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("DocC")
    }

    // Negative control (Path 1 desync where fieldMetrics == viewport.metrics == 20x5): loadDocument
    // incurs zero extra pre-load createPaintContext calls (exactly 1 total at 20x5).
    withDesyncedRetry1View { view, profile ->
      val observedMetrics = mutableListOf<TerminalMetrics>()
      profile.onCreatePaintContext = { observedMetrics += it }

      view.loadDocument(encodeGreetingDocument("DocPath1"))
      val expectedMetrics = EmbeddedViewport.of(columns = 20, rows = 5).metrics
      assertThat(observedMetrics).containsExactly(expectedMetrics)

      val rendered = view.renderFrame()
      assertThat(observedMetrics).hasSize(1)
      assertThat(rendered.frame.grid.columns).isEqualTo(20)
      assertThat(rendered.frame.grid.rows).isEqualTo(5)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("DocPath1")
    }

    // Re-entrant close() during pre-load reconciliation aborts before player.load(DocC).
    withFailedRollbackDesyncedView(encodeGreetingDocument("DocB")) { view, profile, _, _, _ ->
      var createCalls = 0
      profile.onCreatePaintContext = {
        createCalls += 1
        view.close()
      }
      assertFailsWith<IllegalStateException> { view.loadDocument(encodeGreetingDocument("DocC")) }
      assertThat(view.isClosed).isTrue()
      assertThat(createCalls).isEqualTo(1)
    }
  }
}

private fun runTouchCancelDuringCreatePaintContextClearCase() {
  val profile = FailingPaintContextProfile()
  var viewRef: EmbeddedRemoteComposeView? = null
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 20, rows = 4),
        onHostAction = { event ->
          if (event is HostActionEvent.IdAction && event.id == 502) {
            viewRef?.clearVariable("hostVal")
          }
        },
      )
  viewRef = view
  try {
    view.loadDocument(encodeTouchLifecycleDocument())
    view.renderFrame()
    assertThat(
        view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 0)),
      )
      .isTrue()
    view.setVariable("hostVal", "GHOST_TEXT")
    var fired = false
    profile.onCreatePaintContext = {
      if (!fired) {
        fired = true
        view.setViewport(
          EmbeddedViewport.of(columns = 20, rows = 4, originCol = 2, originRow = 0),
        )
      }
    }
    view.loadDocument(encodeBaselinelessHapticVariablesDocument(includeStringBaseline = false))
    assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd()).isEmpty()
    assertThat(view.snapshotState()).doesNotContainKey(42)
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun runTouchCancelReplaceThenNewDocClearCase() {
  val profile = FailingPaintContextProfile()
  var viewRef: EmbeddedRemoteComposeView? = null
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 20, rows = 4),
        onHostAction = { event ->
          if (event is HostActionEvent.IdAction && event.id == 502) {
            viewRef?.setVariable("hostVal", "STALE_STR")
          }
        },
        onHaptic = { viewRef?.clearVariable("hostVal") },
      )
  viewRef = view
  try {
    view.loadDocument(encodeTouchLifecycleDocument())
    view.renderFrame()
    assertThat(
        view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 0)),
      )
      .isTrue()
    view.setVariable("hostVal", 999)
    var fired = false
    profile.onCreatePaintContext = {
      if (!fired) {
        fired = true
        view.setViewport(
          EmbeddedViewport.of(columns = 20, rows = 4, originCol = 3, originRow = 0),
        )
      }
    }
    view.loadDocument(encodeBaselinelessHapticVariablesDocument(includeStringBaseline = true))
    assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
      .isEqualTo("BaselineText")
    val state = view.snapshotState()
    assertThat(state[42]).isEqualTo("BaselineText")
    assertThat(state).doesNotContainKey(43)
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun runNestedResizeAndOldDocHapticInCreatePaintContextCase() {
  val profile = FailingPaintContextProfile()
  var viewRef: EmbeddedRemoteComposeView? = null
  var armed = false
  val observedHaptics = mutableListOf<Int>()
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 12, rows = 4),
        onHaptic = { hapticType ->
          if (armed) {
            observedHaptics += hapticType
            if (hapticType == 5) {
              viewRef?.clearVariable("hostVal")
            }
          }
        },
      )
  viewRef = view
  try {
    view.loadDocument(encodeHapticDocument(duringPaint = true))
    view.setVariable("hostVal", "PRE_NESTED")
    armed = true
    var fired = false
    profile.onCreatePaintContext = {
      if (!fired) {
        fired = true
        // Nested resize bumps createPaintContextDepth 1 -> 2 -> 1 without flipping ready.
        view.resize(columns = 16, rows = 4)
        view.renderFrame()
      }
    }
    view.loadDocument(encodeBaselinelessHapticVariablesDocument(includeStringBaseline = false))
    assertThat(observedHaptics).containsExactly(5, 3).inOrder()
    assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd()).isEmpty()
    assertThat(view.snapshotState()).doesNotContainKey(42)

    // Negative control: un-cleared override still applies cleanly on subsequent load.
    armed = false
    profile.onCreatePaintContext = null
    view.setVariable("hostVal", "KeptOverride")
    view.loadDocument(encodeBaselinelessHapticVariablesDocument(includeStringBaseline = false))
    assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
      .isEqualTo("KeptOverride")
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun runOldDocPaintHapticSetsStaleOverrideThenNewDocClearsCase() {
  val profile = FailingPaintContextProfile()
  var viewRef: EmbeddedRemoteComposeView? = null
  var armed = false
  val observedHaptics = mutableListOf<Int>()
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 20, rows = 4),
        onHaptic = { hapticType ->
          if (armed) {
            observedHaptics += hapticType
            if (hapticType == 5) {
              // Fires during old doc's renderFrame() inside new doc's createPaintContext.
              viewRef?.setVariable("hostVal", "STALE_CREATE")
            } else if (hapticType == 3) {
              // Fires during new doc's initializeContext after variableOverrides were applied.
              viewRef?.clearVariable("hostVal")
            }
          }
        },
      )
  viewRef = view
  try {
    view.loadDocument(encodeHapticDocument(duringPaint = true))
    armed = true
    var fired = false
    profile.onCreatePaintContext = {
      if (!fired) {
        fired = true
        view.renderFrame()
      }
    }
    view.loadDocument(encodeBaselinelessHapticVariablesDocument(includeStringBaseline = true))
    assertThat(observedHaptics).containsExactly(5, 3).inOrder()
    assertThat(extractRowText(view.renderFrame().frame.grid, row = 0).trimEnd())
      .isEqualTo("BaselineText")
    assertThat(view.snapshotState()[42]).isEqualTo("BaselineText")
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun runPersistentFaultAfterRetry1NegativeControlCase() {
  withDesyncedRetry1View { view, profile ->
    profile.onCreatePaintContext = { profile.failNextCreatePaintContext = true }
    assertFailsWith<IllegalStateException> { view.renderFrame() }
    assertFailsWith<IllegalStateException> { view.resize(columns = 20, rows = 5) }
    assertFailsWith<IllegalStateException> {
      view.setViewport(EmbeddedViewport.of(columns = 20, rows = 5, originCol = 4, originRow = 0))
    }
    // Viewport remains unchanged and player remains marked unsynced until a retry succeeds.
    assertThat(view.viewport).isEqualTo(EmbeddedViewport.of(columns = 20, rows = 5))

    // Once the persistent fault clears, renderFrame() and renderWire() still self-heal to 20x5.
    profile.onCreatePaintContext = null
    val rendered = view.renderFrame()
    assertThat(rendered.frame.grid.columns).isEqualTo(20)
    assertThat(rendered.frame.grid.rows).isEqualTo(5)
    assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("OuterDoc")
    assertThat(view.renderWire()).contains("OuterDoc")
  }
}

private fun withDesyncedRetry1View(
  block: (EmbeddedRemoteComposeView, FailingPaintContextProfile) -> Unit,
) {
  val profile = FailingPaintContextProfile()
  var viewRef: EmbeddedRemoteComposeView? = null
  var hapticFired = false
  var armRetry1Throw = false
  val targetMetrics = EmbeddedViewport.of(columns = 20, rows = 5).metrics
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 10, rows = 4),
        onHaptic = {
          if (!hapticFired) {
            hapticFired = true
            viewRef?.resize(columns = 20, rows = 5)
            armRetry1Throw = true
          }
        },
      )
  viewRef = view
  try {
    profile.onCreatePaintContext = { metrics ->
      if (armRetry1Throw && metrics == targetMetrics) {
        armRetry1Throw = false
        profile.failNextCreatePaintContext = true
      }
    }
    assertFailsWith<IllegalStateException> {
      view.loadDocument(encodeHapticGreetingDocument(initialTitle = "OuterDoc"))
    }
    profile.onCreatePaintContext = null
    assertThat(view.viewport).isEqualTo(EmbeddedViewport.of(columns = 20, rows = 5))
    assertThat(view.hasDocument).isTrue()
    block(view, profile)
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun runSameMetricsSetViewportFailureCase(
  vp1: EmbeddedViewport,
  targetViewport: EmbeddedViewport,
  reentrantViewport: EmbeddedViewport,
  docTitle: String,
  exceedCap: Boolean,
  expectedWireFragment: String,
) {
  val profile = FailingPaintContextProfile()
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(vp1)
  try {
    view.loadDocument(encodeGreetingDocument("Doc1"))
    var attempts = 0
    var inNestedCall = false
    val firstTitle = if (exceedCap) "${docTitle}1" else docTitle
    profile.onCreatePaintContext = onCreate@{ metrics ->
      if (inNestedCall || metrics != targetViewport.metrics) return@onCreate
      attempts += 1
      inNestedCall = true
      try {
        if (attempts == 1) view.setViewport(reentrantViewport)
        when {
          attempts == 1 -> view.loadDocument(encodeGreetingDocument(firstTitle))
          exceedCap && attempts <= 9 ->
            view.loadDocument(encodeGreetingDocument("$docTitle$attempts"))
          !exceedCap && attempts == 2 -> profile.failNextCreatePaintContext = true
        }
      } finally {
        inNestedCall = false
      }
    }

    assertFailsWith<IllegalStateException> { view.setViewport(targetViewport) }
    profile.onCreatePaintContext = null

    // Includes the final rollback player.setViewport(this.viewport.metrics) call.
    assertThat(attempts).isEqualTo(if (exceedCap) 10 else 3)
    assertThat(view.viewport).isEqualTo(reentrantViewport)
    val rendered = view.renderFrame()
    assertThat(rendered.frame.grid.columns).isEqualTo(reentrantViewport.columns)
    assertThat(rendered.frame.grid.rows).isEqualTo(reentrantViewport.rows)
    val expectedRow = if (exceedCap) "${docTitle}9" else docTitle
    assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo(expectedRow)
    assertThat(view.renderWire()).contains(expectedWireFragment)
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun runLoadReconciliationRollbackCase(exceedCap: Boolean, expectedRow0: String) {
  val profile = FailingPaintContextProfile()
  var viewRef: EmbeddedRemoteComposeView? = null
  var hapticFired = false
  var reconcileArmed = false
  val targetMetrics = EmbeddedViewport.of(columns = 20, rows = 5).metrics
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(
        viewport = EmbeddedViewport.of(columns = 10, rows = 4),
        onHaptic = {
          if (!hapticFired) {
            hapticFired = true
            viewRef?.resize(columns = 20, rows = 5)
            reconcileArmed = true
          }
        },
      )
  viewRef = view
  try {
    var reconcileAttempts = 0
    var inNestedLoad = false
    profile.onCreatePaintContext = onCreate@{ metrics ->
      if (!reconcileArmed || metrics != targetMetrics || inNestedLoad) return@onCreate
      reconcileAttempts += 1
      inNestedLoad = true
      try {
        when {
          exceedCap && reconcileAttempts <= 8 ->
            view.loadDocument(encodeGreetingDocument("InnerCap$reconcileAttempts"))
          !exceedCap && reconcileAttempts == 1 ->
            view.loadDocument(encodeGreetingDocument("InnerRecon"))
          !exceedCap && reconcileAttempts == 2 -> profile.failNextCreatePaintContext = true
        }
      } finally {
        inNestedLoad = false
      }
    }

    assertFailsWith<IllegalStateException> {
      view.loadDocument(encodeHapticGreetingDocument(initialTitle = "OuterDoc"))
    }
    profile.onCreatePaintContext = null

    // Includes the final rollback player.setViewport(viewport.metrics) call.
    assertThat(reconcileAttempts).isEqualTo(if (exceedCap) 9 else 3)
    assertThat(view.viewport).isEqualTo(EmbeddedViewport.of(columns = 20, rows = 5))
    val rendered = view.renderFrame()
    assertThat(rendered.frame.grid.columns).isEqualTo(20)
    assertThat(rendered.frame.grid.rows).isEqualTo(5)
    assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo(expectedRow0)
    assertThat(view.renderWire()).contains(expectedRow0)
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun encodeBaselinelessHapticVariablesDocument(
  includeStringBaseline: Boolean,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  HapticFeedback.apply(wb, 3)
  NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "hostVal")
  if (includeStringBaseline) {
    TextData.apply(wb, 42, "BaselineText")
  }
  NamedVariable.apply(wb, 43, NamedVariable.INT_TYPE, "hostVal")
  NamedVariable.apply(wb, 44, NamedVariable.FLOAT_TYPE, "hostVal")
  NamedVariable.apply(wb, 45, NamedVariable.COLOR_TYPE, "hostVal")
  NamedVariable.apply(wb, 47, NamedVariable.LONG_TYPE, "hostVal")
  val paint = PaintBundle().apply { setTextSize(16f) }
  PaintData.apply(wb, paint)
  DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
}

private fun encodeBaselinelessBitmapVariablesDocument(
  includeStringBaseline: Boolean,
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  BitmapData.apply(
    wb,
    57,
    BitmapData.TYPE_RAW8888,
    1.toShort(),
    BitmapData.ENCODING_INLINE,
    1.toShort(),
    byteArrayOf(0xFF.toByte(), 0x10, 0x20, 0x30),
  )
  NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "hostVal")
  if (includeStringBaseline) {
    TextData.apply(wb, 42, "BmpBaseline")
  }
  NamedVariable.apply(wb, 43, NamedVariable.INT_TYPE, "hostVal")
  val paint = PaintBundle().apply { setTextSize(16f) }
  PaintData.apply(wb, paint)
  DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
}

private fun withFailedRollbackDesyncedView(
  docB: ByteArray,
  block:
    (
      EmbeddedRemoteComposeView,
      FailingPaintContextProfile,
      MutableList<HostActionEvent>,
      EmbeddedViewport,
      EmbeddedViewport,
    ) -> Unit,
) {
  val vp1 =
    EmbeddedViewport(
      TerminalMetrics(
        columns = 10,
        rows = 4,
        cellPixelWidth = 8f,
        cellPixelHeight = 16f,
        density = 1f,
      ),
    )
  val vp2 =
    EmbeddedViewport(
      TerminalMetrics(
        columns = 20,
        rows = 5,
        cellPixelWidth = 16f,
        cellPixelHeight = 32f,
        density = 2f,
      ),
    )
  val profile = FailingPaintContextProfile()
  val actions = mutableListOf<HostActionEvent>()
  val view =
    RcliPlayer.custom(
        profile = profile,
        emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
      )
      .openEmbeddedView(viewport = vp1, onHostAction = { actions += it })
  try {
    view.loadDocument(encodeGreetingDocument("DocA"))
    var vp2Calls = 0
    var inNestedLoad = false
    var failRollback = false
    profile.onCreatePaintContext = onCreate@{ metrics ->
      if (inNestedLoad) return@onCreate
      when {
        metrics == vp2.metrics && vp2Calls == 0 -> {
          vp2Calls = 1
          inNestedLoad = true
          try {
            view.loadDocument(docB)
            view.renderFrame()
          } finally {
            inNestedLoad = false
          }
        }
        metrics == vp2.metrics && vp2Calls == 1 -> {
          vp2Calls = 2
          failRollback = true
          profile.failNextCreatePaintContext = true
        }
        failRollback && metrics == vp1.metrics -> {
          failRollback = false
          profile.failNextCreatePaintContext = true
        }
      }
    }
    assertFailsWith<IllegalStateException> { view.setViewport(vp2) }
    profile.onCreatePaintContext = null
    actions.clear()
    assertThat(view.viewport).isEqualTo(vp1)
    assertThat(view.hasDocument).isTrue()
    block(view, profile, actions, vp1, vp2)
  } finally {
    profile.onCreatePaintContext = null
    view.close()
  }
}

private fun encodeTwoButtonRowDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(
    wb,
    width = 80,
    height = 64,
    profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
  )
  RootLayoutComponent.apply(wb, 1)
  RowLayout.apply(wb, 2, -1, 0, 0, 0f)
  LayoutComponentContent.apply(wb, 3)

  // Button 101 occupies x in [0, 40), y in [0, 32).
  BoxLayout.apply(wb, 10, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 40f)
  HeightModifierOperation.apply(wb, 0, 32f)
  PropertyBundleModifierOperation.apply(wb, 100, -1, intArrayOf(1, 34), intArrayOf(0, 1))
  ClickModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 101)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)

  // Button 102 occupies x in [40, 80), y in [0, 32).
  BoxLayout.apply(wb, 20, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 40f)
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

private fun encodeScrollableButtonsDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 80, height = 64)
  RootLayoutComponent.apply(wb, 1)
  ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
  WidthModifierOperation.apply(wb, 0, 80f)
  HeightModifierOperation.apply(wb, 0, 40f)
  ScrollModifierOperation.apply(wb, 0, 0f, 100f, 0f)
  ContainerEnd.apply(wb)
  LayoutComponentContent.apply(wb, 3)
  for ((index, actionId) in listOf(201, 202, 203, 204, 205).withIndex()) {
    BoxLayout.apply(wb, 10 + index, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 80f)
    HeightModifierOperation.apply(wb, 0, 16f)
    ClickModifierOperation.apply(wb)
    HostActionOperation.apply(wb, actionId)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

private fun scrollOnceAndClickTopRow(view: EmbeddedRemoteComposeView) {
  assertThat(
      view.dispatchPointer(
        TerminalInputEvent.Pointer(
          kind = PointerKind.SCROLL,
          col = 1,
          row = 1,
          pixelX = 12f,
          pixelY = 24f,
          scrollDeltaY = 1,
        ),
      ),
    )
    .isTrue()
  view.renderFrame()
  assertThat(
      view.dispatchPointer(
        TerminalInputEvent.Pointer(
          kind = PointerKind.DOWN,
          col = 1,
          row = 0,
          button = MouseButton.LEFT,
          pixelX = 12f,
          pixelY = 8f,
        ),
      ),
    )
    .isTrue()
  assertThat(
      view.dispatchPointer(
        TerminalInputEvent.Pointer(
          kind = PointerKind.UP,
          col = 1,
          row = 0,
          button = MouseButton.LEFT,
          pixelX = 12f,
          pixelY = 8f,
        ),
      ),
    )
    .isTrue()
}
