package codes.ingram.rcli.ansi.text

import androidx.compose.remote.core.operations.layout.managers.CoreText
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.ibm.icu.lang.UCharacter
import com.ibm.icu.lang.UCharacterCategory
import com.ibm.icu.lang.UProperty
import com.ibm.icu.text.BreakIterator

/**
 * Thread-safe Unicode grapheme segmentation, terminal display width measurement, and complex text
 * layout backed by ICU4J.
 *
 * Allocates fresh [BreakIterator] and [com.ibm.icu.text.Bidi] instances per call because ICU4J
 * iterators are stateful and not thread-safe.
 */
object UnicodeTextMeasurer {
  private const val VARIATION_SELECTOR_TEXT = 0xFE0E
  private const val VARIATION_SELECTOR_EMOJI = 0xFE0F
  private const val COMBINING_ENCLOSING_KEYCAP = 0x20E3
  private const val ZERO_WIDTH_JOINER = 0x200D
  private const val REGIONAL_INDICATOR_START = 0x1F1E6
  private const val REGIONAL_INDICATOR_END = 0x1F1FF

  /** Segments [text] into extended Unicode grapheme clusters with terminal display widths. */
  fun graphemes(text: String): List<GraphemeCluster> {
    if (text.isEmpty()) return emptyList()
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val result = mutableListOf<GraphemeCluster>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
      val cluster = text.substring(start, end)
      result.add(GraphemeCluster(cluster, clusterDisplayWidth(cluster)))
      start = end
      end = iterator.next()
    }
    return result
  }

  /** Computes the total terminal display width in character cells for [text]. */
  fun displayWidth(text: String): Int =
    if (text.isEmpty()) 0 else graphemes(text).sumOf { it.displayWidth }

  /**
   * Safely slices [text] using RemoteCompose `PaintContext` semantics where `end < 0` or `end >
   * text.length` resolves to `text.length`, and `start` is clamped to `0..resolvedEnd`.
   */
  fun sliceText(text: String, start: Int, end: Int): String {
    val resolvedEnd = if (end < 0 || end > text.length) text.length else end
    return text.substring(start.coerceIn(0, resolvedEnd), resolvedEnd)
  }

  /**
   * Measures single-line text bounds into [outBounds] as `[left, top, right, bottom]` using
   * baseline-relative coordinates `[0, -cellPixelHeight, widthPx, 0]`.
   */
  fun measureBounds(
    text: String,
    start: Int = 0,
    end: Int = -1,
    metrics: TerminalMetrics,
    outBounds: FloatArray,
  ) {
    require(outBounds.size >= 4) { "outBounds must have length >= 4, was ${outBounds.size}" }
    val widthCells = displayWidth(sliceText(text, start, end))
    outBounds[0] = 0f
    outBounds[1] = -metrics.cellPixelHeight
    outBounds[2] = widthCells * metrics.cellPixelWidth
    outBounds[3] = 0f
  }

  /**
   * Performs multi-line terminal text layout with hard line breaks, word and grapheme-level
   * wrapping, overflow handling, ICU4J BiDi visual run reordering, and alignment.
   *
   * Invariant: `getVisibleLineCount()` is always `<= options.maxLines` when `options.maxLines >= 0`
   * and `0` when `options.maxLines <= 0`, ensuring `CoreText.textLayout` ellipsis retries
   * terminate.
   */
  fun layoutText(
    text: String,
    metrics: TerminalMetrics,
    options: TextLayoutOptions = TextLayoutOptions(),
    start: Int = 0,
    end: Int = -1,
    decoration: TextDecoration = TextDecoration.NONE,
    defaultRtl: Boolean = false,
  ): TerminalTextLayout =
    TextLayoutEngine.layout(
      sliced = sliceText(text, start, end),
      metrics = metrics,
      options = options,
      decoration = decoration,
      defaultRtl = defaultRtl,
    )

  private fun clusterDisplayWidth(cluster: String): Int {
    val codePoints = buildList {
      var offset = 0
      while (offset < cluster.length) {
        val cp = UCharacter.codePointAt(cluster, offset)
        add(cp)
        offset += Character.charCount(cp)
      }
    }
    val baseCp = codePoints.firstOrNull { !isZeroWidthCodePoint(it) }
    val isRegionalFlag =
      codePoints.count { it in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END } >= 2
    return when {
      baseCp == null -> 0
      VARIATION_SELECTOR_TEXT in codePoints -> 1
      COMBINING_ENCLOSING_KEYCAP in codePoints || isRegionalFlag -> 2
      isEmojiWideCluster(codePoints) || isWideEastAsian(baseCp) -> 2
      else -> 1
    }
  }

  private fun isEmojiWideCluster(codePoints: List<Int>): Boolean {
    if (codePoints.any { UCharacter.hasBinaryProperty(it, UProperty.EMOJI_PRESENTATION) }) {
      return true
    }
    val hasExtPict = codePoints.any {
      UCharacter.hasBinaryProperty(it, UProperty.EXTENDED_PICTOGRAPHIC)
    }
    val hasEmoji =
      hasExtPict || codePoints.any { UCharacter.hasBinaryProperty(it, UProperty.EMOJI) }
    val emojiSelectorWide = VARIATION_SELECTOR_EMOJI in codePoints && hasEmoji
    val zwjWide = ZERO_WIDTH_JOINER in codePoints && hasExtPict
    return emojiSelectorWide || zwjWide
  }

  private fun isWideEastAsian(codePoint: Int): Boolean {
    val eaw = UCharacter.getIntPropertyValue(codePoint, UProperty.EAST_ASIAN_WIDTH)
    return eaw == UCharacter.EastAsianWidth.WIDE || eaw == UCharacter.EastAsianWidth.FULLWIDTH
  }

  private fun isZeroWidthCodePoint(codePoint: Int): Boolean {
    val ignored =
      UCharacter.isISOControl(codePoint) ||
        UCharacter.hasBinaryProperty(codePoint, UProperty.DEFAULT_IGNORABLE_CODE_POINT) ||
        UCharacter.hasBinaryProperty(codePoint, UProperty.GRAPHEME_EXTEND)
    if (ignored) return true
    val type = UCharacter.getType(codePoint).toByte()
    return type == UCharacterCategory.NON_SPACING_MARK ||
      type == UCharacterCategory.ENCLOSING_MARK ||
      type == UCharacterCategory.FORMAT
  }
}

