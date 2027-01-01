package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.MatrixFromPath
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.canvas.BoxDrawingPainter
import codes.ingram.rcli.ansi.text.TerminalTextLayout
import codes.ingram.rcli.ansi.text.TextDecoration
import codes.ingram.rcli.ansi.text.TextLayoutOptions
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.MatrixStack
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.PaintStateStack
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.util.HashMap
import kotlin.math.atan2

/**
 * Standard ANSI [PaintContext] rendering RemoteCompose drawing commands onto a
 * [TerminalSurfaceWriter]'s character-cell grid.
 *
 * Couples the transform stack ([matrixStack]) with [codes.ingram.rcli.core.surface.CellGrid]
 * clipping inside [matrixSave] and [matrixRestore] so upstream `PaintContext.save()`, `restore()`,
 * and `saveLayer(...)` never leak clips across sibling components.
 */
@Suppress("TooManyFunctions") // Mandatory subclass of upstream 40-abstract-method PaintContext
class StandardPaintContext(
  context: RemoteContext,
  metrics: TerminalMetrics,
  surface: TerminalSurfaceWriter,
  internal val defaultBackdrop: TerminalColor.Rgb? = null,
) : PaintContext(context) {
  internal var metrics: TerminalMetrics = metrics
    private set

  internal var surface: TerminalSurfaceWriter = surface
    private set

  internal val activeDefaultBackdrop: TerminalColor.Rgb?
    get() = if (savedMainState == null) defaultBackdrop else null

  internal val paintStateStack: PaintStateStack = PaintStateStack()
  internal var matrixStack: MatrixStack = MatrixStack()
    private set

  internal var clipDepthStack: ArrayDeque<Int> = ArrayDeque()
    private set

  internal var pixelClipStack: ArrayDeque<PixelClipRect> = ArrayDeque()
    private set

  internal var currentClipDepth: Int = 0
    private set

  private val vectorDrawer: StandardVectorDrawer = StandardVectorDrawer(this)
  private val bitmapDrawer: HalfBlockBitmapDrawer = HalfBlockBitmapDrawer(this)
  internal val offscreenBitmaps: StandardOffscreenBitmaps = StandardOffscreenBitmaps()
  internal var savedMainState: SavedCanvasState? = null

  internal fun swapCanvasState(
    newSurface: TerminalSurfaceWriter,
    newMetrics: TerminalMetrics,
    newMatrixStack: MatrixStack,
    newClipDepthStack: ArrayDeque<Int>,
    newPixelClipStack: ArrayDeque<PixelClipRect>,
    newClipDepth: Int,
  ) {
    surface = newSurface
    metrics = newMetrics
    matrixStack = newMatrixStack
    clipDepthStack = newClipDepthStack
    pixelClipStack = newPixelClipStack
    currentClipDepth = newClipDepth
  }

  override fun savePaint() {
    paintStateStack.savePaint()
  }

  override fun restorePaint() {
    if (paintStateStack.depth > 0) {
      paintStateStack.restorePaint()
    }
  }

  override fun applyPaint(paintBundle: PaintBundle) {
    paintStateStack.apply(this, paintBundle)
  }

  override fun replacePaint(paintBundle: PaintBundle) {
    paintStateStack.replace(this, paintBundle)
  }

  /**
   * Resets transform, clip, and paint stacks back to their root state.
   *
   * Safe and idempotent even if `surface.grid.reset()` was called beforehand after a frame with
   * unbalanced clips.
   */
  override fun reset() {
    if (savedMainState != null) {
      offscreenBitmaps.finishActiveTarget()
      restoreMainCanvasState()
    }
    while (currentClipDepth > 0) {
      try {
        surface.grid.popClip()
        currentClipDepth--
      } catch (_: IllegalStateException) {
        currentClipDepth = 0
      }
    }
    clipDepthStack.clear()
    pixelClipStack.clear()
    matrixStack.reset()
    paintStateStack.reset()
  }

  override fun matrixSave() {
    matrixStack.save()
    clipDepthStack.addLast(currentClipDepth)
  }

  override fun matrixRestore() {
    if (clipDepthStack.isEmpty()) return
    val savedClipDepth = clipDepthStack.removeLast()
    while (currentClipDepth > savedClipDepth) {
      surface.grid.popClip()
      if (pixelClipStack.isNotEmpty()) pixelClipStack.removeLast()
      currentClipDepth--
    }
    matrixStack.restore()
  }

  override fun translate(translateX: Float, translateY: Float) {
    matrixTranslate(translateX, translateY)
  }

  override fun matrixTranslate(translateX: Float, translateY: Float) {
    if (!StandardPaintSupport.allFinite(translateX, translateY)) return
    tryUpdateMatrix { matrixStack.translate(translateX, translateY) }
  }

  override fun scale(scaleX: Float, scaleY: Float) {
    matrixScale(scaleX, scaleY, 0f, 0f)
  }

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
    val origin = centerX.isNaN() && centerY.isNaN()
    val px = if (origin) 0f else centerX
    val py = if (origin) 0f else centerY
    if (!StandardPaintSupport.allFinite(scaleX, scaleY, px, py)) return
    tryUpdateMatrix { matrixStack.scale(scaleX, scaleY, px, py) }
  }

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) {
    val origin = pivotX.isNaN() && pivotY.isNaN()
    val px = if (origin) 0f else pivotX
    val py = if (origin) 0f else pivotY
    if (!StandardPaintSupport.allFinite(rotate, px, py)) return
    tryUpdateMatrix { matrixStack.rotate(rotate, px, py) }
  }

  override fun matrixSkew(skewX: Float, skewY: Float) {
    if (!StandardPaintSupport.allFinite(skewX, skewY)) return
    tryUpdateMatrix { matrixStack.skew(skewX, skewY) }
  }

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
    val clipCellRect =
      StandardPaintSupport.mapRectToCellRect(
        matrix = matrixStack.current,
        metrics = metrics,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
      )
    val mappedPx = mapRectToPixelClip(matrixStack.current, left, top, right, bottom)
    pushClipRect(clipCellRect, mappedPx)
  }

  internal fun pushClipRect(cellRect: CellRect, pixelRect: PixelClipRect) {
    surface.grid.pushClip(cellRect)
    val nextPx = pixelClipStack.lastOrNull()?.intersect(pixelRect) ?: pixelRect
    pixelClipStack.addLast(nextPx)
    currentClipDepth++
  }

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) {
    clipRect(0f, 0f, width, height)
  }

  override fun drawRect(x: Float, y: Float, w: Float, h: Float) {
    paintRectangle(left = x, top = y, right = w, bottom = h)
  }

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) {
    if (!StandardPaintSupport.allFinite(radiusX, radiusY)) return
    paintRectangle(
      left = left,
      top = top,
      right = right,
      bottom = bottom,
      radiusX = radiusX.coerceAtLeast(0f),
      radiusY = radiusY.coerceAtLeast(0f),
    )
  }

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) {
    if (bounds.size < 4) return
    val rawText = getText(textId)
    val sliced = rawText?.let { UnicodeTextMeasurer.sliceText(it, start, end) }.orEmpty()
    if (sliced.isEmpty()) {
      bounds[0] = 0f
      bounds[1] = if ((flags and TEXT_MEASURE_FONT_HEIGHT) != 0) -metrics.cellPixelHeight else 0f
      bounds[2] = 0f
      bounds[3] = 0f
      return
    }
    UnicodeTextMeasurer.measureBounds(
      text = sliced,
      start = 0,
      end = sliced.length,
      metrics = metrics,
      outBounds = bounds,
    )
  }

  override fun drawTextRun(
    textID: Int,
    start: Int,
    end: Int,
    contextStart: Int,
    contextEnd: Int,
    x: Float,
    y: Float,
    rtl: Boolean,
  ) {
    if (
      !StandardPaintSupport.allFinite(x, y) || StandardPaintSupport.isSingular(matrixStack.current)
    ) {
      return
    }
    val fg = StandardPaintSupport.resolveEffectiveColor(paintStateStack.current) ?: return
    val rawText = getText(textID) ?: return
    val sliced = UnicodeTextMeasurer.sliceText(rawText, start, end)
    if (sliced.isEmpty()) return

    val topY = y - metrics.cellPixelHeight
    val matrix = matrixStack.current
    val mappedX = matrix.mapX(x, topY)
    val mappedY = matrix.mapY(x, topY)
    val midY = matrix.mapY(x, y - metrics.cellPixelHeight * 0.5f).toDouble()
    val insidePixelClip = pixelClipStack.lastOrNull()?.containsY(midY) ?: true
    if (insidePixelClip && StandardPaintSupport.allFinite(mappedX, mappedY)) {
      val graphemes =
        StandardPaintSupport.reorderForDisplay(UnicodeTextMeasurer.graphemes(sliced), rtl)
      StandardPaintSupport.paintGraphemeRow(
        grid = surface.grid,
        startCol = StandardPaintSupport.pxToCell(mappedX, metrics.cellPixelWidth),
        row = StandardPaintSupport.pxToCell(mappedY, metrics.cellPixelHeight),
        graphemes = graphemes,
        fg = fg,
        attrs = StandardPaintSupport.resolveTextAttrs(paintStateStack.current),
        defaultBackdrop = activeDefaultBackdrop,
        blendMode = paintStateStack.current.blendMode,
      )
    }
  }

  @Suppress("LongParameterList") // Mandatory 17-param override of PaintContext.layoutComplexText
  override fun layoutComplexText(
    textId: Int,
    start: Int,
    end: Int,
    alignment: Int,
    overflow: Int,
    maxLines: Int,
    maxWidth: Float,
    maxHeight: Float,
    letterSpacing: Float,
    lineHeightAdd: Float,
    lineHeightMultiplier: Float,
    lineBreakStrategy: Int,
    hyphenationFrequency: Int,
    justificationMode: Int,
    underline: Boolean,
    strikethrough: Boolean,
    flags: Int,
  ): RcPlatformServices.ComputedTextLayout? {
    val rawText = getText(textId) ?: return null
    val options =
      TextLayoutOptions(
        maxWidthPx = maxWidth,
        maxHeightPx = maxHeight,
        maxLines = maxLines,
        alignment = alignment,
        overflow = overflow,
        lineHeightAdd = lineHeightAdd,
        lineHeightMultiplier = lineHeightMultiplier,
      )
    val decoration = TextDecoration(useUnderline = underline, strikethrough = strikethrough)
    return UnicodeTextMeasurer.layoutText(
      text = rawText,
      metrics = metrics,
      options = options,
      start = start,
      end = end,
      decoration = decoration,
    )
  }

  override fun drawComplexText(textLayout: RcPlatformServices.ComputedTextLayout?) {
    val matrix = matrixStack.current
    if (textLayout !is TerminalTextLayout || StandardPaintSupport.isSingular(matrix)) return
    val paint = paintStateStack.current
    val fg = StandardPaintSupport.resolveEffectiveColor(paint) ?: return
    val attrs =
      StandardPaintSupport.resolveTextAttrs(
        paint = paint,
        underline = textLayout.useUnderline,
        strikethrough = textLayout.strikethrough,
      )
    for (lineIndex in textLayout.lines.indices) {
      val line = textLayout.lines[lineIndex]
      if (line.graphemes.isNotEmpty()) {
        val localX = line.xOffsetCells * metrics.cellPixelWidth
        val localY = lineIndex * textLayout.lineHeightPx
        val mappedX = matrix.mapX(localX, localY)
        val mappedY = matrix.mapY(localX, localY)
        if (StandardPaintSupport.allFinite(mappedX, mappedY)) {
          StandardPaintSupport.paintGraphemeRow(
            grid = surface.grid,
            startCol = StandardPaintSupport.pxToCell(mappedX, metrics.cellPixelWidth),
            row = StandardPaintSupport.pxToCell(mappedY, metrics.cellPixelHeight),
            graphemes = line.graphemes,
            fg = fg,
            attrs = attrs,
            defaultBackdrop = activeDefaultBackdrop,
            blendMode = paint.blendMode,
          )
        }
      }
    }
  }

  private fun paintRectangle(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float = 0f,
    radiusY: Float = 0f,
  ) {
    val paint = paintStateStack.current
    if (ArgbBlending.isDst(paint.blendMode)) return
    if (
      !StandardPaintSupport.allFinite(left, top, right, bottom) || left == right || top == bottom
    ) {
      return
    }
    val normLeft = minOf(left, right)
    val normTop = minOf(top, bottom)
    val normRight = maxOf(left, right)
    val normBottom = maxOf(top, bottom)
    if (!isRectScreenAxisAligned(matrixStack.current)) {
      vectorDrawer.drawTransformedRect(normLeft, normTop, normRight, normBottom, radiusX, radiusY)
      return
    }
    val rounded = radiusX > 0f && radiusY > 0f
    val cellRect =
      StandardPaintSupport.mapRectToCellRect(
        matrix = matrixStack.current,
        metrics = metrics,
        left = normLeft,
        top = normTop,
        right = normRight,
        bottom = normBottom,
      )
    if (cellRect.isEmpty) return

    when (paint.style) {
      PaintBundle.STYLE_STROKE -> {
        StandardPaintSupport.resolveEffectiveColor(paint)?.let { color ->
          drawBorderWithBlendMode(cellRect, color, paint, rounded)
        }
      }
      PaintBundle.STYLE_FILL_AND_STROKE -> {
        fillAxisAlignedRect(cellRect, paint)
        StandardPaintSupport.resolveEffectiveColor(paint)?.let { borderColor ->
          drawBorderWithBlendMode(cellRect, borderColor, paint, rounded)
        }
      }
      else -> fillAxisAlignedRect(cellRect, paint)
    }
  }

  private fun drawBorderWithBlendMode(
    cellRect: CellRect,
    color: TerminalColor.Rgb,
    paint: PaintState,
    rounded: Boolean,
  ) {
    if (ArgbBlending.isSrcOver(paint.blendMode)) {
      BoxDrawingPainter.drawBorder(
        grid = surface.grid,
        rect = cellRect,
        style = StandardPaintSupport.resolveBorderStyle(paint, rounded),
        fg = color,
        bg = null,
      )
      return
    }
    drawNonSrcOverBorder(
      grid = surface.grid,
      rect = cellRect,
      color = color,
      blendMode = paint.blendMode,
      style = StandardPaintSupport.resolveBorderStyle(paint, rounded),
      defaultBackdrop = activeDefaultBackdrop,
    )
  }

  internal fun resolveBitmap(id: Int): DecodedBitmap? =
    offscreenBitmaps.resolveSnapshot(id) ?: (mContext as? TerminalRemoteContext)?.getBitmap(id)

  private fun fillAxisAlignedRect(cellRect: CellRect, paint: PaintState) {
    val texture = TextureShaderSampler.resolve(paint, ::resolveBitmap)
    when {
      paint.gradient != null -> fillGradient(cellRect, paint)
      texture != null -> fillTexture(cellRect, paint, texture)
      else ->
        StandardPaintSupport.resolveEffectiveColor(paint)?.let { color ->
          fillBlended(cellRect, color, paint.blendMode)
        }
    }
  }

  private fun fillTexture(rect: CellRect, paint: PaintState, texture: ResolvedTextureShader) {
    val grid = surface.grid
    val visible = rect.intersect(grid.currentClip)
    if (visible.isEmpty) return
    val inverse = InverseAffine2D(matrixStack.current)
    if (!inverse.isValid) return
    val cellW = metrics.cellPixelWidth.toDouble()
    val cellH = metrics.cellPixelHeight.toDouble()
    for (row in visible.top until visible.bottom) {
      val wyTop = (row + 0.25) * cellH
      val wyBot = (row + 0.75) * cellH
      val backdrops = List(visible.width) { grid[visible.left + it, row].bg }
      backdrops.forEachIndexed { offset, backdrop ->
        val col = visible.left + offset
        val cell =
          TextureShaderSampler.sampleHalfBlockCell(
            resolved = texture,
            paint = paint,
            inverse = inverse,
            worldX = (col + 0.5) * cellW,
            worldYTop = wyTop,
            worldYBot = wyBot,
            backdrop = backdrop,
            defaultBackdrop = activeDefaultBackdrop,
          ) ?: return@forEachIndexed
        grid[col, row] = cell
      }
    }
  }

  private fun fillGradient(rect: CellRect, paint: PaintState) {
    val grid = surface.grid
    val visible = rect.intersect(grid.currentClip)
    if (visible.isEmpty) return
    val inverse = InverseAffine2D(matrixStack.current)
    if (!inverse.isValid) return
    val cellW = metrics.cellPixelWidth.toDouble()
    val cellH = metrics.cellPixelHeight.toDouble()
    for (row in visible.top until visible.bottom) {
      val wy = (row + 0.5) * cellH
      val backdrops = List(visible.width) { grid[visible.left + it, row].bg }
      backdrops.forEachIndexed { offset, backdrop ->
        val col = visible.left + offset
        val wx = (col + 0.5) * cellW
        val sampled =
          GradientSampler.sampleEffectiveColor(
            paint = paint,
            localX = inverse.mapLocalX(wx, wy),
            localY = inverse.mapLocalY(wx, wy),
          ) ?: return@forEachIndexed
        val bg = blendWithMode(sampled, backdrop, paint.blendMode, activeDefaultBackdrop)
        grid[col, row] = Cell(grapheme = " ", bg = bg)
      }
    }
  }

  /**
   * Fills [rect] with [color] composited via [blendMode] over each cell's existing background. A
   * cell still on the terminal's own background blends over [activeDefaultBackdrop] when known, or
   * takes [color] as-is when [activeDefaultBackdrop] is `null`.
   */
  private fun fillBlended(rect: CellRect, color: TerminalColor.Rgb, blendMode: Int) {
    val grid = surface.grid
    if (ArgbBlending.isSrcOver(blendMode) && ArgbBlending.isOpaque(color.argb)) {
      BoxDrawingPainter.fillRect(grid = grid, rect = rect, bg = color)
      return
    }
    if (blendMode == PaintBundle.BLEND_MODE_CLEAR) {
      BoxDrawingPainter.fillRect(grid = grid, rect = rect, bg = TerminalColor.Default)
      return
    }
    val visible = rect.intersect(grid.currentClip)
    for (row in visible.top until visible.bottom) {
      // Read first: writing over half of a wide character also resets the other half.
      val backdrops = List(visible.width) { grid[visible.left + it, row].bg }
      backdrops.forEachIndexed { offset, backdrop ->
        val bg = blendWithMode(color, backdrop, blendMode, activeDefaultBackdrop)
        grid[visible.left + offset, row] = Cell(grapheme = " ", bg = bg)
      }
    }
  }

  private inline fun tryUpdateMatrix(mutation: () -> Unit) {
    try {
      mutation()
    } catch (_: IllegalArgumentException) {
      // Overflowing finite transforms leave matrixStack.current intact.
    }
  }

  // Vector, path, curved-text fallback, and half-block bitmap delegations.

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    vectorDrawer.drawLine(x1, y1, x2, y2)
  }

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) {
    vectorDrawer.drawCircle(centerX, centerY, radius)
  }

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) {
    vectorDrawer.drawOval(left, top, right, bottom)
  }

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    vectorDrawer.drawArc(left, top, right, bottom, startAngle, sweepAngle)
  }

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    vectorDrawer.drawSector(left, top, right, bottom, startAngle, sweepAngle)
  }

  override fun drawPath(id: Int, start: Float, end: Float) {
    vectorDrawer.drawPath(id, start, end)
  }

  override fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, stop: Float) {
    vectorDrawer.drawTweenPath(path1Id, path2Id, tween, start, stop)
  }

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) {
    vectorDrawer.tweenPath(out, path1, path2, tween)
  }

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) {
    vectorDrawer.combinePath(out, path1, path2, operation)
  }

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) {
    bitmapDrawer.drawBitmap(id, left, top, right, bottom)
  }

  @Suppress("LongParameterList") // Mandatory 10-param override of PaintContext.drawBitmap
  override fun drawBitmap(
    id: Int,
    srcLeft: Int,
    srcTop: Int,
    srcRight: Int,
    srcBottom: Int,
    dstLeft: Int,
    dstTop: Int,
    dstRight: Int,
    dstBottom: Int,
    cdId: Int,
  ) {
    bitmapDrawer.drawBitmap(
      id = id,
      src = BitmapSourceRect(srcLeft, srcTop, srcRight, srcBottom),
      dst =
        BitmapDestRect(
          dstLeft.toDouble(),
          dstTop.toDouble(),
          dstRight.toDouble(),
          dstBottom.toDouble(),
        ),
    )
  }

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) {
    vectorDrawer.drawTextOnPath(textId, pathId, hOffset, vOffset)
  }

  @Suppress("LongParameterList") // Mandatory 8-param override of PaintContext.drawTextOnCircle
  override fun drawTextOnCircle(
    textId: Int,
    centerX: Float,
    centerY: Float,
    radius: Float,
    startAngle: Float,
    warpRadiusOffset: Float,
    alignment: Int,
    placement: Int,
  ) {
    vectorDrawer.drawTextOnCircle(
      textId = textId,
      spec =
        CircleTextPlacement(
          centerX = centerX,
          centerY = centerY,
          radius = radius,
          startAngle = startAngle,
          warpRadiusOffset = warpRadiusOffset,
          alignment = alignment,
          placement = placement,
        ),
    )
  }

  override fun clipPath(pathId: Int, regionOp: Int) = executeClipPath(pathId, regionOp)

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) {
    if (!StandardPaintSupport.allFinite(fraction, vOffset)) return
    val data = context.getPathData(pathId) ?: return
    val contours = StandardPathCodec.parseContours(data) ?: return
    val sample = StandardPathCodec.samplePosTan(contours, fraction) ?: return
    val hasPos = (flags and MatrixFromPath.POSITION_MATRIX_FLAG) != 0
    val hasTan = (flags and MatrixFromPath.TANGENT_MATRIX_FLAG) != 0
    val tx = ((if (hasPos) sample.x else 0.0) - sample.tanY * vOffset.toDouble()).toFloat()
    val ty = ((if (hasPos) sample.y else 0.0) + sample.tanX * vOffset.toDouble()).toFloat()
    val degrees = if (hasTan) Math.toDegrees(atan2(sample.tanY, sample.tanX)).toFloat() else 0f
    if (!StandardPaintSupport.allFinite(tx, ty, degrees)) return
    tryUpdateMatrix {
      val preview = matrixStack.current.translate(tx, ty)
      if (hasTan) preview.rotate(degrees)
      matrixStack.translate(tx, ty)
      if (hasTan) matrixStack.rotate(degrees)
    }
  }

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) =
    executeDrawToBitmap(bitmapId, mode, color)

  override fun releaseOffscreenBitmaps() = executeReleaseOffscreenBitmaps()

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit
}

