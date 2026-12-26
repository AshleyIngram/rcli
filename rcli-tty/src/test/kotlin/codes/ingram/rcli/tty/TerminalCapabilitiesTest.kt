package codes.ingram.rcli.tty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalCapabilitiesTest {
  @Test
  fun init_unpairedOrNonPositivePixelDimensions_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { TerminalCapabilities(cellPixelWidth = 8) }
    assertFailsWith<IllegalArgumentException> { TerminalCapabilities(cellPixelHeight = 16) }
    assertFailsWith<IllegalArgumentException> { TerminalCapabilities(windowPixelWidth = 640) }
    assertFailsWith<IllegalArgumentException> { TerminalCapabilities(windowPixelHeight = 384) }
    assertFailsWith<IllegalArgumentException> {
      TerminalCapabilities(cellPixelWidth = 0, cellPixelHeight = 16)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalCapabilities(cellPixelWidth = 8, cellPixelHeight = -1)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalCapabilities(windowPixelWidth = -10, windowPixelHeight = 384)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalCapabilities(windowPixelWidth = 640, windowPixelHeight = 0)
    }

    val valid =
      TerminalCapabilities(
        cellPixelWidth = 10,
        cellPixelHeight = 20,
        windowPixelWidth = 800,
        windowPixelHeight = 480,
      )
    assertThat(valid.hasCellPixelSize).isTrue()
    assertThat(valid.hasWindowPixelSize).isTrue()
  }

  @Test
  fun toTerminalMetrics_cellPixelsPresent_prefersCellPixelsOverWindowPixels() {
    val caps =
      TerminalCapabilities(
        cellPixelWidth = 12,
        cellPixelHeight = 24,
        windowPixelWidth = 640,
        windowPixelHeight = 384,
      )

    val metrics = caps.toTerminalMetrics(TerminalSize(80, 24))
    assertThat(metrics.columns).isEqualTo(80)
    assertThat(metrics.rows).isEqualTo(24)
    assertThat(metrics.cellPixelWidth).isEqualTo(12f)
    assertThat(metrics.cellPixelHeight).isEqualTo(24f)
    assertThat(metrics.density).isEqualTo(1.5f)

    val fromOverload = caps.toTerminalMetrics(columns = 100, rows = 30, densityOverride = 2.0f)
    assertThat(fromOverload.columns).isEqualTo(100)
    assertThat(fromOverload.rows).isEqualTo(30)
    assertThat(fromOverload.cellPixelWidth).isEqualTo(12f)
    assertThat(fromOverload.cellPixelHeight).isEqualTo(24f)
    assertThat(fromOverload.density).isEqualTo(2.0f)
  }

  @Test
  fun toTerminalMetrics_onlyWindowPixelsPresent_derivesFractionalCellSizeAndDensity() {
    val caps = TerminalCapabilities(windowPixelWidth = 1000, windowPixelHeight = 576)

    val metrics = caps.toTerminalMetrics(TerminalSize(80, 24))
    assertThat(metrics.cellPixelWidth).isEqualTo(12.5f)
    assertThat(metrics.cellPixelHeight).isEqualTo(24f)
    assertThat(metrics.density).isEqualTo(1.5f)

    val overridden = caps.toTerminalMetrics(TerminalSize(80, 24), densityOverride = 3.0f)
    assertThat(overridden.density).isEqualTo(3.0f)
  }

  @Test
  fun toTerminalMetrics_windowPixelsSmallerThanGrid_fallsBackToDefaultsOnBothAxes() {
    val narrowWindow = TerminalCapabilities(windowPixelWidth = 40, windowPixelHeight = 480)
    val narrowMetrics = narrowWindow.toTerminalMetrics(TerminalSize(80, 24))
    assertThat(narrowMetrics.cellPixelWidth).isEqualTo(8f)
    assertThat(narrowMetrics.cellPixelHeight).isEqualTo(16f)
    assertThat(narrowMetrics.density).isEqualTo(1.0f)

    val shortWindow = TerminalCapabilities(windowPixelWidth = 800, windowPixelHeight = 10)
    val shortMetrics = shortWindow.toTerminalMetrics(TerminalSize(80, 24))
    assertThat(shortMetrics.cellPixelWidth).isEqualTo(8f)
    assertThat(shortMetrics.cellPixelHeight).isEqualTo(16f)
    assertThat(shortMetrics.density).isEqualTo(1.0f)
  }

  @Test
  fun toTerminalMetrics_noPixelDimensions_usesDefaultLogicalCellSize() {
    val metrics = TerminalCapabilities.DEFAULT.toTerminalMetrics()
    assertThat(metrics.columns).isEqualTo(80)
    assertThat(metrics.rows).isEqualTo(24)
    assertThat(metrics.cellPixelWidth).isEqualTo(8f)
    assertThat(metrics.cellPixelHeight).isEqualTo(16f)
    assertThat(metrics.density).isEqualTo(1.0f)
    assertThat(TerminalCapabilities.DEFAULT.hasCellPixelSize).isFalse()
    assertThat(TerminalCapabilities.DEFAULT.hasWindowPixelSize).isFalse()

    assertFailsWith<IllegalArgumentException> {
      TerminalCapabilities.DEFAULT.toTerminalMetrics(densityOverride = 0f)
    }
  }

  @Test
  fun toProfileCapabilities_flagCombinations_projectsProtocolAgnosticCapabilities() {
    val full =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.TRUECOLOR,
        synchronizedOutput = true,
        themeEvents = true,
        inBandResize = true,
        kittyGraphics = true,
        kittyKeyboard = true,
        kittyTextSizingScale = true,
        kittyTextSizingWidth = false,
        theme = TerminalTheme.DARK,
      )
    assertThat(full.supportsKittyProfile).isTrue()
    assertThat(full.supportsVariableTextSizing).isTrue()

    val projected = full.toProfileCapabilities()
    assertThat(projected.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(projected.synchronizedOutput).isTrue()
    assertThat(projected.themeEvents).isTrue()
    assertThat(projected.inlineGraphics).isTrue()
    assertThat(projected.extendedKeyboard).isTrue()
    assertThat(projected.variableTextSizing).isTrue()
    assertThat(projected.extendedUnderlines).isFalse()
    assertThat(full.toProfileCapabilities(extendedUnderlines = true).extendedUnderlines).isTrue()

    val widthOnly = TerminalCapabilities(kittyTextSizingWidth = true)
    assertThat(widthOnly.supportsVariableTextSizing).isTrue()
    assertThat(widthOnly.supportsKittyProfile).isFalse()
    assertThat(widthOnly.toProfileCapabilities().variableTextSizing).isTrue()
    assertThat(TerminalCapabilities.DEFAULT.supportsVariableTextSizing).isFalse()
  }
}
