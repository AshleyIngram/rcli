package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.TextMeasure
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.creation.actions.HostAction
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class StateTraceDifferentialTest {
  @Test
  fun runFullCorpus_standardProfile_passesAllEightyOneCuratedAndSyntheticFixtures() {
    val curatedIds = CuratedCorpusLoader.loadAll().map { it.id }.toSet()
    val syntheticIds = SyntheticFixtureCatalog.all.map { it.id }.toSet()
    assertThat(curatedIds).hasSize(25)
    assertThat(syntheticIds).hasSize(56)

    val suite = StateTraceRunner.runFullCorpus(StandardTerminalProfile())

    assertThat(suite.profileId).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(suite.totalCount).isEqualTo(81)
    assertThat(suite.passedCount).isEqualTo(81)
    assertThat(suite.passed).isTrue()
    assertThat(suite.failures).isEmpty()

    val resultsById = suite.results.associateBy { it.fixtureId }
    assertThat(resultsById.keys).containsAtLeastElementsIn(curatedIds)
    assertThat(resultsById.keys).containsAtLeastElementsIn(syntheticIds)
    for (result in suite.results) {
      assertWithMessage("Fixture failed: ${result.formatSummary()}").that(result.passed).isTrue()
      assertThat(result.frameCount).isEqualTo(StateTraceRunner.DEFAULT_FRAMES.size)
      assertThat(result.candidateTraces).isEqualTo(result.referenceTraces)
    }

    val animatedResult = checkNotNull(resultsById["simple_java_anim"])
    val frame0Body = animatedResult.candidateTraces.first().substringAfter("frame 0 ")
    val frame4Body = animatedResult.candidateTraces.last().substringAfter("frame 4 ")
    assertThat(frame4Body).isNotEqualTo(frame0Body)
  }

  @Test
  fun runSyntheticFixture_namedOverridesAndClears_matchesReferenceAndMutatesDerivedState() {
    val fixture = SyntheticFixtureCatalog.byId("state_named_overrides_primary")
    val config =
      StateTraceConfig(
        metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
        initialOverrides = mapOf(ExpressionAndStateFixtures.NAMED_FLOAT_VAR to 10f),
        frames =
          listOf(
            TraceFrameStep(timeOffsetMs = 0L),
            TraceFrameStep(
              timeOffsetMs = 16L,
              actions =
                listOf(
                  TraceStepAction.SetOverride(ExpressionAndStateFixtures.NAMED_FLOAT_VAR, 30f),
                  TraceStepAction.SetOverride(
                    ExpressionAndStateFixtures.NAMED_STRING_VAR,
                    "updated",
                  ),
                  TraceStepAction.SetOverride(
                    ExpressionAndStateFixtures.NAMED_COLOR_VAR,
                    TerminalColor.Rgb(0xFF00AA55.toInt()),
                  ),
                ),
            ),
            TraceFrameStep(
              timeOffsetMs = 33L,
              actions =
                listOf(
                  TraceStepAction.ClearOverride(ExpressionAndStateFixtures.NAMED_FLOAT_VAR),
                  TraceStepAction.ClearOverride(ExpressionAndStateFixtures.NAMED_STRING_VAR),
                ),
            ),
          ),
      )

    val result = StateTraceRunner.runSyntheticFixture(fixture, config = config)

    assertWithMessage("Named overrides diverged: ${result.formatSummary()}")
      .that(result.passed)
      .isTrue()
    assertThat(result.frameCount).isEqualTo(3)

    val frame0 = result.candidateTraces[0]
    val frame1 = result.candidateTraces[1]
    val frame2 = result.candidateTraces[2]

    // Derived expression is (namedFloat * 2 + 4): 10 -> 24.0, 30 -> 64.0, baseline 12 -> 28.0.
    assertThat(frame0).contains("=10.0")
    assertThat(frame0).contains("=24.0")
    assertThat(frame0).contains("=\"primary\"")
    assertThat(frame0).contains("#FF1166CC")

    assertThat(frame1).contains("=30.0")
    assertThat(frame1).contains("=64.0")
    assertThat(frame1).contains("=\"updated\"")
    assertThat(frame1).contains("#FF00AA55")

    assertThat(frame2).contains("=12.0")
    assertThat(frame2).contains("=28.0")
    assertThat(frame2).contains("=\"primary\"")
    assertThat(frame2).contains("#FF00AA55")

    assertThat(frame0.substringAfter("frame 0 ")).isNotEqualTo(frame1.substringAfter("frame 1 "))
    assertThat(frame1.substringAfter("frame 1 ")).isNotEqualTo(frame2.substringAfter("frame 2 "))
    assertThat(frame0.substringAfter("frame 0 ")).isNotEqualTo(frame2.substringAfter("frame 2 "))
  }

  @Test
  fun runSyntheticFixture_clearUnsupportedOverrideChannel_throwsIllegalArgument() {
    val fixture = SyntheticFixtureCatalog.byId("state_named_overrides_primary")
    val config =
      StateTraceConfig(
        metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
        initialOverrides =
          mapOf(
            ExpressionAndStateFixtures.NAMED_COLOR_VAR to TerminalColor.Rgb(0xFF00AA55.toInt()),
          ),
        frames =
          listOf(
            TraceFrameStep(timeOffsetMs = 0L),
            TraceFrameStep(
              timeOffsetMs = 16L,
              actions =
                listOf(TraceStepAction.ClearOverride(ExpressionAndStateFixtures.NAMED_COLOR_VAR)),
            ),
          ),
      )

    assertThrows(IllegalArgumentException::class.java) {
      StateTraceRunner.runSyntheticFixture(fixture, config = config)
    }
  }

  @Test
  fun runSyntheticFixture_clickActionActiveVsInertControl_matchesHostActionsAndCounterState() {
    val activeFixture = SyntheticFixtureCatalog.byId("state_click_action_active")
    val inertFixture = SyntheticFixtureCatalog.byId("state_click_action_inert")
    val clickConfig =
      StateTraceConfig(
        metrics = StateTraceRunner.metricsForViewport(activeFixture.width, activeFixture.height),
        frames =
          listOf(
            TraceFrameStep(timeOffsetMs = 0L),
            TraceFrameStep(timeOffsetMs = 16L, actions = listOf(TraceStepAction.Click(180f, 100f))),
            TraceFrameStep(timeOffsetMs = 33L, actions = listOf(TraceStepAction.Click(60f, 30f))),
          ),
      )

    val activeResult = StateTraceRunner.runSyntheticFixture(activeFixture, config = clickConfig)
    val inertResult = StateTraceRunner.runSyntheticFixture(inertFixture, config = clickConfig)

    assertWithMessage("Active click diverged: ${activeResult.formatSummary()}")
      .that(activeResult.passed)
      .isTrue()
    assertWithMessage("Inert click diverged: ${inertResult.formatSummary()}")
      .that(inertResult.passed)
      .isTrue()

    val expectedAction =
      HostActionEvent.NamedAction(ExpressionAndStateFixtures.HOST_ACTION_NAME, null)
    assertThat(activeResult.referenceHostActions).containsExactly(expectedAction)
    assertThat(activeResult.candidateHostActions).containsExactly(expectedAction)
    assertThat(inertResult.referenceHostActions).isEmpty()
    assertThat(inertResult.candidateHostActions).isEmpty()

    // Outside click leaves counter at 0; inside click mutates counter to 7 only on active fixture.
    assertThat(activeResult.candidateTraces[0]).contains("=0")
    assertThat(activeResult.candidateTraces[1]).contains("=0")
    assertThat(activeResult.candidateTraces[2]).contains("=7")
    assertThat(inertResult.candidateTraces[2]).doesNotContain("=7")
    assertThat(activeResult.candidateTraces[2]).isNotEqualTo(inertResult.candidateTraces[2])
  }

  @Test
  fun runDocument_mixedHostActionClickAreaAndNamedAction_matchesChronologicalOrder() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(300, 120, "mixedActions") {
        addClickArea(501, "click_area", 0f, 0f, 80f, 60f, "area_meta")
        root {
          row(RecordingModifier().componentId(100).size(300, 60)) {
            box(RecordingModifier().componentId(101).size(100, 60)) {}
            box(RecordingModifier().componentId(102).size(100, 60).onClick(HostAction(901))) {}
            box(
              RecordingModifier().componentId(103).size(100, 60).onClick(HostAction("named_third")),
            ) {}
          }
        }
      }

    val result =
      StateTraceRunner.runDocument(
        fixtureId = "mixed_chronological_actions",
        bytes = bytes,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(300, 120),
            frames =
              listOf(
                TraceFrameStep(timeOffsetMs = 0L),
                TraceFrameStep(
                  timeOffsetMs = 16L,
                  actions = listOf(TraceStepAction.Click(150f, 30f)),
                ),
                TraceFrameStep(
                  timeOffsetMs = 33L,
                  actions = listOf(TraceStepAction.Click(40f, 30f)),
                ),
                TraceFrameStep(
                  timeOffsetMs = 50L,
                  actions = listOf(TraceStepAction.Click(250f, 30f)),
                ),
              ),
          ),
      )

    val expectedOrder =
      listOf(
        HostActionEvent.IdAction(901, ""),
        HostActionEvent.IdAction(501, "area_meta"),
        HostActionEvent.NamedAction("named_third", null),
      )
    assertWithMessage("Mixed actions failed: ${result.formatSummary()}")
      .that(result.passed)
      .isTrue()
    assertThat(result.referenceHostActions).containsExactlyElementsIn(expectedOrder).inOrder()
    assertThat(result.candidateHostActions).containsExactlyElementsIn(expectedOrder).inOrder()
  }

  @Test
  fun runSyntheticFixture_themeToggleDarkVsLightAndStaticControl_matchesThemedColorState() {
    val adaptiveFixture = SyntheticFixtureCatalog.byId("theme_dark_light_adaptive")
    val staticFixture = SyntheticFixtureCatalog.byId("theme_unthemed_static_control")
    val themeConfig =
      StateTraceConfig(
        metrics =
          StateTraceRunner.metricsForViewport(adaptiveFixture.width, adaptiveFixture.height),
        theme = TerminalTheme.DARK,
        frames =
          listOf(
            TraceFrameStep(timeOffsetMs = 0L),
            TraceFrameStep(
              timeOffsetMs = 16L,
              actions = listOf(TraceStepAction.SetTheme(TerminalTheme.LIGHT)),
            ),
          ),
      )

    val adaptiveResult = StateTraceRunner.runSyntheticFixture(adaptiveFixture, config = themeConfig)
    val staticResult = StateTraceRunner.runSyntheticFixture(staticFixture, config = themeConfig)

    assertWithMessage("Adaptive theme diverged: ${adaptiveResult.formatSummary()}")
      .that(adaptiveResult.passed)
      .isTrue()
    assertWithMessage("Static theme diverged: ${staticResult.formatSummary()}")
      .that(staticResult.passed)
      .isTrue()

    // addThemedColor allocates light (42), dark (43), and active themed color (44); verify color:44
    // switches from DARK (#FF102030) to LIGHT (#FFF0E0D0) while static control remains #FF666666.
    assertThat(adaptiveResult.candidateTraces[0]).contains("color:44=#FF102030")
    assertThat(adaptiveResult.candidateTraces[1]).contains("color:44=#FFF0E0D0")
    assertThat(adaptiveResult.candidateTraces[0]).doesNotContain("color:44=#FFF0E0D0")
    assertThat(adaptiveResult.candidateTraces[1]).doesNotContain("color:44=#FF102030")

    assertThat(staticResult.candidateTraces[0]).contains("#FF666666")
    assertThat(staticResult.candidateTraces[1]).contains("#FF666666")
    assertThat(staticResult.candidateTraces[0]).doesNotContain("#FF102030")
    assertThat(staticResult.candidateTraces[1]).doesNotContain("#FFF0E0D0")
  }

  @Test
  fun runSyntheticFixture_pairedPositiveAndNegativeControls_produceDistinctStateTraces() {
    val distinctStatePairs =
      listOf(
        "expr_float_clamped_arithmetic" to "expr_float_unclamped_control",
        "expr_int_bitwise_arithmetic" to "expr_int_bitwise_control",
        "expr_color_interpolated_low" to "expr_color_interpolated_high",
        "state_float_array_lookup" to "state_float_array_control",
        "state_named_overrides_primary" to "state_named_overrides_baseline",
        "layout_state_branch_zero" to "layout_state_branch_one",
        "modifier_visibility_gone" to "modifier_visibility_visible",
      )

    for ((positiveId, controlId) in distinctStatePairs) {
      val positiveResult =
        StateTraceRunner.runSyntheticFixture(SyntheticFixtureCatalog.byId(positiveId))
      val controlResult =
        StateTraceRunner.runSyntheticFixture(SyntheticFixtureCatalog.byId(controlId))

      assertWithMessage("Positive '$positiveId' failed: ${positiveResult.formatSummary()}")
        .that(positiveResult.passed)
        .isTrue()
      assertWithMessage("Control '$controlId' failed: ${controlResult.formatSummary()}")
        .that(controlResult.passed)
        .isTrue()
      assertWithMessage("Pair '$positiveId' vs '$controlId' produced identical frame-0 traces")
        .that(positiveResult.candidateTraces.first())
        .isNotEqualTo(controlResult.candidateTraces.first())
    }
  }

  @Test
  fun runDocument_faultInjectedCandidateProfile_detectsStateDivergence() {
    val fixture = SyntheticFixtureCatalog.byId("expr_float_clamped_arithmetic")
    val baseProfile = StandardTerminalProfile()
    val faultyProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "fault-injected"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext =
          TestNoOpPaintContext(context) { ctx -> ctx.loadFloat(INJECTED_FAULT_VAR_ID, 9999f) }
      }

    val result =
      StateTraceRunner.runDocument(
        fixtureId = fixture.id,
        bytes = fixture.buildBytes(),
        profile = faultyProfile,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
            frames = listOf(TraceFrameStep(0L)),
          ),
      )

    assertThat(result.passed).isFalse()
    assertThat(result.profileId).isEqualTo("fault-injected")
    assertThat(result.diffs).hasSize(1)
    val diff = result.diffs.single()
    assertThat(diff.frameIndex).isEqualTo(0)
    assertThat(diff.referenceTrace).isNotEqualTo(diff.candidateTrace)
    assertThat(diff.candidateTrace).contains("var:$INJECTED_FAULT_VAR_ID=9999.0")
    assertThat(diff.referenceTrace).doesNotContain("var:$INJECTED_FAULT_VAR_ID=9999.0")
    assertThat(diff.detail).contains("var:$INJECTED_FAULT_VAR_ID=9999.0")
    assertThat(result.formatSummary()).contains("[FAIL]")
    assertThat(result.formatSummary()).contains("traceDiffs=")
  }

  @Test
  fun runDocument_faultInjectedCandidateHaptic_failsWithHapticDiagnosticSummary() {
    val fixture = SyntheticFixtureCatalog.byId("expr_float_clamped_arithmetic")
    val baseProfile = StandardTerminalProfile()
    val faultyProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "fault-haptic"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext = TestNoOpPaintContext(context) { ctx -> ctx.hapticEffect(5) }
      }

    val result =
      StateTraceRunner.runDocument(
        fixtureId = fixture.id,
        bytes = fixture.buildBytes(),
        profile = faultyProfile,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
            frames = listOf(TraceFrameStep(0L)),
          ),
      )

    assertThat(result.diffs).isEmpty()
    assertThat(result.passed).isFalse()
    assertThat(result.referenceHaptics).isEmpty()
    assertThat(result.candidateHaptics).containsExactly(5)
    assertThat(result.formatSummary()).contains("[FAIL]")
    assertThat(result.formatSummary()).contains("haptics(ref=[], cand=[5])")
  }

  @Test
  fun runDocument_faultInjectedCandidateHostAction_failsWithHostActionDiagnosticSummary() {
    val fixture = SyntheticFixtureCatalog.byId("expr_float_clamped_arithmetic")
    val baseProfile = StandardTerminalProfile()
    val faultyProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "fault-host-action"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext = TestNoOpPaintContext(context) { ctx -> ctx.runAction(77, "extra") }
      }

    val result =
      StateTraceRunner.runDocument(
        fixtureId = fixture.id,
        bytes = fixture.buildBytes(),
        profile = faultyProfile,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height),
            frames = listOf(TraceFrameStep(0L)),
          ),
      )

    assertThat(result.diffs).isEmpty()
    assertThat(result.passed).isFalse()
    assertThat(result.referenceHostActions).isEmpty()
    assertThat(result.candidateHostActions).containsExactly(HostActionEvent.IdAction(77, "extra"))
    assertThat(result.formatSummary()).contains("[FAIL]")
    assertThat(result.formatSummary()).contains("hostActions(ref=[], cand=[IdAction(id=77")
  }

  @Test
  fun stateTraceResult_reorderedActionsOrHapticMismatch_failsWithDiagnosticSummary() {
    val idAction = HostActionEvent.IdAction(1, "meta")
    val namedAction = HostActionEvent.NamedAction("tap", "ok")

    val crossTypeReordered =
      syntheticTraceResult(
        refActions = listOf(idAction, namedAction),
        candActions = listOf(namedAction, idAction),
      )
    assertThat(crossTypeReordered.passed).isFalse()
    assertThat(crossTypeReordered.formatSummary()).contains("hostActions(")

    val hapticMismatch = syntheticTraceResult(refHaptics = listOf(1, 2), candHaptics = listOf(2, 1))
    assertThat(hapticMismatch.passed).isFalse()
    assertThat(hapticMismatch.formatSummary()).contains("haptics(ref=[1, 2], cand=[2, 1])")
  }

  @Test
  fun stateTraceResult_floatArrayNamedActionPayload_comparesByContentEquals() {
    val matching =
      syntheticTraceResult(
        refActions = listOf(HostActionEvent.NamedAction("vec", floatArrayOf(1.5f, 2.5f))),
        candActions = listOf(HostActionEvent.NamedAction("vec", floatArrayOf(1.5f, 2.5f))),
      )
    assertThat(matching.passed).isTrue()

    val mismatched =
      syntheticTraceResult(
        refActions = listOf(HostActionEvent.NamedAction("vec", floatArrayOf(1.5f, 2.5f))),
        candActions = listOf(HostActionEvent.NamedAction("vec", floatArrayOf(1.5f, 9.0f))),
      )
    assertThat(mismatched.passed).isFalse()
    assertThat(mismatched.formatSummary()).contains("[1.5, 2.5]")
    assertThat(mismatched.formatSummary()).contains("[1.5, 9.0]")
  }

  @Test
  fun filterReferenceTrace_quotedEscapesAndSpoofedTokens_preservesQuotedText() {
    val quotedPayload = """text:43="hello \"quoted\" \\ color:99=#FFFFFFFF var:5=0.0 var:6=0.0""""
    val rawTrace = "frame 0 var:5=400.0 var:6=400.0 var:42=1.0 $quotedPayload color:44=#FF112233"

    val tokens = tokenizeTrace(rawTrace)
    assertThat(tokens)
      .containsExactly(
        "frame",
        "0",
        "var:5=400.0",
        "var:6=400.0",
        "var:42=1.0",
        quotedPayload,
        "color:44=#FF112233",
      )
      .inOrder()

    val (filtered, colorIds) = filterReferenceTrace(rawTrace)
    assertThat(filtered).isEqualTo("frame 0 var:42=1.0 $quotedPayload color:44=#FF112233")
    assertThat(colorIds).containsExactly(44)
  }

  @Test
  fun runDocument_unicodeTextMeasure_matchesStandardProfileDisplayWidths() {
    val measureBytes =
      SyntheticFixtureSupport.buildDocument(200, 120, "unicodeMeasure") {
        val cjkId = addText("漢字")
        val combiningId = addText("e\u0301e\u0301e\u0301")
        val emojiId = addText("👨‍👩‍👧‍👦")
        val cjkW = textMeasure(cjkId, TextMeasure.MEASURE_WIDTH)
        val combW = textMeasure(combiningId, TextMeasure.MEASURE_WIDTH)
        val emojiW = textMeasure(emojiId, TextMeasure.MEASURE_WIDTH)
        root {
          canvas(RecordingModifier().componentId(100).size(200, 120)) {
            drawRect(0f, 0f, cjkW, 16f)
            drawRect(0f, 20f, combW, 36f)
            drawRect(0f, 40f, emojiW, 56f)
          }
        }
      }
    val measureResult =
      StateTraceRunner.runDocument(
        fixtureId = "unicode_text_measure",
        bytes = measureBytes,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(200, 120),
            frames = listOf(TraceFrameStep(0L)),
          ),
      )
    assertWithMessage("Unicode TextMeasure diverged: ${measureResult.formatSummary()}")
      .that(measureResult.passed)
      .isTrue()
    assertThat(measureResult.candidateTraces.single()).contains("=32.0")
    assertThat(measureResult.candidateTraces.single()).contains("=24.0")
    assertThat(measureResult.candidateTraces.single()).contains("=16.0")
  }

  @Test
  fun runDocument_wordWrapScrollAndZeroMaxLines_matchesStandardProfile() {
    val scrollBytes =
      SyntheticFixtureSupport.buildDocument(56, 32, "wordWrapAndMaxLinesZero") {
        // 7 cols (56px): word-wrapping "abcd efgh ijkl" produces 3 lines (48px), whereas naive
        // char-chunking would yield 2 lines (32px); maxLines=0 child must contribute 0px height.
        val wrappedTextId = textCreateId("abcd efgh ijkl")
        val hiddenTextId = textCreateId("hidden\nby\nzero")
        root {
          column(RecordingModifier().componentId(100).size(56, 32).verticalScroll()) {
            text(
              stringId = wrappedTextId,
              modifier = RecordingModifier().componentId(101).fillMaxWidth(),
              overflow = CoreText.OVERFLOW_CLIP,
              maxLines = 10,
            )
            text(
              stringId = hiddenTextId,
              modifier = RecordingModifier().componentId(102).fillMaxWidth(),
              overflow = CoreText.OVERFLOW_CLIP,
              maxLines = 0,
            )
          }
        }
      }
    val scrollResult =
      StateTraceRunner.runDocument(
        fixtureId = "word_wrap_scroll_and_zero_max_lines",
        bytes = scrollBytes,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(56, 32),
            frames = listOf(TraceFrameStep(0L)),
          ),
      )
    assertWithMessage("Word-wrap scroll diverged: ${scrollResult.formatSummary()}")
      .that(scrollResult.passed)
      .isTrue()
    assertThat(scrollResult.candidateTraces.single()).contains("=16.0")
    assertThat(scrollResult.candidateTraces.single()).contains("=48.0")
  }

  @Test
  fun runCuratedFixture_skikoMetricsAgainstStandardProfileScrollDoc_detectsFontMetricDivergence() {
    val scrollFixture = CuratedCorpusLoader.loadById("c_modifier_vertical_scroll")
    val skikoResult =
      StateTraceRunner.runCuratedFixture(
        fixture = scrollFixture,
        profile = StandardTerminalProfile(),
        config =
          StateTraceConfig(
            frames = listOf(TraceFrameStep(0L)),
            referenceTextMetrics = ReferenceTextMetrics.SKIKO,
          ),
      )

    assertThat(skikoResult.passed).isFalse()
    assertThat(skikoResult.diffs).hasSize(1)
    assertThat(skikoResult.diffs.single().candidateTrace).contains("var:43=320.0 var:44=720.0")
    assertThat(skikoResult.diffs.single().referenceTrace).contains("var:43=838.125 var:44=1238.125")
  }

  @Test
  fun stateTraceConfig_invalidStepsOrUnsupportedOverride_throwsIllegalArgument() {
    assertThrows(IllegalArgumentException::class.java) { TraceFrameStep(timeOffsetMs = -1L) }
    assertThrows(IllegalArgumentException::class.java) { StateTraceConfig(frames = emptyList()) }
    assertThrows(IllegalArgumentException::class.java) {
      StateTraceConfig(frames = listOf(TraceFrameStep(100L), TraceFrameStep(50L)))
    }
    assertThrows(IllegalArgumentException::class.java) {
      TraceStepAction.SetOverride(name = " ", value = 1f)
    }
    assertThrows(IllegalArgumentException::class.java) {
      TraceStepAction.ClearOverride(name = " ")
    }
    assertThrows(IllegalArgumentException::class.java) {
      TraceStepAction.SetOverride(name = "bad_type", value = Any())
    }
    assertThrows(IllegalArgumentException::class.java) {
      StateTraceConfig(initialOverrides = mapOf("bad_type" to Any()))
    }
    assertThrows(IllegalArgumentException::class.java) {
      TraceStepAction.Click(pixelX = Float.NaN, pixelY = 0f)
    }
  }

  private fun syntheticTraceResult(
    refActions: List<HostActionEvent> = emptyList(),
    candActions: List<HostActionEvent> = emptyList(),
    refHaptics: List<Int> = emptyList(),
    candHaptics: List<Int> = emptyList(),
  ): StateTraceResult =
    StateTraceResult(
      fixtureId = "synthetic",
      profileId = "standard",
      frameCount = 1,
      referenceTraces = listOf("frame 0"),
      candidateTraces = listOf("frame 0"),
      referenceHostActions = refActions,
      candidateHostActions = candActions,
      referenceHaptics = refHaptics,
      candidateHaptics = candHaptics,
      diffs = emptyList(),
    )

  private companion object {
    const val INJECTED_FAULT_VAR_ID: Int = 999
  }
}
