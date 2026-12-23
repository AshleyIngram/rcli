package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.MatrixStack
import codes.ingram.rcli.core.paint.PaintStateStack
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Typeface

/** Immutable axis-aligned clip rectangle in root/canvas coordinates. */
data class ClipRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  init {
    require(allFinite(left, top, right, bottom)) {
      "ClipRect coordinates must be finite: [$left, $top, $right, $bottom]"
    }
  }

  /** Width of this clip rectangle (`0f` when empty). */
  val width: Float
    get() = normalizeZero((right - left).coerceAtLeast(0f))

  /** Height of this clip rectangle (`0f` when empty). */
  val height: Float
    get() = normalizeZero((bottom - top).coerceAtLeast(0f))

  /** Whether this clip rectangle covers zero area. */
  val isEmpty: Boolean
    get() = right <= left || bottom <= top

  /** Returns the axis-aligned intersection of this rectangle with [other]. */
  fun intersect(other: ClipRect): ClipRect {
    val l = maxOf(left, other.left)
    val t = maxOf(top, other.top)
    val r = maxOf(l, minOf(right, other.right))
    val b = maxOf(t, minOf(bottom, other.bottom))
    return ClipRect(normalizeZero(l), normalizeZero(t), normalizeZero(r), normalizeZero(b))
  }
}

/**
 * Immutable Skiko-backed [RcPlatformServices.ComputedTextLayout] produced by
 * [SkikoReferencePaintContext.layoutComplexText].
 */
data class SkikoComputedTextLayout(
  private val layoutWidth: Float,
  private val layoutHeight: Float,
  private val visibleLines: Int,
  val lines: List<String>,
  private val hyphenated: Boolean = false,
) : RcPlatformServices.ComputedTextLayout {
  init {
    require(layoutWidth.isFinite() && layoutWidth >= 0f) { "Invalid layoutWidth: $layoutWidth" }
    require(layoutHeight.isFinite() && layoutHeight >= 0f) { "Invalid layoutHeight: $layoutHeight" }
    require(visibleLines >= 0) { "visibleLines must be >= 0, was $visibleLines" }
  }

  override fun getWidth(): Float = layoutWidth

  override fun getHeight(): Float = layoutHeight

  override fun getVisibleLineCount(): Int = visibleLines

  override fun isHyphenatedText(): Boolean = hyphenated
}

/**
 * Deterministic headless [PaintContext] oracle for Tier 2 layout conformance testing.
 *
 * Measures text with bundled `DejaVuSansMono.ttf` via Skiko (solving the `0x0` headless text trap),
 * tracks paint/transform state via [PaintStateStack] and [MatrixStack], couples clips with
 * [matrixSave]/[matrixRestore], and clamps `visibleLineCount <= maxLines` so `CoreText` ellipsis
 * loops always terminate.
 */
@Suppress("TooManyFunctions", "LongParameterList") // Direct subclass of 41-method PaintContext
class SkikoReferencePaintContext(context: RemoteContext) : PaintContext(context) {
  private val paintStack = PaintStateStack()
  private val matrixStack = MatrixStack()
  private val clipStack = ArrayDeque<ClipRect?>()
  private var activeClipRect: ClipRect? = null

  /** Current effective clip rectangle in root coordinates, or `null` if unclipped. */
  val currentClipRect: ClipRect?
    get() = activeClipRect

  /** Current active 2D transform matrix. */
  val currentMatrix: Matrix2D
    get() = matrixStack.current

  /** Current transform/clip save stack depth (`0` at the root level). */
  val saveDepth: Int
    get() = matrixStack.depth

  /** Current paint save stack depth (`0` at the root level). */
  val paintSaveDepth: Int
    get() = paintStack.depth

  /** Active paint text size in pixels. */
  val currentTextSize: Float
    get() = paintStack.current.textSize

  override fun getText(textID: Int): String? = mContext.getText(textID)

