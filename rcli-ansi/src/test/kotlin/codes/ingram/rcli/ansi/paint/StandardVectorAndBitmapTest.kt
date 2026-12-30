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
import codes.ingram.rcli.ansi.canvas.BrailleCanvas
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
import kotlin.math.pow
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

    // Huge finite segments clip in BigDecimal precision and span the entire viewport/clip.
    val hugeHarness = createHarness(columns = 6, rows = 4)
    hugeHarness.applyPaint { setColor(lineColor) }
    hugeHarness.paint.drawLine(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
    assertThat(countBrailleCells(hugeHarness.grid, CellRect(0, 0, 6, 4))).isAtLeast(4)
    assertThat(countBrailleCells(hugeHarness.grid, CellRect(0, 0, 2, 2))).isGreaterThan(0)
    assertThat(countBrailleCells(hugeHarness.grid, CellRect(4, 2, 6, 4))).isGreaterThan(0)

    val horizHarness = createHarness(columns = 10, rows = 5)
    horizHarness.applyPaint { setColor(lineColor) }
    horizHarness.paint.save()
    horizHarness.paint.clipRect(32f, 16f, 80f, 64f) // cols 4..10, rows 1..4
    horizHarness.paint.drawLine(-Float.MAX_VALUE, 32f, Float.MAX_VALUE, 32f)
    horizHarness.paint.restore()
    assertThat(countBrailleCells(horizHarness.grid, CellRect(4, 2, 10, 3))).isEqualTo(6)
    assertThat(countBrailleCells(horizHarness.grid, CellRect(0, 0, 4, 5))).isEqualTo(0)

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

    // Center cell (col 6, row 3) is empty for stroke and solid-filled for fill.
    assertThat(isBraille(strokeHarness.grid[6, 3].grapheme)).isFalse()
    assertThat(fillHarness.grid[6, 3]).isEqualTo(Cell(grapheme = " ", bg = TerminalColor.Rgb(cyan)))
    assertThat(countVectorCells(fillHarness.grid, CellRect(0, 0, 12, 6)))
      .isGreaterThan(countVectorCells(strokeHarness.grid, CellRect(0, 0, 12, 6)))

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
    assertThat(countVectorCells(fillHarness.grid, quadrant))
      .isGreaterThan(countVectorCells(strokeHarness.grid, quadrant))
    assertThat(countBrailleDots(fillHarness.grid, quadrant))
      .isGreaterThan(countBrailleDots(strokeHarness.grid, quadrant) * 2)

    // Zero sweep and inverted bounds are no-ops.
    val snap = strokeHarness.grid.snapshot()
    strokeHarness.paint.drawSector(16f, 16f, 112f, 112f, 0f, 0f)
    strokeHarness.paint.drawSector(112f, 16f, 16f, 112f, 0f, 90f)
    assertThat(strokeHarness.grid.snapshot()).isEqualTo(snap)
  }

  @Test
  fun drawLine_exactBinaryHugeAndSuperScaledCoords_spansFullViewport() {
    val color = 0xFF00FF88.toInt()

    // Exact binary BigDecimal(double): translated (-2e20, 0) -> (0, 2e20) maps to y = x.
    val translated = createHarness(columns = 10, rows = 5)
    translated.applyPaint { setColor(color) }
    translated.paint.translate(1e20f, -1e20f)
    translated.paint.drawLine(-2e20f, 0f, 0f, 2e20f)
    assertThat(brailleColumnSpan(translated.grid)).isAtLeast(5)
    assertThat(countBrailleCells(translated.grid, CellRect(0, 0, 2, 2))).isGreaterThan(0)
    assertThat(countBrailleCells(translated.grid, CellRect(8, 3, 10, 5))).isGreaterThan(0)

    // Direct BrailleCanvas exact binary clipping along y = 2x through (0, 0).
    val canvas = BrailleCanvas(columns = 10, rows = 5)
    canvas.drawLine(-1e20f, -2e20f, 2e20f, 4e20f)
    assertThat(canvas.getDot(0, 0)).isTrue()
    assertThat(canvas.getDot(5, 10)).isTrue()
    assertThat(canvas.getDot(9, 18)).isTrue()
    assertThat(canvas.getDot(18, 0)).isFalse()

    // Super-huge scale * coord > 10^64 requires 160-digit MathContext precision.
    val superDiag = createHarness(columns = 10, rows = 5)
    superDiag.applyPaint { setColor(color) }
    superDiag.paint.scale(1e30f, 1e30f)
    superDiag.paint.drawLine(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
    assertThat(brailleColumnSpan(superDiag.grid)).isAtLeast(5)

    val superHoriz = createHarness(columns = 10, rows = 5)
    superHoriz.applyPaint { setColor(color) }
    superHoriz.paint.scale(1e35f, 1e35f)
    superHoriz.paint.drawLine(-1e35f, 0f, 1e35f, 0f)
    assertThat(countBrailleCells(superHoriz.grid, CellRect(0, 0, 10, 1))).isEqualTo(10)
    assertThat(countBrailleCells(superHoriz.grid, CellRect(0, 1, 10, 5))).isEqualTo(0)
  }

  @Test
  fun drawLine_hugeCancellingAffineTerms_rendersExactWorldDiagonal() {
    val harness = createHarness(columns = 10, rows = 5)
    harness.applyPaint { setColor(0xFF44FFAA.toInt()) }
    // m00 = m01 = m11 = 2^35, m02 = 2^65; exact world segment (32, 32) -> (64, 64) across cols
    // 4..8.
    harness.paint.translate(2.0.pow(65).toFloat(), 0f)
    harness.paint.matrixSkew(1f, 0f)
    harness.paint.scale(2.0.pow(35).toFloat(), 2.0.pow(35).toFloat())
    harness.paint.drawLine(
      -2.0.pow(30).toFloat(),
      2.0.pow(-30).toFloat(),
      -2.0.pow(30).toFloat(),
      2.0.pow(-29).toFloat(),
    )

    assertThat(countBrailleCells(harness.grid, CellRect(4, 2, 9, 5))).isAtLeast(4)
    assertThat(countBrailleCells(harness.grid, CellRect(0, 0, 1, 5))).isEqualTo(0)
  }

  @Test
  fun drawOvalArcSector_anisotropicShearedMatrix_matchesScaledReference() {
    val color = 0xFFFFAA33.toInt()

    fun renderAnisotropic(
      scaleX: Float,
      skewX: Float,
      draw: (StandardPaintContext, Float) -> Unit,
    ): CellGrid {
      val harness = createHarness(columns = 16, rows = 8)
      harness.applyPaint {
        setStyle(PaintBundle.STYLE_STROKE)
        setColor(color)
      }
      harness.paint.translate(64f, 64f)
      if (skewX != 0f) harness.paint.matrixSkew(skewX, 0f)
      harness.paint.scale(scaleX, 1f)
      draw(harness.paint, 20f / scaleX)
      return harness.grid
    }

    val ovalRef = renderAnisotropic(1e4f, 0.9f) { p, rx -> p.drawOval(-rx, -32f, rx, 32f) }
    val ovalHigh = renderAnisotropic(1e5f, 0.9f) { p, rx -> p.drawOval(-rx, -32f, rx, 32f) }
    val ovalUnsheared = renderAnisotropic(1e5f, 0f) { p, rx -> p.drawOval(-rx, -32f, rx, 32f) }
    assertThat(ovalHigh.snapshot()).isEqualTo(ovalRef.snapshot())
    assertThat(ovalHigh.snapshot()).isNotEqualTo(ovalUnsheared.snapshot())

    val arcRef = renderAnisotropic(1e4f, 0.9f) { p, rx -> p.drawArc(-rx, -32f, rx, 32f, 0f, 180f) }
    val arcHigh = renderAnisotropic(1e5f, 0.9f) { p, rx -> p.drawArc(-rx, -32f, rx, 32f, 0f, 180f) }
    assertThat(arcHigh.snapshot()).isEqualTo(arcRef.snapshot())

    val secRef =
      renderAnisotropic(1e4f, 0.9f) { p, rx -> p.drawSector(-rx, -32f, rx, 32f, 0f, 90f) }
    val secHigh =
      renderAnisotropic(1e5f, 0.9f) { p, rx -> p.drawSector(-rx, -32f, rx, 32f, 0f, 90f) }
    assertThat(secHigh.snapshot()).isEqualTo(secRef.snapshot())
  }
}

