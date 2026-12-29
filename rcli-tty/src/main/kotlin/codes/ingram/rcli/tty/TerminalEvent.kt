package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme

/** Non-character function and editing keys not represented in `:rcli-core`'s `KeyCode`. */
enum class SpecialKey {
  INSERT,
  F1,
  F2,
  F3,
  F4,
  F5,
  F6,
  F7,
  F8,
  F9,
  F10,
  F11,
  F12,
}

/** Terminal-level events emitted by [VtInputParser] and [InputRouter]. */
sealed interface TerminalEvent {
  /** Parsed keyboard or pointer input event mapped directly to `:rcli-core`. */
  data class Input(val event: TerminalInputEvent) : TerminalEvent

  /** Function or editing key outside `:rcli-core`'s `KeyCode` (e.g., `Insert`, `F1..F12`). */
  data class SpecialKeyEvent(
    val key: SpecialKey,
    val modifiers: KeyModifiers = KeyModifiers.NONE,
    val type: KeyEventType = KeyEventType.PRESS,
  ) : TerminalEvent

  /** Bracketed paste payload (`CSI 200 ~` ... `CSI 201 ~`). */
  data class Paste(val text: String) : TerminalEvent

  /**
   * Viewport resize event (e.g., Mode 2048 in-band resize or `SIGWINCH`). Optional [pixelWidth] and
   * [pixelHeight] must either both be `null` or both be strictly positive.
   */
  data class Resize(
    val size: TerminalSize,
    val pixelWidth: Int? = null,
    val pixelHeight: Int? = null,
  ) : TerminalEvent {
    init {
      require((pixelWidth == null) == (pixelHeight == null)) {
        "pixelWidth and pixelHeight must either both be set or both be null"
      }
      require(pixelWidth == null || (pixelWidth > 0 && pixelHeight!! > 0)) {
        "pixel dimensions must be > 0, were ${pixelWidth}x$pixelHeight"
      }
    }
  }

  /** Terminal color-scheme change reported via Mode 2031 (`CSI ? 997 ; polarity n`). */
  data class ThemeChanged(val theme: TerminalTheme) : TerminalEvent

  /** Terminal focus gain (`CSI I`) or focus loss (`CSI O`). */
  data class FocusChanged(val focused: Boolean) : TerminalEvent

  /** External operating-system interrupt signal (`SIGINT`). */
  data object Interrupt : TerminalEvent

  /** End-of-file reached on the terminal input stream or backend closed. */
  data object Eof : TerminalEvent
}
