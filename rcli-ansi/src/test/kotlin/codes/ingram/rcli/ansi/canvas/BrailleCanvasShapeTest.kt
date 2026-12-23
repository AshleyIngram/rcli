package codes.ingram.rcli.ansi.canvas

import codes.ingram.rcli.core.surface.TerminalColor
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class BrailleCanvasShapeTest {
  @Test
  fun drawLine_cardinalAndDiagonal_setsExpectedDotsAndLeavesOffLineEmpty() {
    val canvas = BrailleCanvas(columns = 6, rows = 3)
    canvas.drawLine(1f, 1f, 9f, 1f)
    for (x in 1..9) assertThat(canvas.getDot(x, 1)).isTrue()
    // Negative control: adjacent rows remain untouched.
    assertThat(canvas.getDot(5, 0)).isFalse()
    assertThat(canvas.getDot(5, 2)).isFalse()

    canvas.clear()
    canvas.drawLine(0f, 0f, 8f, 8f)
    for (i in 0..8) assertThat(canvas.getDot(i, i)).isTrue()
    assertThat(canvas.getDot(0, 8)).isFalse()
    assertThat(canvas.getDot(8, 0)).isFalse()
  }

  @Test
  fun drawLine_hugeClippedAndNonFiniteCoordinates_clipsCleanlyOrIgnores() {
    val canvas = BrailleCanvas(columns = 8, rows = 4)
    canvas.drawLine(-1e20f, 5f, 1e20f, 5f)
    for (x in 0 until canvas.pixelWidth) assertThat(canvas.getDot(x, 5)).isTrue()
    assertThat(canvas.getDot(4, 4)).isFalse()

    canvas.clear()
    canvas.drawLine(Float.NaN, 0f, 5f, 5f)
    canvas.drawLine(0f, Float.POSITIVE_INFINITY, 5f, 5f)
    canvas.drawLine(0f, 0f, Float.NEGATIVE_INFINITY, 5f)
    canvas.drawLine(-50f, -50f, -10f, -10f)
    assertThat(countSetDots(canvas)).isEqualTo(0)
  }

  @Test
  fun drawCircle_outlineVsFilledAndDegenerateRadii_matchesExpectedFill() {
    val canvas = BrailleCanvas(columns = 12, rows = 6)
    canvas.drawCircle(cx = 12f, cy = 12f, radius = 6f, filled = false)
    assertThat(canvas.getDot(18, 12)).isTrue()
    assertThat(canvas.getDot(6, 12)).isTrue()
    assertThat(canvas.getDot(12, 6)).isTrue()
    assertThat(canvas.getDot(12, 18)).isTrue()
    // Negative control: outline circle must NOT fill center.
    assertThat(canvas.getDot(12, 12)).isFalse()

    canvas.clear()
    canvas.drawCircle(cx = 12f, cy = 12f, radius = 6f, filled = true)
    assertThat(canvas.getDot(12, 12)).isTrue()
    assertThat(canvas.getDot(15, 12)).isTrue()
    // Negative control: corner outside circle stays empty.
    assertThat(canvas.getDot(6, 6)).isFalse()

    canvas.clear()
    canvas.drawCircle(cx = 5f, cy = 5f, radius = -2f, filled = true)
    assertThat(countSetDots(canvas)).isEqualTo(0)

    canvas.drawCircle(cx = 5f, cy = 5f, radius = 0f, filled = false)
    assertThat(countSetDots(canvas)).isEqualTo(1)
    assertThat(canvas.getDot(5, 5)).isTrue()
  }

  @Test
  fun drawOval_reversedBounds_normalizesAndRastersProperly() {
    val canvas = BrailleCanvas(columns = 12, rows = 6)
    canvas.drawOval(left = 20f, top = 16f, right = 4f, bottom = 4f, filled = true)
    assertThat(canvas.getDot(12, 10)).isTrue()
    assertThat(canvas.getDot(4, 10)).isTrue()
    assertThat(canvas.getDot(20, 10)).isTrue()
    assertThat(canvas.getDot(12, 4)).isTrue()
    assertThat(canvas.getDot(12, 16)).isTrue()
    // Negative control: bounding-box corner outside ellipse remains empty.
    assertThat(canvas.getDot(4, 4)).isFalse()
  }

  @Test
  fun drawArc_quadrantAndNegativeAndZeroSweep_followsRemoteComposeAngles() {
    val canvas = BrailleCanvas(columns = 12, rows = 6)
    // 0 deg = 3 o'clock (+x), 90 deg = 6 o'clock (+y).
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = 0f, sweepAngleDeg = 90f)
    assertThat(canvas.getDot(20, 12)).isTrue()
    assertThat(canvas.getDot(12, 20)).isTrue()
    // Negative control: opposite quadrants have no dots.
    assertThat(canvas.getDot(4, 12)).isFalse()
    assertThat(canvas.getDot(12, 4)).isFalse()

    // Negative sweep from 0 deg to -90 deg (12 o'clock, -y).
    canvas.clear()
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = 0f, sweepAngleDeg = -90f)
    assertThat(canvas.getDot(20, 12)).isTrue()
    assertThat(canvas.getDot(12, 4)).isTrue()
    assertThat(canvas.getDot(12, 20)).isFalse()

    // Zero sweep is a no-op.
    canvas.clear()
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = 0f, sweepAngleDeg = 0f)
    assertThat(countSetDots(canvas)).isEqualTo(0)

    // Full 360 sweep covers all 4 cardinal points.
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = 45f, sweepAngleDeg = 360f)
    assertThat(canvas.getDot(20, 12)).isTrue()
    assertThat(canvas.getDot(4, 12)).isTrue()
    assertThat(canvas.getDot(12, 4)).isTrue()
    assertThat(canvas.getDot(12, 20)).isTrue()
  }

  @Test
  fun drawSector_outlinedAndFilledAndFullCircle_excludesOutsideQuadrants() {
    val canvas = BrailleCanvas(columns = 14, rows = 7)
    canvas.drawSector(4f, 4f, 24f, 24f, startAngleDeg = 0f, sweepAngleDeg = 90f)
    // Center and both radial edges are drawn.
    assertThat(canvas.getDot(14, 14)).isTrue()
    assertThat(canvas.getDot(20, 14)).isTrue()
    assertThat(canvas.getDot(14, 20)).isTrue()
    // Negative control: outlined sector leaves interior empty and outside quadrants empty.
    assertThat(canvas.getDot(18, 18)).isFalse()
    assertThat(canvas.getDot(8, 8)).isFalse()

    canvas.clear()
    canvas.fillSector(4f, 4f, 24f, 24f, startAngleDeg = 0f, sweepAngleDeg = 90f)
    assertThat(canvas.getDot(14, 14)).isTrue()
    assertThat(canvas.getDot(18, 18)).isTrue()
    // Negative control: outside quadrants must stay completely empty.
    assertThat(canvas.getDot(18, 10)).isFalse()
    assertThat(canvas.getDot(10, 18)).isFalse()
    assertThat(canvas.getDot(10, 10)).isFalse()

    // Full 360 outlined sector must NOT draw a radial spoke through the center.
    canvas.clear()
    canvas.drawSector(4f, 4f, 24f, 24f, startAngleDeg = 0f, sweepAngleDeg = 360f)
    assertThat(canvas.getDot(14, 14)).isFalse()
    assertThat(canvas.getDot(24, 14)).isTrue()
  }

  @Test
  fun drawPolyline_openVsClosedAndSinglePoint_connectsExpectedSegments() {
    val canvas = BrailleCanvas(columns = 8, rows = 4)
    val xs = floatArrayOf(1f, 10f, 10f)
    val ys = floatArrayOf(1f, 1f, 10f)
    canvas.drawPolyline(xs, ys, closed = false)
    assertThat(canvas.getDot(5, 1)).isTrue()
    assertThat(canvas.getDot(10, 5)).isTrue()
    // Negative control: diagonal closing edge is absent when closed = false.
    assertThat(canvas.getDot(5, 5)).isFalse()

    canvas.drawPolyline(xs, ys, closed = true)
    assertThat(canvas.getDot(5, 5)).isTrue()

    canvas.clear()
    canvas.drawPolyline(
      floatArrayOf(3f),
      floatArrayOf(4f),
      color = TerminalColor.Rgb.of(10, 20, 30),
    )
    assertThat(countSetDots(canvas)).isEqualTo(1)
    assertThat(canvas.getDot(3, 4)).isTrue()

    assertFailsWith<IllegalArgumentException> { canvas.drawPolyline(xs, ys, count = 4) }
    assertFailsWith<IllegalArgumentException> { canvas.drawPolyline(xs, ys, count = -1) }
  }

  @Test
  fun fillPolygon_triangleAndConcaveUShape_fillsInteriorAndPreservesNotch() {
    val canvas = BrailleCanvas(columns = 12, rows = 6)
    val triX = floatArrayOf(10f, 18f, 2f)
    val triY = floatArrayOf(2f, 16f, 16f)
    canvas.fillPolygon(triX, triY)
    assertThat(canvas.getDot(10, 10)).isTrue()
    // Negative control: points outside the triangle stay empty.
    assertThat(canvas.getDot(2, 2)).isFalse()
    assertThat(canvas.getDot(18, 2)).isFalse()

    // Concave U-shape: notch between x in 7..13, y in 0..10 must stay empty.
    canvas.clear()
    val uX = floatArrayOf(2f, 6f, 6f, 14f, 14f, 18f, 18f, 2f)
    val uY = floatArrayOf(2f, 2f, 12f, 12f, 2f, 2f, 18f, 18f)
    canvas.fillPolygon(uX, uY)
    assertThat(canvas.getDot(4, 6)).isTrue()
    assertThat(canvas.getDot(16, 6)).isTrue()
    assertThat(canvas.getDot(10, 15)).isTrue()
    // Negative control: concave cutout interior is empty.
    assertThat(canvas.getDot(10, 6)).isFalse()

    // Degenerate < 3 vertices or NaN vertex is a no-op.
    canvas.clear()
    canvas.fillPolygon(floatArrayOf(1f, 5f), floatArrayOf(1f, 5f))
    canvas.fillPolygon(floatArrayOf(1f, Float.NaN, 5f), floatArrayOf(1f, 5f, 10f))
    assertThat(countSetDots(canvas)).isEqualTo(0)
  }

  @Test
  fun drawLine_extremeDiagonalCoordinates_preservesSymmetryAndAccuracy() {
    val canvas = BrailleCanvas(columns = 8, rows = 4)
    val cases =
      listOf(
        floatArrayOf(-1e20f, -1e20f, 1e20f, 1e20f),
        floatArrayOf(1e20f, 1e20f, -1e20f, -1e20f),
        floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE),
      )
    for (c in cases) {
      canvas.clear()
      canvas.drawLine(c[0], c[1], c[2], c[3])
      assertThat(countSetDots(canvas)).isEqualTo(16)
      for (i in 0..15) assertThat(canvas.getDot(i, i)).isTrue()
      assertThat(canvas.getDot(0, 15)).isFalse()
    }

    // y = -x intersects [0..15]^2 only at (0, 0) in both directions.
    canvas.clear()
    canvas.drawLine(-1e20f, 1e20f, 1e20f, -1e20f)
    assertThat(countSetDots(canvas)).isEqualTo(1)
    assertThat(canvas.getDot(0, 0)).isTrue()
    assertThat(canvas.getDot(0, 15)).isFalse()

    // Shallow diagonal y ~= 0.1x (Float32 1e19f/1e20f < 0.1 => y(15) = 1.49999997 -> 1) is
    // accurate and symmetric across directions.
    val fwd = BrailleCanvas(columns = 8, rows = 4)
    fwd.drawLine(-1e20f, -1e19f, 1e20f, 1e19f)
    canvas.clear()
    canvas.drawLine(1e20f, 1e19f, -1e20f, -1e19f)
    assertThat(canvas.getDot(0, 0)).isTrue()
    assertThat(canvas.getDot(15, 1)).isTrue()
    assertThat(canvas.getDot(0, 15)).isFalse()
    assertContainsAllDots(superset = canvas, subset = fwd)
    assertContainsAllDots(superset = fwd, subset = canvas)

    // Huge sector 225-degree radial spoke along y = x remains visible.
    canvas.clear()
    canvas.drawSector(-1e20f, -1e20f, 3e20f, 3e20f, startAngleDeg = 225f, sweepAngleDeg = 10f)
    for (i in 0..15) assertThat(canvas.getDot(i, i)).isTrue()
    assertThat(canvas.getDot(0, 15)).isFalse()
  }

  @Test
  fun drawOval_thinOnePixelFilled_coversFullSpanLikeOutline() {
    val shapes =
      listOf(
        floatArrayOf(4f, 10f, 24f, 11f),
        floatArrayOf(4f, 10f, 24f, 10.5f),
        floatArrayOf(4f, 10f, 24f, 12f),
        floatArrayOf(10f, 4f, 11f, 24f),
        floatArrayOf(10f, 4f, 10.5f, 24f),
      )
    val outline = BrailleCanvas(columns = 16, rows = 8)
    val filled = BrailleCanvas(columns = 16, rows = 8)
    for (s in shapes) {
      outline.clear()
      filled.clear()
      outline.drawOval(s[0], s[1], s[2], s[3], filled = false)
      filled.drawOval(s[0], s[1], s[2], s[3], filled = true)
      assertThat(countSetDots(filled)).isAtLeast(countSetDots(outline))
      assertThat(countSetDots(filled)).isAtLeast(20)
      assertContainsAllDots(superset = filled, subset = outline)
      // Negative control: points well outside thin oval stay empty.
      assertThat(filled.getDot(0, 0)).isFalse()
      assertThat(filled.getDot(30, 30)).isFalse()
    }
  }

  @Test
  fun fillPolygon_extremeDiagonalTriangle_clipsHalfPlaneAccurately() {
    val canvas = BrailleCanvas(columns = 8, rows = 4)
    val xs = floatArrayOf(-1e20f, 1e20f, 1e20f)
    val ys = floatArrayOf(-1e20f, 1e20f, -1e20f)
    canvas.fillPolygon(xs, ys)
    assertThat(canvas.getDot(12, 3)).isTrue()
    assertThat(canvas.getDot(8, 7)).isTrue()
    // Negative control: strictly below diagonal (x < y) must remain empty.
    assertThat(canvas.getDot(3, 12)).isFalse()
    assertThat(canvas.getDot(7, 8)).isFalse()

    assertFailsWith<IllegalArgumentException> { canvas.fillPolygon(xs, ys, count = -1) }
    assertFailsWith<IllegalArgumentException> { canvas.fillPolygon(xs, ys, count = 4) }
  }

  @Test
  fun drawArc_wrapAroundAndLargeStartAngles_matchesNormalizedQuadrant() {
    val canvas = BrailleCanvas(columns = 12, rows = 6)
    // Wrap across 360 -> 0 covers 3 o'clock (20, 12) and excludes 9 o'clock (4, 12).
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = 315f, sweepAngleDeg = 90f)
    assertThat(canvas.getDot(20, 12)).isTrue()
    assertThat(canvas.getDot(4, 12)).isFalse()

    // Negative start angle -45 deg matches 315 deg; 720 deg matches 0 deg.
    canvas.clear()
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = -45f, sweepAngleDeg = 90f)
    assertThat(canvas.getDot(20, 12)).isTrue()
    assertThat(canvas.getDot(4, 12)).isFalse()

    canvas.clear()
    canvas.drawArc(4f, 4f, 20f, 20f, startAngleDeg = 720f, sweepAngleDeg = 90f)
    assertThat(canvas.getDot(20, 12)).isTrue()
    assertThat(canvas.getDot(12, 20)).isTrue()
    assertThat(canvas.getDot(12, 4)).isFalse()

    // Negative sweep fillSector fills Q4 (above 3 o'clock) and leaves Q1 empty.
    canvas.clear()
    canvas.fillSector(4f, 4f, 20f, 20f, startAngleDeg = 0f, sweepAngleDeg = -90f)
    assertThat(canvas.getDot(15, 9)).isTrue()
    assertThat(canvas.getDot(15, 15)).isFalse()
    assertThat(canvas.getDot(9, 15)).isFalse()
  }
}

private fun countSetDots(canvas: BrailleCanvas): Int {
  var count = 0
  for (y in 0 until canvas.pixelHeight) {
    for (x in 0 until canvas.pixelWidth) {
      if (canvas.getDot(x, y)) count++
    }
  }
  return count
}

private fun assertContainsAllDots(superset: BrailleCanvas, subset: BrailleCanvas) {
  for (y in 0 until subset.pixelHeight) {
    for (x in 0 until subset.pixelWidth) {
      if (subset.getDot(x, y)) assertThat(superset.getDot(x, y)).isTrue()
    }
  }
}
