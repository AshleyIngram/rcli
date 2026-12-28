package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.text.TerminalTextLayout
import codes.ingram.rcli.ansi.text.TextDecoration
import codes.ingram.rcli.ansi.text.TextLayoutOptions
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.PaintStateStack
import codes.ingram.rcli.core.paint.TypefaceSpec
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.kitty.raster.CornerRadii
import codes.ingram.rcli.kitty.raster.FloatRect
import codes.ingram.rcli.kitty.raster.Mesh2D
import codes.ingram.rcli.kitty.raster.PixelRect
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.allFinite
import codes.ingram.rcli.kitty.raster.drawArc
import codes.ingram.rcli.kitty.raster.drawBitmap
import codes.ingram.rcli.kitty.raster.drawCircle
import codes.ingram.rcli.kitty.raster.drawLine
import codes.ingram.rcli.kitty.raster.drawMesh2D
import codes.ingram.rcli.kitty.raster.drawOval
import codes.ingram.rcli.kitty.raster.drawPath
import codes.ingram.rcli.kitty.raster.drawRect
import codes.ingram.rcli.kitty.raster.drawRoundRect
import codes.ingram.rcli.kitty.raster.drawText
import codes.ingram.rcli.kitty.raster.drawTextOnPath
import codes.ingram.rcli.kitty.raster.drawTweenPath
import java.util.HashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private data class SyncedPathEntry(val data: FloatArray, val winding: Int)

/**
 * Hybrid Kitty [PaintContext] combining native OSC 66 terminal text cells with Skiko-rasterized
 * vector, bitmap, gradient, mesh, and graphics-layer z-planes via [HybridLayerCompositor].
 */
