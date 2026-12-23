package codes.ingram.rcli.ansi.text

import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.operations.layout.managers.CoreText
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.ibm.icu.text.Bidi
import kotlin.math.floor

/**
 * A single extended Unicode grapheme cluster paired with its terminal cell display width (`0`, `1`,
 * or `2`).
 */
data class GraphemeCluster(
  val text: String,
  val displayWidth: Int,
) {
  init {
    require(displayWidth in 0..2) { "displayWidth must be in 0..2, was $displayWidth" }
  }
}

/**
 * A single visually ordered line of [graphemes] ready to be painted onto a terminal cell grid.
 *
 * [xOffsetCells] is relative to the layout's own bounding width (`0..layoutWidthCells`), matching
 * `CoreText.paintingComponent` which translates the layout box itself for container-level
 * alignment.
 */
data class LaidOutLine(
  val graphemes: List<GraphemeCluster>,
  val cellWidth: Int,
  val xOffsetCells: Int,
) {
  init {
    require(cellWidth >= 0) { "cellWidth must be >= 0, was $cellWidth" }
    require(xOffsetCells >= 0) { "xOffsetCells must be >= 0, was $xOffsetCells" }
  }

  /** Concatenated visual string of all [graphemes] on this line. */
  val text: String
    get() = graphemes.joinToString(separator = "") { it.text }
}

/** Text decoration flags preserved on a [TerminalTextLayout] for downstream painting. */
data class TextDecoration(
  val useUnderline: Boolean = false,
  val strikethrough: Boolean = false,
) {
  companion object {
    val NONE: TextDecoration = TextDecoration()
  }
}

/**
 * Layout constraints and formatting options for [UnicodeTextMeasurer.layoutText].
 *
 * Defaults represent unconstrained, start-aligned, clipped text with standard 1x cell line height.
 */
data class TextLayoutOptions(
  val maxWidthPx: Float = Float.POSITIVE_INFINITY,
  val maxHeightPx: Float = Float.POSITIVE_INFINITY,
  val maxLines: Int = Int.MAX_VALUE,
  val alignment: Int = CoreText.TEXT_ALIGN_START,
  val overflow: Int = CoreText.OVERFLOW_CLIP,
  val lineHeightAdd: Float = 0f,
  val lineHeightMultiplier: Float = 1f,
)

/**
 * Terminal-grid text layout implementing RemoteCompose's [RcPlatformServices.ComputedTextLayout].
 *
 * Carries visually ordered [lines] (including BiDi reordering, wrapping, overflow truncation, and
 * intra-layout alignment offsets) plus decoration flags for `StandardPaintContext` to paint
 * directly onto a `CellGrid`.
 */
class TerminalTextLayout(
  val lines: List<LaidOutLine>,
  private val widthPx: Float,
  val lineHeightPx: Float,
  private val visibleLineCount: Int,
  val alignment: Int,
  val isTruncated: Boolean,
  val decoration: TextDecoration = TextDecoration.NONE,
) : RcPlatformServices.ComputedTextLayout {
  init {
    require(widthPx.isFinite() && widthPx >= 0f) { "widthPx must be finite and >= 0, was $widthPx" }
    require(lineHeightPx.isFinite() && lineHeightPx > 0f) {
      "lineHeightPx must be finite and > 0, was $lineHeightPx"
    }
    require(visibleLineCount in 0..lines.size) {
      "visibleLineCount ($visibleLineCount) must be in 0..${lines.size}"
    }
  }

  /** Whether underline styling should be applied when painting this layout. */
  val useUnderline: Boolean
    get() = decoration.useUnderline

  /** Whether strikethrough styling should be applied when painting this layout. */
  val strikethrough: Boolean
    get() = decoration.strikethrough

  override fun getWidth(): Float = widthPx

  override fun getHeight(): Float = lines.size * lineHeightPx

  override fun getVisibleLineCount(): Int = visibleLineCount

  override fun isHyphenatedText(): Boolean = false
}

internal object TextLayoutEngine {
  private val ELLIPSIS_CLUSTER = GraphemeCluster("\u2026", 1)

