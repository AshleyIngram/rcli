package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class AnsiDiffEmitterTest {
  @Test
  fun constructor_negativeOrigin_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { AnsiDiffEmitter(originCol = -1) }
    assertFailsWith<IllegalArgumentException> { AnsiDiffEmitter(originRow = -1) }
  }

  @Test
  fun emitFull_emptyGrid_returnsEmptyString() {
    val emitter = AnsiDiffEmitter()
    assertThat(emitter.emitFull(CellGrid(0, 0).snapshot())).isEmpty()
    assertThat(emitter.emitFull(CellGrid(0, 3).snapshot())).isEmpty()
    assertThat(emitter.emitFull(CellGrid(3, 0).snapshot())).isEmpty()
    assertThat(emitter.emitDiff(null, CellGrid(0, 0).snapshot())).isEmpty()
  }

  @Test
  fun emitDiff_identicalSnapshots_returnsEmptyString() {
    val grid = CellGrid(4, 2)
    val fg = TerminalColor.Rgb.of(10, 200, 30)
    grid[0, 0] = Cell("A", fg = fg, attrs = CellAttrs(bold = true))
    grid[2, 1] = Cell("中", fg = fg, displayWidth = 2)
    val snap1 = grid.snapshot()
    val snap2 = grid.snapshot()

    assertThat(AnsiDiffEmitter().emitDiff(snap1, snap2)).isEmpty()
    assertThat(AnsiDiffEmitter(inlineMode = true).emitDiff(snap1, snap2)).isEmpty()
  }

  @Test
  fun emitDiff_nullOrResizedPrevious_fallsBackToFullEmit() {
    val small = CellGrid(2, 1).apply { this[0, 0] = Cell("A") }.snapshot()
    val bigger =
      CellGrid(3, 1)
        .apply {
          this[0, 0] = Cell("A")
          this[1, 0] = Cell("B")
          this[2, 0] = Cell("C")
        }
        .snapshot()
    val emitter = AnsiDiffEmitter()

    assertThat(emitter.emitDiff(null, bigger)).isEqualTo(emitter.emitFull(bigger))
    assertThat(emitter.emitDiff(small, bigger)).isEqualTo(emitter.emitFull(bigger))
  }

  @Test
  fun emitDiff_adjacentAndNonAdjacentCells_emitsMinimalCupSequences() {
    val grid = CellGrid(6, 3)
    val prev = grid.snapshot()
    grid[1, 0] = Cell("A")
    grid[2, 0] = Cell("B")
    grid[5, 0] = Cell("C")
    grid[0, 2] = Cell("D")
    val curr = grid.snapshot()

    val emitter = AnsiDiffEmitter(originCol = 10, originRow = 5)
    val output = emitter.emitDiff(prev, curr)

    // (1,0) -> CUP(6,12), (2,0) adjacent -> NO CUP, (5,0) -> CUP(6,16), (0,2) -> CUP(8,11).
    assertThat(output).isEqualTo("\u001b[6;12HAB\u001b[6;16HC\u001b[8;11HD")
  }

  @Test
  fun emitFull_maxIntOrigin_formatsCupWithoutOverflow() {
    val grid = CellGrid(2, 1)
    grid[0, 0] = Cell("X")
    grid[1, 0] = Cell("Y")
    val emitter = AnsiDiffEmitter(originCol = Int.MAX_VALUE, originRow = Int.MAX_VALUE)

    val output = emitter.emitFull(grid.snapshot())
    val expectedCoord = Int.MAX_VALUE.toLong() + 1L
    assertThat(output).isEqualTo("\u001b[$expectedCoord;${expectedCoord}HXY")
  }

  @Test
  fun emitFull_sameStyledConsecutiveCells_omitsRedundantSgrAndResetsOnceAtEnd() {
    val red = TerminalColor.Rgb.of(255, 0, 0)
    val blue = TerminalColor.Rgb.of(0, 0, 255)
    val styled = CellGrid(3, 1)
    val attrs = CellAttrs(bold = true)
    styled[0, 0] = Cell("A", fg = red, bg = blue, attrs = attrs)
    styled[1, 0] = Cell("B", fg = red, bg = blue, attrs = attrs)
    styled[2, 0] = Cell("C", fg = red, bg = blue, attrs = attrs)

    val output = AnsiDiffEmitter().emitFull(styled.snapshot())
    assertThat(output).isEqualTo("\u001b[1;1H\u001b[1;38;2;255;0;0;48;2;0;0;255mABC\u001b[0m")

    // Negative control: default-styled cells emit zero SGR sequences and no trailing reset.
    val plain = CellGrid(2, 1)
    plain[0, 0] = Cell("O")
    plain[1, 0] = Cell("K")
    val plainOutput = AnsiDiffEmitter().emitFull(plain.snapshot())
    assertThat(plainOutput).isEqualTo("\u001b[1;1HOK")
    assertThat(plainOutput).doesNotContain("\u001b[0m")
  }

  @Test
  fun emitFull_boldAndDimTransitions_handlesSgr22Coupling() {
    val grid = CellGrid(7, 1)
    grid[0, 0] = Cell("A", attrs = CellAttrs(bold = true, dim = true))
    grid[1, 0] = Cell("B", attrs = CellAttrs(bold = false, dim = true))
    grid[2, 0] = Cell("C", attrs = CellAttrs(bold = true, dim = false))
    grid[3, 0] = Cell("D", attrs = CellAttrs(bold = true, dim = true))
    grid[4, 0] = Cell("E", attrs = CellAttrs(bold = true, dim = false))
    grid[5, 0] = Cell("F", attrs = CellAttrs(italic = true))
    grid[6, 0] = Cell("G")

    val output = AnsiDiffEmitter().emitFull(grid.snapshot())
    assertThat(output)
      .isEqualTo(
        "\u001b[1;1H\u001b[1;2mA\u001b[22;2mB\u001b[22;1mC" +
          "\u001b[2mD\u001b[22;1mE\u001b[22;3mF\u001b[0mG",
      )

    val screen = VirtualVt100Screen(7, 1)
    screen.feed(output)
    assertThat(screen[0, 0].bold to screen[0, 0].dim).isEqualTo(true to true)
    assertThat(screen[1, 0].bold to screen[1, 0].dim).isEqualTo(false to true)
    assertThat(screen[2, 0].bold to screen[2, 0].dim).isEqualTo(true to false)
    assertThat(screen[3, 0].bold to screen[3, 0].dim).isEqualTo(true to true)
    assertThat(screen[4, 0].bold to screen[4, 0].dim).isEqualTo(true to false)
    assertThat(screen[5, 0].bold to screen[5, 0].dim).isEqualTo(false to false)
    assertThat(screen[5, 0].italic).isTrue()
    assertThat(screen[6, 0].italic).isFalse()
  }

  @Test
  fun emitFull_underlineStyles_respectsExtendedUnderlinesFlag() {
    val grid = CellGrid(7, 1)
    grid[0, 0] = Cell("1", attrs = CellAttrs(underlineStyle = UnderlineStyle.SINGLE))
    grid[1, 0] = Cell("2", attrs = CellAttrs(underlineStyle = UnderlineStyle.DOUBLE))
    grid[2, 0] = Cell("3", attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY))
    grid[3, 0] = Cell("4", attrs = CellAttrs(underlineStyle = UnderlineStyle.DOTTED))
    grid[4, 0] = Cell("5", attrs = CellAttrs(underlineStyle = UnderlineStyle.DASHED))
    grid[5, 0] = Cell("6", attrs = CellAttrs(bold = true, underlineStyle = UnderlineStyle.NONE))
    grid[6, 0] = Cell("7")

    val extendedOutput = AnsiDiffEmitter(extendedUnderlines = true).emitFull(grid.snapshot())
    assertThat(extendedOutput)
      .isEqualTo(
        "\u001b[1;1H\u001b[4m1\u001b[4:2m2\u001b[4:3m3" +
          "\u001b[4:4m4\u001b[4:5m5\u001b[1;24m6\u001b[0m7",
      )

    // With extendedUnderlines = false, DOUBLE/CURLY/DOTTED/DASHED collapse to SINGLE with zero
    // redundant SGR sequences across consecutive underlined cells.
    val degradedOutput = AnsiDiffEmitter(extendedUnderlines = false).emitFull(grid.snapshot())
    assertThat(degradedOutput).isEqualTo("\u001b[1;1H\u001b[4m12345\u001b[1;24m6\u001b[0m7")
  }

  @Test
  fun emitFull_reverseAndStrikethroughAndResetShortcut_combinesParamsAndResetsConcisely() {
    val grid = CellGrid(3, 1)
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(10, 20, 30),
        bg = TerminalColor.Rgb.of(40, 50, 60),
        attrs =
          CellAttrs(
            bold = true,
            italic = true,
            reverse = true,
            strikethrough = true,
            underlineStyle = UnderlineStyle.SINGLE,
          ),
      )
    grid[1, 0] = Cell("B", attrs = CellAttrs(reverse = false, strikethrough = false, bold = true))
    grid[2, 0] = Cell("C")

    val output = AnsiDiffEmitter().emitFull(grid.snapshot())
    assertThat(output)
      .isEqualTo(
        "\u001b[1;1H\u001b[1;3;4;7;9;38;2;10;20;30;48;2;40;50;60mA" +
          "\u001b[23;24;27;29;39;49mB\u001b[0mC",
      )
  }

  @Test
  fun emitDiff_wideCharactersAndOverwrites_skipsContinuationAndPreservesAlignment() {
    val grid = CellGrid(5, 1)
    grid[0, 0] = Cell("中", displayWidth = 2)
    grid[2, 0] = Cell("A")
    grid[3, 0] = Cell("B")
    grid[4, 0] = Cell("C")
    val snap1 = grid.snapshot()

    val emitter = AnsiDiffEmitter()
    val full = emitter.emitFull(snap1)
    // Wide char advances cursor from 0 to 2, so "A" needs zero CUP!
    assertThat(full).isEqualTo("\u001b[1;1H中ABC")

    val screen = VirtualVt100Screen(5, 1)
    screen.feed(full)
    assertThat(screen[0, 0].grapheme).isEqualTo("中")
    assertThat(screen[1, 0].isContinuation).isTrue()
    assertThat(screen[2, 0].grapheme).isEqualTo("A")

    // Replace wide char with another wide char and change adjacent narrow cell.
    grid[0, 0] = Cell("文", bg = TerminalColor.Rgb.of(0, 64, 128), displayWidth = 2)
    grid[2, 0] = Cell("X")
    val snap2 = grid.snapshot()
    val diff1 = emitter.emitDiff(snap1, snap2)
    assertThat(diff1).isEqualTo("\u001b[1;1H\u001b[48;2;0;64;128m文\u001b[0mX")
    screen.feed(diff1)
    assertThat(screen[0, 0].grapheme).isEqualTo("文")
    assertThat(screen[1, 0].isContinuation).isTrue()
    assertThat(screen[2, 0].grapheme).isEqualTo("X")

    // Overwriting second half of wide char clears leader to space and writes narrow char.
    grid[1, 0] = Cell("Y")
    val snap3 = grid.snapshot()
    val diff2 = emitter.emitDiff(snap2, snap3)
    assertThat(diff2).isEqualTo("\u001b[1;1H Y")
    screen.feed(diff2)
    assertThat(screen[0, 0].grapheme).isEqualTo(" ")
    assertThat(screen[0, 0].isContinuation).isFalse()
    assertThat(screen[1, 0].grapheme).isEqualTo("Y")
    assertThat(screen[2, 0].grapheme).isEqualTo("X")

    // Narrow -> wide overwrite, then overwriting first half clears trailing continuation to space.
    grid[0, 0] = Cell("中", displayWidth = 2)
    val snap4 = grid.snapshot()
    val diff3 = emitter.emitDiff(snap3, snap4)
    assertThat(diff3).isEqualTo("\u001b[1;1H中")
    screen.feed(diff3)
    assertThat(screen[0, 0].grapheme).isEqualTo("中")
    assertThat(screen[1, 0].isContinuation).isTrue()

    grid[0, 0] = Cell("Z")
    val snap5 = grid.snapshot()
    val diff4 = emitter.emitDiff(snap4, snap5)
    assertThat(diff4).isEqualTo("\u001b[1;1HZ ")
    screen.feed(diff4)
    assertThat(screen[0, 0].grapheme).isEqualTo("Z")
    assertThat(screen[0, 0].isContinuation).isFalse()
    assertThat(screen[1, 0].grapheme).isEqualTo(" ")
    assertThat(screen[1, 0].isContinuation).isFalse()
    assertThat(screen[2, 0].grapheme).isEqualTo("X")
  }
}
