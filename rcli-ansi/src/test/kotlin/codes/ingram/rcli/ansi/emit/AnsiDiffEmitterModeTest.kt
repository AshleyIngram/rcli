package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class AnsiDiffEmitterModeTest {
  @Test
  fun emitFull_inlineModeMultiRow_emitsZeroCupAndReplaysToExactGrid() {
    val grid = CellGrid(4, 3)
    grid[0, 0] = Cell("A", fg = TerminalColor.Rgb.of(255, 0, 0))
    grid[1, 0] = Cell("B")
    grid[2, 1] = Cell("中", displayWidth = 2)
    grid[3, 2] = Cell("Z", attrs = CellAttrs(bold = true))
    val snap = grid.snapshot()

    val emitter = AnsiDiffEmitter(inlineMode = true)
    val output = emitter.emitFull(snap)

    assertNoAbsoluteCup(output)
    val screen = VirtualVt100Screen(4, 3)
    screen.feed(output)
    assertScreenMatchesSnapshot(screen, snap, emitter)
    assertThat(screen.cursorRow).isEqualTo(2)
    assertThat(screen.cursorCol).isEqualTo(0)
  }

  @Test
  fun emitDiff_inlineModeMultiFrameSequence_reproducesExactScreenAcrossFrames() {
    val grid = CellGrid(6, 3)
    val emitter = AnsiDiffEmitter(inlineMode = true)
    val screen = VirtualVt100Screen(6, 3)

    // Frame 0: initial full emit.
    grid[0, 0] = Cell("H")
    grid[1, 0] = Cell("i")
    grid[0, 2] = Cell("O")
    grid[1, 2] = Cell("K")
    val f0 = grid.snapshot()
    val out0 = emitter.emitFull(f0)
    assertNoAbsoluteCup(out0)
    screen.feed(out0)
    assertScreenMatchesSnapshot(screen, f0, emitter)
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)

    // Frame 1: update top-right and middle-left (CUU + CUF, then CUD + CUB/CR).
    grid[5, 0] = Cell("!", fg = TerminalColor.Rgb.of(0, 255, 0), attrs = CellAttrs(bold = true))
    grid[1, 1] = Cell("中", displayWidth = 2, bg = TerminalColor.Rgb.of(20, 30, 40))
    val f1 = grid.snapshot()
    val out1 = emitter.emitDiff(f0, f1)
    assertNoAbsoluteCup(out1)
    screen.feed(out1)
    assertScreenMatchesSnapshot(screen, f1, emitter)
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)

    // Frame 2: update bottom row start and end.
    grid[0, 2] = Cell("G")
    grid[5, 2] = Cell("O")
    val f2 = grid.snapshot()
    val out2 = emitter.emitDiff(f1, f2)
    assertNoAbsoluteCup(out2)
    screen.feed(out2)
    assertScreenMatchesSnapshot(screen, f2, emitter)
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)

    // Frame 3: identical snapshot produces zero bytes and keeps cursor parked.
    assertThat(emitter.emitDiff(f2, grid.snapshot())).isEmpty()
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
  }

  @Test
  fun emitDiff_inlineModeWithOriginCol_shiftsHorizontalCursorCleanly() {
    val grid = CellGrid(3, 2)
    grid[0, 0] = Cell("A")
    grid[2, 1] = Cell("B")
    val f0 = grid.snapshot()

    val emitter = AnsiDiffEmitter(originCol = 4, inlineMode = true)
    val screen = VirtualVt100Screen(10, 2)

    val out0 = emitter.emitFull(f0)
    assertNoAbsoluteCup(out0)
    screen.feed(out0)
    assertScreenMatchesSnapshot(screen, f0, emitter, offsetCol = 4)
    assertThat(screen[0, 0].grapheme).isEqualTo(" ")
    assertThat(screen[3, 1].grapheme).isEqualTo(" ")
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(1 to 0)

    grid[1, 0] = Cell("X", fg = TerminalColor.Rgb.of(255, 128, 0))
    val f1 = grid.snapshot()
    val out1 = emitter.emitDiff(f0, f1)
    assertNoAbsoluteCup(out1)
    screen.feed(out1)
    assertScreenMatchesSnapshot(screen, f1, emitter, offsetCol = 4)
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(1 to 0)
  }

  @Test
  fun emitFull_controlCharactersInGrapheme_sanitizesWithoutEscapeInjection() {
    val grid = CellGrid(8, 1)
    grid[0, 0] = Cell("\u001b[31m")
    grid[1, 0] = Cell("\n")
    grid[2, 0] = Cell("\r")
    grid[3, 0] = Cell("\u009b")
    grid[4, 0] = Cell("\u0007!", displayWidth = 2)
    grid[6, 0] = Cell("\u007f")
    grid[7, 0] = Cell("A\u001b[31m")

    val output = AnsiDiffEmitter().emitFull(grid.snapshot())
    assertThat(output).isEqualTo("\u001b[1;1H        ")

    val screen = VirtualVt100Screen(8, 1)
    screen.feed(output)
    for (col in 0 until 8) {
      assertThat(screen[col, 0].grapheme).isEqualTo(" ")
      assertThat(screen[col, 0].fg).isEqualTo(QuantizedColor.Default)
    }
  }

  @Test
  fun emitFull_ansiLevelNone_emitsZeroColorCodesAndPreservesTextAndAttrs() {
    val grid = CellGrid(3, 1)
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(255, 0, 0),
        bg = TerminalColor.Rgb.of(0, 0, 255),
        attrs = CellAttrs(bold = true),
      )
    grid[1, 0] =
      Cell("B", fg = TerminalColor.Rgb.of(0, 255, 0), bg = TerminalColor.Rgb.of(10, 10, 10))
    grid[2, 0] = Cell("C")
    val snap1 = grid.snapshot()

    val emitter = AnsiDiffEmitter(ansiLevel = AnsiLevel.NONE)
    val output = emitter.emitFull(snap1)
    assertThat(output).isEqualTo("\u001b[1;1H\u001b[1mA\u001b[0mBC")

    // Changing only RGB colors under AnsiLevel.NONE emits zero diff bytes.
    grid[1, 0] = Cell("B", fg = TerminalColor.Rgb.of(200, 100, 50))
    assertThat(emitter.emitDiff(snap1, grid.snapshot())).isEmpty()
  }

  @Test
  fun emitDiff_quantizedEquivalentChanges_emitsEmptyUnderAnsi16AndCollapsedUnderlines() {
    val grid = CellGrid(2, 1)
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(255, 0, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.DOUBLE),
      )
    val snap1 = grid.snapshot()

    // (254,0,0) quantizes to the same Ansi16(9), and CURLY collapses to SINGLE when extended=false.
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(254, 0, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY),
      )
    val snap2 = grid.snapshot()
    val emitter = AnsiDiffEmitter(ansiLevel = AnsiLevel.ANSI16, extendedUnderlines = false)
    assertThat(emitter.emitDiff(snap1, snap2)).isEmpty()

    // Positive control: changing to a different ANSI-16 bucket DOES emit the diff.
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(0, 255, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY),
      )
    val diff = emitter.emitDiff(snap2, grid.snapshot())
    assertThat(diff).isEqualTo("\u001b[1;1H\u001b[4;92mA\u001b[0m")
  }

  @Test
  fun emitDiff_absoluteModeMultiFrameReplay_reproducesExactScreenWithOriginOffset() {
    val grid = CellGrid(4, 2)
    grid[0, 0] = Cell("R", fg = TerminalColor.Rgb.of(255, 0, 0))
    grid[1, 0] = Cell("C", bg = TerminalColor.Rgb.of(95, 135, 175))
    grid[2, 1] = Cell("中", fg = TerminalColor.Rgb.of(128, 128, 128), displayWidth = 2)
    val f0 = grid.snapshot()

    val emitter = AnsiDiffEmitter(ansiLevel = AnsiLevel.ANSI256, originCol = 3, originRow = 2)
    val screen = VirtualVt100Screen(10, 6)
    screen.feed(emitter.emitFull(f0))
    assertScreenMatchesSnapshot(screen, f0, emitter, offsetCol = 3, offsetRow = 2)
    assertThat(screen[0, 0].grapheme).isEqualTo(" ")
    assertThat(screen[2, 2].grapheme).isEqualTo(" ")

    grid[1, 0] =
      Cell("L", fg = TerminalColor.Rgb.of(238, 238, 238), attrs = CellAttrs(italic = true))
    grid[0, 1] = Cell("I", attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY))
    val f1 = grid.snapshot()
    screen.feed(emitter.emitDiff(f0, f1))
    assertScreenMatchesSnapshot(screen, f1, emitter, offsetCol = 3, offsetRow = 2)
  }

  @Test
  fun emitDiff_inlineModeLongLeftMove_prefersCarriageReturnAndCufOverCub() {
    val grid = CellGrid(120, 2)
    val f0 = grid.snapshot()
    grid[110, 0] = Cell("A")
    grid[1, 1] = Cell("B")
    val f1 = grid.snapshot()

    val emitter = AnsiDiffEmitter(inlineMode = true)
    val screen = VirtualVt100Screen(120, 2)
    screen.feed(emitter.emitFull(f0))
    val diff = emitter.emitDiff(f0, f1)
    assertNoAbsoluteCup(diff)
    assertThat(diff).contains("\r\u001b[1CB")
    screen.feed(diff)
    assertScreenMatchesSnapshot(screen, f1, emitter)
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(1 to 0)
  }

  @Test
  fun emitDiff_inlineRightEdgeNarrowAndWide_alignsExactlyOnExactAndWiderScreens() {
    val originCol = 2
    val cols = 6
    val grid = CellGrid(cols, 3)
    val emitter = AnsiDiffEmitter(originCol = originCol, inlineMode = true)
    val exactScreen = VirtualVt100Screen(originCol + cols, 3)
    val widerScreen = VirtualVt100Screen(originCol + cols + 6, 3)

    val f0 = grid.snapshot()
    val out0 = emitter.emitFull(f0)
    assertNoAbsoluteCup(out0)
    for (screen in listOf(exactScreen, widerScreen)) {
      screen.feed(out0)
      assertScreenMatchesSnapshot(screen, f0, emitter, offsetCol = originCol)
      assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
      assertThat(screen.pendingWrap).isFalse()
    }

    // Narrow right-edge write at (cols - 1, 0) followed by col = 1 and col = cols - 1 on later
    // rows.
    grid[cols - 1, 0] = Cell("!")
    grid[1, 1] = Cell("A")
    grid[cols - 1, 1] = Cell("B")
    grid[cols - 1, 2] = Cell("C")
    val f1 = grid.snapshot()
    val out1 = emitter.emitDiff(f0, f1)
    assertNoAbsoluteCup(out1)
    assertThat(out1).doesNotContain("D")
    for (screen in listOf(exactScreen, widerScreen)) {
      screen.feed(out1)
      assertScreenMatchesSnapshot(screen, f1, emitter, offsetCol = originCol)
      assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
      assertThat(screen.pendingWrap).isFalse()
    }

    // Wide right-edge write at (cols - 2, 0) followed by cols - 2 on row 1 and col = 1 on row 2.
    grid[cols - 2, 0] = Cell("中", displayWidth = 2)
    grid[cols - 2, 1] = Cell("M")
    grid[1, 2] = Cell("L")
    val f2 = grid.snapshot()
    val out2 = emitter.emitDiff(f1, f2)
    assertNoAbsoluteCup(out2)
    for (screen in listOf(exactScreen, widerScreen)) {
      screen.feed(out2)
      assertScreenMatchesSnapshot(screen, f2, emitter, offsetCol = originCol)
      assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
      assertThat(screen.pendingWrap).isFalse()
    }
  }

  @Test
  fun emitFull_inlineStyledRowEnd_resetsSgrBeforeNewlinePreventingBceBleed() {
    val originCol = 2
    val cols = 4
    val grid = CellGrid(cols, 3)
    grid[cols - 1, 0] = Cell("X", bg = TerminalColor.Rgb.of(255, 0, 0))
    grid[cols - 1, 1] = Cell("R", attrs = CellAttrs(reverse = true))
    grid[0, 2] = Cell("Y")
    val snap = grid.snapshot()

    val emitter = AnsiDiffEmitter(originCol = originCol, inlineMode = true)
    val output = emitter.emitFull(snap)
    assertNoAbsoluteCup(output)
    assertThat(output).contains("X\u001b[0m\r\n")
    assertThat(output).contains("R\u001b[0m\r\n")

    // Start at the bottom row of a wider BCE screen so every \r\n scrolls a fresh bottom line.
    val screen = VirtualVt100Screen(columns = 10, rows = 4, initialRow = 3)
    screen.feed(output)
    assertScreenMatchesSnapshot(screen, snap, emitter, offsetCol = originCol, offsetRow = 1)
    for (row in 1..3) {
      for (col in listOf(0, 1, 6, 7, 8, 9)) {
        assertThat(screen[col, row].bg).isEqualTo(QuantizedColor.Default)
        assertThat(screen[col, row].reverse).isFalse()
      }
    }

    // Negative control: default-styled row end emits zero SGR reset before \r\n.
    val plain = CellGrid(cols, 2)
    plain[0, 0] = Cell("A")
    plain[0, 1] = Cell("B")
    val plainOutput = emitter.emitFull(plain.snapshot())
    assertThat(plainOutput).doesNotContain("\u001b[0m")
    assertThat(plainOutput).contains("\r\n")
  }

  @Test
  fun emitDiff_inlineSingleRowGrid_updatesWithoutAbsoluteCup() {
    val grid = CellGrid(5, 1)
    grid[0, 0] = Cell("H")
    grid[4, 0] = Cell("!")
    val f0 = grid.snapshot()

    val emitter = AnsiDiffEmitter(inlineMode = true)
    val exactScreen = VirtualVt100Screen(5, 1)
    val widerScreen = VirtualVt100Screen(10, 1)

    val out0 = emitter.emitFull(f0)
    assertNoAbsoluteCup(out0)
    assertThat(out0).doesNotContain("\n")
    for (screen in listOf(exactScreen, widerScreen)) {
      screen.feed(out0)
      assertScreenMatchesSnapshot(screen, f0, emitter)
      assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(0 to 0)
      assertThat(screen.pendingWrap).isFalse()
    }

    grid[2, 0] = Cell("X", fg = TerminalColor.Rgb.of(0, 200, 100))
    grid[4, 0] = Cell("?")
    val f1 = grid.snapshot()
    val out1 = emitter.emitDiff(f0, f1)
    assertNoAbsoluteCup(out1)
    for (screen in listOf(exactScreen, widerScreen)) {
      screen.feed(out1)
      assertScreenMatchesSnapshot(screen, f1, emitter)
      assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(0 to 0)
      assertThat(screen.pendingWrap).isFalse()
    }
    assertThat(emitter.emitDiff(f1, grid.snapshot())).isEmpty()
  }
}