class StandardPathAndCurvedTextTest {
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
    assertThat(countVectorCells(multiHarness.grid, CellRect(2, 2, 5, 4))).isGreaterThan(0)
    assertThat(countVectorCells(multiHarness.grid, CellRect(9, 1, 12, 2))).isGreaterThan(0)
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

    // Clip restricts output: clip to cols 3..4, row 1..2 so "K" at col 4 is clipped out.
    val clippedHarness = createHarness(columns = 12, rows = 4)
    clippedHarness.context.loadText(1, "OK")
    clippedHarness.context.loadPathData(2, 0, anchorPath)
    clippedHarness.applyPaint { setColor(textColor) }
    clippedHarness.paint.save()
    clippedHarness.paint.clipRect(24f, 16f, 32f, 32f) // col 3 only, row 1 only
    clippedHarness.paint.drawTextOnPath(1, 2, 8f, 0f)
    clippedHarness.paint.restore()
    assertThat(clippedHarness.grid[3, 1].grapheme).isEqualTo("O")
    assertThat(clippedHarness.grid[4, 1]).isEqualTo(Cell.EMPTY)

    // Negative controls: missing text/path, NaN offsets, and 0-alpha are no-ops.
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

  @Test
  fun drawArc_filledChordAndLargeStartAngle_preservesGeometryAndNormalization() {
    val arcFill = createHarness(columns = 16, rows = 8)
    val sectorFill = createHarness(columns = 16, rows = 8)
    val color = 0xFF55AAFF.toInt()
    arcFill.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    sectorFill.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    // 0°..90° chord fill leaves center (8, 4) empty, unlike drawSector which fills to center.
    arcFill.paint.drawArc(16f, 16f, 112f, 112f, 0f, 90f)
    sectorFill.paint.drawSector(16f, 16f, 112f, 112f, 0f, 90f)
    assertThat(isVectorCell(arcFill.grid[8, 4])).isFalse()
    assertThat(isVectorCell(sectorFill.grid[8, 4])).isTrue()
    assertThat(countBrailleCells(arcFill.grid, CellRect(8, 4, 15, 8))).isGreaterThan(4)
    assertThat(countBrailleDots(sectorFill.grid, CellRect(8, 4, 15, 8)))
      .isGreaterThan(countBrailleDots(arcFill.grid, CellRect(8, 4, 15, 8)))

    // Large startAngle = 1e20f matches normalized startAngle across fill, rotated stroke, and fast
    // path.
    val hugeStart = 1e20f
    val normalizedStart = (((hugeStart.toDouble() % 360.0) + 360.0) % 360.0).toFloat()

    val fillHuge = createHarness(columns = 12, rows = 6)
    val fillNorm = createHarness(columns = 12, rows = 6)
    fillHuge.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    fillNorm.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    fillHuge.paint.drawArc(16f, 16f, 80f, 80f, hugeStart, 360f)
    fillNorm.paint.drawArc(16f, 16f, 80f, 80f, normalizedStart, 360f)
    assertThat(countBrailleDots(fillHuge.grid, CellRect(0, 0, 12, 6))).isGreaterThan(100)
    assertThat(fillHuge.grid.snapshot()).isEqualTo(fillNorm.grid.snapshot())

    val rotHuge = createHarness(columns = 12, rows = 6)
    val rotNorm = createHarness(columns = 12, rows = 6)
    rotHuge.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(color)
    }
    rotNorm.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(color)
    }
    rotHuge.paint.matrixRotate(45f, 48f, 48f)
    rotNorm.paint.matrixRotate(45f, 48f, 48f)
    rotHuge.paint.drawArc(16f, 16f, 80f, 80f, hugeStart, 180f)
    rotNorm.paint.drawArc(16f, 16f, 80f, 80f, normalizedStart, 180f)
    assertThat(countBrailleDots(rotHuge.grid, CellRect(0, 0, 12, 6))).isGreaterThan(15)
    assertThat(rotHuge.grid.snapshot()).isEqualTo(rotNorm.grid.snapshot())

    val fastHuge = createHarness(columns = 12, rows = 6)
    val fastNorm = createHarness(columns = 12, rows = 6)
    fastHuge.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(color)
    }
    fastNorm.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(color)
    }
    fastHuge.paint.drawArc(16f, 16f, 80f, 80f, hugeStart, 90f)
    fastNorm.paint.drawArc(16f, 16f, 80f, 80f, normalizedStart, 90f)
    assertThat(fastHuge.grid.snapshot()).isEqualTo(fastNorm.grid.snapshot())
  }

  @Test
  fun drawSector_rotatedAndSmallScale_preservesMultiColumnGeometry() {
    val color = 0xFF44EEAA.toInt()
    // 90°-rotated sector moves 0°..90° wedge from bottom-right into bottom-left quadrant.
    val rotSector = createHarness(columns = 16, rows = 8)
    rotSector.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    rotSector.paint.matrixRotate(90f, 64f, 64f)
    rotSector.paint.drawSector(16f, 16f, 112f, 112f, 0f, 90f)
    assertThat(countBrailleCells(rotSector.grid, CellRect(2, 4, 8, 8))).isGreaterThan(4)
    assertThat(countBrailleCells(rotSector.grid, CellRect(9, 4, 15, 8))).isEqualTo(0)

    // Small-scale rotated circle and sector use sampled path (not collapsed to 1 column).
    val smallCircle = createHarness(columns = 16, rows = 10)
    smallCircle.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(color)
    }
    smallCircle.paint.translate(64f, 80f)
    smallCircle.paint.matrixRotate(45f, 0f, 0f)
    smallCircle.paint.scale(1e-6f, 1e-6f)
    smallCircle.paint.drawCircle(0f, 0f, 32_000_000f)
    assertThat(brailleColumnSpan(smallCircle.grid)).isAtLeast(6)

    val smallSector = createHarness(columns = 16, rows = 10)
    smallSector.applyPaint {
      setStyle(PaintBundle.STYLE_FILL)
      setColor(color)
    }
    smallSector.paint.translate(64f, 32f)
    smallSector.paint.matrixRotate(45f, 0f, 0f)
    smallSector.paint.scale(1e-6f, 1e-6f)
    smallSector.paint.drawSector(0f, 0f, 40_000_000f, 40_000_000f, 0f, 90f)
    assertThat(brailleColumnSpan(smallSector.grid)).isAtLeast(3)
  }

  @Test
  fun tweenPath_rewoundPaddingAndNegativeConicWeight_acceptsPaddingAndRejectsNegativeWeight() {
    val harness = createHarness(columns = 10, rows = 5)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFF99FF55.toInt())
    }
    // Rewound RemotePathBase retains stale CLOSE_NAN tokens in LINE's unused padding slots [1..2].
    val rewound1 =
      RemotePathBase()
        .apply {
          close()
          close()
          close()
          rewind()
          lineTo(40f, 32f)
        }
        .createFloatArray()
    val rewound2 =
      RemotePathBase()
        .apply {
          close()
          close()
          close()
          rewind()
          lineTo(64f, 48f)
        }
        .createFloatArray()
    assertThat(rewound1[1].isNaN()).isTrue()
    assertThat(rewound1[2].isNaN()).isTrue()

    harness.context.loadPathData(1, 0, rewound1)
    harness.context.loadPathData(2, 0, rewound2)

    harness.paint.combinePath(out = 3, path1 = 1, path2 = 2, operation = PathCombine.OP_UNION)
    assertThat(harness.context.getPathData(3)).isNotNull()

    harness.paint.tweenPath(out = 4, path1 = 1, path2 = 2, tween = 0.5f)
    val blended = harness.context.getPathData(4)
    assertThat(blended).isNotNull()
    assertThat(blended!![1]).isEqualTo(0f)
    assertThat(blended[2]).isEqualTo(0f)
    assertThat(blended[3]).isWithin(0.01f).of(52f)
    assertThat(blended[4]).isWithin(0.01f).of(40f)

    harness.paint.drawTweenPath(1, 2, 0.5f, 0f, 1f)
    assertThat(countBrailleCells(harness.grid, CellRect(0, 0, 10, 5))).isGreaterThan(2)

    // Negative conic weight inputs and overshoot tween producing negative weight are rejected.
    val conicA =
      floatArrayOf(PathData.MOVE_NAN, 0f, 0f, PathData.CONIC_NAN, 0f, 0f, 20f, 0f, 40f, 40f, 0.5f)
    val conicB =
      floatArrayOf(PathData.MOVE_NAN, 0f, 0f, PathData.CONIC_NAN, 0f, 0f, 20f, 0f, 40f, 40f, 2.0f)
    val conicNeg =
      floatArrayOf(PathData.MOVE_NAN, 0f, 0f, PathData.CONIC_NAN, 0f, 0f, 20f, 0f, 40f, 40f, -0.25f)
    assertThat(StandardPathCodec.interpolatePathData(conicA, conicB, -1f)).isNull()
    assertThat(StandardPathCodec.interpolatePathData(conicNeg, conicB, 0.5f)).isNull()

    harness.context.loadPathData(10, 0, conicA)
    harness.context.loadPathData(11, 0, conicB)
    val before = harness.context.getPathData(4)!!.copyOf()
    harness.paint.tweenPath(out = 4, path1 = 10, path2 = 11, tween = -1f)
    assertThat(harness.context.getPathData(4)).isEqualTo(before)
  }

  @Test
  fun combinePath_xorAndUnmovedSecondPath_insertsMovePrefixWithoutStitching() {
    val harness = createHarness(columns = 12, rows = 5)
    harness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFFFFAA33.toInt())
    }
    // path1 draws far right at x=72..88, y=16; path2 omits MOVE and draws from implicit (0,0) to
    // (0,64).
    val p1 =
      RemotePathBase()
        .apply {
          moveTo(72f, 16f)
          lineTo(88f, 16f)
        }
        .createFloatArray()
    val p2NoMove = floatArrayOf(PathData.LINE_NAN, 0f, 0f, 0f, 64f)
    harness.context.loadPathData(1, 0, p1)
    harness.context.loadPathData(2, 0, p2NoMove)

    harness.paint.combinePath(out = 3, path1 = 1, path2 = 2, operation = PathCombine.OP_XOR)
    val xorData = harness.context.getPathData(3)
    assertThat(xorData).isNotNull()
    assertThat(StandardPathCodec.parseContours(xorData!!)).hasSize(2)

    harness.paint.drawPath(3, 0f, 1f)
    // Both contours render (col 0 vertical + cols 9..11 horizontal) with zero diagonal stitch in
    // cols 3..7.
    assertThat(countBrailleCells(harness.grid, CellRect(0, 0, 1, 5))).isAtLeast(3)
    assertThat(countBrailleCells(harness.grid, CellRect(9, 1, 12, 2))).isGreaterThan(0)
    assertThat(countBrailleCells(harness.grid, CellRect(3, 0, 7, 5))).isEqualTo(0)

    // OP_UNION also inserts MOVE(0, 0) prefix identically.
    val unionData = StandardPathCodec.combinePathData(p1, p2NoMove, PathCombine.OP_UNION)
    assertThat(unionData).isNotNull()
    assertThat(StandardPathCodec.parseContours(unionData!!)).hasSize(2)

    // Leading CLOSE_NAN in path2 is skipped so no spurious origin dot is emitted and p1 stays open.
    val closeOnly = floatArrayOf(PathData.CLOSE_NAN)
    val unionClose = StandardPathCodec.combinePathData(p1, closeOnly, PathCombine.OP_UNION)
    assertThat(unionClose).isEqualTo(p1)
    val closeHarness = createHarness(columns = 12, rows = 5)
    closeHarness.applyPaint {
      setStyle(PaintBundle.STYLE_STROKE)
      setColor(0xFFFFAA33.toInt())
    }
    closeHarness.context.loadPathData(1, 0, unionClose!!)
    closeHarness.paint.drawPath(1, 0f, 1f)
    assertThat(closeHarness.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(countBrailleCells(closeHarness.grid, CellRect(9, 1, 12, 2))).isGreaterThan(0)
  }

  @Test
  fun drawTextOnCircle_warpRadiusOffsetAndNegativeClamp_shiftsAnchorAccurately() {
    val harness = createHarness(columns = 20, rows = 6)
    harness.context.loadText(1, "HI")
    harness.applyPaint { setColor(0xFF44DDFF.toInt()) }

    // Positive warpRadiusOffset = +16 => effectiveRadius = 32, anchor (64+32=96, 48) => col 12, row
    // 2.
    harness.paint.drawTextOnCircle(
      textId = 1,
      centerX = 64f,
      centerY = 48f,
      radius = 16f,
      startAngle = 0f,
      warpRadiusOffset = 16f,
      alignment = DrawTextOnCircle.Alignment.START.ordinal,
      placement = DrawTextOnCircle.Placement.OUTSIDE.ordinal,
    )
    assertThat(rowText(harness.grid, row = 2, fromCol = 12, toCol = 14)).isEqualTo("HI")

    // Negative warpRadiusOffset = -100 clamps effectiveRadius to 0 => anchor (64, 48) => col 8, row
    // 3.
    harness.paint.drawTextOnCircle(
      textId = 1,
      centerX = 64f,
      centerY = 48f,
      radius = 16f,
      startAngle = 0f,
      warpRadiusOffset = -100f,
      alignment = DrawTextOnCircle.Alignment.START.ordinal,
      placement = DrawTextOnCircle.Placement.INSIDE.ordinal,
    )
    assertThat(rowText(harness.grid, row = 3, fromCol = 8, toCol = 10)).isEqualTo("HI")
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

    // Partially out-of-bounds src (-2, 0, 2, 1) on 2x1 [R, B] into dst (0, 0, 32, 16) adjusts dst
    // proportionally so cols 0..1 stay empty and cols 2..3 paint [R, B].
    val clampHarness = createHarness(columns = 4, rows = 1)
    loadRawBitmap(clampHarness.context, id = 6, width = 2, height = 1, intArrayOf(r, b))
    clampHarness.paint.drawBitmap(6, -2, 0, 2, 1, 0, 0, 32, 16, 0)
    assertThat(clampHarness.grid[0, 0]).isEqualTo(Cell.EMPTY)
    assertThat(clampHarness.grid[1, 0]).isEqualTo(Cell.EMPTY)
    assertThat(clampHarness.grid[2, 0].bg).isEqualTo(TerminalColor.Rgb(r))
    assertThat(clampHarness.grid[3, 0].bg).isEqualTo(TerminalColor.Rgb(b))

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

  @Test
  fun drawBitmap_wideCharAndExistingHalfBlock_preservesContinuationAndCompositesHalves() {
    // Wide CJK + emoji overwrite preserves continuation background without orphaned continuations.
    val wideHarness = createHarness(columns = 6, rows = 1)
    val bgBlue = TerminalColor.Rgb(0xFF0000FF.toInt())
    wideHarness.grid.clearClipped(Cell(grapheme = " ", bg = bgBlue))
    wideHarness.grid[0, 0] =
      Cell(
        grapheme = "漢",
        fg = TerminalColor.Rgb(0xFFFFFFFF.toInt()),
        bg = bgBlue,
        displayWidth = 2,
      )
    wideHarness.grid[2, 0] =
      Cell(
        grapheme = "😀",
        fg = TerminalColor.Rgb(0xFFFFFFFF.toInt()),
        bg = bgBlue,
        displayWidth = 2,
      )

    val opaqueRed = 0xFFFF0000.toInt()
    val transparent = 0x00000000
    // 4x2 bitmap: top row opaque red, bottom row transparent => bottom half preserves bgBlue.
    val topOnlyPixels =
      intArrayOf(
        opaqueRed,
        opaqueRed,
        opaqueRed,
        opaqueRed,
        transparent,
        transparent,
        transparent,
        transparent,
      )
    loadRawBitmap(wideHarness.context, id = 20, width = 4, height = 2, topOnlyPixels)
    wideHarness.paint.drawBitmap(20, 0f, 0f, 32f, 16f)

    for (col in 0 until 4) {
      assertThat(wideHarness.grid[col, 0].isContinuation).isFalse()
      assertThat(wideHarness.grid[col, 0].grapheme).isEqualTo("\u2580")
      assertThat(wideHarness.grid[col, 0].fg).isEqualTo(TerminalColor.Rgb(opaqueRed))
      assertThat(wideHarness.grid[col, 0].bg).isEqualTo(bgBlue)
    }

    // Compositing over existing upper (▀) and lower (▄) half-block cells blends/preserves each
    // half.
    val halfHarness = createHarness(columns = 2, rows = 1)
    val green = TerminalColor.Rgb(0xFF00FF00.toInt())
    val blue = TerminalColor.Rgb(0xFF0000FF.toInt())
    val halfRed = 0x80FF0000.toInt()
    // Col 0: existing ▀ (top=green, bot=blue); Col 1: existing ▄ (top=blue, bot=green).
    halfHarness.grid[0, 0] = Cell(grapheme = "\u2580", fg = green, bg = blue)
    halfHarness.grid[1, 0] = Cell(grapheme = "\u2584", fg = green, bg = blue)
    // 2x2 bitmap: col 0 paints top-half 50% red (bot transparent); col 1 paints bot-half 50% red.
    loadRawBitmap(
      halfHarness.context,
      id = 21,
      width = 2,
      height = 2,
      intArrayOf(halfRed, transparent, transparent, halfRed),
    )
    halfHarness.paint.drawBitmap(21, 0f, 0f, 16f, 16f)

    // Col 0: top blends 50% red over green => (~128, ~127, 0); bottom stays blue.
    assertThat(halfHarness.grid[0, 0].grapheme).isEqualTo("\u2580")
    val c0Top = halfHarness.grid[0, 0].fg as TerminalColor.Rgb
    assertThat(c0Top.red).isIn(127..128)
    assertThat(c0Top.green).isIn(127..128)
    assertThat(c0Top.blue).isEqualTo(0)
    assertThat(halfHarness.grid[0, 0].bg).isEqualTo(blue)

    // Col 1: bottom blends 50% red over green => (~128, ~127, 0); top stays blue.
    assertThat(halfHarness.grid[1, 0].grapheme).isEqualTo("\u2584")
    val c1Bot = halfHarness.grid[1, 0].fg as TerminalColor.Rgb
    assertThat(c1Bot.red).isIn(127..128)
    assertThat(c1Bot.green).isIn(127..128)
    assertThat(c1Bot.blue).isEqualTo(0)
    assertThat(halfHarness.grid[1, 0].bg).isEqualTo(blue)
  }

  @Test
  fun drawBitmap_largeOffsetIntAndOverflowingTransformBounds_rendersVisibleViewport() {
    val red = 0xFFFF0000.toInt()
    val redRgb = TerminalColor.Rgb(red)

    // 10-arg Int dst at 200_000_000..200_000_008 under translate(-200_000_000f, 0f) survives Double
    // precision without Float32 ULP collapse.
    val offsetHarness = createHarness(columns = 4, rows = 2)
    loadRawBitmap(offsetHarness.context, id = 30, width = 1, height = 1, intArrayOf(red))
    offsetHarness.paint.translate(-200_000_000f, 0f)
    offsetHarness.paint.drawBitmap(30, 0, 0, 1, 1, 200_000_000, 0, 200_000_008, 16, 0)
    assertThat(offsetHarness.grid[0, 0].bg).isEqualTo(redRgb)
    assertThat(offsetHarness.grid[1, 0]).isEqualTo(Cell.EMPTY)

    // scale(2f, 2f) with (-2e38f..2e38f) overflows Float32 corners but renders cleanly in Double.
    val overflowSym = createHarness(columns = 3, rows = 2)
    loadRawBitmap(overflowSym.context, id = 31, width = 1, height = 1, intArrayOf(red))
    overflowSym.paint.scale(2f, 2f)
    overflowSym.paint.drawBitmap(31, -2e38f, -2e38f, 2e38f, 2e38f)
    assertThat(overflowSym.grid[0, 0].bg).isEqualTo(redRgb)
    assertThat(overflowSym.grid[2, 1].bg).isEqualTo(redRgb)

    // scale(2f, 2f) with (0f, 0f, Float.MAX_VALUE, Float.MAX_VALUE) also paints visible cells.
    val overflowPos = createHarness(columns = 3, rows = 2)
    loadRawBitmap(overflowPos.context, id = 32, width = 1, height = 1, intArrayOf(red))
    overflowPos.paint.scale(2f, 2f)
    overflowPos.paint.drawBitmap(32, 0f, 0f, Float.MAX_VALUE, Float.MAX_VALUE)
    assertThat(overflowPos.grid[0, 0].bg).isEqualTo(redRgb)
    assertThat(overflowPos.grid[2, 1].bg).isEqualTo(redRgb)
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

private fun isSolidFillCell(cell: Cell): Boolean =
  cell.grapheme == " " && cell.bg != TerminalColor.Default

private fun isVectorCell(cell: Cell): Boolean = isBraille(cell.grapheme) || isSolidFillCell(cell)

private fun countBrailleCells(grid: CellGrid, rect: CellRect): Int {
  var count = 0
  for (row in rect.top until rect.bottom) {
    for (col in rect.left until rect.right) {
      if (isBraille(grid[col, row].grapheme)) count++
    }
  }
  return count
}

private fun countVectorCells(grid: CellGrid, rect: CellRect): Int {
  var count = 0
  for (row in rect.top until rect.bottom) {
    for (col in rect.left until rect.right) {
      if (isVectorCell(grid[col, row])) count++
    }
  }
  return count
}

private fun countBrailleDots(grid: CellGrid, rect: CellRect): Int {
  var dots = 0
  for (row in rect.top until rect.bottom) {
    for (col in rect.left until rect.right) {
      val cell = grid[col, row]
      dots +=
        when {
          isBraille(cell.grapheme) -> Integer.bitCount(cell.grapheme[0].code - 0x2800)
          isSolidFillCell(cell) -> 8
          else -> 0
        }
    }
  }
  return dots
}

private fun brailleColumnSpan(grid: CellGrid): Int {
  var minCol = Int.MAX_VALUE
  var maxCol = Int.MIN_VALUE
  for (row in 0 until grid.rows) {
    for (col in 0 until grid.columns) {
      if (isBraille(grid[col, row].grapheme)) {
        minCol = minOf(minCol, col)
        maxCol = maxOf(maxCol, col)
      }
    }
  }
  return if (minCol <= maxCol) maxCol - minCol + 1 else 0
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
