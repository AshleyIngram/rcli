package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.emit.AnsiDiffEmitter
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalFrame
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class InlinePlayerTest {
  private val emitter = AnsiDiffEmitter(inlineMode = true)
  private val written = mutableListOf<String>()

  @Test
  fun advance_firstFrame_writesWholeFrame() {
    val frame = frameWith("a")

    player(frame).advance()

    assertThat(written).containsExactly(emitter.emitFull(frame))
  }

  @Test
  fun advance_oneCellChanged_writesOnlyThatCell() {
    val player = player(frameWith("a"), frameWith("b"))

    repeat(2) { player.advance() }

    assertThat(written).hasSize(2)
    assertThat(written.last()).isEqualTo("\u001b[2A\u001b[3Cb\u001b[2B\r")
  }

  @Test
  fun advance_frameUnchanged_writesNothing() {
    val player = player(frameWith("a"), frameWith("a"))

    repeat(2) { player.advance() }

    assertThat(written).hasSize(1)
  }

  @Test
  fun advance_documentAsksToWake_returnsTheDelay() {
    val waking = RenderResult(TerminalFrame(frameWith("a")), needsRepaint = true, 40)
    val settled = RenderResult(TerminalFrame(frameWith("a")), needsRepaint = false)
    val results = ArrayDeque(listOf(waking, settled))
    val player = InlinePlayer(results::removeFirst, written::add)

    assertThat(player.advance()).isEqualTo(40L)
    assertThat(player.advance()).isNull()
  }

  @Test
  fun finish_nothingDrawn_writesNothing() {
    player().finish()

    assertThat(written).isEmpty()
  }

  @Test
  fun finish_afterFrame_endsTheLine() {
    val player = player(frameWith("a"))

    player.advance()
    player.finish()

    assertThat(written.last()).isEqualTo("\r\n")
  }

  private fun player(vararg frames: CellGridSnapshot): InlinePlayer {
    val remaining = ArrayDeque(frames.toList())
    return InlinePlayer(
      { RenderResult(TerminalFrame(remaining.removeFirst()), needsRepaint = false) },
      written::add,
    )
  }

  private fun frameWith(grapheme: String): CellGridSnapshot =
    CellGrid(8, 3).apply { this[3, 0] = Cell(grapheme) }.snapshot()
}
