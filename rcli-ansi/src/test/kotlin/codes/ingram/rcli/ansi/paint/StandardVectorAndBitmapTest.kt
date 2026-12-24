package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.RemotePathBase
import androidx.compose.remote.core.TouchListener
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.DrawBitmap
import androidx.compose.remote.core.operations.DrawCircle
import androidx.compose.remote.core.operations.DrawLine
import androidx.compose.remote.core.operations.DrawPath
import androidx.compose.remote.core.operations.DrawTextOnCircle
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.ArrayAccess
import androidx.compose.remote.core.operations.utilities.DataMap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StandardVectorDrawerTest {
  @Test
  fun drawLine_diagonalClippedAndNegativeControls_rendersBrailleWithinClipOnly() {
    val harness = createHarness(columns = 10, rows = 5)
    val bgColor = TerminalColor.Rgb(0xFF102030.toInt())
    val lineColor = 0xFF00FF88.toInt()
    harness.grid.clearClipped(Cell(grapheme = " ", bg = bgColor))

    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(lineColor)
    }
    harness.paint.save()
    harness.paint.clipRect(16f, 16f, 64f, 64f) // cols 2..8, rows 1..4
    harness.paint.drawLine(0f, 0f, 80f, 80f)
    harness.paint.restore()

    assertThat(countBrailleCells(harness.grid, CellRect(2, 1, 8, 4))).isGreaterThan(3)
    assertThat(countBrailleCells(harness.grid, CellRect(0, 0, 2, 5))).isEqualTo(0)
    assertThat(countBrailleCells(harness.grid, CellRect(8, 0, 10, 5))).isEqualTo(0)
    assertThat(harness.grid[2, 1].bg).isEqualTo(bgColor)
    assertThat(harness.grid[2, 1].fg).isEqualTo(TerminalColor.Rgb(lineColor))

    // Huge finite segment passing through viewport clips safely in Double precision.
    val hugeHarness = createHarness(columns = 6, rows = 4)
    hugeHarness.applyPaint { setColor(lineColor) }
    hugeHarness.paint.drawLine(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
    assertThat(countBrailleCells(hugeHarness.grid, CellRect(0, 0, 6, 4))).isGreaterThan(0)

    // Negative controls: NaN, Utils.asNan, Infinity, zero alpha, singular matrix.
    val snap = harness.grid.snapshot()
    harness.paint.drawLine(Float.NaN, 0f, 40f, 40f)
    harness.paint.drawLine(Utils.asNan(42), 0f, 40f, 40f)
    harness.paint.drawLine(0f, Float.POSITIVE_INFINITY, 40f, 40f)
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawLine(0f, 0f, 80f, 80f)
    harness.applyPaint { setAlpha(1f) }
    harness.paint.save()
    harness.paint.scale(0f, 1f)
    harness.paint.drawLine(0f, 0f, 80f, 80f)
    harness.paint.restore()
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawCircle_strokeFillAndNegativeControls_rendersExpectedBraille() {
    val strokeHarness = createHarness(columns = 12, rows = 6)
    val fillHarness = createHarness(columns = 12, rows = 6)
    val cyan = 0xFF00D4FF.toInt()

    strokeHarness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(cyan)
    }
    strokeHarness.paint.drawCircle(48f, 48f, 32f)

    fillHarness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(cyan)
    }
    fillHarness.paint.drawCircle(48f, 48f, 32f)

    // Center cell (col 6, row 3) is empty for stroke and filled for fill.
    assertThat(isBraille(strokeHarness.grid[6, 3].grapheme)).isFalse()
    assertThat(isBraille(fillHarness.grid[6, 3].grapheme)).isTrue()
    assertThat(countBrailleCells(fillHarness.grid, CellRect(0, 0, 12, 6)))
      .isGreaterThan(countBrailleCells(strokeHarness.grid, CellRect(0, 0, 12, 6)))

    // Negative controls: zero/negative radius, NaN, Inf, Utils.asNan, 0 alpha.
    val snap = strokeHarness.grid.snapshot()
    strokeHarness.paint.drawCircle(48f, 48f, 0f)
    strokeHarness.paint.drawCircle(48f, 48f, -10f)
    strokeHarness.paint.drawCircle(Float.NaN, 48f, 20f)
    strokeHarness.paint.drawCircle(48f, 48f, Utils.asNan(19))
    strokeHarness.paint.drawCircle(48f, Float.NEGATIVE_INFINITY, 20f)
    strokeHarness.applyPaint { setAlpha(0f) }
    strokeHarness.paint.drawCircle(48f, 48f, 32f)
    assertThat(strokeHarness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawOval_axisAlignedAndRotated_transformsGeometryCorrectly() {
    val unrotated = createHarness(columns = 14, rows = 8)
    val rotated = createHarness(columns = 14, rows = 8)
    val amber = 0xFFFFAA00.toInt()

    unrotated.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(amber)
    }
    // Wide oval centered at (56, 64): rx=40px (5 cols), ry=16px (1 row).
    unrotated.paint.drawOval(16f, 48f, 96f, 80f)

    rotated.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(amber)
    }
    rotated.paint.matrixRotate(90f, 56f, 64f)
    rotated.paint.drawOval(16f, 48f, 96f, 80f)

    // Unrotated oval reaches left col 2 (not top row 1); 90°-rotated reaches top row 1 (not col 2).
    assertThat(countBrailleCells(unrotated.grid, CellRect(2, 3, 4, 5))).isGreaterThan(0)
    assertThat(countBrailleCells(unrotated.grid, CellRect(5, 1, 9, 2))).isEqualTo(0)
    assertThat(countBrailleCells(rotated.grid, CellRect(5, 1, 9, 2))).isGreaterThan(0)
    assertThat(countBrailleCells(rotated.grid, CellRect(2, 3, 4, 5))).isEqualTo(0)

    // Negative controls: inverted and zero-area ovals.
    val snap = unrotated.grid.snapshot()
    unrotated.paint.drawOval(96f, 48f, 16f, 80f)
    unrotated.paint.drawOval(16f, 48f, 16f, 80f)
    unrotated.paint.drawOval(Float.NaN, 0f, 40f, 40f)
    assertThat(unrotated.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawArc_quadrantSweepAndNegativeControls_rendersExpectedQuadrant() {
    val harness = createHarness(columns = 12, rows = 6)
    val magenta = 0xFFFF44CC.toInt()
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(magenta)
    }
    // Circle bounds (16, 16)..(80, 80), center (48, 48) -> cell (6, 3). 0°..90° is bottom-right.
    harness.paint.drawArc(16f, 16f, 80f, 80f, 0f, 90f)

    assertThat(countBrailleCells(harness.grid, CellRect(6, 3, 11, 6))).isGreaterThan(0)
    assertThat(countBrailleCells(harness.grid, CellRect(1, 0, 5, 3))).isEqualTo(0)

    // Reflected horizontal scale mirrors 0°..90° into bottom-left quadrant.
    val reflected = createHarness(columns = 12, rows = 6)
    reflected.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(magenta)
    }
    reflected.paint.matrixScale(-1f, 1f, 48f, 48f)
    reflected.paint.drawArc(16f, 16f, 80f, 80f, 0f, 90f)
    assertThat(countBrailleCells(reflected.grid, CellRect(1, 3, 6, 6))).isGreaterThan(0)
    assertThat(countBrailleCells(reflected.grid, CellRect(7, 3, 11, 6))).isEqualTo(0)

    // Zero sweep and non-finite inputs are no-ops.
    val snap = harness.grid.snapshot()
    harness.paint.drawArc(16f, 16f, 80f, 80f, 0f, 0f)
    harness.paint.drawArc(16f, 16f, 80f, 80f, Float.NaN, 90f)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawSector_strokeAndFill_drawsPieWedgeMeetingCenter() {
    val strokeHarness = createHarness(columns = 16, rows = 8)
    val fillHarness = createHarness(columns = 16, rows = 8)
    val emerald = 0xFF22DD88.toInt()

    strokeHarness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(emerald)
    }
    strokeHarness.paint.drawSector(16f, 16f, 112f, 112f, 0f, 90f)

    fillHarness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(emerald)
    }
    fillHarness.paint.drawSector(16f, 16f, 112f, 112f, 0f, 90f)

    // Sector reaches center cell (8, 4), avoids opposite top-left quadrant, and fill > stroke.
    val quadrant = CellRect(8, 4, 15, 8)
    assertThat(isBraille(strokeHarness.grid[8, 4].grapheme)).isTrue()
    assertThat(countBrailleCells(strokeHarness.grid, CellRect(1, 0, 7, 4))).isEqualTo(0)
    assertThat(countBrailleCells(fillHarness.grid, quadrant))
      .isGreaterThan(countBrailleCells(strokeHarness.grid, quadrant))
    assertThat(countBrailleDots(fillHarness.grid, quadrant))
      .isGreaterThan(countBrailleDots(strokeHarness.grid, quadrant) * 2)

    // Zero sweep and inverted bounds are no-ops.
    val snap = strokeHarness.grid.snapshot()
    strokeHarness.paint.drawSector(16f, 16f, 112f, 112f, 0f, 0f)
    strokeHarness.paint.drawSector(112f, 16f, 16f, 112f, 0f, 90f)
    assertThat(strokeHarness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawPath_moveLineQuadConicCubicClose_decodesAllUpstreamVerbs() {
    val harness = createHarness(columns = 14, rows = 6)
    val color = 0xFF66CCFF.toInt()
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(color)
    }

    // Quadratic curve from (8, 80) arching up via control point (56, 0) to (104, 80).
    val quad =
      RemotePathBase().apply {
        moveTo(8f, 80f)
        quadTo(56f, 0f, 104f, 80f)
      }
    harness.context.loadPathData(10, 0, quad.createFloatArray())
    harness.paint.drawPath(10, 0f, 1f)

    // Midpoint at t=0.5 is (56, 40) => col 7, row 2 (well above chord y=80).
    assertThat(countBrailleCells(harness.grid, CellRect(6, 2, 9, 4))).isGreaterThan(0)

    // Conic (w=0.7071) + Cubic + Line + Close + post-Close line continuation.
    val multiHarness = createHarness(columns = 14, rows = 6)
    multiHarness.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    val complex =
      RemotePathBase().apply {
        moveTo(8f, 16f)
        conicTo(48f, 16f, 48f, 48f, 0.7071f)
        cubicTo(48f, 80f, 8f, 80f, 8f, 48f)
        lineTo(8f, 16f)
        close()
        lineTo(96f, 16f)
      }
    multiHarness.context.loadPathData(11, 0, complex.createFloatArray())
    multiHarness.paint.drawPath(11, 0f, 1f)

    // Closed lobe interior is filled AND post-CLOSE lineTo(96, 16) extends to right side cols
    // 9..11.
    assertThat(countBrailleCells(multiHarness.grid, CellRect(2, 2, 5, 4))).isGreaterThan(0)
    assertThat(countBrailleCells(multiHarness.grid, CellRect(9, 1, 12, 2))).isGreaterThan(0)
  }

  @Test
  fun drawPath_subPathTrimRange_drawsOnlyRequestedArcSlice() {
    val harness = createHarness(columns = 10, rows = 3)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFFFFFFFF.toInt())
    }
    val linePath =
      RemotePathBase().apply {
        moveTo(0f, 24f)
        lineTo(80f, 24f)
      }
    harness.context.loadPathData(20, 0, linePath.createFloatArray())

    // Slice [0.25, 0.75] covers x in [20, 60] => cols 2..7; cols 0..1 and 8..9 remain empty.
    harness.paint.drawPath(20, 0.25f, 0.75f)
    assertThat(countBrailleCells(harness.grid, CellRect(3, 1, 7, 2))).isGreaterThan(0)
    assertThat(countBrailleCells(harness.grid, CellRect(0, 0, 2, 3))).isEqualTo(0)
    assertThat(countBrailleCells(harness.grid, CellRect(8, 0, 10, 3))).isEqualTo(0)

    // Negative controls: inverted, out-of-range, and NaN trim bounds.
    val snap = harness.grid.snapshot()
    harness.paint.drawPath(20, 0.8f, 0.2f)
    harness.paint.drawPath(20, 0.5f, 0.5f)
    harness.paint.drawPath(20, 1.2f, 1.8f)
    harness.paint.drawPath(20, -0.5f, 0f)
    harness.paint.drawPath(20, Float.NaN, 1f)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun tweenPath_compatibleAndIncompatiblePaths_interpolatesOrRejectsCleanly() {
    val harness = createHarness(columns = 10, rows = 5)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFF88FF44.toInt())
    }
    val p1 =
      RemotePathBase()
        .apply {
          moveTo(8f, 16f)
          lineTo(72f, 16f)
        }
        .createFloatArray()
    val p2 =
      RemotePathBase()
        .apply {
          moveTo(8f, 48f)
          lineTo(72f, 48f)
        }
        .createFloatArray()
    val incompatible =
      RemotePathBase()
        .apply {
          moveTo(8f, 16f)
          quadTo(40f, 32f, 72f, 16f)
        }
        .createFloatArray()

    harness.context.loadPathData(1, 0, p1)
    harness.context.loadPathData(2, 0, p2)
    harness.context.loadPathData(3, 0, incompatible)

    harness.paint.tweenPath(out = 4, path1 = 1, path2 = 2, tween = 0.5f)
    val stored = harness.context.getPathData(4)
    assertThat(stored).isNotNull()
    assertThat(stored!![2]).isWithin(0.01f).of(32f)
    assertThat(stored[7]).isWithin(0.01f).of(32f)

    // Draw via drawPath(out) and verify row 2 (y=32) has dots while rows 1 and 3 do not.
    harness.paint.drawPath(4, 0f, 1f)
    assertThat(countBrailleCells(harness.grid, CellRect(1, 2, 9, 3))).isGreaterThan(0)
    assertThat(countBrailleCells(harness.grid, CellRect(0, 1, 10, 2))).isEqualTo(0)
    assertThat(countBrailleCells(harness.grid, CellRect(0, 3, 10, 4))).isEqualTo(0)

    // drawTweenPath renders identical midpoint directly.
    val directHarness = createHarness(columns = 10, rows = 5)
    directHarness.context.loadPathData(1, 0, p1)
    directHarness.context.loadPathData(2, 0, p2)
    directHarness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFF88FF44.toInt())
    }
    directHarness.paint.drawTweenPath(1, 2, 0.5f, 0f, 1f)
    assertThat(directHarness.grid.snapshot()).isEqualTo(harness.grid.snapshot())

    // Aliasing out == path1 succeeds; mismatched/missing/NaN tween does not overwrite out.
    harness.paint.tweenPath(out = 1, path1 = 1, path2 = 2, tween = 0.25f)
    assertThat(harness.context.getPathData(1)!![2]).isWithin(0.01f).of(24f)

    val beforeInvalid = harness.context.getPathData(4)!!.copyOf()
    harness.paint.tweenPath(out = 4, path1 = 1, path2 = 3, tween = 0.5f)
    harness.paint.tweenPath(out = 4, path1 = 1, path2 = 999, tween = 0.5f)
    harness.paint.tweenPath(out = 4, path1 = 1, path2 = 2, tween = Float.NaN)
    assertThat(harness.context.getPathData(4)).isEqualTo(beforeInvalid)
  }

  @Test
  fun combinePath_unionIntersectDifferenceAndInvalid_producesExpectedPaths() {
    val harness = createHarness(columns = 12, rows = 4)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFFFFCC00.toInt())
    }
    val leftLine =
      RemotePathBase()
        .apply {
          moveTo(8f, 24f)
          lineTo(32f, 24f)
        }
        .createFloatArray()
    val rightLine =
      RemotePathBase()
        .apply {
          moveTo(64f, 24f)
          lineTo(88f, 24f)
        }
        .createFloatArray()
    val overlapLine =
      RemotePathBase()
        .apply {
          moveTo(16f, 24f)
          lineTo(40f, 24f)
        }
        .createFloatArray()

    harness.context.loadPathData(1, 0, leftLine)
    harness.context.loadPathData(2, 0, rightLine)
    harness.context.loadPathData(3, 0, overlapLine)

    // UNION draws both disjoint segments.
    harness.paint.combinePath(10, 1, 2, PathCombine.OP_UNION)
    harness.paint.drawPath(10, 0f, 1f)
    assertThat(countBrailleCells(harness.grid, CellRect(1, 1, 5, 2))).isGreaterThan(0)
    assertThat(countBrailleCells(harness.grid, CellRect(8, 1, 12, 2))).isGreaterThan(0)

    // INTERSECT of disjoint paths produces empty path; overlapping paths remain non-empty.
    harness.paint.combinePath(11, 1, 2, PathCombine.OP_INTERSECT)
    assertThat(harness.context.getPathData(11)).isEmpty()
    harness.paint.combinePath(12, 1, 3, PathCombine.OP_INTERSECT)
    assertThat(harness.context.getPathData(12)).isNotEmpty()

    // DIFFERENCE preserves path1; REVERSE_DIFFERENCE preserves path2.
    harness.paint.combinePath(13, 1, 2, PathCombine.OP_DIFFERENCE)
    assertThat(harness.context.getPathData(13)).isEqualTo(leftLine)
    harness.paint.combinePath(14, 1, 2, PathCombine.OP_REVERSE_DIFFERENCE)
    assertThat(harness.context.getPathData(14)).isEqualTo(rightLine)

    // Unknown op and missing path ID are safe no-ops.
    harness.paint.combinePath(13, 1, 2, 99.toByte())
    harness.paint.combinePath(13, 1, 999, PathCombine.OP_UNION)
    assertThat(harness.context.getPathData(13)).isEqualTo(leftLine)
  }

  @Test
  fun drawPath_malformedAndAdversarialStreams_safelyNoOps() {
    val harness = createHarness(columns = 8, rows = 4)
    harness.applyPaint { setColor(0xFFFFFFFF.toInt()) }
    val snap = harness.grid.snapshot()

    val malformedStreams =
      listOf(
        floatArrayOf(PathData.MOVE_NAN, 10f), // truncated MOVE
        floatArrayOf(PathData.LINE_NAN, 0f, 0f, 10f), // truncated LINE
        floatArrayOf(PathData.QUADRATIC_NAN, 0f, 0f, 10f, 10f), // truncated QUAD
        floatArrayOf(PathData.CONIC_NAN, 0f, 0f, 10f, 10f, 20f, 20f, -0.5f), // negative weight
        floatArrayOf(PathData.CUBIC_NAN, 0f, 0f, 1f, 2f, 3f, 4f, 5f), // truncated CUBIC
        floatArrayOf(Utils.asNan(99), 10f, 20f), // unknown verb
        floatArrayOf(123f, 10f, 20f), // non-NaN verb token
        floatArrayOf(PathData.MOVE_NAN, Float.NaN, 10f), // NaN coord
        floatArrayOf(PathData.MOVE_NAN, 10f, Float.POSITIVE_INFINITY), // Inf coord
        FloatArray(100_001) { PathData.DONE_NAN }, // exceeds MAX_PATH_FLOATS
      )

    malformedStreams.forEachIndexed { index, stream ->
      val id = 500 + index
      harness.context.loadPathData(id, 0, stream)
      harness.paint.drawPath(id, 0f, 1f)
    }
    // Missing path ID also no-ops cleanly.
    harness.paint.drawPath(9999, 0f, 1f)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawTextOnPath_validAndInvalidInputs_anchorsTextWithOffsetsAndClip() {
    val harness = createHarness(columns = 12, rows = 4)
    val textColor = 0xFF00FFAA.toInt()
    harness.context.loadText(1, "OK")
    val anchorPath =
      RemotePathBase()
        .apply {
          moveTo(16f, 32f)
          lineTo(80f, 32f)
        }
        .createFloatArray()
    harness.context.loadPathData(2, 0, anchorPath)

    harness.applyPaint { setColor(textColor) }
    // Anchor (16, 32) + offset (8, 0) => x=24 (col 3), baseline y=32 => top y=16 (row 1).
    harness.paint.drawTextOnPath(1, 2, 8f, 0f)
    assertThat(harness.grid[3, 1].grapheme).isEqualTo("O")
    assertThat(harness.grid[4, 1].grapheme).isEqualTo("K")
    assertThat(harness.grid[3, 1].fg).isEqualTo(TerminalColor.Rgb(textColor))

    // Clip restricts output; missing text/path, NaN offsets, and 0-alpha are no-ops.
    val snap = harness.grid.snapshot()
    harness.paint.drawTextOnPath(999, 2, 0f, 0f)
    harness.paint.drawTextOnPath(1, 999, 0f, 0f)
    harness.paint.drawTextOnPath(1, 2, Float.NaN, 0f)
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawTextOnPath(1, 2, 0f, 0f)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawTextOnCircle_alignmentPlacementAndGuards_anchorsTextCorrectly() {
    val harness = createHarness(columns = 20, rows = 6)
    val fg = 0xFFFF8844.toInt()
    harness.context.loadText(1, "ABCD")
    harness.applyPaint { setColor(fg) }

    // Center (80, 48), radius 16, angle 0° => anchor (96, 48). CENTER shifts left by 2 cols (16px).
    harness.paint.drawTextOnCircle(
      textId = 1,
      centerX = 80f,
      centerY = 48f,
      radius = 16f,
      startAngle = 0f,
      warpRadiusOffset = 0f,
      alignment = DrawTextOnCircle.Alignment.CENTER.ordinal,
      placement = DrawTextOnCircle.Placement.OUTSIDE.ordinal,
    )
    // OUTSIDE baseline at y=48 => row 2; x = 96 - 16 = 80 => col 10..13.
    assertThat(rowText(harness.grid, row = 2, fromCol = 10, toCol = 14)).isEqualTo("ABCD")

    // INSIDE placement puts top at y=48 => row 3; END alignment shifts left by 4 cols (32px).
    harness.paint.drawTextOnCircle(
      textId = 1,
      centerX = 80f,
      centerY = 48f,
      radius = 16f,
      startAngle = 0f,
      warpRadiusOffset = 0f,
      alignment = DrawTextOnCircle.Alignment.END.ordinal,
      placement = DrawTextOnCircle.Placement.INSIDE.ordinal,
    )
    assertThat(rowText(harness.grid, row = 3, fromCol = 8, toCol = 12)).isEqualTo("ABCD")

    // Negative controls: negative radius, NaN/Inf, Utils.asNan, singular matrix, 0 alpha.
    val snap = harness.grid.snapshot()
    harness.paint.drawTextOnCircle(1, 80f, 48f, -1f, 0f, 0f, 0, 0)
    harness.paint.drawTextOnCircle(1, Float.NaN, 48f, 16f, 0f, 0f, 0, 0)
    harness.paint.drawTextOnCircle(1, 80f, 48f, Utils.asNan(7), 0f, 0f, 0, 0)
    harness.paint.save()
    harness.paint.scale(0f, 0f)
    harness.paint.drawTextOnCircle(1, 80f, 48f, 16f, 0f, 0f, 0, 0)
    harness.paint.restore()
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawTextOnCircle(1, 80f, 48f, 16f, 0f, 0f, 0, 0)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }
}

class HalfBlockBitmapDrawerTest {
  @Test
  fun drawBitmap_fullRectTwoRowPixels_encodesUpperHalfBlockAndSolidSpace() {
    val harness = createHarness(columns = 4, rows = 2)
    val red = 0xFFFF0000.toInt()
    val green = 0xFF00FF00.toInt()
    val blue = 0xFF0000FF.toInt()
    // 2x2 bitmap: col 0 has Red over Blue (half-block ▀); col 1 has Green over Green (solid space).
    loadRawBitmap(
      harness.context,
      id = 1,
      width = 2,
      height = 2,
      intArrayOf(red, green, blue, green),
    )

    // Draw into (8, 0)..(24, 16) => cols 1..3, row 0 on 8x16 cells.
    harness.paint.drawBitmap(1, 8f, 0f, 24f, 16f)

    assertThat(harness.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[1, 0].grapheme).isEqualTo("\u2580")
    assertThat(harness.grid[1, 0].fg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(harness.grid[1, 0].bg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(harness.grid[2, 0].grapheme).isEqualTo(" ")
    assertThat(harness.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(green))
    assertThat(harness.grid[3, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun drawBitmap_sourceSubRectAndScaling_samplesClampedRegionOnly() {
    val harness = createHarness(columns = 4, rows = 2)
    val r = 0xFFFF0000.toInt()
    val g = 0xFF00FF00.toInt()
    val b = 0xFF0000FF.toInt()
    val y = 0xFFFFFF00.toInt()
    // 4x4 bitmap with 4 distinct 2x2 quadrants: TL=R, TR=G, BL=B, BR=Y.
    val pixels =
      intArrayOf(
        r,
        r,
        g,
        g,
        r,
        r,
        g,
        g,
        b,
        b,
        y,
        y,
        b,
        b,
        y,
        y,
      )
    loadRawBitmap(harness.context, id = 5, width = 4, height = 4, pixels)

    // Crop strictly to bottom-right quadrant (2, 2)..(4, 4) and scale into cols 1..3, rows 0..2.
    harness.paint.drawBitmap(
      id = 5,
      srcLeft = 2,
      srcTop = 2,
      srcRight = 4,
      srcBottom = 4,
      dstLeft = 8,
      dstTop = 0,
      dstRight = 24,
      dstBottom = 32,
      cdId = 0,
    )
    for (row in 0 until 2) {
      for (col in 1 until 3) {
        assertThat(harness.grid[col, row].bg).isEqualTo(TerminalColor.Rgb(y))
      }
    }

    // Clamped out-of-bounds src (-4, -4)..(2, 2) clamps to TL (0, 0)..(2, 2) = Red at col 0, row 0.
    harness.paint.drawBitmap(5, -4, -4, 2, 2, 0, 0, 8, 16, 0)
    assertThat(harness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(r))

    // Completely out-of-bounds or inverted src/dst are safe no-ops.
    val snap = harness.grid.snapshot()
    harness.paint.drawBitmap(5, 10, 10, 20, 20, 0, 0, 32, 32, 0)
    harness.paint.drawBitmap(5, 3, 0, 1, 4, 0, 0, 32, 32, 0)
    harness.paint.drawBitmap(5, 0, 0, 4, 4, 24, 0, 8, 16, 0)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawBitmap_alphaTransparencyAndBlending_preservesAndBlendsBackground() {
    val harness = createHarness(columns = 5, rows = 1)
    val bgBlue = TerminalColor.Rgb(0xFF0000FF.toInt())
    harness.grid.clearClipped(
      Cell(grapheme = "X", fg = TerminalColor.Rgb(0xFFFFFFFF.toInt()), bg = bgBlue),
    )

    val transparent = 0x00FF0000
    val opaqueRed = 0xFFFF0000.toInt()
    val opaqueGreen = 0xFF00FF00.toInt()
    val halfRed = 0x80FF0000.toInt()
    // 4x2 bitmap across cols 0..4:
    // col 0: fully transparent (top=0, bot=0) => cell untouched ("X" on blue)
    // col 1: top opaque red, bot transparent => ▀ fg=red, bg=blue
    // col 2: top transparent, bot opaque green => ▄ fg=green, bg=blue
    // col 3: top 50% red, bot 50% red => blended purple over blue
    val pixels =
      intArrayOf(
        transparent,
        opaqueRed,
        transparent,
        halfRed,
        transparent,
        transparent,
        opaqueGreen,
        halfRed,
      )
    loadRawBitmap(harness.context, id = 9, width = 4, height = 2, pixels)

    harness.paint.drawBitmap(9, 0f, 0f, 32f, 16f)

    // Col 0 untouched.
    assertThat(harness.grid[0, 0].grapheme).isEqualTo("X")
    assertThat(harness.grid[0, 0].bg).isEqualTo(bgBlue)
    // Col 1 top half red, bottom preserved blue.
    assertThat(harness.grid[1, 0].grapheme).isEqualTo("\u2580")
    assertThat(harness.grid[1, 0].fg).isEqualTo(TerminalColor.Rgb(opaqueRed))
    assertThat(harness.grid[1, 0].bg).isEqualTo(bgBlue)
    // Col 2 bottom half green, top preserved blue.
    assertThat(harness.grid[2, 0].grapheme).isEqualTo("\u2584")
    assertThat(harness.grid[2, 0].fg).isEqualTo(TerminalColor.Rgb(opaqueGreen))
    assertThat(harness.grid[2, 0].bg).isEqualTo(bgBlue)
    // Col 3 blended 50% red over blue => (128, 0, 127).
    val blended = harness.grid[3, 0].bg as TerminalColor.Rgb
    assertThat(blended.red).isIn(127..128)
    assertThat(blended.green).isEqualTo(0)
    assertThat(blended.blue).isIn(127..128)

    // Paint alpha == 0f is a complete no-op.
    val snap = harness.grid.snapshot()
    harness.applyPaint { setAlpha(0f) }
    harness.paint.drawBitmap(9, 0f, 0f, 40f, 16f)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawBitmap_transformsClipNonIntegerMetricsAndNegativeControls_behavesAccurately() {
    val metrics =
      TerminalMetrics(columns = 6, rows = 4, cellPixelWidth = 7.5f, cellPixelHeight = 15.5f)
    val harness = createHarness(columns = 6, rows = 4, metrics = metrics)
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    loadRawBitmap(harness.context, id = 12, width = 2, height = 1, intArrayOf(red, blue))

    // Clip to col 2..4, row 1..2; draw translated + scaled bitmap.
    harness.paint.save()
    harness.paint.clipRect(15f, 15.5f, 30f, 31f)
    harness.paint.translate(15f, 15.5f)
    harness.paint.drawBitmap(12, 0f, 0f, 15f, 15.5f)
    harness.paint.restore()

    assertThat(harness.grid[2, 1].bg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(harness.grid[3, 1].bg).isEqualTo(TerminalColor.Rgb(blue))
    assertThat(harness.grid[1, 1]).isEqualTo(Cell.EMPTY)
    assertThat(harness.grid[4, 1]).isEqualTo(Cell.EMPTY)

    // 90° rotation around (15, 15.5) turns horizontal [red, blue] into vertical [red over blue].
    val rotHarness = createHarness(columns = 4, rows = 4)
    loadRawBitmap(rotHarness.context, id = 12, width = 2, height = 1, intArrayOf(red, blue))
    rotHarness.paint.matrixRotate(90f, 8f, 8f)
    rotHarness.paint.drawBitmap(12, 0f, 0f, 16f, 16f)
    assertThat(rotHarness.grid[0, 0].grapheme).isEqualTo("\u2580")
    assertThat(rotHarness.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(red))
    assertThat(rotHarness.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(blue))

    // Huge Int.MIN_VALUE..Int.MAX_VALUE dst rect does not overflow or OOM.
    val hugeHarness = createHarness(columns = 2, rows = 1)
    loadRawBitmap(hugeHarness.context, id = 12, width = 2, height = 1, intArrayOf(red, blue))
    hugeHarness.paint.drawBitmap(
      12,
      0,
      0,
      2,
      1,
      Int.MIN_VALUE,
      Int.MIN_VALUE,
      Int.MAX_VALUE,
      Int.MAX_VALUE,
      0,
    )
    assertThat(hugeHarness.grid[0, 0].bg).isNotEqualTo(TerminalColor.Default)

    // Negative controls: singular matrix, missing bitmap, non-TerminalRemoteContext.
    val snap = harness.grid.snapshot()
    harness.paint.save()
    harness.paint.scale(0f, 1f)
    harness.paint.drawBitmap(12, 0f, 0f, 30f, 30f)
    harness.paint.restore()
    harness.paint.drawBitmap(999, 0f, 0f, 30f, 30f)
    assertThat(harness.grid.snapshot()).isEqualTo(snap)

    val nonTerminalSurface = VectorTestSurfaceWriter(4, 2)
    val nonTerminalPaint =
      StandardPaintContext(MinimalRemoteContext(), TerminalMetrics(4, 2), nonTerminalSurface)
    nonTerminalPaint.drawBitmap(12, 0f, 0f, 16f, 16f)
    assertThat(nonTerminalSurface.grid[0, 0]).isEqualTo(Cell.EMPTY)
  }

  @Test
  fun standardPaintContext_wireBufferVectorAndBitmapDocument_rendersEndToEnd() {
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
    // Register 2x2 raw ARGB bitmap (id=100) and a triangle path (id=101).
    val rawPixels =
      argbToBigEndianBytes(
        intArrayOf(
          0xFFFF0000.toInt(),
          0xFF00FF00.toInt(),
          0xFF0000FF.toInt(),
          0xFFFFFF00.toInt(),
        ),
      )
    BitmapData.apply(
      buffer.buffer,
      100,
      BitmapData.TYPE_RAW8888,
      2.toShort(),
      BitmapData.ENCODING_INLINE,
      2.toShort(),
      rawPixels,
    )
    val triangle =
      RemotePathBase()
        .apply {
          moveTo(72f, 16f)
          lineTo(112f, 80f)
          lineTo(48f, 80f)
          close()
        }
        .createFloatArray()
    PathData.apply(buffer.buffer, 101, triangle)
    DrawBitmap.apply(buffer.buffer, 100, 8f, 16f, 24f, 32f, 0)
    DrawCircle.apply(buffer.buffer, 32f, 64f, 16f)
    DrawLine.apply(buffer.buffer, 0f, 88f, 120f, 88f)
    DrawPath.apply(buffer.buffer, 101)

    val bytes = buffer.buffer.buffer.copyOf(buffer.buffer.size)
    val document = CoreDocument(RemoteClock.SYSTEM)
    document.initFromBuffer(RemoteComposeBuffer.fromInputStream(bytes.inputStream()))

    val context = TerminalRemoteContext(RemoteClock.SYSTEM)
    val surface = VectorTestSurfaceWriter(columns = 16, rows = 6)
    val paintContext = StandardPaintContext(context, TerminalMetrics(16, 6), surface)
    context.paintContext = paintContext
    document.initializeContext(context)
    document.paint(context, Theme.UNSPECIFIED)

    // Bitmap rendered at cols 1..3, row 1 using half-blocks.
    assertThat(surface.grid[1, 1].grapheme).isEqualTo("\u2580")
    assertThat(surface.grid[1, 1].fg).isEqualTo(TerminalColor.Rgb(0xFFFF0000.toInt()))
    assertThat(surface.grid[1, 1].bg).isEqualTo(TerminalColor.Rgb(0xFF0000FF.toInt()))
    // Circle, line, and triangle path produced Braille cells in their respective regions.
    assertThat(countBrailleCells(surface.grid, CellRect(2, 3, 6, 5))).isGreaterThan(0)
    assertThat(countBrailleCells(surface.grid, CellRect(6, 1, 15, 6))).isGreaterThan(0)
    assertThat(countBrailleCells(surface.grid, CellRect(0, 5, 16, 6))).isGreaterThan(0)
  }
}

private fun createHarness(
  columns: Int,
  rows: Int,
  metrics: TerminalMetrics = TerminalMetrics(columns, rows),
): VectorPaintHarness {
  val context = TerminalRemoteContext(RemoteClock.SYSTEM)
  val surface = VectorTestSurfaceWriter(columns, rows)
  val paint = StandardPaintContext(context, metrics, surface)
  context.paintContext = paint
  return VectorPaintHarness(context, surface, paint)
}

private fun loadRawBitmap(
  context: TerminalRemoteContext,
  id: Int,
  width: Int,
  height: Int,
  argb: IntArray,
) {
  context.loadBitmap(
    id,
    BitmapData.ENCODING_INLINE,
    BitmapData.TYPE_RAW8888,
    width,
    height,
    argbToBigEndianBytes(argb),
  )
}

private fun argbToBigEndianBytes(argb: IntArray): ByteArray {
  val out = ByteArray(argb.size * 4)
  for (i in argb.indices) {
    val px = argb[i]
    val o = i * 4
    out[o] = ((px ushr 24) and 0xFF).toByte()
    out[o + 1] = ((px ushr 16) and 0xFF).toByte()
    out[o + 2] = ((px ushr 8) and 0xFF).toByte()
    out[o + 3] = (px and 0xFF).toByte()
  }
  return out
}

private fun isBraille(grapheme: String): Boolean =
  grapheme.length == 1 && grapheme[0].code in 0x2801..0x28FF

private fun countBrailleCells(grid: CellGrid, rect: CellRect): Int {
  var count = 0
  for (row in rect.top until rect.bottom) {
    for (col in rect.left until rect.right) {
      if (isBraille(grid[col, row].grapheme)) count++
    }
  }
  return count
}

private fun countBrailleDots(grid: CellGrid, rect: CellRect): Int {
  var dots = 0
  for (row in rect.top until rect.bottom) {
    for (col in rect.left until rect.right) {
      val grapheme = grid[col, row].grapheme
      if (isBraille(grapheme)) {
        dots += Integer.bitCount(grapheme[0].code - 0x2800)
      }
    }
  }
  return dots
}

private fun rowText(grid: CellGrid, row: Int, fromCol: Int, toCol: Int): String = buildString {
  for (col in fromCol until toCol) append(grid[col, row].grapheme)
}

private class VectorPaintHarness(
  val context: TerminalRemoteContext,
  val surface: VectorTestSurfaceWriter,
  val paint: StandardPaintContext,
) {
  val grid: CellGrid
    get() = surface.grid

  fun applyPaint(configure: PaintBundle.() -> Unit) {
    val bundle = PaintBundle()
    bundle.configure()
    paint.applyPaint(bundle)
  }
}

private class VectorTestSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
  override val grid: CellGrid = CellGrid(columns, rows)
  private var cursorState: CursorState? = null

  override fun setCursor(cursor: CursorState?) {
    cursorState = cursor
  }

  override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

  override fun buildFrame(): TerminalFrame =
    TerminalFrame(grid.snapshot(), emptyList(), cursorState)
}

@Suppress("TooManyFunctions") // Minimal non-TerminalRemoteContext stub for negative-control test
private class MinimalRemoteContext : RemoteContext(RemoteClock.SYSTEM) {
  override fun loadPathData(instanceId: Int, winding: Int, floatPath: FloatArray) = Unit

  override fun getPathData(instanceId: Int): FloatArray? = null

  override fun loadVariableName(varName: String, varId: Int, varType: Int) = Unit

  override fun loadColor(id: Int, color: Int) = Unit

  override fun setNamedColorOverride(colorName: String, color: Int) = Unit

  override fun setNamedStringOverride(stringName: String, value: String) = Unit

  override fun clearNamedStringOverride(stringName: String) = Unit

  override fun setNamedBooleanOverride(booleanName: String, value: Boolean) = Unit

  override fun clearNamedBooleanOverride(booleanName: String) = Unit

  override fun setNamedIntegerOverride(integerName: String, value: Int) = Unit

  override fun clearNamedIntegerOverride(integerName: String) = Unit

  override fun setNamedFloatOverride(floatName: String, value: Float) = Unit

  override fun clearNamedFloatOverride(floatName: String) = Unit

  override fun setNamedLong(name: String, value: Long) = Unit

  override fun setNamedDataOverride(dataName: String, value: Any) = Unit

  override fun clearNamedDataOverride(dataName: String) = Unit

  override fun addCollection(id: Int, collection: ArrayAccess) = Unit

  override fun putDataMap(id: Int, map: DataMap) = Unit

  override fun getDataMap(id: Int): DataMap? = null

  override fun runAction(id: Int, metadata: String) = Unit

  override fun runNamedAction(id: Int, value: Any?) = Unit

  override fun putObject(id: Int, value: Any) = Unit

  override fun getObject(id: Int): Any? = null

  override fun hapticEffect(type: Int) = Unit

  override fun loadBitmap(
    imageId: Int,
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    bitmap: ByteArray,
  ) = Unit

  override fun loadText(id: Int, text: String) = Unit

  override fun getText(id: Int): String? = null

  override fun loadFloat(id: Int, value: Float) = Unit

  override fun overrideFloat(id: Int, value: Float) = Unit

  override fun loadInteger(id: Int, value: Int) = Unit

  override fun overrideInteger(id: Int, value: Int) = Unit

  override fun overrideText(id: Int, valueId: Int) = Unit

  override fun loadAnimatedFloat(id: Int, animatedFloat: FloatExpression) = Unit

  override fun loadShader(id: Int, value: ShaderData) = Unit

  override fun getFloat(id: Int): Float = 0f

  override fun getInteger(id: Int): Int = 0

  override fun getLong(id: Int): Long = 0L

  override fun getColor(id: Int): Int = 0

  override fun listensTo(id: Int, variableSupport: VariableSupport) = Unit

  override fun updateOps(): Int = 0

  override fun getShader(id: Int): ShaderData? = null

  override fun addClickArea(
    id: Int,
    contentDescriptionId: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    metadataId: Int,
  ) = Unit

  override fun addTouchListener(touchListener: TouchListener) = Unit
}
