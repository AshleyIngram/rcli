package codes.ingram.rcli.conformance.report

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitterConfig
import codes.ingram.rcli.kitty.KittyTerminalProfile
import java.util.Collections

/**
 * Single source of truth for deterministic Kitty Hybrid profile preview screenshots embedded in
 * conformance report bundles and the GitHub Pages dashboard.
 */
object KittyPreviewGallery {
  /**
   * Default curated upstream `.rc` previews showcasing Kitty hybrid graphics, borders, and text.
   */
  val DEFAULT_PREVIEWS: List<StandardPreviewSpec> =
    Collections.unmodifiableList(
      listOf(
        StandardPreviewSpec(
          id = "kitty_pie_chart",
          fixtureId = "pie_chart",
          title = "Pie Chart (Kitty Hybrid)",
          fileName = "kitty-pie-chart.png",
          metrics = TerminalMetrics(columns = 80, rows = 26),
        ),
        StandardPreviewSpec(
          id = "kitty_c_modifier_border",
          fixtureId = "c_modifier_border",
          title = "Modifier Border (Kitty Hybrid)",
          fileName = "kitty-modifier-border.png",
          metrics = TerminalMetrics(columns = 24, rows = 16),
        ),
        StandardPreviewSpec(
          id = "kitty_c_text",
          fixtureId = "c_text",
          title = "Text (Kitty Hybrid)",
          fileName = "kitty-c-text.png",
          metrics = TerminalMetrics(columns = 32, rows = 8),
        ),
      ),
    )

  /**
   * Renders [spec] through [CuratedCorpusLoader], [TerminalDocumentPlayer], [KittyFrameEmitter],
   * and [AnsiToPngRenderer] using a deterministic [FakeRemoteClock], disposing every Skiko-backed
   * [PaintContext] created during playback.
   */
  fun renderPreview(
    spec: StandardPreviewSpec,
    profile: KittyTerminalProfile = KittyTerminalProfile(),
  ): RenderedPreview {
    val fixture = CuratedCorpusLoader.loadById(spec.fixtureId)
    val clock = FakeRemoteClock()
    val frame =
      ClosingProfileWrapper(profile).use { closingProfile ->
        val player =
          TerminalDocumentPlayer(profile = closingProfile, clock = clock).apply {
            setViewport(spec.metrics)
            setTheme(spec.theme)
            load(fixture.bytes())
          }
        player.renderFrame().frame
      }
    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(
          ansiLevel = profile.ansiLevel,
          extendedUnderlines = profile.extendedUnderlines,
          synchronizedOutput = profile.synchronizedOutput,
          variableTextSizing = profile.variableTextSizing,
          allowFractionalTextSizing = profile.allowFractionalTextSizing,
        ),
      )
    val ansiOutput = emitter.emitFull(frame)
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
    profile: KittyTerminalProfile = KittyTerminalProfile(),
  ): List<RenderedPreview> {
    StandardPreviewGallery.requireUniqueFileNames(previews)
    val rendered = previews.map { spec -> renderPreview(spec, profile) }
    return Collections.unmodifiableList(rendered)
  }
}

private class ClosingProfileWrapper(private val delegate: KittyTerminalProfile) :
  TerminalProfile by delegate, AutoCloseable {
  private val closeables = ArrayList<AutoCloseable>()

  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext =
    delegate.createPaintContext(context, metrics, surface).also { paintContext ->
      if (paintContext is AutoCloseable) {
        closeables.add(paintContext)
      }
    }

  override fun close() {
    var firstError: Throwable? = null
    for (index in closeables.indices.reversed()) {
      val error = runCatching { closeables[index].close() }.exceptionOrNull()
      if (error != null) {
        if (firstError == null) firstError = error else firstError.addSuppressed(error)
      }
    }
    closeables.clear()
    if (firstError != null) throw firstError
  }
}
