package codes.ingram.rcli.kitty

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.kitty.protocol.KittyGraphicsEncoder
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class KittyFrameEmitterTest {
  @Test
  fun emitFull_synchronizedOutputEnabledAndDisabled_wrapsOrOmitsBsuEsu() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("A") }
    val frame = TerminalFrame(grid.snapshot())

    val synced = KittyFrameEmitter(synchronizedOutput = true).emitFull(frame)
    assertThat(synced).startsWith(BSU)
    assertThat(synced).endsWith(ESU)
    assertThat(synced).contains("A")

    // Negative control: synchronizedOutput = false omits BSU/ESU.
    val unsynced = KittyFrameEmitter(synchronizedOutput = false).emitFull(frame)
    assertThat(unsynced).doesNotContain(BSU)
    assertThat(unsynced).doesNotContain(ESU)
    assertThat(unsynced).contains("A")
  }

  @Test
  fun emitDiff_identicalFrame_returnsEmptyWithoutBsuEsu() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("H") }
    val layer = solidLayer(id = 1, colorByte = 0x55, contentHash = 101L)
    val frame = TerminalFrame(grid.snapshot(), listOf(layer), CursorState(1, 0, visible = true))
    val emitter = KittyFrameEmitter(synchronizedOutput = true)

    assertThat(emitter.emitFull(frame)).isNotEmpty()
    assertThat(emitter.emitDiff(frame, frame)).isEmpty()
  }

  @Test
  fun emitDiff_changedGraphicsOnly_emitsGraphicsDiffWrappedInSync() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("@") }
    val snapshot = grid.snapshot()
    val frame1 =
      TerminalFrame(snapshot, listOf(solidLayer(id = 1, colorByte = 10, contentHash = 1L)))
    val frame2 =
      TerminalFrame(snapshot, listOf(solidLayer(id = 1, colorByte = 20, contentHash = 2L)))
    val emitter = KittyFrameEmitter(synchronizedOutput = true)

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    assertThat(diff).startsWith(BSU)
    assertThat(diff).endsWith(ESU)
    assertThat(diff).contains("\u001b_Ga=d,d=i")
    assertThat(diff).contains("\u001b_Ga=T,f=32")
    assertThat(diff).doesNotContain("@")
  }

  @Test
  fun emitDiff_changedGridOnly_emitsCellDiffWithoutRetransmittingGraphics() {
    val layer = solidLayer(id = 1, colorByte = 42, contentHash = 42L)
    val grid1 = CellGrid(4, 2).apply { this[0, 0] = Cell("A") }
    val grid2 = CellGrid(4, 2).apply { this[0, 0] = Cell("B") }
    val frame1 = TerminalFrame(grid1.snapshot(), listOf(layer))
    val frame2 = TerminalFrame(grid2.snapshot(), listOf(layer))
    val emitter = KittyFrameEmitter()

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    assertThat(diff).startsWith(BSU)
    assertThat(diff).endsWith(ESU)
    assertThat(diff).contains("B")
    assertThat(diff).doesNotContain("\u001b_G")
  }

  @Test
  fun emitDiff_nullPreviousOrResizedGrid_fallsBackToEmitFull() {
    val grid1 = CellGrid(3, 2).apply { this[0, 0] = Cell("X") }
    val grid2 = CellGrid(4, 2).apply { this[0, 0] = Cell("X") }
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter()

    val fromNull = emitter.emitDiff(null, frame1)
    assertThat(fromNull).contains("\u001b_Ga=d,d=a")
    assertThat(fromNull).contains("X")

    val fromResize = emitter.emitDiff(frame1, frame2)
    assertThat(fromResize).contains("\u001b_Ga=d,d=a")
    assertThat(fromResize).contains("X")
  }

  @Test
  fun emitFull_osc66IntegerAndFractionalScale_skipsFootprintEmptyCells() {
    val grid = CellGrid(6, 3)
    grid[0, 0] = Cell("A", textScale = TextScale(2.0f))
    grid[2, 0] = Cell("B", textScale = TextScale(1.5f))
    grid[4, 0] = Cell("Z")

    val emitter = KittyFrameEmitter(synchronizedOutput = false)
    val out = emitter.emitFull(TerminalFrame(grid.snapshot()))

    assertThat(out).contains("\u001b]66;s=2;A\u001b\\")
    assertThat(out).contains("\u001b]66;s=2:n=3:d=4;B\u001b\\")
    assertThat(out).contains("Z")
    // Covered empty cells inside A's [0..2)x[0..2) and B's [2..4)x[0..2) footprints must not be
    // explicitly addressed with CUP + space (which would overwrite the scaled glyph in Kitty).
    assertThat(out).doesNotContain("\u001b[1;2H ")
    assertThat(out).doesNotContain("\u001b[2;1H ")
    assertThat(out).doesNotContain("\u001b[2;2H ")
    assertThat(out).doesNotContain("\u001b[1;4H ")
    assertThat(out).doesNotContain("\u001b[2;3H ")
    assertThat(out).doesNotContain("\u001b[2;4H ")
  }

  @Test
  fun emitDiff_scaledGlyphRemoved_clearsPreviouslyCoveredFootprintCells() {
    val grid1 = CellGrid(4, 3).apply { this[0, 0] = Cell("A", textScale = TextScale(2.0f)) }
    val grid2 = CellGrid(4, 3)
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    // Both row 1 (cols 1..2) and row 2 (cols 1..2) must be cleared with spaces.
    assertThat(diff).contains("\u001b[1;1H  ")
    assertThat(diff).contains("\u001b[2;1H  ")
    assertThat(diff).doesNotContain("\u001b]66;")
  }

  @Test
  fun emitFull_variableTextSizingDisabled_omitsOsc66Sequences() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("H", textScale = TextScale(2.0f)) }
    val emitter = KittyFrameEmitter(variableTextSizing = false, synchronizedOutput = false)

    val out = emitter.emitFull(TerminalFrame(grid.snapshot()))

    assertThat(out).doesNotContain("\u001b]66;")
    assertThat(out).contains("H")
  }

  @Test
  fun emitDiff_fullscreenCursorVisibilityAndRestore_emitsCursorLast() {
    val layer = solidLayer(id = 1, colorByte = 0x77, contentHash = 77L)
    val grid = CellGrid(6, 4).apply { this[0, 0] = Cell("K") }
    val visibleFrame =
      TerminalFrame(grid.snapshot(), listOf(layer), CursorState(col = 3, row = 2, visible = true))
    val hiddenFrame =
      TerminalFrame(grid.snapshot(), listOf(layer), CursorState(col = 3, row = 2, visible = false))
    val nullCursorFrame = TerminalFrame(grid.snapshot(), listOf(layer), cursor = null)

    val emitter = KittyFrameEmitter(originCol = 2, originRow = 1, synchronizedOutput = false)
    val fullOut = emitter.emitFull(visibleFrame)
    val expectedCupAndShow = "\u001b[4;6H\u001b[?25h"
    assertThat(fullOut).endsWith(expectedCupAndShow)
    assertThat(fullOut.indexOf("\u001b_G")).isLessThan(fullOut.lastIndexOf(expectedCupAndShow))

    val hideDiff = emitter.emitDiff(visibleFrame, hiddenFrame)
    assertThat(hideDiff).isEqualTo("\u001b[?25l")

    val restoreDiff = emitter.emitDiff(hiddenFrame, nullCursorFrame)
    assertThat(restoreDiff).isEqualTo("\u001b[?25h")

    // Negative control: transitioning null -> null emits nothing.
    assertThat(emitter.emitDiff(nullCursorFrame, nullCursorFrame)).isEmpty()
  }

  @Test
  fun emitFull_inlineModeWithGraphics_wrapsGraphicsInDecscDecrcAfterCells() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("I") }
    val layer = solidLayer(id = 1, colorByte = 0x33, contentHash = 33L)
    val frame = TerminalFrame(grid.snapshot(), listOf(layer), CursorState(1, 0, visible = true))
    val emitter = KittyFrameEmitter(inlineMode = true, synchronizedOutput = false)

    val out = emitter.emitFull(frame)

    val decscIndex = out.indexOf("\u001b7")
    val decrcIndex = out.indexOf("\u001b8")
    assertThat(decscIndex).isGreaterThan(out.indexOf("I"))
    assertThat(decrcIndex).isGreaterThan(decscIndex)
    assertThat(out.substring(decscIndex, decrcIndex)).contains("\u001b_G")
    // Inline mode does not emit explicit cursor show/hide that would break parked kinematics.
    assertThat(out).doesNotContain("\u001b[?25")
  }

  @Test
  fun reset_afterFullFrame_emitsCleanupAndInvalidatesGraphicsCache() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("R") }
    val layer = solidLayer(id = 1, colorByte = 0x99, contentHash = 99L)
    val frame = TerminalFrame(grid.snapshot(), listOf(layer))
    val encoder = KittyGraphicsEncoder(compress = false)
    val emitter = KittyFrameEmitter(synchronizedOutput = false, graphicsEncoder = encoder)

    emitter.emitFull(frame)
    assertThat(encoder.cachedImageCount).isEqualTo(1)

    val cleanup = emitter.reset()
    assertThat(cleanup).contains("\u001b_Ga=d,d=A")
    assertThat(encoder.cachedImageCount).isEqualTo(0)

    // After reset, emitDiff with the same frame must re-transmit the graphics layer.
    val diff = emitter.emitDiff(frame, frame)
    assertThat(diff).contains("\u001b_Ga=T,f=32")
  }

  @Test
  fun constructor_negativeOrigin_throwsIllegalArgument() {
    assertThrows(IllegalArgumentException::class.java) { KittyFrameEmitter(originCol = -1) }
    assertThrows(IllegalArgumentException::class.java) { KittyFrameEmitter(originRow = -1) }
    assertThrows(IllegalArgumentException::class.java) {
      KittyFrameEmitterConfig(originCol = -2, originRow = 0)
    }
    assertThrows(IllegalArgumentException::class.java) {
      KittyFrameEmitterConfig(originCol = 0, originRow = -3)
    }
  }

  @Test
  fun emitDiff_scaledGlyphColorChanged_reemitsOsc66WithUpdatedSgr() {
    val grid1 =
      CellGrid(4, 2).apply {
        this[0, 0] = Cell("A", fg = TerminalColor.Rgb.of(255, 0, 0), textScale = TextScale(2.0f))
      }
    val grid2 =
      CellGrid(4, 2).apply {
        this[0, 0] = Cell("A", fg = TerminalColor.Rgb.of(0, 255, 0), textScale = TextScale(2.0f))
      }
    val frame1 = TerminalFrame(grid1.snapshot())
    val frame2 = TerminalFrame(grid2.snapshot())
    val emitter = KittyFrameEmitter(synchronizedOutput = false)

    emitter.emitFull(frame1)
    val diff = emitter.emitDiff(frame1, frame2)

    assertThat(diff).contains("38;2;0;255;0")
    assertThat(diff).contains("\u001b]66;s=2;A\u001b\\")
  }

  private fun solidLayer(id: Int, colorByte: Int, contentHash: Long): GraphicsLayer {
    val pixels = ByteArray(4 * 4 * 4) { colorByte.toByte() }
    return GraphicsLayer(
      id = id,
      zIndex = -1,
      bounds = CellRect(0, 0, 2, 1),
      pixelWidth = 4,
      pixelHeight = 4,
      contentHash = contentHash,
      rgbaPixels = pixels,
    )
  }

  companion object {
    private const val BSU: String = "\u001b[?2026h"
    private const val ESU: String = "\u001b[?2026l"
  }
}
