package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedFixture
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier3.ImageParityMetrics
import codes.ingram.rcli.conformance.tier3.ImageParityResult
import codes.ingram.rcli.conformance.tier3.KittyTier3Result
import codes.ingram.rcli.core.context.SystemColorPalette
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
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
  val dashboardHref: String? = null,
) {
  init {
    require(minSsim in -1.0..1.0) { "minSsim must be in [-1.0, 1.0], was $minSsim" }
    if (dashboardHref != null) {
      require(isSafeDashboardHref(dashboardHref)) {
        "dashboardHref must be a safe relative path or https:// URL, was: $dashboardHref"
      }
    }
  }

  companion object {
    private const val HTTPS_SCHEME = "https://"
    private const val MIN_PRINTABLE_ASCII = 0x20
    private const val ASCII_DEL = 0x7F

    /**
     * Default terminal viewport (`60x24` at `10x20` px cells = `600x480` px) matching
     * [AnsiToPngRenderer]'s default cell raster so Standard ANSI, Kitty Hybrid, and external CMP
     * reference renders share identical layout and pixel dimensions.
     */
    val DEFAULT_METRICS: TerminalMetrics =
      TerminalMetrics(
        columns = 60,
        rows = 24,
        cellPixelWidth = 10f,
        cellPixelHeight = 20f,
        density = 1f,
      )

    /**
     * Returns `true` only for safe relative paths or `https://` URLs without control characters,
     * backslashes, leading/trailing whitespace, protocol-relative prefixes (`//`), or unsafe
     * schemes (such as `javascript:`, `data:`, `http:`, etc.).
     */
    internal fun isSafeDashboardHref(href: String): Boolean {
      if (href.isBlank() || href != href.trim()) return false
      if (href.any { it.code < MIN_PRINTABLE_ASCII || it.code == ASCII_DEL || it == '\\' }) {
        return false
      }
      if (href.startsWith(HTTPS_SCHEME, ignoreCase = true)) {
        return href.length > HTTPS_SCHEME.length
      }
      if (href.startsWith("//")) return false
      val firstDelimiter = href.indexOfAny(charArrayOf('/', '?', '#'))
      val firstSegment = if (firstDelimiter == -1) href else href.substring(0, firstDelimiter)
      return ':' !in firstSegment
    }
  }
}

/** Relative image filenames written under `images/` for a single [CorpusGalleryEntry]. */
data class CorpusGalleryImages(
  val standardPng: String?,
  val kittyReferencePng: String?,
  val kittyCompositedPng: String?,
  val diffPng: String?,
  val referencePng: String? = null,
  val referenceDiffPng: String? = null,
)

/** Parity metrics comparing Kitty wire round-trip and optional external CMP reference player. */
data class CorpusGalleryParity(
  val wire: ImageParityResult?,
  val reference: ImageParityResult? = null,
  val referenceError: String? = null,
)

/** Rendered side-by-side comparison metadata for a single `.rc` fixture in the corpus gallery. */
data class CorpusGalleryEntry(
  val id: String,
  val fileName: String,
  val category: String,
  val sizeBytes: Int,
  val images: CorpusGalleryImages,
  val parityMetrics: CorpusGalleryParity,
  val malformedSequences: List<String>,
  val errorMessage: String?,
) {
  /** Kitty wire round-trip parity (Direct frame vs Kitty virtual terminal composite). */
  val parity: ImageParityResult?
    get() = parityMetrics.wire

  /** Visual parity comparing external CMP reference player against Kitty composited output. */
  val referenceParity: ImageParityResult?
    get() = parityMetrics.reference

  /** Diagnostic error when external CMP reference rendering or diffing failed for this fixture. */
  val referenceError: String?
    get() = parityMetrics.referenceError

  /**
   * `true` when Standard and Kitty renders succeeded, zero malformed sequences, and wire SSIM ok.
   */
  fun passed(minSsim: Double = KittyTier3Result.DEFAULT_MIN_SSIM): Boolean {
    val wire = parityMetrics.wire
    return errorMessage == null &&
      images.standardPng != null &&
      images.kittyReferencePng != null &&
      images.kittyCompositedPng != null &&
      malformedSequences.isEmpty() &&
      wire != null &&
      wire.ssim >= minSsim
  }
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
  val minReferenceSsim: Double? = entries.mapNotNull { it.referenceParity?.ssim }.minOrNull()
  val hasReferenceImages: Boolean = entries.any { it.images.referencePng != null }
}

