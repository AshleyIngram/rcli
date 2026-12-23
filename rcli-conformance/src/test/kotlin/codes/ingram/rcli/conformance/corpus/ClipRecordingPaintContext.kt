// PaintContext declares 41 abstract methods, including layoutComplexText with 17 parameters.
@file:Suppress("TooManyFunctions", "LongParameterList")

package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle

internal data class RecordedClipRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

/** Headless [PaintContext] that records [clipRect] calls during `CoreDocument.paint`. */
internal class ClipRecordingPaintContext(context: RemoteContext) : PaintContext(context) {
  val clipRects: MutableList<RecordedClipRect> = mutableListOf()

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
    clipRects += RecordedClipRect(left, top, right, bottom)
  }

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
  ) = Unit

  override fun scale(scaleX: Float, scaleY: Float) = Unit

  override fun translate(translateX: Float, translateY: Float) = Unit

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) = Unit

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) = Unit

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawPath(id: Int, start: Float, end: Float) = Unit

  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun savePaint() = Unit

  override fun restorePaint() = Unit

  override fun replacePaint(paint: PaintBundle) = Unit

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) = Unit

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) = Unit

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) = Unit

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
  ): RcPlatformServices.ComputedTextLayout? = null

  override fun drawTextRun(
    textID: Int,
    start: Int,
    end: Int,
    contextStart: Int,
    contextEnd: Int,
    x: Float,
    y: Float,
    rtl: Boolean,
  ) = Unit

  override fun drawComplexText(computedTextLayout: RcPlatformServices.ComputedTextLayout?) = Unit

  override fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, end: Float) =
    Unit

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) = Unit

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) = Unit

  override fun applyPaint(mPaintData: PaintBundle) = Unit

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) = Unit

  override fun matrixTranslate(translateX: Float, translateY: Float) = Unit

  override fun matrixSkew(skewX: Float, skewY: Float) = Unit

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) = Unit

  override fun matrixSave() = Unit

  override fun matrixRestore() = Unit

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = Unit

  override fun reset() = Unit

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit
}