private val ABSOLUTE_CUP_REGEX = Regex("\u001b\\[[0-9;]*H")

private fun assertNoAbsoluteCup(output: String) {
  assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(output)).isFalse()
}

private fun assertScreenMatchesSnapshot(
  screen: VirtualVt100Screen,
  snapshot: CellGridSnapshot,
  emitter: AnsiDiffEmitter,
  offsetCol: Int = 0,
  offsetRow: Int = 0,
) {
  for (row in 0 until snapshot.rows) {
    for (col in 0 until snapshot.columns) {
      assertCellMatches(screen[offsetCol + col, offsetRow + row], snapshot[col, row], emitter)
    }
  }
}

private fun assertCellMatches(
  actual: VirtualVt100Screen.ScreenCell,
  expected: Cell,
  emitter: AnsiDiffEmitter,
) {
  if (expected.isContinuation) {
    assertThat(actual.isContinuation).isTrue()
    return
  }
  val expectedUnderline =
    if (!emitter.extendedUnderlines && expected.attrs.underlineStyle != UnderlineStyle.NONE) {
      UnderlineStyle.SINGLE
    } else {
      expected.attrs.underlineStyle
    }
  assertThat(actual.isContinuation).isFalse()
  assertThat(actual.grapheme).isEqualTo(expected.grapheme)
  assertThat(actual.fg).isEqualTo(AnsiColorQuantizer.quantize(expected.fg, emitter.ansiLevel))
  assertThat(actual.bg).isEqualTo(AnsiColorQuantizer.quantize(expected.bg, emitter.ansiLevel))
  assertThat(actual.bold).isEqualTo(expected.attrs.bold)
  assertThat(actual.dim).isEqualTo(expected.attrs.dim)
  assertThat(actual.italic).isEqualTo(expected.attrs.italic)
  assertThat(actual.underline).isEqualTo(expectedUnderline)
  assertThat(actual.strikethrough).isEqualTo(expected.attrs.strikethrough)
  assertThat(actual.reverse).isEqualTo(expected.attrs.reverse)
}