/**
 * Renders every `.rc` fixture in a curated or fetched upstream corpus side-by-side across an
 * optional external CMP reference player (`yschimke/rc-players`), Kitty Hybrid, Standard ANSI, and
 * 3-panel 4x diff PNGs, writing a self-contained static HTML gallery (`index.html` and PNGs under
 * `images/`).
 */
object CorpusGalleryGenerator {
  private const val RENDERER_CELL_WIDTH_PX = 10
  private const val RENDERER_CELL_HEIGHT_PX = 20
  private val UNSAFE_FILE_STEM_CHARS: Regex = Regex("[^A-Za-z0-9._-]")

  /**
   * Renders all [fixtures] into [outputDir] (`index.html` and PNGs under `images/`). When
   * [referenceRenderer] is non-null, all reference PNGs are generated in a single batch call.
   * Per-fixture render failures are captured in [CorpusGalleryEntry.errorMessage] so the remaining
   * corpus still renders for inspection.
   */
  fun generate(
    fixtures: List<CuratedFixture>,
    outputDir: Path,
    corpusLabel: String = "curated",
    config: CorpusGalleryConfig = CorpusGalleryConfig(),
    standardProfile: StandardTerminalProfile =
      StandardTerminalProfile(
        defaultBackdrop =
          TerminalColor.Rgb(
            if (config.theme == TerminalTheme.LIGHT) AnsiToPngRenderer.LIGHT_BG_ARGB
            else AnsiToPngRenderer.DARK_BG_ARGB,
          ),
      ),
    kittyProfile: KittyTerminalProfile = KittyTerminalProfile(),
    referenceRenderer: ReferenceBatchRenderer? =
      SubprocessCmpReferenceRenderer.fromSystemPropertyOrNull(),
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
    val fixtureStems = fixtures.map { fixture ->
      fixture to uniqueSafeFileStem(fixture.id, usedStems)
    }
    val referenceOutcomes = runReferenceBatch(fixtureStems, imagesDir, config, referenceRenderer)

    val entries = fixtureStems.map { (fixture, stem) ->
      renderFixture(
        fixture = fixture,
        stem = stem,
        imagesDir = imagesDir,
        config = config,
        standardProfile = standardProfile,
        kittyProfile = kittyProfile,
        referenceOutcome = referenceOutcomes[stem],
      )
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
   * Renders a self-contained dark-mode HTML gallery with filtering, sorting, and strict escaping.
   */
  fun renderHtml(result: CorpusGalleryResult): String = buildString {
    val minWireSsimText = result.minSsim?.let { formatFixed(it, 4) } ?: "n/a"
    val minRefSsimText = result.minReferenceSsim?.let { formatFixed(it, 4) } ?: "n/a"
    appendLine("<!DOCTYPE html>")
    appendLine("<html lang=\"en\">")
    appendLine("<head>")
    appendLine("  <meta charset=\"utf-8\">")
    appendLine("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
    appendLine("  <title>rcli — Corpus Visual Gallery (${escapeHtml(result.corpusLabel)})</title>")
    appendLine("  <style>${GALLERY_CSS.trimIndent()}</style>")
    appendLine("</head>")
    appendLine("<body>")
    val dashboardHref = result.config.dashboardHref
    if (dashboardHref != null) {
      appendLine("  <nav class=\"back-nav\" aria-label=\"Conformance dashboard\">")
      appendLine(
        "    <a class=\"back-link\" href=\"${escapeHtml(dashboardHref)}\">" +
          "← Back to Conformance Dashboard</a>",
      )
      appendLine("  </nav>")
    }
    appendLine("  <h1>rcli — Corpus Visual Gallery</h1>")
    appendLine(
      "  <p class=\"meta\">Corpus: <code>${escapeHtml(result.corpusLabel)}</code> | " +
        "Fixtures: <strong>${result.totalCount}</strong> | " +
        "Passed: <strong>${result.passedCount}</strong> | " +
        "Failed: <strong>${result.failedCount}</strong> | " +
        "Min Ref SSIM: <code>$minRefSsimText</code> | " +
        "Min Wire SSIM: <code>$minWireSsimText</code> | " +
        "Viewport: <code>${result.config.metrics.columns}×${result.config.metrics.rows}</code></p>",
    )
    appendFilterControls(result)
    if (result.entries.isEmpty()) {
      appendLine("  <p class=\"empty\">No fixtures were supplied to the gallery generator.</p>")
    } else {
      appendLine("  <div id=\"gallery\">")
      for ((index, entry) in result.entries.withIndex()) {
        appendEntryCard(entry, index, result.config.minSsim, result.hasReferenceImages)
      }
      appendLine("  </div>")
    }
    appendLine("  <script>${FILTER_JS.trimIndent()}</script>")
    appendLine("</body>")
    appendLine("</html>")
  }

  private fun runReferenceBatch(
    fixtureStems: List<Pair<CuratedFixture, String>>,
    imagesDir: Path,
    config: CorpusGalleryConfig,
    referenceRenderer: ReferenceBatchRenderer?,
  ): Map<String, ReferenceRenderOutcome> {
    if (referenceRenderer == null || fixtureStems.isEmpty()) return emptyMap()
    val refWidthPx = config.metrics.columns * RENDERER_CELL_WIDTH_PX
    val refHeightPx = config.metrics.rows * RENDERER_CELL_HEIGHT_PX
    val jobs = fixtureStems.map { (fixture, stem) ->
      ReferenceRenderJob(
        id = stem,
        rcBytes = fixture.bytes(),
        outputPng = imagesDir.resolve("$stem-ref.png"),
        widthPx = refWidthPx,
        heightPx = refHeightPx,
        theme = config.theme,
        epochMillis = config.initialEpochMillis,
      )
    }
    return runNonFatal { referenceRenderer.renderBatch(jobs) }
      .getOrElse { error ->
        val msg = "CMP batch failed: ${error.message ?: error::class.simpleName}"
        fixtureStems.associate { (_, stem) -> stem to ReferenceRenderOutcome.Failure(msg) }
      }
  }

  private fun renderFixture(
    fixture: CuratedFixture,
    stem: String,
    imagesDir: Path,
    config: CorpusGalleryConfig,
    standardProfile: StandardTerminalProfile,
    kittyProfile: KittyTerminalProfile,
    referenceOutcome: ReferenceRenderOutcome?,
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
    var wireBytes: ByteArray? = null
    if (kittyResult != null) {
      val refBytes = kittyResult.referencePng()
      val composited = kittyResult.compositedPng()
      wireBytes = composited
      kittyRefPng = "$stem-kitty-ref.png"
      kittyWirePng = "$stem-kitty-wire.png"
      Files.write(imagesDir.resolve(kittyRefPng), refBytes)
      Files.write(imagesDir.resolve(kittyWirePng), composited)
      diffPng = writeSideBySideDiff(imagesDir, "$stem-diff.png", refBytes, composited)
    }

    val refComparison = resolveReferenceComparison(stem, imagesDir, wireBytes, referenceOutcome)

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
          referencePng = refComparison.referencePng,
          referenceDiffPng = refComparison.referenceDiffPng,
        ),
      parityMetrics =
        CorpusGalleryParity(
          wire = kittyResult?.parity,
          reference = refComparison.parity,
          referenceError = refComparison.errorMessage,
        ),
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
    if (result.hasReferenceImages) {
      appendLine(
        "    <button type=\"button\" id=\"sort-toggle\" data-sort=\"default\">" +
          "Sort: Lowest Ref SSIM</button>",
      )
    }
    appendLine("  </div>")
  }

  private fun StringBuilder.appendEntryCard(
    entry: CorpusGalleryEntry,
    index: Int,
    minSsim: Double,
    showReferencePanel: Boolean,
  ) {
    val passed = entry.passed(minSsim)
    val status = if (passed) "pass" else "fail"
    val badgeClass = if (passed) "PASS" else "FAIL"
    val searchKey = "${entry.id} ${entry.category} ${entry.fileName}".lowercase(Locale.ROOT)
    val refSsimAttr = entry.referenceParity?.ssim?.let { formatFixed(it, 6) } ?: "2.0"
    appendLine(
      "    <section class=\"fixture\" data-status=\"$status\" data-index=\"$index\" " +
        "data-ref-ssim=\"$refSsimAttr\" data-search=\"${escapeHtml(searchKey)}\">",
    )
    appendLine("      <div class=\"fixture-header\">")
    appendLine(
      "        <h2><code>${escapeHtml(entry.id)}</code> " +
        "<span class=\"badge $badgeClass\">$badgeClass</span> " +
        "<span class=\"badge CAT\">${escapeHtml(entry.category)}</span></h2>",
    )
    appendLine("        <div class=\"stats\">${formatEntryStats(entry)}</div>")
    appendLine("      </div>")

    if (entry.errorMessage != null) {
      appendLine("      <p class=\"error\">${escapeHtml(entry.errorMessage)}</p>")
    }
    val refError = entry.referenceError
    if (refError != null) {
      appendLine("      <p class=\"error\">Reference (CMP): ${escapeHtml(refError)}</p>")
    }
    if (entry.malformedSequences.isNotEmpty()) {
      appendLine(
        "      <p class=\"error\">Malformed sequences: " +
          "${escapeHtml(entry.malformedSequences.joinToString(", "))}</p>",
      )
    }

    appendLine("      <div class=\"panels\">")
    if (showReferencePanel) {
      appendImagePanel("Reference (CMP)", entry.images.referencePng, "${entry.id} CMP Reference")
      appendImagePanel(
        "Kitty Hybrid (Composited)",
        entry.images.kittyCompositedPng,
        "${entry.id} Kitty Hybrid",
      )
      appendImagePanel("Standard ANSI", entry.images.standardPng, "${entry.id} Standard ANSI")
    } else {
      appendImagePanel("Standard ANSI", entry.images.standardPng, "${entry.id} Standard ANSI")
      appendImagePanel("Kitty Hybrid (Direct)", entry.images.kittyReferencePng, "${entry.id} Kitty")
      appendImagePanel(
        "Kitty Wire (Composited)",
        entry.images.kittyCompositedPng,
        "${entry.id} Kitty wire",
      )
    }
    appendLine("      </div>")
    appendDiffDetails(entry, passed, minSsim)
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
    .back-nav { margin-bottom: 0.75rem; }
    .back-link {
      color: #58a6ff;
      font-size: 0.9rem;
      font-weight: 600;
      text-decoration: none;
    }
    .back-link:hover { text-decoration: underline; }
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
      const gallery = document.getElementById('gallery');
      const filterButtons = Array.from(document.querySelectorAll('.controls button[data-filter]'));
      const sortBtn = document.getElementById('sort-toggle');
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
      for (const btn of filterButtons) {
        btn.addEventListener('click', () => {
          statusFilter = btn.dataset.filter;
          for (const b of filterButtons) b.classList.toggle('active', b === btn);
          apply();
        });
      }
      if (sortBtn && gallery) {
        sortBtn.addEventListener('click', () => {
          const bySsim = sortBtn.dataset.sort !== 'ssim';
          sortBtn.dataset.sort = bySsim ? 'ssim' : 'default';
          sortBtn.classList.toggle('active', bySsim);
          const sorted = [...cards].sort((a, b) =>
            bySsim
              ? parseFloat(a.dataset.refSsim || '2') - parseFloat(b.dataset.refSsim || '2')
              : parseInt(a.dataset.index || '0', 10) - parseInt(b.dataset.index || '0', 10)
          );
          for (const card of sorted) gallery.appendChild(card);
        });
      }
    })();
  """
}

private data class ReferenceComparison(
  val referencePng: String? = null,
  val referenceDiffPng: String? = null,
  val parity: ImageParityResult? = null,
  val errorMessage: String? = null,
)

private fun resolveReferenceComparison(
  stem: String,
  imagesDir: Path,
  wireBytes: ByteArray?,
  referenceOutcome: ReferenceRenderOutcome?,
): ReferenceComparison {
  if (referenceOutcome is ReferenceRenderOutcome.Failure) {
    return ReferenceComparison(errorMessage = referenceOutcome.message)
  }
  if (referenceOutcome !is ReferenceRenderOutcome.Success) return ReferenceComparison()
  val refFileName = "$stem-ref.png"
  val refPath = imagesDir.resolve(refFileName)
  if (!Files.isRegularFile(refPath)) {
    return ReferenceComparison(errorMessage = "Missing reference PNG output: $refFileName")
  }
  if (wireBytes == null) return ReferenceComparison(referencePng = refFileName)
  val cmpBytes = Files.readAllBytes(refPath)
  var parity: ImageParityResult? = null
  var diffPng: String? = null
  var diffError: String? = null
  runNonFatal {
    parity = ImageParityMetrics.comparePng(cmpBytes, wireBytes)
    diffPng = writeSideBySideDiff(imagesDir, "$stem-ref-diff.png", cmpBytes, wireBytes)
  }
    .onFailure { error -> diffError = "Ref diff: ${error.message ?: error::class.simpleName}" }
  return ReferenceComparison(
    referencePng = refFileName,
    referenceDiffPng = diffPng,
    parity = parity,
    errorMessage = diffError,
  )
}

private fun formatEntryStats(entry: CorpusGalleryEntry): String {
  val refText =
    entry.referenceParity?.let { p ->
      "Ref SSIM: <code>${formatFixed(p.ssim, 4)}</code> | " +
        "Ref Mismatch: <code>${formatFixed(p.mismatchedPixelRatio * 100.0, 2)}%</code> | "
    } ?: ""
  val wireText =
    entry.parity?.let { p -> "Wire SSIM: <code>${formatFixed(p.ssim, 4)}</code>" }
      ?: "Wire SSIM: <code>n/a</code>"
  return "${escapeHtml(entry.fileName)} (${entry.sizeBytes} B) | $refText$wireText"
}

private fun StringBuilder.appendDiffDetails(
  entry: CorpusGalleryEntry,
  passed: Boolean,
  minSsim: Double,
) {
  val refDiff = entry.images.referenceDiffPng
  val wireDiff = entry.images.diffPng
  if (refDiff != null) {
    val openAttr = if ((entry.referenceParity?.ssim ?: 1.0) < minSsim) " open" else ""
    val imgSrc = "images/${escapeHtml(refDiff)}"
    appendLine("      <details$openAttr>")
    appendLine(
      "        <summary>3-Panel Reference Diff " +
        "(Reference CMP | Kitty Hybrid | 4× Amplified Diff)</summary>",
    )
    appendLine(
      "        <img class=\"diff-img\" src=\"$imgSrc\" " +
        "alt=\"${escapeHtml(entry.id)} reference diff\" loading=\"lazy\">",
    )
    appendLine("      </details>")
  } else if (wireDiff != null) {
    val openAttr = if (!passed) " open" else ""
    val imgSrc = "images/${escapeHtml(wireDiff)}"
    appendLine("      <details$openAttr>")
    appendLine(
      "        <summary>3-Panel Wire Parity Diff (Direct | Wire | 4× Amplified Diff)</summary>",
    )
    appendLine(
      "        <img class=\"diff-img\" src=\"$imgSrc\" " +
        "alt=\"${escapeHtml(entry.id)} diff\" loading=\"lazy\">",
    )
    appendLine("      </details>")
  }
}

private fun writeSideBySideDiff(
  imagesDir: Path,
  fileName: String,
  referenceBytes: ByteArray,
  candidateBytes: ByteArray,
): String? {
  val refImg = ImageIO.read(ByteArrayInputStream(referenceBytes)) ?: return null
  val candImg = ImageIO.read(ByteArrayInputStream(candidateBytes)) ?: return null
  if (refImg.width != candImg.width || refImg.height != candImg.height) return null
  val diffBytes = ImageParityMetrics.renderSideBySideDiffPng(refImg, candImg)
  Files.write(imagesDir.resolve(fileName), diffBytes)
  return fileName
}

private fun renderStandardPng(
  bytes: ByteArray,
  config: CorpusGalleryConfig,
  profile: StandardTerminalProfile,
): ByteArray {
  val player =
    TerminalDocumentPlayer(
        profile = profile,
        clock = FakeRemoteClock(config.initialEpochMillis),
        systemColorPalette = SystemColorPalette.NONE,
      )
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
