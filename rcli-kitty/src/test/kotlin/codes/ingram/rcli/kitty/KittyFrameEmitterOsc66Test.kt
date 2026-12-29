package codes.ingram.rcli.kitty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class KittyFrameEmitterOsc66Test {
  @Test
  fun emitDiff_clobberedNonEmptyCellInFootprint_reemitsClobberedCell() {
    val grid1 =
      CellGrid(4, 3).apply {
        this[0, 0] = Cell("A", textScale = TextScale(2.0f))
        this[1, 1] = Cell("X")
      }
    val grid2 =
      CellGrid(4, 3).apply {
        this[0, 0] = Cell("B", textScale = TextScale(2.0f))
        this[1, 1] = Cell("X")
      }
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    val oscIndex = diff.indexOf("\u001b]66;s=2;B\u001b\\")
    val clobberedIndex = diff.indexOf("\u001b[2;2HX")
    assertThat(oscIndex).isAtLeast(0)
    assertThat(clobberedIndex).isGreaterThan(oscIndex)
  }

  @Test
  fun emitDiff_shrinkingScaleThreeToTwo_clearsExposedRing() {
    val grid1 = CellGrid(4, 4).apply { this[0, 0] = Cell("M", textScale = TextScale(3.0f)) }
    val grid2 = CellGrid(4, 4).apply { this[0, 0] = Cell("M", textScale = TextScale(2.0f)) }
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    assertThat(diff).contains("\u001b]66;s=2;M\u001b\\")
    // Outer ring at col 2 (rows 0..2) and row 2 (cols 0..2) must be cleared with spaces.
    assertThat(diff).contains("\u001b[1;3H ")
    assertThat(diff).contains("\u001b[2;3H ")
    assertThat(diff).contains("\u001b[3;1H   ")
    // Inner footprint cells [0..2)x[0..2) other than (0, 0) must NOT be overwritten.
    assertThat(diff).doesNotContain("\u001b[1;2H ")
    assertThat(diff).doesNotContain("\u001b[2;1H ")
    assertThat(diff).doesNotContain("\u001b[2;2H ")
  }

  @Test
  fun emitDiff_footprintNonEmptyCellCleared_reemitsScaledAnchor() {
    val grid1 =
      CellGrid(4, 3).apply {
        this[0, 0] = Cell("A", textScale = TextScale(2.0f))
        this[1, 1] = Cell("X")
      }
    val grid2 =
      CellGrid(4, 3).apply {
        this[0, 0] = Cell("A", textScale = TextScale(2.0f))
      }
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    assertThat(diff).contains("\u001b]66;s=2;A\u001b\\")
    assertThat(diff).doesNotContain("\u001b[2;2H ")
  }

  @Test
  fun emitFull_wideScaledGlyph_emitsExplicitWidthParamAndSkipsContinuation() {
    val grid =
      CellGrid(6, 3).apply {
        this[0, 0] = Cell("漢", displayWidth = 2, textScale = TextScale(2.0f))
        this[4, 0] = Cell("Z")
      }
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    val out = emitter.emitFull(TerminalFrame(grid.snapshot()))

    assertThat(out).contains("\u001b]66;s=2:w=2;漢\u001b\\")
    assertThat(out).contains("\u001b[1;5HZ")
    // Footprint [0..4)x[0..2) must not be overwritten with spaces.
    assertThat(out).doesNotContain("\u001b[1;2H ")
    assertThat(out).doesNotContain("\u001b[1;3H ")
    assertThat(out).doesNotContain("\u001b[2;1H ")
  }

  @Test
  fun emitFull_scaledGlyphOverflowsRightOrBottomEdge_downgradesToNormal() {
    val grid =
      CellGrid(4, 3).apply {
        // Right edge: col=3, scale=2 -> 3 + 2 > 4 -> downgraded
        this[3, 0] = Cell("R", textScale = TextScale(2.0f))
        // Bottom edge: row=2, scale=2 -> 2 + 2 > 3 -> downgraded
        this[0, 2] = Cell("B", textScale = TextScale(2.0f))
        // Wide glyph at col=1, scale=2 -> 1 + 2*2 = 5 > 4 -> downgraded
        this[1, 0] = Cell("漢", displayWidth = 2, textScale = TextScale(2.0f))
      }
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    val out = emitter.emitFull(TerminalFrame(grid.snapshot()))

    assertThat(out).doesNotContain("\u001b]66;")
    assertThat(out).contains("R")
    assertThat(out).contains("B")
    assertThat(out).contains("漢")
  }

  @Test
  fun emitFull_fractionalTextSizingToggle_respectsAllowFractionalFlag() {
    val grid =
      CellGrid(6, 3).apply {
        this[0, 0] = Cell("S", textScale = TextScale(0.5f))
        this[2, 0] = Cell("M", textScale = TextScale(1.5f))
      }
    val snapshot = grid.snapshot()

    val fractionalOut =
      KittyFrameEmitter(
          KittyFrameEmitterConfig(
            synchronizedOutput = false,
            allowFractionalTextSizing = true,
          ),
        )
        .emitFull(TerminalFrame(snapshot))
    assertThat(fractionalOut).contains("\u001b]66;n=1:d=2;S\u001b\\")
    assertThat(fractionalOut).contains("\u001b]66;s=2:n=3:d=4;M\u001b\\")

    // Negative control: allowFractionalTextSizing = false downgrades 0.5f to plain text and rounds
    // 1.5f to integer s=2.
    val integerOnlyOut =
      KittyFrameEmitter(
          KittyFrameEmitterConfig(
            synchronizedOutput = false,
            allowFractionalTextSizing = false,
          ),
        )
        .emitFull(TerminalFrame(snapshot))
    assertThat(integerOnlyOut).doesNotContain("n=1:d=2")
    assertThat(integerOnlyOut).doesNotContain("n=3:d=4")
    assertThat(integerOnlyOut).contains("S")
    assertThat(integerOnlyOut).contains("\u001b]66;s=2;M\u001b\\")
  }

  @Test
  fun emitFull_inlineModeWithOsc66_usesRelativeCursorWithoutCup() {
    val grid1 =
      CellGrid(4, 3).apply {
        this[0, 0] = Cell("A", textScale = TextScale(2.0f))
        this[2, 0] = Cell("1")
      }
    val grid2 =
      CellGrid(4, 3).apply {
        this[0, 0] = Cell("B", textScale = TextScale(2.0f))
        this[2, 0] = Cell("1")
      }
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter(inlineMode = true, synchronizedOutput = false)

    val fullOut = emitter.emitFull(frame1)
    assertThat(fullOut).contains("\u001b]66;s=2;A\u001b\\")
    assertThat(fullOut).doesNotContainMatch(CUP_REGEX.toPattern())

    val diffOut = emitter.emitDiff(frame1, frame2)
    assertThat(diffOut).contains("\u001b]66;s=2;B\u001b\\")
    assertThat(diffOut).doesNotContainMatch(CUP_REGEX.toPattern())
  }

  @Test
  fun emitFull_controlCharsInScaledPath_sanitizesToSpaces() {
    val grid =
      CellGrid(6, 3).apply {
        this[0, 0] = Cell("A", textScale = TextScale(2.0f))
        this[2, 0] = Cell("\u001b")
        this[3, 0] = Cell("\u0007")
        this[4, 0] = Cell("\u0085")
      }
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    val out = emitter.emitFull(TerminalFrame(grid.snapshot()))

    assertThat(out).contains("\u001b]66;s=2;A\u001b\\")
    assertThat(out).doesNotContain("\u0007")
    assertThat(out).doesNotContain("\u0085")
    // Esc at col 2 must be sanitized to space rather than injecting a stray ESC.
    assertThat(out).contains("\u001b[1;3H   ")
  }

  @Test
  fun emitFull_ansiLevelsAndDisabledExtendedUnderlinesInScaledPath_degradesSgr() {
    val styledCell =
      Cell(
        "U",
        fg = TerminalColor.Rgb.of(255, 0, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY),
        textScale = TextScale(2.0f),
      )
    val grid = CellGrid(4, 3).apply { this[0, 0] = styledCell }
    val frame = TerminalFrame(grid.snapshot())

    val ansi16Out =
      KittyFrameEmitter(
          KittyFrameEmitterConfig(
            ansiLevel = AnsiLevel.ANSI16,
            extendedUnderlines = false,
            synchronizedOutput = false,
          ),
        )
        .emitFull(frame)
    assertThat(ansi16Out).doesNotContain("38;2;")
    assertThat(ansi16Out).doesNotContain("4:3")
    assertThat(ansi16Out).contains(";4;")
    assertThat(ansi16Out).contains("\u001b]66;s=2;U\u001b\\")

    val ansi256Out =
      KittyFrameEmitter(
          KittyFrameEmitterConfig(
            ansiLevel = AnsiLevel.ANSI256,
            extendedUnderlines = true,
            synchronizedOutput = false,
          ),
        )
        .emitFull(frame)
    assertThat(ansi256Out).contains("38;5;")
    assertThat(ansi256Out).contains("4:3")
    assertThat(ansi256Out).doesNotContain("38;2;")
  }

  companion object {
    private val CUP_REGEX: Regex = Regex("\u001b\\[\\d+;\\d+H")
  }
}
