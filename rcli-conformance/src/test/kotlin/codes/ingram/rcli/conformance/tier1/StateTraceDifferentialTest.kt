package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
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
  fun runCuratedFixture_allTwentyFiveCuratedFixtures_matchesReferenceAcrossMultipleFrames() {
    val fixtures = CuratedCorpusLoader.loadAll()
    assertThat(fixtures).hasSize(25)

    val profile = StandardTerminalProfile()
    val resultsById = LinkedHashMap<String, StateTraceResult>(fixtures.size)
    for (fixture in fixtures) {
      val result = StateTraceRunner.runCuratedFixture(fixture, profile)
      resultsById[fixture.id] = result
      assertWithMessage("Curated fixture '${fixture.id}' diverged: ${result.diffs}")
        .that(result.passed)
        .isTrue()
      assertThat(result.frameCount).isEqualTo(StateTraceRunner.DEFAULT_FRAMES.size)
      assertThat(result.candidateTraces).isEqualTo(result.referenceTraces)
    }

    val animatedResult = checkNotNull(resultsById["simple_java_anim"])
    val frame0Body = animatedResult.candidateTraces.first().substringAfter("frame 0 ")
    val frame4Body = animatedResult.candidateTraces.last().substringAfter("frame 4 ")
    assertThat(frame4Body).isNotEqualTo(frame0Body)
  }

  @Test
  fun runSyntheticFixture_allFiftySixSyntheticFixtures_matchesReferenceAcrossMultipleFrames() {
    val fixtures = SyntheticFixtureCatalog.all
    assertThat(fixtures).hasSize(56)

    val profile = StandardTerminalProfile()
    for (fixture in fixtures) {
      val result = StateTraceRunner.runSyntheticFixture(fixture, profile)
      assertWithMessage("Synthetic fixture '${fixture.id}' diverged: ${result.diffs}")
        .that(result.passed)
        .isTrue()
      assertThat(result.frameCount).isEqualTo(StateTraceRunner.DEFAULT_FRAMES.size)
      assertThat(result.candidateTraces).isEqualTo(result.referenceTraces)
    }
  }

  @Test
  fun runFullCorpus_standardProfile_passesAllEightyOneFixtures() {
    val suite = StateTraceRunner.runFullCorpus(StandardTerminalProfile())

    assertThat(suite.profileId).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(suite.totalCount).isEqualTo(81)
    assertThat(suite.passedCount).isEqualTo(81)
    assertThat(suite.passed).isTrue()
    assertThat(suite.failures).isEmpty()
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
                  TraceStepAction.ClearOverride(
                    ExpressionAndStateFixtures.NAMED_FLOAT_VAR,
                    ClearOverrideKind.FLOAT,
                  ),
                  TraceStepAction.ClearOverride(
                    ExpressionAndStateFixtures.NAMED_STRING_VAR,
                    ClearOverrideKind.STRING,
                  ),
                ),
            ),
          ),
      )

    val result = StateTraceRunner.runSyntheticFixture(fixture, config = config)

    assertWithMessage("Named overrides trace diverged: ${result.diffs}")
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

    assertWithMessage("Active click fixture diverged: ${activeResult.diffs}")
      .that(activeResult.passed)
      .isTrue()
    assertWithMessage("Inert click control diverged: ${inertResult.diffs}")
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

    assertWithMessage("Adaptive theme fixture diverged: ${adaptiveResult.diffs}")
      .that(adaptiveResult.passed)
      .isTrue()
    assertWithMessage("Static theme control diverged: ${staticResult.diffs}")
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

      assertWithMessage("Positive fixture '$positiveId' failed parity: ${positiveResult.diffs}")
        .that(positiveResult.passed)
        .isTrue()
      assertWithMessage("Control fixture '$controlId' failed parity: ${controlResult.diffs}")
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
      TraceStepAction.SetOverride(name = "bad_type", value = Any())
    }
    assertThrows(IllegalArgumentException::class.java) {
      StateTraceConfig(initialOverrides = mapOf("bad_type" to Any()))
    }
    assertThrows(IllegalArgumentException::class.java) {
      TraceStepAction.Click(pixelX = Float.NaN, pixelY = 0f)
    }
  }

  private companion object {
    const val INJECTED_FAULT_VAR_ID: Int = 999
  }
}