  override fun applyPaint(mPaintData: PaintBundle) = paintStack.apply(this, mPaintData)

  override fun replacePaint(paint: PaintBundle) = paintStack.replace(this, paint)

  override fun savePaint() = paintStack.savePaint()

  override fun restorePaint() {
    if (paintStack.depth > 0) paintStack.restorePaint()
  }

  override fun reset() {
    paintStack.reset()
    matrixStack.reset()
    clipStack.clear()
    activeClipRect = null
  }

  override fun matrixSave() {
    matrixStack.save()
    clipStack.addLast(activeClipRect)
  }

  override fun matrixRestore() {
    if (matrixStack.depth == 0) return
    matrixStack.restore()
    activeClipRect = clipStack.removeLast()
  }

  override fun translate(translateX: Float, translateY: Float) =
    matrixTranslate(translateX, translateY)

  override fun scale(scaleX: Float, scaleY: Float) = matrixScale(scaleX, scaleY, 0f, 0f)

  override fun matrixTranslate(translateX: Float, translateY: Float) {
    if (allFinite(translateX, translateY)) matrixStack.translate(translateX, translateY)
  }

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
    if (allFinite(scaleX, scaleY, centerX, centerY)) {
      matrixStack.scale(scaleX, scaleY, centerX, centerY)
    }
  }

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) {
    if (allFinite(rotate, pivotX, pivotY)) matrixStack.rotate(rotate, pivotX, pivotY)
  }

  override fun matrixSkew(skewX: Float, skewY: Float) {
    if (allFinite(skewX, skewY)) matrixStack.skew(skewX, skewY)
  }

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
    val mapped = mapClipRect(matrixStack.current, left, top, right, bottom) ?: return
    activeClipRect = activeClipRect?.intersect(mapped) ?: mapped
  }

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = clipRect(0f, 0f, width, height)

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) {
    if (bounds.size < 4) return
    val text = getText(textId)
    val fontSize = currentTextSize
    if (text == null || !fontSize.isFinite() || fontSize <= 0f) {
      writeBounds(bounds, 0f, 0f, 0f, 0f)
      return
    }
    val slice = safeSlice(text, start, end)
    Font(bundledMonospaceTypeface, fontSize).use { font ->
      val metrics = font.metrics
      when {
        slice.isNotEmpty() ->
          writeBounds(bounds, 0f, metrics.ascent, measureAdvance(font, slice, 0f), metrics.descent)
        (flags and TEXT_MEASURE_FONT_HEIGHT) != 0 ->
          writeBounds(bounds, 0f, metrics.ascent, 0f, metrics.descent)
        else -> writeBounds(bounds, 0f, 0f, 0f, 0f)
      }
    }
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
    val text = getText(textId) ?: return null
    val spec =
      TextLayoutSpec(maxLines, maxWidth, letterSpacing, lineHeightAdd, lineHeightMultiplier)
    return computeComplexTextLayout(
      bundledMonospaceTypeface,
      safeSlice(text, start, end),
      currentTextSize,
      spec,
    )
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

  override fun drawArc(l: Float, t: Float, r: Float, b: Float, sa: Float, sw: Float) = Unit

  override fun drawSector(l: Float, t: Float, r: Float, b: Float, sa: Float, sw: Float) = Unit

  override fun drawBitmap(id: Int, l: Float, t: Float, r: Float, b: Float) = Unit

  override fun drawCircle(cx: Float, cy: Float, radius: Float) = Unit

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) = Unit

  override fun drawOval(l: Float, t: Float, r: Float, b: Float) = Unit

  override fun drawPath(id: Int, start: Float, end: Float) = Unit

  override fun drawRect(l: Float, t: Float, r: Float, b: Float) = Unit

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

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit

  private companion object {
    const val MONOSPACE_FONT_RESOURCE = "fonts/DejaVuSansMono.ttf"

    val bundledMonospaceTypeface: Typeface by lazy {
      val loader = SkikoReferencePaintContext::class.java.classLoader
      val stream =
        checkNotNull(loader.getResourceAsStream(MONOSPACE_FONT_RESOURCE)) {
          "Missing bundled font resource: $MONOSPACE_FONT_RESOURCE"
        }
      Data.makeFromBytes(stream.use { it.readBytes() }).use { data ->
        checkNotNull(FontMgr.default.makeFromData(data)) {
          "Failed to decode bundled font: $MONOSPACE_FONT_RESOURCE"
        }
      }
    }
  }
}

