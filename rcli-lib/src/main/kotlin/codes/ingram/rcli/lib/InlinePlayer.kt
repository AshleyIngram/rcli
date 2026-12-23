package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.TerminalFrame

/**
 * Writes a document's frames as inline ANSI text: the first whole, each later one as only the cells
 * that changed, redrawn in place.
 *
 * Needs no terminal at the other end, so the output can be a pipe, a file or a network response.
 * The picture must fit in the reader's window in both directions: longer lines wrap, and a cursor
 * cannot move up into scrollback.
 *
 * An exception from [write] propagates from [advance]. That is how playback learns that the reader
 * has gone, so [write] should flush and must not swallow I/O failures.
 */
public class InlinePlayer(
  private val nextFrame: () -> RenderResult,
  private val write: (String) -> Unit,
  ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
) {
  private val emitter = StandardFrameEmitter(ansiLevel = ansiLevel, inlineMode = true)
  private var shown: TerminalFrame? = null

  /**
   * Draws the next frame, writing nothing when it looks the same as the last.
   *
   * Returns the milliseconds until the document next needs drawing, or `null` if it has settled and
   * will not change by itself.
   */
  public fun advance(): Long? {
    val result = nextFrame()
    val frame = result.frame
    val output = emitter.emitDiff(shown, frame)
    if (output.isNotEmpty()) write(output)
    shown = frame
    return result.nextWakeDelayMs
  }

  /** Moves the cursor to a fresh line below the picture. */
  public fun finish() {
    if (shown != null) write("\r\n")
  }
}
