package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedFixture
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier3.ImageParityMetrics
import codes.ingram.rcli.conformance.tier3.ImageParityResult
import codes.ingram.rcli.conformance.tier3.KittyTier3Result
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.kitty.KittyTerminalProfile
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Locale
import javax.imageio.ImageIO

/** Configuration controlling deterministic side-by-side corpus gallery rendering. */
data class CorpusGalleryConfig(
  val metrics: TerminalMetrics = DEFAULT_METRICS,
  val theme: TerminalTheme = TerminalTheme.DARK,
  val initialEpochMillis: Long = FakeRemoteClock.DEFAULT_EPOCH_MILLIS,
  val minSsim: Double = KittyTier3Result.DEFAULT_MIN_SSIM,
) {
  init {
    require(minSsim in -1.0..1.0) { "minSsim must be in [-1.0, 1.0], was $minSsim" }
  }

  companion object {
    /** Default terminal viewport (`60x24`) balancing readability and compact gallery PNGs. */
    val DEFAULT_METRICS: TerminalMetrics = TerminalMetrics(columns = 60, rows = 24)
  }
}

/** Relative image filenames written under `images/` for a single [CorpusGalleryEntry]. */
data class CorpusGalleryImages(
  val standardPng: String?,
  val kittyReferencePng: String?,
  val kittyCompositedPng: String?,
  val diffPng: String?,
)

/** Rendered side-by-side comparison metadata for a single `.rc` fixture in the corpus gallery. */
data class CorpusGalleryEntry(
  val id: String,
  val fileName: String,
  val category: String,
  val sizeBytes: Int,
  val images: CorpusGalleryImages,
  val parity: ImageParityResult?,
  val malformedSequences: List<String>,
  val errorMessage: String?,
) {
  /**
   * `true` when both Standard and Kitty renders succeeded, zero malformed sequences, and SSIM ok.
   */
  fun passed(minSsim: Double = KittyTier3Result.DEFAULT_MIN_SSIM): Boolean =
    errorMessage == null &&
      images.standardPng != null &&
      images.kittyReferencePng != null &&
      images.kittyCompositedPng != null &&
      malformedSequences.isEmpty() &&
      parity != null &&
      parity.ssim >= minSsim
}

/** Aggregated output summary of [CorpusGalleryGenerator.generate]. */
data class CorpusGalleryResult(
  val outputDir: Path,
  val corpusLabel: String,
  val config: CorpusGalleryConfig,
  val entries: List<CorpusGalleryEntry>,
) {
  val totalCount: Int = entries.size
  val passedCount: Int = entries.count { it.passed(config.minSsim) }
  val failedCount: Int = totalCount - passedCount
  val minSsim: Double? = entries.mapNotNull { it.parity?.ssim }.minOrNull()
}

/**
 * Renders every `.rc` fixture in a curated or fetched upstream corpus side-by-side across Standard
 * ANSI, direct Kitty Hybrid frame, Kitty wire-composited virtual terminal, and 3-panel 4x diff PNG,
 * writing a self-contained static HTML gallery (`index.html` and PNGs under `images/`).
 */
object CorpusGalleryGenerator {
  private val UNSAFE_FILE_STEM_CHARS: Regex = Regex("[^A-Za-z0-9._-]")

  /**
   * Renders all [fixtures] into [outputDir] (`index.html` and PNGs under `images/`). Per-fixture
   * render failures are captured in [CorpusGalleryEntry.errorMessage] so the remaining corpus still
   * renders for inspection.
   */
  fun generate(
    fixtures: List<CuratedFixture>,
    outputDir: Path,
    corpusLabel: String = "curated",
    config: CorpusGalleryConfig = CorpusGalleryConfig(),
    standardProfile: StandardTerminalProfile = StandardTerminalProfile(),
    kittyProfile: KittyTerminalProfile = KittyTerminalProfile(),
  ): CorpusGalleryResult {
    require(corpusLabel.isNotBlank()) { "corpusLabel must not be blank" }
    val imagesDir = outputDir.resolve("images")
    if (Files.isDirectory(imagesDir)) {
      Files.list(imagesDir).use { stream ->
        stream.filter(Files::isRegularFile).forEach(Files::deleteIfExists)
      }
    }
    Files.createDirectories(imagesDir)

    val usedStems = HashSet<String>(fixtures.size)
    val entries = fixtures.map { fixture ->
      val stem = uniqueSafeFileStem(fixture.id, usedStems)
      renderFixture(fixture, stem, imagesDir, config, standardProfile, kittyProfile)
    }
    val result =
      CorpusGalleryResult(
        outputDir = outputDir,
        corpusLabel = corpusLabel,
        config = config,
        entries = Collections.unmodifiableList(entries),
      )
    Files.writeString(outputDir.resolve("index.html"), renderHtml(result))
    return result
  }