internal object LineWrapper {
  fun wrapParagraph(
    clusters: List<GraphemeCluster>,
    maxCols: Int,
    overflow: Int,
  ): Pair<List<List<GraphemeCluster>>, Boolean> {
    if (clusters.isEmpty() || maxCols == Int.MAX_VALUE) return listOf(clusters) to false
    if (maxCols == 0) {
      return if (overflow == CoreText.OVERFLOW_VISIBLE) listOf(clusters) to false
      else listOf(emptyList<GraphemeCluster>()) to clusters.any { it.displayWidth > 0 }
    }
    val accumulator = ParagraphAccumulator(maxCols, overflow)
    for ((tokenClusters, isSpace) in tokenizeByWhitespace(clusters)) {
      if (isSpace) accumulator.addSpace(tokenClusters) else accumulator.addWord(tokenClusters)
    }
    return accumulator.finish()
  }

  fun takePrefix(graphemes: List<GraphemeCluster>, maxCols: Int): List<GraphemeCluster> {
    if (maxCols <= 0) return emptyList()
    val result = mutableListOf<GraphemeCluster>()
    var width = 0
    for (grapheme in graphemes) {
      if (width + grapheme.displayWidth > maxCols) break
      result.add(grapheme)
      width += grapheme.displayWidth
    }
    return result
  }

  fun takeSuffix(
    graphemes: List<GraphemeCluster>,
    maxCols: Int,
    minIndex: Int = 0,
  ): List<GraphemeCluster> {
    if (maxCols <= 0) return emptyList()
    val reversed = mutableListOf<GraphemeCluster>()
    var width = 0
    for (index in graphemes.lastIndex downTo minIndex) {
      val grapheme = graphemes[index]
      if (width + grapheme.displayWidth > maxCols) break
      reversed.add(grapheme)
      width += grapheme.displayWidth
    }
    return reversed.asReversed()
  }

