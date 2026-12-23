package codes.ingram.rcli.ansi.text

import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.operations.layout.managers.CoreText
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.ibm.icu.lang.UCharacter
import com.ibm.icu.text.Bidi
import kotlin.math.floor

internal fun saturatingMultiply(count: Int, unitPx: Float): Float =
  (count.toDouble() * unitPx.toDouble()).coerceAtMost(Float.MAX_VALUE.toDouble()).toFloat()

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

  override fun getHeight(): Float = saturatingMultiply(lines.size, lineHeightPx)

  override fun getVisibleLineCount(): Int = visibleLineCount

  override fun isHyphenatedText(): Boolean = false
}

internal object TextLayoutEngine {
  private const val FLOAT_EXACT_INT_LIMIT = 1 shl 24

  private data class LogicalLine(val graphemes: List<GraphemeCluster>, val paraLevel: Byte)

  private data class WrappedLines(val lines: List<LogicalLine>, val isTruncated: Boolean)

  private data class VisualLine(
    val graphemes: List<GraphemeCluster>,
    val width: Int,
    val isRtl: Boolean,
  )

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
    val wrapped = buildLogicalLines(paragraphs, maxCols, options, defaultRtl)
    val visualLines =
      wrapped.lines.map { (clusters, paraLevel) ->
        val reordered = BidiReorderer.reorderLineVisually(clusters, paraLevel)
        VisualLine(reordered, reordered.sumOf { it.displayWidth }, paraLevel == Bidi.RTL)
      }
    val layoutWidthCells = visualLines.maxOfOrNull { it.width } ?: 0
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
      widthPx = saturatingMultiply(layoutWidthCells, metrics.cellPixelWidth),
      lineHeightPx = lineHeightPx,
      visibleLineCount = visibleCount,
      alignment = options.alignment,
      isTruncated = wrapped.isTruncated,
      decoration = decoration,
    )
  }

  internal fun resolveMaxColumns(maxWidthPx: Float, cellPixelWidth: Float): Int {
    if (maxWidthPx.isNaN() || maxWidthPx <= 0f) return 0
    if (maxWidthPx.isInfinite()) return Int.MAX_VALUE
    val cols =
      floor(maxWidthPx.toDouble() / cellPixelWidth.toDouble())
        .coerceIn(0.0, Int.MAX_VALUE.toDouble())
        .toInt()
    return if (
      cols < FLOAT_EXACT_INT_LIMIT && saturatingMultiply(cols + 1, cellPixelWidth) <= maxWidthPx
    ) {
      cols + 1
    } else {
      cols
    }
  }

  private fun resolveLineHeightPx(metrics: TerminalMetrics, multiplier: Float, add: Float): Float {
    val base = metrics.cellPixelHeight
    val safeMult = if (multiplier.isFinite() && multiplier > 0f) multiplier else 1f
    val safeAdd = if (add.isFinite()) add else 0f
    return (base.toDouble() * safeMult.toDouble() + safeAdd.toDouble())
      .coerceIn(base.toDouble(), Float.MAX_VALUE.toDouble())
      .toFloat()
  }

  internal fun resolveVisibleLineCount(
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
          saturatingMultiply(fitByHeight + 1, lineHeightPx) <= maxHeightPx
      ) {
        fitByHeight + 1
      } else {
        fitByHeight
      }
    return minOf(clamped, adjusted)
  }

  private fun buildLogicalLines(
    paragraphs: List<String>,
    maxCols: Int,
    options: TextLayoutOptions,
    defaultRtl: Boolean,
  ): WrappedLines {
    if (options.maxLines == 1) {
      return layoutSingleLine(paragraphs, maxCols, options.overflow, defaultRtl)
    }
    val allLines = mutableListOf<LogicalLine>()
    var wrapTruncated = false
    for (paragraph in paragraphs) {
      val paraLevel = BidiReorderer.resolveParagraphDirection(paragraph, defaultRtl)
      val wrapped =
        LineWrapper.wrapParagraph(
          UnicodeTextMeasurer.graphemes(paragraph),
          maxCols,
          options.overflow,
        )
      wrapTruncated = wrapTruncated || wrapped.isTruncated
      wrapped.lines.forEach { allLines.add(LogicalLine(it, paraLevel)) }
    }
    if (allLines.size <= options.maxLines) return WrappedLines(allLines, wrapTruncated)
    return truncateExcessLines(allLines, options.maxLines, maxCols, options.overflow)
  }

  private fun truncateExcessLines(
    allLines: List<LogicalLine>,
    maxLines: Int,
    maxCols: Int,
    overflow: Int,
  ): WrappedLines {
    if (overflow == CoreText.OVERFLOW_START_ELLIPSIS) {
      val tail = allLines.takeLast(maxLines).toMutableList()
      tail[0] =
        LogicalLine(
          LineWrapper.applyOverflow(tail[0].graphemes, maxCols, overflow),
          tail[0].paraLevel,
        )
      return WrappedLines(tail, isTruncated = true)
    }
    val kept = allLines.take(maxLines).toMutableList()
    if (overflow == CoreText.OVERFLOW_ELLIPSIS || overflow == CoreText.OVERFLOW_MIDDLE_ELLIPSIS) {
      val last = kept.last()
      kept[kept.lastIndex] =
        LogicalLine(
          LineWrapper.applyOverflow(last.graphemes, maxCols, overflow),
          last.paraLevel,
        )
    }
    return WrappedLines(kept, isTruncated = true)
  }

  private fun layoutSingleLine(
    paragraphs: List<String>,
    maxCols: Int,
    overflow: Int,
    defaultRtl: Boolean,
  ): WrappedLines {
    val hasMore = paragraphs.size > 1
    val target =
      if (hasMore && overflow == CoreText.OVERFLOW_START_ELLIPSIS) paragraphs.last()
      else paragraphs.first()
    val paraLevel = BidiReorderer.resolveParagraphDirection(target, defaultRtl)
    val clusters = UnicodeTextMeasurer.graphemes(target)
    if (maxCols == 0 && overflow != CoreText.OVERFLOW_VISIBLE) {
      return WrappedLines(
        lines = listOf(LogicalLine(emptyList(), paraLevel)),
        isTruncated = hasMore || clusters.any { it.displayWidth > 0 },
      )
    }
    val exceedsWidth = maxCols != Int.MAX_VALUE && clusters.sumOf { it.displayWidth } > maxCols
    if (!hasMore && !exceedsWidth) {
      return WrappedLines(listOf(LogicalLine(clusters, paraLevel)), isTruncated = false)
    }
    if (overflow == CoreText.OVERFLOW_VISIBLE) {
      return WrappedLines(listOf(LogicalLine(clusters, paraLevel)), isTruncated = hasMore)
    }
    val overflowed = LineWrapper.applyOverflow(clusters, maxCols, overflow)
    return WrappedLines(listOf(LogicalLine(overflowed, paraLevel)), isTruncated = true)
  }
}

