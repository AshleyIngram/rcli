package codes.ingram.rcli.kitty.protocol

/**
 * Wraps terminal escape sequences in `tmux` DCS passthrough envelopes (`ESC P tmux; ... ESC \`),
 * doubling every embedded `ESC` (`0x1B`) character so `tmux` (with `set -g allow-passthrough on`)
 * forwards the inner sequence verbatim to the outer terminal.
 */
object TmuxPassthrough {
  private const val DCS_TMUX_PREFIX: String = "\u001bPtmux;"
  private const val ST: String = "\u001b\\"

  /** Wraps [sequence] in a `tmux` DCS passthrough envelope; returns `""` when empty. */
  fun wrap(sequence: String): String {
    if (sequence.isEmpty()) return ""
    val sb = StringBuilder(sequence.length + DCS_TMUX_PREFIX.length + ST.length + 4)
    sb.append(DCS_TMUX_PREFIX)
    for (ch in sequence) {
      if (ch == '\u001b') sb.append('\u001b')
      sb.append(ch)
    }
    sb.append(ST)
    return sb.toString()
  }
}
