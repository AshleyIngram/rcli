package codes.ingram.rcli.conformance.tier3

import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.creation.modifiers.RecordingModifier
import androidx.compose.remote.creation.modifiers.RectShape
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class StandardTier3ConformanceTest {
  @Test
  fun runFullCorpus_standardProfileTruecolor_passesAllEightyOneFixtures() {
    val suite = StandardTier3Runner.runFullCorpus(StandardTerminalProfile())

    assertThat(suite.profileId).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(suite.totalCount).isEqualTo(81)
    for (result in suite.results) {
      assertWithMessage("Tier 3 failure: ${result.formatSummary()}").that(result.passed).isTrue()
      assertThat(result.malformedSequences).isEmpty()
      assertThat(result.outOfBoundsCursorMoves).isEmpty()
      assertThat(result.gridMatchesSource).isTrue()
      assertThat(result.missingVisibleTexts).isEmpty()
      assertThat(result.unexpectedHiddenTexts).isEmpty()
      assertThat(result.regionMismatches).isEmpty()
    }
    assertThat(suite.passedCount).isEqualTo(81)
    assertThat(suite.failedCount).isEqualTo(0)
    assertThat(suite.passed).isTrue()
    assertThat(suite.failures).isEmpty()
  }

  @Test
  fun runFullCorpus_ansi256AndAnsi16Profiles_emitValidZeroMalformedStreams() {
    for (level in listOf(AnsiLevel.ANSI256, AnsiLevel.ANSI16)) {
      val profile = StandardTerminalProfile(ansiLevel = level)
      val suite = StandardTier3Runner.runFullCorpus(profile)
      assertWithMessage("Tier 3 failures for $level: ${suite.failures.map { it.formatSummary() }}")
        .that(suite.passed)
        .isTrue()
      assertThat(suite.passedCount).isEqualTo(81)
    }
  }

  @Test
  fun runDocument_visibleAndGoneText_preservesReadingOrderAndOmitsGoneText() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(240, 128, "tier3VisibleGoneText") {
        val goneId = Utils.idFromLong(addInteger(Component.Visibility.GONE)).toInt()
        root {
          column(
            RecordingModifier().componentId(100).size(240, 128),
            ColumnLayout.START,
            ColumnLayout.TOP,
          ) {
            text(
              "ALPHA",
              RecordingModifier().componentId(101),
              color = 0xFFFFFFFF.toInt(),
              fontSize = 16f,
            )
            text(
              "SECRET_GONE",
              RecordingModifier().componentId(102).visibility(goneId),
              color = 0xFFFFFFFF.toInt(),
              fontSize = 16f,
            )
            text(
              "OMEGA",
              RecordingModifier().componentId(103),
              color = 0xFFFFFFFF.toInt(),
              fontSize = 16f,
            )
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(240, 128)
    val result =
      StandardTier3Runner.runDocument(
        fixtureId = "tier3_visible_gone",
        bytes = bytes,
        config =
          StandardTier3Config(
            metrics = metrics,
            expectedVisibleTexts = listOf("ALPHA", "OMEGA"),
            expectedAbsentTexts = listOf("SECRET_GONE"),
          ),
      )

    assertWithMessage(result.formatSummary()).that(result.passed).isTrue()
    assertThat(result.plainText).contains("ALPHA")
    assertThat(result.plainText).contains("OMEGA")
    assertThat(result.plainText).doesNotContain("SECRET_GONE")
    assertThat(result.plainText.indexOf("ALPHA")).isLessThan(result.plainText.indexOf("OMEGA"))
  }

  @Test
  fun runDocument_clippedOutText_omitsClippedTextFromVirtualTerminal() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(240, 96, "tier3ClippedText") {
        root {
          column(
            RecordingModifier().componentId(200).size(240, 32).clip(RectShape(0f, 0f, 240f, 32f)),
            ColumnLayout.START,
            ColumnLayout.TOP,
          ) {
            text(
              "INSIDE",
              RecordingModifier().componentId(201).size(240, 32),
              color = 0xFFFFFFFF.toInt(),
              fontSize = 16f,
            )
            text(
              "OUTSIDE_CLIP",
              RecordingModifier().componentId(202).size(240, 32),
              color = 0xFFFFFFFF.toInt(),
              fontSize = 16f,
            )
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(240, 96)
    val result =
      StandardTier3Runner.runDocument(
        fixtureId = "tier3_clipped_text",
        bytes = bytes,
        config =
          StandardTier3Config(
            metrics = metrics,
            expectedVisibleTexts = listOf("INSIDE"),
            expectedAbsentTexts = listOf("OUTSIDE_CLIP"),
          ),
      )

    assertWithMessage(result.formatSummary()).that(result.passed).isTrue()
    assertThat(result.plainText).contains("INSIDE")
    assertThat(result.plainText).doesNotContain("OUTSIDE_CLIP")
  }

  @Test
  fun runDocument_backgroundAndBorderComponents_coverExpectedCellBoundsWithinOneCell() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(160, 128, "tier3Regions") {
        root {
          column(
            RecordingModifier().componentId(300).size(160, 128),
            ColumnLayout.START,
            ColumnLayout.TOP,
          ) {
            box(
              RecordingModifier().componentId(301).size(80, 48).background(0xFF224488.toInt()),
            )
            box(
              RecordingModifier()
                .componentId(302)
                .size(96, 48)
                .border(2f, 0f, 0xFFEEEEEE.toInt(), 0),
            )
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(160, 128)
    val result =
      StandardTier3Runner.runDocument(
        fixtureId = "tier3_regions",
        bytes = bytes,
        config = StandardTier3Config(metrics = metrics, regionToleranceCells = 1),
      )

    assertWithMessage(result.formatSummary()).that(result.passed).isTrue()
    assertThat(result.regionMismatches).isEmpty()
  }

  @Test
  fun runDocument_unpaintedBackgroundAndBorder_failsRegionFidelity() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(160, 128, "tier3UnpaintedRegions") {
        root {
          column(
            RecordingModifier().componentId(310).size(160, 128),
            ColumnLayout.START,
            ColumnLayout.TOP,
          ) {
            box(RecordingModifier().componentId(311).size(80, 48).background(0xFF224488.toInt()))
            box(
              RecordingModifier()
                .componentId(312)
                .size(96, 48)
                .border(2f, 0f, 0xFFEEEEEE.toInt(), 0),
            )
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(160, 128)
    val baseProfile = StandardTerminalProfile()
    val noOpProfile =
      object : codes.ingram.rcli.core.profile.TerminalProfile by baseProfile {
        override fun createPaintContext(
          context: androidx.compose.remote.core.RemoteContext,
          metrics: codes.ingram.rcli.core.surface.TerminalMetrics,
          surface: codes.ingram.rcli.core.surface.TerminalSurfaceWriter,
        ): androidx.compose.remote.core.PaintContext =
          codes.ingram.rcli.conformance.tier1.TestNoOpPaintContext(context)
      }

    val result =
      StandardTier3Runner.runDocument(
        fixtureId = "tier3_unpainted_regions",
        bytes = bytes,
        profile = noOpProfile,
        config = StandardTier3Config(metrics = metrics, regionToleranceCells = 1),
      )

    assertThat(result.passed).isFalse()
    assertThat(result.regionMismatches).hasSize(2)
    assertThat(result.formatSummary()).contains("regionMismatches=")
  }

  @Test
  fun runDocument_missingExpectedTextOrLeakedHiddenText_failsSemanticChecks() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(160, 64, "tier3NegativeControl") {
        root {
          box(RecordingModifier().componentId(400).size(160, 64)) {
            text(
              "VISIBLE_WORD",
              RecordingModifier().componentId(401),
              color = 0xFFFFFFFF.toInt(),
              fontSize = 16f,
            )
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(160, 64)
    val result =
      StandardTier3Runner.runDocument(
        fixtureId = "tier3_negative_control",
        bytes = bytes,
        config =
          StandardTier3Config(
            metrics = metrics,
            expectedVisibleTexts = listOf("NONEXISTENT_TOKEN"),
            expectedAbsentTexts = listOf("VISIBLE_WORD"),
          ),
      )

    assertThat(result.passed).isFalse()
    assertThat(result.missingVisibleTexts).containsExactly("NONEXISTENT_TOKEN")
    assertThat(result.unexpectedHiddenTexts).containsExactly("VISIBLE_WORD")
    assertThat(result.formatSummary()).contains("[FAIL]")
  }

  @Test
  fun standardFrameEmitter_incrementalDiffFeedIntoVirtualTerminal_matchesFullFrameSnapshot() {
    val fixture = SyntheticFixtureCatalog.byId("modifier_visibility_gone")
    val metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height)
    val profile = StandardTerminalProfile()
    val clock = FakeRemoteClock()
    val player =
      TerminalDocumentPlayer(profile = profile, clock = clock).apply {
        setViewport(metrics)
        setTheme(TerminalTheme.DARK)
        load(fixture.buildBytes())
      }
    val frame1 = player.renderFrame().frame
    val frame2 =
      player
        .apply {
          load(SyntheticFixtureCatalog.byId("modifier_visibility_visible").buildBytes())
        }
        .renderFrame()
        .frame

    val emitter = StandardFrameEmitter(ansiLevel = profile.ansiLevel)
    val vt = AnsiVirtualTerminal(metrics.columns, metrics.rows)
    vt.feed(emitter.emitFull(frame1))
    vt.feed(emitter.emitDiff(frame1, frame2))

    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.outOfBoundsCursorMoves).isEmpty()
    val fullVt = AnsiVirtualTerminal(metrics.columns, metrics.rows)
    fullVt.feed(emitter.emitFull(frame2))
    assertThat(vt.snapshot()).isEqualTo(fullVt.snapshot())
  }

  @Test
  fun runDocumentAndConfig_invalidArguments_throwsIllegalArgument() {
    val validBytes = SyntheticFixtureCatalog.byId("layout_box_centered").buildBytes()
    assertFailsWith<IllegalArgumentException> { StandardTier3Config(timeOffsetMs = -1L) }
    assertFailsWith<IllegalArgumentException> { StandardTier3Config(regionToleranceCells = -1) }
    assertFailsWith<IllegalArgumentException> {
      StandardTier3Runner.runDocument(fixtureId = " ", bytes = validBytes)
    }
    assertFailsWith<IllegalArgumentException> {
      StandardTier3Runner.runDocument(fixtureId = "empty", bytes = ByteArray(0))
    }
  }
}