private object BidiReorderer {
  fun resolveParagraphDirection(paragraph: String, defaultRtl: Boolean): Byte {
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

  fun reorderLineVisually(
    graphemes: List<GraphemeCluster>,
    paraLevel: Byte,
  ): List<GraphemeCluster> {
    if (graphemes.isEmpty()) return graphemes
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
      val fromIdx = lowerBound(startOffsets, run.start)
      val toIdx = lowerBound(startOffsets, run.limit)
      if (run.isOddRun) {
        for (i in toIdx - 1 downTo fromIdx) visual.add(mirrorCluster(graphemes[i]))
      } else {
        for (i in fromIdx until toIdx) visual.add(graphemes[i])
      }
    }
    return visual
  }

  private fun lowerBound(offsets: IntArray, target: Int): Int {
    var low = 0
    var high = offsets.size
    while (low < high) {
      val mid = (low + high) ushr 1
      if (offsets[mid] < target) low = mid + 1 else high = mid
    }
    return low
  }

  private fun mirrorCluster(cluster: GraphemeCluster): GraphemeCluster {
    if (cluster.text.isEmpty()) return cluster
    val baseCp = UCharacter.codePointAt(cluster.text, 0)
    if (!UCharacter.isMirrored(baseCp)) return cluster
    val mirrored = UCharacter.getMirror(baseCp)
    if (mirrored == baseCp) return cluster
    val baseLen = Character.charCount(baseCp)
    val mirroredBase = String(Character.toChars(mirrored))
    val mirroredText =
      if (baseLen == cluster.text.length) mirroredBase
      else mirroredBase + cluster.text.substring(baseLen)
    return cluster.copy(text = mirroredText)
  }
}
