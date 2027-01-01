package codes.ingram.rcli.tty

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics

/** Viewport and screen-management mode for a [TerminalSession]. */
sealed interface TerminalSessionMode {
  val originCol: Int

  /** Fullscreen alternate-screen mode (`CSI ? 1049 h/l`) occupying the entire terminal. */
  data object Fullscreen : TerminalSessionMode {
    override val originCol: Int = 0
  }

  /** Inline mode rendering [rows] rows at the current cursor without alt-screen or `CUP`. */
  data class Inline(
    val rows: Int,
    override val originCol: Int = 0,
    val clearOnExit: Boolean = false,
  ) : TerminalSessionMode {
    init {
      require(rows > 0) { "rows must be > 0, was $rows" }
      require(originCol >= 0) { "originCol must be >= 0, was $originCol" }
    }
  }
}

/** Selected [TerminalProfile], [TerminalFrameEmitter], and target frame rate for a session. */
data class TerminalRenderer(
  val profile: TerminalProfile,
  val emitter: TerminalFrameEmitter,
  val targetFps: Int = defaultTargetFpsFor(profile),
) {
  init {
    require(targetFps in 1..FrameScheduler.MAX_TARGET_FPS) {
      "targetFps must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFps"
    }
  }

  companion object {
    fun defaultTargetFpsFor(profile: TerminalProfile): Int =
      if (profile.capabilities.inlineGraphics) FrameScheduler.DEFAULT_KITTY_FPS
      else FrameScheduler.DEFAULT_STANDARD_FPS
  }
}

/** Factory creating a [TerminalRenderer] for detected [TerminalCapabilities] and session [mode]. */
fun interface TerminalRendererFactory {
  fun create(capabilities: TerminalCapabilities, mode: TerminalSessionMode): TerminalRenderer

  companion object {
    /** Zero-Skiko default using [StandardTerminalProfile] and [StandardFrameEmitter]. */
    val STANDARD: TerminalRendererFactory = TerminalRendererFactory { capabilities, mode ->
      val profile = StandardTerminalProfile(ansiLevel = capabilities.ansiLevel)
      val emitter =
        StandardFrameEmitter(
          ansiLevel = profile.capabilities.ansiLevel,
          originCol = mode.originCol,
          originRow = 0,
          inlineMode = mode is TerminalSessionMode.Inline,
          extendedUnderlines = profile.capabilities.extendedUnderlines,
        )
      TerminalRenderer(profile, emitter, FrameScheduler.DEFAULT_STANDARD_FPS)
    }

    /** Always returns the supplied [profile] and [emitter] regardless of probed capabilities. */
    fun fixed(
      profile: TerminalProfile,
      emitter: TerminalFrameEmitter,
      targetFps: Int = TerminalRenderer.defaultTargetFpsFor(profile),
    ): TerminalRendererFactory = TerminalRendererFactory { _, _ ->
      TerminalRenderer(profile, emitter, targetFps)
    }
  }
}

/** Terminal protocol negotiation, input mode, and polling options for [TerminalSession]. */
data class TerminalProtocolOptions(
  val probeCapabilities: Boolean = true,
  val probeTimeoutMs: Long = TerminalCapabilityProber.DEFAULT_TIMEOUT_MS,
  /** `null` resolves to `true` in [TerminalSessionMode.Fullscreen] and `false` in `Inline`. */
  val enableMouse: Boolean? = null,
  val enableSgrPixelsMouse: Boolean = true,
  val enableBracketedPaste: Boolean = true,
  val enableKittyKeyboard: Boolean = true,
  /** `null` auto-detects from [TerminalCapabilities.tmuxPassthrough]. */
  val tmuxPassthrough: Boolean? = null,
  val exitOnInterrupt: Boolean = true,
  val escapeTimeoutMs: Long = InputRouter.DEFAULT_ESCAPE_TIMEOUT_MS,
  val idlePollTimeoutMs: Long = DEFAULT_IDLE_POLL_TIMEOUT_MS,
) {
  init {
    require(probeTimeoutMs >= 0L) { "probeTimeoutMs must be >= 0, was $probeTimeoutMs" }
    require(escapeTimeoutMs >= 1L) { "escapeTimeoutMs must be >= 1, was $escapeTimeoutMs" }
    require(idlePollTimeoutMs >= 1L) { "idlePollTimeoutMs must be >= 1, was $idlePollTimeoutMs" }
  }

  companion object {
    const val DEFAULT_IDLE_POLL_TIMEOUT_MS: Long = 50L
  }
}

