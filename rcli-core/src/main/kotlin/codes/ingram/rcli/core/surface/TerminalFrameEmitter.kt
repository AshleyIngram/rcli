package codes.ingram.rcli.core.surface

/**
 * Protocol-agnostic wire encoder that serializes immutable [TerminalFrame] snapshots into terminal
 * escape sequences.
 *
 * Implementations target a specific terminal protocol (for example, Standard VT100/ANSI in
 * `:rcli-ansi` or Kitty Hybrid in `:rcli-kitty`) and translate the frame's character-cell grid,
 * optional graphics layers, and cursor state accordingly.
 */
public interface TerminalFrameEmitter {
  /** Serializes the complete wire representation of [frame]. */
  public fun emitFull(frame: TerminalFrame): String

  /**
   * Serializes the minimal wire delta transforming [previous] into [current].
   *
   * When [previous] is `null` or cannot be incrementally diffed against [current] (for example,
   * after a viewport resize), implementations fall back to a full frame emission. Returns `""` when
   * [current] produces no wire-visible changes relative to [previous].
   */
  public fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String
}
