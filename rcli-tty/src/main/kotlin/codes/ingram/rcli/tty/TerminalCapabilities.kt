package codes.ingram.rcli.tty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics

/** Runtime terminal capabilities detected via environment inspection and bounded active probing. */
data class TerminalCapabilities(
  val ansiLevel: AnsiLevel = AnsiLevel.ANSI16,
  val synchronizedOutput: Boolean = false,
  val themeEvents: Boolean = false,
  val inBandResize: Boolean = false,
  val kittyGraphics: Boolean = false,
  val kittyKeyboard: Boolean = false,
  val kittyTextSizingScale: Boolean = false,
  val kittyTextSizingWidth: Boolean = false,
  val sgrPixelsMouse: Boolean = false,
  val tmuxPassthrough: Boolean = false,
  val theme: TerminalTheme = TerminalTheme.UNKNOWN,
  val cellPixelWidth: Int? = null,
  val cellPixelHeight: Int? = null,
  val windowPixelWidth: Int? = null,
  val windowPixelHeight: Int? = null,
) {
  init {
    requirePairedPositive(cellPixelWidth, cellPixelHeight, "cell pixel")
    requirePairedPositive(windowPixelWidth, windowPixelHeight, "window pixel")
  }

  /** Whether cell pixel dimensions were reported (e.g., via `CSI 16 t`). */
  val hasCellPixelSize: Boolean
    get() = cellPixelWidth != null && cellPixelHeight != null

  /** Whether window pixel dimensions were reported (e.g., via `CSI 14 t`). */
  val hasWindowPixelSize: Boolean
    get() = windowPixelWidth != null && windowPixelHeight != null

  /** Whether any OSC 66 variable text sizing capability was detected. */
  val supportsVariableTextSizing: Boolean
    get() = kittyTextSizingScale || kittyTextSizingWidth

  /** Whether the terminal supports Kitty inline graphics required for Kitty hybrid rendering. */
  val supportsKittyProfile: Boolean
    get() = kittyGraphics

  /** Projects these probed capabilities onto `:rcli-core`'s [ProfileCapabilities]. */
  fun toProfileCapabilities(extendedUnderlines: Boolean = false): ProfileCapabilities =
    ProfileCapabilities(
      ansiLevel = ansiLevel,
      synchronizedOutput = synchronizedOutput,
      themeEvents = themeEvents,
      inlineGraphics = kittyGraphics,
      extendedKeyboard = kittyKeyboard,
      variableTextSizing = supportsVariableTextSizing,
      extendedUnderlines = extendedUnderlines,
    )

  /**
   * Builds [TerminalMetrics] for [size] preferring `CSI 16 t` cell pixels, then derived `CSI 14 t`
   * window pixels (when derived cell dims are `>= 1f`), then logical defaults (`8f x 16f`).
   */
  fun toTerminalMetrics(
    size: TerminalSize = TerminalSize.DEFAULT,
    densityOverride: Float? = null,
  ): TerminalMetrics {
    val winW = windowPixelWidth
    val winH = windowPixelHeight
    val canDerive = winW != null && winH != null && winW >= size.columns
    val cellW: Float
    val cellH: Float
    if (cellPixelWidth != null && cellPixelHeight != null) {
      cellW = cellPixelWidth.toFloat()
      cellH = cellPixelHeight.toFloat()
    } else if (canDerive && winH >= size.rows) {
      cellW = winW.toFloat() / size.columns
      cellH = winH.toFloat() / size.rows
    } else {
      cellW = TerminalMetrics.DEFAULT_CELL_PIXEL_WIDTH
      cellH = TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT
    }
    val density = densityOverride ?: (cellH / TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT)
    return TerminalMetrics(size.columns, size.rows, cellW, cellH, density)
  }

  /** Convenience overload building [TerminalMetrics] from explicit [columns] and [rows]. */
  fun toTerminalMetrics(
    columns: Int,
    rows: Int,
    densityOverride: Float? = null,
  ): TerminalMetrics = toTerminalMetrics(TerminalSize(columns, rows), densityOverride)

  companion object {
    /** Conservative fallback capabilities when probing is skipped or unsupported. */
    val DEFAULT: TerminalCapabilities = TerminalCapabilities()

    private fun requirePairedPositive(width: Int?, height: Int?, label: String) {
      require((width == null) == (height == null)) {
        "$label width/height must both be set or null"
      }
      require(width == null || (width > 0 && height!! > 0)) {
        "$label must be > 0: ${width}x$height"
      }
    }
  }
}
