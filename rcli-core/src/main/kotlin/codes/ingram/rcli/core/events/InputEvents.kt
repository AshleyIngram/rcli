package codes.ingram.rcli.core.events

import codes.ingram.rcli.core.surface.TerminalFrame

/** Modifier keys active during a keyboard or pointer event. */
public data class KeyModifiers(
  public val shift: Boolean = false,
  public val alt: Boolean = false,
  public val ctrl: Boolean = false,
  public val meta: Boolean = false,
) {
  public companion object {
    public val NONE: KeyModifiers = KeyModifiers()
  }
}

/** Key transition type (extended beyond [PRESS] when extended keyboard reporting is active). */
public enum class KeyEventType {
  PRESS,
  REPEAT,
  RELEASE,
}

/** Logical key identity parsed from terminal VT/ANSI or extended keyboard input sequences. */
public sealed interface KeyCode {
  /** Unicode scalar value input (valid code point excluding UTF-16 surrogates). */
  public data class Char(public val codePoint: Int) : KeyCode {
    init {
      require(
        Character.isValidCodePoint(codePoint) &&
          codePoint !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code,
      ) {
        val formatted = if (codePoint < 0) "$codePoint" else "0x${codePoint.toString(16)}"
        "codePoint must be a valid Unicode scalar value, was $formatted"
      }
    }
  }

  public data object Enter : KeyCode

  public data object Tab : KeyCode

  public data object Escape : KeyCode

  public data object Backspace : KeyCode

  public data object Delete : KeyCode

  public data object Up : KeyCode

  public data object Down : KeyCode

  public data object Left : KeyCode

  public data object Right : KeyCode

  public data object Home : KeyCode

  public data object End : KeyCode

  public data object PageUp : KeyCode

  public data object PageDown : KeyCode
}

/** Mouse button identifier for pointer events. */
public enum class MouseButton {
  LEFT,
  MIDDLE,
  RIGHT,
  NONE,
}

/** Input event delivered from a terminal backend or host TUI application to the player. */
public sealed interface TerminalInputEvent {
  /** Keyboard input event. */
  public data class Key(
    public val code: KeyCode,
    public val modifiers: KeyModifiers = KeyModifiers.NONE,
    public val type: KeyEventType = KeyEventType.PRESS,
  ) : TerminalInputEvent

  /**
   * Pointer/mouse input event with 0-based cell coordinates and optional sub-cell pixel
   * coordinates. If provided, [pixelX] and [pixelY] must both be non-null and finite.
   */
  public data class Pointer(
    public val kind: PointerKind,
    public val col: Int,
    public val row: Int,
    public val button: MouseButton = MouseButton.LEFT,
    public val modifiers: KeyModifiers = KeyModifiers.NONE,
    public val scrollDeltaY: Int = 0,
    public val pixelX: Float? = null,
    public val pixelY: Float? = null,
  ) : TerminalInputEvent {
    init {
      require((pixelX == null) == (pixelY == null)) {
        "pixelX and pixelY must either both be null or both be provided"
      }
      if (pixelX != null && pixelY != null) {
        require(pixelX.isFinite() && pixelY.isFinite()) {
          "pixel coordinates must be finite, were ($pixelX, $pixelY)"
        }
      }
    }
  }
}

/** Lifecycle phase of a [TerminalInputEvent.Pointer] event. */
public enum class PointerKind {
  DOWN,
  MOVE,
  UP,
  SCROLL,
  CANCEL,
}

/** Host action emitted by a RemoteCompose document back to the host CLI or embedding app. */
public sealed interface HostActionEvent {
  /** Numeric action ID (`HostActionOperation` / `HostActionMetadataOperation`). */
  public data class IdAction(public val id: Int, public val metadata: String) : HostActionEvent

  /** Named action (`HostNamedActionOperation`). */
  public data class NamedAction(public val name: String, public val value: Any?) : HostActionEvent
}

/** Output produced by rendering a single document frame. */
public data class RenderResult(
  public val frame: TerminalFrame,
  public val needsRepaint: Boolean,
  public val nextWakeDelayMs: Long? = null,
) {
  init {
    if (nextWakeDelayMs != null) {
      require(nextWakeDelayMs >= 0L) { "nextWakeDelayMs must be >= 0, was $nextWakeDelayMs" }
    }
  }
}
