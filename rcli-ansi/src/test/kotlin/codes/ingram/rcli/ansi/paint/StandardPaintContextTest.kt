package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.modifiers.DimensionModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.text.TerminalTextLayout
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

private const val OPAQUE_BLUE: Int = 0xFF0000FF.toInt()

class StandardPaintContextTest {
  @Test
  fun drawRect_fillStyleAndNegativeControls_fillsExpectedCellsOnly() {
    val harness = createHarness(columns = 10, rows = 6)
    val blue = 0xFF1A4B8C.toInt()
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(blue)
    }

    // Pixel rect (8, 16) .. (40, 48) => cols 1..5, rows 1..3 on 8x16 cells.
    harness.paint.drawRect(8f, 16f, 40f, 48f)

    val expectedBg = TerminalColor.Rgb(blue)
    for (row in 0 until 6) {
      for (col in 0 until 10) {
        val inside = col in 1 until 5 && row in 1 until 3
        assertThat(harness.grid[col, row].bg)
          .isEqualTo(if (inside) expectedBg else TerminalColor.Default)
      }
    }

    // Negative controls: zero alpha, transparent ARGB, non-finite, and zero-area rects.
    val snapshotBefore = harness.grid.snapshot()
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawRect(0f, 0f, 80f, 96f)
    harness.applyPaint {
      setAlpha(1f)
      setColor(0x00FF0000)
    }
    harness.paint.drawRect(0f, 0f, 80f, 96f)
    harness.applyPaint { setColor(0xFFFF0000.toInt()) }
    harness.paint.drawRect(Float.NaN, 0f, 40f, 32f)
    harness.paint.drawRect(0f, Float.POSITIVE_INFINITY, 40f, 32f)
    harness.paint.drawRect(16f, 16f, 16f, 48f)
    harness.paint.drawRect(8f, 32f, 40f, 32f)

