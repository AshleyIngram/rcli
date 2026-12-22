package dev.rcli.conformance.report

import com.google.common.truth.Truth.assertThat
import dev.rcli.conformance.schema.OperationSchemaEntry
import dev.rcli.conformance.schema.OperationsSchema
import dev.rcli.core.profile.SupportLevel
import java.nio.file.Files
import java.nio.file.Path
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
  fun siteGeneratorWritesAllAssetsAndEscapesHtml(@TempDir tempDir: Path) {
    val xssSchema =
      OperationsSchema(
        schemaVersion = "1.0.0",
        targetApiLevel = 8,
        operations =
          listOf(
            OperationSchemaEntry(
              id = 1,
              name = "<script>alert(1)</script>",
              category = "A & B",
            ),
          ),
      )
    val report =
      ConformanceReportGenerator.buildReport(
        schema = xssSchema,
        gitSha = "abc\"123",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    ConformanceSiteGenerator.generateSite(report, tempDir)

    assertThat(Files.isRegularFile(tempDir.resolve("conformance-report.json"))).isTrue()
    assertThat(Files.isRegularFile(tempDir.resolve("CONFORMANCE_MATRIX.md"))).isTrue()
    assertThat(Files.isRegularFile(tempDir.resolve("screenshots/wave0-terminal-preview.png")))
      .isTrue()

    val html = Files.readString(tempDir.resolve("index.html"))
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;")
    assertThat(html).contains("A &amp; B")
    assertThat(html).doesNotContain("<script>alert(1)</script>")
  }
}
