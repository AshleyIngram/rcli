package codes.ingram.rcli.core.events

import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.TerminalFrame
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class InputEventsTest {
  @Test
  fun keyCodeChar_scalarBoundariesAndSurrogates_acceptsValidAndRejectsInvalid() {
    assertThat(KeyCode.Char(0x0000).codePoint).isEqualTo(0x0000)
    assertThat(KeyCode.Char('A'.code).codePoint).isEqualTo(0x41)
    assertThat(KeyCode.Char(0xD7FF).codePoint).isEqualTo(0xD7FF)
    assertThat(KeyCode.Char(0xE000).codePoint).isEqualTo(0xE000)
    assertThat(KeyCode.Char(0x1F680).codePoint).isEqualTo(0x1F680) // supplementary plane rocket
    assertThat(KeyCode.Char(0x10FFFF).codePoint).isEqualTo(0x10FFFF)

    assertFailsWith<IllegalArgumentException> { KeyCode.Char(-1) }
    assertFailsWith<IllegalArgumentException> { KeyCode.Char(0xD800) } // high surrogate
    assertFailsWith<IllegalArgumentException> { KeyCode.Char(0xDFFF) } // low surrogate
    assertFailsWith<IllegalArgumentException> { KeyCode.Char(0x110000) } // above U+10FFFF
  }

  @Test
  fun pointer_nonFiniteOrUnpairedPixels_throwsIllegalArgument() {
    val cellOnly = TerminalInputEvent.Pointer(PointerKind.DOWN, col = 4, row = 2)
    assertThat(cellOnly.pixelX).isNull()
    assertThat(cellOnly.pixelY).isNull()

    val withPixels =
      TerminalInputEvent.Pointer(PointerKind.MOVE, col = 4, row = 2, pixelX = 36f, pixelY = 40f)
    assertThat(withPixels.pixelX).isEqualTo(36f)

    assertFailsWith<IllegalArgumentException> {
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0, pixelX = 10f, pixelY = null)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0, pixelX = null, pixelY = 10f)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalInputEvent.Pointer(
        PointerKind.DOWN,
        col = 0,
        row = 0,
        pixelX = Float.NaN,
        pixelY = 10f,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalInputEvent.Pointer(
        PointerKind.DOWN,
        col = 0,
        row = 0,
        pixelX = 10f,
        pixelY = Float.POSITIVE_INFINITY,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalInputEvent.Pointer(
        PointerKind.DOWN,
        col = 0,
        row = 0,
        pixelX = Float.NEGATIVE_INFINITY,
        pixelY = 10f,
      )
    }
  }

  @Test
  fun renderResult_negativeWakeDelay_throwsIllegalArgument() {
    val frame = TerminalFrame(CellGrid(1, 1).snapshot())
    assertThat(RenderResult(frame, needsRepaint = false, nextWakeDelayMs = 0L).nextWakeDelayMs)
      .isEqualTo(0L)
    assertFailsWith<IllegalArgumentException> {
      RenderResult(frame, needsRepaint = true, nextWakeDelayMs = -1L)
    }
  }
}