@Suppress("TooManyFunctions") // Mandatory subclass of upstream 40-abstract-method PaintContext
class KittyHybridPaintContext(
  context: RemoteContext,
  val metrics: TerminalMetrics,
  val surface: TerminalSurfaceWriter,
  val variableTextSizing: Boolean = true,
  val allowFractionalTextSizing: Boolean = true,
) : PaintContext(context), AutoCloseable {
  private val paintStack: PaintStateStack = PaintStateStack()
  private val matrixSaved: ArrayDeque<Matrix2D> = ArrayDeque()
  private var currentMatrix: Matrix2D = Matrix2D.IDENTITY
  private val glSavedMatrices: ArrayDeque<Matrix2D> = ArrayDeque()
  private val gridClipDepthStack: ArrayDeque<Int> = ArrayDeque()
  private var gridClipDepth: Int = 0
  private val syncedPaths: HashMap<Int, SyncedPathEntry> = HashMap()
  private val meshes: HashMap<Int, Mesh2D> = HashMap()

  internal val compositor: HybridLayerCompositor = HybridLayerCompositor(metrics, ::resolveBitmap)

  override fun savePaint() {
    paintStack.savePaint()
  }

  override fun restorePaint() {
    if (paintStack.depth > 0) paintStack.restorePaint()
  }

  override fun applyPaint(paintBundle: PaintBundle) {
    paintStack.apply(this, paintBundle)
  }

  override fun replacePaint(paintBundle: PaintBundle) {
    paintStack.replace(this, paintBundle)
  }

  override fun reset() {
    while (gridClipDepth > 0) {
      try {
        surface.grid.popClip()
        gridClipDepth--
      } catch (_: IllegalStateException) {
        gridClipDepth = 0
      }
    }
    gridClipDepthStack.clear()
    matrixSaved.clear()
    glSavedMatrices.clear()
    currentMatrix = Matrix2D.IDENTITY
    paintStack.reset()
    compositor.reset()
  }

  override fun endFrame() {
    compositor.flushTo(surface)
  }

  override fun close() {
    compositor.close()
    syncedPaths.clear()
    meshes.clear()
  }

  override fun matrixSave() {
    compositor.checkNotClosed()
    matrixSaved.addLast(currentMatrix)
    gridClipDepthStack.addLast(gridClipDepth)
    compositor.save()
  }

  override fun matrixRestore() {
    compositor.checkNotClosed()
    if (matrixSaved.isEmpty()) return
    currentMatrix = matrixSaved.removeLast()
    val targetClipDepth = gridClipDepthStack.removeLast()
    while (gridClipDepth > targetClipDepth) {
      surface.grid.popClip()
      gridClipDepth--
    }
    compositor.restore(currentMatrix)
  }

  override fun translate(translateX: Float, translateY: Float) {
    matrixTranslate(translateX, translateY)
  }

  override fun matrixTranslate(translateX: Float, translateY: Float) {
    if (allFinite(translateX, translateY))
      updateMatrix { currentMatrix.translate(translateX, translateY) }
  }

  override fun scale(scaleX: Float, scaleY: Float) {
    matrixScale(scaleX, scaleY, 0f, 0f)
  }

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
    if (allFinite(scaleX, scaleY, centerX, centerY)) {
      updateMatrix { currentMatrix.scale(scaleX, scaleY, centerX, centerY) }
    }
  }

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) {
    if (allFinite(rotate, pivotX, pivotY))
      updateMatrix { currentMatrix.rotate(rotate, pivotX, pivotY) }
  }

  override fun matrixSkew(skewX: Float, skewY: Float) {
    if (allFinite(skewX, skewY)) updateMatrix { currentMatrix.skew(skewX, skewY) }
  }

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) {
    compositor.checkNotClosed()
    ensurePathSynced(pathId)
    val pathMatrix = compositor.paths.measureMatrix(pathId, fraction, vOffset, flags) ?: return
    updateMatrix { currentMatrix.concat(pathMatrix) }
  }

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
    compositor.checkNotClosed()
    if (!compositor.isInsideGraphicsLayer) {
      surface.grid.pushClip(mapDrawBounds(left, top, right, bottom, 0f))
      gridClipDepth++
    }
    val isNonRect = !currentMatrix.isAxisAlignedScaleAndTranslate
    compositor.recordClip(RecordedClip.Rect(left, top, right, bottom), currentMatrix, isNonRect)
  }

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) {
    compositor.checkNotClosed()
    if (!compositor.isInsideGraphicsLayer) {
      surface.grid.pushClip(mapDrawBounds(0f, 0f, width, height, 0f))
      gridClipDepth++
    }
    val radii =
      CornerRadii(
        topStart = topStart,
        topEnd = topEnd,
        bottomEnd = bottomEnd,
        bottomStart = bottomStart,
      )
    val hasRadius =
      allFinite(topStart, topEnd, bottomStart, bottomEnd) &&
        (topStart > 0f || topEnd > 0f || bottomStart > 0f || bottomEnd > 0f)
    val isNonRect = hasRadius || !currentMatrix.isAxisAlignedScaleAndTranslate
    compositor.recordClip(RecordedClip.RoundRect(width, height, radii), currentMatrix, isNonRect)
  }

  override fun clipPath(pathId: Int, regionOp: Int) {
    compositor.checkNotClosed()
    ensurePathSynced(pathId)
    compositor.recordClip(RecordedClip.Path(pathId, regionOp), currentMatrix, isNonRect = true)
  }

  override fun drawRect(x: Float, y: Float, w: Float, h: Float) {
    val paint = paintStack.current
    drawVector(mapDrawBounds(x, y, w, h, computeStrokePad(paint)), paint) {
      it.drawRect(x, y, w, h, paint)
    }
  }

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) {
    val paint = paintStack.current
    drawVector(mapDrawBounds(left, top, right, bottom, computeStrokePad(paint)), paint) {
      it.drawRoundRect(left, top, right, bottom, radiusX, radiusY, paint)
    }
  }

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) {
    val paint = paintStack.current
    drawVector(mapDrawBounds(left, top, right, bottom, computeStrokePad(paint)), paint) {
      it.drawOval(left, top, right, bottom, paint)
    }
  }

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) {
    val paint = paintStack.current
    val bounds =
      mapDrawBounds(
        centerX - radius,
        centerY - radius,
        centerX + radius,
        centerY + radius,
        computeStrokePad(paint),
      )
    drawVector(bounds, paint) { it.drawCircle(centerX, centerY, radius, paint) }
  }

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    val paint = paintStack.current
    drawVector(mapDrawBounds(left, top, right, bottom, computeStrokePad(paint)), paint) {
      it.drawArc(FloatRect(left, top, right, bottom), startAngle, sweepAngle, false, paint)
    }
  }

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    val paint = paintStack.current
    drawVector(mapDrawBounds(left, top, right, bottom, computeStrokePad(paint)), paint) {
      it.drawArc(FloatRect(left, top, right, bottom), startAngle, sweepAngle, true, paint)
    }
  }

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    val paint = paintStack.current
    val pad = max(1f, computeStrokePad(paint, forceStroke = true))
    drawVector(mapDrawBounds(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2), pad), paint) {
      it.drawLine(x1, y1, x2, y2, paint)
    }
  }

  override fun drawPath(id: Int, start: Float, end: Float) {
    compositor.checkNotClosed()
    ensurePathSynced(id)
    val path = compositor.paths.get(id) ?: return
    val paint = paintStack.current
    val bounds =
      if (path.fillMode.isInverse) {
        CellRect(0, 0, metrics.columns, metrics.rows)
      } else {
        val pb = path.bounds
        mapDrawBounds(pb.left, pb.top, pb.right, pb.bottom, computeStrokePad(paint))
      }
    drawVector(bounds, paint) { it.drawPath(id, paint, start, end) }
  }

  override fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, stop: Float) {
    compositor.checkNotClosed()
    ensurePathSynced(path1Id)
    ensurePathSynced(path2Id)
    val p1 = compositor.paths.get(path1Id) ?: return
    val p2 = compositor.paths.get(path2Id) ?: return
    val paint = paintStack.current
    val b1 = p1.bounds
    val b2 = p2.bounds
    val bounds =
      mapDrawBounds(
        min(b1.left, b2.left),
        min(b1.top, b2.top),
        max(b1.right, b2.right),
        max(b1.bottom, b2.bottom),
        computeStrokePad(paint),
      )
    drawVector(bounds, paint) { it.drawTweenPath(path1Id, path2Id, tween, paint, start, stop) }
  }

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) {
    compositor.checkNotClosed()
    ensurePathSynced(path1)
    ensurePathSynced(path2)
    if (compositor.paths.tween(out, path1, path2, tween)) syncedPaths.remove(out)
  }

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) {
    compositor.checkNotClosed()
    ensurePathSynced(path1)
    ensurePathSynced(path2)
    if (compositor.paths.combine(out, path1, path2, operation)) syncedPaths.remove(out)
  }

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) {
    compositor.checkNotClosed()
    val bitmap = resolveBitmap(id) ?: return
    val paint = paintStack.current
    drawBitmapChecked(mapDrawBounds(left, top, right, bottom, 0f), paint) {
      it.drawBitmap(bitmap, FloatRect(left, top, right, bottom), null, paint)
    }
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
    compositor.checkNotClosed()
    val bitmap = resolveBitmap(id) ?: return
    val paint = paintStack.current
    val dst =
      FloatRect(dstLeft.toFloat(), dstTop.toFloat(), dstRight.toFloat(), dstBottom.toFloat())
    drawBitmapChecked(mapDrawBounds(dst.left, dst.top, dst.right, dst.bottom, 0f), paint) {
      it.drawBitmap(bitmap, dst, PixelRect(srcLeft, srcTop, srcRight, srcBottom), paint)
    }
  }

  @Suppress("LongParameterList") // Mandatory 8-param override of PaintContext.setMesh
  override fun setMesh(
    meshId: Int,
    layout: Int,
    uCount: Int,
    vCount: Int,
    verts: FloatArray,
    uv: FloatArray,
    colors: IntArray,
    indices: IntArray,
  ) {
    if (verts.isEmpty()) return
    meshes[meshId] =
      Mesh2D(
        vertices = verts.copyOf(),
        uvs = uv.takeIf { it.isNotEmpty() }?.copyOf(),
        colors = colors.takeIf { it.isNotEmpty() }?.copyOf(),
        indices = indices.takeIf { it.isNotEmpty() }?.copyOf(),
      )
  }

  override fun drawMesh(meshId: Int, blend: Int, imageId: Int) {
    compositor.checkNotClosed()
    val mesh = meshes[meshId] ?: return
    val bounds = computeMeshBoundsCells(mesh.vertices, currentMatrix, metrics)
    val texture = if (imageId > 0) resolveBitmap(imageId) else null
    val paint = paintStack.current
    drawBitmapChecked(bounds, paint) { it.drawMesh2D(mesh, paint, blend, texture) }
  }

  override fun startGraphicsLayer(w: Int, h: Int) {
    compositor.checkNotClosed()
    val cellBounds =
      mapDrawBounds(0f, 0f, w.toFloat(), h.toFloat(), 0f).intersect(surface.grid.currentClip)
    glSavedMatrices.addLast(currentMatrix)
    compositor.startGraphicsLayer(w, h, currentMatrix, cellBounds)
    currentMatrix = Matrix2D.IDENTITY
  }

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) {
    compositor.setGraphicsLayer(attributes)
  }

  override fun endGraphicsLayer() {
    compositor.checkNotClosed()
    val parentMatrix = glSavedMatrices.removeLastOrNull() ?: Matrix2D.IDENTITY
    currentMatrix = parentMatrix
    compositor.endGraphicsLayer(parentMatrix)
  }

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun getTextBounds(textId: Int, start: Int, end: Int, flags: Int, bounds: FloatArray) {
    if (bounds.size < 4) return
    val sliced = getText(textId)?.let { UnicodeTextMeasurer.sliceText(it, start, end) }.orEmpty()
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val sizing = resolveSizing(paint)
    if (sliced.isEmpty()) {
      bounds[0] = 0f
      bounds[1] =
        if ((flags and TEXT_MEASURE_FONT_HEIGHT) != 0) -(metrics.cellPixelHeight * sizing.cellSpan)
        else 0f
      bounds[2] = 0f
      bounds[3] = 0f
      return
    }
    if (sizing.forceSkiko || fontBytes != null) {
      measureTextWithSkiko(sliced, paint, fontBytes, bounds)
      return
    }
    UnicodeTextMeasurer.measureBounds(
      text = sliced,
      start = 0,
      end = sliced.length,
      metrics = HybridTextSupport.scaledMetrics(metrics, sizing.cellSpan),
      outBounds = bounds,
    )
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
    val paint = paintStack.current
    val sizing = resolveSizing(paint)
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
    val terminalLayout =
      UnicodeTextMeasurer.layoutText(
        text = rawText,
        metrics = HybridTextSupport.scaledMetrics(metrics, sizing.cellSpan),
        options = options,
        start = start,
        end = end,
        decoration = TextDecoration(useUnderline = underline, strikethrough = strikethrough),
      )
    return KittyTextLayout(
      terminalLayout = terminalLayout,
      textScale = sizing.textScale,
      cellSpan = sizing.cellSpan,
      forceSkiko = sizing.forceSkiko || resolveFontBytes(paint) != null,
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
    compositor.checkNotClosed()
    if (!allFinite(x, y) || HybridTextSupport.isSingular(currentMatrix)) return
    val sliced = getText(textID)?.let { UnicodeTextMeasurer.sliceText(it, start, end) } ?: return
    if (sliced.isEmpty()) return
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val sizing = resolveSizing(paint)
    val run = TextRunRequest(sliced, x, y, rtl)
    val nativeOk =
      !sizing.forceSkiko &&
        canUseNative(paint, fontBytes) &&
        paintNativeTextRunIfEligible(run, paint, sizing, currentMatrix, surface.grid, compositor)
    if (nativeOk) return
    val approxW = max(paint.textSize * sliced.length, metrics.cellPixelWidth)
    val pad = computeStrokePad(paint)
    drawVector(
      mapDrawBounds(x, y - paint.textSize, x + approxW, y + paint.textSize * 0.35f, pad),
      paint,
    ) {
      it.drawText(sliced, x, y, paint, fontBytes)
    }
  }

  override fun drawComplexText(textLayout: RcPlatformServices.ComputedTextLayout?) {
    compositor.checkNotClosed()
    if (HybridTextSupport.isSingular(currentMatrix)) return
    val layout =
      when (textLayout) {
        is KittyTextLayout -> textLayout
        is TerminalTextLayout -> KittyTextLayout(textLayout, TextScale.NORMAL, cellSpan = 1)
        else -> return
      }
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val nativeOk =
      !layout.forceSkiko &&
        canUseNative(paint, fontBytes) &&
        paintNativeComplexTextIfEligible(layout, paint, currentMatrix, surface.grid, compositor)
    if (nativeOk) return
    val term = layout.terminalLayout
    val bounds = mapDrawBounds(0f, 0f, term.getWidth(), term.getHeight(), computeStrokePad(paint))
    drawVector(bounds, paint) { drawComplexTextLinesOnSkiko(it, layout, metrics, paint, fontBytes) }
  }

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) {
    compositor.checkNotClosed()
    val text = getText(textId)?.takeIf { it.isNotEmpty() } ?: return
    ensurePathSynced(pathId)
    val pb = compositor.paths.get(pathId)?.bounds ?: return
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val pad = abs(vOffset) + paint.textSize + computeStrokePad(paint)
    drawVector(mapDrawBounds(pb.left, pb.top, pb.right, pb.bottom, pad), paint) {
      it.drawTextOnPath(text, pathId, hOffset, vOffset, paint, fontBytes)
    }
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
    compositor.checkNotClosed()
    val text = getText(textId)?.takeIf { it.isNotEmpty() } ?: return
    if (!allFinite(centerX, centerY, radius, startAngle, warpRadiusOffset) || radius <= 0f) return
    val pathData = buildCircleArcPathData(centerX, centerY, radius, startAngle)
    if (!compositor.paths.put(HybridTextSupport.CIRCLE_TEMP_PATH_ID, pathData)) return
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val pad = abs(warpRadiusOffset) + paint.textSize + computeStrokePad(paint)
    val b =
      mapDrawBounds(centerX - radius, centerY - radius, centerX + radius, centerY + radius, pad)
    drawVector(b, paint) {
      it.drawTextOnPath(
        text,
        HybridTextSupport.CIRCLE_TEMP_PATH_ID,
        0f,
        warpRadiusOffset,
        paint,
        fontBytes,
      )
    }
  }

  private fun canUseNative(paint: PaintState, fontBytes: ByteArray?): Boolean =
    HybridTextSupport.canUseNativeText(
      currentMatrix,
      paint,
      compositor.hasNonRectClip,
      compositor.isInsideGraphicsLayer,
      fontBytes != null,
    )

  private fun resolveSizing(paint: PaintState): TextSizingChoice =
    HybridTextSupport.resolveTextSizing(
      paint.textSize,
      metrics,
      variableTextSizing,
      allowFractionalTextSizing,
    )

  private inline fun drawVector(
    cellBounds: CellRect,
    paint: PaintState,
    block: (SkikoCanvasBackend) -> Unit,
  ) = drawOnCompositor(cellBounds, skip = isInvisibleSolidDraw(paint), block = block)

  private inline fun drawBitmapChecked(
    cellBounds: CellRect,
    paint: PaintState,
    block: (SkikoCanvasBackend) -> Unit,
  ) {
    val srcOver =
      paint.blendMode == PaintBundle.BLEND_MODE_SRC_OVER ||
        paint.blendMode == PaintBundle.BLEND_MODE_NULL
    drawOnCompositor(cellBounds, skip = srcOver && paint.alpha == 0f, block = block)
  }

  private inline fun drawOnCompositor(
    cellBounds: CellRect,
    skip: Boolean,
    block: (SkikoCanvasBackend) -> Unit,
  ) {
    compositor.checkNotClosed()
    if (skip) return
    val bounds =
      if (compositor.isInsideGraphicsLayer) cellBounds
      else cellBounds.intersect(surface.grid.currentClip)
    if (!compositor.isInsideGraphicsLayer && bounds.isEmpty) return
    compositor.draw(bounds, currentMatrix, block = block)
  }

  private fun mapDrawBounds(l: Float, t: Float, r: Float, b: Float, pad: Float): CellRect =
    HybridTextSupport.mapLocalBoundsToCells(currentMatrix, metrics, l, t, r, b, pad)

  private fun ensurePathSynced(id: Int) {
    val data = mContext.getPathData(id) ?: return
    val winding = mContext.mRemoteComposeState.getPathWinding(id)
    val existing = syncedPaths[id]
    if (existing != null && existing.winding == winding && existing.data.contentEquals(data)) return
    if (compositor.paths.put(id, data, winding))
      syncedPaths[id] = SyncedPathEntry(data.copyOf(), winding)
  }

  private fun resolveBitmap(id: Int): DecodedBitmap? =
    (mContext as? TerminalRemoteContext)?.getBitmap(id)

  private fun resolveFontBytes(paint: PaintState): ByteArray? {
    val remote = mContext as? TerminalRemoteContext ?: return null
    val spec = paint.typeface as? TypefaceSpec.Generic ?: return null
    return remote.getFontData(spec.family)
  }

  private inline fun updateMatrix(mutation: () -> Matrix2D) {
    compositor.checkNotClosed()
    try {
      currentMatrix = mutation()
      compositor.setMatrix(currentMatrix)
    } catch (_: IllegalArgumentException) {
      // Overflowing finite transforms leave currentMatrix intact.
    }
  }
}
