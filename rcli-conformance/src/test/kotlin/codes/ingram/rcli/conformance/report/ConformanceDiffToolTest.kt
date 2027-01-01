package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.conformance.schema.OperationSchemaEntry
import codes.ingram.rcli.conformance.schema.OperationsSchema
import codes.ingram.rcli.core.profile.SupportLevel
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConformanceDiffToolTest {
  private val miniSchema =
    OperationsSchema(
      schemaVersion = "1.0.0",
      targetApiLevel = 8,
      operations =
        listOf(
          OperationSchemaEntry(
            id = 0,
            name = "Header",
            category = "Structure",
            profiles = listOf("baseline"),
          ),
          OperationSchemaEntry(
            id = 42,
            name = "DrawRect",
            category = "Canvas",
            profiles = listOf("baseline"),
          ),
          OperationSchemaEntry(
            id = 239,
            name = "CoreText",
            category = "Layout",
            profiles = listOf("androidx"),
          ),
        ),
    )

  private fun baselineReport(): ConformanceReport =
    ConformanceReportGenerator.buildReport(
      schema = miniSchema,
      profileClassifiers =
        mapOf(
          "standard" to
            { id ->
              when (id) {
                0 -> SupportLevel.SUPPORTED
                239 -> SupportLevel.APPROXIMATED
                else -> SupportLevel.UNSUPPORTED
              }
            },
        ),
      tiers = listOf(TierSummary("Tier 0", "Audit", passed = 2, total = 3, status = "ACTIVE")),
      gitSha = "base123",
      generatedAtIso = "2026-12-22T00:00:00Z",
    )

  @Test
  fun diff_sameAndImprovedReports_reportsNoRegressions() {
    val baseline = baselineReport()

    // Negative control: diffing against itself yields zero deltas and no regressions.
    val sameDelta = ConformanceDiffTool.diff(baseline, baseline)
    assertThat(sameDelta.hasBaseline).isTrue()
    assertThat(sameDelta.hasRegressions).isFalse()
    assertThat(sameDelta.profileDeltas.single().supportedDelta).isEqualTo(0)
    assertThat(sameDelta.profileDeltas.single().newlySupported).isEmpty()
    assertThat(sameDelta.profileDeltas.single().newlyRegressed).isEmpty()

    // Improvement: DrawRect UNSUPPORTED -> APPROXIMATED, CoreText APPROXIMATED -> SUPPORTED.
    val improved =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          mapOf(
            "standard" to
              { id ->
                when (id) {
                  0,
                  239 -> SupportLevel.SUPPORTED
                  else -> SupportLevel.APPROXIMATED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "ACTIVE")),
        gitSha = "head456",
        generatedAtIso = "2026-12-22T01:00:00Z",
      )
    val improvedDelta = ConformanceDiffTool.diff(baseline, improved)
    assertThat(improvedDelta.hasRegressions).isFalse()
    assertThat(improvedDelta.profileDeltas.single().supportedDelta).isEqualTo(1)
    assertThat(improvedDelta.profileDeltas.single().newlySupported)
      .containsExactly(
        "DrawRect (42): UNSUPPORTED -> APPROXIMATED",
        "CoreText (239): APPROXIMATED -> SUPPORTED",
      )
    assertThat(improvedDelta.tierDeltas.single().passedDelta).isEqualTo(1)
    assertThat(improvedDelta.tierDeltas.single().failedDelta).isEqualTo(-1)

    val improvedMd = ConformanceDiffTool.renderMarkdown(improvedDelta, improved)
    assertThat(improvedMd).contains("### Newly Supported / Improved Opcodes")
    assertThat(improvedMd).doesNotContain("Conformance regressions detected")
    assertThat(improvedMd).doesNotContain("### Regressed Opcodes")
  }

  @Test
  fun diff_supportedDowngradedToApproximated_flagsRegressionInMarkdown() {
    val baseline = baselineReport()
    val downgraded =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          mapOf(
            "standard" to
              { id ->
                when (id) {
                  0,
                  239 -> SupportLevel.APPROXIMATED
                  else -> SupportLevel.UNSUPPORTED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 2, total = 3, status = "ACTIVE")),
        gitSha = "deg789",
        generatedAtIso = "2026-12-22T02:00:00Z",
      )
    val downgradedDelta = ConformanceDiffTool.diff(baseline, downgraded)
    assertThat(downgradedDelta.hasRegressions).isTrue()
    assertThat(downgradedDelta.profileDeltas.single().newlyRegressed)
      .containsExactly("Header (0): SUPPORTED -> APPROXIMATED")

    val md = ConformanceDiffTool.renderMarkdown(downgradedDelta, downgraded)
    assertThat(md).contains("<!-- rcli-conformance-report -->")
    assertThat(md).contains("Conformance regressions detected")
    assertThat(md).contains("### Regressed Opcodes")
    assertThat(md).contains("- `standard`: Header (0): SUPPORTED -> APPROXIMATED")
  }

  @Test
  fun diff_nullBaseline_returnsZeroDeltasAndBaselineLabels() {
    val current =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers = mapOf("standard" to { SupportLevel.SUPPORTED }),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "ACTIVE")),
        gitSha = "first000",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    val delta = ConformanceDiffTool.diff(baseline = null, current = current)
    assertThat(delta.hasBaseline).isFalse()
    assertThat(delta.hasRegressions).isFalse()
    val profile = delta.profileDeltas.single()
    assertThat(profile.currentSupported).isEqualTo(3)
    assertThat(profile.supportedDelta).isEqualTo(0)
    assertThat(profile.approximatedDelta).isEqualTo(0)
    assertThat(profile.unsupportedDelta).isEqualTo(0)
    val tier = delta.tierDeltas.single()
    assertThat(tier.passedDelta).isEqualTo(0)
    assertThat(tier.totalDelta).isEqualTo(0)
    assertThat(tier.failedDelta).isEqualTo(0)

    val md = ConformanceDiffTool.renderMarkdown(delta, current)
    assertThat(md).contains("3 (baseline)")
    assertThat(md).contains("| Tier 0 | Audit | 3 / 3 | baseline | baseline |")
    assertThat(md).doesNotContain("Conformance regressions detected")
  }

  @Test
  fun diff_removedProfileAndRemovedOpcodes_flagsOnlyTrueRegressions() {
    val base =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to { SupportLevel.UNSUPPORTED },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 10, total = 10, status = "ACTIVE")),
        gitSha = "base",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    // Removing even an all-UNSUPPORTED profile alone flags a regression and labels (removed).
    val withoutKitty = base.copy(profiles = base.profiles.filter { it.profileId != "kitty" })
    val removedProfileDelta = ConformanceDiffTool.diff(base, withoutKitty)
    assertThat(removedProfileDelta.hasRegressions).isTrue()
    assertThat(removedProfileDelta.profileDeltas.first { it.profileId == "kitty" }.removed).isTrue()
    assertThat(ConformanceDiffTool.renderMarkdown(removedProfileDelta, withoutKitty))
      .contains("`kitty` (removed)")

    // Negative control: removing an UNSUPPORTED opcode does NOT trigger a regression.
    val dropUnsupportedSchema =
      miniSchema.copy(operations = miniSchema.operations.filter { it.id != 42 })
    val dropUnsupported =
      ConformanceReportGenerator.buildReport(
        schema = dropUnsupportedSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to { SupportLevel.UNSUPPORTED },
          ),
        tiers = base.tiers,
        gitSha = "drop-unsup",
        generatedAtIso = "2026-12-22T01:00:00Z",
      )
    val dropUnsupDelta = ConformanceDiffTool.diff(base, dropUnsupported)
    assertThat(dropUnsupDelta.hasRegressions).isFalse()
    assertThat(dropUnsupDelta.profileDeltas.flatMap { it.newlyRegressed }).isEmpty()

    // Positive control: removing a SUPPORTED opcode alone triggers a regression.
    val dropSupportedSchema =
      miniSchema.copy(operations = miniSchema.operations.filter { it.id != 0 })
    val dropSupported =
      ConformanceReportGenerator.buildReport(
        schema = dropSupportedSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to { SupportLevel.UNSUPPORTED },
            "kitty" to { SupportLevel.UNSUPPORTED },
          ),
        tiers = base.tiers,
        gitSha = "drop-sup",
        generatedAtIso = "2026-12-22T01:00:00Z",
      )
    val dropSupDelta = ConformanceDiffTool.diff(base, dropSupported)
    assertThat(dropSupDelta.hasRegressions).isTrue()
    assertThat(dropSupDelta.profileDeltas.first { it.profileId == "standard" }.newlyRegressed)
      .containsExactly("Header (0): SUPPORTED -> REMOVED")
  }

  @Test
  fun diff_removedAddedAndFailingTiers_surfacesFailedDeltaInMarkdown() {
    val base =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers = mapOf("standard" to { SupportLevel.UNSUPPORTED }),
        tiers =
          listOf(
            TierSummary("Tier 0", "Audit", passed = 10, total = 10, status = "ACTIVE"),
            TierSummary("Tier 1", "Trace", passed = 0, total = 0, status = "PENDING"),
          ),
        gitSha = "base",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    // Removing even a 0/0 PENDING tier alone flags a regression and labels (removed).
    val withoutTier1 = base.copy(tiers = base.tiers.filter { it.tierId != "Tier 1" })
    val removedTierDelta = ConformanceDiffTool.diff(base, withoutTier1)
    assertThat(removedTierDelta.hasRegressions).isTrue()
    assertThat(removedTierDelta.tierDeltas.first { it.tierId == "Tier 1" }.removed).isTrue()
    assertThat(ConformanceDiffTool.renderMarkdown(removedTierDelta, withoutTier1))
      .contains("Trace (removed)")

    // Adding a passing new tier is not a regression; adding a failing new tier IS.
    val newPassingTier =
      base.copy(
        tiers =
          base.tiers + TierSummary("Tier 2", "Layout", passed = 5, total = 5, status = "ACTIVE"),
      )
    val newPassingDelta = ConformanceDiffTool.diff(base, newPassingTier)
    assertThat(newPassingDelta.hasRegressions).isFalse()
    assertThat(newPassingDelta.tierDeltas.first { it.tierId == "Tier 2" }.added).isTrue()
    assertThat(ConformanceDiffTool.renderMarkdown(newPassingDelta, newPassingTier))
      .contains("Layout (new)")

    val newFailingTier =
      base.copy(
        tiers =
          base.tiers + TierSummary("Tier 2", "Layout", passed = 3, total = 5, status = "ACTIVE"),
      )
    val newFailingDelta = ConformanceDiffTool.diff(base, newFailingTier)
    assertThat(newFailingDelta.hasRegressions).isTrue()
    assertThat(newFailingDelta.tierDeltas.first { it.tierId == "Tier 2" }.failedDelta).isEqualTo(2)

    // New failures in existing tier (10/10 -> 10/12) flag regression and surface Failed Δ in MD.
    val addedFailing =
      base.copy(
        tiers =
          listOf(
            TierSummary("Tier 0", "Audit", passed = 10, total = 12, status = "ACTIVE"),
            TierSummary("Tier 1", "Trace", passed = 0, total = 0, status = "PENDING"),
          ),
      )
    val addedFailingDelta = ConformanceDiffTool.diff(base, addedFailing)
    assertThat(addedFailingDelta.hasRegressions).isTrue()
    val failingMd = ConformanceDiffTool.renderMarkdown(addedFailingDelta, addedFailing)
    assertThat(failingMd).contains("Conformance regressions detected")
    assertThat(failingMd).contains("| Tier 0 | Audit | 10 / 12 | 0 | +2 |")

    // Negative control: 10/10 -> 12/12 passing tests is NOT a regression.
    val addedPassing =
      base.copy(
        tiers =
          listOf(
            TierSummary("Tier 0", "Audit", passed = 12, total = 12, status = "ACTIVE"),
            TierSummary("Tier 1", "Trace", passed = 0, total = 0, status = "PENDING"),
          ),
      )
    assertThat(ConformanceDiffTool.diff(base, addedPassing).hasRegressions).isFalse()
  }

  @Test
  fun readReportOrNull_validUnknownKeysMissingOrDir_loadsOrReturnsNull(
    @TempDir tempDir: Path,
  ) {
    assertThat(ConformanceDiffTool.readReportOrNull(null)).isNull()
    assertThat(ConformanceDiffTool.readReportOrNull(tempDir.resolve("missing.json"))).isNull()
    assertThat(ConformanceDiffTool.readReportOrNull(tempDir)).isNull()

    val report =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "PASS")),
        gitSha = "rt123",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )
    ConformanceReportGenerator.writeReportBundle(report, tempDir, previews = emptyList())
    val jsonPath = tempDir.resolve("conformance-report.json")
    assertThat(ConformanceDiffTool.readReportOrNull(jsonPath)).isEqualTo(report)

    // Forward compatibility: unknown JSON fields must be ignored cleanly.
    val withExtraKey = Files.readString(jsonPath).replaceFirst("{", "{\"futureField\": 42,")
    val forwardCompatPath = tempDir.resolve("forward-compat.json")
    Files.writeString(forwardCompatPath, withExtraKey)
    assertThat(ConformanceDiffTool.readReportOrNull(forwardCompatPath)).isEqualTo(report)
  }

  @Test
  fun diff_waveZeroBaselineJsonToLiveWaveOneReport_deserializesCleanlyWithZeroRegressions(
    @TempDir tempDir: Path,
  ) {
    val wave0Baseline =
      ConformanceReportGenerator.buildReport(
        profileClassifiers =
          linkedMapOf(
            "standard" to { SupportLevel.UNSUPPORTED },
            "kitty" to { SupportLevel.UNSUPPORTED },
          ),
        tiers =
          listOf(
            TierSummary("Tier 0", "Schema & Opcode Audit", 174, 174, "ACTIVE"),
            TierSummary("Tier 1", "State-Trace Differential", 0, 0, "PENDING (Wave 1)"),
            TierSummary("Tier 2", "Layout-Tree Bounds", 0, 0, "PENDING (Wave 1)"),
            TierSummary("Tier 3", "Visual & VT100 Parity", 0, 0, "PENDING (Wave 3)"),
            TierSummary("Tier 4", "Interactive Input & Focus", 0, 0, "PENDING (Wave 3)"),
          ),
        gitSha = "wave0base",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )
    ConformanceReportGenerator.writeReportBundle(
      wave0Baseline,
      tempDir,
      previews = emptyList(),
      kittyPreviews = emptyList(),
    )
    val loadedBaseline =
      checkNotNull(
        ConformanceDiffTool.readReportOrNull(tempDir.resolve("conformance-report.json")),
      )

    val liveReport =
      ConformanceReportGenerator.buildReport(
        gitSha = "wave1head",
        generatedAtIso = "2026-12-24T00:00:00Z",
      )
    val delta = ConformanceDiffTool.diff(loadedBaseline, liveReport)
    assertThat(delta.hasBaseline).isTrue()
    assertThat(delta.hasRegressions).isFalse()

    val standardDelta = delta.profileDeltas.first { it.profileId == "standard" }
    assertThat(standardDelta.supportedDelta).isEqualTo(113)
    assertThat(standardDelta.approximatedDelta).isEqualTo(49)
    assertThat(standardDelta.unsupportedDelta).isEqualTo(-162)
    assertThat(standardDelta.newlySupported).hasSize(162)
    assertThat(standardDelta.newlyRegressed).isEmpty()

    val kittyDelta = delta.profileDeltas.first { it.profileId == "kitty" }
    assertThat(kittyDelta.supportedDelta).isEqualTo(165)
    assertThat(kittyDelta.approximatedDelta).isEqualTo(3)
    assertThat(kittyDelta.unsupportedDelta).isEqualTo(-168)
    assertThat(kittyDelta.newlySupported).hasSize(168)
    assertThat(kittyDelta.newlyRegressed).isEmpty()

    val tiersById = delta.tierDeltas.associateBy { it.tierId }
    assertThat(tiersById.getValue("Tier 0").passedDelta).isEqualTo(194)
    assertThat(tiersById.getValue("Tier 0").failedDelta).isEqualTo(0)
    assertThat(tiersById.getValue("Tier 1").passedDelta).isEqualTo(81)
    assertThat(tiersById.getValue("Tier 1").failedDelta).isEqualTo(0)
    assertThat(tiersById.getValue("Tier 2").passedDelta).isEqualTo(81)
    assertThat(tiersById.getValue("Tier 2").failedDelta).isEqualTo(0)

    val markdown = ConformanceDiffTool.renderMarkdown(delta, liveReport)
    assertThat(markdown).contains("| Tier 0 | Schema & Opcode Audit | 368 / 368 | +194 | 0 |")
    assertThat(markdown).contains("| Tier 1 | State-Trace Differential | 81 / 81 | +81 | 0 |")
    assertThat(markdown).contains("| Tier 2 | Layout-Tree Bounds | 81 / 81 | +81 | 0 |")
    assertThat(markdown).doesNotContain("Conformance regressions detected")

    // Negative control: a single failing Tier 1 fixture flags a regression against Wave 0 baseline.
    val failingTier1Report =
      liveReport.copy(
        tiers =
          liveReport.tiers.map { tier ->
            if (tier.tierId == "Tier 1") tier.copy(passed = 80, status = "FAIL") else tier
          },
      )
    val regressedDelta = ConformanceDiffTool.diff(loadedBaseline, failingTier1Report)
    assertThat(regressedDelta.hasRegressions).isTrue()
    assertThat(regressedDelta.tierDeltas.first { it.tierId == "Tier 1" }.failedDelta).isEqualTo(1)
    assertThat(ConformanceDiffTool.renderMarkdown(regressedDelta, failingTier1Report))
      .contains("Conformance regressions detected")
  }
}
