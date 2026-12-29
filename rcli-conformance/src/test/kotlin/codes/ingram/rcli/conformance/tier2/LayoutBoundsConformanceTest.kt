package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.FixtureCategory
import codes.ingram.rcli.conformance.corpus.FixturePolarity
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.conformance.tier1.TestNoOpPaintContext
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class LayoutBoundsConformanceTest {
  @Test
  fun runFullCorpus_standardProfile_passesAllEightyOneFixturesWithExactAndApproxBreakdown() {
    val suite = LayoutBoundsRunner.runFullCorpus(StandardTerminalProfile())

    assertThat(suite.profileId).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(suite.totalCount).isEqualTo(81)
    assertThat(suite.layoutDocumentCount).isEqualTo(80)
    assertThat(suite.passedCount).isEqualTo(81)
    assertThat(suite.exactMatchCount).isEqualTo(79)
    assertThat(suite.approximatedTextMatchCount).isEqualTo(2)
    assertThat(suite.failedCount).isEqualTo(0)
    assertThat(suite.passed).isTrue()
    assertThat(suite.failures).isEmpty()

    val approxResults =
      suite.results.filter { it.status == LayoutBoundsStatus.APPROXIMATED_TEXT_MATCH }
    assertThat(approxResults.map { it.fixtureId })
      .containsExactly("c_modifier_vertical_scroll", "c_text")
    for (result in approxResults) {
      assertThat(result.hasLayoutTree).isTrue()
      assertThat(result.nodeCount).isGreaterThan(0)
      assertThat(result.skikoDiffs).isNotEmpty()
      assertThat(result.skikoDiffs.map { it.kind }.distinct())
        .containsExactly(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)
      assertThat(result.fixedCellDiffs).isEmpty()
      assertThat(result.zeroSizedVisibleTextPaths).isEmpty()
      assertThat(result.formatSummary()).contains("[APPROXIMATED_TEXT_MATCH]")
    }

    val resultsById = suite.results.associateBy { it.fixtureId }
    val noLayoutResult = checkNotNull(resultsById["path_procedural_checks_all_path"])
    assertThat(noLayoutResult.hasLayoutTree).isFalse()
    assertThat(noLayoutResult.nodeCount).isEqualTo(0)
    assertThat(noLayoutResult.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(noLayoutResult.referenceDump).isEmpty()
    assertThat(noLayoutResult.candidateDump).isEmpty()

    val approxIds = setOf("c_modifier_vertical_scroll", "c_text")
    for (result in suite.results) {
      if (result.fixtureId in approxIds || result.fixtureId == "path_procedural_checks_all_path") {
        continue
      }
      assertWithMessage("Unexpected Tier 2 mismatch: ${result.formatSummary()}")
        .that(result.status)
        .isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
      assertThat(result.hasLayoutTree).isTrue()
      assertThat(result.nodeCount).isGreaterThan(0)
      assertThat(result.skikoDiffs).isEmpty()
      assertThat(result.fixedCellDiffs).isNull()
      assertThat(result.zeroSizedVisibleTextPaths).isEmpty()
      assertThat(result.candidateDump).isEqualTo(result.referenceDump)
    }
  }

  @Test
  fun runFullCorpus_zeroTolerance_passesCanonicalRoundTripIncludingFractionalWeights() {
    val suite = LayoutBoundsRunner.runFullCorpus(StandardTerminalProfile(), tolerancePx = 0f)

    assertThat(suite.passed).isTrue()
    assertThat(suite.passedCount).isEqualTo(81)
    assertThat(suite.exactMatchCount).isEqualTo(79)
    assertThat(suite.approximatedTextMatchCount).isEqualTo(2)

    val weightResult =
      checkNotNull(suite.results.firstOrNull { it.fixtureId == "c_modifier_horizontal_weight" })
    assertThat(weightResult.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(weightResult.candidateDump).contains("w=133.3")
    assertThat(weightResult.candidateDump).contains("w=266.7")
    assertThat(weightResult.candidateDump).isEqualTo(weightResult.referenceDump)
  }

  @Test
  fun runSyntheticFixture_layoutAndModifierControlPairs_passExactMatchAndDivergeFromControls() {
    val layoutFixtures =
      LayoutSyntheticFixtures.all.filter {
        it.category == FixtureCategory.LAYOUT || it.category == FixtureCategory.MODIFIER
      }
    assertThat(layoutFixtures).hasSize(30)

    val resultsById = layoutFixtures.associate { fixture ->
      val result = LayoutBoundsRunner.runSyntheticFixture(fixture)
      assertWithMessage("Layout fixture failed: ${result.formatSummary()}")
        .that(result.status)
        .isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
      fixture.id to result
    }

    val positives = layoutFixtures.filter { it.polarity == FixturePolarity.POSITIVE }
    assertThat(positives).hasSize(15)
    var distinctCount = 0
    for (positive in positives) {
      val controlId = checkNotNull(positive.pairedControlId)
      val posDump = checkNotNull(resultsById[positive.id]).candidateDump
      val negDump = checkNotNull(resultsById[controlId]).candidateDump
      if (positive.id == "modifier_clip_rect") {
        // Clipping is paint-time only and does not alter measured component geometry.
        assertThat(posDump).isEqualTo(negDump)
      } else {
        assertWithMessage("Expected distinct layout bounds for ${positive.id} vs $controlId")
          .that(posDump)
          .isNotEqualTo(negDump)
        distinctCount++
      }
    }
    assertThat(distinctCount).isEqualTo(14)
  }

  @Test
  fun runCuratedFixture_fitBoxSpaciousViewport_transitionsFromGoneExactToVisibleApproximated() {
    val fitBox = CuratedCorpusLoader.loadById("c_fit_box")

    val compactResult = LayoutBoundsRunner.runCuratedFixture(fitBox)
    assertThat(compactResult.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(compactResult.candidateDump).contains("vis=GONE")

    val spaciousResult =
      LayoutBoundsRunner.runCuratedFixture(
        fixture = fitBox,
        config = LayoutBoundsConfig(metrics = TerminalMetrics(columns = 150, rows = 75)),
      )
    assertThat(spaciousResult.status).isEqualTo(LayoutBoundsStatus.APPROXIMATED_TEXT_MATCH)
    assertThat(spaciousResult.candidateDump).contains("vis=VISIBLE")
    assertThat(spaciousResult.candidateDump).contains("type=CoreText")
    assertThat(spaciousResult.candidateDump).contains("w=48.0 h=16.0")
    val coreTextMatch =
      checkNotNull(
        Regex("""type=CoreText\b[^\n]*\bw=(\d+(?:\.\d+)?) h=(\d+(?:\.\d+)?)""")
          .find(spaciousResult.referenceDump),
      ) {
        "Expected CoreText bounds in referenceDump:\n${spaciousResult.referenceDump}"
      }
    val refWidth = coreTextMatch.groupValues[1].toFloat()
    val refHeight = coreTextMatch.groupValues[2].toFloat()
    // FreeType (Linux) and CoreText (macOS) round DejaVuSansMono metrics slightly differently.
    assertThat(refWidth).isIn(com.google.common.collect.Range.closed(520f, 560f))
    assertThat(refHeight).isIn(com.google.common.collect.Range.closed(160f, 190f))
    assertThat(spaciousResult.skikoDiffs).isNotEmpty()
    assertThat(spaciousResult.fixedCellDiffs).isEmpty()
    assertThat(spaciousResult.zeroSizedVisibleTextPaths).isEmpty()
  }

  @Test
  fun runDocument_namedOverrideChangingVisibilityAndSize_matchesReferenceAndMutatesLayoutBounds() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(240, 100, "namedLayoutOverrides") {
        val visId = Utils.idFromLong(addInteger(Component.Visibility.VISIBLE)).toInt()
        writer.setNamedVariable(visId, "box_vis", NamedVariable.INT_TYPE)
        val widthNan = addFloatConstant(60f)
        setFloatName(Utils.idFromNan(widthNan), "box_width")
        root {
          row(RecordingModifier().componentId(100).size(240, 100), RowLayout.START, RowLayout.TOP) {
            box(RecordingModifier().componentId(101).width(widthNan).height(40f).visibility(visId))
            box(RecordingModifier().componentId(102).size(40, 40))
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(240, 100)

    val visibleRes =
      LayoutBoundsRunner.runDocument(
        fixtureId = "named_override_visible",
        bytes = bytes,
        config =
          LayoutBoundsConfig(
            metrics = metrics,
            initialOverrides = mapOf("box_vis" to Component.Visibility.VISIBLE, "box_width" to 90f),
          ),
      )
    val goneRes =
      LayoutBoundsRunner.runDocument(
        fixtureId = "named_override_gone",
        bytes = bytes,
        config =
          LayoutBoundsConfig(
            metrics = metrics,
            initialOverrides = mapOf("box_vis" to Component.Visibility.GONE, "box_width" to 140f),
          ),
      )

    assertThat(visibleRes.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(goneRes.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(visibleRes.candidateDump)
      .contains("LAYOUT id=101 type=BoxLayout x=0.0 y=0.0 w=90.0 h=40.0 vis=VISIBLE")
    assertThat(visibleRes.candidateDump)
      .contains("LAYOUT id=102 type=BoxLayout x=90.0 y=0.0 w=40.0 h=40.0 vis=VISIBLE")
    assertThat(goneRes.candidateDump).contains("LAYOUT id=101 type=BoxLayout")
    assertThat(goneRes.candidateDump).contains("vis=GONE")
    assertThat(goneRes.candidateDump)
      .contains("LAYOUT id=102 type=BoxLayout x=0.0 y=0.0 w=40.0 h=40.0 vis=VISIBLE")
    assertThat(visibleRes.candidateDump).isNotEqualTo(goneRes.candidateDump)
  }

  @Test
  fun runCuratedFixture_strictSkikoModeOnWrapContentCoreText_failsWithSkikoBoundsDiffs() {
    val strictConfig = LayoutBoundsConfig(allowApproximatedTextMetrics = false)
    for (fixtureId in listOf("c_text", "c_modifier_vertical_scroll")) {
      val result =
        LayoutBoundsRunner.runCuratedFixture(
          fixture = CuratedCorpusLoader.loadById(fixtureId),
          config = strictConfig,
        )
      assertThat(result.status).isEqualTo(LayoutBoundsStatus.FAILED)
      assertThat(result.passed).isFalse()
      assertThat(result.skikoDiffs).isNotEmpty()
      assertThat(result.fixedCellDiffs).isNull()
      assertThat(result.formatSummary()).contains("[FAIL]")
    }
  }

  @Test
  fun runCuratedFixture_profileClaimingSupportedCoreText_failsWithoutApproximationFallback() {
    val baseProfile = StandardTerminalProfile()
    val textFixture = CuratedCorpusLoader.loadById("c_text")
    for (coreTextSupport in listOf(SupportLevel.SUPPORTED, SupportLevel.UNSUPPORTED)) {
      val splitProfile =
        object : TerminalProfile by baseProfile {
          override val id: String = "core-text-$coreTextSupport-layout-approx"

          override fun opcodeSupport(opcode: Int): SupportLevel =
            if (opcode == Operations.CORE_TEXT) {
              coreTextSupport
            } else {
              baseProfile.opcodeSupport(opcode)
            }
        }
      assertThat(splitProfile.opcodeSupport(Operations.LAYOUT_TEXT))
        .isEqualTo(SupportLevel.APPROXIMATED)

      val result =
        LayoutBoundsRunner.runCuratedFixture(
          fixture = textFixture,
          profile = splitProfile,
          config = LayoutBoundsConfig(allowApproximatedTextMetrics = true),
        )

      assertThat(result.status).isEqualTo(LayoutBoundsStatus.FAILED)
      assertThat(result.passed).isFalse()
      assertThat(result.skikoDiffs).isNotEmpty()
      assertThat(result.fixedCellDiffs).isNull()
    }
  }

  @Test
  fun runDocument_zeroSizedHeadlessTextPaintContext_failsAndFlagsZeroSizedVisibleTextPaths() {
    val baseProfile = StandardTerminalProfile()
    val noOpProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "headless-zero-text"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext = TestNoOpPaintContext(context)
      }
    val textFixture = CuratedCorpusLoader.loadById("c_text")

    val defaultTolResult =
      LayoutBoundsRunner.runCuratedFixture(fixture = textFixture, profile = noOpProfile)
    assertThat(defaultTolResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(defaultTolResult.passed).isFalse()
    assertThat(defaultTolResult.fixedCellDiffs).isNull()
    assertThat(defaultTolResult.zeroSizedVisibleTextPaths).containsExactly("/0/0", "/0/1").inOrder()
    assertThat(defaultTolResult.formatSummary()).contains("zeroSizedVisibleText=[/0/0, /0/1]")

    // Even an arbitrarily large tolerancePx must not mask 0x0 headless text collapse as
    // EXACT_MATCH.
    val hugeTolResult =
      LayoutBoundsRunner.runCuratedFixture(
        fixture = textFixture,
        profile = noOpProfile,
        config = LayoutBoundsConfig(tolerancePx = 1000f),
      )
    assertThat(hugeTolResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(hugeTolResult.skikoDiffs).isEmpty()
    assertThat(hugeTolResult.zeroSizedVisibleTextPaths).containsExactly("/0/0", "/0/1").inOrder()
  }

  @Test
  fun runDocument_corruptedCandidateTextWidthOnCoreTextDoc_failsFixedCellVerification() {
    val baseProfile = StandardTerminalProfile()
    val doubleWidthProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "corrupted-double-text-width"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext =
          baseProfile.createPaintContext(
            context = context,
            metrics = metrics.copy(cellPixelWidth = metrics.cellPixelWidth * 2f),
            surface = surface,
          )
      }

    val result =
      LayoutBoundsRunner.runCuratedFixture(
        fixture = CuratedCorpusLoader.loadById("c_text"),
        profile = doubleWidthProfile,
        config = LayoutBoundsConfig(allowApproximatedTextMetrics = true),
      )

    assertThat(result.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(result.passed).isFalse()
    assertThat(result.zeroSizedVisibleTextPaths).isEmpty()
    assertThat(result.skikoDiffs).isNotEmpty()
    assertThat(result.skikoDiffs.all { it.kind == LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE })
      .isTrue()
    assertThat(result.fixedCellDiffs).isNotNull()
    assertThat(result.fixedCellDiffs).isNotEmpty()
    assertThat(result.formatSummary()).contains("fixedCellDiffs=")
  }

  @Test
  fun runDocument_faultInjectedCandidateLayoutMutation_detectsVisibilityAndBoundsDivergence() {
    val visIdHolder = IntArray(1)
    val widthIdHolder = IntArray(1)
    val bytes =
      SyntheticFixtureSupport.buildDocument(240, 100, "faultLayoutMutation") {
        val visId = Utils.idFromLong(addInteger(Component.Visibility.VISIBLE)).toInt()
        visIdHolder[0] = visId
        val widthNan = addFloatConstant(60f)
        widthIdHolder[0] = Utils.idFromNan(widthNan)
        root {
          row(RecordingModifier().componentId(100).size(240, 100), RowLayout.START, RowLayout.TOP) {
            canvas(RecordingModifier().componentId(101).size(20, 20)) {
              drawRect(0f, 0f, 10f, 10f)
            }
            box(RecordingModifier().componentId(102).width(widthNan).height(40f).visibility(visId))
            box(RecordingModifier().componentId(103).size(40, 40))
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(240, 100)
    val baseProfile = StandardTerminalProfile()

    val visFaultProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "fault-vis-mutation"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext =
          TestNoOpPaintContext(context) { ctx ->
            ctx.loadInteger(visIdHolder[0], Component.Visibility.GONE)
            ctx.document?.rootLayoutComponent?.invalidateMeasure()
          }
      }
    val visResult =
      LayoutBoundsRunner.runDocument(
        fixtureId = "fault_visibility",
        bytes = bytes,
        profile = visFaultProfile,
        config = LayoutBoundsConfig(metrics = metrics),
      )
    assertThat(visResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(visResult.fixedCellDiffs).isNull()
    assertThat(visResult.skikoDiffs.map { it.kind }).contains(LayoutDiffKind.VISIBILITY_MISMATCH)

    val boundsFaultProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "fault-bounds-mutation"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext =
          TestNoOpPaintContext(context) { ctx ->
            ctx.loadFloat(widthIdHolder[0], 100f)
            ctx.document?.rootLayoutComponent?.invalidateMeasure()
          }
      }
    val boundsResult =
      LayoutBoundsRunner.runDocument(
        fixtureId = "fault_bounds",
        bytes = bytes,
        profile = boundsFaultProfile,
        config = LayoutBoundsConfig(metrics = metrics),
      )
    assertThat(boundsResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(boundsResult.fixedCellDiffs).isNull()
    assertThat(boundsResult.skikoDiffs.map { it.kind })
      .contains(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)
  }

  @Test
  fun layoutBoundsConfigAndRunner_invalidArguments_throwsIllegalArgument() {
    val validBytes = SyntheticFixtureCatalog.byId("layout_box_centered").buildBytes()

    assertFailsWith<IllegalArgumentException> { LayoutBoundsConfig(timeOffsetMs = -1L) }
    assertFailsWith<IllegalArgumentException> { LayoutBoundsConfig(tolerancePx = -0.5f) }
    assertFailsWith<IllegalArgumentException> { LayoutBoundsConfig(tolerancePx = Float.NaN) }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsConfig(tolerancePx = Float.POSITIVE_INFINITY)
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsConfig(initialOverrides = mapOf("   " to 1f))
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsConfig(initialOverrides = mapOf("bad" to Any()))
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsRunner.runDocument(fixtureId = " ", bytes = validBytes)
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsRunner.runDocument(fixtureId = "empty", bytes = ByteArray(0))
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsRunner.runFullCorpus(tolerancePx = -1f)
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutBoundsRunner.runFullCorpus(tolerancePx = Float.NaN)
    }
    assertFailsWith<ArithmeticException> {
      LayoutBoundsRunner.runDocument(
        fixtureId = "overflow",
        bytes = validBytes,
        config = LayoutBoundsConfig(initialEpochMillis = Long.MAX_VALUE, timeOffsetMs = 1L),
      )
    }
  }

  @Test
  fun layoutBoundsConfig_mutatedCallerOverridesMap_preservesValidatedSnapshot() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(240, 100, "immutableOverrideSnapshot") {
        val widthNan = addFloatConstant(60f)
        setFloatName(Utils.idFromNan(widthNan), "box_width")
        root {
          box(RecordingModifier().componentId(600).width(widthNan).height(40f))
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(240, 100)
    val callerMap = LinkedHashMap<String, Any>().apply { put("box_width", 90f) }
    val copyMap = LinkedHashMap<String, Any>().apply { put("box_width", 110f) }

    val config = LayoutBoundsConfig(metrics = metrics, initialOverrides = callerMap)
    val copiedSame = config.copy(timeOffsetMs = 0L)
    val copiedNew = config.copy(initialOverrides = copyMap)

    callerMap["box_width"] = 150f
    callerMap["   "] = 1f
    callerMap["bad_type"] = Any()
    copyMap["box_width"] = 170f
    copyMap["bad_copy"] = Any()

    assertThat(config.initialOverrides).containsExactly("box_width", 90f)
    assertThat(copiedSame.initialOverrides).containsExactly("box_width", 90f)
    assertThat(copiedNew.initialOverrides).containsExactly("box_width", 110f)
    assertFailsWith<UnsupportedOperationException> {
      (config.initialOverrides as MutableMap<*, *>).clear()
    }
    assertFailsWith<UnsupportedOperationException> {
      (copiedNew.initialOverrides as MutableMap<*, *>).clear()
    }
    assertFailsWith<IllegalArgumentException> {
      config.copy(initialOverrides = mapOf(" " to 1f))
    }

    val origResult = LayoutBoundsRunner.runDocument("snapshot_orig", bytes, config = config)
    val copyResult = LayoutBoundsRunner.runDocument("snapshot_copy", bytes, config = copiedNew)
    assertThat(origResult.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(origResult.candidateDump).contains("w=90.0 h=40.0")
    assertThat(copyResult.status).isEqualTo(LayoutBoundsStatus.EXACT_MATCH)
    assertThat(copyResult.candidateDump).contains("w=110.0 h=40.0")

    val negZero = LayoutBoundsConfig(tolerancePx = -0.0f)
    val posZero = LayoutBoundsConfig(tolerancePx = 0.0f)
    assertThat(negZero).isEqualTo(posZero)
    assertThat(negZero.hashCode()).isEqualTo(posZero.hashCode())
  }

  @Test
  fun runDocument_invisibleAndGoneAndNewlineCoreText_matchesFixedCellApproximation() {
    val metrics = StateTraceRunner.metricsForViewport(240, 120)
    val config = LayoutBoundsConfig(metrics = metrics)
    val baseProfile = StandardTerminalProfile()

    for ((id, vis, expectedVis) in
      listOf(
        Triple("invisible_wrap_text", Component.Visibility.INVISIBLE, "vis=INVISIBLE"),
        Triple("gone_wrap_text", Component.Visibility.GONE, "vis=GONE"),
      )) {
      val docBytes = buildWrapCoreTextDoc(text = "Hello $id", visibility = vis)
      val okResult = LayoutBoundsRunner.runDocument(id, docBytes, baseProfile, config)
      assertWithMessage("Expected APPROXIMATED_TEXT_MATCH for $id: ${okResult.formatSummary()}")
        .that(okResult.status)
        .isEqualTo(LayoutBoundsStatus.APPROXIMATED_TEXT_MATCH)
      assertThat(okResult.candidateDump).contains(expectedVis)
      assertThat(okResult.skikoDiffs).isNotEmpty()
      assertThat(okResult.fixedCellDiffs).isEmpty()
      assertThat(okResult.zeroSizedVisibleTextPaths).isEmpty()

      // Negative control: mutating the sibling BoxLayout width must still FAIL via fixedCellDiffs.
      val brokenSiblingProfile =
        object : TerminalProfile by baseProfile {
          override val id: String = "broken-sibling-$id"

          override fun createPaintContext(
            context: RemoteContext,
            metrics: TerminalMetrics,
            surface: TerminalSurfaceWriter,
          ): PaintContext {
            context.setNamedFloatOverride("sibling_width", 110f)
            return baseProfile.createPaintContext(context, metrics, surface)
          }
        }
      val brokenResult =
        LayoutBoundsRunner.runDocument("${id}_broken", docBytes, brokenSiblingProfile, config)
      assertThat(brokenResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
      assertThat(brokenResult.fixedCellDiffs).isNotNull()
      assertThat(brokenResult.fixedCellDiffs).isNotEmpty()
      assertThat(brokenResult.fixedCellDiffs!!.map { it.kind })
        .contains(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)
    }

    val newlineBytes = buildWrapCoreTextDoc(text = "\n", visibility = Component.Visibility.VISIBLE)
    val newlineResult =
      LayoutBoundsRunner.runDocument("newline_wrap_text", newlineBytes, baseProfile, config)
    assertWithMessage(
        "Expected APPROXIMATED_TEXT_MATCH for newline: ${newlineResult.formatSummary()}",
      )
      .that(newlineResult.status)
      .isEqualTo(LayoutBoundsStatus.APPROXIMATED_TEXT_MATCH)
    assertThat(newlineResult.candidateDump).contains("w=0.0 h=32.0 vis=VISIBLE")
    assertThat(newlineResult.skikoDiffs).isNotEmpty()
    assertThat(newlineResult.fixedCellDiffs).isEmpty()
    assertThat(newlineResult.zeroSizedVisibleTextPaths).isEmpty()
  }

  @Test
  fun runDocument_zeroSizedInvisibleTextAtLargeTolerance_failsWithZeroSizedPaths() {
    val metrics = StateTraceRunner.metricsForViewport(240, 120)
    val largeTolConfig = LayoutBoundsConfig(metrics = metrics, tolerancePx = 1000f)
    val baseProfile = StandardTerminalProfile()
    val noOpProfile =
      object : TerminalProfile by baseProfile {
        override val id: String = "headless-zero-invisible-text"

        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext = TestNoOpPaintContext(context)
      }

    val invisibleBytes =
      buildWrapCoreTextDoc(
        text = "Hello Invisible Child",
        visibility = Component.Visibility.INVISIBLE,
      )
    val invisibleResult =
      LayoutBoundsRunner.runDocument("zero_invisible", invisibleBytes, noOpProfile, largeTolConfig)
    assertThat(invisibleResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(invisibleResult.skikoDiffs).isEmpty()
    assertThat(invisibleResult.fixedCellDiffs).isNull()
    assertThat(invisibleResult.zeroSizedVisibleTextPaths).containsExactly("/0/0")

    val newlineBytes = buildWrapCoreTextDoc(text = "\n", visibility = Component.Visibility.VISIBLE)
    val newlineResult =
      LayoutBoundsRunner.runDocument("zero_newline", newlineBytes, noOpProfile, largeTolConfig)
    assertThat(newlineResult.status).isEqualTo(LayoutBoundsStatus.FAILED)
    assertThat(newlineResult.skikoDiffs).isEmpty()
    assertThat(newlineResult.fixedCellDiffs).isNull()
    assertThat(newlineResult.zeroSizedVisibleTextPaths).containsExactly("/0/0")
  }
}

private fun buildWrapCoreTextDoc(text: String, visibility: Int): ByteArray =
  SyntheticFixtureSupport.buildDocument(240, 120, "wrapCoreText") {
    val textId = textCreateId(text)
    val styleId =
      addTextStyle(
        color = 0xFF111111.toInt(),
        fontSize = 16f,
        textAlign = CoreText.TEXT_ALIGN_LEFT,
        overflow = CoreText.OVERFLOW_CLIP,
        maxLines = 4,
      )
    val visId = Utils.idFromLong(addInteger(visibility)).toInt()
    val siblingWidthNan = addFloatConstant(60f)
    setFloatName(Utils.idFromNan(siblingWidthNan), "sibling_width")
    root {
      column(
        RecordingModifier().componentId(530).size(240, 120),
        ColumnLayout.START,
        ColumnLayout.TOP,
      ) {
        textComponent(RecordingModifier().componentId(531).visibility(visId), textId, styleId) {}
        box(RecordingModifier().componentId(532).width(siblingWidthNan).height(40f))
      }
    }
  }
