package codes.ingram.rcli.tty

import codes.ingram.rcli.core.profile.AnsiLevel
import java.util.Locale

/**
 * Probes terminal capabilities via environment inspection and a single batched active query
 * terminated by a DA1 (`CSI c`) sentinel under a bounded monotonic timeout.
 */
class TerminalCapabilityProber
internal constructor(
  private val timeoutMs: Long,
  private val probeTextSizing: Boolean,
  private val clockNanos: () -> Long,
  private val tmuxPassthrough: Boolean? = null,
) {
  /**
   * Creates a prober with bounded wait [timeoutMs] (`0` for env-only), [probeTextSizing], and
   * optional [tmuxPassthrough] override (`null` auto-detects from `$TMUX`).
   */
  constructor(
    timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    probeTextSizing: Boolean = true,
    tmuxPassthrough: Boolean? = null,
  ) : this(timeoutMs, probeTextSizing, System::nanoTime, tmuxPassthrough)

  init {
    require(timeoutMs >= 0L) { "timeoutMs must be >= 0, was $timeoutMs" }
  }

  /**
   * Probes [backend] and returns detected [TerminalCapabilities]. Fails fast if [backend] is
   * closed, skips wire I/O on dumb terminals or when `timeoutMs == 0`, and restores raw mode.
   */
  fun probe(backend: TerminalBackend): TerminalCapabilities {
    val size = backend.size()
    val ansiLevel = detectAnsiLevel(backend::getEnv)
    val inTmux = tmuxPassthrough ?: isInsideTmux(backend::getEnv)
    if (isDumbTerminal(backend::getEnv) || timeoutMs == 0L) {
      return TerminalCapabilities(ansiLevel = ansiLevel, tmuxPassthrough = inTmux)
    }

    val sendOsc66 = probeTextSizing && size.columns >= MIN_OSC66_COLUMNS
    val parser = ProbeResponseParser(expectOsc66Cprs = sendOsc66)
    withRawModeIfNeeded(backend) {
      backend.write(buildProbeBatch(sendOsc66 = sendOsc66, tmuxPassthrough = inTmux))
      backend.flush()
      readUntilDa1OrTimeout(backend, parser)
    }
    return parser.buildCapabilities(ansiLevel, tmuxPassthrough = inTmux)
  }

  private fun readUntilDa1OrTimeout(backend: TerminalBackend, parser: ProbeResponseParser) {
    val startNanos = clockNanos()
    val timeoutNanos = timeoutMs.coerceAtMost(Long.MAX_VALUE / NANOS_PER_MILLI) * NANOS_PER_MILLI
    var bytesRead = 0
    while (!parser.da1Received && bytesRead < MAX_PROBE_BYTES) {
      val remainingNanos = timeoutNanos - (clockNanos() - startNanos)
      val byte =
        if (remainingNanos <= 0L) TerminalBackend.READ_TIMEOUT
        else backend.readByte((remainingNanos - 1L) / NANOS_PER_MILLI + 1L)
      if (byte == TerminalBackend.READ_EOF || byte == TerminalBackend.READ_TIMEOUT) break
      parser.feed(byte)
      bytesRead++
    }
  }

  // Every caught Throwable is either rethrown as primary or attached via addSuppressed.
  @Suppress("TooGenericExceptionCaught")
  private fun <T> withRawModeIfNeeded(backend: TerminalBackend, block: () -> T): T {
    if (backend.isRawMode) return block()
    backend.enterRawMode()
    var primary: Throwable? = null
    return try {
      block()
    } catch (t: Throwable) {
      primary = t
      throw t
    } finally {
      if (primary == null) {
        backend.exitRawMode()
      } else {
        try {
          backend.exitRawMode()
        } catch (suppressed: Throwable) {
          primary.addSuppressed(suppressed)
        }
      }
    }
  }

  companion object {
    /** Default bounded probe timeout in milliseconds. */
    const val DEFAULT_TIMEOUT_MS: Long = 50L

    /** Defensive cap on total probe response bytes read before stopping. */
    const val MAX_PROBE_BYTES: Int = 16_384

    private const val NANOS_PER_MILLI = 1_000_000L
    private const val MIN_OSC66_COLUMNS = 3
    private const val CSI_PROBES =
      "\u001B[16t\u001B[14t\u001B[?1016\$p\u001B[?2026\$p\u001B[?2031\$p\u001B[?2048\$p\u001B[?996n"
    private const val KITTY_GRAPHICS_PROBE = "\u001B_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\u001B\\"
    private const val KITTY_KEYBOARD_PROBE = "\u001B[?u"
    private const val OSC66_WIDTH_QUERY = "\u001B]66;w=2; \u001B\\"
    private const val OSC66_SCALE_QUERY = "\u001B]66;s=2; \u001B\\"
    private const val DA1_SENTINEL = "\u001B[c"

    internal fun isInsideTmux(getEnv: (String) -> String?): Boolean =
      !getEnv("TMUX").isNullOrBlank()

    internal fun buildProbeBatch(sendOsc66: Boolean, tmuxPassthrough: Boolean): String =
      buildString {
        append(CSI_PROBES)
        append(maybeWrapTmux(KITTY_GRAPHICS_PROBE, tmuxPassthrough))
        append(KITTY_KEYBOARD_PROBE)
        if (sendOsc66) {
          append("\u001B7\r\u001B[6n")
          append(maybeWrapTmux(OSC66_WIDTH_QUERY, tmuxPassthrough))
          append("\u001B[6n\r\u001B[K\u001B[6n")
          append(maybeWrapTmux(OSC66_SCALE_QUERY, tmuxPassthrough))
          append("\u001B[6n\r\u001B[K\u001B8")
        }
        append(DA1_SENTINEL)
      }

    private fun maybeWrapTmux(sequence: String, tmuxPassthrough: Boolean): String =
      if (tmuxPassthrough) TerminalSessionVt.wrapTmuxDcs(sequence) else sequence

    private val TRUECOLOR_COLORTERMS = setOf("truecolor", "24bit")
    private val TRUECOLOR_TERMS =
      "xterm-kitty,xterm-ghostty,wezterm,alacritty,foot,foot-extra,rio,contour".split(',').toSet()
    private val TRUECOLOR_PROGRAMS =
      "iterm.app,wezterm,ghostty,hyper,vscode,tabby,warpterminal,rio,contour".split(',').toSet()
    private val ENV_HINTS = listOf("COLORTERM", "TERM_PROGRAM", "WT_SESSION", "KITTY_WINDOW_ID")

    /** Determines [AnsiLevel] strictly from environment variables. */
    fun detectAnsiLevel(getEnv: (String) -> String?): AnsiLevel {
      if (!getEnv("NO_COLOR").isNullOrEmpty()) return AnsiLevel.NONE
      val term = norm(getEnv, "TERM")
      val colorTerm = norm(getEnv, "COLORTERM")
      val termProgram = norm(getEnv, "TERM_PROGRAM")
      return when {
        term == "dumb" -> AnsiLevel.NONE
        isTruecolorEnv(term, colorTerm, termProgram, getEnv) -> AnsiLevel.TRUECOLOR
        term.contains("256color") || termProgram == "apple_terminal" -> AnsiLevel.ANSI256
        term.isNotEmpty() && term != "unknown" -> AnsiLevel.ANSI16
        else -> AnsiLevel.NONE
      }
    }

    internal fun isDumbTerminal(getEnv: (String) -> String?): Boolean {
      val term = norm(getEnv, "TERM")
      return term == "dumb" || (term.isEmpty() && ENV_HINTS.all { norm(getEnv, it).isEmpty() })
    }

    private fun isTruecolorEnv(
      term: String,
      colorTerm: String,
      termProgram: String,
      getEnv: (String) -> String?,
    ): Boolean {
      val byTerm =
        colorTerm in TRUECOLOR_COLORTERMS || term.endsWith("-direct") || term in TRUECOLOR_TERMS
      val kitty = norm(getEnv, "KITTY_WINDOW_ID").isNotEmpty() && norm(getEnv, "TMUX").isEmpty()
      val byProgram =
        termProgram in TRUECOLOR_PROGRAMS || norm(getEnv, "WT_SESSION").isNotEmpty() || kitty
      return byTerm || byProgram
    }

    private fun norm(getEnv: (String) -> String?, name: String): String =
      getEnv(name)?.trim().orEmpty().lowercase(Locale.ROOT)
  }
}
