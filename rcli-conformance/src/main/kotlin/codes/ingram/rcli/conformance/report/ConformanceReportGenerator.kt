package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureCatalog
import codes.ingram.rcli.conformance.schema.OperationsSchema
import codes.ingram.rcli.conformance.schema.OperationsSchemaLoader
import codes.ingram.rcli.conformance.schema.SchemaAuditResult
import codes.ingram.rcli.conformance.schema.SchemaAuditor
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.conformance.tier1.StateTraceSuiteResult
import codes.ingram.rcli.conformance.tier2.LayoutBoundsRunner
import codes.ingram.rcli.conformance.tier2.LayoutBoundsSuiteResult
import codes.ingram.rcli.conformance.tier3.ImageParityMetrics
import codes.ingram.rcli.conformance.tier3.KittyTier3Result
import codes.ingram.rcli.conformance.tier3.StandardTier3Runner
import codes.ingram.rcli.conformance.tier3.StandardTier3SuiteResult
import codes.ingram.rcli.conformance.tier4.Tier4SuiteResult
import codes.ingram.rcli.conformance.tier4.Tier4SuiteRunner
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.kitty.KittyTerminalProfile
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale
import java.util.Properties
import kotlinx.serialization.json.Json

/**
 * Generates `conformance-report.json`, `CONFORMANCE_MATRIX.md`, and deterministic preview
 * screenshots from the live upstream `operations.json` schema, profile classifiers, and conformance
 * runners.
 */
object ConformanceReportGenerator {
  private const val METADATA_RESOURCE = "rcli-conformance.properties"
  private const val VERSION_PROPERTY_KEY = "remoteComposeVersion"

  private val remoteComposeVersion: String by lazy { loadRemoteComposeVersion() }

  private val prettyJson = Json {
    prettyPrint = true
    encodeDefaults = true
  }

  /**
   * Returns default profile opcode classifiers: live [StandardTerminalProfile] for `"standard"` and
   * live [KittyTerminalProfile] for `"kitty"`.
   */
  fun defaultProfileClassifiers(
    standardProfile: StandardTerminalProfile = StandardTerminalProfile(),
    kittyProfile: KittyTerminalProfile = KittyTerminalProfile(),
  ): Map<String, (Int) -> SupportLevel> =
    linkedMapOf(
      StandardTerminalProfile.PROFILE_ID to standardProfile::opcodeSupport,
      KittyTerminalProfile.PROFILE_ID to kittyProfile::opcodeSupport,
    )

  /**
   * Executes all live conformance suites: Tier 0 (`SchemaAuditor` across both [standardProfile] and
   * [kittyProfile]), Tier 1 (`StateTraceRunner`), Tier 2 (`LayoutBoundsRunner`), Tier 3
   * (`StandardTier3Runner` + representative `ImageParityMetrics.runKittyTier3` SSIM sweep), and
   * Tier 4 (`Tier4SuiteRunner`).
   */
  fun evaluateLiveTiers(
    schema: OperationsSchema = OperationsSchemaLoader.load(),
    standardProfile: StandardTerminalProfile = StandardTerminalProfile(),
    kittyProfile: KittyTerminalProfile = KittyTerminalProfile(),
  ): List<TierSummary> =
    buildTierSummaries(
      tier0Audits =
        listOf(
          SchemaAuditor.audit(profile = standardProfile, schema = schema),
          SchemaAuditor.audit(profile = kittyProfile, schema = schema),
        ),
      tier1Suite = StateTraceRunner.runFullCorpus(standardProfile),
      tier2Suite = LayoutBoundsRunner.runFullCorpus(standardProfile),
      tier3StandardSuite = StandardTier3Runner.runFullCorpus(standardProfile),
      tier3KittyResults = runRepresentativeKittyTier3(kittyProfile),
      tier4Suite = Tier4SuiteRunner.runSuite(),
    )

  /** Converts live Tier 0–4 runner outputs into ordered [TierSummary] rows. */
  internal fun buildTierSummaries(
    tier0Audit: SchemaAuditResult,
    tier1Suite: StateTraceSuiteResult,
    tier2Suite: LayoutBoundsSuiteResult,
    tier3StandardSuite: StandardTier3SuiteResult =
      StandardTier3SuiteResult("standard", emptyList()),
    tier3KittyResults: List<KittyTier3Result> = emptyList(),
    tier4Suite: Tier4SuiteResult = Tier4SuiteResult(emptyList()),
  ): List<TierSummary> =
    buildTierSummaries(
      tier0Audits = listOf(tier0Audit),
      tier1Suite = tier1Suite,
      tier2Suite = tier2Suite,
      tier3StandardSuite = tier3StandardSuite,
      tier3KittyResults = tier3KittyResults,
      tier4Suite = tier4Suite,
    )