    assertThat(harness.grid.snapshot()).isEqualTo(snapshotBefore)
  }

  @Test
  fun drawRectAndRoundRect_invertedCoordinates_normalizesBoundsAndMatchesCanonical() {
    val fill = 0xFF33AA55.toInt()
    val stroke = 0xFF00D4FF.toInt()
    fun render(style: Int, color: Int, draw: (StandardPaintContext) -> Unit) =
      createHarness(columns = 10, rows = 6)
        .also { h ->
          h.applyPaint {
            setStyle(style)
            setColor(color)
          }
          draw(h.paint)
        }
        .grid
        .snapshot()

    val canonicalRect = render(PaintBundle.STYLE_FILL, fill) { it.drawRect(8f, 16f, 40f, 48f) }
    assertThat(render(PaintBundle.STYLE_FILL, fill) { it.drawRect(40f, 48f, 8f, 16f) })
      .isEqualTo(canonicalRect)
    assertThat(render(PaintBundle.STYLE_FILL, fill) { it.drawRect(8f, 48f, 40f, 16f) })
      .isEqualTo(canonicalRect)
    assertThat(render(PaintBundle.STYLE_FILL, fill) { it.drawRect(40f, 16f, 8f, 48f) })
      .isEqualTo(canonicalRect)

    val canonicalRound =
      render(PaintBundle.STYLE_STROKE, stroke) { it.drawRoundRect(8f, 16f, 48f, 64f, 6f, 6f) }
    assertThat(
        render(PaintBundle.STYLE_STROKE, stroke) { it.drawRoundRect(48f, 64f, 8f, 16f, 6f, 6f) },
      )
      .isEqualTo(canonicalRound)
    assertThat(
        render(PaintBundle.STYLE_STROKE, stroke) { it.drawRoundRect(8f, 64f, 48f, 16f, 6f, 6f) },
      )
      .isEqualTo(canonicalRound)

    // Negative controls: zero-area and non-finite bounds remain no-ops.
    val empty = createHarness(columns = 10, rows = 6).grid.snapshot()
    assertThat(
        render(PaintBundle.STYLE_FILL, fill) {
          it.drawRect(16f, 16f, 16f, 48f)
          it.drawRoundRect(8f, 32f, 48f, 32f, 6f, 6f)
          it.drawRect(Float.NaN, 16f, 40f, 48f)
        },
      )
      .isEqualTo(empty)
  }

  @Test
  fun drawRect_strokeSharpHeavyAndFillAndStroke_selectsExpectedBorders() {
    val harness = createHarness(columns = 16, rows = 6)
    val bgFill = 0xFF102030.toInt()
    val strokeColor = 0xFF00D4FF.toInt()
    val heavyColor = 0xFFFFAA00.toInt()
    val bothColor = 0xFF44BB66.toInt()

    // Pre-fill background under sharp border to verify STROKE preserves existing cell bg.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(bgFill)
    }
    harness.paint.drawRect(0f, 0f, 32f, 48f)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(strokeColor)
      setStrokeWidth(1f)
    }
    harness.paint.drawRect(0f, 0f, 32f, 48f)

    assertThat(harness.grid[0, 0].grapheme).isEqualTo("┌")
    assertThat(harness.grid[3, 0].grapheme).isEqualTo("┐")
    assertThat(harness.grid[0, 2].grapheme).isEqualTo("└")
    assertThat(harness.grid[3, 2].grapheme).isEqualTo("┘")
    assertThat(harness.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(strokeColor))
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(bgFill))
    assertThat(harness.grid[1, 1].grapheme).isEqualTo(" ")
    assertThat(harness.grid[1, 1].bg).isEqualTo(TerminalColor.Rgb(bgFill))

    // Thick stroke (>= 3f) selects HEAVY border.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(heavyColor)
      setStrokeWidth(3f)
    }
    harness.paint.drawRect(40f, 0f, 72f, 48f)
    assertThat(harness.grid[5, 0].grapheme).isEqualTo("┏")
    assertThat(harness.grid[8, 0].grapheme).isEqualTo("┓")
    assertThat(harness.grid[5, 2].grapheme).isEqualTo("┗")
    assertThat(harness.grid[8, 2].grapheme).isEqualTo("┛")

    // FILL_AND_STROKE fills interior and draws border with effective color.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
      setColor(bothColor)
      setStrokeWidth(1f)
    }
    harness.paint.drawRect(80f, 0f, 112f, 48f)
    assertThat(harness.grid[10, 0].grapheme).isEqualTo("┌")
    assertThat(harness.grid[10, 0].fg).isEqualTo(TerminalColor.Rgb(bothColor))
    assertThat(harness.grid[10, 0].bg).isEqualTo(TerminalColor.Rgb(bothColor))
    assertThat(harness.grid[11, 1].bg).isEqualTo(TerminalColor.Rgb(bothColor))
  }

  @Test
  fun drawRect_partiallyOffscreenBorder_clipsWithoutFakeViewportEdge() {
    val harness = createHarness(columns = 8, rows = 4)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFFFFFFFF.toInt())
    }

    // Left edge is at col -2 (off-screen); right edge is at col 3 (on-screen).
    harness.paint.drawRect(-16f, 0f, 32f, 48f)

    assertThat(harness.grid[0, 0].grapheme).isEqualTo("─")
    assertThat(harness.grid[3, 0].grapheme).isEqualTo("┐")
    assertThat(harness.grid[3, 1].grapheme).isEqualTo("│")
    assertThat(harness.grid[3, 2].grapheme).isEqualTo("┘")
    // Negative control: col 0 row 1 must NOT draw a fake left vertical border.
    assertThat(harness.grid[0, 1]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawRoundRect_positiveVsZeroRadiiAndInvalidInputs_choosesRoundedOrSharp() {
    val harness = createHarness(columns = 16, rows = 8)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFF88CCFF.toInt())
      setStrokeWidth(1f)
    }

    harness.paint.drawRoundRect(0f, 0f, 32f, 48f, 4f, 4f)
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("╭")
    assertThat(harness.grid[3, 0].grapheme).isEqualTo("╮")
    assertThat(harness.grid[0, 2].grapheme).isEqualTo("╰")
    assertThat(harness.grid[3, 2].grapheme).isEqualTo("╯")

    // Zero or single-axis non-positive radii fall back to SHARP (matches Canvas.drawRoundRect).
    harness.paint.drawRoundRect(40f, 0f, 72f, 48f, 0f, 0f)
    assertThat(harness.grid[5, 0].grapheme).isEqualTo("┌")
    assertThat(harness.grid[8, 2].grapheme).isEqualTo("┘")

    harness.paint.drawRoundRect(80f, 0f, 112f, 48f, 4f, 0f)
    assertThat(harness.grid[10, 0].grapheme).isEqualTo("┌")
    assertThat(harness.grid[13, 2].grapheme).isEqualTo("┘")

    harness.paint.drawRoundRect(0f, 64f, 32f, 112f, -4f, 4f)
    assertThat(harness.grid[0, 4].grapheme).isEqualTo("┌")
    assertThat(harness.grid[3, 6].grapheme).isEqualTo("┘")

    // Negative control: non-finite radii produce a no-op.
    val snapshot = harness.grid.snapshot()
    harness.paint.drawRoundRect(0f, 0f, 128f, 128f, Float.NaN, 4f)
    harness.paint.drawRoundRect(0f, 0f, 128f, 128f, 4f, Float.POSITIVE_INFINITY)
    assertThat(harness.grid.snapshot()).isEqualTo(snapshot)
  }

  @Test
  fun matrixSaveRestore_nestedTransformsAndMultipleClips_isolatesSiblingDraws() {
    val harness = createHarness(columns = 12, rows = 8)
    val innerColor = 0xFF228833.toInt()
    val rotatedColor = 0xFFCC3344.toInt()
    val siblingColor = 0xFF3366CC.toInt()

    // Save frame with 0 clips restores cleanly.
    harness.paint.save()
    harness.paint.translate(16f, 16f)
    harness.paint.restore()
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)

    // Save frame with TWO clips in one frame + nested saveLayer with scale & rotate.
    harness.paint.save()
    harness.paint.translate(16f, 16f) // origin -> col 2, row 1
    harness.paint.clipRect(0f, 0f, 48f, 64f) // cols 2..8, rows 1..5
    harness.paint.clipRect(8f, 16f, 40f, 48f) // intersection => cols 3..7, rows 2..4

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(innerColor)
    }
    harness.paint.drawRect(0f, 0f, 80f, 80f) // clipped strictly to cols 3..7, rows 2..4

    harness.paint.saveLayer(0f, 0f, 48f, 64f)
    // Shift origin to (40, 32) = (col 5, row 2); T(40, 32) * S(2, 1) * R(90) maps (x, y) to
    // (40 - 2y, 32 + x), so local (0, 0, 16, 8) clips strictly to cols 3..5, row 2.
    harness.paint.translate(24f, 16f)
    harness.paint.scale(2f, 1f)
    harness.paint.matrixRotate(90f, 0f, 0f)
    harness.paint.clipRect(0f, 0f, 16f, 8f)
    harness.applyPaint { setColor(rotatedColor) }
    harness.paint.drawRect(0f, 0f, 48f, 16f) // spans cols 1..5, rows 2..5 before clipping
    harness.paint.restore() // pops nested saveLayer clip & transform
    harness.paint.restore() // pops BOTH clips pushed in outer save()

    // Rotated & scaled draw lands strictly inside nested clip (cols 3..5, row 2) without leaking.
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 12, 8))
    assertThat(harness.grid[3, 2].bg).isEqualTo(TerminalColor.Rgb(rotatedColor))
    assertThat(harness.grid[4, 2].bg).isEqualTo(TerminalColor.Rgb(rotatedColor))
    assertThat(harness.grid[5, 2].bg).isEqualTo(TerminalColor.Rgb(innerColor))
    assertThat(harness.grid[3, 3].bg).isEqualTo(TerminalColor.Rgb(innerColor))
    assertThat(harness.grid[2, 2]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[2, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[7, 2]).isEqualTo(Cell.EMPTY)

    // Negative control: outer clip must NOT leak to sibling draw outside cols 3..7, rows 2..4.
    harness.applyPaint { setColor(siblingColor) }
    harness.paint.drawRect(0f, 0f, 16f, 16f) // cols 0..2, row 0
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(siblingColor))
    assertThat(harness.grid[1, 0].bg).isEqualTo(TerminalColor.Rgb(siblingColor))
  }

  @Test
  fun matrixRestore_unmatchedUnderflowAndNonFiniteTransforms_remainsSafe() {
    val harness = createHarness(columns = 6, rows = 4)

    // Unmatched restores at depth 0 must be safe no-ops.
    harness.paint.matrixRestore()
    harness.paint.restore()
    harness.paint.restorePaint()
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 6, 4))

    // Non-finite transforms and partial-NaN pivots are ignored without mutating matrix state.
    harness.paint.translate(Float.NaN, 16f)
    harness.paint.scale(Float.POSITIVE_INFINITY, 1f)
    harness.paint.matrixScale(Float.NaN, 2f, Float.NaN, Float.NaN)
    harness.paint.matrixScale(2f, 3f, Float.NaN, 10f)
    harness.paint.matrixScale(2f, 3f, 10f, Float.NaN)
    harness.paint.matrixScale(2f, 2f, Float.POSITIVE_INFINITY, 0f)
    harness.paint.matrixRotate(Float.NaN, 0f, 0f)
    harness.paint.matrixRotate(Float.NaN, Float.NaN, Float.NaN)
    harness.paint.matrixRotate(90f, Float.NaN, 10f)
    harness.paint.matrixRotate(90f, 10f, Float.NaN)
    harness.paint.matrixRotate(90f, Float.NEGATIVE_INFINITY, 0f)
    harness.paint.matrixSkew(0f, Float.NEGATIVE_INFINITY)
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)

    // NaN pivots in matrixScale/matrixRotate represent origin (0, 0) per RemoteCompose contract.
    harness.paint.save()
    harness.paint.matrixScale(2f, 3f, Float.NaN, Float.NaN)
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY.scale(2f, 3f, 0f, 0f))
    harness.paint.restore()

    harness.paint.save()
    harness.paint.matrixRotate(90f, Float.NaN, Float.NaN)
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY.rotate(90f, 0f, 0f))
    harness.paint.restore()

    // Non-finite clipRect pushes EMPTY clip (blocking draws) and stays balanced with restore().
    harness.paint.save()
    harness.paint.clipRect(Float.NaN, 0f, 48f, 64f)
    assertThat(harness.grid.currentClip.isEmpty).isTrue()
    harness.applyPaint { setColor(0xFFFF0000.toInt()) }
    harness.paint.drawRect(0f, 0f, 48f, 64f)
    assertThat(harness.grid[0, 0]).isEqualTo(Cell.EMPTY)

    harness.paint.restore()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 6, 4))
    harness.paint.drawRect(0f, 0f, 8f, 16f)
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
  }

  @Test
  fun roundedClipRect_localDimensionsUnderTranslation_clipsContentAndRestores() {
    val harness = createHarness(columns = 8, rows = 5)
    val fill = 0xFF6644AA.toInt()
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(fill)
    }

    harness.paint.save()
    harness.paint.translate(16f, 16f) // col 2, row 1
    harness.paint.roundedClipRect(24f, 32f, 4f, 4f, 4f, 4f) // cols 2..5, rows 1..3
    harness.paint.drawRect(-16f, -16f, 64f, 80f)
    harness.paint.restore()

    assertThat(harness.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(fill))
    assertThat(harness.grid[4, 2].bg).isEqualTo(TerminalColor.Rgb(fill))
    // Negative control: outside rounded clip remains untouched.
    assertThat(harness.grid[1, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[5, 2]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[2, 3]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 8, 5))
  }

  @Test
  fun getTextBounds_asciiWideSlicesAndInvalidRanges_matchesBaselineContract() {
    val harness = createHarness(columns = 20, rows = 4)
    harness.remoteContext.loadText(1, "Hello")
    harness.remoteContext.loadText(2, "日本語")
    harness.remoteContext.loadText(3, "")

    val bounds = FloatArray(4)

    // ASCII with end == -1 resolves to full length (5 * 8 = 40px).
    harness.paint.getTextBounds(1, 0, -1, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 40f, 0f).inOrder()

    // end > length resolves to full length; substring [1, 4) measures "ell" (3 * 8 = 24px).
    harness.paint.getTextBounds(1, 0, 99, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 40f, 0f).inOrder()
    harness.paint.getTextBounds(1, 1, 4, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 24f, 0f).inOrder()

    // Wide CJK (3 chars * 2 cols * 8px = 48px).
    harness.paint.getTextBounds(2, 0, -1, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 48f, 0f).inOrder()

    // Negative controls: empty text, missing ID, inverted slice, and short bounds array.
    harness.paint.getTextBounds(3, 0, -1, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, 0f, 0f, 0f).inOrder()
    harness.paint.getTextBounds(999, 0, -1, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, 0f, 0f, 0f).inOrder()
    harness.paint.getTextBounds(1, 4, 2, 0, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, 0f, 0f, 0f).inOrder()

    val shortBounds = floatArrayOf(7f, 8f)
    harness.paint.getTextBounds(1, 0, -1, 0, shortBounds)
    assertThat(shortBounds).usingExactEquality().containsExactly(7f, 8f).inOrder()
  }

  @Test
  fun drawTextRun_baselineAndExistingBg_preservesBgAndAppliesStyles() {
    val harness = createHarness(columns = 12, rows = 4)
    val boxBg = 0xFF1E293B.toInt()
    val textFg = 0xFFF8FAFC.toInt()
    harness.remoteContext.loadText(10, "Hi!")

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(boxBg)
    }
    harness.paint.drawRect(0f, 0f, 48f, 32f)

    // Measure bounds and pass baseline y = -bounds[1] so text lands on row 0.
    val bounds = FloatArray(4)
    harness.paint.getTextBounds(10, 0, -1, 0, bounds)
    harness.applyPaint {
      setColor(textFg)
      setTextStyle(PaintBundle.FONT_TYPE_DEFAULT, 700, true)
    }
    harness.paint.drawTextRun(10, 0, -1, 0, -1, -bounds[0], -bounds[1], false)

    assertThat(rowText(harness.grid, row = 0, startCol = 0, endCol = 3)).isEqualTo("Hi!")
    assertThat(harness.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(textFg))
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(boxBg))
    assertThat(harness.grid[0, 0].attrs).isEqualTo(CellAttrs(bold = true, italic = true))

    // Negative controls: regular non-italic paint and alpha == 0f no-op.
    harness.applyPaint { setTextStyle(PaintBundle.FONT_TYPE_DEFAULT, 400, false) }
    harness.paint.drawTextRun(10, 0, 2, 0, 2, 0f, 32f, false)
    assertThat(rowText(harness.grid, row = 1, startCol = 0, endCol = 2)).isEqualTo("Hi")
    assertThat(harness.grid[0, 1].attrs).isEqualTo(CellAttrs.NONE)

    val snapshot = harness.grid.snapshot()
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawTextRun(10, 0, -1, 0, -1, 0f, 48f, false)
    assertThat(harness.grid.snapshot()).isEqualTo(snapshot)
  }

  @Test
  fun drawTextRun_wideCharsAndRtlOrdering_rendersExpectedVisualCells() {
    val harness = createHarness(columns = 10, rows = 5)
    val bgColor = 0xFF223344.toInt()
    harness.remoteContext.loadText(1, "A日B")
    harness.remoteContext.loadText(2, "אבג!")
    harness.remoteContext.loadText(3, "XY")
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }

    // Wide CJK occupies 2 columns with a trailing continuation cell.
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("A")
    assertThat(harness.grid[1, 0].grapheme).isEqualTo("日")
    assertThat(harness.grid[1, 0].displayWidth).isEqualTo(2)
    assertThat(harness.grid[2, 0].isContinuation).isTrue()
    assertThat(harness.grid[3, 0].grapheme).isEqualTo("B")

    // Overwriting a wide grapheme with narrow glyphs preserves the continuation cell's background.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(bgColor)
    }
    harness.paint.drawRect(0f, 64f, 32f, 80f) // row 4, cols 0..4
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    harness.paint.drawTextRun(1, 1, 2, 1, 2, 0f, 80f, false) // "日" at cols 0..1 with bgColor
    harness.paint.drawTextRun(3, 0, -1, 0, -1, 0f, 80f, false) // "XY" overwrites "日"
    assertThat(harness.grid[0, 4].grapheme).isEqualTo("X")
    assertThat(harness.grid[0, 4].bg).isEqualTo(TerminalColor.Rgb(bgColor))
    assertThat(harness.grid[1, 4].grapheme).isEqualTo("Y")
    assertThat(harness.grid[1, 4].bg).isEqualTo(TerminalColor.Rgb(bgColor))

    // BiDi ordering: rtl = true places neutral '!' on the left; rtl = false keeps it on the right.
    harness.paint.drawTextRun(2, 0, -1, 0, -1, 0f, 32f, true)
    harness.paint.drawTextRun(2, 0, -1, 0, -1, 0f, 48f, false)
    assertThat(rowText(harness.grid, row = 1, startCol = 0, endCol = 4)).isEqualTo("!גבא")
    assertThat(rowText(harness.grid, row = 2, startCol = 0, endCol = 4)).isEqualTo("גבא!")

    // Negative controls: wide grapheme straddling clip.right - 1 is dropped cleanly, and
    // non-finite coordinates are strict no-ops.
    harness.paint.save()
    harness.paint.clipRect(0f, 48f, 16f, 64f) // cols 0..2; "日" at col 1..2 straddles right edge
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 64f, false)
    harness.paint.restore()
    assertThat(harness.grid[0, 3].grapheme).isEqualTo("A")
    assertThat(harness.grid[1, 3]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[2, 3]).isEqualTo(Cell.EMPTY)

    val snapshot = harness.grid.snapshot()
    harness.paint.drawTextRun(1, 0, -1, 0, -1, Float.NaN, 16f, false)
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, Float.POSITIVE_INFINITY, false)
    harness.paint.drawTextRun(1, 0, -1, 0, -1, Float.NEGATIVE_INFINITY, 16f, false)
    assertThat(harness.grid.snapshot()).isEqualTo(snapshot)
  }

  @Test
  fun layoutComplexText_wrapAlignEllipsisAndNullText_satisfiesInvariants() {
    val harness = createHarness(columns = 20, rows = 8)
    harness.remoteContext.loadText(1, "Alpha\nHi")
    harness.remoteContext.loadText(2, "one two three four five six")

    val centered =
      layoutComplex(
        harness = harness,
        textId = 1,
        alignment = CoreText.TEXT_ALIGN_CENTER,
        maxLines = 4,
        underline = true,
      )
        as TerminalTextLayout
    assertThat(centered.lines.map { it.text }).containsExactly("Alpha", "Hi").inOrder()
    assertThat(centered.lines[0].xOffsetCells).isEqualTo(0)
    assertThat(centered.lines[1].xOffsetCells).isEqualTo(1) // (5 - 2) / 2
    assertThat(centered.useUnderline).isTrue()
    assertThat(centered.strikethrough).isFalse()

    // Right alignment pushes shorter line to slack = 3.
    val rightAligned =
      layoutComplex(
        harness = harness,
        textId = 1,
        alignment = CoreText.TEXT_ALIGN_RIGHT,
        maxLines = 4,
      )
        as TerminalTextLayout
    assertThat(rightAligned.lines[1].xOffsetCells).isEqualTo(3)

    // Ellipsis + tight maxLines/maxHeight satisfies visibleLineCount <= maxLines invariant.
    val ellipsized =
      layoutComplex(
        harness = harness,
        textId = 2,
        overflow = CoreText.OVERFLOW_ELLIPSIS,
        maxLines = 2,
        maxSize = 64f to 16f, // 8 cols x 1 row
      )
        as TerminalTextLayout
    assertThat(ellipsized.lines).hasSize(2)
    assertThat(ellipsized.lines.last().text).endsWith("…")
    assertThat(ellipsized.visibleLineCount).isEqualTo(1)
    assertThat(ellipsized.visibleLineCount).isAtMost(2)

    // Negative control: missing textId returns null.
    assertThat(layoutComplex(harness = harness, textId = 999, maxLines = 2)).isNull()
  }

  @Test
  fun drawComplexText_decoratedMultilineAndTransforms_paintsStyledLines() {
    val harness = createHarness(columns = 12, rows = 6)
    val bg = 0xFF112233.toInt()
    val fg = 0xFFEEFFEE.toInt()
    harness.remoteContext.loadText(5, "Title\nSub")

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(bg)
    }
    harness.paint.drawRect(8f, 16f, 64f, 64f)

    val layout =
      harness.paint.layoutComplexText(
        5,
        0,
        -1,
        CoreText.TEXT_ALIGN_CENTER,
        CoreText.OVERFLOW_CLIP,
        4,
        40f,
        48f,
        0f,
        0f,
        1f,
        0,
        0,
        0,
        true,
        true,
        0,
      )

    harness.paint.save()
    harness.paint.translate(16f, 16f) // col 2, row 1
    harness.applyPaint {
      setColor(fg)
      setTextStyle(PaintBundle.FONT_TYPE_DEFAULT, 700, true)
    }
    harness.paint.drawComplexText(layout)
    harness.paint.restore()

    assertThat(rowText(harness.grid, row = 1, startCol = 2, endCol = 7)).isEqualTo("Title")
    // "Sub" (3 cols) centered in 5-col width => xOffsetCells = 1 => col 3..6 on row 2.
    assertThat(rowText(harness.grid, row = 2, startCol = 3, endCol = 6)).isEqualTo("Sub")
    assertThat(harness.grid[2, 1].fg).isEqualTo(TerminalColor.Rgb(fg))
    assertThat(harness.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(bg))
    assertThat(harness.grid[2, 1].attrs)
      .isEqualTo(
        CellAttrs(
          bold = true,
          italic = true,
          strikethrough = true,
          underlineStyle = UnderlineStyle.SINGLE,
        ),
      )

    // Negative controls: null layout, foreign ComputedTextLayout, alpha = 0f, and clip bounds.
    val snapshot = harness.grid.snapshot()
    harness.paint.drawComplexText(null)
    harness.paint.drawComplexText(
      object : RcPlatformServices.ComputedTextLayout {
        override fun getWidth(): Float = 40f

        override fun getHeight(): Float = 16f

        override fun getVisibleLineCount(): Int = 1

        override fun isHyphenatedText(): Boolean = false
      },
    )
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawComplexText(layout)
    assertThat(harness.grid.snapshot()).isEqualTo(snapshot)

    // Clipping restricts drawComplexText to row 4, cols 0..3 (line 2 at row 5 is clipped out).
    harness.applyPaint { setAlpha(1f) }
    harness.paint.save()
    harness.paint.translate(0f, 64f) // row 4
    harness.paint.clipRect(0f, 0f, 24f, 16f) // cols 0..3, row 4 only
    harness.paint.drawComplexText(layout)
    harness.paint.restore()
    assertThat(rowText(harness.grid, row = 4, startCol = 0, endCol = 3)).isEqualTo("Tit")
    assertThat(harness.grid[3, 4]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[1, 5]).isEqualTo(Cell.EMPTY)
  }
}

