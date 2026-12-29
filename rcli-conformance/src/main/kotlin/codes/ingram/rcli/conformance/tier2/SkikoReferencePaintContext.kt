package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.MatrixStack
import codes.ingram.rcli.core.paint.PaintStateStack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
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

  /** Width of this clip rectangle (`0f` when empty; saturated to [Float.MAX_VALUE]). */
  val width: Float
    get() =
      normalizeZero(
        (right.toDouble() - left.toDouble()).coerceIn(0.0, Float.MAX_VALUE.toDouble()).toFloat(),
      )

  /** Height of this clip rectangle (`0f` when empty; saturated to [Float.MAX_VALUE]). */
  val height: Float
    get() =
      normalizeZero(
        (bottom.toDouble() - top.toDouble()).coerceIn(0.0, Float.MAX_VALUE.toDouble()).toFloat(),
      )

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
 * sanitizes unpaired UTF-16 surrogates before native Skia calls, tracks paint/transform state via
 * [PaintStateStack] and [MatrixStack], couples clips with [matrixSave]/[matrixRestore], and clamps
 * `visibleLineCount <= maxLines` so `CoreText` ellipsis loops always terminate.
 */
@Suppress("TooManyFunctions") // Direct subclass of upstream 41-abstract-method PaintContext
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
    if (
      allFinite(translateX, translateY) &&
        canCompose(
          matrixStack.current,
          1.0,
          0.0,
          translateX.toDouble(),
          0.0,
          1.0,
          translateY.toDouble(),
        )
    ) {
      matrixStack.translate(translateX, translateY)
    }
  }

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) {
    val origin = centerX.isNaN() && centerY.isNaN()
    val cx = if (origin) 0f else centerX
    val cy = if (origin) 0f else centerY
    if (!allFinite(scaleX, scaleY, cx, cy)) return
    val sx = scaleX.toDouble()
    val sy = scaleY.toDouble()
    val tx = cx.toDouble() * (1.0 - sx)
    val ty = cy.toDouble() * (1.0 - sy)
    if (canCompose(matrixStack.current, sx, 0.0, tx, 0.0, sy, ty)) {
      matrixStack.scale(scaleX, scaleY, cx, cy)
    }
  }

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) {
    val origin = pivotX.isNaN() && pivotY.isNaN()
    val pxF = if (origin) 0f else pivotX
    val pyF = if (origin) 0f else pivotY
    if (!allFinite(rotate, pxF, pyF)) return
    val rad = rotate.toDouble() * (PI / 180.0)
    val cosVal = cos(rad)
    val sinVal = sin(rad)
    val px = pxF.toDouble()
    val py = pyF.toDouble()
    val tx = px - px * cosVal + py * sinVal
    val ty = py - px * sinVal - py * cosVal
    if (canCompose(matrixStack.current, cosVal, -sinVal, tx, sinVal, cosVal, ty)) {
      matrixStack.rotate(rotate, pxF, pyF)
    }
  }

  override fun matrixSkew(skewX: Float, skewY: Float) {
    if (
      allFinite(skewX, skewY) &&
        canCompose(matrixStack.current, 1.0, skewX.toDouble(), 0.0, skewY.toDouble(), 1.0, 0.0)
    ) {
      matrixStack.skew(skewX, skewY)
    }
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
      val ascent = clampFiniteFloat(metrics.ascent)
      val descent = clampFiniteFloat(metrics.descent)
      when {
        slice.isNotEmpty() ->
          writeBounds(bounds, 0f, ascent, measureAdvance(font, slice, 0f), descent)
        (flags and TEXT_MEASURE_FONT_HEIGHT) != 0 -> writeBounds(bounds, 0f, ascent, 0f, descent)
        else -> writeBounds(bounds, 0f, 0f, 0f, 0f)
      }
    }
  }

  @Suppress(
    "LongParameterList",
  ) // Direct override of upstream 17-arg PaintContext.layoutComplexText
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

  @Suppress("LongParameterList") // Direct override of upstream 10-arg PaintContext.drawBitmap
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

  @Suppress("LongParameterList") // Direct override of upstream 8-arg PaintContext.drawTextRun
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