  /** Converts multi-profile Tier 0 plus Tier 1–4 outputs into ordered [TierSummary] rows. */
  internal fun buildTierSummaries(
    tier0Audits: List<SchemaAuditResult>,
    tier1Suite: StateTraceSuiteResult,
    tier2Suite: LayoutBoundsSuiteResult,
    tier3StandardSuite: StandardTier3SuiteResult =
      StandardTier3SuiteResult("standard", emptyList()),
    tier3KittyResults: List<KittyTier3Result> = emptyList(),
    tier4Suite: Tier4SuiteResult = Tier4SuiteResult(emptyList()),
  ): List<TierSummary> =
    listOf(
      tier0Summary(tier0Audits),
      tier1Summary(tier1Suite),
      tier2Summary(tier2Suite),
      tier3Summary(tier3StandardSuite, tier3KittyResults),
      tier4Summary(tier4Suite),
    )

  /**
   * Builds a [ConformanceReport] for the provided [profileClassifiers] (mapping profile ID to
   * opcode -> [SupportLevel]) and [tiers]. Defaults to live [StandardTerminalProfile]
   * classifications and live Tier 0–2 conformance results.
   */
  fun buildReport(
    schema: OperationsSchema = OperationsSchemaLoader.load(),
    profileClassifiers: Map<String, (Int) -> SupportLevel> = defaultProfileClassifiers(),
    tiers: List<TierSummary> = evaluateLiveTiers(schema),
    gitSha: String = "local",
    generatedAtIso: String = Instant.now().toString(),
  ): ConformanceReport {
    val sortedOperations = schema.operations.sortedBy { it.id }
    val profileSummaries = profileClassifiers.map { (profileId, classifier) ->
      val entries = sortedOperations.map { op ->
        OpcodeStatusEntry(
          id = op.id,
          name = op.name,
          category = op.category,
          upstreamProfiles = op.profiles,
          supportLevel = classifier(op.id),
        )
      }
      ProfileConformanceSummary(
        profileId = profileId,
        supportedCount = entries.count { it.supportLevel == SupportLevel.SUPPORTED },
        approximatedCount = entries.count { it.supportLevel == SupportLevel.APPROXIMATED },
        unsupportedCount = entries.count { it.supportLevel == SupportLevel.UNSUPPORTED },
        opcodes = entries,
      )
    }

    return ConformanceReport(
      schemaVersion = schema.schemaVersion,
      remoteComposeApiLevel = schema.targetApiLevel,
      remoteComposeArtifactVersion = remoteComposeVersion,
      gitSha = gitSha,
      generatedAtIso = generatedAtIso,
      totalSchemaOpcodes = schema.operations.size,
      profiles = profileSummaries,
      tiers = tiers,
    )
  }

  /**
   * Writes `conformance-report.json`, `CONFORMANCE_MATRIX.md`, and deterministic preview PNGs from
   * [StandardPreviewGallery] and [KittyPreviewGallery] into [outputDir].
   */
  fun writeReportBundle(
    report: ConformanceReport,
    outputDir: Path,
    previews: List<StandardPreviewSpec> = StandardPreviewGallery.DEFAULT_PREVIEWS,
    profile: StandardTerminalProfile = StandardTerminalProfile(),
    kittyPreviews: List<StandardPreviewSpec> = KittyPreviewGallery.DEFAULT_PREVIEWS,
    kittyProfile: KittyTerminalProfile = KittyTerminalProfile(),
  ) {
    StandardPreviewGallery.requireUniqueFileNames(previews + kittyPreviews)
    val renderedStandard = StandardPreviewGallery.renderAll(previews = previews, profile = profile)
    val renderedKitty =
      KittyPreviewGallery.renderAll(previews = kittyPreviews, profile = kittyProfile)
    Files.createDirectories(outputDir)
    val screenshotsDir = outputDir.resolve("screenshots")
    Files.createDirectories(screenshotsDir)

    val jsonText = prettyJson.encodeToString(ConformanceReport.serializer(), report)
    Files.writeString(outputDir.resolve("conformance-report.json"), jsonText)
    Files.writeString(outputDir.resolve("CONFORMANCE_MATRIX.md"), renderMarkdown(report))

    for (rendered in renderedStandard + renderedKitty) {
      Files.write(screenshotsDir.resolve(rendered.spec.fileName), rendered.pngBytes())
    }
  }

