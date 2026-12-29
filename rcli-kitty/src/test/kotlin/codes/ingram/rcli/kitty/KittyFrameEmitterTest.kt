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
  fun emitFull_inlineModeWithGraphics_usesRelativePositioningWithoutCupOrGlobalDelete() {
    val grid = CellGrid(6, 3).apply { this[0, 0] = Cell("I") }
    val layer1 = solidLayer(id = 1, colorByte = 0x33, contentHash = 33L, left = 2, top = 0)
    val layer2 = solidLayer(id = 1, colorByte = 0x44, contentHash = 44L, left = 1, top = 1)
    val frame1 = TerminalFrame(grid.snapshot(), listOf(layer1), CursorState(1, 0, visible = true))
    val frame2 = TerminalFrame(grid.snapshot(), listOf(layer2), CursorState(1, 0, visible = true))
    val emitter = KittyFrameEmitter(originCol = 1, inlineMode = true, synchronizedOutput = false)

    val fullOut = emitter.emitFull(frame1)
    val decscIndex = fullOut.indexOf("\u001b7")
    val decrcIndex = fullOut.lastIndexOf("\u001b8")
    assertThat(decscIndex).isGreaterThan(fullOut.indexOf("I"))
    assertThat(decrcIndex).isGreaterThan(decscIndex)
    val gfxBlock = fullOut.substring(decscIndex, decrcIndex + 2)
    assertThat(gfxBlock).contains("\u001b_G")
    // Row 0 of 3-row grid -> move up 2 from parked row 2, CR, move right (originCol=1 + left=2 = 3)
    assertThat(gfxBlock).contains("\u001b8\u001b[2A\r\u001b[3C\u001b_G")
    assertThat(fullOut).doesNotContainMatch(CUP_REGEX.toPattern())
    assertThat(fullOut).doesNotContain("a=d,d=a")
    assertThat(fullOut).doesNotContain("\u001b[?25")

    // Diff replacing layer1 -> layer2 deletes tracked placement (d=i) and positions relatively.
    val diffOut = emitter.emitDiff(frame1, frame2)
    assertThat(diffOut).contains("a=d,d=i")
    assertThat(diffOut).contains("\u001b8\u001b[1A\r\u001b[2C\u001b_G")
    assertThat(diffOut).doesNotContainMatch(CUP_REGEX.toPattern())
    assertThat(diffOut).doesNotContain("a=d,d=a")
  }

  @Test
  fun emitFull_inlineEmptyGridAndTrackedCleanup_omitsGlobalDeleteAndCup() {
    val emptyFrame = TerminalFrame(CellGrid(0, 0).snapshot())
    val freshEmitter = KittyFrameEmitter(inlineMode = true, synchronizedOutput = false)
    assertThat(freshEmitter.emitFull(emptyFrame)).isEmpty()

    // With an active placement, emitting a 0x0 inline grid deletes only the tracked placement.
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("A") }
    val layer = solidLayer(id = 1, colorByte = 0x11, contentHash = 11L)
    freshEmitter.emitFull(TerminalFrame(grid.snapshot(), listOf(layer)))

    val cleanupOut = freshEmitter.emitFull(emptyFrame)
    assertThat(cleanupOut).contains("a=d,d=i")
    assertThat(cleanupOut).doesNotContain("a=d,d=a")
    assertThat(cleanupOut).doesNotContainMatch(CUP_REGEX.toPattern())
  }

  @Test
  fun emitDiff_freshEmitterDivergedPreviousGraphics_resyncsAndClearsPrevious() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("A") }
    val snapshot = grid.snapshot()
    val prevWithLayer =
      TerminalFrame(snapshot, listOf(solidLayer(id = 1, colorByte = 0x22, contentHash = 22L)))
    val currEmpty = TerminalFrame(snapshot, emptyList())

    val freshEmitter = KittyFrameEmitter(synchronizedOutput = false)
    val resync = freshEmitter.emitDiff(prevWithLayer, currEmpty)
    assertThat(resync).contains("\u001b_Ga=d,d=a")

    // Negative control: fresh emitter with empty previous and empty current emits nothing.
    val cleanEmitter = KittyFrameEmitter(synchronizedOutput = false)
    assertThat(cleanEmitter.emitDiff(currEmpty, currEmpty)).isEmpty()
  }

  @Test
  fun emitFull_originOffset_propagatesIntoGraphicsCupCoordinates() {
    val grid = CellGrid(6, 4).apply { this[0, 0] = Cell("O") }
    val layer = solidLayer(id = 1, colorByte = 0x55, contentHash = 55L, left = 2, top = 1)
    val frame = TerminalFrame(grid.snapshot(), listOf(layer))
    val emitter = KittyFrameEmitter(originCol = 4, originRow = 3, synchronizedOutput = false)

    val out = emitter.emitFull(frame)
    // row1 = originRow(3) + top(1) + 1 = 5; col1 = originCol(4) + left(2) + 1 = 7
    assertThat(out).contains("\u001b[5;7H\u001b_Ga=T,f=32")
  }

  @Test
  fun emitFull_outOfBoundsCursorAndZeroGrid_clampsAndGuardsCup() {
    val grid = CellGrid(5, 3).apply { this[0, 0] = Cell("C") }
    val emitter = KittyFrameEmitter(originCol = 1, originRow = 2, synchronizedOutput = false)

    val originOut =
      emitter.emitFull(TerminalFrame(grid.snapshot(), cursor = CursorState(0, 0, visible = true)))
    assertThat(originOut).endsWith("\u001b[3;2H\u001b[?25h")

    val overOut =
      emitter.emitFull(TerminalFrame(grid.snapshot(), cursor = CursorState(99, 99, visible = true)))
    assertThat(overOut).endsWith("\u001b[5;6H\u001b[?25h")

    // 0x0 grid with visible cursor must never emit CUP(1, 1).
    val zeroFrame =
      TerminalFrame(CellGrid(0, 0).snapshot(), cursor = CursorState(0, 0, visible = true))
    val zeroOut = emitter.emitFull(zeroFrame)
    assertThat(zeroOut).doesNotContainMatch(CUP_REGEX.toPattern())
    assertThat(zeroOut).doesNotContain("\u001b[?25")

    // If cursor was hidden before a 0x0 grid, emitFull restores CURSOR_SHOW without CUP.
    emitter.emitFull(TerminalFrame(grid.snapshot(), cursor = CursorState(0, 0, visible = false)))
    val restoreOnZero = emitter.emitFull(zeroFrame)
    assertThat(restoreOnZero).doesNotContainMatch(CUP_REGEX.toPattern())
    assertThat(restoreOnZero).endsWith("\u001b[?25h")
  }

  @Test
  fun emitDiff_hiddenCursorMoveAndResizeToNull_suppressesMoveAndRestoresShow() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("H") }
    val hidden1 = TerminalFrame(grid.snapshot(), cursor = CursorState(0, 0, visible = false))
    val hidden2 = TerminalFrame(grid.snapshot(), cursor = CursorState(3, 1, visible = false))
    val resizedNull = TerminalFrame(CellGrid(6, 3).snapshot(), cursor = null)
    val emitter = KittyFrameEmitter(synchronizedOutput = true)

    val fullOut = emitter.emitFull(hidden1)
    assertThat(fullOut).contains("\u001b[?25l")

    // Moving a hidden cursor without body changes must return "" (no spurious BSU + HIDE + ESU).
    assertThat(emitter.emitDiff(hidden1, hidden2)).isEmpty()

    // Resizing to a frame with cursor == null must restore CURSOR_SHOW via emitFull fallback.
    val resizeOut = emitter.emitDiff(hidden2, resizedNull)
    assertThat(resizeOut).contains("\u001b[?25h")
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

  @Test
  fun emitDiff_afterFullWithEmptyPrevious_retransmitsCurrentGraphicsLayers() {
    val grid = CellGrid(6, 3).apply { this[0, 0] = Cell("G") }
    val snapshot = grid.snapshot()
    val layer = solidLayer(id = 1, colorByte = 0x66, contentHash = 66L, left = 1, top = 1)
    val frameA = TerminalFrame(snapshot, listOf(layer))
    val emptyFrame = TerminalFrame(snapshot, emptyList())

    // Fullscreen: emitFull(frameA) -> emitDiff(emptyFrame, frameA) detects divergence and resyncs.
    val fullscreenEmitter = KittyFrameEmitter(synchronizedOutput = false)
    assertThat(fullscreenEmitter.emitFull(frameA)).contains("\u001b_Ga=T,f=32")
    val fullscreenResync = fullscreenEmitter.emitDiff(emptyFrame, frameA)
    assertThat(fullscreenResync).contains("\u001b_Ga=d,d=a")
    assertThat(fullscreenResync).contains("\u001b_Ga=p,i=")
    // Negative control: matching previous frame emits nothing.
    assertThat(fullscreenEmitter.emitDiff(frameA, frameA)).isEmpty()

    // Inline: emitFull(frameA) -> emitDiff(emptyFrame, frameA) resyncs with relative positioning.
    val inlineEmitter = KittyFrameEmitter(inlineMode = true, synchronizedOutput = false)
    assertThat(inlineEmitter.emitFull(frameA)).contains("\u001b_Ga=T,f=32")
    val inlineResync = inlineEmitter.emitDiff(emptyFrame, frameA)
    assertThat(inlineResync).contains("a=d,d=i")
    assertThat(inlineResync).contains("\u001b_Ga=p,i=")
    assertThat(inlineResync).doesNotContain("a=d,d=a")
    assertThat(inlineResync).doesNotContainMatch(CUP_REGEX.toPattern())
    // Negative control: fresh inline emitter with empty previous/current emits nothing.
    val freshInline = KittyFrameEmitter(inlineMode = true, synchronizedOutput = false)
    assertThat(freshInline.emitDiff(emptyFrame, emptyFrame)).isEmpty()
  }

  @Test
  fun reset_whenCursorHidden_emitsCursorShowAndClearsHiddenState() {
    val grid = CellGrid(4, 2).apply { this[0, 0] = Cell("R") }
    val hiddenFrame = TerminalFrame(grid.snapshot(), cursor = CursorState(0, 0, visible = false))
    val nullCursorFrame = TerminalFrame(grid.snapshot(), cursor = null)

    val emitter = KittyFrameEmitter(synchronizedOutput = false)
    assertThat(emitter.emitFull(hiddenFrame)).endsWith("\u001b[?25l")

    val resetOut = emitter.reset()
    assertThat(resetOut).contains("\u001b_Ga=d,d=A")
    assertThat(resetOut).endsWith("\u001b[?25h")

    // Subsequent emitFull(null) must not double-emit CURSOR_SHOW.
    val afterResetOut = emitter.emitFull(nullCursorFrame)
    assertThat(afterResetOut).doesNotContain("\u001b[?25h")

    // Negative control: reset when cursor is not hidden does not emit CURSOR_SHOW.
    val cleanResetOut = emitter.reset()
    assertThat(cleanResetOut).contains("\u001b_Ga=d,d=A")
    assertThat(cleanResetOut).doesNotContain("\u001b[?25h")
  }

  @Test
  fun emitFull_zeroSizedGridWithHiddenCursor_emitsCursorHideWithoutCup() {
    val nonEmptyGrid = CellGrid(4, 2).apply { this[0, 0] = Cell("Z") }
    val hiddenNonEmpty =
      TerminalFrame(nonEmptyGrid.snapshot(), cursor = CursorState(0, 0, visible = false))
    val zeroHidden =
      TerminalFrame(CellGrid(0, 0).snapshot(), cursor = CursorState(0, 0, visible = false))
    val zeroNull = TerminalFrame(CellGrid(0, 0).snapshot(), cursor = null)

    val emitter = KittyFrameEmitter(synchronizedOutput = false)
    val zeroHiddenOut = emitter.emitFull(zeroHidden)
    assertThat(zeroHiddenOut).contains("\u001b[?25l")
    assertThat(zeroHiddenOut).doesNotContain("\u001b[?25h")
    assertThat(zeroHiddenOut).doesNotContainMatch(CUP_REGEX.toPattern())

    // After a hidden non-empty frame, transitioning to 0x0 with visible = false keeps cursor
    // hidden.
    emitter.emitFull(hiddenNonEmpty)
    val afterHiddenOut = emitter.emitFull(zeroHidden)
    assertThat(afterHiddenOut).contains("\u001b[?25l")
    assertThat(afterHiddenOut).doesNotContain("\u001b[?25h")
    assertThat(afterHiddenOut).doesNotContainMatch(CUP_REGEX.toPattern())

    // Negative control: 0x0 with cursor == null restores CURSOR_SHOW without CUP.
    val restoreOut = emitter.emitFull(zeroNull)
    assertThat(restoreOut).contains("\u001b[?25h")
    assertThat(restoreOut).doesNotContain("\u001b[?25l")
    assertThat(restoreOut).doesNotContainMatch(CUP_REGEX.toPattern())
  }

  private fun solidLayer(
    id: Int,
    colorByte: Int,
    contentHash: Long,
    left: Int = 0,
    top: Int = 0,
  ): GraphicsLayer {
    val pixels = ByteArray(4 * 4 * 4) { colorByte.toByte() }
    return GraphicsLayer(
      id = id,
      zIndex = -1,
      bounds = CellRect(left, top, left + 2, top + 1),
      pixelWidth = 4,
      pixelHeight = 4,
      contentHash = contentHash,
      rgbaPixels = pixels,
    )
  }

  companion object {
    private const val BSU: String = "\u001b[?2026h"
    private const val ESU: String = "\u001b[?2026l"
    private val CUP_REGEX: Regex = Regex("\u001b\\[\\d+;\\d+H")
  }
}
