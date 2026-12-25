package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter

/**
 * Standard VT100/ANSI [TerminalFrameEmitter] adapting [AnsiDiffEmitter] to emit [TerminalFrame]
 * snapshots.
 *
 * Serializes `frame.grid` via [diffEmitter] and intentionally ignores `frame.graphicsLayers` (not
 * supported by baseline ANSI terminals) and `frame.cursor` (leaving cursor visibility and teardown
 * to the hosting session while preserving [AnsiDiffEmitter]'s inline cursor-parking invariant).
 */
class StandardFrameEmitter(private val diffEmitter: AnsiDiffEmitter) : TerminalFrameEmitter {
  constructor(
    ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
    originCol: Int = 0,
    originRow: Int = 0,
    inlineMode: Boolean = false,
    extendedUnderlines: Boolean = true,
  ) : this(
    AnsiDiffEmitter(
      ansiLevel = ansiLevel,
      originCol = originCol,
      originRow = originRow,
      inlineMode = inlineMode,
      extendedUnderlines = extendedUnderlines,
    ),
  )

  val ansiLevel: AnsiLevel
    get() = diffEmitter.ansiLevel

  val originCol: Int
    get() = diffEmitter.originCol

  val originRow: Int
    get() = diffEmitter.originRow

  val inlineMode: Boolean
    get() = diffEmitter.inlineMode

  val extendedUnderlines: Boolean
    get() = diffEmitter.extendedUnderlines

  override fun emitFull(frame: TerminalFrame): String = diffEmitter.emitFull(frame.grid)

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
    diffEmitter.emitDiff(previous?.grid, current.grid)
}