private data class TextLayoutSpec(
  val maxLines: Int,
  val maxWidth: Float,
  val letterSpacing: Float,
  val lineHeightAdd: Float,
  val lineHeightMultiplier: Float,
)

internal fun normalizeZero(value: Float): Float = if (value == 0f) 0f else value

private fun allFinite(vararg values: Float): Boolean = values.all(Float::isFinite)

private fun writeBounds(bounds: FloatArray, left: Float, top: Float, right: Float, bottom: Float) {
  bounds[0] = normalizeZero(left)
  bounds[1] = normalizeZero(top)
  bounds[2] = normalizeZero(right)
  bounds[3] = normalizeZero(bottom)
}

private fun safeSlice(text: String, start: Int, end: Int): String {
  val safeEnd = if (end < 0 || end > text.length) text.length else end
  return text.substring(start.coerceIn(0, safeEnd), safeEnd)
}

private fun computeComplexTextLayout(
  typeface: Typeface,
  slice: String,
  fontSize: Float,
  spec: TextLayoutSpec,
): SkikoComputedTextLayout {
  if (slice.isEmpty() || !fontSize.isFinite() || fontSize <= 0f) {
    return SkikoComputedTextLayout(0f, 0f, 0, emptyList())
  }
  val spacing = if (spec.letterSpacing.isFinite()) spec.letterSpacing else 0f
  val heightAdd = if (spec.lineHeightAdd.isFinite()) spec.lineHeightAdd else 0f
  val mult =
    if (spec.lineHeightMultiplier.isFinite() && spec.lineHeightMultiplier > 0f) {
      spec.lineHeightMultiplier
    } else {
      1f
    }
  val wrapWidth =
    if (spec.maxWidth.isFinite() && spec.maxWidth > 0f) spec.maxWidth else Float.POSITIVE_INFINITY
  val lineLimit = if (spec.maxLines >= 1) spec.maxLines else Int.MAX_VALUE

  return Font(typeface, fontSize).use { font ->
    val m = font.metrics
    val lineHeight = ((m.descent - m.ascent).coerceAtLeast(1f) * mult + heightAdd).coerceAtLeast(1f)
    val measure: (String) -> Float = { segment -> measureAdvance(font, segment, spacing) }
    val allLines = wrapText(slice, wrapWidth, measure)
    val clamped =
      if (allLines.size > lineLimit) allLines.subList(0, lineLimit).toList() else allLines
    val layoutWidth = clamped.maxOfOrNull(measure) ?: 0f
    val layoutHeight =
      (clamped.size.toDouble() * lineHeight.toDouble())
        .coerceAtMost(Float.MAX_VALUE.toDouble())
        .toFloat()
    SkikoComputedTextLayout(
      normalizeZero(layoutWidth),
      normalizeZero(layoutHeight),
      clamped.size,
      clamped,
    )
  }
}

private fun measureAdvance(font: Font, text: String, letterSpacing: Float): Float {
  if (text.isEmpty()) return 0f
  val base = font.measureTextWidth(text)
  if (letterSpacing == 0f) return base.coerceAtLeast(0f)
  val gaps = (text.codePointCount(0, text.length) - 1).coerceAtLeast(0)
  return (base + letterSpacing * gaps).coerceAtLeast(0f)
}

