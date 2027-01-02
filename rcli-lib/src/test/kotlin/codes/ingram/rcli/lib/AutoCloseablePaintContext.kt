package codes.ingram.rcli.lib

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle

@Suppress("TooManyFunctions", "LongParameterList") // Mandatory PaintContext delegation for tests
internal class AutoCloseablePaintContext(
  context: RemoteContext,
  private val delegate: PaintContext,
  private val onClose: () -> Unit,
  private val shouldFailDraw: () -> Boolean,
) : PaintContext(context), AutoCloseable {
  override fun close() = onClose()

  override fun save() = delegate.save()

  override fun saveLayer(x: Float, y: Float, width: Float, height: Float) =
    delegate.saveLayer(x, y, width, height)

  override fun restore() = delegate.restore()

  override fun drawBitmap(
    imageId: Int,
    srcLeft: Int,
    srcTop: Int,
    srcRight: Int,
    srcBottom: Int,
    dstLeft: Int,
    dstTop: Int,
    dstRight: Int,
    dstBottom: Int,
    cdId: Int,
  ) =
    delegate.drawBitmap(
      imageId,
      srcLeft,
      srcTop,
      srcRight,
      srcBottom,
      dstLeft,
      dstTop,
      dstRight,
      dstBottom,
      cdId,
    )

  override fun scale(scaleX: Float, scaleY: Float) = delegate.scale(scaleX, scaleY)

  override fun translate(translateX: Float, translateY: Float) =
    delegate.translate(translateX, translateY)

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = delegate.drawArc(left, top, right, bottom, startAngle, sweepAngle)

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = delegate.drawSector(left, top, right, bottom, startAngle, sweepAngle)

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) =
    delegate.drawBitmap(id, left, top, right, bottom)

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) =
    delegate.drawCircle(centerX, centerY, radius)

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) =
    delegate.drawLine(x1, y1, x2, y2)

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) =
    delegate.drawOval(left, top, right, bottom)

  override fun drawPath(id: Int, start: Float, end: Float) = delegate.drawPath(id, start, end)

  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) {
    if (shouldFailDraw()) error("Simulated drawRect failure")
    delegate.drawRect(left, top, right, bottom)
  }

  override fun savePaint() = delegate.savePaint()

  override fun restorePaint() = delegate.restorePaint()

  override fun replacePaint(paint: PaintBundle) = delegate.replacePaint(paint)

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) = delegate.drawRoundRect(left, top, right, bottom, radiusX, radiusY)

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) =
    delegate.drawTextOnPath(textId, pathId, hOffset, vOffset)

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) = delegate.getTextBounds(textId, start, end, flags, bounds)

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
    useUnderline: Boolean,
    strikethrough: Boolean,
    flags: Int,
  ) =
    delegate.layoutComplexText(
      textId,
      start,
      end,
      alignment,
      overflow,
      maxLines,
      maxWidth,
      maxHeight,
      letterSpacing,
      lineHeightAdd,
      lineHeightMultiplier,
      lineBreakStrategy,
      hyphenationFrequency,
      justificationMode,
      useUnderline,
      strikethrough,
      flags,
    )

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
    if (shouldFailDraw()) error("Simulated drawTextRun failure")
    delegate.drawTextRun(textID, start, end, contextStart, contextEnd, x, y, rtl)
  }

  override fun drawComplexText(computedTextLayout: RcPlatformServices.ComputedTextLayout?) =
    delegate.drawComplexText(computedTextLayout)

  override fun drawTweenPath(
    path1Id: Int,
    path2Id: Int,
    tween: Float,
    start: Float,
    stop: Float,
  ) = delegate.drawTweenPath(path1Id, path2Id, tween, start, stop)

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) =
    delegate.tweenPath(out, path1, path2, tween)

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) =
    delegate.combinePath(out, path1, path2, operation)

  override fun applyPaint(paintData: PaintBundle) = delegate.applyPaint(paintData)

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) =
    delegate.matrixScale(scaleX, scaleY, centerX, centerY)

  override fun matrixTranslate(translateX: Float, translateY: Float) =
    delegate.matrixTranslate(translateX, translateY)

  override fun matrixSkew(skewX: Float, skewY: Float) = delegate.matrixSkew(skewX, skewY)

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) =
    delegate.matrixRotate(rotate, pivotX, pivotY)

  override fun matrixSave() = delegate.matrixSave()

  override fun matrixRestore() = delegate.matrixRestore()

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) =
    delegate.clipRect(left, top, right, bottom)

  override fun clipPath(pathId: Int, regionOp: Int) = delegate.clipPath(pathId, regionOp)

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = delegate.roundedClipRect(width, height, topStart, topEnd, bottomStart, bottomEnd)

  override fun reset() = delegate.reset()

  override fun getText(id: Int): String? = delegate.getText(id)

  override fun startGraphicsLayer(w: Int, h: Int) = delegate.startGraphicsLayer(w, h)

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) =
    delegate.setGraphicsLayer(attributes)

  override fun endGraphicsLayer() = delegate.endGraphicsLayer()

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) =
    delegate.drawToBitmap(bitmapId, mode, color)

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) =
    delegate.matrixFromPath(pathId, fraction, vOffset, flags)

  override fun drawTextOnCircle(
    textId: Int,
    centerX: Float,
    centerY: Float,
    radius: Float,
    startAngle: Float,
    warpRadiusOffset: Float,
    alignment: Int,
    placement: Int,
  ) =
    delegate.drawTextOnCircle(
      textId,
      centerX,
      centerY,
      radius,
      startAngle,
      warpRadiusOffset,
      alignment,
      placement,
    )
}
