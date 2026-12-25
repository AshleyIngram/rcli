// PaintContext declares 41 abstract methods, including 17-param layoutComplexText.
@file:Suppress("TooManyFunctions", "LongParameterList")

package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.surface.TerminalMetrics
import kotlin.math.floor

/**
 * Independent fixed-metric monospace [PaintContext] for Tier 1 state-trace differential testing.
 *
 * Implements only [getTextBounds] and [layoutComplexText] using [metrics]' fixed character-cell
 * geometry (`cellPixelWidth x cellPixelHeight`) and pure-JDK [Character] grapheme-cluster cell
 * width and word-boundary wrapping (zero `:rcli-ansi` or ICU4J dependencies), while leaving all
 * drawing callbacks as pure no-ops that never mutate [RemoteContext]. This isolates Tier 1
 * state-machine verification from font-file metric differences (audited in Tier 2) without sharing
 * any code with candidate profile renderers.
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
    bounds[2] = saturatePx(displayWidth(slice), metrics.cellPixelWidth)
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
    if (slice.isEmpty() || maxLines <= 0) {
      return FixedCellComputedTextLayout(0f, 0f, 0)
    }
    val lineHeightPx =
      resolveLineHeightPx(metrics.cellPixelHeight, lineHeightMultiplier, lineHeightAdd)
    val maxCols = resolveMaxColumns(maxWidth, metrics.cellPixelWidth)
    val normalized = slice.replace("\r\n", "\n")
    val lines = layoutLogicalLines(normalized, maxCols, maxLines, overflow)
    val widthCells = lines.maxOfOrNull { line -> line.sumOf { it.width } } ?: 0
    val widthPx = saturatePx(widthCells, metrics.cellPixelWidth)
    val heightPx = saturatePx(lines.size, lineHeightPx)
    val visibleLines = resolveVisibleLineCount(lines.size, maxLines, maxHeight, lineHeightPx)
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

private data class CellCluster(val width: Int, val isWhitespace: Boolean)

private const val FLOAT_EXACT_INT_LIMIT = 1 shl 24
private const val ZERO_WIDTH_SPACE = 0x200B
private const val ZERO_WIDTH_JOINER = 0x200D
private const val COMBINING_ENCLOSING_KEYCAP = 0x20E3
private const val VARIATION_SELECTOR_TEXT = 0xFE0E
private const val VARIATION_SELECTOR_EMOJI = 0xFE0F

private val ELLIPSIS_CLUSTER = CellCluster(width = 1, isWhitespace = false)

private fun saturatePx(count: Int, unitPx: Float): Float =
  (count.toDouble() * unitPx.toDouble()).coerceAtMost(Float.MAX_VALUE.toDouble()).toFloat()

private fun resolveLineHeightPx(cellPixelHeight: Float, multiplier: Float, add: Float): Float {
  val safeMult = if (multiplier.isFinite() && multiplier > 0f) multiplier else 1f
  val safeAdd = if (add.isFinite()) add else 0f
  return (cellPixelHeight.toDouble() * safeMult.toDouble() + safeAdd.toDouble())
    .coerceIn(cellPixelHeight.toDouble(), Float.MAX_VALUE.toDouble())
    .toFloat()
}

private fun resolveMaxColumns(maxWidthPx: Float, cellPixelWidth: Float): Int {
  if (maxWidthPx.isNaN() || maxWidthPx <= 0f) return 0
  if (maxWidthPx.isInfinite()) return Int.MAX_VALUE
  val cols =
    floor(maxWidthPx.toDouble() / cellPixelWidth.toDouble())
      .coerceIn(0.0, Int.MAX_VALUE.toDouble())
      .toInt()
  return if (cols < FLOAT_EXACT_INT_LIMIT && saturatePx(cols + 1, cellPixelWidth) <= maxWidthPx) {
    cols + 1
  } else {
    cols
  }
}

private fun resolveVisibleLineCount(
  lineCount: Int,
  maxLines: Int,
  maxHeightPx: Float,
  lineHeightPx: Float,
): Int {
  val clamped = minOf(lineCount, maxLines.coerceAtLeast(0))
  if (clamped == 0 || maxHeightPx.isNaN() || maxHeightPx <= 0f) return 0
  if (maxHeightPx.isInfinite()) return clamped
  val fitByHeight =
    floor(maxHeightPx.toDouble() / lineHeightPx.toDouble())
      .coerceIn(0.0, clamped.toDouble())
      .toInt()
  val adjusted =
    if (
      fitByHeight < clamped &&
        fitByHeight < FLOAT_EXACT_INT_LIMIT &&
        saturatePx(fitByHeight + 1, lineHeightPx) <= maxHeightPx
    ) {
      fitByHeight + 1
    } else {
      fitByHeight
    }
  return minOf(clamped, adjusted)
}

private fun safeSlice(text: String, start: Int, end: Int): String {
  val safeStart = start.coerceIn(0, text.length)
  val safeEnd = if (end < 0 || end > text.length) text.length else end.coerceAtLeast(safeStart)
  return text.substring(safeStart, safeEnd)
}

private fun displayWidth(text: String): Int = segmentClusters(text).sumOf { it.width }

private fun isEllipsisOverflow(overflow: Int): Boolean =
  overflow == CoreText.OVERFLOW_ELLIPSIS ||
    overflow == CoreText.OVERFLOW_START_ELLIPSIS ||
    overflow == CoreText.OVERFLOW_MIDDLE_ELLIPSIS

private fun layoutLogicalLines(
  normalizedText: String,
  maxCols: Int,
  maxLines: Int,
  overflow: Int,
): List<List<CellCluster>> {
  val paragraphs = normalizedText.split('\n')
  if (maxLines == 1) return listOf(layoutSingleLine(paragraphs, maxCols, overflow))
  val allLines = ArrayList<List<CellCluster>>()
  for (paragraph in paragraphs) {
    allLines.addAll(wrapParagraph(segmentClusters(paragraph), maxCols, overflow))
  }
  if (allLines.size <= maxLines) return allLines
  return truncateExcessLines(allLines, maxLines, maxCols, overflow)
}

private fun layoutSingleLine(
  paragraphs: List<String>,
  maxCols: Int,
  overflow: Int,
): List<CellCluster> {
  val hasMore = paragraphs.size > 1
  val target =
    if (hasMore && overflow == CoreText.OVERFLOW_START_ELLIPSIS) paragraphs.last()
    else paragraphs.first()
  val clusters = segmentClusters(target)
  if (maxCols == 0 && overflow != CoreText.OVERFLOW_VISIBLE) return emptyList()
  val exceedsWidth = maxCols != Int.MAX_VALUE && clusters.sumOf { it.width } > maxCols
  if ((!hasMore && !exceedsWidth) || overflow == CoreText.OVERFLOW_VISIBLE) return clusters
  return applyOverflowClusters(clusters, maxCols, overflow)
}

private fun truncateExcessLines(
  allLines: List<List<CellCluster>>,
  maxLines: Int,
  maxCols: Int,
  overflow: Int,
): List<List<CellCluster>> {
  if (overflow == CoreText.OVERFLOW_START_ELLIPSIS) {
    val tail = allLines.takeLast(maxLines).toMutableList()
    tail[0] = applyOverflowClusters(tail[0], maxCols, overflow)
    return tail
  }
  val kept = allLines.take(maxLines).toMutableList()
  if (overflow == CoreText.OVERFLOW_ELLIPSIS || overflow == CoreText.OVERFLOW_MIDDLE_ELLIPSIS) {
    kept[kept.lastIndex] = applyOverflowClusters(kept.last(), maxCols, overflow)
  }
  return kept
}

private fun applyOverflowClusters(
  clusters: List<CellCluster>,
  maxCols: Int,
  overflow: Int,
): List<CellCluster> {
  if (overflow == CoreText.OVERFLOW_VISIBLE) return clusters
  if (maxCols <= 0) return emptyList()
  if (!isEllipsisOverflow(overflow)) return takePrefixClusters(clusters, maxCols)
  if (maxCols == 1) return listOf(ELLIPSIS_CLUSTER)
  val budget = if (maxCols == Int.MAX_VALUE) Int.MAX_VALUE else maxCols - 1
  return when (overflow) {
    CoreText.OVERFLOW_ELLIPSIS -> takePrefixClusters(clusters, budget) + ELLIPSIS_CLUSTER
    CoreText.OVERFLOW_START_ELLIPSIS ->
      listOf(ELLIPSIS_CLUSTER) + takeSuffixClusters(clusters, budget)
    CoreText.OVERFLOW_MIDDLE_ELLIPSIS -> ellipsizeMiddleClusters(clusters, maxCols)
    else -> takePrefixClusters(clusters, maxCols)
  }
}

private fun takePrefixClusters(clusters: List<CellCluster>, maxCols: Int): List<CellCluster> {
  if (maxCols <= 0) return emptyList()
  val result = ArrayList<CellCluster>()
  var width = 0
  for (cluster in clusters) {
    if (width + cluster.width > maxCols) break
    result.add(cluster)
    width += cluster.width
  }
  return result
}

private fun takeSuffixClusters(
  clusters: List<CellCluster>,
  maxCols: Int,
  minIndex: Int = 0,
): List<CellCluster> {
  if (maxCols <= 0) return emptyList()
  val reversed = ArrayList<CellCluster>()
  var width = 0
  for (i in clusters.lastIndex downTo minIndex) {
    val cluster = clusters[i]
    if (width + cluster.width > maxCols) break
    reversed.add(cluster)
    width += cluster.width
  }
  return reversed.asReversed()
}

private fun ellipsizeMiddleClusters(clusters: List<CellCluster>, maxCols: Int): List<CellCluster> {
  if (maxCols == Int.MAX_VALUE) return clusters + ELLIPSIS_CLUSTER
  if (clusters.sumOf { it.width } <= maxCols) {
    return takePrefixClusters(clusters, maxCols - 1) + ELLIPSIS_CLUSTER
  }
  val remaining = maxCols - 1
  val prefix = takePrefixClusters(clusters, (remaining + 1) / 2)
  val suffix =
    takeSuffixClusters(clusters, remaining - prefix.sumOf { it.width }, minIndex = prefix.size)
  return prefix + ELLIPSIS_CLUSTER + suffix
}

private fun wrapParagraph(
  clusters: List<CellCluster>,
  maxCols: Int,
  overflow: Int,
): List<List<CellCluster>> {
  if (clusters.isEmpty() || maxCols == Int.MAX_VALUE) return listOf(clusters)
  if (maxCols == 0) {
    return if (overflow == CoreText.OVERFLOW_VISIBLE) listOf(clusters) else listOf(emptyList())
  }
  val acc = ParagraphLineAccumulator(maxCols, overflow)
  var idx = 0
  while (idx < clusters.size) {
    val isSpace = clusters[idx].isWhitespace
    val runStart = idx
    var runWidth = 0
    while (idx < clusters.size && clusters[idx].isWhitespace == isSpace) {
      runWidth += clusters[idx].width
      idx++
    }
    val run = clusters.subList(runStart, idx)
    if (isSpace) acc.addSpace(run, runWidth) else acc.addWord(run, runWidth)
  }
  return acc.finish()
}

private class ParagraphLineAccumulator(
  private val maxCols: Int,
  private val overflow: Int,
) {
  private val isEllipsis = isEllipsisOverflow(overflow)
  private val lines = ArrayList<List<CellCluster>>()
  private var line = ArrayList<CellCluster>()
  private var lineWidth = 0
  private var pendingSpace = ArrayList<CellCluster>()
  private var pendingWidth = 0
  private var afterDroppedWide = false
  private var wideEllipsisEmitted = false

  fun addSpace(clusters: List<CellCluster>, width: Int) {
    pendingSpace.addAll(clusters)
    pendingWidth += width
  }

  fun addWord(clusters: List<CellCluster>, wordWidth: Int) {
    if (wordWidth == 0 && afterDroppedWide && lineWidth == 0) {
      clearPendingSpace()
      return
    }
    val canPrependSpace = line.isNotEmpty() || (lines.isEmpty() && !afterDroppedWide)
    if (canPrependSpace && lineWidth + pendingWidth + wordWidth <= maxCols) {
      line.addAll(pendingSpace)
      line.addAll(clusters)
      lineWidth += pendingWidth + wordWidth
      clearPendingSpace()
      if (lineWidth > 0) resetWideDropFlags()
      return
    }
    if (lineWidth > 0 || !startsWithUnrenderable(clusters)) flushLine() else line.clear()
    clearPendingSpace()
    if (wordWidth <= maxCols) {
      line.addAll(clusters)
      lineWidth = wordWidth
      if (wordWidth > 0) resetWideDropFlags()
    } else {
      appendOversizedWord(clusters)
    }
  }

  fun finish(): List<List<CellCluster>> {
    if (line.isNotEmpty()) {
      if (pendingSpace.isNotEmpty() && lineWidth + pendingWidth <= maxCols) {
        line.addAll(pendingSpace)
      }
      lines.add(line)
    } else if (pendingSpace.isNotEmpty() && lines.isEmpty() && !afterDroppedWide) {
      val spaceLine =
        if (overflow != CoreText.OVERFLOW_VISIBLE && pendingWidth > maxCols) {
          applyOverflowClusters(pendingSpace, maxCols, overflow)
        } else {
          pendingSpace
        }
      lines.add(spaceLine)
    }
    return lines.ifEmpty { listOf(emptyList()) }
  }

  private fun appendOversizedWord(clusters: List<CellCluster>) {
    for (cluster in clusters) {
      when {
        cluster.width > maxCols -> handleUnrenderableCluster(cluster)
        cluster.width == 0 -> if (!afterDroppedWide || lineWidth > 0) line.add(cluster)
        else -> {
          if (lineWidth + cluster.width > maxCols) flushLine()
          line.add(cluster)
          lineWidth += cluster.width
          resetWideDropFlags()
        }
      }
    }
  }

  private fun handleUnrenderableCluster(cluster: CellCluster) {
    if (overflow == CoreText.OVERFLOW_VISIBLE) {
      if (lineWidth > 0) flushLine()
      line.add(cluster)
      lineWidth += cluster.width
      resetWideDropFlags()
      return
    }
    if (lineWidth > 0) flushLine() else line.clear()
    afterDroppedWide = true
    if (isEllipsis && maxCols >= 1 && !wideEllipsisEmitted) {
      lines.add(listOf(ELLIPSIS_CLUSTER))
      wideEllipsisEmitted = true
    }
  }

  private fun startsWithUnrenderable(clusters: List<CellCluster>): Boolean =
    overflow != CoreText.OVERFLOW_VISIBLE &&
      (clusters.firstOrNull { it.width > 0 }?.width ?: 0) > maxCols

  private fun flushLine() {
    if (line.isEmpty()) return
    lines.add(line)
    line = ArrayList()
    lineWidth = 0
  }

  private fun clearPendingSpace() {
    pendingSpace = ArrayList()
    pendingWidth = 0
  }

  private fun resetWideDropFlags() {
    afterDroppedWide = false
    wideEllipsisEmitted = false
  }
}

private fun segmentClusters(text: String): List<CellCluster> {
  if (text.isEmpty()) return emptyList()
  val clusters = ArrayList<CellCluster>(text.length)
  var i = 0
  while (i < text.length) {
    val base = text.codePointAt(i)
    i += Character.charCount(base)
    if (isZeroWidthCodePoint(base)) {
      clusters.add(CellCluster(width = 0, isWhitespace = Character.isWhitespace(base)))
    } else {
      val (nextIndex, width) = scanExtendedCluster(text, i, base)
      i = nextIndex
      clusters.add(CellCluster(width = width, isWhitespace = Character.isWhitespace(base)))
    }
  }
  return clusters
}

private class ClusterFlags(
  var hasZwj: Boolean = false,
  var hasEmojiVs: Boolean = false,
  var hasTextVs: Boolean = false,
  var hasKeycap: Boolean = false,
  var hasWide: Boolean = false,
  var isRegionalPair: Boolean = false,
)

private fun scanExtendedCluster(text: String, startIndex: Int, base: Int): Pair<Int, Int> {
  val flags = ClusterFlags(hasWide = isWideCodePoint(base))
  var i = consumeRegionalPair(text, startIndex, base, flags)
  while (i < text.length) {
    val next = text.codePointAt(i)
    val advanced = consumeClusterContinuation(text, i, base, next, flags) ?: break
    i = advanced
  }
  return i to resolveClusterWidth(base, flags)
}

private fun consumeRegionalPair(
  text: String,
  index: Int,
  base: Int,
  flags: ClusterFlags,
): Int {
  if (base !in 0x1F1E6..0x1F1FF || index >= text.length) return index
  val next = text.codePointAt(index)
  if (next !in 0x1F1E6..0x1F1FF) return index
  flags.isRegionalPair = true
  return index + Character.charCount(next)
}

private fun consumeClusterContinuation(
  text: String,
  index: Int,
  base: Int,
  next: Int,
  flags: ClusterFlags,
): Int? {
  val step = index + Character.charCount(next)
  return when {
    next == ZERO_WIDTH_JOINER -> consumeZwjTarget(text, step, base, flags)
    next == VARIATION_SELECTOR_EMOJI -> step.also { flags.hasEmojiVs = true }
    next == VARIATION_SELECTOR_TEXT -> step.also { flags.hasTextVs = true }
    next == COMBINING_ENCLOSING_KEYCAP -> step.also { flags.hasKeycap = true }
    next in 0x1F3FB..0x1F3FF -> step.also { flags.hasWide = true }
    isClusterExtendingMark(next) -> step
    else -> null
  }
}

private fun consumeZwjTarget(
  text: String,
  afterZwj: Int,
  base: Int,
  flags: ClusterFlags,
): Int? {
  if (afterZwj >= text.length) return null
  val joined = text.codePointAt(afterZwj)
  if (!isEmojiCapable(base) || !isEmojiCapable(joined)) return null
  flags.hasZwj = true
  if (isWideCodePoint(joined)) flags.hasWide = true
  return afterZwj + Character.charCount(joined)
}

private fun isKeycapBase(cp: Int): Boolean =
  cp == '#'.code || cp == '*'.code || cp in '0'.code..'9'.code

private fun resolveClusterWidth(base: Int, flags: ClusterFlags): Int {
  val emojiCapableBase = isEmojiCapable(base)
  return when {
    flags.hasKeycap && isKeycapBase(base) -> 2
    flags.isRegionalPair -> 2
    flags.hasTextVs && emojiCapableBase && !flags.hasZwj -> 1
    flags.hasZwj || flags.hasWide || (flags.hasEmojiVs && emojiCapableBase) -> 2
    else -> 1
  }
}

private fun isZeroWidthCodePoint(cp: Int): Boolean {
  val isExplicitZeroWidth =
    cp == 0x00AD || cp in 0x200B..0x200F || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF
  if (Character.isISOControl(cp) || isExplicitZeroWidth) return true
  val type = Character.getType(cp).toByte()
  return type == Character.NON_SPACING_MARK ||
    type == Character.ENCLOSING_MARK ||
    type == Character.FORMAT
}

private fun isClusterExtendingMark(cp: Int): Boolean {
  if (cp == ZERO_WIDTH_SPACE) return false
  if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
  val type = Character.getType(cp).toByte()
  return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
}

private fun isEmojiCapable(cp: Int): Boolean =
  when (cp) {
    0x00A9,
    0x00AE,
    0x203C,
    0x2049,
    0x2122,
    0x2139,
    in 0x2194..0x2199,
    in 0x21A9..0x21AA,
    in 0x231A..0x231B,
    0x2328,
    0x23CF,
    in 0x23E9..0x23F3,
    in 0x23F8..0x23FA,
    0x24C2,
    in 0x25AA..0x25AB,
    0x25B6,
    0x25C0,
    in 0x25FB..0x25FE,
    in 0x2600..0x27BF,
    in 0x2934..0x2935,
    in 0x2B05..0x2B07,
    in 0x2B1B..0x2B1C,
    0x2B50,
    0x2B55,
    0x3030,
    0x303D,
    0x3297,
    0x3299,
    in 0x1F000..0x1F1E5,
    in 0x1F200..0x1F3FA,
    in 0x1F400..0x1FAFF -> true
    else -> false
  }

private fun isWideCodePoint(cp: Int): Boolean =
  cp >= 0x1100 && (isWideEastAsianBlock(cp) || isDefaultWideSymbol(cp))

private fun isWideEastAsianBlock(cp: Int): Boolean =
  when (cp) {
    in 0x1100..0x115F,
    in 0x2329..0x232A,
    in 0x2E80..0x303E,
    in 0x3041..0x33FF,
    in 0x3400..0x4DBF,
    in 0x4E00..0xA4CF,
    in 0xA960..0xA97F,
    in 0xAC00..0xD7A3,
    in 0xF900..0xFAFF,
    in 0xFE10..0xFE19,
    in 0xFE30..0xFE6F,
    in 0xFF01..0xFF60,
    in 0xFFE0..0xFFE6,
    in 0x20000..0x2FFFD,
    in 0x30000..0x3FFFD -> true
    else -> false
  }

private fun isDefaultWideSymbol(cp: Int): Boolean =
  when (cp) {
    in 0x231A..0x231B,
    in 0x23E9..0x23EC,
    0x23F0,
    0x23F3,
    in 0x25FD..0x25FE,
    in 0x2614..0x2615,
    in 0x2648..0x2653,
    0x267F,
    0x2693,
    0x26A1,
    in 0x26AA..0x26AB,
    in 0x26BD..0x26BE,
    in 0x26C4..0x26C5,
    0x26CE,
    0x26D4,
    0x26EA,
    in 0x26F2..0x26F3,
    0x26F5,
    0x26FA,
    0x26FD,
    0x2705,
    in 0x270A..0x270B,
    0x2728,
    0x274C,
    0x274E,
    in 0x2753..0x2755,
    0x2757,
    in 0x2795..0x2797,
    0x27B0,
    0x27BF,
    in 0x2B1B..0x2B1C,
    0x2B50,
    0x2B55,
    0x1F004,
    0x1F0CF,
    in 0x1F1E6..0x1F1FF,
    in 0x1F200..0x1F2FF,
    in 0x1F300..0x1F64F,
    in 0x1F680..0x1F6FF,
    in 0x1F900..0x1FAFF -> true
    else -> false
  }
