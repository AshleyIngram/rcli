package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.kitty.KittyTerminalProfile
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * Generates a static HTML GitHub Pages conformance dashboard (`index.html`,
 * `conformance-report.json`, `CONFORMANCE_MATRIX.md`, and PNG screenshots under `screenshots/`).
 */
object ConformanceSiteGenerator {
  private const val DASHBOARD_CSS =
    """
    body {
      font-family: system-ui, -apple-system, sans-serif;
      margin: 2rem auto;
      max-width: 1040px;
      background: #0d1117;
      color: #e6edf3;
      line-height: 1.5;
      padding: 0 1rem;
    }
    h1, h2 { color: #f0f6fc; }
    .meta { color: #8b949e; margin-bottom: 1.5rem; }
    .cards {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
      gap: 1rem;
      margin-bottom: 2rem;
    }
    .card {
      background: #161b22;
      border: 1px solid #30363d;
      border-radius: 8px;
      padding: 1rem;
    }
    table {
      width: 100%;
      border-collapse: collapse;
      margin-bottom: 2rem;
      background: #161b22;
      border-radius: 8px;
      overflow: hidden;
    }
    th, td { padding: 0.6rem 0.8rem; border-bottom: 1px solid #21262d; text-align: left; }
    th { background: #1f242c; color: #c9d1d9; }
    .badge {
      padding: 0.15rem 0.5rem;
      border-radius: 999px;
      font-size: 0.8rem;
      font-weight: 600;
    }
    .SUPPORTED { background: #1b4721; color: #56d364; }
    .APPROXIMATED { background: #4d3800; color: #e3b341; }
    .UNSUPPORTED { background: #30363d; color: #8b949e; }
    .FAIL { background: #490202; color: #f85149; }
    .previews {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
      gap: 1rem;
      margin-bottom: 2rem;
    }
    .preview-card {
      margin: 0;
      background: #161b22;
      border: 1px solid #30363d;
      border-radius: 8px;
      padding: 0.75rem;
    }
    .preview-card img {
      display: block;
      max-width: 100%;
      height: auto;
      border: 1px solid #30363d;
      border-radius: 6px;
    }
    .preview-card figcaption {
      margin-top: 0.6rem;
      color: #8b949e;
      font-size: 0.9rem;
    }
    .gallery-banner {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 1rem;
      background: #161b22;
      border: 1px solid #30363d;
      border-left: 4px solid #388bfd;
      border-radius: 8px;
      padding: 0.9rem 1.1rem;
      margin-bottom: 1.5rem;
    }
    .gallery-banner a {
      color: #58a6ff;
      font-weight: 600;
      text-decoration: none;
    }
    .gallery-banner a:hover { text-decoration: underline; }
    code { font-family: ui-monospace, SFMono-Regular, monospace; }
  """

  /** Writes the complete static conformance site into [outputDir]. */
  fun generateSite(
    report: ConformanceReport,
    outputDir: Path,
    previews: List<StandardPreviewSpec> = StandardPreviewGallery.DEFAULT_PREVIEWS,
    profile: StandardTerminalProfile = StandardTerminalProfile(),
    kittyPreviews: List<StandardPreviewSpec> = KittyPreviewGallery.DEFAULT_PREVIEWS,
    kittyProfile: KittyTerminalProfile = KittyTerminalProfile(),
  ) {
    ConformanceReportGenerator.writeReportBundle(
      report = report,
      outputDir = outputDir,
      previews = previews,
      profile = profile,
      kittyPreviews = kittyPreviews,
      kittyProfile = kittyProfile,
    )
    Files.writeString(
      outputDir.resolve("index.html"),
      renderHtml(report = report, previews = previews, kittyPreviews = kittyPreviews),
    )
  }