  fun ellipsizeMiddle(
    graphemes: List<GraphemeCluster>,
    maxCols: Int,
    ellipsis: GraphemeCluster,
  ): List<GraphemeCluster> {
    if (maxCols == Int.MAX_VALUE) {
      val mid = graphemes.size / 2
      return graphemes.take(mid) + ellipsis + graphemes.drop(mid)
    }
    val remaining = maxCols - 1
    val prefix = takePrefix(graphemes, (remaining + 1) / 2)
    val suffix = takeSuffix(graphemes, remaining - prefix.sumOf { it.displayWidth }, prefix.size)
    return prefix + ellipsis + suffix
  }

  private fun tokenizeByWhitespace(
    clusters: List<GraphemeCluster>,
  ): List<Pair<List<GraphemeCluster>, Boolean>> {
    val tokens = mutableListOf<Pair<List<GraphemeCluster>, Boolean>>()
    var current = mutableListOf<GraphemeCluster>()
    var currentIsSpace = isWhitespaceCluster(clusters.first())
    for (cluster in clusters) {
      val isSpace = isWhitespaceCluster(cluster)
      if (isSpace != currentIsSpace) {
        tokens.add(current to currentIsSpace)
        current = mutableListOf()
        currentIsSpace = isSpace
      }
      current.add(cluster)
    }
    if (current.isNotEmpty()) tokens.add(current to currentIsSpace)
    return tokens
  }

  private fun isWhitespaceCluster(cluster: GraphemeCluster): Boolean {
    var offset = 0
    while (offset < cluster.text.length) {
      val cp = UCharacter.codePointAt(cluster.text, offset)
      if (!Character.isWhitespace(cp)) return false
      offset += Character.charCount(cp)
    }
    return cluster.text.isNotEmpty()
  }

  private class ParagraphAccumulator(
    private val maxCols: Int,
    private val overflow: Int,
  ) {
    private val lines = mutableListOf<List<GraphemeCluster>>()
    private var line = mutableListOf<GraphemeCluster>()
    private var lineWidth = 0
    private var pendingSpace = mutableListOf<GraphemeCluster>()
    private var pendingWidth = 0
    private var truncated = false

    fun addSpace(clusters: List<GraphemeCluster>) {
      pendingSpace.addAll(clusters)
      pendingWidth += clusters.sumOf { it.displayWidth }
    }

    fun addWord(clusters: List<GraphemeCluster>) {
      val wordWidth = clusters.sumOf { it.displayWidth }
      if (lineWidth + pendingWidth + wordWidth <= maxCols) {
        line.addAll(pendingSpace)
        line.addAll(clusters)
        lineWidth += pendingWidth + wordWidth
        pendingSpace = mutableListOf()
        pendingWidth = 0
        return
      }
      flushCurrentLine()
      pendingSpace = mutableListOf()
      pendingWidth = 0
      if (wordWidth <= maxCols) {
        line.addAll(clusters)
        lineWidth = wordWidth
      } else {
        appendOversizedWord(clusters)
      }
    }

    fun finish(): Pair<List<List<GraphemeCluster>>, Boolean> {
      if (line.isNotEmpty()) {
        lines.add(line)
      } else if (pendingSpace.isNotEmpty() && lines.isEmpty()) {
        val kept =
          if (overflow == CoreText.OVERFLOW_VISIBLE) pendingSpace
          else takePrefix(pendingSpace, maxCols)
        truncated = truncated || kept.size < pendingSpace.size
        lines.add(kept)
      }
      return lines.ifEmpty { listOf(emptyList()) } to truncated
    }

    private fun appendOversizedWord(graphemes: List<GraphemeCluster>) {
      for (grapheme in graphemes) {
        if (grapheme.displayWidth > maxCols) {
          if (overflow == CoreText.OVERFLOW_VISIBLE) {
            flushCurrentLine()
            lines.add(listOf(grapheme))
          } else {
            truncated = true
          }
          continue
        }
        if (lineWidth + grapheme.displayWidth > maxCols) flushCurrentLine()
        line.add(grapheme)
        lineWidth += grapheme.displayWidth
      }
    }

    private fun flushCurrentLine() {
      if (line.isEmpty()) return
      lines.add(line)
      line = mutableListOf()
      lineWidth = 0
    }
  }
}