class StandardPaintContextEdgeCaseTest {
  @Test
  fun paintStackAndReset_saveReplaceRestoreAndReset_restoresAllState() {
    val harness = createHarness(columns = 8, rows = 4)
    val initialColor = 0xFF112233.toInt()
    val replacedColor = 0xFF445566.toInt()

    harness.applyPaint {
      setColor(initialColor)
      setStrokeWidth(4f)
    }
    harness.paint.savePaint()

    val replacement =
      PaintBundle().apply {
        setColor(replacedColor)
        setStyle(PaintBundle.STYLE_STROKE)
      }
    harness.paint.replacePaint(replacement)
    assertThat(harness.paint.paintStateStack.current.color).isEqualTo(replacedColor)
    assertThat(harness.paint.paintStateStack.current.strokeWidth).isEqualTo(0f)

    harness.paint.restorePaint()
    assertThat(harness.paint.paintStateStack.current.color).isEqualTo(initialColor)
    assertThat(harness.paint.paintStateStack.current.strokeWidth).isEqualTo(4f)

    // Push nested transforms and clips, then reset() clears everything back to root state.
    harness.paint.save()
    harness.paint.translate(24f, 16f)
    harness.paint.clipRect(0f, 0f, 8f, 16f)
    harness.paint.clipRect(0f, 0f, 8f, 16f)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(3, 1, 4, 2))

