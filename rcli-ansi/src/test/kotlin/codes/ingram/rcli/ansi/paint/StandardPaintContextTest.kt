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

    // Negative controls: zero alpha, transparent ARGB, non-finite, zero-area, and inverted rects.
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
    harness.paint.drawRect(40f, 16f, 8f, 48f)

    assertThat(harness.grid.snapshot()).isEqualTo(snapshotBefore)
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
    val harness = createHarness(columns = 12, rows = 4)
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

    // Zero radii fall back to SHARP (or HEAVY when strokeWidth >= 3f).
    harness.paint.drawRoundRect(40f, 0f, 72f, 48f, 0f, 0f)
    assertThat(harness.grid[5, 0].grapheme).isEqualTo("┌")
    assertThat(harness.grid[8, 2].grapheme).isEqualTo("┘")

    // Negative control: non-finite radii produce a no-op.
    val snapshot = harness.grid.snapshot()
    harness.paint.drawRoundRect(0f, 0f, 96f, 64f, Float.NaN, 4f)
    harness.paint.drawRoundRect(0f, 0f, 96f, 64f, 4f, Float.POSITIVE_INFINITY)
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
    harness.paint.scale(2f, 1f)
    harness.paint.matrixRotate(90f, 0f, 0f)
    harness.paint.clipRect(-32f, -32f, 32f, 32f)
    harness.applyPaint { setColor(rotatedColor) }
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    harness.paint.restore() // pops nested saveLayer clip & transform
    harness.paint.restore() // pops BOTH clips pushed in outer save()

    // Negative control: outer clip must NOT leak to sibling draw outside cols 3..7, rows 2..4.
    assertThat(harness.grid.currentClip).isEqualTo(CellRect(0, 0, 12, 8))
    assertThat(harness.grid[2, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[3, 2].bg).isEqualTo(TerminalColor.Rgb(innerColor))
    assertThat(harness.grid[7, 2]).isEqualTo(Cell.EMPTY)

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

    // Non-finite transforms are ignored without mutating matrix state.
    harness.paint.translate(Float.NaN, 16f)
    harness.paint.scale(Float.POSITIVE_INFINITY, 1f)
    harness.paint.matrixRotate(Float.NaN, 0f, 0f)
    harness.paint.matrixSkew(0f, Float.NEGATIVE_INFINITY)
    assertThat(harness.paint.matrixStack.current).isEqualTo(Matrix2D.IDENTITY)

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
    val harness = createHarness(columns = 10, rows = 4)
    harness.remoteContext.loadText(1, "A日B")
    harness.remoteContext.loadText(2, "אבג!")
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }

    // Wide CJK occupies 2 columns with a trailing continuation cell.
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 16f, false)
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("A")
    assertThat(harness.grid[1, 0].grapheme).isEqualTo("日")
    assertThat(harness.grid[1, 0].displayWidth).isEqualTo(2)
    assertThat(harness.grid[2, 0].isContinuation).isTrue()
    assertThat(harness.grid[3, 0].grapheme).isEqualTo("B")

    // BiDi ordering: rtl = true places neutral '!' on the left; rtl = false keeps it on the right.
    harness.paint.drawTextRun(2, 0, -1, 0, -1, 0f, 32f, true)
    harness.paint.drawTextRun(2, 0, -1, 0, -1, 0f, 48f, false)
    assertThat(rowText(harness.grid, row = 1, startCol = 0, endCol = 4)).isEqualTo("!גבא")
    assertThat(rowText(harness.grid, row = 2, startCol = 0, endCol = 4)).isEqualTo("גבא!")

    // Negative control: text clipped to cols 0..3 does not leak into col 3+.
    harness.paint.save()
    harness.paint.clipRect(0f, 48f, 24f, 64f)
    harness.paint.drawTextRun(1, 0, -1, 0, -1, 0f, 64f, false)
    harness.paint.restore()
    assertThat(harness.grid[0, 3].grapheme).isEqualTo("A")
    assertThat(harness.grid[1, 3].grapheme).isEqualTo("日")
    assertThat(harness.grid[3, 3]).isEqualTo(Cell.EMPTY)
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

    // Negative controls: null layout and foreign ComputedTextLayout implementation are no-ops.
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
    assertThat(harness.grid.snapshot()).isEqualTo(snapshot)
  }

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
  }

  @Test
  fun drawRect_gradientPaintWithZeroAlpha_usesFirstStopAndRespectsAlpha() {
    val harness = createHarness(columns = 4, rows = 2)
    val stopColor = 0xFFAA22CC.toInt()
    harness.applyPaint {
      setLinearGradient(intArrayOf(stopColor, 0xFF000000.toInt()), 0, null, 0f, 0f, 32f, 0f, 0)
    }
    harness.paint.drawRect(0f, 0f, 16f, 16f)
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(stopColor))

    // Negative control: setting alpha = 0f suppresses gradient fills as well.
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawRect(16f, 0f, 32f, 16f)
    assertThat(harness.grid[2, 0]).isEqualTo(Cell.EMPTY)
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

private fun createHarness(columns: Int, rows: Int): PaintContextHarness {
  val metrics = TerminalMetrics(columns = columns, rows = rows)
  val remoteContext = TerminalRemoteContext()
  val surface = TestSurfaceWriter(columns, rows)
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
