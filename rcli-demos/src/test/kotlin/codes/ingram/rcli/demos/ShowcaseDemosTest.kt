package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AMBER
import codes.ingram.rcli.demos.pack.ShowcaseDemos
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ShowcaseDemosTest {
  @Test
  fun telemetryShowcaseDemo_singleFrameToggleClockAndThemeSwap_updatesAllPanels() {
    val bytes = DemoCatalog.default.findDemoById("showcase-telemetry-card")!!.buildDocument()
    val clock = DemoTestClock()
    val actions = mutableListOf<HostActionEvent>()
    val rendered =
      renderDemo(bytes, theme = TerminalTheme.DARK, clock = clock, onHostAction = { actions += it })
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isTrue()

    val grid0 = rendered.frame.grid
    assertThat(grid0.allText()).contains("Mode: LIVE")
    assertThat(grid0.allText()).contains("CPU:")
    assertThat(grid0.brailleCells()).isNotEmpty()
    assertThat(grid0[0, 0].bg).isEqualTo(argbToRgb(ShowcaseDemos.TELEMETRY_DARK_BG))

    // Single-frame (Frame 1) mode toggle: LIVE -> PEAK -> LIVE
    assertThat(rendered.player.clickText(grid0, "Mode: LIVE")).isTrue()
    val peakGrid = rendered.player.renderFrame().frame.grid
    assertThat(peakGrid.allText()).contains("Mode: PEAK")
    assertThat(peakGrid.allText()).doesNotContain("Mode: LIVE")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("telemetry_mode", 1))

    assertThat(rendered.player.clickText(peakGrid, "Mode: PEAK")).isTrue()
    val liveAgainGrid = rendered.player.renderFrame().frame.grid
    assertThat(liveAgainGrid.allText()).contains("Mode: LIVE")
    assertThat(liveAgainGrid.allText()).doesNotContain("Mode: PEAK")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("telemetry_mode", 0))

    // Clock advance updates live Braille gauges
    clock.advanceByMillis(1_000L)
    val afterTick = rendered.player.renderFrame().frame.grid
    assertThat(afterTick.diffFrom(liveAgainGrid)).isNotEmpty()
    assertThat(afterTick.brailleCells()).isNotEmpty()

    // Theme hot-swap DARK -> LIGHT -> DARK updates canvas background on Frame 1
    rendered.player.setTheme(TerminalTheme.LIGHT)
    val lightGrid = rendered.player.renderFrame().frame.grid
    assertThat(lightGrid[0, 0].bg).isEqualTo(argbToRgb(ShowcaseDemos.TELEMETRY_LIGHT_BG))

    rendered.player.setTheme(TerminalTheme.DARK)
    val darkAgainGrid = rendered.player.renderFrame().frame.grid
    assertThat(darkAgainGrid[0, 0].bg).isEqualTo(argbToRgb(ShowcaseDemos.TELEMETRY_DARK_BG))

    // Negative control: clicking outer margin preserves mode and emits zero actions
    val actionCountBefore = actions.size
    assertThat(rendered.player.clickCell(0, 0)).isFalse()
    assertThat(actions).hasSize(actionCountBefore)
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Mode: LIVE")

    // Narrow 36x12 viewport keeps mode badge, CPU readout, and Braille panels visible
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(36, 12))
    assertThat(narrow.frame.grid.allText()).contains("Mode: LIVE")
    assertThat(narrow.frame.grid.allText()).contains("CPU:")
    assertThat(narrow.frame.grid.brailleCells()).isNotEmpty()
  }

  @Test
  fun mediaPlayerShowcaseDemo_singleFrameToggleTransportAndNarrow_updatesStateAndArt() {
    val bytes = DemoCatalog.default.findDemoById("showcase-media-player")!!.buildDocument()
    val actions = mutableListOf<HostActionEvent>()
    val rendered = renderDemo(bytes, onHostAction = { actions += it })
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    val grid0 = rendered.frame.grid
    assertThat(grid0.allText()).contains("Synthwave #04")
    assertThat(grid0.allText()).contains("Paused")
    assertThat(grid0.allText()).contains("[ Play ]")
    val artCells = grid0.halfBlockCells()
    assertThat(artCells).isNotEmpty()
    assertThat(artCells.any { (_, _, cell) -> cell.fg != cell.bg }).isTrue()

    // Single-frame (Frame 1) Play -> Pause updates BOTH status and button label simultaneously
    assertThat(rendered.player.clickText(grid0, "[ Play ]")).isTrue()
    val playingGrid = rendered.player.renderFrame().frame.grid
    assertThat(playingGrid.allText()).contains("Playing")
    assertThat(playingGrid.allText()).contains("[ Pause ]")
    assertThat(playingGrid.allText()).doesNotContain("Paused")
    assertThat(playingGrid.allText()).doesNotContain("[ Play ]")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("media_toggle", 1))

    // Single-frame (Frame 1) round-trip Pause -> Play
    assertThat(rendered.player.clickText(playingGrid, "[ Pause ]")).isTrue()
    val pausedAgainGrid = rendered.player.renderFrame().frame.grid
    assertThat(pausedAgainGrid.allText()).contains("Paused")
    assertThat(pausedAgainGrid.allText()).contains("[ Play ]")
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("media_toggle", 0))

    // Transport Prev & Next actions
    assertThat(rendered.player.clickText(pausedAgainGrid, "[ Prev ]")).isTrue()
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("media_prev", null))
    assertThat(rendered.player.clickText(pausedAgainGrid, "[ Next ]")).isTrue()
    assertThat(actions.last()).isEqualTo(HostActionEvent.NamedAction("media_next", null))

    // Negative control: clicking outer margin returns false and preserves state
    val actionCountBefore = actions.size
    assertThat(rendered.player.clickCell(0, 0)).isFalse()
    assertThat(actions).hasSize(actionCountBefore)
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Paused")

    // Narrow 36x12 viewport keeps album art, metadata, and transport controls visible & clickable
    val narrowActions = mutableListOf<HostActionEvent>()
    val narrow =
      renderDemo(bytes, metrics = TerminalMetrics(36, 12), onHostAction = { narrowActions += it })
    val narrowGrid = narrow.frame.grid
    assertThat(narrowGrid.halfBlockCells()).isNotEmpty()
    assertThat(narrowGrid.allText()).contains("Synthwave #04")
    assertThat(narrowGrid.allText()).contains("Paused")
    assertThat(narrowGrid.allText()).contains("[ Prev ]")
    assertThat(narrowGrid.allText()).contains("[ Play ]")
    assertThat(narrowGrid.allText()).contains("[ Next ]")
    assertThat(narrow.player.clickText(narrowGrid, "[ Play ]")).isTrue()
    val narrowPlaying = narrow.player.renderFrame().frame.grid
    assertThat(narrowPlaying.allText()).contains("Playing")
    assertThat(narrowPlaying.allText()).contains("[ Pause ]")
    assertThat(narrowActions.last()).isEqualTo(HostActionEvent.NamedAction("media_toggle", 1))
  }

  @Test
  fun encodeCoverArtPng_diskCacheEnabled_writesValidPngWithoutTempFiles() {
    val previousUseCache = ImageIO.getUseCache()
    val previousCacheDir = ImageIO.getCacheDirectory()
    val cacheDir = Files.createTempDirectory("rcli-cover-art-cache-")
    try {
      ImageIO.setUseCache(true)
      ImageIO.setCacheDirectory(cacheDir.toFile())
      // Delete the cache directory after registering it so any disk-backed ImageIO stream fails
      // portably (even when running as root where read-only permissions can be bypassed).
      Files.delete(cacheDir)

      // Negative control: default ImageIO disk cache fails when the cache directory is unusable
      assertThrows<IllegalArgumentException> {
        ImageIO.createImageOutputStream(ByteArrayOutputStream())
      }

      val png = ShowcaseDemos.encodeCoverArtPng()

      assertThat(png.take(8))
        .containsExactly(
          0x89.toByte(),
          0x50.toByte(),
          0x4E.toByte(),
          0x47.toByte(),
          0x0D.toByte(),
          0x0A.toByte(),
          0x1A.toByte(),
          0x0A.toByte(),
        )
        .inOrder()
      assertThat(Files.exists(cacheDir)).isFalse()

      val decoded =
        checkNotNull(ImageIO.read(MemoryCacheImageInputStream(ByteArrayInputStream(png))))
      assertThat(decoded.width).isEqualTo(32)
      assertThat(decoded.height).isEqualTo(32)
      assertThat(decoded.getRGB(15, 13)).isEqualTo(AMBER)
      assertThat(decoded.getRGB(0, 0) ushr 24).isEqualTo(0xFF)
    } finally {
      ImageIO.setCacheDirectory(previousCacheDir)
      ImageIO.setUseCache(previousUseCache)
      Files.deleteIfExists(cacheDir)
    }
  }
}