  fun layout(
    sliced: String,
    metrics: TerminalMetrics,
    options: TextLayoutOptions,
    decoration: TextDecoration,
    defaultRtl: Boolean,
  ): TerminalTextLayout {
    val lineHeightPx =
      resolveLineHeightPx(metrics, options.lineHeightMultiplier, options.lineHeightAdd)
    if (options.maxLines <= 0 || sliced.isEmpty()) {
      return TerminalTextLayout(
        lines = emptyList(),
        widthPx = 0f,
        lineHeightPx = lineHeightPx,
        visibleLineCount = 0,
        alignment = options.alignment,
        isTruncated = options.maxLines <= 0 && sliced.isNotEmpty(),
        decoration = decoration,
      )
    }

    val maxCols = resolveMaxColumns(options.maxWidthPx, metrics.cellPixelWidth)
    val paragraphs = sliced.replace("\r\n", "\n").split('\n')
    val (logicalLines, isTruncated) = buildLogicalLines(paragraphs, maxCols, options, defaultRtl)
    val visualLines = logicalLines.map { (clusters, paraLevel) ->
      val reordered = reorderLineVisually(clusters, paraLevel)
      Triple(reordered, reordered.sumOf { it.displayWidth }, paraLevel == Bidi.RTL)
    }
    val layoutWidthCells = visualLines.maxOfOrNull { it.second } ?: 0
    val laidOutLines = visualLines.map { (clusters, width, isRtl) ->
      val slack = (layoutWidthCells - width).coerceAtLeast(0)
      val xOffset =
        when (options.alignment) {
          CoreText.TEXT_ALIGN_RIGHT -> slack
          CoreText.TEXT_ALIGN_CENTER -> slack / 2
          CoreText.TEXT_ALIGN_START -> if (isRtl) slack else 0
          CoreText.TEXT_ALIGN_END -> if (isRtl) 0 else slack
          else -> 0
        }
      LaidOutLine(clusters, width, xOffset)
    }
    val visibleCount =
      resolveVisibleLineCount(
        laidOutLines.size,
        options.maxLines,
        options.maxHeightPx,
        lineHeightPx,
      )
    return TerminalTextLayout(
      lines = laidOutLines,
      widthPx = layoutWidthCells * metrics.cellPixelWidth,
      lineHeightPx = lineHeightPx,
      visibleLineCount = visibleCount,
      alignment = options.alignment,
      isTruncated = isTruncated,
      decoration = decoration,
    )
  }

  private fun resolveMaxColumns(maxWidthPx: Float, cellPixelWidth: Float): Int {
    if (maxWidthPx.isNaN() || maxWidthPx <= 0f) return 0
    if (maxWidthPx.isInfinite() || maxWidthPx >= Float.MAX_VALUE / 2f) return Int.MAX_VALUE
    return floor(maxWidthPx.toDouble() / cellPixelWidth.toDouble())
      .coerceIn(0.0, Int.MAX_VALUE.toDouble())
      .toInt()
  }

  private fun resolveLineHeightPx(metrics: TerminalMetrics, multiplier: Float, add: Float): Float {
    val base = metrics.cellPixelHeight
    val safeMult = if (multiplier.isFinite() && multiplier > 0f) multiplier else 1f
    val safeAdd = if (add.isFinite()) add else 0f
    val computed = base * safeMult + safeAdd
    return if (computed.isFinite()) maxOf(base, computed) else base
  }

  private fun resolveVisibleLineCount(
    lineCount: Int,
    maxLines: Int,
    maxHeightPx: Float,
    lineHeightPx: Float,
  ): Int {
    val clamped = minOf(lineCount, maxLines.coerceAtLeast(0))
    if (clamped == 0 || maxHeightPx.isNaN() || maxHeightPx <= 0f) return 0
    if (maxHeightPx.isInfinite() || maxHeightPx >= Float.MAX_VALUE / 2f) return clamped
    val fitByHeight =
      floor(maxHeightPx.toDouble() / lineHeightPx.toDouble())
        .coerceIn(0.0, clamped.toDouble())
        .toInt()
    return minOf(clamped, fitByHeight)
  }

  private fun resolveParagraphDirection(paragraph: String, defaultRtl: Boolean): Byte {
    if (paragraph.isEmpty()) return if (defaultRtl) Bidi.RTL else Bidi.LTR
    val bidi = Bidi()
    bidi.reorderingMode = Bidi.REORDER_DEFAULT.toInt()
    bidi.setPara(
      paragraph,
      if (defaultRtl) Bidi.LEVEL_DEFAULT_RTL else Bidi.LEVEL_DEFAULT_LTR,
      null,
    )
    return if (bidi.baseIsLeftToRight()) Bidi.LTR else Bidi.RTL
  }

  private fun buildLogicalLines(
    paragraphs: List<String>,
    maxCols: Int,
    options: TextLayoutOptions,
    defaultRtl: Boolean,
  ): Pair<List<Pair<List<GraphemeCluster>, Byte>>, Boolean> {
    if (options.maxLines == 1) {
      return layoutSingleLine(paragraphs, maxCols, options.overflow, defaultRtl)
    }
    val allLines = mutableListOf<Pair<List<GraphemeCluster>, Byte>>()
    var wrapTruncated = false
    for (paragraph in paragraphs) {
      val paraLevel = resolveParagraphDirection(paragraph, defaultRtl)
      val (wrapped, truncated) =
        LineWrapper.wrapParagraph(
          UnicodeTextMeasurer.graphemes(paragraph),
          maxCols,
          options.overflow,
        )
      wrapTruncated = wrapTruncated || truncated
      wrapped.forEach { allLines.add(it to paraLevel) }
    }
    if (allLines.size <= options.maxLines) {
      val isEllipsis =
        options.overflow == CoreText.OVERFLOW_ELLIPSIS ||
          options.overflow == CoreText.OVERFLOW_START_ELLIPSIS ||
          options.overflow == CoreText.OVERFLOW_MIDDLE_ELLIPSIS
      val needsNarrowEllipsis = wrapTruncated && maxCols >= 1 && allLines.last().first.isEmpty()
      if (needsNarrowEllipsis && isEllipsis) {
        allLines[allLines.lastIndex] = listOf(ELLIPSIS_CLUSTER) to allLines.last().second
      }
      return allLines to wrapTruncated
    }
    return truncateExcessLines(allLines, options.maxLines, maxCols, options.overflow)
  }

