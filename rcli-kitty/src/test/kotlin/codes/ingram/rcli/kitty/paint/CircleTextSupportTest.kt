package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.DrawTextOnCircle
import codes.ingram.rcli.kitty.raster.SkikoPathRegistry
import com.google.common.truth.Truth.assertThat
import org.jetbrains.skia.PathMeasure
import org.junit.jupiter.api.Test

class CircleTextSupportTest {
  @Test
  fun buildCircleArcPathData_counterClockwise_sweepsOppositeDirectionWithSameBounds() {
    val cwData =
      buildCircleArcPathData(cx = 50f, cy = 60f, radius = 25f, startAngleDeg = 0f, clockwise = true)
    val ccwData =
      buildCircleArcPathData(
        cx = 50f,
        cy = 60f,
        radius = 25f,
        startAngleDeg = 0f,
        clockwise = false,
      )
    SkikoPathRegistry().use { registry ->
      assertThat(registry.put(1, cwData)).isTrue()
      assertThat(registry.put(2, ccwData)).isTrue()
      val cwPath = checkNotNull(registry.get(1))
      val ccwPath = checkNotNull(registry.get(2))
      assertThat(ccwPath.bounds.left).isWithin(0.5f).of(25f)
      assertThat(ccwPath.bounds.top).isWithin(0.5f).of(35f)
      assertThat(ccwPath.bounds.right).isWithin(0.5f).of(75f)
      assertThat(ccwPath.bounds.bottom).isWithin(0.5f).of(85f)
      // Quarter-way along the circle starting at 0 deg: CW goes down (+90 deg -> y=85),
      // CCW goes up (-90 deg -> y=35).
      PathMeasure(cwPath, false).use { pm ->
        val pos = checkNotNull(pm.getPosition(pm.length * 0.25f))
        assertThat(pos.x).isWithin(1f).of(50f)
        assertThat(pos.y).isWithin(1f).of(85f)
      }
      PathMeasure(ccwPath, false).use { pm ->
        val pos = checkNotNull(pm.getPosition(pm.length * 0.25f))
        assertThat(pos.x).isWithin(1f).of(50f)
        assertThat(pos.y).isWithin(1f).of(35f)
      }
    }
  }

  @Test
  fun computeCircleTextStartAngle_alignmentsAndPlacements_shiftsStartAngleCorrectly() {
    // Arc length = pi/2 * radius -> 90 degrees of arc.
    val radius = 100f
    val quarterArc = (Math.PI * 0.5 * radius).toFloat()
    val start = DrawTextOnCircle.Alignment.START.ordinal
    val center = DrawTextOnCircle.Alignment.CENTER.ordinal
    val end = DrawTextOnCircle.Alignment.END.ordinal

    assertThat(computeCircleTextStartAngle(270f, quarterArc, radius, start, isOutside = true))
      .isWithin(0.01f)
      .of(270f)
    assertThat(computeCircleTextStartAngle(270f, quarterArc, radius, center, isOutside = true))
      .isWithin(0.01f)
      .of(225f)
    assertThat(computeCircleTextStartAngle(270f, quarterArc, radius, end, isOutside = true))
      .isWithin(0.01f)
      .of(180f)

    assertThat(computeCircleTextStartAngle(270f, quarterArc, radius, start, isOutside = false))
      .isWithin(0.01f)
      .of(270f)
    assertThat(computeCircleTextStartAngle(270f, quarterArc, radius, center, isOutside = false))
      .isWithin(0.01f)
      .of(315f)
    assertThat(computeCircleTextStartAngle(270f, quarterArc, radius, end, isOutside = false))
      .isWithin(0.01f)
      .of(360f)

    // Negative controls: non-positive radius, zero textWidth, or NaN leave startAngle unchanged.
    assertThat(computeCircleTextStartAngle(90f, quarterArc, 0f, center, isOutside = true))
      .isEqualTo(90f)
    assertThat(computeCircleTextStartAngle(90f, 0f, radius, end, isOutside = true)).isEqualTo(90f)
    assertThat(computeCircleTextStartAngle(90f, Float.NaN, radius, center, isOutside = false))
      .isEqualTo(90f)
  }
}
