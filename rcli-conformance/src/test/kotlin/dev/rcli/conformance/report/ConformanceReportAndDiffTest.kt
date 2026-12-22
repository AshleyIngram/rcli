package dev.rcli.conformance.report

import com.google.common.truth.Truth.assertThat
import dev.rcli.conformance.schema.OperationSchemaEntry
import dev.rcli.conformance.schema.OperationsSchema
import dev.rcli.core.profile.SupportLevel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConformanceReportAndDiffTest {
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

  @Test
  fun diffDetectsImprovementsRegressionsAndIdenticalNoOp() {
    val baseline =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          mapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 2, total = 3, status = "ACTIVE")),
        gitSha = "base123",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )
    assertThat(baseline.remoteComposeArtifactVersion).isEqualTo("1.0.0-alpha26")

    // Negative control: diffing against itself yields zero deltas and no regressions.
    val sameDelta = ConformanceDiffTool.diff(baseline, baseline)
    assertThat(sameDelta.hasBaseline).isTrue()
    assertThat(sameDelta.hasRegressions).isFalse()
    assertThat(sameDelta.profileDeltas.single().supportedDelta).isEqualTo(0)
    assertThat(sameDelta.profileDeltas.single().newlySupported).isEmpty()
    assertThat(sameDelta.profileDeltas.single().newlyRegressed).isEmpty()

    // Improvement: DrawRect promoted to APPROXIMATED and tier passed increases.
    val improved =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          mapOf(
            "standard" to
              { id ->
                when (id) {
                  0 -> SupportLevel.SUPPORTED
                  42 -> SupportLevel.APPROXIMATED
                  else -> SupportLevel.UNSUPPORTED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "ACTIVE")),
        gitSha = "head456",
        generatedAtIso = "2026-12-22T01:00:00Z",
      )
    val improvedDelta = ConformanceDiffTool.diff(baseline, improved)
    assertThat(improvedDelta.hasRegressions).isFalse()
    assertThat(improvedDelta.profileDeltas.single().approximatedDelta).isEqualTo(1)
    assertThat(improvedDelta.profileDeltas.single().newlySupported)
      .containsExactly("DrawRect (42): UNSUPPORTED -> APPROXIMATED")
    assertThat(improvedDelta.tierDeltas.single().passedDelta).isEqualTo(1)
    assertThat(improvedDelta.tierDeltas.single().failedDelta).isEqualTo(-1)

    // Regression: Header drops from SUPPORTED to UNSUPPORTED.
    val regressed =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers = mapOf("standard" to { SupportLevel.UNSUPPORTED }),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 1, total = 3, status = "ACTIVE")),
        gitSha = "bad789",
        generatedAtIso = "2026-12-22T02:00:00Z",
      )
    val regressedDelta = ConformanceDiffTool.diff(baseline, regressed)
    assertThat(regressedDelta.hasRegressions).isTrue()
    assertThat(regressedDelta.profileDeltas.single().newlyRegressed)
      .containsExactly("Header (0): SUPPORTED -> UNSUPPORTED")
    val md = ConformanceDiffTool.renderMarkdown(regressedDelta, regressed)
    assertThat(md).contains("<!-- rcli-conformance-report -->")
    assertThat(md).contains("Conformance regressions detected")
  }

  @Test
  fun diffWithoutBaselineReportsZeroDeltasAndBaselineLabels() {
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
    assertThat(md).doesNotContain("Conformance regressions detected")
  }

  @Test
  fun diffFlagsRemovedProfilesRemovedTiersRemovedOpcodesAndNewTierFailures() {
    val baseline =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to { id -> if (id == 42) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED },
          ),
        tiers =
          listOf(
            TierSummary("Tier 0", "Audit", passed = 10, total = 10, status = "ACTIVE"),
            TierSummary("Tier 1", "Trace", passed = 5, total = 5, status = "ACTIVE"),
          ),
        gitSha = "base",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    // Remove kitty profile, add extra profile, drop opcode 0 from standard, drop Tier 1,
    // and add 2 failing tests to Tier 0 (10/10 -> 10/12).
    val shrunkSchema = miniSchema.copy(operations = miniSchema.operations.filter { it.id != 0 })
    val current =
      ConformanceReportGenerator.buildReport(
        schema = shrunkSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to { SupportLevel.UNSUPPORTED },
            "extra" to { SupportLevel.APPROXIMATED },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 10, total = 12, status = "ACTIVE")),
        gitSha = "head",
        generatedAtIso = "2026-12-22T01:00:00Z",
      )

    val delta = ConformanceDiffTool.diff(baseline, current)
    assertThat(delta.hasRegressions).isTrue()

    val standardDelta = delta.profileDeltas.first { it.profileId == "standard" }
    assertThat(standardDelta.newlyRegressed).contains("Header (0): SUPPORTED -> REMOVED")

    val kittyDelta = delta.profileDeltas.first { it.profileId == "kitty" }
    assertThat(kittyDelta.removed).isTrue()
    assertThat(kittyDelta.supportedDelta).isEqualTo(-1)
    assertThat(kittyDelta.newlyRegressed).contains("DrawRect (42): SUPPORTED -> REMOVED")

    val extraDelta = delta.profileDeltas.first { it.profileId == "extra" }
    assertThat(extraDelta.added).isTrue()

    val tier0 = delta.tierDeltas.first { it.tierId == "Tier 0" }
    assertThat(tier0.passedDelta).isEqualTo(0)
    assertThat(tier0.failedDelta).isEqualTo(2)

    val tier1 = delta.tierDeltas.first { it.tierId == "Tier 1" }
    assertThat(tier1.removed).isTrue()
    assertThat(tier1.passedDelta).isEqualTo(-5)

    val md = ConformanceDiffTool.renderMarkdown(delta, current)
    assertThat(md).contains("`kitty` (removed)")
    assertThat(md).contains("`extra` (new)")
    assertThat(md).contains("Trace (removed)")

    // Isolated new-failure check: 10/10 -> 10/12 alone is a regression; 10/10 -> 12/12 is not.
    val baseOnlyTier0 =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers = mapOf("standard" to { SupportLevel.UNSUPPORTED }),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 10, total = 10, status = "ACTIVE")),
        gitSha = "b1",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )
    val addedFailing =
      baseOnlyTier0.copy(
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 10, total = 12, status = "ACTIVE")),
      )
    val addedPassing =
      baseOnlyTier0.copy(
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 12, total = 12, status = "ACTIVE")),
      )
    assertThat(ConformanceDiffTool.diff(baseOnlyTier0, addedFailing).hasRegressions).isTrue()
    assertThat(ConformanceDiffTool.diff(baseOnlyTier0, addedPassing).hasRegressions).isFalse()
  }

  @Test
  fun siteGeneratorWritesAssetsEscapesHtmlUnionsOpcodesAndUsesRootLocale(@TempDir tempDir: Path) {
    val xssOp = OperationSchemaEntry(id = 1, name = "<script>alert(1)</script>", category = "A & B")
    val kittyOnlyOp = OperationSchemaEntry(id = 2, name = "KittyOnlyOp", category = "Kitty")
    val report =
      ConformanceReport(
        schemaVersion = "1.0.0",
        remoteComposeApiLevel = 8,
        remoteComposeArtifactVersion = "1.0.0-alpha26",
        gitSha = "abc\"123",
        generatedAtIso = "2026-12-22T00:00:00Z",
        totalSchemaOpcodes = 2,
        profiles =
          listOf(
            ProfileConformanceSummary(
              profileId = "standard",
              supportedCount = 1,
              approximatedCount = 0,
              unsupportedCount = 1,
              opcodes =
                listOf(
                  OpcodeStatusEntry(
                    id = xssOp.id,
                    name = xssOp.name,
                    category = xssOp.category,
                    upstreamProfiles = emptyList(),
                    supportLevel = SupportLevel.SUPPORTED,
                  ),
                ),
            ),
            ProfileConformanceSummary(
              profileId = "kitty",
              supportedCount = 1,
              approximatedCount = 0,
              unsupportedCount = 1,
              opcodes =
                listOf(
                  OpcodeStatusEntry(
                    id = kittyOnlyOp.id,
                    name = kittyOnlyOp.name,
                    category = kittyOnlyOp.category,
                    upstreamProfiles = emptyList(),
                    supportLevel = SupportLevel.SUPPORTED,
                  ),
                ),
            ),
          ),
        tiers = emptyList(),
      )

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    try {
      ConformanceSiteGenerator.generateSite(report, tempDir)
    } finally {
      Locale.setDefault(previousLocale)
    }

    assertThat(Files.isRegularFile(tempDir.resolve("conformance-report.json"))).isTrue()
    assertThat(Files.isRegularFile(tempDir.resolve("screenshots/wave0-terminal-preview.png")))
      .isTrue()

    val md = Files.readString(tempDir.resolve("CONFORMANCE_MATRIX.md"))
    assertThat(md).contains("50.0%")
    assertThat(md).doesNotContain("50,0%")

    val html = Files.readString(tempDir.resolve("index.html"))
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;")
    assertThat(html).contains("A &amp; B")
    assertThat(html).contains("abc&quot;123")
    assertThat(html).contains("KittyOnlyOp")
    assertThat(html).contains("50.0%")
    assertThat(html).doesNotContain("50,0%")
    assertThat(html).doesNotContain("<script>alert(1)</script>")
  }

  @Test
  fun conformanceMainHandlesReportDiffSiteAndFailsFastOnMissingBaseline(@TempDir tempDir: Path) {
    val reportDir = tempDir.resolve("report")
    val siteDir = tempDir.resolve("site")
    val diffNoBase = tempDir.resolve("diff-no-base.md")
    val diffWithBase = tempDir.resolve("diff-with-base.md")

    main(arrayOf("report", reportDir.toString(), "sha111"))
    val reportJson = reportDir.resolve("conformance-report.json")
    assertThat(Files.isRegularFile(reportJson)).isTrue()

    main(arrayOf("diff", "", reportJson.toString(), diffNoBase.toString()))
    assertThat(Files.readString(diffNoBase)).contains("No `main` baseline report published yet")

    main(arrayOf("diff", reportJson.toString(), reportJson.toString(), diffWithBase.toString()))
    assertThat(Files.readString(diffWithBase))
      .contains("Comparing `sha111` against baseline `sha111`")

    main(arrayOf("site", siteDir.toString(), "sha111"))
    assertThat(Files.isRegularFile(siteDir.resolve("index.html"))).isTrue()

    // Negative controls: missing explicit baseline and unknown subcommand must fail fast.
    val missingBaseline = tempDir.resolve("does-not-exist.json")
    assertFailsWith<IllegalArgumentException> {
      main(
        arrayOf("diff", missingBaseline.toString(), reportJson.toString(), diffNoBase.toString()),
      )
    }
    assertFailsWith<IllegalArgumentException> { main(arrayOf("bogus")) }
  }
}
