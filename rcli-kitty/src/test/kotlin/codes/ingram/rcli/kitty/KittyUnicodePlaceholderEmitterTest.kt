package codes.ingram.rcli.kitty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.kitty.protocol.KittyGraphicsEncoder
import codes.ingram.rcli.kitty.protocol.KittyUnicodePlaceholders
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class KittyUnicodePlaceholderEmitterTest {
  private val placeholderChar: String =
    String(Character.toChars(KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT))

  private fun solidLayer(
    id: Int,
    bounds: CellRect,
    zIndex: Int = 0,
    hash: Long = 1L,
    pixelWidth: Int = 2,
    pixelHeight: Int = 2,
  ): GraphicsLayer =
    GraphicsLayer(
      id = id,
      zIndex = zIndex,
      bounds = bounds,
      pixelWidth = pixelWidth,
      pixelHeight = pixelHeight,
      rgbaPixels = ByteArray(pixelWidth * pixelHeight * 4) { (hash.toInt() and 0xFF).toByte() },
      contentHash = hash,
    )

  @Test
  fun emitFull_useUnicodePlaceholdersEnabled_emitsVirtualApcAndPlaceholderCells() {
    val grid = CellGrid(6, 3)
    grid[1, 1] = Cell(grapheme = "T")
    val bgLayer = solidLayer(id = 1, bounds = CellRect(0, 0, 3, 2), zIndex = -1, hash = 10L)
    val frame = TerminalFrame(grid.snapshot(), listOf(bgLayer))

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = true),
      )
    val wire = emitter.emitFull(frame)

    assertThat(wire).contains("\u001b_Ga=T,U=1,")
    assertThat(wire).doesNotContain(",C=1")
    assertThat(wire).contains(placeholderChar)
    assertThat(wire).contains("T")
    assertThat(wire).contains("\u001b[2;1H")
    assertThat(wire).contains("\u001b[2;3H")
  }

  @Test
  fun emitFull_useUnicodePlaceholdersDisabled_emitsDirectC1AndNoPlaceholders() {
    val grid = CellGrid(4, 2)
    val layer = solidLayer(id = 1, bounds = CellRect(0, 0, 2, 2))
    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = false),
      )
    val wire = emitter.emitFull(TerminalFrame(grid.snapshot(), listOf(layer)))

    assertThat(wire).contains(",C=1")
    assertThat(wire).doesNotContain("U=1")
    assertThat(wire).doesNotContain(placeholderChar)
  }

  @Test
  fun emitDiff_unchangedTranslationAndRemoval_reusesVirtualIdAndErasesVacatedCells() {
    val grid = CellGrid(6, 3)
    val f1 = TerminalFrame(grid.snapshot(), listOf(solidLayer(1, CellRect(0, 0, 2, 1), hash = 7L)))
    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = true),
      )
    emitter.emitFull(f1)

    assertThat(emitter.emitDiff(f1, f1)).isEmpty()

    val f2 = TerminalFrame(grid.snapshot(), listOf(solidLayer(1, CellRect(2, 0, 4, 1), hash = 7L)))
    val moveDiff = emitter.emitDiff(f1, f2)
    assertThat(moveDiff).doesNotContain("\u001b_G")
    assertThat(moveDiff).contains("\u001b[1;1H")
    assertThat(moveDiff).contains("\u001b[1;3H")
    assertThat(moveDiff).contains(placeholderChar)

    val f3 = TerminalFrame(grid.snapshot(), emptyList())
    val removeDiff = emitter.emitDiff(f2, f3)
    assertThat(removeDiff).contains("\u001b_Ga=d,d=i,")
    assertThat(removeDiff).contains("\u001b[1;3H")
    assertThat(removeDiff).doesNotContain(placeholderChar)
  }

  @Test
  fun emitFull_tmuxAndInlineModes_wrapsApcOnlyAndUsesRelativeInlinePositioning() {
    val grid = CellGrid(4, 2)
    val layer = solidLayer(id = 1, bounds = CellRect(0, 0, 2, 1), zIndex = 1, hash = 99L)
    val frame = TerminalFrame(grid.snapshot(), listOf(layer))

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(
          inlineMode = true,
          synchronizedOutput = false,
          tmuxPassthrough = true,
          useUnicodePlaceholders = true,
        ),
      )
    val wire = emitter.emitFull(frame)
    assertThat(wire).startsWith("\u001bPtmux;\u001b\u001b_Ga=T,U=1,")
    assertThat(wire).contains("\u001b7")
    assertThat(wire).contains("\u001b8")
    assertThat(wire).contains(placeholderChar)
    assertThat(wire).doesNotContain("\u001bPtmux;\u001b\u001b[38;2;")

    val resetWire = emitter.reset()
    assertThat(resetWire).contains("\u001bPtmux;\u001b\u001b_Ga=d,d=I,")
  }

  @Test
  fun emitDiff_vacatedStyledHInInlineModeWithOriginCol_preservesGraphemeAndOriginOnce() {
    val grid = CellGrid(4, 2)
    grid[1, 0] = Cell(grapheme = "H", fg = TerminalColor.Rgb(0xFFFF0000.toInt()))
    val f1 = TerminalFrame(grid.snapshot(), listOf(solidLayer(1, CellRect(1, 0, 2, 1), zIndex = 1)))
    val f2 = TerminalFrame(grid.snapshot(), emptyList())

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(
          inlineMode = true,
          originCol = 3,
          synchronizedOutput = false,
          useUnicodePlaceholders = true,
        ),
      )
    emitter.emitFull(f1)
    val diff = emitter.emitDiff(f1, f2)

    // Positioned once at originCol (3) + col (1) = 4, and preserves styled "H" without stripping.
    assertThat(diff).contains("\r\u001b[4C")
    assertThat(diff).doesNotContain("\u001b[3C")
    assertThat(diff).contains("38;2;255;0;0mH\u001b[0m")
  }

  @Test
  fun emitDiff_vacatedWideCharAndContinuation_restoresLeaderOrBlanksPartialCover() {
    val grid = CellGrid(4, 1)
    grid[0, 0] = Cell(grapheme = "中", displayWidth = 2)
    val snap = grid.snapshot()

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = true),
      )
    // Cover only the continuation cell (col 1), then remove the layer -> restores "中" at col 0.
    val f1 = TerminalFrame(snap, listOf(solidLayer(1, CellRect(1, 0, 2, 1), zIndex = 1, hash = 2L)))
    emitter.emitFull(f1)
    val partialRestore = emitter.emitDiff(f1, TerminalFrame(snap, emptyList()))
    assertThat(partialRestore).contains("\u001b[1;1H\u001b[0m中")

    // Cover both columns, then uncover only col 0 (col 1 still covered) -> blanks col 0 with " ".
    val f2 = TerminalFrame(snap, listOf(solidLayer(1, CellRect(0, 0, 2, 1), zIndex = 1, hash = 3L)))
    emitter.emitFull(f2)
    val halfUncover =
      emitter.emitDiff(
        f2,
        TerminalFrame(snap, listOf(solidLayer(1, CellRect(1, 0, 2, 1), zIndex = 1, hash = 3L))),
      )
    assertThat(halfUncover).contains("\u001b[1;1H\u001b[0m ")
    assertThat(halfUncover).doesNotContain("中")
  }

  @Test
  fun emitDiff_wideCharLeaderChangesUnderForegroundLayer_reemitsCoveredContinuationPlaceholder() {
    val g1 = CellGrid(4, 1)
    g1[0, 0] = Cell(grapheme = "中", displayWidth = 2)
    val g2 = CellGrid(4, 1)
    g2[0, 0] = Cell(grapheme = "文", displayWidth = 2)

    val layer = solidLayer(1, CellRect(1, 0, 2, 1), zIndex = 1, hash = 4L)
    val f1 = TerminalFrame(g1.snapshot(), listOf(layer))
    val f2 = TerminalFrame(g2.snapshot(), listOf(layer))

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = true),
      )
    emitter.emitFull(f1)
    val diff = emitter.emitDiff(f1, f2)

    assertThat(diff).contains("文")
    assertThat(diff).contains("\u001b[1;2H")
    assertThat(diff).contains(placeholderChar)
  }

  @Test
  fun emitDiff_wireEquivalentColorChangeOnVacatedCell_stillErasesPlaceholder() {
    val g1 = CellGrid(3, 1)
    g1[0, 0] = Cell(grapheme = "X", fg = TerminalColor.Rgb(0xFFFF0000.toInt()))
    val g2 = CellGrid(3, 1)
    // Quantizes to the same ANSI256 palette entry as (255, 0, 0).
    g2[0, 0] = Cell(grapheme = "X", fg = TerminalColor.Rgb(0xFFFE0000.toInt()))

    val f1 = TerminalFrame(g1.snapshot(), listOf(solidLayer(1, CellRect(0, 0, 1, 1), zIndex = 1)))
    val f2 = TerminalFrame(g2.snapshot(), emptyList())

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(
          ansiLevel = AnsiLevel.ANSI256,
          synchronizedOutput = false,
          useUnicodePlaceholders = true,
        ),
      )
    emitter.emitFull(f1)
    val diff = emitter.emitDiff(f1, f2)

    assertThat(diff).contains("\u001b[1;1H")
    assertThat(diff).contains("X")
    assertThat(diff).doesNotContain(placeholderChar)
  }

  @Test
  fun emitDiff_divergedStateRemovesLayer_erasesPreviousPlaceholders() {
    val grid = CellGrid(4, 2)
    val l1 = solidLayer(1, CellRect(0, 0, 2, 1), zIndex = 1, hash = 11L)
    val l2 = solidLayer(2, CellRect(2, 0, 4, 1), zIndex = 1, hash = 12L)
    val f1 = TerminalFrame(grid.snapshot(), listOf(l1))
    val bogusPrev = TerminalFrame(grid.snapshot(), listOf(l2))
    val f3 = TerminalFrame(grid.snapshot(), emptyList())

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = true),
      )
    emitter.emitFull(f1)
    val diff = emitter.emitDiff(bogusPrev, f3)

    // Diverged diff deletes previous U=1 placement and erases cells at (0,0) and (1,0).
    assertThat(diff).contains("\u001b_Ga=d,d=i,")
    assertThat(diff).contains("\u001b[1;1H\u001b[0m ")
    assertThat(diff).contains("\u001b[1;2H\u001b[0m ")
  }

  @Test
  fun emitFull_zOrderAndTextOcclusion_foregroundOccludesTextAndHigherZWins() {
    val grid = CellGrid(4, 1)
    grid[0, 0] = Cell(grapheme = "A")
    val fgLayer = solidLayer(1, CellRect(0, 0, 2, 1), zIndex = 0, hash = 21L)
    val topLayer = solidLayer(2, CellRect(1, 0, 2, 1), zIndex = 2, hash = 22L)

    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = false, useUnicodePlaceholders = true),
      )
    val wire = emitter.emitFull(TerminalFrame(grid.snapshot(), listOf(topLayer, fgLayer)))

    // z=0 covers col 0 ("A"), and z=2 overrides col 1 -> two separate image IDs (1 and 2).
    assertThat(wire).contains("38;2;0;0;1m")
    assertThat(wire).contains("38;2;0;0;2m")
  }

  @Test
  fun emitFull_zeroSizedOversizedAndEphemeralCache_handlesProtocolBoundaries() {
    val encoder = KittyGraphicsEncoder(maxCacheBytes = 8L, compress = false)
    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(synchronizedOutput = true, useUnicodePlaceholders = true),
        graphicsEncoder = encoder,
      )

    // Zero-sized grid emits nothing and transmits no virtual placement.
    val zeroFrame =
      TerminalFrame(CellGrid(0, 0).snapshot(), listOf(solidLayer(1, CellRect(0, 0, 2, 2))))
    assertThat(emitter.emitFull(zeroFrame)).isEmpty()

    // Ephemeral layer (16 bytes > maxCacheBytes=8) uses d=I when removed, and oversized bounds
    // (>= 297 cols) clamp cleanly without throwing.
    val bigGrid = CellGrid(300, 2)
    val oversized = solidLayer(1, CellRect(0, 0, 300, 2), zIndex = 1, hash = 55L)
    val f1 = TerminalFrame(bigGrid.snapshot(), listOf(oversized))
    val fullWire = emitter.emitFull(f1)
    assertThat(fullWire).startsWith("\u001b[?2026h")
    assertThat(fullWire).endsWith("\u001b[?2026l")
    assertThat(fullWire).contains(placeholderChar)

    // Identical diff with synchronizedOutput=true returns empty string (no empty BSU/ESU wrapper).
    assertThat(emitter.emitDiff(f1, f1)).isEmpty()

    val removeWire = emitter.emitDiff(f1, TerminalFrame(bigGrid.snapshot(), emptyList()))
    assertThat(removeWire).contains("\u001b_Ga=d,d=I,")
  }
}
