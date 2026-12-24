// PaintContext declares 41 abstract methods, including 17-param layoutComplexText.
@file:Suppress("TooManyFunctions", "LongParameterList")

package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.surface.TerminalMetrics
import kotlin.math.floor

/**
 * Independent fixed-metric monospace [PaintContext] for Tier 1 state-trace differential testing.
 *
 * Implements only [getTextBounds] and [layoutComplexText] using [metrics]' fixed character-cell
 * geometry (`cellPixelWidth x cellPixelHeight`) while leaving all drawing callbacks as pure no-ops
 * that never mutate [RemoteContext]. This isolates Tier 1 state-machine verification from font-file
 * metric differences (audited in Tier 2) without sharing any code with candidate profile renderers.
 */
internal class FixedCellReferencePaintContext(
  context: RemoteContext,
  private val metrics: TerminalMetrics,
) : PaintContext(context) {
  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) {
    if (bounds.size < 4) return
    val slice = getText(textId)?.let { safeSlice(it, start, end) }.orEmpty()
    if (slice.isEmpty()) {
      bounds.fill(0f, 0, 4)
      return
    }
    bounds[0] = 0f
    bounds[1] = -metrics.cellPixelHeight
    bounds[2] = slice.codePointCount(0, slice.length) * metrics.cellPixelWidth
    bounds[3] = 0f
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
  ): RcPlatformServices.ComputedTextLayout? {
    val slice = getText(textId)?.let { safeSlice(it, start, end) } ?: return null
    val effectiveMaxLines = if (maxLines > 0) maxLines else Int.MAX_VALUE
    val maxCols =
      if (maxWidth.isFinite() && maxWidth > 0f) {
        floor(maxWidth / metrics.cellPixelWidth).toInt().coerceAtLeast(1)
      } else {
        Int.MAX_VALUE
      }
    val lineWidths = measureWrappedLineWidths(slice, maxCols, effectiveMaxLines)
    val visibleLines = lineWidths.size.coerceAtMost(effectiveMaxLines)
    val widthPx = (lineWidths.maxOrNull() ?: 0) * metrics.cellPixelWidth
    val heightPx = visibleLines * metrics.cellPixelHeight
    return FixedCellComputedTextLayout(widthPx, heightPx, visibleLines)
  }

  override fun drawBitmap(
    id: Int,
    sl: Int,
    st: Int,
    sr: Int,
    sb: Int,
    dl: Int,
    dt: Int,
    dr: Int,
    db: Int,
    cdId: Int,
  ) = Unit

  override fun scale(scaleX: Float, scaleY: Float) = Unit

  override fun translate(translateX: Float, translateY: Float) = Unit

  override fun drawArc(l: Float, t: Float, r: Float, b: Float, sa: Float, sw: Float) = Unit

  override fun drawSector(l: Float, t: Float, r: Float, b: Float, sa: Float, sw: Float) = Unit

  override fun drawBitmap(id: Int, l: Float, t: Float, r: Float, b: Float) = Unit

  override fun drawCircle(cx: Float, cy: Float, radius: Float) = Unit

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) = Unit

  override fun drawOval(l: Float, t: Float, r: Float, b: Float) = Unit

  override fun drawPath(id: Int, start: Float, end: Float) = Unit

  override fun drawRect(l: Float, t: Float, r: Float, b: Float) = Unit

  override fun savePaint() = Unit

  override fun restorePaint() = Unit

  override fun replacePaint(paint: PaintBundle) = Unit

  override fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float) = Unit

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) = Unit

  override fun drawTextRun(
    id: Int,
    s: Int,
    e: Int,
    cs: Int,
    ce: Int,
    x: Float,
    y: Float,
    rtl: Boolean,
  ) = Unit

  override fun drawComplexText(computedTextLayout: RcPlatformServices.ComputedTextLayout?) = Unit

  override fun drawTweenPath(p1: Int, p2: Int, tween: Float, start: Float, end: Float) = Unit

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) = Unit

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) = Unit

  override fun applyPaint(paintData: PaintBundle) = Unit

  override fun matrixScale(sx: Float, sy: Float, cx: Float, cy: Float) = Unit

  override fun matrixTranslate(tx: Float, ty: Float) = Unit

  override fun matrixSkew(kx: Float, ky: Float) = Unit

  override fun matrixRotate(rotate: Float, px: Float, py: Float) = Unit

  override fun matrixSave() = Unit

  override fun matrixRestore() = Unit

  override fun clipRect(l: Float, t: Float, r: Float, b: Float) = Unit

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun roundedClipRect(
    w: Float,
    h: Float,
    ts: Float,
    te: Float,
    bs: Float,
    be: Float,
  ) = Unit

  override fun reset() = Unit

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit
}

private class FixedCellComputedTextLayout(
  private val layoutWidth: Float,
  private val layoutHeight: Float,
  private val visibleLines: Int,
) : RcPlatformServices.ComputedTextLayout {
  override fun getWidth(): Float = layoutWidth

  override fun getHeight(): Float = layoutHeight

  override fun getVisibleLineCount(): Int = visibleLines

  override fun isHyphenatedText(): Boolean = false
}

private fun safeSlice(text: String, start: Int, end: Int): String {
  val safeStart = start.coerceIn(0, text.length)
  val safeEnd = if (end < 0 || end > text.length) text.length else end.coerceAtLeast(safeStart)
  return text.substring(safeStart, safeEnd)
}

private fun measureWrappedLineWidths(text: String, maxCols: Int, maxLines: Int): List<Int> {
  if (text.isEmpty()) return emptyList()
  val widths = ArrayList<Int>()
  for (paragraph in text.split('\n')) {
    var remaining = paragraph.codePointCount(0, paragraph.length)
    if (remaining == 0) {
      widths.add(0)
    } else {
      while (remaining > 0 && widths.size < maxLines) {
        val take = minOf(remaining, maxCols)
        widths.add(take)
        remaining -= take
      }
    }
    if (widths.size >= maxLines) break
  }
  return widths
}
