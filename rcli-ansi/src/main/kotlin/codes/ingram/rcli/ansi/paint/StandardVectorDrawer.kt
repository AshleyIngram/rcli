package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.DrawTextOnCircle
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.canvas.BrailleCanvas
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Grouped placement parameters for [StandardVectorDrawer.drawTextOnCircle]. */
internal data class CircleTextPlacement(
  val centerX: Float,
  val centerY: Float,
  val radius: Float,
  val startAngle: Float,
  val warpRadiusOffset: Float,
  val alignment: Int,
  val placement: Int,
)

/**
 * Vector shape, path, and curved-text-fallback drawer backing [StandardPaintContext].
 *
 * Rasterizes vector primitives onto a clip-bounded [BrailleCanvas] in `Double` precision (guarding
 * against NaN/Inf, finite overflows, singular matrices, and unbounded allocations) and composites
 * onto [StandardPaintContext.surface]'s cell grid while honoring active clipping and paint alpha.
 */
internal class StandardVectorDrawer(private val owner: StandardPaintContext) {
  fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    if (!StandardPaintSupport.allFinite(x1, y1, x2, y2)) return
    withBrailleSession { session ->
      val p0 = session.toDot(x1.toDouble(), y1.toDouble())
      val p1 = session.toDot(x2.toDouble(), y2.toDouble())
      session.drawClippedSegment(p0[0], p0[1], p1[0], p1[1])
    }
  }

  fun drawCircle(centerX: Float, centerY: Float, radius: Float) {
    if (!StandardPaintSupport.allFinite(centerX, centerY, radius) || radius <= 0f) return
    val cx = centerX.toDouble()
    val cy = centerY.toDouble()
    val r = radius.toDouble()
    drawEllipseBounds(cx - r, cy - r, cx + r, cy + r)
  }

  fun drawOval(left: Float, top: Float, right: Float, bottom: Float) {
    if (!StandardPaintSupport.allFinite(left, top, right, bottom)) return
    if (left >= right || top >= bottom) return
    drawEllipseBounds(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
  }

  fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    if (!StandardPaintSupport.allFinite(left, top, right, bottom, startAngle, sweepAngle)) return
    if (left >= right || top >= bottom || sweepAngle == 0f) return
    drawArcOrSector(
      left = left.toDouble(),
      top = top.toDouble(),
      right = right.toDouble(),
      bottom = bottom.toDouble(),
      startAngle = startAngle,
      sweepAngle = sweepAngle,
      useCenter = false,
    )
  }

  fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    if (!StandardPaintSupport.allFinite(left, top, right, bottom, startAngle, sweepAngle)) return
    if (left >= right || top >= bottom || sweepAngle == 0f) return
    drawArcOrSector(
      left = left.toDouble(),
      top = top.toDouble(),
      right = right.toDouble(),
      bottom = bottom.toDouble(),
      startAngle = startAngle,
      sweepAngle = sweepAngle,
      useCenter = true,
    )
  }

  fun drawPath(id: Int, start: Float, end: Float) {
    val data = owner.context.getPathData(id) ?: return
    drawPathData(data, start, end)
  }

  fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, stop: Float) {
    val p1 = owner.context.getPathData(path1Id) ?: return
    val p2 = owner.context.getPathData(path2Id) ?: return
    val blended = StandardPathCodec.interpolatePathData(p1, p2, tween) ?: return
    drawPathData(blended, start, stop)
  }

  fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) {
    val p1 = owner.context.getPathData(path1) ?: return
    val p2 = owner.context.getPathData(path2) ?: return
    val blended = StandardPathCodec.interpolatePathData(p1, p2, tween) ?: return
    owner.context.loadPathData(out, 0, blended)
  }

  fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) {
    val p1 = owner.context.getPathData(path1) ?: return
    val p2 = owner.context.getPathData(path2) ?: return
    val combined = StandardPathCodec.combinePathData(p1, p2, operation) ?: return
    owner.context.loadPathData(out, 0, combined)
  }

  fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) {
    val matrix = owner.matrixStack.current
    val fg = StandardPaintSupport.resolveEffectiveColor(owner.paintStateStack.current)
    val text = owner.getText(textId)
    val anchor = firstPathAnchor(pathId)
    val validInput = StandardPaintSupport.allFinite(hOffset, vOffset) && !text.isNullOrEmpty()
    val validContext = !StandardPaintSupport.isSingular(matrix) && fg != null && anchor != null
    if (!validInput || !validContext) return
    val localX = anchor.xs[0] + hOffset.toDouble()
    val localTopY = anchor.ys[0] + vOffset.toDouble() - owner.metrics.cellPixelHeight.toDouble()
    paintLinearText(text, localX, localTopY, fg, matrix)
  }

  private fun firstPathAnchor(pathId: Int): PathContour? {
    val pathData = owner.context.getPathData(pathId) ?: return null
    val contours = StandardPathCodec.parseContours(pathData) ?: return null
    return contours.firstOrNull { it.size > 0 }
  }

  fun drawTextOnCircle(textId: Int, spec: CircleTextPlacement) {
    val matrix = owner.matrixStack.current
    if (
      !StandardPaintSupport.allFinite(
        spec.centerX,
        spec.centerY,
        spec.radius,
        spec.startAngle,
        spec.warpRadiusOffset,
      ) || spec.radius < 0f || StandardPaintSupport.isSingular(matrix)
    ) {
      return
    }
    val fg = StandardPaintSupport.resolveEffectiveColor(owner.paintStateStack.current) ?: return
    val text = owner.getText(textId)
    if (text.isNullOrEmpty()) return
    val effectiveRadius = max(0.0, spec.radius.toDouble() + spec.warpRadiusOffset.toDouble())
    if (!effectiveRadius.isFinite()) return
    val radians = Math.toRadians(spec.startAngle.toDouble())
    val anchorX = spec.centerX.toDouble() + effectiveRadius * cos(radians)
    val anchorY = spec.centerY.toDouble() + effectiveRadius * sin(radians)
    val graphemes = UnicodeTextMeasurer.graphemes(text)
    val textWidthPx = graphemes.sumOf { it.displayWidth } * owner.metrics.cellPixelWidth.toDouble()
    val localX =
      when (spec.alignment) {
        DrawTextOnCircle.Alignment.CENTER.ordinal -> anchorX - textWidthPx * 0.5
        DrawTextOnCircle.Alignment.END.ordinal -> anchorX - textWidthPx
        else -> anchorX
      }
    val localTopY =
      if (spec.placement == DrawTextOnCircle.Placement.INSIDE.ordinal) {
        anchorY
      } else {
        anchorY - owner.metrics.cellPixelHeight.toDouble()
      }
    paintLinearText(text, localX, localTopY, fg, matrix)
  }

  private fun paintLinearText(
    text: String,
    localX: Double,
    localTopY: Double,
    fg: TerminalColor.Rgb,
    matrix: Matrix2D,
  ) {
    val wx = mapXDouble(matrix, localX, localTopY)
    val wy = mapYDouble(matrix, localX, localTopY)
    if (!wx.isFinite() || !wy.isFinite()) return
    val fx = wx.toFloat()
    val fy = wy.toFloat()
    if (!StandardPaintSupport.allFinite(fx, fy)) return
    val graphemes = UnicodeTextMeasurer.graphemes(text)
    StandardPaintSupport.paintGraphemeRow(
      grid = owner.surface.grid,
      startCol = StandardPaintSupport.pxToCell(fx, owner.metrics.cellPixelWidth),
      row = StandardPaintSupport.pxToCell(fy, owner.metrics.cellPixelHeight),
      graphemes = graphemes,
      fg = fg,
      attrs = StandardPaintSupport.resolveTextAttrs(owner.paintStateStack.current),
    )
  }

  private fun drawEllipseBounds(left: Double, top: Double, right: Double, bottom: Double) {
    val filled = owner.paintStateStack.current.style != PaintBundle.STYLE_STROKE
    withBrailleSession { session ->
      if (session.matrix.isAxisAlignedScaleAndTranslate) {
        val p0 = session.toDot(left, top)
        val p1 = session.toDot(right, bottom)
        val minX = min(p0[0], p1[0])
        val maxX = max(p0[0], p1[0])
        val minY = min(p0[1], p1[1])
        val maxY = max(p0[1], p1[1])
        if (session.isFiniteFloatBounds(minX, minY, maxX, maxY)) {
          session.canvas.drawOval(
            minX.toFloat(),
            minY.toFloat(),
            maxX.toFloat(),
            maxY.toFloat(),
            filled = filled,
            color = session.color,
          )
        }
      } else {
        val spec =
          SampledArcSpec(
            bounds = ArcBounds(left, top, right, bottom),
            startDeg = 0.0,
            sweepDeg = FULL_CIRCLE_DEG,
            useCenter = false,
            filled = filled,
          )
        drawSampledArc(session, spec)
      }
    }
  }

  private fun drawArcOrSector(
    left: Double,
    top: Double,
    right: Double,
    bottom: Double,
    startAngle: Float,
    sweepAngle: Float,
    useCenter: Boolean,
  ) {
    val filled = owner.paintStateStack.current.style != PaintBundle.STYLE_STROKE
    withBrailleSession { session ->
      val positiveAxisAligned =
        session.matrix.isAxisAlignedScaleAndTranslate &&
          session.matrix.m00 > 0f &&
          session.matrix.m11 > 0f
      if (positiveAxisAligned && (useCenter || !filled)) {
        val p0 = session.toDot(left, top)
        val p1 = session.toDot(right, bottom)
        if (session.isFiniteFloatBounds(p0[0], p0[1], p1[0], p1[1])) {
          val l = p0[0].toFloat()
          val t = p0[1].toFloat()
          val r = p1[0].toFloat()
          val b = p1[1].toFloat()
          when {
            !useCenter -> session.canvas.drawArc(l, t, r, b, startAngle, sweepAngle, session.color)
            filled -> session.canvas.fillSector(l, t, r, b, startAngle, sweepAngle, session.color)
            else -> session.canvas.drawSector(l, t, r, b, startAngle, sweepAngle, session.color)
          }
        }
      } else {
        val spec =
          SampledArcSpec(
            bounds = ArcBounds(left, top, right, bottom),
            startDeg = startAngle.toDouble(),
            sweepDeg = sweepAngle.toDouble(),
            useCenter = useCenter,
            filled = filled,
          )
        drawSampledArc(session, spec)
      }
    }
  }

  private fun drawSampledArc(session: BrailleSession, spec: SampledArcSpec) {
    val b = spec.bounds
    val cx = (b.left + b.right) * 0.5
    val cy = (b.top + b.bottom) * 0.5
    val rx = (b.right - b.left) * 0.5
    val ry = (b.bottom - b.top) * 0.5
    if (!allFiniteDoubles(cx, cy, rx, ry)) return
    val clampedSweep = spec.sweepDeg.coerceIn(-FULL_CIRCLE_DEG, FULL_CIRCLE_DEG)
    val isFullCircle = abs(spec.sweepDeg) >= FULL_CIRCLE_DEG
    val steps = max(MIN_ARC_STEPS, ceil(abs(clampedSweep) / DEG_PER_STEP).toInt())
    val includeCenter = spec.useCenter && !isFullCircle
    val count = steps + 1 + if (includeCenter) 1 else 0
    val xs = DoubleArray(count)
    val ys = DoubleArray(count)
    var idx = 0
    if (includeCenter) {
      val centerDot = session.toDot(cx, cy)
      xs[idx] = centerDot[0]
      ys[idx] = centerDot[1]
      idx++
    }
    for (step in 0..steps) {
      val rad = Math.toRadians(spec.startDeg + clampedSweep * (step.toDouble() / steps))
      val pt = session.toDot(cx + rx * cos(rad), cy + ry * sin(rad))
      xs[idx] = pt[0]
      ys[idx] = pt[1]
      idx++
    }
    session.drawPolylineAndFill(
      xs = xs,
      ys = ys,
      closed = isFullCircle || includeCenter,
      filled = spec.filled,
    )
  }

  private fun drawPathData(data: FloatArray, start: Float, end: Float) {
    val parsed = StandardPathCodec.parseContours(data) ?: return
    val trimmed = StandardPathCodec.trimContours(parsed, start, end)
    if (trimmed.isEmpty()) return
    val isFullRange = start <= 0f && end >= 1f
    val filled = isFullRange && owner.paintStateStack.current.style != PaintBundle.STYLE_STROKE
    withBrailleSession { session ->
      for (contour in trimmed) {
        val xs = DoubleArray(contour.size)
        val ys = DoubleArray(contour.size)
        for (i in 0 until contour.size) {
          val pt = session.toDot(contour.xs[i], contour.ys[i])
          xs[i] = pt[0]
          ys[i] = pt[1]
        }
        session.drawPolylineAndFill(
          xs = xs,
          ys = ys,
          closed = contour.closed && isFullRange,
          filled = filled,
        )
      }
    }
  }

  private inline fun withBrailleSession(block: (BrailleSession) -> Unit) {
    val matrix = owner.matrixStack.current
    if (StandardPaintSupport.isSingular(matrix)) return
    val color = StandardPaintSupport.resolveEffectiveColor(owner.paintStateStack.current) ?: return
    val grid = owner.surface.grid
    val clip = grid.currentClip
    if (clip.isEmpty || clip.width.toLong() * clip.height.toLong() > MAX_BRAILLE_CELLS) return
    val canvas = BrailleCanvas(clip.width, clip.height)
    val session = BrailleSession(canvas, clip, matrix, owner.metrics, color)
    block(session)
    session.canvas.compositeOnto(
      grid = grid,
      originCol = clip.left,
      originRow = clip.top,
      defaultFg = color,
      preserveBackground = true,
    )
  }

  private class BrailleSession(
    val canvas: BrailleCanvas,
    val clip: CellRect,
    val matrix: Matrix2D,
    val metrics: TerminalMetrics,
    val color: TerminalColor.Rgb,
  ) {
    private val invCellW = 2.0 / metrics.cellPixelWidth.toDouble()
    private val invCellH = 4.0 / metrics.cellPixelHeight.toDouble()
    private val originDotX = clip.left.toDouble() * 2.0
    private val originDotY = clip.top.toDouble() * 4.0

    fun toDot(localX: Double, localY: Double): DoubleArray {
      val wx = mapXDouble(matrix, localX, localY)
      val wy = mapYDouble(matrix, localX, localY)
      return doubleArrayOf(wx * invCellW - originDotX, wy * invCellH - originDotY)
    }

    fun isFiniteFloatBounds(minX: Double, minY: Double, maxX: Double, maxY: Double): Boolean {
      if (!allFiniteDoubles(minX, minY, maxX, maxY)) return false
      val outsideX = maxX < -1.0 || minX > canvas.pixelWidth
      val outsideY = maxY < -1.0 || minY > canvas.pixelHeight
      if (outsideX || outsideY) return false
      return allFitInFloat(minX, minY, maxX, maxY)
    }

    fun drawClippedSegment(x0: Double, y0: Double, x1: Double, y1: Double) {
      if (!allFiniteDoubles(x0, y0, x1, y1)) return
      val clipped =
        clipDoubleSegment(
          x0 = x0,
          y0 = y0,
          x1 = x1,
          y1 = y1,
          maxX = canvas.pixelWidth.toDouble(),
          maxY = canvas.pixelHeight.toDouble(),
        ) ?: return
      canvas.drawLine(
        clipped[0].toFloat(),
        clipped[1].toFloat(),
        clipped[2].toFloat(),
        clipped[3].toFloat(),
        color,
      )
    }

    fun drawPolylineAndFill(xs: DoubleArray, ys: DoubleArray, closed: Boolean, filled: Boolean) {
      if (xs.isEmpty()) return
      if (xs.size == 1) {
        drawClippedSegment(xs[0], ys[0], xs[0], ys[0])
        return
      }
      if (filled && xs.size >= 3) {
        fillBoundedPolygon(xs, ys)
      }
      for (i in 0 until xs.size - 1) {
        drawClippedSegment(xs[i], ys[i], xs[i + 1], ys[i + 1])
      }
      if (closed) {
        drawClippedSegment(xs[xs.lastIndex], ys[ys.lastIndex], xs[0], ys[0])
      }
    }

    private fun fillBoundedPolygon(xs: DoubleArray, ys: DoubleArray) {
      val fxs = FloatArray(xs.size)
      val fys = FloatArray(ys.size)
      for (i in xs.indices) {
        val x = xs[i]
        val y = ys[i]
        if (!fitsInFloat(x) || !fitsInFloat(y)) return
        fxs[i] = x.toFloat()
        fys[i] = y.toFloat()
      }
      canvas.fillPolygon(fxs, fys, xs.size, color)
    }
  }

  private companion object {
    const val MAX_BRAILLE_CELLS = 1_000_000L
    const val FULL_CIRCLE_DEG = 360.0
    const val DEG_PER_STEP = 6.0
    const val MIN_ARC_STEPS = 12
  }
}

