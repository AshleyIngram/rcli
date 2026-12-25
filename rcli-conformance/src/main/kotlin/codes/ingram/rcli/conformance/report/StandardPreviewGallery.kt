package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.AnsiDiffEmitter
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.util.Collections

private val SAFE_PNG_FILE_NAME_REGEX: Regex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.png$")

/**
 * Specification for a deterministic Standard-profile visual preview rendered from a curated
 * upstream `.rc` conformance fixture.
 */
data class StandardPreviewSpec(
  val id: String,
  val fixtureId: String,
  val title: String,
  val fileName: String,
  val metrics: TerminalMetrics,
  val theme: TerminalTheme = TerminalTheme.DARK,
) {
  init {
    require(id.isNotBlank()) { "Preview id must not be blank" }
    require(fixtureId.isNotBlank()) { "Preview fixtureId must not be blank" }
    require(title.isNotBlank()) { "Preview title must not be blank" }
    require(!fileName.contains("..") && SAFE_PNG_FILE_NAME_REGEX.matches(fileName)) {
      "Preview fileName must be a safe relative .png filename without '..', was '$fileName'"
    }
  }
}

/**
 * Rendered output of a [StandardPreviewSpec], carrying the deterministic [TerminalFrame], ANSI wire
 * output, and defensively copied PNG bytes.
 */
class RenderedPreview(
  val spec: StandardPreviewSpec,
  val frame: TerminalFrame,
  val ansiOutput: String,
  pngBytes: ByteArray,
) {
  private val rawPngBytes: ByteArray = pngBytes.copyOf()

  /** Length of the encoded PNG image in bytes. */
  val pngByteCount: Int
    get() = rawPngBytes.size

  /** Returns a defensive copy of the rendered PNG image bytes. */
  fun pngBytes(): ByteArray = rawPngBytes.copyOf()

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is RenderedPreview) return false
    return spec == other.spec &&
      frame == other.frame &&
      ansiOutput == other.ansiOutput &&
      rawPngBytes.contentEquals(other.rawPngBytes)
  }

  override fun hashCode(): Int {
    var result = spec.hashCode()
    result = 31 * result + frame.hashCode()
    result = 31 * result + ansiOutput.hashCode()
    result = 31 * result + rawPngBytes.contentHashCode()
    return result
  }

  override fun toString(): String =
    "RenderedPreview(spec=$spec, ansiLength=${ansiOutput.length}, pngByteCount=$pngByteCount)"
}

/**
 * Single source of truth for deterministic Standard ANSI profile preview screenshots embedded in
 * conformance report bundles and the GitHub Pages dashboard.
 */
object StandardPreviewGallery {
  /** Default curated upstream `.rc` previews showcasing Braille vectors, box borders, and text. */
  val DEFAULT_PREVIEWS: List<StandardPreviewSpec> =
    Collections.unmodifiableList(
      listOf(
        StandardPreviewSpec(
          id = "pie_chart",
          fixtureId = "pie_chart",
          title = "Standard Profile — Pie Chart (Braille Vectors & Palette)",
          fileName = "standard-pie-chart.png",
          metrics = TerminalMetrics(columns = 80, rows = 26),
        ),
        StandardPreviewSpec(
          id = "c_modifier_border",
          fixtureId = "c_modifier_border",
          title = "Standard Profile — Modifier Border (Rounded Box Drawing)",
          fileName = "standard-modifier-border.png",
          metrics = TerminalMetrics(columns = 24, rows = 16),
        ),
        StandardPreviewSpec(
          id = "c_text",
          fixtureId = "c_text",
          title = "Standard Profile — CoreText (Styled Monospace & Italic)",
          fileName = "standard-c-text.png",
          metrics = TerminalMetrics(columns = 32, rows = 8),
        ),
      ),
    )

  /** Validates that every preview specification maps to a distinct PNG file name. */
  internal fun requireUniqueFileNames(previews: List<StandardPreviewSpec>) {
    val seen = HashSet<String>(previews.size)
    for (preview in previews) {
      require(seen.add(preview.fileName)) {
        "Duplicate preview fileName '${preview.fileName}' in preview gallery"
      }
    }
  }

  /**
   * Renders [spec] through [CuratedCorpusLoader], [TerminalDocumentPlayer], [AnsiDiffEmitter], and
   * [AnsiToPngRenderer] using a deterministic [FakeRemoteClock].
   */
  fun renderPreview(
    spec: StandardPreviewSpec,
    profile: StandardTerminalProfile = StandardTerminalProfile(),
  ): RenderedPreview {
    val fixture = CuratedCorpusLoader.loadById(spec.fixtureId)
    val clock = FakeRemoteClock()
    val player =
      TerminalDocumentPlayer(profile = profile, clock = clock).apply {
        setViewport(spec.metrics)
        setTheme(spec.theme)
        load(fixture.bytes())
      }
    val frame = player.renderFrame().frame
    val ansiOutput = AnsiDiffEmitter(ansiLevel = profile.ansiLevel).emitFull(frame.grid)
    val pngBytes = AnsiToPngRenderer.renderToPng(frame, theme = spec.theme)
    return RenderedPreview(
      spec = spec,
      frame = frame,
      ansiOutput = ansiOutput,
      pngBytes = pngBytes,
    )
  }

  /** Renders every spec in [previews] deterministically after checking for unique file names. */
  fun renderAll(
    previews: List<StandardPreviewSpec> = DEFAULT_PREVIEWS,
    profile: StandardTerminalProfile = StandardTerminalProfile(),
  ): List<RenderedPreview> {
    requireUniqueFileNames(previews)
    val rendered = previews.map { spec -> renderPreview(spec, profile) }
    return Collections.unmodifiableList(rendered)
  }
}