  /** Renders a self-contained HTML dashboard with strict HTML escaping on all dynamic fields. */
  fun renderHtml(
    report: ConformanceReport,
    previews: List<StandardPreviewSpec> = StandardPreviewGallery.DEFAULT_PREVIEWS,
    kittyPreviews: List<StandardPreviewSpec> = KittyPreviewGallery.DEFAULT_PREVIEWS,
  ): String {
    StandardPreviewGallery.requireUniqueFileNames(previews + kittyPreviews)
    return buildString {
      appendLine("<!DOCTYPE html>")
      appendLine("<html lang=\"en\">")
      appendLine("<head>")
      appendLine("  <meta charset=\"utf-8\">")
      appendLine("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      appendLine("  <title>rcli — RemoteCompose Conformance Dashboard</title>")
      appendLine("  <style>${DASHBOARD_CSS.trimIndent()}</style>")
      appendLine("</head>")
      appendLine("<body>")
      appendLine("  <h1>rcli — RemoteCompose Conformance Dashboard</h1>")
      appendHeaderMeta(report)
      appendLine("  <nav class=\"gallery-banner\" aria-label=\"Visual comparison gallery\">")
      appendLine(
        "    <a href=\"gallery/index.html\">" +
          "3-Player Visual Comparison Gallery " +
          "(CMP Reference vs Kitty Hybrid vs Standard ANSI) →</a>",
      )
      appendLine("  </nav>")
      appendProfileCards(report)
      appendTierTable(report)
      appendPreviewGallery("Visual Previews (Standard Profile)", previews)
      appendPreviewGallery("Visual Previews (Kitty Hybrid Profile)", kittyPreviews)
      appendLine("  <h2>Upstream Opcode Matrix (${report.totalSchemaOpcodes} opcodes)</h2>")
      appendOpcodeTable(report)
      appendLine("</body>")
      appendLine("</html>")
    }
  }

  private fun StringBuilder.appendHeaderMeta(report: ConformanceReport) {
    val artifact = escapeHtml(report.remoteComposeArtifactVersion)
    val schema = escapeHtml(report.schemaVersion)
    val sha = escapeHtml(report.gitSha)
    val generatedAt = escapeHtml(report.generatedAtIso)
    appendLine(
      "  <p class=\"meta\">Upstream <code>$artifact</code> " +
        "(API level <code>${report.remoteComposeApiLevel}</code>, schema <code>$schema</code>) " +
        "&middot; Commit <code>$sha</code> &middot; Generated <code>$generatedAt</code></p>",
    )
  }

  private fun StringBuilder.appendProfileCards(report: ConformanceReport) {
    appendLine("  <div class=\"cards\">")
    for (profile in report.profiles) {
      val pct =
        ConformanceReportGenerator.formatCoveragePct(
          supported = profile.supportedCount,
          approximated = profile.approximatedCount,
          total = report.totalSchemaOpcodes,
        )
      appendLine("    <div class=\"card\">")
      appendLine("      <h2><code>${escapeHtml(profile.profileId)}</code></h2>")
      appendLine("      <p><strong>$pct%</strong> opcode coverage</p>")
      appendLine(
        "      <p>${profile.supportedCount} supported &middot; " +
          "${profile.approximatedCount} approximated &middot; " +
          "${profile.unsupportedCount} unsupported</p>",
      )
      appendLine("    </div>")
    }
    appendLine("  </div>")
  }

  private fun StringBuilder.appendTierTable(report: ConformanceReport) {
    appendLine("  <h2>Conformance Tiers</h2>")
    appendLine(
      "  <table><thead><tr><th>Tier</th><th>Suite</th>" +
        "<th>Passed / Total</th><th>Status</th></tr></thead><tbody>",
    )
    for (tier in report.tiers) {
      val badgeClass = tierStatusBadgeClass(tier.status)
      appendLine(
        "    <tr><td>${escapeHtml(tier.tierId)}</td><td>${escapeHtml(tier.name)}</td>" +
          "<td>${tier.passed} / ${tier.total}</td>" +
          "<td><span class=\"badge $badgeClass\">${escapeHtml(tier.status)}</span></td></tr>",
      )
    }
    appendLine("  </tbody></table>")
  }

  private fun StringBuilder.appendPreviewGallery(
    heading: String,
    previews: List<StandardPreviewSpec>,
  ) {
    if (previews.isEmpty()) return
    appendLine("  <h2>${escapeHtml(heading)}</h2>")
    appendLine("  <div class=\"previews\">")
    for (preview in previews) {
      val fileName = escapeHtml(preview.fileName)
      val title = escapeHtml(preview.title)
      appendLine("    <figure class=\"preview-card\">")
      appendLine("      <img src=\"screenshots/$fileName\" alt=\"$title\">")
      appendLine("      <figcaption>$title</figcaption>")
      appendLine("    </figure>")
    }
    appendLine("  </div>")
  }

  private fun StringBuilder.appendOpcodeTable(report: ConformanceReport) {
    val profileMaps = report.profiles.map { p -> p.profileId to p.opcodes.associateBy { it.id } }
    val allOpcodes = report.profiles.flatMap { it.opcodes }.distinctBy { it.id }.sortedBy { it.id }

    append("  <table><thead><tr><th>ID</th><th>Operation</th><th>Category</th>")
    for ((profileId, _) in profileMaps) {
      append("<th>${escapeHtml(profileId)}</th>")
    }
    appendLine("</tr></thead><tbody>")

    for (op in allOpcodes) {
      append(
        "    <tr><td><code>${op.id}</code></td><td><code>${escapeHtml(op.name)}</code></td>" +
          "<td>${escapeHtml(op.category)}</td>",
      )
      for ((_, map) in profileMaps) {
        val level = map[op.id]?.supportLevel ?: SupportLevel.UNSUPPORTED
        append("<td><span class=\"badge ${level.name}\">${level.name}</span></td>")
      }
      appendLine("</tr>")
    }
    appendLine("  </tbody></table>")
  }

  internal fun tierStatusBadgeClass(status: String): String {
    val normalized = status.trim().uppercase(Locale.ROOT)
    return when {
      normalized.startsWith("PASS") || normalized.startsWith("ACTIVE") -> "SUPPORTED"
      normalized.startsWith("FAIL") -> "FAIL"
      else -> "UNSUPPORTED"
    }
  }

  internal fun escapeHtml(input: String): String =
    buildString(input.length) {
      for (ch in input) {
        when (ch) {
          '&' -> append("&amp;")
          '<' -> append("&lt;")
          '>' -> append("&gt;")
          '"' -> append("&quot;")
          '\'' -> append("&#39;")
          else -> append(ch)
        }
      }
    }
}