  /** Formats a concise Markdown summary matrix for docs and PR comments. */
  fun renderMarkdown(report: ConformanceReport): String = buildString {
    appendLine("# `rcli` RemoteCompose Conformance Matrix")
    appendLine()
    appendLine(
      "- **Upstream RemoteCompose**: `${report.remoteComposeArtifactVersion}` " +
        "(API level `${report.remoteComposeApiLevel}`, schema `${report.schemaVersion}`)",
    )
    appendLine("- **Total Upstream Opcodes**: `${report.totalSchemaOpcodes}`")
    appendLine("- **Commit**: `${report.gitSha}`")
    appendLine()
    appendLine("## Profile Opcode Coverage")
    appendLine()
    appendLine("| Profile | Supported | Approximated | Unsupported | Coverage |")
    appendLine("| :--- | ---: | ---: | ---: | ---: |")
    for (profile in report.profiles) {
      val pct =
        formatCoveragePct(
          supported = profile.supportedCount,
          approximated = profile.approximatedCount,
          total = report.totalSchemaOpcodes,
        )
      appendLine(
        "| `${profile.profileId}` | ${profile.supportedCount} | ${profile.approximatedCount} | " +
          "${profile.unsupportedCount} | $pct% |",
      )
    }
    appendLine()
    appendLine("## Conformance Tiers")
    appendLine()
    appendLine("| Tier | Description | Passed / Total | Status |")
    appendLine("| :--- | :--- | ---: | :--- |")
    for (tier in report.tiers) {
      appendLine(
        "| ${tier.tierId} | ${tier.name} | ${tier.passed} / ${tier.total} | ${tier.status} |",
      )
    }
  }

  internal fun formatCoveragePct(supported: Int, approximated: Int, total: Int): String {
    val pct = if (total == 0) 0.0 else (supported + approximated) * 100.0 / total
    return String.format(Locale.ROOT, "%.1f", pct)
  }

  private fun loadRemoteComposeVersion(): String {
    val stream =
      checkNotNull(
        ConformanceReportGenerator::class.java.classLoader.getResourceAsStream(METADATA_RESOURCE),
      ) {
        "Missing generated conformance metadata resource: $METADATA_RESOURCE"
      }
    val props = Properties()
    stream.use { props.load(it) }
    val version = props.getProperty(VERSION_PROPERTY_KEY)?.trim().orEmpty()
    check(version.isNotEmpty()) {
      "Missing '$VERSION_PROPERTY_KEY' in generated $METADATA_RESOURCE"
    }
    return version
  }
}

private data class Tier0AuditScore(val passed: Int, val total: Int, val allPassed: Boolean)

private fun tier0Summary(audits: List<SchemaAuditResult>): TierSummary {
  if (audits.isEmpty()) {
    return TierSummary("Tier 0", "Schema & Opcode Audit", passed = 0, total = 0, status = "FAIL")
  }
  val scores = audits.map(::scoreSingleTier0Audit)
  val total = scores.sumOf { it.total }
  val passed = scores.sumOf { it.passed }
  val allPassed = scores.all { it.allPassed } && total > 0
  return TierSummary(
    "Tier 0",
    "Schema & Opcode Audit",
    passed = passed,
    total = total,
    status = if (allPassed) "PASS" else "FAIL",
  )
}

private fun scoreSingleTier0Audit(audit: SchemaAuditResult): Tier0AuditScore {
  val total = maxOf(audit.runtimeOpcodeCount, audit.schemaOpcodeCount)
  if (total <= 0) {
    return Tier0AuditScore(passed = 0, total = 0, allPassed = false)
  }
  if (audit.passed) {
    return Tier0AuditScore(passed = total, total = total, allPassed = true)
  }
  val failingIds = buildSet {
    addAll(audit.missingFromRuntime)
    addAll(audit.missingSchemaOpcodes)
    addAll(audit.missingRuntimeOpcodes)
    addAll(audit.staleClassifiedOpcodes)
    addAll(audit.mismatchedSupportOpcodes)
  }
  val penalty = failingIds.size + if (audit.schemaApiLevel != audit.runtimeApiLevel) 1 else 0
  val passed = (total - penalty).coerceIn(0, total - 1)
  return Tier0AuditScore(passed = passed, total = total, allPassed = false)
}