private fun clampFiniteFloat(value: Float): Float =
  when {
    value.isNaN() -> 0f
    value == Float.POSITIVE_INFINITY -> Float.MAX_VALUE
    value == Float.NEGATIVE_INFINITY -> -Float.MAX_VALUE
    else -> normalizeZero(value)
  }

private fun canCompose(
  a: Matrix2D,
  b00: Double,
  b01: Double,
  b02: Double,
  b10: Double,
  b11: Double,
  b12: Double,
): Boolean {
  val f00 = b00.toFloat()
  val f01 = b01.toFloat()
  val f02 = b02.toFloat()
  val f10 = b10.toFloat()
  val f11 = b11.toFloat()
  val f12 = b12.toFloat()
  if (!allFinite(f00, f01, f02, f10, f11, f12)) return false
  return allFinite(
    (a.m00.toDouble() * f00 + a.m01.toDouble() * f10).toFloat(),
    (a.m00.toDouble() * f01 + a.m01.toDouble() * f11).toFloat(),
    (a.m00.toDouble() * f02 + a.m01.toDouble() * f12 + a.m02.toDouble()).toFloat(),
    (a.m10.toDouble() * f00 + a.m11.toDouble() * f10).toFloat(),
    (a.m10.toDouble() * f01 + a.m11.toDouble() * f11).toFloat(),
    (a.m10.toDouble() * f02 + a.m11.toDouble() * f12 + a.m12.toDouble()).toFloat(),
  )
}

private fun writeBounds(bounds: FloatArray, left: Float, top: Float, right: Float, bottom: Float) {
  bounds[0] = normalizeZero(left)
  bounds[1] = normalizeZero(top)
  bounds[2] = normalizeZero(right)
  bounds[3] = normalizeZero(bottom)
}

private fun safeSlice(text: String, start: Int, end: Int): String {
  val safeEnd = if (end < 0 || end > text.length) text.length else end
  return sanitizeUtf16(text.substring(start.coerceIn(0, safeEnd), safeEnd))
}

private fun sanitizeUtf16(text: String): String {
  val firstInvalid = findFirstUnpairedSurrogate(text)
  if (firstInvalid < 0) return text
  val sb = StringBuilder(text.length)
  sb.append(text, 0, firstInvalid)
  var i = firstInvalid
  while (i < text.length) {
    val ch = text[i]
    if (
      Character.isHighSurrogate(ch) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])
    ) {
      sb.append(ch).append(text[i + 1])
      i += 2
    } else if (Character.isSurrogate(ch)) {
      sb.append('\uFFFD')
      i++
    } else {
      sb.append(ch)
      i++
    }
  }
  return sb.toString()
}

private fun findFirstUnpairedSurrogate(text: String): Int {
  var i = 0
  while (i < text.length) {
    val ch = text[i]
    if (Character.isHighSurrogate(ch)) {
      if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
        i += 2
        continue
      }
      return i
    }
    if (Character.isLowSurrogate(ch)) return i
    i++
  }
  return -1
}

