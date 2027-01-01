package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.DrawTextOnCircle
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.canvas.BrailleCanvas
import codes.ingram.rcli.ansi.canvas.HIGH_PRECISION_MC
import codes.ingram.rcli.ansi.canvas.LARGE_COORD_THRESHOLD
import codes.ingram.rcli.ansi.canvas.clipBigDecimalSegment
import codes.ingram.rcli.ansi.canvas.mergeBrailleChar
import codes.ingram.rcli.ansi.text.GraphemeCluster
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.math.BigDecimal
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
  fun drawTransformedRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) {
    val style = owner.paintStateStack.current.style
    val filled = style != PaintBundle.STYLE_STROKE
    val stroked = style != PaintBundle.STYLE_FILL
    withBrailleSession(solidInterior = filled, stroked = stroked) { session ->
      val (xs, ys) =
        buildRectPolygon(
          left = left.toDouble(),
          top = top.toDouble(),
          right = right.toDouble(),
          bottom = bottom.toDouble(),
          radiusX = radiusX.toDouble(),
          radiusY = radiusY.toDouble(),
        )
      session.drawPolylineAndFill(xs, ys, closed = true, filled = filled)
    }
  }

  fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    if (!StandardPaintSupport.allFinite(x1, y1, x2, y2)) return
    withBrailleSession(stroked = true) { session ->
      session.drawLocalSegment(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble())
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
    paintLinearText(UnicodeTextMeasurer.graphemes(text), localX, localTopY, fg, matrix)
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
    val radians = Math.toRadians(normalizeAngleDeg(spec.startAngle.toDouble()))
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
    paintLinearText(graphemes, localX, localTopY, fg, matrix)
  }

  private fun paintLinearText(
    graphemes: List<GraphemeCluster>,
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
    StandardPaintSupport.paintGraphemeRow(
      grid = owner.surface.grid,
      startCol = StandardPaintSupport.pxToCell(fx, owner.metrics.cellPixelWidth),
      row = StandardPaintSupport.pxToCell(fy, owner.metrics.cellPixelHeight),
      graphemes = graphemes,
      fg = fg,
      attrs = StandardPaintSupport.resolveTextAttrs(owner.paintStateStack.current),
      defaultBackdrop = owner.activeDefaultBackdrop,
      blendMode = owner.paintStateStack.current.blendMode,
    )
  }

  private fun drawEllipseBounds(left: Double, top: Double, right: Double, bottom: Double) {
    val style = owner.paintStateStack.current.style
    val filled = style != PaintBundle.STYLE_STROKE
    val stroked = style != PaintBundle.STYLE_FILL
    withBrailleSession(solidInterior = filled, stroked = stroked) { session ->
      if (isScaleRelativeAxisAligned(session.matrix) && session.strokeRadii == null) {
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
    val style = owner.paintStateStack.current.style
    val filled = style != PaintBundle.STYLE_STROKE
    val stroked = style != PaintBundle.STYLE_FILL
    val normalizedStartDeg = normalizeAngleDeg(startAngle.toDouble())
    val normalizedStartFloat = normalizedStartDeg.toFloat()
    withBrailleSession(solidInterior = filled, stroked = stroked) { session ->
      val positiveAxisAligned =
        isScaleRelativeAxisAligned(session.matrix) &&
          session.matrix.m00 > 0f &&
          session.matrix.m11 > 0f
      val canUseDirectArc = positiveAxisAligned && session.strokeRadii == null
      if (canUseDirectArc && (useCenter || !filled)) {
        val p0 = session.toDot(left, top)
        val p1 = session.toDot(right, bottom)
        if (session.isFiniteFloatBounds(p0[0], p0[1], p1[0], p1[1])) {
          val l = p0[0].toFloat()
          val t = p0[1].toFloat()
          val r = p1[0].toFloat()
          val b = p1[1].toFloat()
          when {
            !useCenter ->
              session.canvas.drawArc(l, t, r, b, normalizedStartFloat, sweepAngle, session.color)
            filled ->
              session.canvas.fillSector(l, t, r, b, normalizedStartFloat, sweepAngle, session.color)
            else ->
              session.canvas.drawSector(l, t, r, b, normalizedStartFloat, sweepAngle, session.color)
          }
        }
      } else {
        val spec =
          SampledArcSpec(
            bounds = ArcBounds(left, top, right, bottom),
            startDeg = normalizedStartDeg,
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
    val baseStartDeg = normalizeAngleDeg(spec.startDeg)
    val clampedSweep = spec.sweepDeg.coerceIn(-FULL_CIRCLE_DEG, FULL_CIRCLE_DEG)
    val isFullCircle = abs(spec.sweepDeg) >= FULL_CIRCLE_DEG
    val steps = max(MIN_ARC_STEPS, ceil(abs(clampedSweep) / DEG_PER_STEP).toInt())
    val includeCenter = spec.useCenter && !isFullCircle
    val count = steps + 1 + if (includeCenter) 1 else 0
    val xs = DoubleArray(count)
    val ys = DoubleArray(count)
    var idx = 0
    if (includeCenter) {
      xs[idx] = cx
      ys[idx] = cy
      idx++
    }
    for (step in 0..steps) {
      val rad = Math.toRadians(baseStartDeg + clampedSweep * (step.toDouble() / steps))
      xs[idx] = cx + rx * cos(rad)
      ys[idx] = cy + ry * sin(rad)
      idx++
    }
    session.drawPolylineAndFill(
      localXs = xs,
      localYs = ys,
      closed = isFullCircle || includeCenter,
      filled = spec.filled,
    )
  }

  private fun drawPathData(data: FloatArray, start: Float, end: Float) {
    val parsed = StandardPathCodec.parseContours(data) ?: return
    val trimmed = StandardPathCodec.trimContours(parsed, start, end)
    if (trimmed.isEmpty()) return
    val isFullRange = start <= 0f && end >= 1f
    val style = owner.paintStateStack.current.style
    val filled = isFullRange && style != PaintBundle.STYLE_STROKE
    val stroked = !filled || style == PaintBundle.STYLE_FILL_AND_STROKE
    withBrailleSession(solidInterior = filled, stroked = stroked) { session ->
      for (contour in trimmed) {
        session.drawPolylineAndFill(
          localXs = contour.xs,
          localYs = contour.ys,
          closed = contour.closed && isFullRange,
          filled = filled,
        )
      }
    }
  }

  private inline fun withBrailleSession(
    solidInterior: Boolean = false,
    stroked: Boolean = false,
    block: (BrailleSession) -> Unit,
  ) {
    val matrix = owner.matrixStack.current
    if (
      StandardPaintSupport.isSingular(matrix) ||
        !StandardPaintSupport.allFinite(matrix.m02, matrix.m12)
    ) {
      return
    }
    val paint = owner.paintStateStack.current
    if (ArgbBlending.isDst(paint.blendMode)) return
    val texture = TextureShaderSampler.resolve(paint, owner::resolveBitmap)
    val hasShader = paint.gradient != null || texture != null
    val solidColor =
      if (hasShader) null else StandardPaintSupport.resolveEffectiveColor(paint) ?: return
    val grid = owner.surface.grid
    val clip = grid.currentClip
    if (clip.isEmpty || clip.width.toLong() * clip.height.toLong() > MAX_BRAILLE_CELLS) return
    val strokeRadii =
      ThickStrokeRasterizer.resolveDotRadii(
        strokeWidth = if (stroked) paint.strokeWidth else 0f,
        matrix = matrix,
        metrics = owner.metrics,
      )
    val effectiveSolidInterior = solidInterior || strokeRadii != null
    val canvas = BrailleCanvas(clip.width, clip.height)
    val sessionColor =
      if (solidColor != null && ArgbBlending.alpha(solidColor.argb) > 0) {
        solidColor
      } else {
        TerminalColor.Rgb(OPAQUE_BLACK)
      }
    val session = BrailleSession(canvas, clip, matrix, owner.metrics, sessionColor, strokeRadii)
    block(session)
    compositeVectorSession(
      canvas = canvas,
      grid = grid,
      clip = clip,
      matrix = matrix,
      metrics = owner.metrics,
      style =
        VectorCompositeStyle(
          paint = paint,
          solidColor = solidColor,
          texture = texture,
          solidInterior = effectiveSolidInterior,
          defaultBackdrop = owner.activeDefaultBackdrop,
        ),
    )
  }

  private class BrailleSession(
    val canvas: BrailleCanvas,
    val clip: CellRect,
    val matrix: Matrix2D,
    val metrics: TerminalMetrics,
    val color: TerminalColor.Rgb,
    val strokeRadii: StrokeDotRadii? = null,
  ) {
    private val invCellW = 2.0 / metrics.cellPixelWidth.toDouble()
    private val invCellH = 4.0 / metrics.cellPixelHeight.toDouble()
    private val originDotX = clip.left.toDouble() * 2.0
    private val originDotY = clip.top.toDouble() * 4.0
    private val maxTranslate = max(abs(matrix.m02.toDouble()), abs(matrix.m12.toDouble()))
    private val maxLinear =
      max(
        max(abs(matrix.m00.toDouble()), abs(matrix.m01.toDouble())),
        max(abs(matrix.m10.toDouble()), abs(matrix.m11.toDouble())),
      )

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

    fun drawLocalSegment(lx0: Double, ly0: Double, lx1: Double, ly1: Double) {
      if (!allFiniteDoubles(lx0, ly0, lx1, ly1)) return
      val maxLocal = max(max(abs(lx0), abs(ly0)), max(abs(lx1), abs(ly1)))
      val maxTerm = maxLinear * maxLocal
      val withinFastPath =
        maxLocal <= LARGE_COORD_THRESHOLD &&
          maxTranslate <= LARGE_COORD_THRESHOLD &&
          maxTerm.isFinite() &&
          maxTerm <= LARGE_COORD_THRESHOLD
      if (withinFastPath) {
        val p0 = toDot(lx0, ly0)
        val p1 = toDot(lx1, ly1)
        val finiteDots = allFiniteDoubles(p0[0], p0[1], p1[0], p1[1])
        val maxDot = max(max(abs(p0[0]), abs(p0[1])), max(abs(p1[0]), abs(p1[1])))
        if (finiteDots && maxDot <= LARGE_COORD_THRESHOLD) {
          drawDotSegment(p0[0], p0[1], p1[0], p1[1])
          return
        }
      }
      val d0 = toDotBigDecimal(lx0, ly0)
      val d1 = toDotBigDecimal(lx1, ly1)
      val padX = strokeRadii?.let { min(it.rx, LARGE_COORD_THRESHOLD) } ?: 0.0
      val padY = strokeRadii?.let { min(it.ry, LARGE_COORD_THRESHOLD) } ?: 0.0
      val clipped =
        clipBigDecimalSegment(
          coords = arrayOf(d0[0], d0[1], d1[0], d1[1]),
          minX = -1.0 - padX,
          minY = -1.0 - padY,
          maxX = canvas.pixelWidth + 1.0 + padX,
          maxY = canvas.pixelHeight + 1.0 + padY,
        ) ?: return
      if (strokeRadii != null) {
        ThickStrokeRasterizer.drawThickSegment(
          canvas,
          clipped[0],
          clipped[1],
          clipped[2],
          clipped[3],
          strokeRadii,
          color,
        )
      } else {
        canvas.drawLine(
          clipped[0].toFloat(),
          clipped[1].toFloat(),
          clipped[2].toFloat(),
          clipped[3].toFloat(),
          color,
        )
      }
    }

    private fun drawDotSegment(x0: Double, y0: Double, x1: Double, y1: Double) {
      if (strokeRadii != null) {
        ThickStrokeRasterizer.drawThickSegment(canvas, x0, y0, x1, y1, strokeRadii, color)
      } else {
        canvas.drawClippedLine(x0, y0, x1, y1, color)
      }
    }

    private fun toDotBigDecimal(localX: Double, localY: Double): Array<BigDecimal> {
      val bx = BigDecimal(localX)
      val by = BigDecimal(localY)
      val wx =
        BigDecimal(matrix.m00.toDouble())
          .multiply(bx, HIGH_PRECISION_MC)
          .add(
            BigDecimal(matrix.m01.toDouble()).multiply(by, HIGH_PRECISION_MC),
            HIGH_PRECISION_MC,
          )
          .add(BigDecimal(matrix.m02.toDouble()), HIGH_PRECISION_MC)
      val wy =
        BigDecimal(matrix.m10.toDouble())
          .multiply(bx, HIGH_PRECISION_MC)
          .add(
            BigDecimal(matrix.m11.toDouble()).multiply(by, HIGH_PRECISION_MC),
            HIGH_PRECISION_MC,
          )
          .add(BigDecimal(matrix.m12.toDouble()), HIGH_PRECISION_MC)
      val invW =
        BigDecimal(2.0).divide(BigDecimal(metrics.cellPixelWidth.toDouble()), HIGH_PRECISION_MC)
      val invH =
        BigDecimal(4.0).divide(BigDecimal(metrics.cellPixelHeight.toDouble()), HIGH_PRECISION_MC)
      val dotX =
        wx.multiply(invW, HIGH_PRECISION_MC).subtract(BigDecimal(originDotX), HIGH_PRECISION_MC)
      val dotY =
        wy.multiply(invH, HIGH_PRECISION_MC).subtract(BigDecimal(originDotY), HIGH_PRECISION_MC)
      return arrayOf(dotX, dotY)
    }

    fun drawPolylineAndFill(
      localXs: DoubleArray,
      localYs: DoubleArray,
      closed: Boolean,
      filled: Boolean,
    ) {
      if (localXs.isEmpty()) return
      if (localXs.size == 1) {
        drawLocalSegment(localXs[0], localYs[0], localXs[0], localYs[0])
        return
      }
      if (filled && localXs.size >= 3) {
        fillBoundedPolygon(localXs, localYs)
      }
      for (i in 0 until localXs.size - 1) {
        drawLocalSegment(localXs[i], localYs[i], localXs[i + 1], localYs[i + 1])
      }
      if (closed) {
        drawLocalSegment(
          localXs[localXs.lastIndex],
          localYs[localYs.lastIndex],
          localXs[0],
          localYs[0],
        )
      }
    }

    private fun fillBoundedPolygon(localXs: DoubleArray, localYs: DoubleArray) {
      val fxs = FloatArray(localXs.size)
      val fys = FloatArray(localYs.size)
      for (i in localXs.indices) {
        val pt = toDot(localXs[i], localYs[i])
        val x = pt[0]
        val y = pt[1]
        if (!fitsInFloat(x) || !fitsInFloat(y)) return
        fxs[i] = x.toFloat()
        fys[i] = y.toFloat()
      }
      canvas.fillPolygon(fxs, fys, localXs.size, color)
    }
  }

  private companion object {
    const val MAX_BRAILLE_CELLS = 1_000_000L
    const val DEG_PER_STEP = 6.0
    const val MIN_ARC_STEPS = 12
    const val OPAQUE_BLACK = 0xFF000000.toInt()
  }
}

private const val FULL_CIRCLE_DEG = 360.0
private const val BRAILLE_BLANK = '\u2800'
private const val BRAILLE_FULL = '\u28FF'

private class VectorCompositeStyle(
  val paint: PaintState,
  val solidColor: TerminalColor.Rgb?,
  val texture: ResolvedTextureShader?,
  val solidInterior: Boolean,
  val defaultBackdrop: TerminalColor.Rgb?,
)

private fun compositeVectorSession(
  canvas: BrailleCanvas,
  grid: CellGrid,
  clip: CellRect,
  matrix: Matrix2D,
  metrics: TerminalMetrics,
  style: VectorCompositeStyle,
) {
  val solidColor = style.solidColor
  val hasShader = style.paint.gradient != null || style.texture != null
  val needsCustomComposite = hasShader || style.solidInterior
  val needsBlend =
    (solidColor != null && !ArgbBlending.isOpaque(solidColor.argb)) ||
      !ArgbBlending.isSrcOver(style.paint.blendMode)
  if (needsCustomComposite || needsBlend) {
    compositeVectorBraille(canvas, grid, clip, matrix, metrics, style)
  } else if (solidColor != null) {
    canvas.compositeOnto(
      grid = grid,
      originCol = clip.left,
      originRow = clip.top,
      defaultFg = solidColor,
      preserveBackground = true,
    )
  }
}

private fun compositeVectorBraille(
  canvas: BrailleCanvas,
  grid: CellGrid,
  clip: CellRect,
  matrix: Matrix2D,
  metrics: TerminalMetrics,
  style: VectorCompositeStyle,
) {
  val needsInverse = style.paint.gradient != null || style.texture != null
  val inverse = if (needsInverse) InverseAffine2D(matrix) else null
  if (needsInverse && inverse?.isValid != true) return
  val cellW = metrics.cellPixelWidth.toDouble()
  val cellH = metrics.cellPixelHeight.toDouble()
  for (row in 0 until clip.height) {
    val dstRow = clip.top + row
    val wy = (dstRow + 0.5) * cellH
    val wyTop = (dstRow + 0.25) * cellH
    val wyBot = (dstRow + 0.75) * cellH
    val existingCells = List(clip.width) { grid[clip.left + it, dstRow] }
    for (col in 0 until clip.width) {
      val ch = canvas.cellChar(col, row)
      if (ch == BRAILLE_BLANK) continue
      val dstCol = clip.left + col
      resolveVectorCell(
          ch = ch,
          existing = existingCells[col],
          style = style,
          inverse = inverse,
          worldX = (dstCol + 0.5) * cellW,
          worldY = wy,
          worldYTop = wyTop,
          worldYBot = wyBot,
        )
        ?.let { grid[dstCol, dstRow] = it }
    }
  }
}

@Suppress("LongParameterList")
private fun resolveVectorCell(
  ch: Char,
  existing: Cell,
  style: VectorCompositeStyle,
  inverse: InverseAffine2D?,
  worldX: Double,
  worldY: Double,
  worldYTop: Double,
  worldYBot: Double,
): Cell? {
  val texture = style.texture
  val useHalfBlock = style.solidInterior && ch == BRAILLE_FULL
  if (texture != null && inverse != null && useHalfBlock) {
    return TextureShaderSampler.sampleHalfBlockCell(
      resolved = texture,
      paint = style.paint,
      inverse = inverse,
      worldX = worldX,
      worldYTop = worldYTop,
      worldYBot = worldYBot,
      backdrop = existing.bg,
      defaultBackdrop = style.defaultBackdrop,
    )
  }
  val sampled = sampleVectorCell(style, inverse, worldX, worldY) ?: return null
  return buildVectorCell(
    ch = ch,
    sampled = sampled,
    backdrop = existing.bg,
    existingGrapheme = existing.grapheme,
    style = style,
  )
}

private fun buildVectorCell(
  ch: Char,
  sampled: TerminalColor.Rgb,
  backdrop: TerminalColor,
  existingGrapheme: String,
  style: VectorCompositeStyle,
): Cell {
  val resolved = blendWithMode(sampled, backdrop, style.paint.blendMode, style.defaultBackdrop)
  if (style.solidInterior && ch == BRAILLE_FULL) {
    return Cell(grapheme = " ", fg = TerminalColor.Default, bg = resolved)
  }
  return if (resolved == TerminalColor.Default) {
    Cell(
      grapheme = ch.toString(),
      fg = style.defaultBackdrop ?: TerminalColor.Default,
      bg = backdrop,
    )
  } else {
    Cell(grapheme = mergeBrailleChar(ch, existingGrapheme).toString(), fg = resolved, bg = backdrop)
  }
}

private fun sampleVectorCell(
  style: VectorCompositeStyle,
  inverse: InverseAffine2D?,
  worldX: Double,
  worldY: Double,
): TerminalColor.Rgb? =
  when {
    inverse != null && style.paint.gradient != null ->
      GradientSampler.sampleEffectiveColor(
        paint = style.paint,
        localX = inverse.mapLocalX(worldX, worldY),
        localY = inverse.mapLocalY(worldX, worldY),
      )
    inverse != null && style.texture != null ->
      TextureShaderSampler.sampleEffectiveColor(
        resolved = style.texture,
        paint = style.paint,
        localX = inverse.mapLocalX(worldX, worldY),
        localY = inverse.mapLocalY(worldX, worldY),
      )
    else -> style.solidColor
  }

private class ArcBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

private class SampledArcSpec(
  val bounds: ArcBounds,
  val startDeg: Double,
  val sweepDeg: Double,
  val useCenter: Boolean,
  val filled: Boolean,
)

private fun normalizeAngleDeg(angle: Double): Double =
  ((angle % FULL_CIRCLE_DEG) + FULL_CIRCLE_DEG) % FULL_CIRCLE_DEG

private const val ROUND_RECT_CORNER_SEGMENTS: Int = 6

private fun buildRectPolygon(
  left: Double,
  top: Double,
  right: Double,
  bottom: Double,
  radiusX: Double,
  radiusY: Double,
): Pair<DoubleArray, DoubleArray> {
  val rx = min(radiusX.coerceAtLeast(0.0), (right - left) * 0.5)
  val ry = min(radiusY.coerceAtLeast(0.0), (bottom - top) * 0.5)
  if (rx <= 0.0 || ry <= 0.0) {
    return doubleArrayOf(left, right, right, left) to doubleArrayOf(top, top, bottom, bottom)
  }
  val ptsPerCorner = ROUND_RECT_CORNER_SEGMENTS + 1
  val xs = DoubleArray(ptsPerCorner * 4)
  val ys = DoubleArray(ptsPerCorner * 4)
  val centersX = doubleArrayOf(right - rx, right - rx, left + rx, left + rx)
  val centersY = doubleArrayOf(top + ry, bottom - ry, bottom - ry, top + ry)
  val startAngles = doubleArrayOf(-90.0, 0.0, 90.0, 180.0)
  var idx = 0
  for (corner in 0 until 4) {
    val cx = centersX[corner]
    val cy = centersY[corner]
    val startDeg = startAngles[corner]
    for (step in 0..ROUND_RECT_CORNER_SEGMENTS) {
      val rad = Math.toRadians(startDeg + 90.0 * step / ROUND_RECT_CORNER_SEGMENTS)
      xs[idx] = cx + rx * cos(rad)
      ys[idx] = cy + ry * sin(rad)
      idx++
    }
  }
  return xs to ys
}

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