    harness.paint.reset()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 8, 4))
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)
    assertThat(harness.paint.paintStateStack.current).isEqualTo(PaintState.DEFAULT)

    // Resilience: reset() must remain safe even if surface.grid.reset() ran first with open clips.
    harness.paint.save()
    harness.paint.clipRect(0f, 0f, 16f, 16f)
    harness.grid.reset()
    harness.paint.reset()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 8, 4))
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)
    harness.paint.save()
    harness.paint.clipRect(8f, 16f, 24f, 32f)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(1, 1, 3, 2))
    harness.paint.restore()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 8, 4))
  }

  @Test
  fun drawTextRun_subCellPixelClipRect_drawsInsideAndCullsOutsideMidpoint() {
    val harness = createHarness(columns = 12, rows = 4)
    harness.remoteContext.loadText(1, "Keep")
    harness.remoteContext.loadText(2, "Clip")
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }

    // Clip vertically to [4f, 22f): rounds out to cell rows 0..2, so row 1 is inside CellGrid clip
    // even though pixel y=22..32 is outside the pixel clip.
    harness.paint.save()
    harness.paint.clipRect(0f, 4f, 96f, 22f)
    // "Keep" baseline y=18 -> vertical midpoint y=10 (inside [4, 22)) -> rendered on row 0.
    harness.paint.drawTextRun(1, 0, 4, 0, 4, 0f, 18f, false)
    // "Clip" baseline y=34 -> vertical midpoint y=26 (outside [4, 22)) -> culled despite row 1
    // being inside CellGrid's rounded clip.
    harness.paint.drawTextRun(2, 0, 4, 0, 4, 0f, 34f, false)
    harness.paint.restore()

    assertThat(harness.grid[0, 0].grapheme).isEqualTo("K")
    assertThat(harness.grid[0, 1]).isEqualTo(Cell.EMPTY)

    // Negative control: after restore(), pixel clip is popped and "Clip" renders at row 1.
    harness.paint.drawTextRun(2, 0, 4, 0, 4, 0f, 34f, false)
    assertThat(harness.grid[0, 1].grapheme).isEqualTo("C")
  }

  @Test
  fun drawTextRun_nestedTranslatedAndResetPixelClips_respectsIntersectionBoundariesAndReset() {
    val harness = createHarness(columns = 12, rows = 4)
    harness.remoteContext.loadText(1, "Top")
    harness.remoteContext.loadText(2, "Bot")
    harness.remoteContext.loadText(3, "Out")
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }

    // Outer translated clip: local [0, 0, 48, 16) translated by (0, 10) -> world y in [10, 26).
    harness.paint.save()
    harness.paint.translate(0f, 10f)
    harness.paint.clipRect(0f, 0f, 48f, 16f)

    // Half-open boundary: local y=8 -> world midY=10 (== top) renders; local y=24 -> world
    // midY=26 (== bottom) is culled.
    harness.paint.drawTextRun(1, 0, 3, 0, 3, 0f, 8f, false)
    harness.paint.drawTextRun(2, 0, 3, 0, 3, 0f, 24f, false)
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("T")
    assertThat(harness.grid[0, 1]).isEqualTo(Cell.EMPTY)

    // Inner horizontally disjoint clip collapses intersection to EMPTY, culling text inside outer.
    harness.paint.save()
    harness.paint.clipRect(64f, 0f, 96f, 16f)
    harness.paint.drawTextRun(3, 0, 3, 0, 3, 24f, 8f, false)
    assertThat(harness.grid[3, 0]).isEqualTo(Cell.EMPTY)
    harness.paint.restore()

    // Inner restore() keeps the outer pixel clip active: midY=26 is still culled, midY=10 renders.
    harness.paint.drawTextRun(2, 0, 3, 0, 3, 0f, 24f, false)
    assertThat(harness.grid[0, 1]).isEqualTo(Cell.EMPTY)
    harness.paint.drawTextRun(3, 0, 3, 0, 3, 24f, 8f, false)
    assertThat(harness.grid[3, 0].grapheme).isEqualTo("O")

    // reset() clears pixelClipStack so subsequent text outside the old clip renders.
    harness.paint.reset()
    harness.paint.applyPaint(PaintBundle().apply { setColor(0xFFFFFFFF.toInt()) })
    harness.paint.drawTextRun(2, 0, 3, 0, 3, 0f, 40f, false)
    assertThat(harness.grid[0, 1].grapheme).isEqualTo("B")
  }

  @Test
  fun drawRect_gradientPaintWithZeroAlpha_interpolatesPerCellAndRespectsAlpha() {
    val harness = createHarness(columns = 4, rows = 2)
    val stopColor = 0xFFAA22CC.toInt()
    harness.applyPaint {
      setLinearGradient(intArrayOf(stopColor, 0xFF000000.toInt()), 0, null, 0f, 0f, 32f, 0f, 0)
    }
    harness.paint.drawRect(0f, 0f, 32f, 16f)
    val c0 = harness.grid[0, 0].bg as TerminalColor.Rgb
    val c1 = harness.grid[1, 0].bg as TerminalColor.Rgb
    val c3 = harness.grid[3, 0].bg as TerminalColor.Rgb
    assertThat(c0.red).isGreaterThan(c1.red)
    assertThat(c1.red).isGreaterThan(c3.red)
    assertThat(c0.blue).isGreaterThan(c3.blue)

    // Negative control: setting alpha = 0f suppresses gradient fills as well.
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawRect(0f, 16f, 32f, 32f)
    assertThat(harness.grid[0, 1]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawRect_translucentFill_blendsOverTheBackgroundInEachCell() {
    val harness = createHarness(columns = 4, rows = 2)
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    harness.applyPaint { setColor(0x33FF0000) }

    harness.paint.drawRect(0f, 0f, 32f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(0xFFFFCCCC.toInt()))
    // Negative control: nothing is known of the terminal's own background.
    assertThat(harness.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(0x33FF0000))
  }

  @Test
  fun drawRect_translucentFillAndStroke_blendsInteriorAndBorderOverBackdrop() {
    val harness = createHarness(columns = 6, rows = 3)
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    harness.paint.drawRect(0f, 0f, 24f, 48f)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
      setColor(0x33FF0000)
      setStrokeWidth(1f)
    }
    harness.paint.drawRect(0f, 0f, 40f, 48f)

    val blended = TerminalColor.Rgb(0xFFFFCCCC.toInt())
    // Border corner over white backdrop has box-drawing glyph and blended background.
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("┌")
    assertThat(harness.grid[0, 0].bg).isEqualTo(blended)
    // Interior cell over white backdrop has blended background.
    assertThat(harness.grid[1, 1].grapheme).isEqualTo(" ")
    assertThat(harness.grid[1, 1].bg).isEqualTo(blended)
    // Negative control: border cell over unknown terminal default background keeps source color.
    assertThat(harness.grid[4, 0].grapheme).isEqualTo("┐")
    assertThat(harness.grid[4, 0].bg).isEqualTo(TerminalColor.Rgb(0x33FF0000))
  }

  @Test
  fun drawRect_tintColorFilter_blendsTheTintByMode() {
    val halfBlue = 0x800000FF.toInt()
    val red = 0xFFFF0000.toInt()
    val halfRed = 0x80FF0000.toInt()

    assertThat(filteredFill(halfBlue, red, PaintBundle.BLEND_MODE_SRC)).isEqualTo(red)
    assertThat(filteredFill(halfBlue, red, PaintBundle.BLEND_MODE_SRC_IN)).isEqualTo(halfRed)
    // Rounding consistency: 0x80 * 0x81 / 0xFF = 64.75 -> rounds to 0x41 (truncation gives 0x40).
    assertThat(filteredFill(halfBlue, 0x81FF0000.toInt(), PaintBundle.BLEND_MODE_SRC_IN))
      .isEqualTo(0x41FF0000)
    assertThat(filteredFill(OPAQUE_BLUE, halfRed, PaintBundle.BLEND_MODE_SRC_ATOP))
      .isEqualTo(0xFF80007F.toInt())
    // Negative controls: other modes are ignored, and SRC_IN draws nothing for a clear paint.
    assertThat(filteredFill(OPAQUE_BLUE, red, PaintBundle.BLEND_MODE_DST)).isEqualTo(OPAQUE_BLUE)
    assertThat(filteredFill(0x000000FF, red, PaintBundle.BLEND_MODE_SRC_IN)).isNull()
  }

  /** The color of a rectangle drawn on an empty grid, or null if nothing was drawn. */
  private fun filteredFill(color: Int, tint: Int, mode: Int): Int? {
    val harness = createHarness(columns = 4, rows = 2)
    harness.applyPaint {
      setColor(color)
      setColorFilter(tint, mode)
    }
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    return (harness.grid[0, 0].bg as? TerminalColor.Rgb)?.argb
  }

  @Test
  fun drawRect_tintColorFilterCleared_drawsInThePaintColor() {
    val harness = createHarness(columns = 4, rows = 2)
    harness.applyPaint {
      setColor(OPAQUE_BLUE)
      setColorFilter(0xFFFF0000.toInt(), PaintBundle.BLEND_MODE_SRC_IN)
    }
    harness.applyPaint { clearColorFilter() }

    harness.paint.drawRect(0f, 0f, 16f, 16f)

    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(OPAQUE_BLUE))
  }

  @Test
  fun coreDocument_coreTextWithBackgroundClipAndEllipsis_rendersEndToEnd() {
    val harness = createHarness(columns = 16, rows = 6)
    val buffer = buildCoreTextDocumentBuffer()

    val document = CoreDocument()
    buffer.buffer.setIndex(0)
    document.initFromBuffer(buffer)
    harness.remoteContext.setPaintContext(harness.paint)
    harness.remoteContext.setDensity(1f)
    harness.remoteContext.mWidth = harness.paint.metrics.viewportPixelWidth
    harness.remoteContext.mHeight = harness.paint.metrics.viewportPixelHeight
    document.initializeContext(harness.remoteContext)
    document.paint(harness.remoteContext, Theme.UNSPECIFIED)

    assertThat(rowText(harness.grid, row = 0, startCol = 0, endCol = 6)).isEqualTo("Header")
    assertThat(harness.grid[0, 0].attrs.bold).isTrue()
    assertThat(harness.grid[0, 0].bg).isNotEqualTo(TerminalColor.Default)

    val row1 = rowText(harness.grid, row = 1, startCol = 0, endCol = 10)
    val row2 = rowText(harness.grid, row = 2, startCol = 0, endCol = 10)
    assertThat(row1.trim()).isNotEmpty()
    assertThat(row2).contains("…")
    assertThat(harness.grid[0, 1].attrs.underlineStyle).isEqualTo(UnderlineStyle.SINGLE)
    // Negative control: content stays strictly within the 10-column (80px) box.
    assertThat(harness.grid[10, 0]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[10, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 16, 6))
  }

  @Test
  fun matrixTransforms_scaleRotateAndSkew_mapsRectsWithoutBleed() {
    val harness = createHarness(columns = 10, rows = 5)
    val fill = TerminalColor.Rgb(0xFF33AA77.toInt())
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(0xFF33AA77.toInt())
    }

    // Pivot scale: scale(2, 1) around x=8 maps [8, 16) to [8, 24) => cols 1..3, row 0.
    harness.paint.save()
    harness.paint.matrixScale(2f, 1f, 8f, 0f)
    harness.paint.drawRect(8f, 0f, 16f, 16f)
    harness.paint.restore()
    assertThat(harness.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[1, 0].bg).isEqualTo(fill)
    assertThat(harness.grid[2, 0].bg).isEqualTo(fill)
    assertThat(harness.grid[3, 0]).isEqualTo(Cell.EMPTY)

    // Negative scale mirrors [0, 16) around x=48 to [32, 48) => cols 4..6, row 0.
    harness.paint.save()
    harness.paint.translate(48f, 0f)
    harness.paint.scale(-1f, 1f)
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    harness.paint.restore()
    assertThat(harness.grid[3, 0]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[4, 0].bg).isEqualTo(fill)
    assertThat(harness.grid[5, 0].bg).isEqualTo(fill)
    assertThat(harness.grid[6, 0]).isEqualTo(Cell.EMPTY)

    // 90°/180°/270° rotated grid-aligned rects must NOT bleed by 1 cell from cos/sin ~1e-16 noise.
    val rect90 =
      StandardPaintSupport.mapRectToCellRect(
        matrix = Matrix2D.IDENTITY.rotate(90f, 0f, 0f),
        metrics = harness.paint.metrics,
        left = 0f,
        top = 0f,
        right = 16f,
        bottom = 16f,
      )
    val rect180 =
      StandardPaintSupport.mapRectToCellRect(
        matrix = Matrix2D.IDENTITY.rotate(180f, 0f, 0f),
        metrics = harness.paint.metrics,
        left = 0f,
        top = 0f,
        right = 16f,
        bottom = 16f,
      )
    val rect270 =
      StandardPaintSupport.mapRectToCellRect(
        matrix = Matrix2D.IDENTITY.rotate(270f, 0f, 0f),
        metrics = harness.paint.metrics,
        left = 0f,
        top = 0f,
        right = 16f,
        bottom = 16f,
      )
    assertThat(rect90).isEqualTo(CellRect(-2, 0, 0, 1))
    assertThat(rect180).isEqualTo(CellRect(-2, -1, 0, 0))
    assertThat(rect270).isEqualTo(CellRect(0, -1, 2, 0))

    // Rendered 90° rotated rect at (32, 16) occupies exactly cols 2..4, row 1 (no bleed into 4).
    harness.paint.save()
    harness.paint.translate(32f, 16f)
    harness.paint.matrixRotate(90f, 0f, 0f)
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    harness.paint.restore()
    assertThat(harness.grid[1, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[2, 1].bg).isEqualTo(fill)
    assertThat(harness.grid[3, 1].bg).isEqualTo(fill)
    assertThat(harness.grid[4, 1]).isEqualTo(Cell.EMPTY)

    // Skew: kx = 0.5 shears (0, 0, 8, 16) into a parallelogram reaching cols 0..2, row 3.
    harness.paint.save()
    harness.paint.translate(0f, 48f)
    harness.paint.matrixSkew(0.5f, 0f)
    harness.paint.drawRect(0f, 0f, 8f, 16f)
    harness.paint.restore()
    assertThat(harness.grid[0, 3].fg == fill || harness.grid[0, 3].bg == fill).isTrue()
    assertThat(harness.grid[1, 3].fg == fill || harness.grid[1, 3].bg == fill).isTrue()
    assertThat(harness.grid[3, 3]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun matrixTransforms_finiteInputOverflow_ignoresAndPreservesMatrix() {
    val harness = createHarness(columns = 6, rows = 4)
    harness.paint.translate(8f, 16f)
    val baseline = harness.paint.matrixStack.current

    // Single-call pivot scale/rotate overflows leave matrix intact.
    harness.paint.matrixScale(1e25f, 1f, 1e25f, 0f)
    assertThat(harness.paint.matrixStack.current).isEqualTo(baseline)
    harness.paint.matrixRotate(180f, Float.MAX_VALUE, 0f)
    assertThat(harness.paint.matrixStack.current).isEqualTo(baseline)
    harness.paint.matrixRotate(90f, Float.MAX_VALUE, Float.MAX_VALUE)
    assertThat(harness.paint.matrixStack.current).isEqualTo(baseline)

    // Chained translate overflow leaves the first valid translation intact.
    harness.paint.save()
    harness.paint.matrixTranslate(Float.MAX_VALUE, 0f)
    val afterFirstTranslate = harness.paint.matrixStack.current
    harness.paint.matrixTranslate(Float.MAX_VALUE, 0f)
    assertThat(harness.paint.matrixStack.current).isEqualTo(afterFirstTranslate)
    harness.paint.restore()

    // Scale + skew overflow and deep repeated 2x scaling never throw and preserve finite matrices.
    harness.paint.save()
    harness.paint.scale(2f, 2f)
    val afterScale = harness.paint.matrixStack.current
    harness.paint.matrixSkew(Float.MAX_VALUE, 0f)
    assertThat(harness.paint.matrixStack.current).isEqualTo(afterScale)
    repeat(150) { harness.paint.scale(2f, 2f) }
    assertThat(harness.paint.matrixStack.current.m00.isFinite()).isTrue()
    harness.paint.restore()
    assertThat(harness.paint.matrixStack.current).isEqualTo(baseline)
  }

  @Test
  fun textPlacement_nonIntegerMetrics_avoidsRowAndColumnDrift() {
    // 80x24 @ 1000x500 has cellPixelHeight = 20.833334f; row 3 (62.5f) previously fell to row 2.
    val metrics80x24 =
      TerminalMetrics.fromTerminalSize(80, 24, pixelWidth = 1000, pixelHeight = 500)
    val harness = createHarness(metrics80x24)
    val lines = (0 until 8).map { "Line$it" }
    harness.remoteContext.loadText(1, lines.joinToString("\n"))
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    val layout = layoutComplex(harness, textId = 1, maxLines = 10, maxSize = 1000f to 500f)
    harness.paint.drawComplexText(layout)
    for (row in lines.indices) {
      assertThat(rowText(harness.grid, row = row, startCol = 0, endCol = 5)).isEqualTo(lines[row])
    }

    // Stacked drawTextRun (simulating ColumnLayout translations) must place every row cleanly.
    harness.grid.reset()
    harness.paint.save()
    for (row in 0 until 8) {
      harness.remoteContext.loadText(10 + row, "Row$row")
      harness.paint.drawTextRun(10 + row, 0, -1, 0, -1, 0f, metrics80x24.cellPixelHeight, false)
      harness.paint.translate(0f, metrics80x24.cellPixelHeight)
    }
    harness.paint.restore()
    for (row in 0 until 8) {
      assertThat(rowText(harness.grid, row = row, startCol = 0, endCol = 4)).isEqualTo("Row$row")
    }

    // Column alignment on 13x7 @ 100x100 (cw=7.6923075f): xOffsetCells = 9 must land on col 9.
    val metrics13x7 = TerminalMetrics.fromTerminalSize(13, 7, pixelWidth = 100, pixelHeight = 100)
    val colHarness = createHarness(metrics13x7)
    colHarness.remoteContext.loadText(1, "0123456789\nJ")
    colHarness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    val rightLayout =
      layoutComplex(
        colHarness,
        textId = 1,
        alignment = CoreText.TEXT_ALIGN_RIGHT,
        maxLines = 4,
        maxSize = 100f to 100f,
      )
    colHarness.paint.drawComplexText(rightLayout)
    assertThat(colHarness.grid[9, 1].grapheme).isEqualTo("J")
    assertThat(colHarness.grid[8, 1]).isEqualTo(Cell.EMPTY)

    // Additional non-integer ratios: 7.3x14.3 and 10/3 x 50/3.
    assertThat(StandardPaintSupport.pxToCell(5 * 7.3f, 7.3f)).isEqualTo(5)
    assertThat(StandardPaintSupport.pxToCell(4 * 14.3f, 14.3f)).isEqualTo(4)
    assertThat(StandardPaintSupport.pxToCell(5 * (10f / 3f), 10f / 3f)).isEqualTo(5)
    assertThat(StandardPaintSupport.pxToCell(4 * (50f / 3f), 50f / 3f)).isEqualTo(4)

    // Negative control: genuine sub-cell pixel coordinates (7.5f on 8f cells) do NOT round up.
    val defaultHarness = createHarness(columns = 6, rows = 3)
    defaultHarness.remoteContext.loadText(1, "Z")
    defaultHarness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    defaultHarness.paint.drawTextRun(1, 0, -1, 0, -1, 7.5f, 31.5f, false)
    assertThat(defaultHarness.grid[0, 0].grapheme).isEqualTo("Z")
    assertThat(defaultHarness.grid[1, 0]).isEqualTo(Cell.EMPTY)
    assertThat(defaultHarness.grid[0, 1]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun textDrawing_singularScaleTransform_suppressesPainting() {
    val harness = createHarness(columns = 10, rows = 4)
    harness.remoteContext.loadText(1, "Run")
    harness.remoteContext.loadText(2, "Line1\nLine2")
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    val layout = layoutComplex(harness, textId = 2, maxLines = 4)

    // Negative controls: singular scales suppress both drawTextRun and drawComplexText.
    val singularScales = listOf(0f to 0f, 0f to 1f, 1f to 0f)
    for ((sx, sy) in singularScales) {
      val before = harness.grid.snapshot()
      harness.paint.save()
      harness.paint.scale(sx, sy)
      harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
      harness.paint.drawComplexText(layout)
      harness.paint.restore()
      assertThat(harness.grid.snapshot()).isEqualTo(before)
    }

    // Positive controls: non-singular unit and negative scales paint normally.
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
    assertThat(rowText(harness.grid, row = 0, startCol = 0, endCol = 3)).isEqualTo("Run")

    harness.paint.save()
    harness.paint.translate(16f, 16f)
    harness.paint.scale(-1f, 1f)
    harness.paint.drawComplexText(layout)
    harness.paint.restore()
    assertThat(rowText(harness.grid, row = 1, startCol = 2, endCol = 7)).isEqualTo("Line1")
    assertThat(rowText(harness.grid, row = 2, startCol = 2, endCol = 7)).isEqualTo("Line2")
  }

  @Test
  fun drawRectAndClip_singularRotatedOrSkewedMatrix_suppressesDrawAndPushesEmptyClip() {
    val harness = createHarness(columns = 10, rows = 6)
    val fill = TerminalColor.Rgb(0xFF33AA77.toInt())
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(0xFF33AA77.toInt())
    }
    val before = harness.grid.snapshot()

    // Rotated singular transform: rotate(45) + scale(0, 1) has det == 0 despite non-empty AABB.
    harness.paint.save()
    harness.paint.translate(32f, 16f)
    harness.paint.matrixRotate(45f, 0f, 0f)
    harness.paint.scale(0f, 1f)
    harness.paint.drawRect(0f, 0f, 32f, 32f)
    harness.paint.drawRoundRect(0f, 0f, 32f, 32f, 4f, 4f)
    assertThat(harness.grid.snapshot()).isEqualTo(before)
    harness.paint.clipRect(0f, 0f, 32f, 32f)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect.EMPTY)
    harness.paint.drawRect(0f, 0f, 32f, 32f)
    assertThat(harness.grid.snapshot()).isEqualTo(before)
    harness.paint.restore()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 10, 6))

    // Skewed singular transform: skew(1, 1) has det == 0 despite non-empty AABB.
    harness.paint.save()
    harness.paint.matrixSkew(1f, 1f)
    harness.paint.drawRect(0f, 0f, 32f, 32f)
    harness.paint.drawRoundRect(0f, 0f, 32f, 32f, 4f, 4f)
    assertThat(harness.grid.snapshot()).isEqualTo(before)
    harness.paint.clipRect(0f, 0f, 32f, 32f)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect.EMPTY)
    harness.paint.drawRect(0f, 0f, 32f, 32f)
    assertThat(harness.grid.snapshot()).isEqualTo(before)
    harness.paint.restore()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 10, 6))

    // roundedClipRect under singular transform also pushes EMPTY clip and restores cleanly.
    harness.paint.save()
    harness.paint.matrixSkew(1f, 1f)
    harness.paint.roundedClipRect(32f, 32f, 4f, 4f, 4f, 4f)
    assertThat(harness.grid.currentClip).isEqualTo(CellRect.EMPTY)
    harness.paint.restore()
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 10, 6))

    // Positive control: non-singular rotate(45) + scale(1, 1) draws normally after restore().
    harness.paint.save()
    harness.paint.translate(32f, 16f)
    harness.paint.matrixRotate(45f, 0f, 0f)
    harness.paint.scale(1f, 1f)
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    harness.paint.restore()
    assertThat(harness.grid[3, 1].fg == fill || harness.grid[3, 1].bg == fill).isTrue()
    assertThat(harness.grid[4, 1].fg == fill || harness.grid[4, 1].bg == fill).isTrue()
    assertThat(harness.grid[1, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[6, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[2, 0]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[2, 3]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawAndClip_float32RoundedSingularMatrices_suppressesDrawAndPushesEmptyClip() {
    val harness = createHarness(columns = 10, rows = 6)
    val fill = TerminalColor.Rgb(0xFF33AA77.toInt())
    harness.remoteContext.loadText(1, "Hi")
    harness.remoteContext.loadText(2, "Line1\nLine2")
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(0xFF33AA77.toInt())
    }
    val layout = layoutComplex(harness, textId = 2, maxLines = 4)
    val before = harness.grid.snapshot()

    val singularTransforms: List<StandardPaintContext.() -> Unit> =
      listOf(
        {
          matrixRotate(37f, 0f, 0f)
          scale(1f, 0f)
          matrixRotate(23f, 0f, 0f)
        },
        {
          matrixRotate(17f, 0f, 0f)
          scale(0f, 1f)
          matrixRotate(53f, 0f, 0f)
        },
        {
          matrixRotate(13f, 0f, 0f)
          matrixSkew(1f, 1f)
          matrixRotate(29f, 0f, 0f)
        },
        { matrixSkew(3f, 1f / 3f) },
      )

    for (applyTransform in singularTransforms) {
      harness.paint.save()
      harness.paint.translate(32f, 16f)
      harness.paint.applyTransform()
      harness.paint.drawRect(0f, 0f, 32f, 32f)
      harness.paint.drawRoundRect(0f, 0f, 32f, 32f, 4f, 4f)
      harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
      harness.paint.drawComplexText(layout)
      assertThat(harness.grid.snapshot()).isEqualTo(before)
      harness.paint.clipRect(0f, 0f, 32f, 32f)
      assertThat(harness.grid.currentClip).isEqualTo(CellRect.EMPTY)
      harness.paint.restore()
      assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 10, 6))
    }

    // Positive controls: scale-invariant tiny uniform/anisotropic scales remain non-singular.
    assertThat(StandardPaintSupport.isSingular(Matrix2D.IDENTITY.scale(1e-20f, 1e-20f))).isFalse()
    assertThat(StandardPaintSupport.isSingular(Matrix2D.IDENTITY.scale(1e-5f, 1f))).isFalse()

    harness.paint.save()
    harness.paint.scale(1e-3f, 1e-3f)
    harness.paint.drawRect(0f, 0f, 16_000f, 16_000f)
    harness.paint.restore()
    assertThat(harness.grid[0, 0].bg).isEqualTo(fill)
    assertThat(harness.grid[1, 0].bg).isEqualTo(fill)
    assertThat(harness.grid[2, 0]).isEqualTo(Cell.EMPTY)

    // Positive control: non-singular composed rotations draw rect and text cleanly.
    harness.paint.save()
    harness.paint.translate(32f, 16f)
    harness.paint.matrixRotate(37f, 0f, 0f)
    harness.paint.scale(1f, 1f)
    harness.paint.matrixRotate(23f, 0f, 0f)
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
    harness.paint.restore()
    assertThat(harness.grid[3, 1].fg == fill || harness.grid[3, 1].bg == fill).isTrue()
    assertThat(rowText(harness.grid, row = 1, startCol = 4, endCol = 6)).isEqualTo("Hi")
  }

  @Test
  fun drawTextRun_translucentForegroundOverRgbBackground_blendsOverCellBackground() {
    val harness = createHarness(columns = 10, rows = 3)
    val green = 0xFF00FF00.toInt()
    val blue = 0xFF0000FF.toInt()
    harness.remoteContext.loadText(1, "500  X")
    harness.remoteContext.loadText(2, "OK")

    // Paint an opaque green backdrop across cols 0..3, row 0; leave cols 4..9 default.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(green)
    }
    harness.paint.drawRect(0f, 0f, 32f, 16f)

    // Translucent blue text (alpha 0.3 -> 77 = 0x4D) spanning both RGB and Default backdrops.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(blue)
      setAlpha(0.3f)
    }
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)

    val translucentBlue = 0x4D0000FF
    val expectedBlended = TerminalColor.Rgb(ArgbBlending.over(translucentBlue, green))
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("5")
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(green))
    assertThat(harness.grid[0, 0].fg).isEqualTo(expectedBlended)
    assertThat(harness.grid[2, 0].grapheme).isEqualTo("0")
    assertThat(harness.grid[2, 0].fg).isEqualTo(expectedBlended)

    // Over TerminalColor.Default backdrop, translucent fg is preserved unblended.
    assertThat(harness.grid[5, 0].grapheme).isEqualTo("X")
    assertThat(harness.grid[5, 0].bg).isEqualTo(TerminalColor.Default)
    assertThat(harness.grid[5, 0].fg).isEqualTo(TerminalColor.Rgb(translucentBlue))

    // Negative control: opaque text over the RGB backdrop keeps its exact foreground color.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(blue)
      setAlpha(1f)
    }
    harness.paint.drawTextRun(2, 0, -1, 0, -1, 0f, 16f, false)
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("O")
    assertThat(harness.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(green))
  }

  @Test
  fun drawComplexText_translucentColorAlphaOverRgbBackground_blendsOverCellBackground() {
    val harness = createHarness(columns = 10, rows = 3)
    val red = 0xFFFF0000.toInt()
    val translucentBlue = 0x800000FF.toInt()
    harness.remoteContext.loadText(1, "Hi")

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(red)
    }
    harness.paint.drawRect(0f, 0f, 32f, 16f)

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(translucentBlue)
    }
    val layout = layoutComplex(harness, textId = 1, maxLines = 1)
    harness.paint.drawComplexText(layout)

    val expectedBlended = TerminalColor.Rgb(ArgbBlending.over(translucentBlue, red))
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("H")
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(harness.grid[0, 0].fg).isEqualTo(expectedBlended)
    assertThat(harness.grid[1, 0].grapheme).isEqualTo("i")
    assertThat(harness.grid[1, 0].fg).isEqualTo(expectedBlended)
  }

  @Test
  fun drawLine_crossingStrokesInSameCell_mergesBrailleDotsAndSolidFillStillCovers() {
    val harness = createHarness(columns = 6, rows = 3)
    val gray = 0xFF888888.toInt()
    val red = 0xFFFF0000.toInt()
    val green = 0xFF00FF00.toInt()

    // Horizontal stroke through center of cell (2, 1): cell x in [16, 24), y in [16, 32).
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(gray)
    }
    harness.paint.drawLine(0f, 22f, 48f, 22f)
    val horizMask = harness.grid[2, 1].grapheme[0].code - 0x2800
    assertThat(horizMask).isNotEqualTo(0)

    // Vertical translucent stroke crossing through the same cell (2, 1) over an RGB backdrop:
    // exercises StandardVectorDrawer.compositeVectorBraille -> buildVectorCell's merge branch.
    val backdrop = 0xFF000044.toInt()
    harness.grid[2, 1] = harness.grid[2, 1].copy(bg = TerminalColor.Rgb(backdrop))
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(red)
      setAlpha(0.5f)
    }
    harness.paint.drawLine(18f, 0f, 18f, 48f)
    val mergedMask = harness.grid[2, 1].grapheme[0].code - 0x2800
    // All horizontal dots must survive alongside the new vertical dots, with blended fg.
    assertThat(mergedMask and horizMask).isEqualTo(horizMask)
    assertThat(mergedMask).isGreaterThan(horizMask)
    assertThat(harness.grid[2, 1].fg)
      .isEqualTo(TerminalColor.Rgb(ArgbBlending.over(0x80FF0000.toInt(), backdrop)))
    assertThat(harness.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(backdrop))

    // Negative control: solid filled circle covering cell (2, 1) replaces Braille with solid bg.
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(green)
      setAlpha(1f)
    }
    harness.paint.drawCircle(20f, 24f, 20f)
    assertThat(harness.grid[2, 1].grapheme).isEqualTo(" ")
    assertThat(harness.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(green))
  }
}