/** Configuration for [TerminalSession]. */
data class TerminalSessionConfig(
  val mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  val rendererFactory: TerminalRendererFactory = TerminalRendererFactory.STANDARD,
  val capabilities: TerminalCapabilities? = null,
  val initialTheme: TerminalTheme? = null,
  val targetFpsOverride: Int? = null,
  val densityOverride: Float? = null,
  val protocol: TerminalProtocolOptions = TerminalProtocolOptions(),
  val onHostAction: (HostActionEvent) -> Unit = {},
  val onKeyIntercept: (TerminalInputEvent.Key) -> Boolean = { false },
  val onHaptic: (Int) -> Unit = {},
) {
  init {
    if (targetFpsOverride != null) {
      require(targetFpsOverride in 1..FrameScheduler.MAX_TARGET_FPS) {
        "targetFpsOverride must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFpsOverride"
      }
    }
    if (densityOverride != null) {
      require(densityOverride.isFinite() && densityOverride > 0f) {
        "densityOverride must be finite and > 0, was $densityOverride"
      }
    }
  }
}

internal data class EnteredTerminalModes(
  val altScreen: Boolean,
  val hideCursor: Boolean,
  val mouse: Boolean,
  val sgrPixelsMouse: Boolean = false,
  val bracketedPaste: Boolean,
  val themeEvents: Boolean,
  val inBandResize: Boolean,
  val kittyKeyboard: Boolean,
  val tmuxPassthrough: Boolean = false,
)

internal object TerminalSessionVt {
  const val SYNC_OUTPUT_BEGIN: String = "\u001B[?2026h"
  const val SYNC_OUTPUT_END: String = "\u001B[?2026l"
  const val KITTY_CLEAR_GRAPHICS: String = "\u001B_Ga=d,d=A,q=2\u001B\\"

  fun wrapTmuxDcs(sequence: String): String {
    if (sequence.isEmpty()) return ""
    val sb = StringBuilder(sequence.length + 12)
    sb.append("\u001BPtmux;")
    for (ch in sequence) {
      if (ch == '\u001B') sb.append('\u001B')
      sb.append(ch)
    }
    sb.append("\u001B\\")
    return sb.toString()
  }

  fun kittyClearGraphics(tmuxPassthrough: Boolean): String =
    if (tmuxPassthrough) wrapTmuxDcs(KITTY_CLEAR_GRAPHICS) else KITTY_CLEAR_GRAPHICS

  fun resolveModes(
    mode: TerminalSessionMode,
    capabilities: TerminalCapabilities,
    protocol: TerminalProtocolOptions,
  ): EnteredTerminalModes {
    val fs = mode is TerminalSessionMode.Fullscreen
    val mouse = protocol.enableMouse ?: fs
    val hasPixelMetrics = capabilities.hasCellPixelSize || capabilities.hasWindowPixelSize
    val sgrPixels =
      mouse && protocol.enableSgrPixelsMouse && capabilities.sgrPixelsMouse && hasPixelMetrics
    return EnteredTerminalModes(
      altScreen = fs,
      hideCursor = true,
      mouse = mouse,
      sgrPixelsMouse = sgrPixels,
      bracketedPaste = protocol.enableBracketedPaste,
      themeEvents = capabilities.themeEvents,
      inBandResize = capabilities.inBandResize && fs,
      kittyKeyboard = capabilities.kittyKeyboard && protocol.enableKittyKeyboard,
      tmuxPassthrough = protocol.tmuxPassthrough ?: capabilities.tmuxPassthrough,
    )
  }

