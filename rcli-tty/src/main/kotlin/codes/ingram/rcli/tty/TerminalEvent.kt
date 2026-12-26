package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.TerminalInputEvent

/** Terminal-level events emitted by [VtInputParser]. */
sealed interface TerminalEvent {
  /** Parsed keyboard or pointer input event mapped directly to `:rcli-core`. */
  data class Input(val event: TerminalInputEvent) : TerminalEvent

  /** Bracketed paste payload (`CSI 200 ~` ... `CSI 201 ~`). */
  data class Paste(val text: String) : TerminalEvent
}
