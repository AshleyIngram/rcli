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
import codes.ingram.rcli.kitty.raster.SkikoRuntimeShaderRegistry
import codes.ingram.rcli.kitty.raster.allFinite
import codes.ingram.rcli.kitty.raster.buildPathFromData
import codes.ingram.rcli.kitty.raster.drawArc
import codes.ingram.rcli.kitty.raster.drawBitmap
import codes.ingram.rcli.kitty.raster.drawCircle
import codes.ingram.rcli.kitty.raster.drawLine
import codes.ingram.rcli.kitty.raster.drawMesh2D
import codes.ingram.rcli.kitty.raster.drawOval
import codes.ingram.rcli.kitty.raster.drawPath
import codes.ingram.rcli.kitty.raster.drawRect
import codes.ingram.rcli.kitty.raster.drawRoundRect
import codes.ingram.rcli.kitty.raster.drawTextOnPath
import codes.ingram.rcli.kitty.raster.drawTweenPath
import java.util.HashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.Shader

private class SyncedPathEntry(
  val data: FloatArray?,
  val winding: Int,
  val isDerived: Boolean = false,
) {
  fun matches(remoteData: FloatArray, remoteWinding: Int): Boolean =
    winding == remoteWinding && data != null && floatArraysRawEquals(data, remoteData)
}

private fun floatArraysRawEquals(a: FloatArray, b: FloatArray): Boolean {
  if (a.size != b.size) return false
  for (i in a.indices) {
    if (a[i].toRawBits() != b[i].toRawBits()) return false
  }
  return true
}