private fun computeComplexTextLayout(
  typeface: Typeface,
  slice: String,
  fontSize: Float,
  spec: TextLayoutSpec,
): SkikoComputedTextLayout {
  val isEmptyInput = slice.isEmpty() || !fontSize.isFinite() || fontSize <= 0f || spec.maxLines <= 0
  val isZeroWidth = spec.maxWidth.isNaN() || spec.maxWidth <= 0f
  if (isEmptyInput || isZeroWidth) {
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

  return Font(typeface, fontSize).use { font ->
    val m = font.metrics
    val lineHeight = computeLineHeight(m.ascent, m.descent, fontSize, mult, heightAdd)
    val measure: (String) -> Float = { segment -> measureAdvance(font, segment, spacing) }
    val allLines = wrapText(slice, spec.maxWidth, measure)
    val clamped =
      if (allLines.size > spec.maxLines) allLines.subList(0, spec.maxLines).toList() else allLines
    val layoutWidth = clamped.maxOfOrNull(measure) ?: 0f
    val layoutHeight =
      (clamped.size.toDouble() * lineHeight.toDouble())
        .coerceIn(0.0, Float.MAX_VALUE.toDouble())
        .toFloat()
    SkikoComputedTextLayout(
      normalizeZero(layoutWidth),
      normalizeZero(layoutHeight),
      clamped.size,
      clamped,
    )
  }
}

private fun computeLineHeight(
  ascent: Float,
  descent: Float,
  fontSize: Float,
  mult: Float,
  heightAdd: Float,
): Float {
  val safeAscent = clampFiniteFloat(ascent).toDouble()
  val safeDescent = clampFiniteFloat(descent).toDouble()
  val metricSpan = safeDescent - safeAscent
  val base = (if (metricSpan > 0.0) metricSpan else fontSize.toDouble()).coerceAtLeast(1.0)
  val scaled = base * mult.toDouble() + heightAdd.toDouble()
  return normalizeZero(scaled.coerceIn(1.0, Float.MAX_VALUE.toDouble()).toFloat())
}

private fun measureAdvance(font: Font, text: String, letterSpacing: Float): Float {
  val safeText = sanitizeUtf16(text)
  if (safeText.isEmpty()) return 0f
  val rawBase = font.measureTextWidth(safeText)
  val base =
    when {
      rawBase.isNaN() || rawBase <= 0f -> 0.0
      rawBase.isInfinite() -> Float.MAX_VALUE.toDouble()
      else -> rawBase.toDouble()
    }
  val spacing = if (letterSpacing.isFinite()) letterSpacing.toDouble() else 0.0
  val gaps =
    if (spacing == 0.0) 0 else (safeText.codePointCount(0, safeText.length) - 1).coerceAtLeast(0)
  return normalizeZero((base + spacing * gaps).coerceIn(0.0, Float.MAX_VALUE.toDouble()).toFloat())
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
  val offsets = buildCodePointOffsets(paragraph)
  var startIdx = 0
  val lastIdx = offsets.lastIndex
  while (startIdx < lastIdx) {
    val startChar = offsets[startIdx]
    val fitIdx = findMaxFittingOffsetIndex(paragraph, offsets, startIdx, maxWidth, measure)
    if (fitIdx >= lastIdx) {
      out.add(paragraph.substring(startChar))
      break
    }
    val fitChar = offsets[fitIdx]
    val wordBreak = findWordBreak(paragraph, startChar, fitChar)
    val lineEndChar = if (wordBreak > startChar) wordBreak else fitChar
    out.add(paragraph.substring(startChar, lineEndChar).trimEnd(' '))
    val nextChar = skipSpaces(paragraph, lineEndChar)
    startIdx = advanceOffsetIndex(offsets, startIdx + 1, nextChar)
  }
}

private fun buildCodePointOffsets(text: String): IntArray {
  val list = ArrayList<Int>(text.length + 1)
  list.add(0)
  var cursor = 0
  while (cursor < text.length) {
    cursor += Character.charCount(text.codePointAt(cursor))
    list.add(cursor)
  }
  return list.toIntArray()
}

private fun findMaxFittingOffsetIndex(
  text: String,
  offsets: IntArray,
  startIdx: Int,
  maxWidth: Float,
  measure: (String) -> Float,
): Int {
  val startChar = offsets[startIdx]
  var low = startIdx + 1
  var high = offsets.lastIndex
  var best = startIdx + 1 // Always advance at least 1 code point to guarantee termination.
  while (low <= high) {
    val mid = (low + high) ushr 1
    if (measure(text.substring(startChar, offsets[mid])) <= maxWidth) {
      best = mid
      low = mid + 1
    } else {
      high = mid - 1
    }
  }
  return best
}

private fun advanceOffsetIndex(offsets: IntArray, fromIdx: Int, targetChar: Int): Int {
  var idx = fromIdx
  while (idx < offsets.lastIndex && offsets[idx] < targetChar) idx++
  return idx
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