  /**
   * Renders a self-contained dark-mode HTML gallery with client-side filtering and strict escaping.
   */
  fun renderHtml(result: CorpusGalleryResult): String = buildString {
    val minSsimText = result.minSsim?.let { formatFixed(it, 4) } ?: "n/a"
    appendLine("<!DOCTYPE html>")
    appendLine("<html lang=\"en\">")
    appendLine("<head>")
    appendLine("  <meta charset=\"utf-8\">")
    appendLine("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
    appendLine("  <title>rcli — Corpus Visual Gallery (${escapeHtml(result.corpusLabel)})</title>")
    appendLine("  <style>${GALLERY_CSS.trimIndent()}</style>")
    appendLine("</head>")
    appendLine("<body>")
    appendLine("  <h1>rcli — Corpus Visual Gallery</h1>")
    appendLine(
      "  <p class=\"meta\">Corpus: <code>${escapeHtml(result.corpusLabel)}</code> | " +
        "Fixtures: <strong>${result.totalCount}</strong> | " +
        "Passed: <strong>${result.passedCount}</strong> | " +
        "Failed: <strong>${result.failedCount}</strong> | " +
        "Min SSIM: <code>$minSsimText</code> | " +
        "Viewport: <code>${result.config.metrics.columns}×${result.config.metrics.rows}</code></p>",
    )
    appendFilterControls(result)
    if (result.entries.isEmpty()) {
      appendLine("  <p class=\"empty\">No fixtures were supplied to the gallery generator.</p>")
    } else {
      appendLine("  <div id=\"gallery\">")
      for (entry in result.entries) {
        appendEntryCard(entry, result.config.minSsim)
      }
      appendLine("  </div>")
    }
    appendLine("  <script>${FILTER_JS.trimIndent()}</script>")
    appendLine("</body>")
    appendLine("</html>")
  }

  private fun renderFixture(
    fixture: CuratedFixture,
    stem: String,
    imagesDir: Path,
    config: CorpusGalleryConfig,
    standardProfile: StandardTerminalProfile,
    kittyProfile: KittyTerminalProfile,
  ): CorpusGalleryEntry {
    val bytes = fixture.bytes()
    val errors = ArrayList<String>()

    val standardPng = runNonFatal {
      renderStandardPng(bytes, config, standardProfile)
    }
      .fold(
        onSuccess = { pngBytes ->
          val fileName = "$stem-standard.png"
          Files.write(imagesDir.resolve(fileName), pngBytes)
          fileName
        },
        onFailure = { error ->
          errors.add("Standard: ${error.message ?: error::class.simpleName}")
          null
        },
      )

    val kittyResult = runNonFatal {
      ImageParityMetrics.runKittyTier3(
        fixtureId = fixture.id,
        bytes = bytes,
        metrics = config.metrics,
        theme = config.theme,
        profile = kittyProfile,
        initialEpochMillis = config.initialEpochMillis,
      )
    }
      .fold(
        onSuccess = { it },
        onFailure = { error ->
          errors.add("Kitty: ${error.message ?: error::class.simpleName}")
          null
        },
      )

    var kittyRefPng: String? = null
    var kittyWirePng: String? = null
    var diffPng: String? = null
    if (kittyResult != null) {
      val refBytes = kittyResult.referencePng()
      val wireBytes = kittyResult.compositedPng()
      kittyRefPng = "$stem-kitty-ref.png"
      kittyWirePng = "$stem-kitty-wire.png"
      Files.write(imagesDir.resolve(kittyRefPng), refBytes)
      Files.write(imagesDir.resolve(kittyWirePng), wireBytes)

      val refImg = ImageIO.read(ByteArrayInputStream(refBytes))
      val wireImg = ImageIO.read(ByteArrayInputStream(wireBytes))
      if (refImg != null && wireImg != null) {
        val diffBytes = ImageParityMetrics.renderSideBySideDiffPng(refImg, wireImg)
        diffPng = "$stem-diff.png"
        Files.write(imagesDir.resolve(diffPng), diffBytes)
      }
    }

    return CorpusGalleryEntry(
      id = fixture.id,
      fileName = fixture.fileName,
      category = fixture.category,
      sizeBytes = fixture.sizeBytes,
      images =
        CorpusGalleryImages(
          standardPng = standardPng,
          kittyReferencePng = kittyRefPng,
          kittyCompositedPng = kittyWirePng,
          diffPng = diffPng,
        ),
      parity = kittyResult?.parity,
      malformedSequences = kittyResult?.malformedSequences ?: emptyList(),
      errorMessage = errors.takeIf { it.isNotEmpty() }?.joinToString(" | "),
    )
  }

  private fun StringBuilder.appendFilterControls(result: CorpusGalleryResult) {
    appendLine("  <div class=\"controls\">")
    appendLine(
      "    <input id=\"search\" type=\"search\" " +
        "placeholder=\"Filter by fixture id or category...\">",
    )
    appendLine(
      "    <button type=\"button\" data-filter=\"all\" class=\"active\">" +
        "All (${result.totalCount})</button>",
    )
    appendLine(
      "    <button type=\"button\" data-filter=\"pass\">Passed (${result.passedCount})</button>",
    )
    appendLine(
      "    <button type=\"button\" data-filter=\"fail\">Failed (${result.failedCount})</button>",
    )
    appendLine("  </div>")
  }

  private fun StringBuilder.appendEntryCard(entry: CorpusGalleryEntry, minSsim: Double) {
    val passed = entry.passed(minSsim)
    val status = if (passed) "pass" else "fail"
    val badgeClass = if (passed) "PASS" else "FAIL"
    val searchKey = "${entry.id} ${entry.category} ${entry.fileName}".lowercase(Locale.ROOT)
    appendLine(
      "    <section class=\"fixture\" data-status=\"$status\" " +
        "data-search=\"${escapeHtml(searchKey)}\">",
    )
    appendLine("      <div class=\"fixture-header\">")
    appendLine(
      "        <h2><code>${escapeHtml(entry.id)}</code> " +
        "<span class=\"badge $badgeClass\">$badgeClass</span> " +
        "<span class=\"badge CAT\">${escapeHtml(entry.category)}</span></h2>",
    )
    val parityText =
      entry.parity?.let { p ->
        "SSIM: <code>${formatFixed(p.ssim, 4)}</code> | " +
          "MAD: <code>${formatFixed(p.meanAbsoluteDiff, 4)}</code> | " +
          "Mismatch: <code>${formatFixed(p.mismatchedPixelRatio * 100.0, 2)}%</code>"
      } ?: "Parity: <code>n/a</code>"
    appendLine(
      "        <div class=\"stats\">${escapeHtml(entry.fileName)} (${entry.sizeBytes} B) | " +
        "$parityText</div>",
    )
    appendLine("      </div>")

    if (entry.errorMessage != null) {
      appendLine("      <p class=\"error\">${escapeHtml(entry.errorMessage)}</p>")
    }
    if (entry.malformedSequences.isNotEmpty()) {
      appendLine(
        "      <p class=\"error\">Malformed sequences: " +
          "${escapeHtml(entry.malformedSequences.joinToString(", "))}</p>",
      )
    }

    appendLine("      <div class=\"panels\">")
    appendImagePanel("Standard ANSI", entry.images.standardPng, "${entry.id} Standard ANSI")
    appendImagePanel("Kitty Hybrid (Direct)", entry.images.kittyReferencePng, "${entry.id} Kitty")
    appendImagePanel(
      "Kitty Wire (Composited)",
      entry.images.kittyCompositedPng,
      "${entry.id} Kitty wire",
    )
    appendLine("      </div>")

    if (entry.images.diffPng != null) {
      val openAttr = if (!passed) " open" else ""
      appendLine("      <details$openAttr>")
      appendLine(
        "        <summary>3-Panel Parity Diff (Direct | Wire | 4× Amplified Diff)</summary>",
      )
      appendLine(
        "        <img class=\"diff-img\" src=\"images/${escapeHtml(entry.images.diffPng)}\" " +
          "alt=\"${escapeHtml(entry.id)} diff\" loading=\"lazy\">",
      )
      appendLine("      </details>")
    }
    appendLine("    </section>")
  }

  private fun StringBuilder.appendImagePanel(label: String, fileName: String?, alt: String) {
    appendLine("        <figure class=\"panel\">")
    appendLine("          <figcaption>${escapeHtml(label)}</figcaption>")
    if (fileName != null) {
      appendLine(
        "          <img src=\"images/${escapeHtml(fileName)}\" " +
          "alt=\"${escapeHtml(alt)}\" loading=\"lazy\">",
      )
    } else {
      appendLine("          <div class=\"missing\">Render failed</div>")
    }
    appendLine("        </figure>")
  }

  internal fun uniqueSafeFileStem(rawId: String, usedStems: MutableSet<String>): String {
    val sanitized = rawId.replace(UNSAFE_FILE_STEM_CHARS, "_").trimStart('.').ifBlank { "fixture" }
    if (usedStems.add(sanitized)) return sanitized
    var suffix = 2
    while (true) {
      val candidate = "${sanitized}_$suffix"
      if (usedStems.add(candidate)) return candidate
      suffix++
    }
  }

  private const val GALLERY_CSS =
    """
    body {
      font-family: system-ui, -apple-system, sans-serif;
      margin: 1.5rem auto;
      max-width: 1440px;
      background: #0d1117;
      color: #e6edf3;
      line-height: 1.5;
      padding: 0 1rem;
    }
    h1, h2 { color: #f0f6fc; margin: 0 0 0.5rem 0; }
    .meta { color: #8b949e; margin-bottom: 1rem; }
    .controls { display: flex; flex-wrap: wrap; gap: 0.5rem; margin-bottom: 1.5rem; }
    .controls input {
      flex: 1 1 260px;
      padding: 0.45rem 0.7rem;
      border-radius: 6px;
      border: 1px solid #30363d;
      background: #161b22;
      color: #e6edf3;
    }
    .controls button {
      padding: 0.45rem 0.85rem;
      border-radius: 6px;
      border: 1px solid #30363d;
      background: #161b22;
      color: #c9d1d9;
      cursor: pointer;
    }
    .controls button.active { background: #1f6feb; border-color: #388bfd; color: #ffffff; }
    .fixture {
      background: #161b22;
      border: 1px solid #30363d;
      border-radius: 8px;
      padding: 1rem;
      margin-bottom: 1.25rem;
    }
    .fixture-header {
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      align-items: baseline;
      gap: 0.5rem;
      margin-bottom: 0.75rem;
    }
    .stats { color: #8b949e; font-size: 0.9rem; }
    .badge {
      padding: 0.12rem 0.5rem;
      border-radius: 999px;
      font-size: 0.75rem;
      font-weight: 600;
      vertical-align: middle;
    }
    .PASS { background: #1b4721; color: #56d364; }
    .FAIL { background: #490202; color: #f85149; }
    .CAT { background: #21262d; color: #8b949e; }
    .error { color: #f85149; font-size: 0.9rem; margin: 0.25rem 0 0.75rem 0; }
    .panels {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
      gap: 0.75rem;
    }
    .panel { margin: 0; }
    .panel figcaption { color: #8b949e; font-size: 0.85rem; margin-bottom: 0.35rem; }
    .panel img, .diff-img {
      display: block;
      max-width: 100%;
      height: auto;
      border: 1px solid #30363d;
      border-radius: 6px;
      background: #010409;
    }
    .missing {
      padding: 2rem 1rem;
      text-align: center;
      color: #f85149;
      border: 1px dashed #490202;
      border-radius: 6px;
    }
    details { margin-top: 0.75rem; }
    summary { cursor: pointer; color: #58a6ff; font-size: 0.9rem; }
    .diff-img { margin-top: 0.5rem; }
    .hidden { display: none; }
    code { font-family: ui-monospace, SFMono-Regular, monospace; }
  """

  private const val FILTER_JS =
    """
    (() => {
      const search = document.getElementById('search');
      const buttons = Array.from(document.querySelectorAll('.controls button'));
      const cards = Array.from(document.querySelectorAll('.fixture'));
      let statusFilter = 'all';
      function apply() {
        const q = (search.value || '').trim().toLowerCase();
        for (const card of cards) {
          const okStatus = statusFilter === 'all' || card.dataset.status === statusFilter;
          const okText = !q || (card.dataset.search || '').includes(q);
          card.classList.toggle('hidden', !(okStatus && okText));
        }
      }
      search.addEventListener('input', apply);
      for (const btn of buttons) {
        btn.addEventListener('click', () => {
          statusFilter = btn.dataset.filter;
          for (const b of buttons) b.classList.toggle('active', b === btn);
          apply();
        });
      }
    })();
  """
}

private fun renderStandardPng(
  bytes: ByteArray,
  config: CorpusGalleryConfig,
  profile: StandardTerminalProfile,
): ByteArray {
  val player =
    TerminalDocumentPlayer(profile = profile, clock = FakeRemoteClock(config.initialEpochMillis))
      .apply {
        setViewport(config.metrics)
        setTheme(config.theme)
        load(bytes)
      }
  val frame = player.renderFrame().frame
  return AnsiToPngRenderer.renderToPng(frame, theme = config.theme)
}

private inline fun <T> runNonFatal(block: () -> T): Result<T> =
  runCatching(block).onFailure { error -> if (error is Error) throw error }

private fun formatFixed(value: Double, decimals: Int): String =
  String.format(Locale.ROOT, "%.${decimals}f", value)

private fun escapeHtml(text: String): String =
  text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&#39;")