internal data class GlFrame(val parentMatrix: Matrix2D, val savedMatrixFloor: Int)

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
  internal val paintStack: PaintStateStack = PaintStateStack()
  internal val matrixSaved: ArrayDeque<Matrix2D> = ArrayDeque()
  internal var currentMatrix: Matrix2D = Matrix2D.IDENTITY
  internal val glFrames: ArrayDeque<GlFrame> = ArrayDeque()
  internal val gridClipDepthStack: ArrayDeque<Int> = ArrayDeque()
  internal var gridClipDepth: Int = 0
  private val syncedPaths: HashMap<Int, SyncedPathEntry> = HashMap()
  private val meshes: HashMap<Int, Mesh2D> = HashMap()
  internal var lastNativeTextBounds: NativeTextBoundsMeasurement? = null
  internal val runtimeShaders: SkikoRuntimeShaderRegistry = SkikoRuntimeShaderRegistry()

  internal val compositor: HybridLayerCompositor =
    HybridLayerCompositor(metrics, ::resolveBitmap, ::resolveRuntimeShader)

  override fun savePaint() = paintStack.savePaint()

  override fun restorePaint() {
    lastNativeTextBounds = null
    if (paintStack.depth > 0) paintStack.restorePaint()
  }

  override fun applyPaint(paintBundle: PaintBundle) {
    lastNativeTextBounds = null
    paintStack.apply(this, paintBundle)
  }

  override fun replacePaint(paintBundle: PaintBundle) {
    lastNativeTextBounds = null
    paintStack.replace(this, paintBundle)
  }

  override fun reset() {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    while (gridClipDepth > 0) popGridClip()
    gridClipDepthStack.clear()
    matrixSaved.clear()
    glFrames.clear()
    currentMatrix = Matrix2D.IDENTITY
    paintStack.reset()
    val derivedIterator = syncedPaths.entries.iterator()
    while (derivedIterator.hasNext()) {
      val entry = derivedIterator.next()
      if (entry.value.isDerived) {
        compositor.paths.remove(entry.key)
        derivedIterator.remove()
      }
    }
    compositor.reset()
  }

  override fun endFrame() {
    lastNativeTextBounds = null
    executeEndFrame()
  }

  override fun close() {
    lastNativeTextBounds = null
    try {
      compositor.close()
    } finally {
      runtimeShaders.close()
    }
    syncedPaths.clear()
    meshes.clear()
    glFrames.clear()
    matrixSaved.clear()
    gridClipDepthStack.clear()
    gridClipDepth = 0
  }

  override fun matrixSave() {
    compositor.checkNotClosed()
    matrixSaved.addLast(currentMatrix)
    gridClipDepthStack.addLast(gridClipDepth)
    compositor.save()
  }

  override fun matrixRestore() {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    val floor =
      maxOf(
        glFrames.lastOrNull()?.savedMatrixFloor ?: 0,
        compositor.offscreenBitmaps.savedMatrixFloor,
      )
    if (matrixSaved.size <= floor) return
    currentMatrix = matrixSaved.removeLast()
    val targetClipDepth = gridClipDepthStack.removeLast()
    while (gridClipDepth > targetClipDepth) popGridClip()
    compositor.restore(currentMatrix)
  }

  override fun translate(translateX: Float, translateY: Float) =
    matrixTranslate(translateX, translateY)

  override fun matrixTranslate(translateX: Float, translateY: Float) {
    if (allFinite(translateX, translateY)) {
      updateMatrix { currentMatrix.translate(translateX, translateY) }
    }
  }

  override fun scale(scaleX: Float, scaleY: Float) = matrixScale(scaleX, scaleY, 0f, 0f)

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
    val origin = centerX.isNaN() && centerY.isNaN()
    val px = if (origin) 0f else centerX
    val py = if (origin) 0f else centerY
    if (allFinite(scaleX, scaleY, px, py)) {
      updateMatrix { currentMatrix.scale(scaleX, scaleY, px, py) }
    }
  }

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) {
    val origin = pivotX.isNaN() && pivotY.isNaN()
    val px = if (origin) 0f else pivotX
    val py = if (origin) 0f else pivotY
    if (allFinite(rotate, px, py)) {
      updateMatrix { currentMatrix.rotate(rotate, px, py) }
    }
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
    lastNativeTextBounds = null
    if (!allFinite(left, top, right, bottom)) return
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
    lastNativeTextBounds = null
    if (!allFinite(width, height, topStart, topEnd, bottomStart, bottomEnd)) return
    if (!compositor.isInsideGraphicsLayer) {
      surface.grid.pushClip(mapDrawBounds(0f, 0f, width, height, 0f))
      gridClipDepth++
    }
    val radii = CornerRadii(topStart, topEnd, bottomEnd = bottomEnd, bottomStart = bottomStart)
    val hasRadius = topStart > 0f || topEnd > 0f || bottomStart > 0f || bottomEnd > 0f
    val isNonRect = hasRadius || !currentMatrix.isAxisAlignedScaleAndTranslate
    compositor.recordClip(RecordedClip.RoundRect(width, height, radii), currentMatrix, isNonRect)
  }

  override fun clipPath(pathId: Int, regionOp: Int) {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    ensurePathSynced(pathId)
    compositor.recordClip(RecordedClip.Path(pathId, regionOp), currentMatrix, isNonRect = true)
  }

  override fun drawRect(x: Float, y: Float, w: Float, h: Float) {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    val rect = FloatRect.normalizedOrNull(x, y, w, h) ?: return
    val paint = paintStack.current
    drawShapeVector(rect.left, rect.top, rect.right, rect.bottom, paint) {
      it.drawRect(rect.left, rect.top, rect.right, rect.bottom, paint)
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
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    val rect = FloatRect.normalizedOrNull(left, top, right, bottom) ?: return
    val paint = paintStack.current
    drawShapeVector(rect.left, rect.top, rect.right, rect.bottom, paint) {
      it.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, radiusX, radiusY, paint)
    }
  }

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) {
    val paint = paintStack.current
    drawShapeVector(left, top, right, bottom, paint) {
      it.drawOval(left, top, right, bottom, paint)
    }
  }

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) {
    val paint = paintStack.current
    drawShapeVector(
      centerX - radius,
      centerY - radius,
      centerX + radius,
      centerY + radius,
      paint,
    ) {
      it.drawCircle(centerX, centerY, radius, paint)
    }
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
    drawShapeVector(left, top, right, bottom, paint) {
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
    drawShapeVector(left, top, right, bottom, paint) {
      it.drawArc(FloatRect(left, top, right, bottom), startAngle, sweepAngle, true, paint)
    }
  }

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    val paint = paintStack.current
    val pad = max(1f, strokePad(paint, forceStroke = true))
    drawVector(mapDrawBounds(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2), pad), paint) {
      it.drawLine(x1, y1, x2, y2, paint)
    }
  }

  override fun drawPath(id: Int, start: Float, end: Float) {
    compositor.checkNotClosed()
    ensurePathSynced(id)
    val path = compositor.paths.get(id) ?: return
    val paint = paintStack.current
    val pad = strokePad(paint)
    val bounds =
      if (path.fillMode.isInverse) {
        CellRect(0, 0, metrics.columns, metrics.rows)
      } else {
        val pb = path.bounds
        mapDrawBounds(pb.left, pb.top, pb.right, pb.bottom, pad)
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
    val pad = strokePad(paint)
    val bounds =
      if (p1.fillMode.isInverse || p2.fillMode.isInverse) {
        CellRect(0, 0, metrics.columns, metrics.rows)
      } else {
        val b1 = p1.bounds
        val b2 = p2.bounds
        mapDrawBounds(
          min(b1.left, b2.left),
          min(b1.top, b2.top),
          max(b1.right, b2.right),
          max(b1.bottom, b2.bottom),
          pad,
        )
      }
    drawVector(bounds, paint) { it.drawTweenPath(path1Id, path2Id, tween, paint, start, stop) }
  }

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) {
    compositor.checkNotClosed()
    ensurePathSynced(path1)
    ensurePathSynced(path2)
    if (compositor.paths.tween(out, path1, path2, tween)) markPathDerived(out)
  }

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) {
    compositor.checkNotClosed()
    ensurePathSynced(path1)
    ensurePathSynced(path2)
    if (compositor.paths.combine(out, path1, path2, operation)) markPathDerived(out)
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
    lastNativeTextBounds = null
    glFrames.addLast(GlFrame(parentMatrix = currentMatrix, savedMatrixFloor = matrixSaved.size))
    compositor.startGraphicsLayer(w, h, currentMatrix)
    currentMatrix = Matrix2D.IDENTITY
  }

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) =
    compositor.setGraphicsLayer(attributes)

  override fun endGraphicsLayer() {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    val frame = glFrames.removeLastOrNull() ?: return
    unwindSavesTo(frame.savedMatrixFloor)
    currentMatrix = frame.parentMatrix
    compositor.endGraphicsLayer(frame.parentMatrix)
  }

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) {
    lastNativeTextBounds = null
    executeDrawToBitmap(bitmapId, mode, color)
  }

  override fun releaseOffscreenBitmaps() = executeReleaseOffscreenBitmaps()

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun getTextBounds(textId: Int, start: Int, end: Int, flags: Int, bounds: FloatArray) =
    executeGetTextBounds(textId, start, end, flags, bounds)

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
        metrics = HybridTextSupport.scaledMetrics(metrics, sizing.layoutScale),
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
      layoutScale = sizing.layoutScale,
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
  ) = executeDrawTextRun(textID, start, end, x, y, rtl)

  override fun drawComplexText(textLayout: RcPlatformServices.ComputedTextLayout?) {
    compositor.checkNotClosed()
    if (HybridTextSupport.isSingular(currentMatrix)) return
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val layout =
      when (textLayout) {
        is KittyTextLayout -> textLayout
        is TerminalTextLayout ->
          KittyTextLayout(
            textLayout,
            TextScale.NORMAL,
            cellSpan = 1,
            forceSkiko = fontBytes != null,
          )
        else -> return
      }
    val nativeOk =
      !layout.forceSkiko &&
        canUseNative(paint, fontBytes) &&
        paintNativeComplexTextIfEligible(layout, paint, currentMatrix, surface.grid, compositor)
    if (nativeOk) return
    val tb = computeComplexTextDrawBounds(layout, metrics, paint, fontBytes)
    val bounds = mapDrawBounds(tb.left, tb.top, tb.right, tb.bottom, strokePad(paint))
    drawVector(bounds, paint) { drawComplexTextLinesOnSkiko(it, layout, metrics, paint, fontBytes) }
  }

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) {
    compositor.checkNotClosed()
    if (!allFinite(hOffset, vOffset)) return
    val text = getText(textId)?.takeIf { it.isNotEmpty() } ?: return
    ensurePathSynced(pathId)
    val pb = compositor.paths.get(pathId)?.bounds ?: return
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val pad = abs(vOffset) + safeTextSize(paint, metrics) + strokePad(paint)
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
    val paint = paintStack.current
    val fontBytes = resolveFontBytes(paint)
    val pad = abs(warpRadiusOffset) + safeTextSize(paint, metrics) + strokePad(paint)
    val pathData = buildCircleArcPathData(centerX, centerY, radius, startAngle)
    val b =
      mapDrawBounds(centerX - radius, centerY - radius, centerX + radius, centerY + radius, pad)
    drawVector(b, paint) { backend ->
      buildPathFromData(pathData)?.use { circlePath ->
        backend.drawTextOnPath(text, circlePath, 0f, warpRadiusOffset, paint, fontBytes)
      }
    }
  }

  internal fun canUseNative(paint: PaintState, fontBytes: ByteArray?): Boolean =
    HybridTextSupport.canUseNativeText(
      currentMatrix,
      paint,
      compositor.hasNonRectClip,
      compositor.isInsideGraphicsLayer,
      fontBytes != null,
    )

  internal fun resolveSizing(paint: PaintState): TextSizingChoice =
    HybridTextSupport.resolveTextSizing(
      paint.textSize,
      metrics,
      variableTextSizing,
      allowFractionalTextSizing,
    )

  internal fun strokePad(paint: PaintState, forceStroke: Boolean = false): Float =
    computeStrokePad(
      paint,
      forceStroke,
      { id ->
        ensurePathSynced(id)
        compositor.paths.get(id)
      },
      currentMatrix,
    )

  @Suppress("LongParameterList") // Internal shape-bounds forwarding helper.
  private fun drawShapeVector(
    l: Float,
    t: Float,
    r: Float,
    b: Float,
    paint: PaintState,
    block: (SkikoCanvasBackend) -> Unit,
  ) =
    mapShapeCullAndPlaneBounds(currentMatrix, metrics, l, t, r, b, paint, ::syncAndGetPath).let {
      (cull, plane) ->
      drawOnCompositor(cull, plane, isInvisibleSolidDraw(paint), block)
    }

  private fun syncAndGetPath(id: Int) = ensurePathSynced(id).let { compositor.paths.get(id) }

  internal fun drawVector(
    bounds: CellRect,
    paint: PaintState,
    block: (SkikoCanvasBackend) -> Unit,
  ) = drawOnCompositor(bounds, bounds, isInvisibleSolidDraw(paint), block)

  private fun drawBitmapChecked(
    bounds: CellRect,
    paint: PaintState,
    block: (SkikoCanvasBackend) -> Unit,
  ) = drawOnCompositor(bounds, bounds, isTransparentSrcOver(paint), block)

  private fun drawOnCompositor(
    cellBounds: CellRect,
    planeBounds: CellRect,
    skip: Boolean,
    block: (SkikoCanvasBackend) -> Unit,
  ) {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    if (skip) return
    val inLayer = compositor.isInsideGraphicsLayer
    val clip = surface.grid.currentClip
    val cull = if (inLayer) cellBounds else cellBounds.intersect(clip)
    if (!inLayer && cull.isEmpty) return
    val plane =
      if (inLayer) planeBounds else planeBounds.intersect(clip).let { if (it.isEmpty) cull else it }
    compositor.draw(plane, currentMatrix, block = block)
  }

  internal fun mapDrawBounds(l: Float, t: Float, r: Float, b: Float, pad: Float): CellRect =
    HybridTextSupport.mapLocalBoundsToCells(currentMatrix, metrics, l, t, r, b, pad)

  private fun markPathDerived(id: Int) {
    val remoteData = mContext.getPathData(id)?.copyOf()
    val remoteWinding = mContext.mRemoteComposeState.getPathWinding(id)
    syncedPaths[id] = SyncedPathEntry(remoteData, remoteWinding, isDerived = true)
  }

  private fun ensurePathSynced(id: Int) {
    val data = mContext.getPathData(id) ?: return
    val winding = mContext.mRemoteComposeState.getPathWinding(id)
    val existing = syncedPaths[id]
    if (existing != null && existing.matches(data, winding)) return
    if (compositor.paths.put(id, data, winding)) {
      syncedPaths[id] = SyncedPathEntry(data.copyOf(), winding)
    }
  }

  internal fun resolveBitmap(id: Int): DecodedBitmap? =
    compositor.offscreenBitmaps.resolveSnapshot(id)
      ?: (mContext as? TerminalRemoteContext)?.getBitmap(id)

  internal fun resolveFontBytes(paint: PaintState): ByteArray? {
    val remote = mContext as? TerminalRemoteContext ?: return null
    val spec = paint.typeface as? TypefaceSpec.Generic ?: return null
    return remote.getFontData(spec.family)
  }

  private inline fun updateMatrix(mutation: () -> Matrix2D) {
    compositor.checkNotClosed()
    lastNativeTextBounds = null
    try {
      currentMatrix = mutation()
      compositor.setMatrix(currentMatrix)
    } catch (_: IllegalArgumentException) {
      // Overflowing finite transforms leave currentMatrix intact.
    }
  }
}

