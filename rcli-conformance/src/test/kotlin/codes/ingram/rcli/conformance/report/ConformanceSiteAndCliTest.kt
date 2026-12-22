package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.conformance.schema.OperationSchemaEntry
import codes.ingram.rcli.core.profile.SupportLevel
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
        tiers =
          listOf(
            TierSummary("Tier <0>", "Schema & Audit", passed = 2, total = 2, status = "ACTIVE"),
          ),
      )

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    try {
      ConformanceSiteGenerator.generateSite(report, tempDir)
    } finally {
      Locale.setDefault(previousLocale)
    }

    assertThat(Files.isRegularFile(tempDir.resolve("conformance-report.json"))).isTrue()
    assertThat(Files.isRegularFile(tempDir.resolve("CONFORMANCE_MATRIX.md"))).isTrue()
    assertThat(Files.isRegularFile(tempDir.resolve("screenshots/wave0-terminal-preview.png")))
      .isTrue()

    val html = Files.readString(tempDir.resolve("index.html"))
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;")
    assertThat(html).contains("A &amp; B")
    assertThat(html).contains("abc&quot;123")
    assertThat(html).contains("Tier &lt;0&gt;")
    assertThat(html).contains("Schema &amp; Audit")
    assertThat(html).contains("KittyOnlyOp")
    assertThat(html).contains("50.0%")
    assertThat(html).doesNotContain("50,0%")
    assertThat(html).doesNotContain("<script>alert(1)</script>")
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