  fun buildEnterSequence(modes: EnteredTerminalModes): String = buildString {
    if (modes.altScreen) append("\u001B[?1049h\u001B[2J\u001B[H")
    if (modes.hideCursor) append("\u001B[?25l")
    if (modes.mouse) {
      val sgrMode = if (modes.sgrPixelsMouse) "\u001B[?1016h" else "\u001B[?1006h"
      append("\u001B[?1000h\u001B[?1002h").append(sgrMode)
    }
    if (modes.bracketedPaste) append("\u001B[?2004h")
    if (modes.themeEvents) append("\u001B[?2031h")
    if (modes.inBandResize) append("\u001B[?2048h")
    if (modes.kittyKeyboard) append("\u001B[>1u")
  }

  fun buildExitSequence(
    modes: EnteredTerminalModes,
    mode: TerminalSessionMode,
    inlineDrawnRows: Int,
    clearKittyGraphics: Boolean,
  ): String = buildString {
    if (clearKittyGraphics) append(kittyClearGraphics(modes.tmuxPassthrough))
    if (modes.kittyKeyboard) append("\u001B[<u")
    if (modes.inBandResize) append("\u001B[?2048l")
    if (modes.themeEvents) append("\u001B[?2031l")
    if (modes.bracketedPaste) append("\u001B[?2004l")
    if (modes.mouse) {
      val sgrMode = if (modes.sgrPixelsMouse) "\u001B[?1016l" else "\u001B[?1006l"
      append(sgrMode).append("\u001B[?1002l\u001B[?1000l")
    }
    if (mode is TerminalSessionMode.Inline && inlineDrawnRows > 0) {
      append(if (mode.clearOnExit) buildInlineRewindAndClear(inlineDrawnRows) else "\r\n")
    }
    append("\u001B[0m")
    if (modes.hideCursor) append("\u001B[?25h")
    if (modes.altScreen) append("\u001B[?1049l")
  }

  fun buildInlineRewindAndClear(prevRows: Int): String =
    "\r" + (if (prevRows > 1) "\u001B[${prevRows - 1}A" else "") + "\u001B[J"

  fun stripSynchronizedOutput(rawWire: String): Pair<String, Boolean> {
    val rawWasWrapped =
      rawWire.startsWith(SYNC_OUTPUT_BEGIN) &&
        rawWire.endsWith(SYNC_OUTPUT_END) &&
        rawWire.length >= SYNC_OUTPUT_BEGIN.length + SYNC_OUTPUT_END.length
    val innerWire =
      if (rawWasWrapped) {
        rawWire.substring(SYNC_OUTPUT_BEGIN.length, rawWire.length - SYNC_OUTPUT_END.length)
      } else {
        rawWire
      }
    return innerWire to rawWasWrapped
  }

  fun composeFrameWire(prefix: String, rawWire: String, synchronizedOutput: Boolean): String {
    val (innerWire, rawWasWrapped) = stripSynchronizedOutput(rawWire)
    val combined = if (prefix.isEmpty()) innerWire else prefix + innerWire
    if (combined.isEmpty()) return ""
    return if (synchronizedOutput || rawWasWrapped) {
      "$SYNC_OUTPUT_BEGIN$combined$SYNC_OUTPUT_END"
    } else {
      combined
    }
  }

  fun deriveMetrics(
    size: TerminalSize,
    mode: TerminalSessionMode,
    capabilities: TerminalCapabilities,
    densityOverride: Float?,
    pixelW: Int? = null,
    pixelH: Int? = null,
  ): TerminalMetrics {
    val full = capabilities.toTerminalMetrics(size, densityOverride)
    val validPx = pixelW != null && pixelH != null && pixelW >= size.columns
    val useEventPx = validPx && pixelH >= size.rows
    val cellW = if (useEventPx) pixelW.toFloat() / size.columns else full.cellPixelWidth
    val cellH = if (useEventPx) pixelH.toFloat() / size.rows else full.cellPixelHeight
    val density =
      if (useEventPx) densityOverride ?: (cellH / TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT)
      else full.density
    val cols =
      if (mode is TerminalSessionMode.Inline) (size.columns - mode.originCol).coerceAtLeast(1)
      else size.columns
    val rows =
      if (mode is TerminalSessionMode.Inline) mode.rows.coerceAtMost(size.rows) else size.rows
    return TerminalMetrics(cols, rows, cellW, cellH, density)
  }
}
