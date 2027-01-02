package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.catalog.DemoNode
import java.nio.file.Files
import java.nio.file.Path

/**
 * Renders the `:rcli-demos` catalog as the Standard ANSI profile shows it, one PNG per demo.
 *
 * CI compares the images of a pull request with those of its base, so equal output must give equal
 * bytes: the clock is a [FakeRemoteClock].
 */
object DemoPreviewGallery {
  private val METRICS = TerminalMetrics(columns = 80, rows = 24)

  /** Time between the first frame and the one shown, so that animations have moved. */
  internal const val SETTLE_MILLIS = 1_000L

  /** Returns the PNG bytes of [demo], [settleMillis] after it was loaded. */
  internal fun renderPng(
    demo: DemoNode.DemoEntry,
    settleMillis: Long = SETTLE_MILLIS,
  ): ByteArray {
    val clock = FakeRemoteClock()
    val player =
      TerminalDocumentPlayer(profile = StandardTerminalProfile(), clock = clock).apply {
        setViewport(METRICS)
        setTheme(TerminalTheme.DARK)
        load(demo.buildDocument())
      }
    player.renderFrame()
    clock.advanceByMillis(settleMillis)
    return AnsiToPngRenderer.renderToPng(player.renderFrame().frame, theme = TerminalTheme.DARK)
  }

  /** Writes `<demo id>.png` for each of [demos] to [outDir], and removes other PNGs from it. */
  fun writeAll(
    outDir: Path,
    demos: List<DemoNode.DemoEntry> = DemoCatalog.default.allDemos(),
  ) {
    Files.createDirectories(outDir)
    Files.newDirectoryStream(outDir, "*.png").use { stale -> stale.forEach(Files::delete) }
    for (demo in demos) Files.write(outDir.resolve("${demo.id}.png"), renderPng(demo))
  }
}