internal class SavedCanvasState(
  val surface: TerminalSurfaceWriter,
  val metrics: TerminalMetrics,
  val matrixStack: MatrixStack,
  val clipDepthStack: ArrayDeque<Int>,
  val pixelClipStack: ArrayDeque<PixelClipRect>,
  val currentClipDepth: Int,
)

internal data class PixelClipRect(
  val left: Double,
  val top: Double,
  val right: Double,
  val bottom: Double,
) {
  val isEmpty: Boolean
    get() = left >= right || top >= bottom

  fun containsY(y: Double): Boolean = !isEmpty && y.isFinite() && y >= top && y < bottom

  fun intersect(other: PixelClipRect): PixelClipRect =
    if (isEmpty || other.isEmpty) {
      EMPTY
    } else {
      val l = maxOf(left, other.left)
      val t = maxOf(top, other.top)
      val r = minOf(right, other.right)
      val b = minOf(bottom, other.bottom)
      if (l >= r || t >= b) EMPTY else PixelClipRect(l, t, r, b)
    }

  companion object {
    val EMPTY: PixelClipRect = PixelClipRect(0.0, 0.0, 0.0, 0.0)
  }
}

private fun mapRectToPixelClip(
  matrix: Matrix2D,
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
): PixelClipRect {
  if (StandardPaintSupport.isSingular(matrix)) return PixelClipRect.EMPTY
  if (!StandardPaintSupport.allFinite(left, top, right, bottom) || left >= right || top >= bottom) {
    return PixelClipRect.EMPTY
  }
  val x0 = matrix.mapX(left, top).toDouble()
  val y0 = matrix.mapY(left, top).toDouble()
  val x1 = matrix.mapX(right, top).toDouble()
  val y1 = matrix.mapY(right, top).toDouble()
  val x2 = matrix.mapX(right, bottom).toDouble()
  val y2 = matrix.mapY(right, bottom).toDouble()
  val x3 = matrix.mapX(left, bottom).toDouble()
  val y3 = matrix.mapY(left, bottom).toDouble()
  val minX = minOf(x0, x1, x2, x3)
  val minY = minOf(y0, y1, y2, y3)
  val maxX = maxOf(x0, x1, x2, x3)
  val maxY = maxOf(y0, y1, y2, y3)
  val finite = minX.isFinite() && minY.isFinite() && maxX.isFinite() && maxY.isFinite()
  return if (!finite || minX >= maxX || minY >= maxY) {
    PixelClipRect.EMPTY
  } else {
    PixelClipRect(minX, minY, maxX, maxY)
  }
}