private fun tier1Summary(suite: StateTraceSuiteResult): TierSummary {
  val status = if (suite.passed && suite.totalCount > 0) "PASS" else "FAIL"
  return TierSummary(
    "Tier 1",
    "State-Trace Differential",
    passed = suite.passedCount,
    total = suite.totalCount,
    status = status,
  )
}

private fun tier2Summary(suite: LayoutBoundsSuiteResult): TierSummary {
  val status =
    when {
      suite.totalCount == 0 -> "FAIL (0 fixtures)"
      suite.passed ->
        "PASS (${suite.exactMatchCount} exact, ${suite.approximatedTextMatchCount} approx)"
      else -> "FAIL (${suite.failedCount} failed)"
    }
  return TierSummary(
    "Tier 2",
    "Layout-Tree Bounds",
    passed = suite.passedCount,
    total = suite.totalCount,
    status = status,
  )
}

private val KITTY_TIER3_CURATED_IDS: List<String> =
  listOf(
    "c_text",
    "c_box",
    "c_column",
    "c_row",
    "c_modifier_background",
    "c_modifier_border",
    "pie_chart",
  )

private val KITTY_TIER3_SYNTHETIC_IDS: List<String> =
  listOf(
    "canvas_shapes_primitives",
    "canvas_path_triangle_closed",
    "layout_box_centered",
    "text_align_center",
  )

private fun runRepresentativeKittyTier3(profile: KittyTerminalProfile): List<KittyTier3Result> =
  buildList {
    for (id in KITTY_TIER3_CURATED_IDS) {
      val fixture = CuratedCorpusLoader.loadById(id)
      add(
        ImageParityMetrics.runKittyTier3(
          fixtureId = id,
          bytes = fixture.bytes(),
          metrics = StateTraceRunner.DEFAULT_METRICS,
          profile = profile,
        ),
      )
    }
    for (id in KITTY_TIER3_SYNTHETIC_IDS) {
      val fixture = SyntheticFixtureCatalog.byId(id)
      val metrics = StateTraceRunner.metricsForViewport(fixture.width, fixture.height)
      add(
        ImageParityMetrics.runKittyTier3(
          fixtureId = id,
          bytes = fixture.buildBytes(),
          metrics = metrics,
          profile = profile,
        ),
      )
    }
  }

private fun tier3Summary(
  standardSuite: StandardTier3SuiteResult,
  kittyResults: List<KittyTier3Result>,
): TierSummary {
  val kittyPassed = kittyResults.count { it.passed() }
  val kittyTotal = kittyResults.size
  val total = standardSuite.totalCount + kittyTotal
  val passed = standardSuite.passedCount + kittyPassed
  val failed = total - passed
  val minSsim = kittyResults.minOfOrNull { it.parity.ssim }
  val status =
    when {
      total == 0 -> "FAIL (0 fixtures)"
      failed == 0 && minSsim != null ->
        String.format(
          Locale.ROOT,
          "PASS (std %d/%d, kitty %d/%d, min SSIM %.3f)",
          standardSuite.passedCount,
          standardSuite.totalCount,
          kittyPassed,
          kittyTotal,
          minSsim,
        )
      failed == 0 ->
        "PASS (std ${standardSuite.passedCount}/${standardSuite.totalCount}, kitty 0/0)"
      else -> "FAIL ($failed failed)"
    }
  return TierSummary(
    "Tier 3",
    "Visual & VT100 Parity",
    passed = passed,
    total = total,
    status = status,
  )
}

private fun tier4Summary(suite: Tier4SuiteResult): TierSummary {
  val status =
    when {
      suite.totalCount == 0 -> "FAIL (0 checks)"
      suite.passed -> "PASS"
      else -> "FAIL (${suite.failedCount} failed)"
    }
  return TierSummary(
    "Tier 4",
    "Interactive Input & Focus",
    passed = suite.passedCount,
    total = suite.totalCount,
    status = status,
  )
}