internal fun KittyHybridPaintContext.popGridClip() {
  try {
    surface.grid.popClip()
    gridClipDepth--
  } catch (_: IllegalStateException) {
    gridClipDepth = 0
  }
}

internal fun KittyHybridPaintContext.resolveRuntimeShader(shaderId: Int): Shader? {
  val shaderData = context.getShader(shaderId) ?: return null
  val source = context.getText(shaderData.shaderTextId) ?: return null
  return runtimeShaders.buildShader(shaderData, source, ::resolveBitmap)
}

private fun safeTextSize(paint: PaintState, metrics: TerminalMetrics): Float =
  if (paint.textSize.isFinite() && paint.textSize > 0f) paint.textSize else metrics.cellPixelHeight

private fun isTransparentSrcOver(paint: PaintState): Boolean =
  paint.alpha == 0f &&
    (paint.blendMode == PaintBundle.BLEND_MODE_SRC_OVER ||
      paint.blendMode == PaintBundle.BLEND_MODE_NULL)

internal fun fillEmptyTextBounds(
  bounds: FloatArray,
  flags: Int,
  metrics: TerminalMetrics,
  sizing: TextSizingChoice,
) {
  bounds[0] = 0f
  bounds[1] =
    if ((flags and PaintContext.TEXT_MEASURE_FONT_HEIGHT) != 0) {
      val h = -(metrics.cellPixelHeight * sizing.layoutScale)
      if (h.isFinite()) h else -(metrics.cellPixelHeight * sizing.cellSpan)
    } else {
      0f
    }
  bounds[2] = 0f
  bounds[3] = 0f
}

internal fun computeTextRunFallbackBounds(
  text: String,
  x: Float,
  y: Float,
  paint: PaintState,
  fontBytes: ByteArray?,
  metrics: TerminalMetrics,
): FloatRect {
  val tb = FloatArray(4)
  measureTextWithSkiko(text, paint, fontBytes, tb)
  val fallbackSize = safeTextSize(paint, metrics)
  val hasInk = tb[2] > tb[0] && tb[3] > tb[1]
  return if (hasInk) {
    FloatRect(x + tb[0], y + tb[1], x + tb[2], y + tb[3])
  } else {
    FloatRect(
      left = x,
      top = y - fallbackSize,
      right = x + max(fallbackSize * text.length, metrics.cellPixelWidth),
      bottom = y + fallbackSize * 0.35f,
    )
  }
}
