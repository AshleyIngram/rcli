package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.conformance.schema.OperationsSchema
import codes.ingram.rcli.conformance.schema.OperationsSchemaLoader
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale
import java.util.Properties
import kotlinx.serialization.json.Json

/**
 * Generates `conformance-report.json`, `CONFORMANCE_MATRIX.md`, and deterministic preview
 * screenshots from the live upstream `operations.json` schema and profile classifiers.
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
   * Builds a [ConformanceReport] for the provided [profileClassifiers] (mapping profile ID to
   * opcode -> [SupportLevel]). Wave 0 supplies baseline placeholder classifiers until Wave 1/2
   * profiles land.
   */
  fun buildReport(
    schema: OperationsSchema = OperationsSchemaLoader.load(),
    profileClassifiers: Map<String, (Int) -> SupportLevel> = defaultBaselineClassifiers(),
    tiers: List<TierSummary> = defaultBaselineTiers(schema),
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

  /** Writes `conformance-report.json`, `CONFORMANCE_MATRIX.md`, and sample preview PNG(s). */
  fun writeReportBundle(report: ConformanceReport, outputDir: Path) {
    Files.createDirectories(outputDir)
    val screenshotsDir = outputDir.resolve("screenshots")
    Files.createDirectories(screenshotsDir)

    val jsonText = prettyJson.encodeToString(ConformanceReport.serializer(), report)
    Files.writeString(outputDir.resolve("conformance-report.json"), jsonText)
    Files.writeString(outputDir.resolve("CONFORMANCE_MATRIX.md"), renderMarkdown(report))

    val previewPng = AnsiToPngRenderer.renderToPng(buildSamplePreviewFrame(report))
    Files.write(screenshotsDir.resolve("wave0-terminal-preview.png"), previewPng)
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

  private fun defaultBaselineClassifiers(): Map<String, (Int) -> SupportLevel> =
    linkedMapOf(
      "standard" to { SupportLevel.UNSUPPORTED },
      "kitty" to { SupportLevel.UNSUPPORTED },
    )

  private fun defaultBaselineTiers(schema: OperationsSchema): List<TierSummary> =
    listOf(
      TierSummary(
        "Tier 0",
        "Schema & Opcode Audit",
        schema.operations.size,
        schema.operations.size,
        "ACTIVE",
      ),
      TierSummary("Tier 1", "State-Trace Differential", 0, 0, "PENDING (Wave 1)"),
      TierSummary("Tier 2", "Layout-Tree Bounds", 0, 0, "PENDING (Wave 1)"),
      TierSummary("Tier 3", "Visual & VT100 Parity", 0, 0, "PENDING (Wave 3)"),
      TierSummary("Tier 4", "Interactive Input & Focus", 0, 0, "PENDING (Wave 3)"),
    )

  private fun buildSamplePreviewFrame(report: ConformanceReport): TerminalFrame {
    val grid = CellGrid(columns = 56, rows = 9)
    val accent = TerminalColor.Rgb.of(88, 166, 255)
    val muted = TerminalColor.Rgb.of(139, 148, 158)
    val green = TerminalColor.Rgb.of(63, 185, 80)
    val cardBg = TerminalColor.Rgb.of(28, 33, 40)

    drawBox(grid, CellRect(1, 1, 55, 8), accent, cardBg)
    grid.pushClip(CellRect(2, 2, 54, 7))
    try {
      writeText(grid, 3, 2, "rcli — RemoteCompose Terminal Player", accent, cardBg, bold = true)
      writeText(
        grid,
        3,
        4,
        "Schema: ${report.remoteComposeArtifactVersion} (API ${report.remoteComposeApiLevel})",
        TerminalColor.Default,
        cardBg,
      )
      writeText(
        grid,
        3,
        5,
        "Upstream Opcodes Tracked: ${report.totalSchemaOpcodes}",
        green,
        cardBg,
        bold = true,
      )
      writeText(grid, 3, 6, "Profiles: standard (ANSI) | kitty (Hybrid)", muted, cardBg)
    } finally {
      grid.popClip()
    }

    // Subtle accent bar rendered via negative-z RGBA layer behind the header row.
    val barW = 4
    val barH = 1
    val pixels = ByteArray(barW * barH * 4)
    for (i in 0 until barW) {
      pixels[i * 4] = 88
      pixels[i * 4 + 1] = 166.toByte()
      pixels[i * 4 + 2] = 255.toByte()
      pixels[i * 4 + 3] = 48
    }
    val layer =
      GraphicsLayer(
        id = 1,
        zIndex = -1,
        bounds = CellRect(2, 2, 54, 3),
        pixelWidth = barW,
        pixelHeight = barH,
        contentHash = 1L,
        rgbaPixels = pixels,
      )
    return TerminalFrame(grid.snapshot(), listOf(layer))
  }

  private fun drawBox(grid: CellGrid, rect: CellRect, fg: TerminalColor, bg: TerminalColor) {
    val fill = Cell(grapheme = " ", fg = fg, bg = bg)
    for (row in rect.top until rect.bottom) {
      for (col in rect.left until rect.right) {
        grid[col, row] = fill
      }
    }
    val horizontal = Cell(grapheme = "─", fg = fg, bg = bg)
    for (col in (rect.left + 1) until (rect.right - 1)) {
      grid[col, rect.top] = horizontal
      grid[col, rect.bottom - 1] = horizontal
    }
    val vertical = Cell(grapheme = "│", fg = fg, bg = bg)
    for (row in (rect.top + 1) until (rect.bottom - 1)) {
      grid[rect.left, row] = vertical
      grid[rect.right - 1, row] = vertical
    }
    grid[rect.left, rect.top] = Cell(grapheme = "╭", fg = fg, bg = bg)
    grid[rect.right - 1, rect.top] = Cell(grapheme = "╮", fg = fg, bg = bg)
    grid[rect.left, rect.bottom - 1] = Cell(grapheme = "╰", fg = fg, bg = bg)
    grid[rect.right - 1, rect.bottom - 1] = Cell(grapheme = "╯", fg = fg, bg = bg)
  }

  private fun writeText(
    grid: CellGrid,
    startCol: Int,
    row: Int,
    text: String,
    fg: TerminalColor,
    bg: TerminalColor,
    bold: Boolean = false,
  ) {
    val attrs = if (bold) CellAttrs(bold = true) else CellAttrs.NONE
    text.forEachIndexed { offset, ch ->
      grid[startCol + offset, row] = Cell(grapheme = ch.toString(), fg = fg, bg = bg, attrs = attrs)
    }
  }
}