private class TestSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
  override val grid: CellGrid = CellGrid(columns, rows)
  private val layers = mutableListOf<GraphicsLayer>()
  private var cursor: CursorState? = null

  override fun addGraphicsLayer(layer: GraphicsLayer) {
    layers.add(layer)
  }

  override fun setCursor(cursor: CursorState?) {
    this.cursor = cursor
  }

  override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot(), layers.toList(), cursor)
}

private class PaintContextHarness(
  val remoteContext: TerminalRemoteContext,
  val surface: TestSurfaceWriter,
  val paint: StandardPaintContext,
) {
  val grid: CellGrid
    get() = surface.grid

  fun applyPaint(configure: PaintBundle.() -> Unit) {
    val bundle = PaintBundle().apply(configure)
    paint.applyPaint(bundle)
  }
}

private fun createHarness(
  columns: Int,
  rows: Int,
): PaintContextHarness = createHarness(TerminalMetrics(columns = columns, rows = rows))

private fun createHarness(metrics: TerminalMetrics): PaintContextHarness {
  val remoteContext = TerminalRemoteContext()
  val surface = TestSurfaceWriter(metrics.columns, metrics.rows)
  val paint = StandardPaintContext(remoteContext, metrics, surface)
  return PaintContextHarness(remoteContext, surface, paint)
}

