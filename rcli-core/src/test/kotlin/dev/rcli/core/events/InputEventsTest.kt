package dev.rcli.core.events

import com.google.common.truth.Truth.assertThat
import dev.rcli.core.surface.CellGrid
import dev.rcli.core.surface.TerminalFrame
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class InputEventsTest {
  @Test
  fun keyCodeCharAcceptsUnicodeScalarsAndRejectsInvalidOrSurrogateCodePoints() {
    assertThat(KeyCode.Char('A'.code).codePoint).isEqualTo(0x41)
    assertThat(KeyCode.Char(0x1F680).codePoint).isEqualTo(0x1F680) // supplementary plane rocket

    assertFailsWith<IllegalArgumentException> { KeyCode.Char(-1) }
    assertFailsWith<IllegalArgumentException> { KeyCode.Char(0xD800) } // high surrogate
    assertFailsWith<IllegalArgumentException> { KeyCode.Char(0xDFFF) } // low surrogate
    assertFailsWith<IllegalArgumentException> { KeyCode.Char(0x110000) } // above U+10FFFF
  }

  @Test
  fun pointerRejectsNonFiniteOrHalfSpecifiedPixelCoordinates() {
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
  }

  @Test
  fun renderResultRejectsNegativeWakeDelay() {
    val frame = TerminalFrame(CellGrid(1, 1).snapshot())
    assertThat(RenderResult(frame, needsRepaint = false, nextWakeDelayMs = 0L).nextWakeDelayMs)
      .isEqualTo(0L)
    assertFailsWith<IllegalArgumentException> {
      RenderResult(frame, needsRepaint = true, nextWakeDelayMs = -1L)
    }
  }
}
