package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class StandardFrameEmitterTest {
  @Test
  fun constructor_negativeOrigin_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { StandardFrameEmitter(originCol = -1) }
    assertFailsWith<IllegalArgumentException> { StandardFrameEmitter(originRow = -1) }
  }

  @Test
  fun emitFull_emptyFrame_returnsEmptyString() {
    val emitter: TerminalFrameEmitter = StandardFrameEmitter()
    val empty0x0 = TerminalFrame(CellGrid(0, 0).snapshot(), cursor = CursorState(0, 0, true))
    val empty0x3 = TerminalFrame(CellGrid(0, 3).snapshot())
    val empty3x0 = TerminalFrame(CellGrid(3, 0).snapshot())

    assertThat(emitter.emitFull(empty0x0)).isEmpty()
    assertThat(emitter.emitFull(empty0x3)).isEmpty()
    assertThat(emitter.emitFull(empty3x0)).isEmpty()
    assertThat(emitter.emitDiff(null, empty0x0)).isEmpty()
    assertThat(emitter.emitDiff(empty0x0, empty0x0)).isEmpty()
  }

  @Test
  fun emitFull_populatedFrame_matchesAnsiDiffEmitterAndReplaysOnVirtualScreen() {
    val grid = CellGrid(5, 2)
    val fg = TerminalColor.Rgb.of(255, 80, 20)
    val bg = TerminalColor.Rgb.of(10, 20, 40)
    grid[0, 0] = Cell("A", fg = fg, bg = bg, attrs = CellAttrs(bold = true))
    grid[1, 0] = Cell("中", fg = fg, displayWidth = 2)
    grid[3, 1] = Cell("Z", attrs = CellAttrs(italic = true, underlineStyle = UnderlineStyle.CURLY))
    val frame =
      TerminalFrame(
        grid = grid.snapshot(),
        graphicsLayers = listOf(sampleLayer(id = 1, zIndex = -1)),
        cursor = CursorState(col = 4, row = 1, visible = true),
      )

    val emitter: TerminalFrameEmitter = StandardFrameEmitter()
    val output = emitter.emitFull(frame)
    val expected = AnsiDiffEmitter().emitFull(frame.grid)

    assertThat(output).isEqualTo(expected)

    val screen = VirtualVt100Screen(5, 2)
    screen.feed(output)
    assertThat(screen[0, 0].grapheme).isEqualTo("A")
    assertThat(screen[0, 0].fg).isEqualTo(QuantizedColor.TrueColor(255, 80, 20))
    assertThat(screen[0, 0].bg).isEqualTo(QuantizedColor.TrueColor(10, 20, 40))
    assertThat(screen[0, 0].bold).isTrue()
    assertThat(screen[1, 0].grapheme).isEqualTo("中")
    assertThat(screen[2, 0].isContinuation).isTrue()
    assertThat(screen[3, 1].grapheme).isEqualTo("Z")
    assertThat(screen[3, 1].italic).isTrue()
    assertThat(screen[3, 1].underline).isEqualTo(UnderlineStyle.CURLY)
  }

  @Test
  fun emitDiff_nullOrResizedPreviousFrame_fallsBackToEmitFull() {
    val small = TerminalFrame(CellGrid(2, 1).apply { this[0, 0] = Cell("A") }.snapshot())
    val bigger =
      TerminalFrame(
        CellGrid(3, 2)
          .apply {
            this[0, 0] = Cell("A")
            this[1, 0] = Cell("B")
            this[2, 1] = Cell("C")
          }
          .snapshot(),
      )
    val emitter: TerminalFrameEmitter = StandardFrameEmitter()

    assertThat(emitter.emitDiff(null, bigger)).isEqualTo(emitter.emitFull(bigger))
    assertThat(emitter.emitDiff(small, bigger)).isEqualTo(emitter.emitFull(bigger))
    assertThat(emitter.emitDiff(bigger, small)).isEqualTo(emitter.emitFull(small))
  }

  @Test
  fun emitDiff_identicalGridWithChangedGraphicsLayersAndCursor_returnsEmptyString() {
    val grid = CellGrid(4, 2)
    grid[0, 0] = Cell("H", fg = TerminalColor.Rgb.of(0, 200, 120))
    grid[1, 0] = Cell("i")
    val snap = grid.snapshot()

    val frame0 = TerminalFrame(grid = snap, graphicsLayers = emptyList(), cursor = null)
    val frame1 =
      TerminalFrame(
        grid = snap,
        graphicsLayers = listOf(sampleLayer(id = 1, zIndex = -1), sampleLayer(id = 2, zIndex = 1)),
        cursor = CursorState(col = 3, row = 1, visible = true),
      )
    val frame2 =
      TerminalFrame(
        grid = snap,
        graphicsLayers = listOf(sampleLayer(id = 2, zIndex = 0, byteFill = 99)),
        cursor = CursorState(col = 0, row = 0, visible = false),
      )

    val absoluteEmitter = StandardFrameEmitter()
    val inlineEmitter = StandardFrameEmitter(inlineMode = true)
    assertThat(absoluteEmitter.emitDiff(frame0, frame1)).isEmpty()
    assertThat(absoluteEmitter.emitDiff(frame1, frame2)).isEmpty()
    assertThat(inlineEmitter.emitDiff(frame0, frame1)).isEmpty()
    assertThat(inlineEmitter.emitDiff(frame1, frame2)).isEmpty()

    // Positive control: mutating a single cell emits the minimal delta and replays cleanly.
    grid[2, 1] = Cell("!", attrs = CellAttrs(bold = true))
    val frame3 =
      TerminalFrame(
        grid = grid.snapshot(),
        graphicsLayers = frame2.graphicsLayers,
        cursor = frame2.cursor,
      )
    val diff = absoluteEmitter.emitDiff(frame2, frame3)
    assertThat(diff).isEqualTo("\u001b[2;3H\u001b[1m!\u001b[0m")

    val screen = VirtualVt100Screen(4, 2)
    screen.feed(absoluteEmitter.emitFull(frame0))
    screen.feed(diff)
    assertThat(screen[0, 0].grapheme).isEqualTo("H")
    assertThat(screen[2, 1].grapheme).isEqualTo("!")
    assertThat(screen[2, 1].bold).isTrue()
  }

  @Test
  fun emitDiff_configuredAnsiLevelOriginAndExtendedUnderlines_propagatesAllOptions() {
    val grid = CellGrid(3, 2)
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(255, 0, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.DOUBLE),
      )
    val frame0 = TerminalFrame(grid.snapshot())

    // (254,0,0) quantizes to the same ANSI-16 bucket (9), and CURLY degrades to SINGLE.
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(254, 0, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY),
      )
    val frame1 = TerminalFrame(grid.snapshot())

    // Changing to bright green crosses ANSI-16 buckets and must emit an offset delta.
    grid[0, 0] =
      Cell(
        "A",
        fg = TerminalColor.Rgb.of(0, 255, 0),
        attrs = CellAttrs(underlineStyle = UnderlineStyle.CURLY),
      )
    val frame2 = TerminalFrame(grid.snapshot())

    val rawDiff =
      AnsiDiffEmitter(
        ansiLevel = AnsiLevel.ANSI16,
        originCol = 4,
        originRow = 2,
        inlineMode = false,
        extendedUnderlines = false,
      )
    val viaPrimary = StandardFrameEmitter(rawDiff)
    val viaSecondary =
      StandardFrameEmitter(
        ansiLevel = AnsiLevel.ANSI16,
        originCol = 4,
        originRow = 2,
        inlineMode = false,
        extendedUnderlines = false,
      )

    for (emitter in listOf(viaPrimary, viaSecondary)) {
      assertThat(emitter.ansiLevel).isEqualTo(AnsiLevel.ANSI16)
      assertThat(emitter.originCol).isEqualTo(4)
      assertThat(emitter.originRow).isEqualTo(2)
      assertThat(emitter.inlineMode).isFalse()
      assertThat(emitter.extendedUnderlines).isFalse()

      assertThat(emitter.emitFull(frame0)).isEqualTo(rawDiff.emitFull(frame0.grid))
      assertThat(emitter.emitDiff(frame0, frame1)).isEmpty()

      val diff = emitter.emitDiff(frame1, frame2)
      assertThat(diff).isEqualTo("\u001b[3;5H\u001b[4;92mA\u001b[0m")

      val screen = VirtualVt100Screen(10, 6)
      screen.feed(emitter.emitFull(frame0))
      screen.feed(diff)
      assertThat(screen[4, 2].grapheme).isEqualTo("A")
      assertThat(screen[4, 2].fg).isEqualTo(QuantizedColor.Ansi16(10))
      assertThat(screen[4, 2].underline).isEqualTo(UnderlineStyle.SINGLE)
      assertThat(screen[0, 0].grapheme).isEqualTo(" ")
    }
  }

  @Test
  fun emitDiff_inlineModeMultiFrame_emitsZeroCupAndPreservesCursorParking() {
    val grid = CellGrid(5, 3)
    grid[0, 0] = Cell("O")
    grid[1, 0] = Cell("K")
    grid[4, 2] = Cell("!")
    val f0 = TerminalFrame(grid.snapshot(), cursor = CursorState(col = 1, row = 0, visible = true))

    val emitter = StandardFrameEmitter(inlineMode = true)
    assertThat(emitter.inlineMode).isTrue()
    val screen = VirtualVt100Screen(5, 3)

    val out0 = emitter.emitFull(f0)
    assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(out0)).isFalse()
    screen.feed(out0)
    assertThat(screen[0, 0].grapheme).isEqualTo("O")
    assertThat(screen[1, 0].grapheme).isEqualTo("K")
    assertThat(screen[4, 2].grapheme).isEqualTo("!")
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
    assertThat(screen.pendingWrap).isFalse()

    // Update top-right and middle row; cursor metadata changes must NOT break (rows - 1, 0) park.
    grid[4, 0] = Cell("X", fg = TerminalColor.Rgb.of(0, 255, 0), attrs = CellAttrs(bold = true))
    grid[1, 1] = Cell("中", displayWidth = 2)
    val f1 =
      TerminalFrame(
        grid = grid.snapshot(),
        graphicsLayers = listOf(sampleLayer(id = 7, zIndex = 2)),
        cursor = CursorState(col = 4, row = 0, visible = false),
      )
    val out1 = emitter.emitDiff(f0, f1)
    assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(out1)).isFalse()
    screen.feed(out1)
    assertThat(screen[4, 0].grapheme).isEqualTo("X")
    assertThat(screen[4, 0].fg).isEqualTo(QuantizedColor.TrueColor(0, 255, 0))
    assertThat(screen[4, 0].bold).isTrue()
    assertThat(screen[1, 1].grapheme).isEqualTo("中")
    assertThat(screen[2, 1].isContinuation).isTrue()
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
    assertThat(screen.pendingWrap).isFalse()

    // Subsequent frame with identical grid and different cursor emits zero bytes & stays parked.
    val f2 = TerminalFrame(grid.snapshot(), cursor = CursorState(col = 0, row = 0, visible = true))
    assertThat(emitter.emitDiff(f1, f2)).isEmpty()
    assertThat(screen.cursorRow to screen.cursorCol).isEqualTo(2 to 0)
  }
}

private val ABSOLUTE_CUP_REGEX = Regex("\u001b\\[[0-9;]*H")

private fun sampleLayer(id: Int, zIndex: Int, byteFill: Byte = 42): GraphicsLayer =
  GraphicsLayer(
    id = id,
    zIndex = zIndex,
    bounds = CellRect(0, 0, 2, 1),
    pixelWidth = 2,
    pixelHeight = 2,
    contentHash = id.toLong() * 31L + byteFill.toLong(),
    rgbaPixels = ByteArray(2 * 2 * 4) { byteFill },
  )