private fun layoutComplex(
  harness: PaintContextHarness,
  textId: Int,
  alignment: Int = CoreText.TEXT_ALIGN_LEFT,
  overflow: Int = CoreText.OVERFLOW_CLIP,
  maxLines: Int = 4,
  maxSize: Pair<Float, Float> = 80f to 64f,
  underline: Boolean = false,
): RcPlatformServices.ComputedTextLayout? =
  harness.paint.layoutComplexText(
    textId = textId,
    start = 0,
    end = -1,
    alignment = alignment,
    overflow = overflow,
    maxLines = maxLines,
    maxWidth = maxSize.first,
    maxHeight = maxSize.second,
    letterSpacing = 0f,
    lineHeightAdd = 0f,
    lineHeightMultiplier = 1f,
    lineBreakStrategy = 0,
    hyphenationFrequency = 0,
    justificationMode = 0,
    underline = underline,
    strikethrough = false,
    flags = 0,
  )

private fun buildCoreTextDocumentBuffer(): RemoteComposeBuffer {
  val apiLevel = CoreDocument.getDocumentApiLevel()
  val buffer = RemoteComposeBuffer(apiLevel)
  buffer.setVersion(
    apiLevel,
    CoreDocument.PROFILE,
    checkNotNull(Operations.getOperations(apiLevel, CoreDocument.PROFILE)),
  )
  buffer.addHeader(
    shortArrayOf(
      Header.DOC_WIDTH,
      Header.DOC_HEIGHT,
      Header.DOC_DENSITY_AT_GENERATION,
      Header.DOC_PROFILES,
    ),
    arrayOf<Any>(128, 96, 1f, CoreDocument.PROFILE),
  )
  buffer.addText(1, "Header")
  buffer.addText(2, "Long wrapped body content that must ellipsis cleanly")
  buffer.addRootStart()
  buffer.addColumnStart(10, -1, ColumnLayout.START, ColumnLayout.TOP, 0f)
  WidthModifierOperation.apply(buffer.buffer, DimensionModifierOperation.Type.EXACT.ordinal, 80f)
  HeightModifierOperation.apply(buffer.buffer, DimensionModifierOperation.Type.EXACT.ordinal, 64f)
  buffer.addModifierBackground(0.1f, 0.2f, 0.3f, 1.0f, 0)

  // Simple single-line CoreText exercising getTextBounds + drawTextRun.
  buffer.appendCoreText(
    textId = 1,
    color = 0xFFFFFFFF.toInt(),
    fontWeight = 700f,
    overflow = CoreText.OVERFLOW_CLIP,
    maxLines = 1,
  )
  buffer.addContainerEnd()

  // Multi-line CoreText with OVERFLOW_ELLIPSIS exercising layoutComplexText + drawComplexText.
  buffer.appendCoreText(
    textId = 2,
    color = 0xFF88EEFF.toInt(),
    fontWeight = 400f,
    overflow = CoreText.OVERFLOW_ELLIPSIS,
    maxLines = 2,
    underline = true,
  )
  WidthModifierOperation.apply(buffer.buffer, DimensionModifierOperation.Type.EXACT.ordinal, 80f)
  HeightModifierOperation.apply(buffer.buffer, DimensionModifierOperation.Type.EXACT.ordinal, 32f)
  buffer.addContainerEnd()

  buffer.addContainerEnd() // Column
  buffer.addContainerEnd() // Root
  return buffer
}

private fun RemoteComposeBuffer.appendCoreText(
  textId: Int,
  color: Int,
  fontWeight: Float,
  overflow: Int,
  maxLines: Int,
  underline: Boolean = false,
) {
  CoreText.apply(
    buffer,
    20 + textId,
    -1,
    textId,
    color,
    -1,
    16f,
    -1f,
    -1f,
    0,
    fontWeight,
    -1,
    CoreText.TEXT_ALIGN_LEFT,
    overflow,
    maxLines,
    0f,
    0f,
    1f,
    0,
    0,
    0,
    underline,
    false,
    null,
    null,
    false,
    0,
    -1,
  )
}

private fun rowText(grid: CellGrid, row: Int, startCol: Int, endCol: Int): String = buildString {
  for (col in startCol until endCol) {
    val cell = grid[col, row]
    if (!cell.isContinuation) {
      append(cell.grapheme)
    }
  }
}