private fun mapClipRect(
  matrix: Matrix2D,
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
): ClipRect? {
  if (!allFinite(left, top, right, bottom)) return null
  if (right <= left || bottom <= top) {
    val mx = matrix.mapX(left, top)
    val my = matrix.mapY(left, top)
    if (!allFinite(mx, my)) return null
    return ClipRect(normalizeZero(mx), normalizeZero(my), normalizeZero(mx), normalizeZero(my))
  }
  val xs =
    floatArrayOf(
      matrix.mapX(left, top),
      matrix.mapX(right, top),
      matrix.mapX(left, bottom),
      matrix.mapX(right, bottom),
    )
  val ys =
    floatArrayOf(
      matrix.mapY(left, top),
      matrix.mapY(right, top),
      matrix.mapY(left, bottom),
      matrix.mapY(right, bottom),
    )
  val minX = xs.min()
  val maxX = xs.max()
  val minY = ys.min()
  val maxY = ys.max()
  if (!allFinite(minX, minY, maxX, maxY)) return null
  return ClipRect(
    normalizeZero(minX),
    normalizeZero(minY),
    normalizeZero(maxX),
    normalizeZero(maxY),
  )
}

private fun wrapText(text: String, maxWidth: Float, measure: (String) -> Float): List<String> {
  val paragraphs = text.replace("\r\n", "\n").split('\n')
  val result = ArrayList<String>(paragraphs.size)
  for (paragraph in paragraphs) {
    if (paragraph.isEmpty() || !maxWidth.isFinite() || measure(paragraph) <= maxWidth) {
      result.add(paragraph)
    } else {
      wrapParagraph(paragraph, maxWidth, measure, result)
    }
  }
  return result
}

private fun wrapParagraph(
  paragraph: String,
  maxWidth: Float,
  measure: (String) -> Float,
  out: MutableList<String>,
) {
  var start = 0
  while (start < paragraph.length) {
    val fitEnd = findMaxFittingEnd(paragraph, start, maxWidth, measure)
    if (fitEnd >= paragraph.length) {
      out.add(paragraph.substring(start))
      break
    }
    val wordBreak = findWordBreak(paragraph, start, fitEnd)
    val lineEnd = if (wordBreak > start) wordBreak else fitEnd
    out.add(paragraph.substring(start, lineEnd).trimEnd(' '))
    start = skipSpaces(paragraph, lineEnd)
  }
}

private fun findMaxFittingEnd(
  text: String,
  start: Int,
  maxWidth: Float,
  measure: (String) -> Float,
): Int {
  val boundaries = ArrayList<Int>()
  var cursor = start
  while (cursor < text.length) {
    cursor += Character.charCount(text.codePointAt(cursor))
    boundaries.add(cursor)
  }
  if (boundaries.isEmpty()) return start
  var low = 0
  var high = boundaries.size - 1
  var best = boundaries[0] // Always advance at least 1 code point to guarantee termination.
  while (low <= high) {
    val mid = (low + high) ushr 1
    if (measure(text.substring(start, boundaries[mid])) <= maxWidth) {
      best = boundaries[mid]
      low = mid + 1
    } else {
      high = mid - 1
    }
  }
  return best
}

private fun findWordBreak(text: String, start: Int, fitEnd: Int): Int {
  if (fitEnd < text.length && text[fitEnd] == ' ' && hasNonSpace(text, start, fitEnd)) {
    return fitEnd
  }
  for (i in fitEnd - 1 downTo start + 1) {
    if (text[i] == ' ' && hasNonSpace(text, start, i)) return i
  }
  return -1
}

private fun hasNonSpace(text: String, start: Int, end: Int): Boolean {
  for (i in start until end) if (text[i] != ' ') return true
  return false
}

private fun skipSpaces(text: String, index: Int): Int {
  var cursor = index
  while (cursor < text.length && text[cursor] == ' ') cursor++
  return cursor
}
