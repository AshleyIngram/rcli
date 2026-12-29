package codes.ingram.rcli.conformance.tier3

import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class AnsiVirtualTerminalTest {
  @Test
  fun feed_plainAsciiAndNewlines_populatesCellsAndRowText() {
    val vt = AnsiVirtualTerminal(columns = 10, rows = 3)
    vt.feed("Hello\r\nWorld\r\nLine3")

    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.outOfBoundsCursorMoves).isEmpty()
    assertThat(vt.rowText(0)).isEqualTo("Hello")
    assertThat(vt.rowText(1)).isEqualTo("World")
    assertThat(vt.rowText(2)).isEqualTo("Line3")
    assertThat(vt.plainText()).isEqualTo("Hello\nWorld\nLine3")
    assertThat(vt.cursorRow).isEqualTo(2)
    assertThat(vt.cursorCol).isEqualTo(5)

    // Trigger scrolling past bottom row.
    vt.feed("\r\nLine4")
    assertThat(vt.plainText()).isEqualTo("World\nLine3\nLine4")
  }

  @Test
  fun feed_cupAndRelativeCursorMoves_positionsTextAndClampsOutOfBounds() {
    val vt = AnsiVirtualTerminal(columns = 10, rows = 4)
    vt.feed("\u001B[2;4HAB\u001B[1BC\u001B[2DD\u001B[1AE\u001B[1CF")

    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.outOfBoundsCursorMoves).isEmpty()
    assertThat(vt.cellAt(3, 1).grapheme).isEqualTo("A")
    assertThat(vt.cellAt(4, 1).grapheme).isEqualTo("B")
    assertThat(vt.cellAt(5, 2).grapheme).isEqualTo("C")
    assertThat(vt.cellAt(4, 2).grapheme).isEqualTo("D")
    assertThat(vt.cellAt(5, 1).grapheme).isEqualTo("E")
    assertThat(vt.cellAt(7, 1).grapheme).isEqualTo("F")

    // Out-of-bounds CUP and relative moves must clamp and be recorded.
    vt.feed("\u001B[99;99H\u001B[50A")
    assertThat(vt.cursorRow).isEqualTo(0)
    assertThat(vt.cursorCol).isEqualTo(9)
    assertThat(vt.outOfBoundsCursorMoves).hasSize(2)
  }

  @Test
  fun feed_sgrColorsAndAttributes_tracksTruecolorAnsi256Ansi16AndStyles() {
    val vt = AnsiVirtualTerminal(columns = 12, rows = 2)
    vt.feed(
      "\u001B[1;3;4;7;9;38;2;10;20;30;48;5;196mA" + "\u001B[22;23;24;27;29;31;44mB" + "\u001B[0mC",
    )

    assertThat(vt.malformedSequences).isEmpty()
    val a = vt.cellAt(0, 0)
    assertThat(a.grapheme).isEqualTo("A")
    assertThat(a.fg).isEqualTo(TerminalColor.Rgb.of(10, 20, 30))
    assertThat(a.bg).isEqualTo(TerminalColor.Rgb.of(255, 0, 0))
    assertThat(a.attrs.bold).isTrue()
    assertThat(a.attrs.italic).isTrue()
    assertThat(a.attrs.underlineStyle).isEqualTo(UnderlineStyle.SINGLE)
    assertThat(a.attrs.reverse).isTrue()
    assertThat(a.attrs.strikethrough).isTrue()

    val b = vt.cellAt(1, 0)
    assertThat(b.fg).isEqualTo(TerminalColor.Rgb.of(128, 0, 0))
    assertThat(b.bg).isEqualTo(TerminalColor.Rgb.of(0, 0, 128))
    assertThat(b.attrs).isEqualTo(CellAttrs.NONE)

    val c = vt.cellAt(2, 0)
    assertThat(c.fg).isEqualTo(TerminalColor.Default)
    assertThat(c.bg).isEqualTo(TerminalColor.Default)
    assertThat(c.attrs).isEqualTo(CellAttrs.NONE)
  }

  @Test
  fun feed_sgrColonUnderlineAndColorSubparams_updatesAttrsAndColors() {
    val vt = AnsiVirtualTerminal(columns = 8, rows = 1)
    vt.feed("\u001B[4:3;38:2::12:34:56;48:5:232mX\u001B[4:0mY")

    assertThat(vt.malformedSequences).isEmpty()
    val x = vt.cellAt(0, 0)
    assertThat(x.attrs.underlineStyle).isEqualTo(UnderlineStyle.CURLY)
    assertThat(x.fg).isEqualTo(TerminalColor.Rgb.of(12, 34, 56))
    assertThat(x.bg).isEqualTo(TerminalColor.Rgb.of(8, 8, 8))

    val y = vt.cellAt(1, 0)
    assertThat(y.attrs.underlineStyle).isEqualTo(UnderlineStyle.NONE)
  }

  @Test
  fun feed_eraseDisplayAndEraseLineModes_clearsExpectedRangesWithActiveBg() {
    val vt = AnsiVirtualTerminal(columns = 6, rows = 2)
    vt.feed("ABCDEF\r\nGHIJKL")

    // Erase to end of line from col 3 on row 0.
    vt.feed("\u001B[1;4H\u001B[0K")
    assertThat(vt.rowText(0)).isEqualTo("ABC")
    assertThat(vt.rowText(1)).isEqualTo("GHIJKL")

    // Erase from start of line to col 2 inclusive on row 1.
    vt.feed("\u001B[2;3H\u001B[1K")
    assertThat(vt.rowText(1)).isEqualTo("   JKL")

    // Erase entire screen with active background color.
    vt.feed("\u001B[48;2;1;2;3m\u001B[2J")
    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.rowText(0)).isEmpty()
    assertThat(vt.rowText(1)).isEmpty()
    assertThat(vt.cellAt(0, 0).bg).isEqualTo(TerminalColor.Rgb.of(1, 2, 3))
  }

  @Test
  fun feed_wideCjkAndEmojiGraphemes_writesLeaderAndContinuationCells() {
    val vt = AnsiVirtualTerminal(columns = 8, rows = 2)
    vt.feed("A\u4E2D\u6587B")

    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.cellAt(0, 0).grapheme).isEqualTo("A")
    assertThat(vt.cellAt(1, 0).grapheme).isEqualTo("\u4E2D")
    assertThat(vt.cellAt(1, 0).displayWidth).isEqualTo(2)
    assertThat(vt.cellAt(2, 0).isContinuation).isTrue()
    assertThat(vt.cellAt(3, 0).grapheme).isEqualTo("\u6587")
    assertThat(vt.cellAt(4, 0).isContinuation).isTrue()
    assertThat(vt.cellAt(5, 0).grapheme).isEqualTo("B")
    assertThat(vt.rowText(0)).isEqualTo("A\u4E2D\u6587B")
  }

  @Test
  fun feed_altScreenAndCursorVisibilityAndSyncOutput_tracksModesAndRestoresMainBuffer() {
    val vt = AnsiVirtualTerminal(columns = 10, rows = 2)
    vt.feed("MainText")
    assertThat(vt.altScreenActive).isFalse()
    assertThat(vt.cursorVisible).isTrue()
    assertThat(vt.synchronizedOutputActive).isFalse()

    vt.feed("\u001B[?1049h\u001B[?25l\u001B[?2026hAltText")
    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.altScreenActive).isTrue()
    assertThat(vt.cursorVisible).isFalse()
    assertThat(vt.synchronizedOutputActive).isTrue()
    assertThat(vt.rowText(0)).isEqualTo("AltText")

    vt.feed("\u001B[?2026l\u001B[?25h\u001B[?1049l")
    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.altScreenActive).isFalse()
    assertThat(vt.cursorVisible).isTrue()
    assertThat(vt.synchronizedOutputActive).isFalse()
    assertThat(vt.rowText(0)).isEqualTo("MainText")
    assertThat(vt.cursorCol).isEqualTo(8)
  }

  @Test
  fun feed_oscValidTerminatorsBelAndSt_acceptsWithoutMalformedSequences() {
    val vt = AnsiVirtualTerminal(columns = 10, rows = 1)
    vt.feed("\u001B]0;Window Title\u0007OK\u001B]8;;https://example.com\u001B\\!")

    assertThat(vt.malformedSequences).isEmpty()
    assertThat(vt.rowText(0)).isEqualTo("OK!")
  }

  @Test
  fun feed_malformedEscapeSequences_recordsAllErrorsWithoutCrashing() {
    val vt = AnsiVirtualTerminal(columns = 10, rows = 2)
    // Raw C0 control, unknown ESC, invalid SGR RGB > 255, malformed OSC, unterminated CSI.
    vt.feed("\u0001\u001BZ\u001B[38;2;300;0;0m\u001B]bad_osc\u0007\u001B[1;2")

    assertThat(vt.malformedSequences).hasSize(5)
    assertThat(vt.malformedSequences[0]).contains("control char")
    assertThat(vt.malformedSequences[1]).contains("Malformed ESC")
    assertThat(vt.malformedSequences[2]).contains("Malformed SGR")
    assertThat(vt.malformedSequences[3]).contains("Malformed OSC")
    assertThat(vt.malformedSequences[4]).contains("Unterminated CSI")
  }

  @Test
  fun constructorAndAccessors_invalidDimensionsOrOutOfBoundsRow_throwsExpectedExceptions() {
    assertFailsWith<IllegalArgumentException> { AnsiVirtualTerminal(columns = 0, rows = 5) }
    assertFailsWith<IllegalArgumentException> { AnsiVirtualTerminal(columns = 5, rows = 0) }
    val vt = AnsiVirtualTerminal(columns = 4, rows = 2)
    assertFailsWith<IndexOutOfBoundsException> { vt.rowText(-1) }
    assertFailsWith<IndexOutOfBoundsException> { vt.rowText(2) }
    assertFailsWith<IndexOutOfBoundsException> { vt.cellAt(4, 0) }
  }
}
