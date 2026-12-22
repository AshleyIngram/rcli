package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.conformance.schema.OperationSchemaEntry
import codes.ingram.rcli.conformance.schema.OperationsSchema
import codes.ingram.rcli.core.profile.SupportLevel
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.Properties
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConformanceReportGeneratorTest {
  private val miniSchema =
    OperationsSchema(
      schemaVersion = "1.0.0",
      targetApiLevel = 8,
      operations =
        listOf(
          OperationSchemaEntry(
            id = 42,
            name = "DrawRect",
            category = "Canvas",
            profiles = listOf("baseline"),
          ),
          OperationSchemaEntry(
            id = 0,
            name = "Header",
            category = "Structure",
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
  fun buildReport_customClassifiers_syncsVersionSortsAndCountsOpcodes() {
    val report =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to
              { id ->
                when (id) {
                  0 -> SupportLevel.SUPPORTED
                  42 -> SupportLevel.APPROXIMATED
                  else -> SupportLevel.UNSUPPORTED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "ACTIVE")),
        gitSha = "abc1234",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    val expectedVersion = expectedRemoteComposeVersion()
    assertThat(report.remoteComposeArtifactVersion).isEqualTo(expectedVersion)
    assertThat(report.remoteComposeArtifactVersion).matches("\\d+\\.\\d+\\.\\d+.*")
    assertThat(report.totalSchemaOpcodes).isEqualTo(3)

    val standard = report.profiles.first { it.profileId == "standard" }
    assertThat(standard.opcodes.map { it.id }).containsExactly(0, 42, 239).inOrder()
    assertThat(standard.supportedCount).isEqualTo(1)
    assertThat(standard.approximatedCount).isEqualTo(0)
    assertThat(standard.unsupportedCount).isEqualTo(2)

    val kitty = report.profiles.first { it.profileId == "kitty" }
    assertThat(kitty.supportedCount).isEqualTo(1)
    assertThat(kitty.approximatedCount).isEqualTo(1)
    assertThat(kitty.unsupportedCount).isEqualTo(1)
  }

  @Test
  fun buildReport_defaultParameters_usesLiveSchemaAndBaselineTiers() {
    val report =
      ConformanceReportGenerator.buildReport(
        gitSha = "live123",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    assertThat(report.totalSchemaOpcodes).isGreaterThan(100)
    assertThat(report.profiles.map { it.profileId }).containsExactly("standard", "kitty").inOrder()
    for (profile in report.profiles) {
      assertThat(profile.supportedCount + profile.approximatedCount + profile.unsupportedCount)
        .isEqualTo(report.totalSchemaOpcodes)
      assertThat(profile.opcodes).hasSize(report.totalSchemaOpcodes)
    }

    val tier0 = report.tiers.first { it.tierId == "Tier 0" }
    assertThat(tier0.passed).isEqualTo(report.totalSchemaOpcodes)
    assertThat(tier0.total).isEqualTo(report.totalSchemaOpcodes)
    assertThat(tier0.status).isEqualTo("ACTIVE")
  }

  @Test
  fun writeReportBundle_nonUsLocale_roundTripsJsonAndUsesRootDecimals(
    @TempDir tempDir: Path,
  ) {
    val report =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to
              { id ->
                when (id) {
                  0 -> SupportLevel.SUPPORTED
                  42 -> SupportLevel.APPROXIMATED
                  else -> SupportLevel.UNSUPPORTED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "ACTIVE")),
        gitSha = "deadbeef",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    try {
      ConformanceReportGenerator.writeReportBundle(report, tempDir)
    } finally {
      Locale.setDefault(previousLocale)
    }

    // Full JSON serialization/deserialization round-trip fidelity check.
    val rawJson = Files.readString(tempDir.resolve("conformance-report.json"))
    val decoded = Json.decodeFromString(ConformanceReport.serializer(), rawJson)
    assertThat(decoded).isEqualTo(report)

    val pngBytes = Files.readAllBytes(tempDir.resolve("screenshots/wave0-terminal-preview.png"))
    assertThat(pngBytes.take(4).map { it.toInt() and 0xFF })
      .containsExactly(0x89, 0x50, 0x4E, 0x47)
      .inOrder()

    // standard: 1/3 -> 33.3%; kitty: (1 supported + 1 approximated)/3 -> 66.7% (dot, not comma).
    val md = Files.readString(tempDir.resolve("CONFORMANCE_MATRIX.md"))
    assertThat(md).contains("| `standard` | 1 | 0 | 2 | 33.3% |")
    assertThat(md).contains("| `kitty` | 1 | 1 | 1 | 66.7% |")
    assertThat(md).doesNotContain("33,3%")
    assertThat(md).doesNotContain("66,7%")

    // Negative control: empty schema formats cleanly as 0.0% without dividing by zero.
    assertThat(ConformanceReportGenerator.formatCoveragePct(0, 0, 0)).isEqualTo("0.0")
  }

  private fun expectedRemoteComposeVersion(): String {
    System.getProperty("rcli.expectedRemoteComposeVersion")
      ?.takeIf { it.isNotBlank() }
      ?.let {
        return it
      }
    val props = Properties()
    val stream =
      checkNotNull(javaClass.classLoader.getResourceAsStream("rcli-conformance.properties"))
    stream.use { props.load(it) }
    return checkNotNull(props.getProperty("remoteComposeVersion")).trim()
  }
}
