package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.DrawTextOnCircle
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import codes.ingram.rcli.kitty.raster.allFinite
import codes.ingram.rcli.kitty.raster.buildPathFromData
import codes.ingram.rcli.kitty.raster.drawTextOnPath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private const val CIRCLE_TEXT_KAPPA = 0.5522847498307936

internal fun buildCircleArcPathData(
  cx: Float,
  cy: Float,
  radius: Float,
  startAngleDeg: Float,
  clockwise: Boolean = true,
): FloatArray {
  val out = FloatArray(41)
  val dir = if (clockwise) 1.0 else -1.0
  val startRad = startAngleDeg.toDouble() * (PI / 180.0)
  var prevX = (cx + radius * cos(startRad)).toFloat()
  var prevY = (cy + radius * sin(startRad)).toFloat()
  var idx = 0
  out[idx++] = Utils.asNan(PathData.MOVE)
  out[idx++] = prevX
  out[idx++] = prevY
  val step = dir * PI * 0.5
  val k = radius.toDouble() * CIRCLE_TEXT_KAPPA * dir
  for (q in 0 until 4) {
    val a0 = startRad + q * step
    val a1 = a0 + step
    val endX = (cx + radius * cos(a1)).toFloat()
    val endY = (cy + radius * sin(a1)).toFloat()
    out[idx++] = Utils.asNan(PathData.CUBIC)
    out[idx++] = prevX
    out[idx++] = prevY
    out[idx++] = (prevX - k * sin(a0)).toFloat()
    out[idx++] = (prevY + k * cos(a0)).toFloat()
    out[idx++] = (endX + k * sin(a1)).toFloat()
    out[idx++] = (endY - k * cos(a1)).toFloat()
    out[idx++] = endX
    out[idx++] = endY
    prevX = endX
    prevY = endY
  }
  out[idx++] = Utils.asNan(PathData.CLOSE)
  out[idx] = Utils.asNan(PathData.DONE)
  return out
}

internal fun computeCircleTextStartAngle(
  startAngleDeg: Float,
  textWidth: Float,
  radius: Float,
  alignment: Int,
  isOutside: Boolean,
): Float {
  if (!allFinite(startAngleDeg, textWidth, radius) || radius <= 0f || textWidth <= 0f) {
    return startAngleDeg
  }
  val textArcDeg = ((textWidth.toDouble() / radius.toDouble()) * (180.0 / PI)).toFloat()
  val alignOffsetDeg =
    when (alignment) {
      DrawTextOnCircle.Alignment.CENTER.ordinal -> textArcDeg * 0.5f
      DrawTextOnCircle.Alignment.END.ordinal -> textArcDeg
      else -> 0f
    }
  val adjusted = if (isOutside) startAngleDeg - alignOffsetDeg else startAngleDeg + alignOffsetDeg
  return if (adjusted.isFinite()) adjusted else startAngleDeg
}

@Suppress("LongParameterList") // Mirrors PaintContext.drawTextOnCircle parameters
internal fun KittyHybridPaintContext.executeDrawTextOnCircle(
  textId: Int,
  centerX: Float,
  centerY: Float,
  radius: Float,
  startAngle: Float,
  warpRadiusOffset: Float,
  alignment: Int,
  placement: Int,
) {
  compositor.checkNotClosed()
  val text = getText(textId)?.takeIf { it.isNotEmpty() } ?: return
  if (!allFinite(centerX, centerY, radius, startAngle, warpRadiusOffset) || radius <= 0f) return
  val paint = paintStack.current
  val fontBytes = resolveFontBytes(paint)
  val isOutside = placement != DrawTextOnCircle.Placement.INSIDE.ordinal
  val textBounds = FloatArray(4)
  measureTextWithSkiko(text, paint, fontBytes, textBounds)
  val textWidth = (textBounds[2] - textBounds[0]).coerceAtLeast(0f)
  val adjustedStartAngle =
    computeCircleTextStartAngle(startAngle, textWidth, radius, alignment, isOutside)
  val pad = abs(warpRadiusOffset) + safeTextSize(paint, metrics) + strokePad(paint)
  val pathData =
    buildCircleArcPathData(centerX, centerY, radius, adjustedStartAngle, clockwise = isOutside)
  val b = mapDrawBounds(centerX - radius, centerY - radius, centerX + radius, centerY + radius, pad)
  drawVector(b, paint) { backend ->
    buildPathFromData(pathData)?.use { circlePath ->
      backend.drawTextOnPath(text, circlePath, 0f, warpRadiusOffset, paint, fontBytes)
    }
  }
}