private class ArcBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

private class SampledArcSpec(
  val bounds: ArcBounds,
  val startDeg: Double,
  val sweepDeg: Double,
  val useCenter: Boolean,
  val filled: Boolean,
)

private fun allFiniteDoubles(vararg values: Double): Boolean {
  for (value in values) {
    if (!value.isFinite()) return false
  }
  return true
}

private fun fitsInFloat(value: Double): Boolean = value.isFinite() && abs(value) <= Float.MAX_VALUE

private fun allFitInFloat(vararg values: Double): Boolean {
  for (value in values) {
    if (!fitsInFloat(value)) return false
  }
  return true
}

private fun mapXDouble(matrix: Matrix2D, x: Double, y: Double): Double =
  matrix.m00.toDouble() * x + matrix.m01.toDouble() * y + matrix.m02.toDouble()

private fun mapYDouble(matrix: Matrix2D, x: Double, y: Double): Double =
  matrix.m10.toDouble() * x + matrix.m11.toDouble() * y + matrix.m12.toDouble()

private fun clipDoubleSegment(
  x0: Double,
  y0: Double,
  x1: Double,
  y1: Double,
  maxX: Double,
  maxY: Double,
): DoubleArray? {
  val dx = x1 - x0
  val dy = y1 - y0
  val t = doubleArrayOf(0.0, 1.0)
  val inside =
    clipEdge(-dx, x0 + 1.0, t) &&
      clipEdge(dx, maxX - x0, t) &&
      clipEdge(-dy, y0 + 1.0, t) &&
      clipEdge(dy, maxY - y0, t)
  if (!inside) return null
  val cx0 = x0 + dx * t[0]
  val cy0 = y0 + dy * t[0]
  val cx1 = x0 + dx * t[1]
  val cy1 = y0 + dy * t[1]
  return if (allFiniteDoubles(cx0, cy0, cx1, cy1)) doubleArrayOf(cx0, cy0, cx1, cy1) else null
}

private fun clipEdge(p: Double, q: Double, t: DoubleArray): Boolean {
  if (p == 0.0) return q >= 0.0
  val r = q / p
  return if (p < 0.0) {
    if (r > t[1]) {
      false
    } else {
      if (r > t[0]) t[0] = r
      true
    }
  } else {
    if (r < t[0]) {
      false
    } else {
      if (r < t[1]) t[1] = r
      true
    }
  }
}