  private fun truncateExcessLines(
    allLines: List<Pair<List<GraphemeCluster>, Byte>>,
    maxLines: Int,
    maxCols: Int,
    overflow: Int,
  ): Pair<List<Pair<List<GraphemeCluster>, Byte>>, Boolean> {
    if (overflow == CoreText.OVERFLOW_START_ELLIPSIS) {
      val tail = allLines.takeLast(maxLines).toMutableList()
      tail[0] = applyOverflowToLine(tail[0].first, maxCols, overflow) to tail[0].second
      return tail to true
    }
    val kept = allLines.take(maxLines).toMutableList()
    if (overflow == CoreText.OVERFLOW_ELLIPSIS || overflow == CoreText.OVERFLOW_MIDDLE_ELLIPSIS) {
      val last = kept.last()
      kept[kept.lastIndex] = applyOverflowToLine(last.first, maxCols, overflow) to last.second
    }
    return kept to true
  }

  private fun layoutSingleLine(
    paragraphs: List<String>,
    maxCols: Int,
    overflow: Int,
    defaultRtl: Boolean,
  ): Pair<List<Pair<List<GraphemeCluster>, Byte>>, Boolean> {
    val hasMore = paragraphs.size > 1
    val target =
      if (hasMore && overflow == CoreText.OVERFLOW_START_ELLIPSIS) paragraphs.last()
      else paragraphs.first()
    val paraLevel = resolveParagraphDirection(target, defaultRtl)
    val clusters = UnicodeTextMeasurer.graphemes(target)
    val exceedsWidth = maxCols != Int.MAX_VALUE && clusters.sumOf { it.displayWidth } > maxCols
    if (!hasMore && !exceedsWidth) return listOf(clusters to paraLevel) to false
    if (overflow == CoreText.OVERFLOW_VISIBLE) return listOf(clusters to paraLevel) to hasMore
    return listOf(applyOverflowToLine(clusters, maxCols, overflow) to paraLevel) to true
  }

  private fun applyOverflowToLine(
    graphemes: List<GraphemeCluster>,
    maxCols: Int,
    overflow: Int,
  ): List<GraphemeCluster> {
    if (overflow == CoreText.OVERFLOW_VISIBLE) return graphemes
    if (maxCols <= 0) return emptyList()
    if (overflow == CoreText.OVERFLOW_CLIP) return LineWrapper.takePrefix(graphemes, maxCols)
    if (maxCols == 1) return listOf(ELLIPSIS_CLUSTER)
    val budget = if (maxCols == Int.MAX_VALUE) Int.MAX_VALUE else maxCols - 1
    return when (overflow) {
      CoreText.OVERFLOW_ELLIPSIS -> LineWrapper.takePrefix(graphemes, budget) + ELLIPSIS_CLUSTER
      CoreText.OVERFLOW_START_ELLIPSIS ->
        listOf(ELLIPSIS_CLUSTER) + LineWrapper.takeSuffix(graphemes, budget)
      CoreText.OVERFLOW_MIDDLE_ELLIPSIS ->
        LineWrapper.ellipsizeMiddle(graphemes, maxCols, ELLIPSIS_CLUSTER)
      else -> LineWrapper.takePrefix(graphemes, maxCols)
    }
  }

  private fun reorderLineVisually(
    graphemes: List<GraphemeCluster>,
    paraLevel: Byte,
  ): List<GraphemeCluster> {
    if (graphemes.size <= 1) return graphemes
    val lineText = StringBuilder()
    val startOffsets = IntArray(graphemes.size)
    for (index in graphemes.indices) {
      startOffsets[index] = lineText.length
      lineText.append(graphemes[index].text)
    }
    val bidi = Bidi()
    bidi.reorderingMode = Bidi.REORDER_DEFAULT.toInt()
    bidi.setPara(lineText.toString(), paraLevel, null)
    if (bidi.direction == Bidi.LTR) return graphemes

    val visual = ArrayList<GraphemeCluster>(graphemes.size)
    for (runIndex in 0 until bidi.countRuns()) {
      val run = bidi.getVisualRun(runIndex)
      val runClusters =
        graphemes.indices.mapNotNull { i ->
          if (startOffsets[i] in run.start until run.limit) graphemes[i] else null
        }
      visual.addAll(if (run.isOddRun) runClusters.asReversed() else runClusters)
    }
    return visual
  }
}
