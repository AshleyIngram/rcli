package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class EmbeddedRemoteComposeViewReentrancyTest {
  @Test
  fun loadDocument_reentrantLoadResizeAndPointerInsideOnHaptic_reconcilesAllState() {
    val outerDoc = encodeHapticGreetingDocument(initialTitle = "OuterDoc", includeWakeIn = true)
    val innerDoc = encodeTouchLifecycleDocument()

    // Case 1: onHaptic calls loadDocument(innerDoc), resize(20, 5), renderFrame(), pointer DOWN.
    runReentrantLoadAndResizeProbe(
      outerDoc = outerDoc,
      targetCols = 20,
      targetRows = 5,
      onHapticAction = { view ->
        view.loadDocument(innerDoc)
        view.resize(columns = 20, rows = 5)
        view.renderFrame()
        view.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.LEFT),
        )
      },
    )

    // Case 2: reverse order (resize(18, 4) before loadDocument(innerDoc)).
    runReentrantLoadAndResizeProbe(
      outerDoc = outerDoc,
      targetCols = 18,
      targetRows = 4,
      onHapticAction = { view ->
        view.resize(columns = 18, rows = 4)
        view.loadDocument(innerDoc)
      },
    )
  }

  @Test
  fun loadDocument_reentrantSetThemeDuringLoad_reconcilesThemeAndColorTheme() {
    val doc = encodeHapticGreetingDocument(initialTitle = "Themed")

    // Case 1: LIGHT -> DARK inside onHaptic reconciles ColorTheme before renderFrame().
    var viewRef: EmbeddedRemoteComposeView? = null
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 16, rows = 2),
          initialTheme = TerminalTheme.LIGHT,
          onHaptic = { viewRef?.setTheme(TerminalTheme.DARK) },
        )
    viewRef = view
    try {
      view.loadDocument(doc)
      assertThat(view.theme).isEqualTo(TerminalTheme.DARK)
      assertThat(view.snapshotState()[45]).isEqualTo(DARK_THEME_ARGB)
      val rendered = view.renderFrame()
      assertThat(rendered.frame.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(DARK_THEME_ARGB))
    } finally {
      view.close()
    }

    // Case 2: Round-trip LIGHT -> DARK (createPaintContext) -> LIGHT (onHaptic) caught via gen.
    val profile = FailingPaintContextProfile()
    var roundTripRef: EmbeddedRemoteComposeView? = null
    val roundTripView =
      RcliPlayer.custom(
          profile = profile,
          emitterFactory = FrameEmitterFactory { RecordingFrameEmitter(it) },
        )
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 16, rows = 2),
          initialTheme = TerminalTheme.LIGHT,
          onHaptic = { roundTripRef?.setTheme(TerminalTheme.LIGHT) },
        )
    roundTripRef = roundTripView
    try {
      profile.onCreatePaintContext = { roundTripView.setTheme(TerminalTheme.DARK) }
      roundTripView.loadDocument(doc)
      assertThat(roundTripView.theme).isEqualTo(TerminalTheme.LIGHT)
      assertThat(roundTripView.snapshotState()[45]).isEqualTo(LIGHT_THEME_ARGB)
    } finally {
      roundTripView.close()
    }
  }

  @Test
  fun loadDocument_reentrantVariableMutations_reconcilesOverridesAndBaselines() {
    val doc = encodeHapticGreetingDocument(initialTitle = "Original")

    // Case 1: re-entrant setVariable during onHaptic applies to newly loaded document.
    var setRef: EmbeddedRemoteComposeView? = null
    val setView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 2),
          onHaptic = { setRef?.setVariable("title", "FromHaptic") },
        )
    setRef = setView
    try {
      setView.loadDocument(doc)
      assertThat(extractRowText(setView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("FromHaptic")
    } finally {
      setView.close()
    }

    // Case 2: pre-load override + re-entrant clearVariable restores baseline, preserves others.
    var clearRef: EmbeddedRemoteComposeView? = null
    val clearView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 2),
          onHaptic = { clearRef?.clearVariable("title") },
        )
    clearRef = clearView
    try {
      clearView.setVariable("title", "StaleOverride")
      clearView.setVariable("count", 99)
      clearView.loadDocument(doc)
      assertThat(extractRowText(clearView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("Original")
      assertThat(clearView.snapshotState()[43]).isEqualTo(99)
      clearView.loadDocument(encodeGreetingDocument("Next"))
      assertThat(extractRowText(clearView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("Next")
    } finally {
      clearView.close()
    }

    // Case 3: cross-type replacement (String -> Int) + setTheme(DARK) + clearVariable(color).
    var crossRef: EmbeddedRemoteComposeView? = null
    val crossView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 20, rows = 2),
          initialTheme = TerminalTheme.LIGHT,
          onHaptic = {
            crossRef?.setVariable("title", 42)
            crossRef?.setTheme(TerminalTheme.DARK)
            crossRef?.clearVariable("accent")
          },
        )
    crossRef = crossView
    try {
      crossView.setVariable("title", "OldStr")
      crossView.setVariable("accent", TerminalColor.Rgb(0xFFFF0000.toInt()))
      crossView.loadDocument(doc)
      assertThat(extractRowText(crossView.renderFrame().frame.grid, row = 0).trimEnd())
        .isEqualTo("Original")
      assertThat(crossView.snapshotState()[45]).isEqualTo(DARK_THEME_ARGB)
    } finally {
      crossView.close()
    }
  }

  @Test
  fun setViewport_reentrantLoadInCreatePaintContext_reconcilesNewDocument() {
    val vp1 = EmbeddedViewport.of(columns = 10, rows = 4)
    val vp2 = EmbeddedViewport.of(columns = 20, rows = 6)

    // Case 1: re-entrant loadDocument inside createPaintContext binds new doc to 20x6 surface.
    runReentrantCreatePaintContextViewportCase(
      vp1 = vp1,
      vp2 = vp2,
      onFirstVp2PaintContext = { view ->
        view.loadDocument(encodeGreetingDocument("Doc2Visible"))
      },
      expectedRow0 = "Doc2Visible",
    )

    // Case 2: combined same-target setViewport(vp2) + loadDocument(doc2) binds doc2 to 20x6.
    runReentrantCreatePaintContextViewportCase(
      vp1 = vp1,
      vp2 = vp2,
      onFirstVp2PaintContext = { view ->
        view.setViewport(vp2)
        view.loadDocument(encodeGreetingDocument("Doc2SameTarget"))
      },
      expectedRow0 = "Doc2SameTarget",
      expectExtraEmitterClosed = true,
    )
  }

  @Test
  fun setViewport_reentrantLoadFailureOrCap_rollsBackToPreviousViewport() {
    val vp1 = EmbeddedViewport.of(columns = 10, rows = 4)
    val vp2 = EmbeddedViewport.of(columns = 20, rows = 6)

    // Case 1: Attempt 2 failure rolls back player to vp1 and propagates primary + suppressed.
    val rollbackEmitters = mutableListOf<RecordingFrameEmitter>()
    val rollbackProfile = FailingPaintContextProfile()
    val rollbackView =
      RcliPlayer.custom(
          profile = rollbackProfile,
          emitterFactory =
            FrameEmitterFactory { viewport ->
              RecordingFrameEmitter(viewport).also { emitter ->
                if (rollbackEmitters.isNotEmpty()) {
                  emitter.failOnClose = true
                }
                rollbackEmitters.add(emitter)
              }
            },
        )
        .openEmbeddedView(vp1)
    try {
      rollbackView.loadDocument(encodeGreetingDocument("Doc1"))
      var vp2Attempts = 0
      rollbackProfile.onCreatePaintContext = { metrics ->
        if (metrics == vp2.metrics) {
          vp2Attempts += 1
          if (vp2Attempts == 1) {
            rollbackView.loadDocument(encodeGreetingDocument("Doc2Keep"))
          } else {
            rollbackProfile.failNextCreatePaintContext = true
          }
        }
      }
      val primary = assertFailsWith<IllegalStateException> { rollbackView.setViewport(vp2) }
      assertThat(primary.message).isEqualTo("Simulated createPaintContext failure")
      assertThat(primary.suppressed.map { it.message }).containsExactly("Simulated close failure")
      assertThat(rollbackView.viewport).isEqualTo(vp1)
      assertThat(rollbackEmitters[1].closeCount).isEqualTo(1)
      assertThat(rollbackView.renderWire()).contains("Doc2Keep")
    } finally {
      rollbackProfile.onCreatePaintContext = null
      rollbackView.close()
    }

    // Case 2: unbounded loadDocument oscillation hits retry cap and restores vp1.
    val capEmitters = mutableListOf<RecordingFrameEmitter>()
    val capProfile = FailingPaintContextProfile()
    val capView =
      RcliPlayer.custom(
          profile = capProfile,
          emitterFactory =
            FrameEmitterFactory { viewport ->
              RecordingFrameEmitter(viewport).also { capEmitters.add(it) }
            },
        )
        .openEmbeddedView(vp1)
    try {
      capView.loadDocument(encodeGreetingDocument("Stable"))
      var loadingReplacement = false
      capProfile.onCreatePaintContext = { metrics ->
        if (!loadingReplacement && metrics == vp2.metrics) {
          loadingReplacement = true
          try {
            capView.loadDocument(encodeGreetingDocument("Loop"))
          } finally {
            loadingReplacement = false
          }
        }
      }
      assertFailsWith<IllegalStateException> { capView.setViewport(vp2) }
      assertThat(capView.viewport).isEqualTo(vp1)
      assertThat(capEmitters[1].closeCount).isEqualTo(1)
      assertThat(capView.renderWire()).contains("Loop")
    } finally {
      capProfile.onCreatePaintContext = null
      capView.close()
    }
  }

  @Test
  fun renderWire_reentrantViewportMutationDuringPaint_rerendersForActiveViewport() {
    val doc = encodeHapticGreetingDocument(initialTitle = "Painted", duringPaint = true)

    // Case 1 & 2: paint-time resize(20, 5) on renderWire and resize(24, 6) on renderFullWire.
    var paintArmed = false
    var resizeCount = 0
    var viewRef: EmbeddedRemoteComposeView? = null
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 10, rows = 2),
          onHaptic = {
            if (paintArmed) {
              resizeCount += 1
              when (resizeCount) {
                1 -> viewRef?.resize(columns = 20, rows = 5)
                3 -> viewRef?.resize(columns = 24, rows = 6)
                5 -> viewRef?.setViewport(EmbeddedViewport.of(24, 6, originCol = 4, originRow = 2))
              }
            }
          },
        )
    viewRef = view
    try {
      view.loadDocument(doc)
      paintArmed = true
      val wireAfterDiffResize = view.renderWire()
      assertThat(wireAfterDiffResize).contains("Painted")
      assertThat(view.lastRenderResult?.frame?.grid?.columns).isEqualTo(20)
      assertThat(view.lastRenderResult?.frame?.grid?.rows).isEqualTo(5)

      val wireAfterFullResize = view.renderFullWire()
      assertThat(wireAfterFullResize).contains("Painted")
      assertThat(view.lastRenderResult?.frame?.grid?.columns).isEqualTo(24)
      assertThat(view.lastRenderResult?.frame?.grid?.rows).isEqualTo(6)

      // Case 3: same-dims origin move (0,0) -> (4,2) re-renders for updated origin.
      val wireAfterOriginMove = view.renderWire()
      assertThat(wireAfterOriginMove).contains("\u001b[3;5H")
      assertThat(wireAfterOriginMove).contains("Painted")
    } finally {
      view.close()
    }

    // Case 4: paint-time ABA bounce (12x2 -> 20x5 -> 12x2) caught by viewportGeneration.
    var abaArmed = false
    var bounced = false
    var abaRef: EmbeddedRemoteComposeView? = null
    val abaView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 12, rows = 2),
          onHaptic = {
            if (abaArmed && !bounced) {
              bounced = true
              abaRef?.resize(columns = 20, rows = 5)
              abaRef?.resize(columns = 12, rows = 2)
            }
          },
        )
    abaRef = abaView
    try {
      abaView.loadDocument(
        encodeHapticGreetingDocument(initialTitle = "AfterBounce", duringPaint = true),
      )
      abaArmed = true
      val wire = abaView.renderWire()
      assertThat(bounced).isTrue()
      assertThat(wire).contains("AfterBounce")
    } finally {
      abaView.close()
    }
  }

  @Test
  fun renderWire_reentrantLoadDuringPaint_emitsActiveDocWithoutStaleOverwrite() {
    val docA = encodeHapticGreetingDocument(initialTitle = "DocA", duringPaint = true)
    val docB = encodeGreetingDocument("DocB")

    // Case 1: paint-time loadDocument(docB) + nested renderWire() never overwrites DocB with DocA.
    var nestedArmed = false
    var innerWire = ""
    var nestedRef: EmbeddedRemoteComposeView? = null
    val nestedView =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 16, rows = 2),
          onHaptic = {
            if (nestedArmed) {
              nestedArmed = false
              nestedRef?.loadDocument(docB)
              innerWire = nestedRef?.renderWire().orEmpty()
            }
          },
        )
    nestedRef = nestedView
    try {
      nestedView.loadDocument(docA)
      nestedArmed = true
      val outerWire = nestedView.renderWire()
      assertThat(innerWire).contains("DocB")
      assertThat(outerWire).isEmpty()
      assertThat(extractRowText(nestedView.lastRenderResult!!.frame.grid, row = 0).trimEnd())
        .isEqualTo("DocB")
    } finally {
      nestedView.close()
    }

    // Case 2: paint-time loadDocument(docB) without nested render emits DocB on diff and full.
    for (fullMode in listOf(false, true)) {
      var swapArmed = false
      var swapRef: EmbeddedRemoteComposeView? = null
      val swapView =
        RcliPlayer.standard()
          .openEmbeddedView(
            viewport = EmbeddedViewport.of(columns = 16, rows = 2),
            onHaptic = {
              if (swapArmed) {
                swapArmed = false
                swapRef?.loadDocument(docB)
              }
            },
          )
      swapRef = swapView
      try {
        swapView.loadDocument(docA)
        swapArmed = true
        val wire = if (fullMode) swapView.renderFullWire() else swapView.renderWire()
        assertThat(wire).contains("DocB")
        assertThat(wire).doesNotContain("DocA")
      } finally {
        swapView.close()
      }
    }
  }

  @Test
  fun renderWire_reentrantCloseOrOscillationDuringPaint_throwsWithoutEmitting() {
    val docA = encodeHapticGreetingDocument(initialTitle = "DocA", duringPaint = true)

    // Case 1: paint-time close() throws ISE without calling emitter post-close.
    for (fullMode in listOf(false, true)) {
      val emitters = mutableListOf<RecordingFrameEmitter>()
      var closeArmed = false
      var closeRef: EmbeddedRemoteComposeView? = null
      val closeView =
        RcliPlayer.custom(
            profile = StandardTerminalProfile(),
            emitterFactory =
              FrameEmitterFactory { vp -> RecordingFrameEmitter(vp).also { emitters.add(it) } },
          )
          .openEmbeddedView(
            viewport = EmbeddedViewport.of(columns = 16, rows = 2),
            onHaptic = {
              if (closeArmed) {
                closeArmed = false
                closeRef?.close()
              }
            },
          )
      closeRef = closeView
      closeView.loadDocument(docA)
      closeArmed = true
      assertFailsWith<IllegalStateException> {
        if (fullMode) closeView.renderFullWire() else closeView.renderWire()
      }
      assertThat(closeView.isClosed).isTrue()
      assertThat(emitters.single().emitDiffCount).isEqualTo(0)
      assertThat(emitters.single().emitFullCount).isEqualTo(0)
    }

    // Case 2 (negative control): unbounded paint-time resize oscillation throws without emitting.
    val oscEmitters = mutableListOf<RecordingFrameEmitter>()
    var oscArmed = false
    var oscStep = 0
    var oscRef: EmbeddedRemoteComposeView? = null
    val oscView =
      RcliPlayer.custom(
          profile = StandardTerminalProfile(),
          emitterFactory =
            FrameEmitterFactory { vp -> RecordingFrameEmitter(vp).also { oscEmitters.add(it) } },
        )
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 12, rows = 2),
          onHaptic = {
            if (oscArmed) {
              oscStep += 1
              oscRef?.resize(columns = 12 + oscStep, rows = 2)
            }
          },
        )
    oscRef = oscView
    try {
      oscView.loadDocument(docA)
      oscArmed = true
      assertFailsWith<IllegalStateException> { oscView.renderWire() }
      assertFailsWith<IllegalStateException> { oscView.renderFullWire() }
      assertThat(oscEmitters.sumOf { it.emitDiffCount + it.emitFullCount }).isEqualTo(0)
    } finally {
      oscView.close()
    }
  }

  private fun runReentrantLoadAndResizeProbe(
    outerDoc: ByteArray,
    targetCols: Int,
    targetRows: Int,
    onHapticAction: (EmbeddedRemoteComposeView) -> Unit,
  ) {
    var viewRef: EmbeddedRemoteComposeView? = null
    var triggered = false
    val view =
      RcliPlayer.standard()
        .openEmbeddedView(
          viewport = EmbeddedViewport.of(columns = 10, rows = 2),
          onHaptic = {
            if (!triggered) {
              triggered = true
              viewRef?.let(onHapticAction)
            }
          },
        )
    viewRef = view
    try {
      val outerReport = view.loadDocument(outerDoc)
      assertThat(triggered).isTrue()
      assertThat(view.compatibilityReport).isEqualTo(outerReport)
      assertThat(view.lastRenderResult).isNull()
      assertThat(view.viewport).isEqualTo(EmbeddedViewport.of(targetCols, targetRows))
      assertThat(
          view.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 0, row = 0)),
        )
        .isFalse()
      val wire = view.renderWire()
      assertThat(wire).contains("OuterDoc")
      val rendered = view.renderFrame()
      assertThat(rendered.frame.grid.columns).isEqualTo(targetCols)
      assertThat(rendered.frame.grid.rows).isEqualTo(targetRows)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo("OuterDoc")
    } finally {
      view.close()
    }
  }

  private fun runReentrantCreatePaintContextViewportCase(
    vp1: EmbeddedViewport,
    vp2: EmbeddedViewport,
    onFirstVp2PaintContext: (EmbeddedRemoteComposeView) -> Unit,
    expectedRow0: String,
    expectExtraEmitterClosed: Boolean = false,
  ) {
    val emitters = mutableListOf<RecordingFrameEmitter>()
    val profile = FailingPaintContextProfile()
    val view =
      RcliPlayer.custom(
          profile = profile,
          emitterFactory =
            FrameEmitterFactory { vp -> RecordingFrameEmitter(vp).also { emitters.add(it) } },
        )
        .openEmbeddedView(vp1)
    try {
      view.loadDocument(encodeGreetingDocument("Doc1"))
      var fired = false
      profile.onCreatePaintContext = { metrics ->
        if (!fired && metrics == vp2.metrics) {
          fired = true
          onFirstVp2PaintContext(view)
        }
      }
      view.setViewport(vp2)
      assertThat(fired).isTrue()
      assertThat(view.viewport).isEqualTo(vp2)
      if (expectExtraEmitterClosed) {
        assertThat(emitters).hasSize(3)
        assertThat(emitters[1].closeCount).isEqualTo(1)
        assertThat(emitters[2].closeCount).isEqualTo(0)
      }
      val rendered = view.renderFrame()
      assertThat(rendered.frame.grid.columns).isEqualTo(vp2.columns)
      assertThat(rendered.frame.grid.rows).isEqualTo(vp2.rows)
      assertThat(extractRowText(rendered.frame.grid, row = 0).trimEnd()).isEqualTo(expectedRow0)
      assertThat(view.renderWire()).contains(expectedRow0)
    } finally {
      profile.onCreatePaintContext = null
      view.close()
    }
  }
}
