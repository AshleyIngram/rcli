// PaintContext declares 41 abstract methods, including layoutComplexText with 17 parameters.
@file:Suppress("TooManyFunctions", "LongParameterList")

package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintChangeAdapter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class RecordedRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val color: Int,
)

internal data class RecordedRoundRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val radiusX: Float,
  val radiusY: Float,
)

internal data class RecordedCircle(val centerX: Float, val centerY: Float, val radius: Float)

internal data class RecordedLine(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

internal data class RecordedOval(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

internal data class RecordedArc(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val startAngle: Float,
  val sweepAngle: Float,
)

internal data class RecordedPathDraw(val id: Int, val start: Float, val end: Float)

internal data class RecordedTextRun(
  val textId: Int,
  val text: String,
  val effectiveX: Float,
  val effectiveY: Float,
  val rtl: Boolean,
)

internal data class RecordedComplexTextCall(
  val textId: Int,
  val alignment: Int,
  val overflow: Int,
  val maxLines: Int,
  val maxWidth: Float,
  val maxHeight: Float,
)

internal data class RecordedComplexTextDraw(
  val translateX: Float,
  val translateY: Float,
  val width: Float,
  val height: Float,
  val visibleLineCount: Int,
)

private class DeterministicTextLayout(
  private val widthPx: Float,
  private val heightPx: Float,
  private val visibleLines: Int,
) : RcPlatformServices.ComputedTextLayout {
  override fun getWidth(): Float = widthPx

  override fun getHeight(): Float = heightPx

  override fun getVisibleLineCount(): Int = visibleLines

  override fun isHyphenatedText(): Boolean = false
}

/**
 * Headless test [PaintContext] recording draw primitives, paths, text layout/draw calls, clips, and
 * active paint colors while providing deterministic non-zero text metrics.
 */
internal class RecordingPaintContext(context: RemoteContext) : PaintContext(context) {
  val rects: MutableList<RecordedRect> = mutableListOf()
  val roundRects: MutableList<RecordedRoundRect> = mutableListOf()
  val circles: MutableList<RecordedCircle> = mutableListOf()
  val lines: MutableList<RecordedLine> = mutableListOf()
  val ovals: MutableList<RecordedOval> = mutableListOf()
  val arcs: MutableList<RecordedArc> = mutableListOf()
  val sectors: MutableList<RecordedArc> = mutableListOf()
  val pathDraws: MutableList<RecordedPathDraw> = mutableListOf()
  val textRuns: MutableList<RecordedTextRun> = mutableListOf()
  val complexTextCalls: MutableList<RecordedComplexTextCall> = mutableListOf()
  val complexTextDraws: MutableList<RecordedComplexTextDraw> = mutableListOf()
  val clipRects: MutableList<RecordedClipRect> = mutableListOf()

  private var tx: Float = 0f
  private var ty: Float = 0f
  private val txStack: ArrayDeque<Pair<Float, Float>> = ArrayDeque()
  private var currentColor: Int = 0
  private val colorStack: ArrayDeque<Int> = ArrayDeque()

  private val paintRecorder =
    object : PaintChangeAdapter() {
      override fun setColor(color: Int) {
        currentColor = color
      }
    }

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
    clipRects += RecordedClipRect(left, top, right, bottom)
  }

  override fun translate(translateX: Float, translateY: Float) {
    tx += translateX
    ty += translateY
  }

  override fun matrixTranslate(translateX: Float, translateY: Float) =
    translate(translateX, translateY)

  override fun matrixSave() {
    txStack.addLast(tx to ty)
  }

  override fun matrixRestore() {
    txStack.removeLastOrNull()?.let { (savedX, savedY) ->
      tx = savedX
      ty = savedY
    }
  }

  override fun savePaint() {
    colorStack.addLast(currentColor)
  }

  override fun restorePaint() {
    colorStack.removeLastOrNull()?.let { currentColor = it }
  }

  override fun applyPaint(mPaintData: PaintBundle) {
    mPaintData.applyPaintChange(this, paintRecorder)
  }

  override fun replacePaint(paint: PaintBundle) {
    currentColor = 0
    paint.applyPaintChange(this, paintRecorder)
  }

  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) {
    rects += RecordedRect(left, top, right, bottom, currentColor)
  }

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) {
    roundRects += RecordedRoundRect(left, top, right, bottom, radiusX, radiusY)
  }

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) {
    circles += RecordedCircle(centerX, centerY, radius)
  }

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    lines += RecordedLine(x1, y1, x2, y2)
  }

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) {
    ovals += RecordedOval(left, top, right, bottom)
  }

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    arcs += RecordedArc(left, top, right, bottom, startAngle, sweepAngle)
  }

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) {
    sectors += RecordedArc(left, top, right, bottom, startAngle, sweepAngle)
  }

  override fun drawPath(id: Int, start: Float, end: Float) {
    pathDraws += RecordedPathDraw(id, start, end)
  }

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) {
    val text = getText(textId).orEmpty()
    val safeStart = start.coerceIn(0, text.length)
    val safeEnd = if (end < 0 || end > text.length) text.length else end.coerceAtLeast(safeStart)
    val width = (safeEnd - safeStart) * CHAR_WIDTH_PX
    bounds[0] = 0f
    bounds[1] = -ASCENT_PX
    bounds[2] = width
    bounds[3] = DESCENT_PX
  }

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
  ): RcPlatformServices.ComputedTextLayout {
    complexTextCalls +=
      RecordedComplexTextCall(textId, alignment, overflow, maxLines, maxWidth, maxHeight)
    val text = getText(textId).orEmpty()
    val safeStart = start.coerceIn(0, text.length)
    val safeEnd = if (end < 0 || end > text.length) text.length else end.coerceAtLeast(safeStart)
    val charCount = max(1, safeEnd - safeStart)
    val charsPerLine = max(1, (max(CHAR_WIDTH_PX, maxWidth) / CHAR_WIDTH_PX).toInt())
    val wrappedLines = max(1, ceil(charCount.toDouble() / charsPerLine).toInt())
    val lineLimit = if (maxLines > 0) maxLines else wrappedLines
    val visibleLines = min(wrappedLines, lineLimit)
    val widthPx = min(charCount * CHAR_WIDTH_PX, maxWidth)
    return DeterministicTextLayout(widthPx, visibleLines * LINE_HEIGHT_PX, visibleLines)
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
    textRuns += RecordedTextRun(textID, getText(textID).orEmpty(), tx + x, ty + y, rtl)
  }

  override fun drawComplexText(computedTextLayout: RcPlatformServices.ComputedTextLayout?) {
    if (computedTextLayout != null) {
      complexTextDraws +=
        RecordedComplexTextDraw(
          tx,
          ty,
          computedTextLayout.width,
          computedTextLayout.height,
          computedTextLayout.visibleLineCount,
        )
    }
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

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) = Unit

  override fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, end: Float) =
    Unit

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) = Unit

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) = Unit

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) = Unit

  override fun matrixSkew(skewX: Float, skewY: Float) = Unit

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) = Unit

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = Unit

  override fun reset() {
    tx = 0f
    ty = 0f
    txStack.clear()
    currentColor = 0
    colorStack.clear()
  }

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit

  private companion object {
    const val CHAR_WIDTH_PX = 8f
    const val ASCENT_PX = 12f
    const val DESCENT_PX = 4f
    const val LINE_HEIGHT_PX = 16f
  }
}
