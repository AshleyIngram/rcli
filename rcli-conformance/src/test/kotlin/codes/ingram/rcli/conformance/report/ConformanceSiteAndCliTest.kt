package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.conformance.schema.OperationSchemaEntry
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConformanceSiteAndCliTest {
  @Test
  fun generateSite_xssInputsAndFrenchLocale_escapesHtmlUnionsAndFormats(@TempDir tempDir: Path) {
    val report = xssSiteReport()

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    try {
      ConformanceSiteGenerator.generateSite(report, tempDir)
    } finally {
      Locale.setDefault(previousLocale)
    }

    assertThat(Files.isRegularFile(tempDir.resolve("conformance-report.json"))).isTrue()
    assertThat(Files.isRegularFile(tempDir.resolve("CONFORMANCE_MATRIX.md"))).isTrue()

    val html = Files.readString(tempDir.resolve("index.html"))
    assertThat(html).contains("Visual Previews (Standard Profile)")
    assertThat(html).contains("Visual Previews (Kitty Hybrid Profile)")
    for (spec in StandardPreviewGallery.DEFAULT_PREVIEWS + KittyPreviewGallery.DEFAULT_PREVIEWS) {
      assertThat(Files.isRegularFile(tempDir.resolve("screenshots").resolve(spec.fileName)))
        .isTrue()
      assertThat(html).contains("src=\"screenshots/${spec.fileName}\"")
    }
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;")
    assertThat(html).contains("A &amp; B")
    assertThat(html).contains("abc&quot;123")
    assertThat(html).contains("Tier &lt;0&gt;")
    assertThat(html).contains("Schema &amp; Audit")
    assertThat(html).contains("<span class=\"badge SUPPORTED\">ACTIVE</span>")
    assertThat(html).contains("<span class=\"badge FAIL\">FAIL (1 failed)</span>")
    assertThat(html).contains("<span class=\"badge UNSUPPORTED\">PENDING (Wave 3)</span>")
    assertThat(html).contains("KittyOnlyOp")
    assertThat(html).contains("50.0%")
    assertThat(html).doesNotContain("50,0%")
    assertThat(html).doesNotContain("<script>alert(1)</script>")
  }

  @Test
  fun renderHtml_previewXssEmptyAndDuplicates_escapesOmitsAndRejects() {
    val report =
      ConformanceReport(
        schemaVersion = "1.0.0",
        remoteComposeApiLevel = 8,
        remoteComposeArtifactVersion = "1.0.0-alpha26",
        gitSha = "abc123",
        generatedAtIso = "2026-12-22T00:00:00Z",
        totalSchemaOpcodes = 0,
        profiles = emptyList(),
        tiers =
          listOf(
            TierSummary("Tier 1", "State Trace", passed = 1, total = 2, status = "FAIL (1 failed)"),
            TierSummary("Tier 3", "Visual Parity", passed = 0, total = 0, status = "PENDING"),
          ),
      )
    val xssPreview =
      StandardPreviewSpec(
        id = "xss",
        fixtureId = "c_text",
        title = "<img src=x onerror=alert(1)>",
        fileName = "xss-preview.png",
        metrics = TerminalMetrics(columns = 20, rows = 8),
      )

    val xssHtml =
      ConformanceSiteGenerator.renderHtml(
        report = report,
        previews = listOf(xssPreview),
        kittyPreviews = emptyList(),
      )
    assertThat(xssHtml).contains("&lt;img src=x onerror=alert(1)&gt;")
    assertThat(xssHtml).doesNotContain("<img src=x")
    assertThat(xssHtml).contains("Visual Previews (Standard Profile)")
    assertThat(xssHtml).doesNotContain("Visual Previews (Kitty Hybrid Profile)")
    assertThat(xssHtml).contains("<span class=\"badge FAIL\">FAIL (1 failed)</span>")
    assertThat(xssHtml).contains("<span class=\"badge UNSUPPORTED\">PENDING</span>")

    assertThat(xssHtml).contains("href=\"gallery/index.html\"")
    assertThat(xssHtml)
      .contains(
        "3-Player Visual Comparison Gallery (CMP Reference vs Kitty Hybrid vs Standard ANSI)",
      )

    val emptyPreviewHtml =
      ConformanceSiteGenerator.renderHtml(
        report = report,
        previews = emptyList(),
        kittyPreviews = emptyList(),
      )
    assertThat(emptyPreviewHtml).contains("href=\"gallery/index.html\"")
    assertThat(emptyPreviewHtml).doesNotContain("class=\"previews\"")
    assertThat(emptyPreviewHtml).doesNotContain("<img ")

    val dupPreview = xssPreview.copy(id = "xss2", title = "Second")
    assertFailsWith<IllegalArgumentException> {
      ConformanceSiteGenerator.renderHtml(
        report = report,
        previews = listOf(xssPreview, dupPreview),
        kittyPreviews = emptyList(),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      ConformanceSiteGenerator.renderHtml(
        report = report,
        previews = listOf(xssPreview),
        kittyPreviews = listOf(dupPreview),
      )
    }
  }

  @Test
  fun main_reportDiffSiteAndInvalidArgs_runsCommandsAndFailsFast(@TempDir tempDir: Path) {
    val reportDir = tempDir.resolve("report")
    val siteDir = tempDir.resolve("site")
    val diffNoBase = tempDir.resolve("diff-no-base.md")
    val diffWithBase = tempDir.resolve("diff-with-base.md")

    main(arrayOf("report", reportDir.toString(), "sha111"))
    val reportJson = reportDir.resolve("conformance-report.json")
    assertThat(Files.isRegularFile(reportJson)).isTrue()
    val liveReport = checkNotNull(ConformanceDiffTool.readReportOrNull(reportJson))
    val standard = liveReport.profiles.first { it.profileId == "standard" }
    assertThat(standard.supportedCount).isEqualTo(113)
    assertThat(standard.approximatedCount).isEqualTo(45)
    assertThat(standard.unsupportedCount).isEqualTo(16)
    val kitty = liveReport.profiles.first { it.profileId == "kitty" }
    assertThat(kitty.supportedCount).isEqualTo(163)
    assertThat(kitty.approximatedCount).isEqualTo(3)
    assertThat(kitty.unsupportedCount).isEqualTo(8)
    val tiers = liveReport.tiers.associateBy { it.tierId }
    assertThat(tiers.getValue("Tier 0").passed).isEqualTo(368)
    assertThat(tiers.getValue("Tier 0").total).isEqualTo(368)
    assertThat(tiers.getValue("Tier 1").passed).isEqualTo(81)
    assertThat(tiers.getValue("Tier 2").passed).isEqualTo(81)
    assertThat(tiers.getValue("Tier 3").passed).isEqualTo(92)
    assertThat(tiers.getValue("Tier 3").total).isEqualTo(92)
    assertThat(tiers.getValue("Tier 3").status).startsWith("PASS (std 81/81, kitty 11/11")
    assertThat(tiers.getValue("Tier 4").passed).isEqualTo(5)
    assertThat(tiers.getValue("Tier 4").total).isEqualTo(5)
    assertThat(tiers.getValue("Tier 4").status).isEqualTo("PASS")
    for (spec in StandardPreviewGallery.DEFAULT_PREVIEWS + KittyPreviewGallery.DEFAULT_PREVIEWS) {
      assertThat(Files.isRegularFile(reportDir.resolve("screenshots").resolve(spec.fileName)))
        .isTrue()
    }

    main(arrayOf("diff", "", reportJson.toString(), diffNoBase.toString()))
    assertThat(Files.readString(diffNoBase)).contains("No `main` baseline report published yet")

    main(arrayOf("diff", reportJson.toString(), reportJson.toString(), diffWithBase.toString()))
    assertThat(Files.readString(diffWithBase))
      .contains("Comparing `sha111` against baseline `sha111`")

    // Diffing live Tiers 0-4 against legacy main baseline (Tier 3/4 PENDING 0/0) has no
    // regressions.
    val legacyBaseline =
      liveReport.copy(
        gitSha = "base000",
        tiers =
          liveReport.tiers.map { t ->
            if (t.tierId == "Tier 3" || t.tierId == "Tier 4") {
              t.copy(passed = 0, total = 0, status = "PENDING (Wave 3)")
            } else {
              t
            }
          },
      )
    val upgradeDelta = ConformanceDiffTool.diff(legacyBaseline, liveReport)
    assertThat(upgradeDelta.hasRegressions).isFalse()
    val upgradeByTier = upgradeDelta.tierDeltas.associateBy { it.tierId }
    assertThat(upgradeByTier.getValue("Tier 3").passedDelta).isEqualTo(92)
    assertThat(upgradeByTier.getValue("Tier 4").passedDelta).isEqualTo(5)

    main(arrayOf("site", siteDir.toString(), "sha111"))
    val siteHtml = Files.readString(siteDir.resolve("index.html"))
    assertThat(siteHtml).contains("<span class=\"badge SUPPORTED\">PASS (std 81/81, kitty 11/11")
    assertThat(siteHtml).doesNotContain("PENDING (Wave 3)")
    for (spec in StandardPreviewGallery.DEFAULT_PREVIEWS + KittyPreviewGallery.DEFAULT_PREVIEWS) {
      assertThat(Files.isRegularFile(siteDir.resolve("screenshots").resolve(spec.fileName)))
        .isTrue()
      assertThat(siteHtml).contains("screenshots/${spec.fileName}")
    }

    // Negative controls: missing explicit baseline and unknown subcommand must fail fast.
    val missingBaseline = tempDir.resolve("does-not-exist.json")
    assertFailsWith<IllegalArgumentException> {
      main(
        arrayOf("diff", missingBaseline.toString(), reportJson.toString(), diffNoBase.toString()),
      )
    }
    assertFailsWith<IllegalArgumentException> { main(arrayOf("bogus")) }
  }

  private fun xssSiteReport(): ConformanceReport {
    val xssOp = OperationSchemaEntry(id = 1, name = "<script>alert(1)</script>", category = "A & B")
    val kittyOnlyOp = OperationSchemaEntry(id = 2, name = "KittyOnlyOp", category = "Kitty")
    return ConformanceReport(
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
      tiers =
        listOf(
          TierSummary("Tier <0>", "Schema & Audit", passed = 2, total = 2, status = "ACTIVE"),
          TierSummary("Tier 1", "State Trace", passed = 1, total = 2, status = "FAIL (1 failed)"),
          TierSummary(
            "Tier 3",
            "Visual Parity",
            passed = 0,
            total = 0,
            status = "PENDING (Wave 3)",
          ),
        ),
    )
  }
}
