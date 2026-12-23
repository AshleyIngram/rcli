package codes.ingram.rcli.ansi.text

import androidx.compose.remote.core.operations.layout.managers.CoreText
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalTextLayoutTest {
  private val metrics = TerminalMetrics(columns = 80, rows = 24)

  @Test
  fun graphemeCluster_outOfRangeWidth_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { GraphemeCluster("a", -1) }
    assertFailsWith<IllegalArgumentException> { GraphemeCluster("a", 3) }
  }

  @Test
  fun terminalTextLayout_invalidVisibleLineCount_throwsIllegalArgument() {
    val line = LaidOutLine(UnicodeTextMeasurer.graphemes("hi"), cellWidth = 2, xOffsetCells = 0)
    assertFailsWith<IllegalArgumentException> {
      TerminalTextLayout(
        lines = listOf(line),
        widthPx = 16f,
        lineHeightPx = 16f,
        visibleLineCount = 2,
        alignment = CoreText.TEXT_ALIGN_LEFT,
        isTruncated = false,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalTextLayout(
        lines = listOf(line),
        widthPx = Float.NaN,
        lineHeightPx = 16f,
        visibleLineCount = 1,
        alignment = CoreText.TEXT_ALIGN_LEFT,
        isTruncated = false,
      )
    }
  }

  @Test
  fun layoutText_hardNewlinesAndCrlf_splitsIntoSeparateLines() {
    val layout = UnicodeTextMeasurer.layoutText("alpha\r\nbeta\n\ngamma", metrics)
    assertThat(layout.lines.map { it.text }).containsExactly("alpha", "beta", "", "gamma").inOrder()
    assertThat(layout.width).isEqualTo(5 * 8f)
    assertThat(layout.height).isEqualTo(4 * 16f)
    assertThat(layout.visibleLineCount).isEqualTo(4)
    assertThat(layout.isTruncated).isFalse()
  }

  @Test
  fun layoutText_wordWrapAtWhitespace_breaksCleanlyWithoutTrailingSpace() {
    val wrapped =
      UnicodeTextMeasurer.layoutText(
        text = "Hello world foo",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 10 * 8f),
      )
    assertThat(wrapped.lines.map { it.text }).containsExactly("Hello", "world foo").inOrder()
    assertThat(wrapped.lines.map { it.cellWidth }).containsExactly(5, 9).inOrder()
    assertThat(wrapped.isTruncated).isFalse()

    // Negative control: when maxWidth fits full text, it stays on a single line.
    val unwrapped =
      UnicodeTextMeasurer.layoutText(
        text = "Hello world foo",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 15 * 8f),
      )
    assertThat(unwrapped.lines.map { it.text }).containsExactly("Hello world foo")
  }

  @Test
  fun layoutText_oversizedWordAndWideChars_wrapsAtGraphemeBoundaries() {
    val asciiWrap =
      UnicodeTextMeasurer.layoutText(
        text = "Hi supercalifragilistic",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 6 * 8f),
      )
    assertThat(asciiWrap.lines.map { it.text })
      .containsExactly("Hi", "superc", "alifra", "gilist", "ic")
      .inOrder()

    // Combining mark and CJK wide chars must never split mid-cluster or exceed 3 columns.
    val wideWrap =
      UnicodeTextMeasurer.layoutText(
        text = "e\u0301漢字テ",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 3 * 8f),
      )
    assertThat(wideWrap.lines.map { it.text }).containsExactly("e\u0301漢", "字", "テ").inOrder()
    assertThat(wideWrap.lines.all { it.cellWidth <= 3 }).isTrue()
  }

  @Test
  fun layoutText_singleLineClipAndVisible_truncatesOrOverflowsRespectively() {
    val clipped =
      UnicodeTextMeasurer.layoutText(
        text = "Hello World",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 7 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_CLIP,
          ),
      )
    assertThat(clipped.lines.map { it.text }).containsExactly("Hello W")
    assertThat(clipped.width).isEqualTo(7 * 8f)
    assertThat(clipped.isTruncated).isTrue()

    // Negative control: OVERFLOW_VISIBLE does not truncate horizontally.
    val visible =
      UnicodeTextMeasurer.layoutText(
        text = "Hello World",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 7 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_VISIBLE,
          ),
      )
    assertThat(visible.lines.map { it.text }).containsExactly("Hello World")
    assertThat(visible.width).isEqualTo(11 * 8f)
    assertThat(visible.isTruncated).isFalse()
  }

  @Test
  fun layoutText_singleLineEllipsisModes_fitsWithinMaxColumns() {
    val endEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "abcdefghi",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 6 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(endEllipsis.lines.map { it.text }).containsExactly("abcde\u2026")
    assertThat(endEllipsis.isTruncated).isTrue()

    val startEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "abcdefghi",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 6 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_START_ELLIPSIS,
          ),
      )
    assertThat(startEllipsis.lines.map { it.text }).containsExactly("\u2026efghi")
    assertThat(startEllipsis.isTruncated).isTrue()

    val middleEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "abcdefghi",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 6 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(middleEllipsis.lines.map { it.text }).containsExactly("abc\u2026hi")
    assertThat(middleEllipsis.isTruncated).isTrue()

    val cjkMiddle =
      UnicodeTextMeasurer.layoutText(
        text = "漢字テスト",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 5 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(cjkMiddle.lines.map { it.text }).containsExactly("漢\u2026ト")
    assertThat(cjkMiddle.lines.single().cellWidth).isEqualTo(5)

    // Negative control: fitting text is never ellipsized.
    val fits =
      UnicodeTextMeasurer.layoutText(
        text = "abcdef",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 6 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(fits.lines.map { it.text }).containsExactly("abcdef")
    assertThat(fits.isTruncated).isFalse()
  }

  @Test
  fun layoutText_narrowWidthWithWideChars_neverExceedsColumnBudget() {
    val oneColEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "漢字",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 1 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(oneColEllipsis.lines.map { it.text }).containsExactly("\u2026")
    assertThat(oneColEllipsis.lines.single().cellWidth).isEqualTo(1)

    val twoColEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "漢字",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 2 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(twoColEllipsis.lines.map { it.text }).containsExactly("\u2026")
    assertThat(twoColEllipsis.lines.single().cellWidth).isAtMost(2)

    val oneColClip =
      UnicodeTextMeasurer.layoutText(
        text = "漢字",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 1 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_CLIP,
          ),
      )
    assertThat(oneColClip.lines.single().graphemes).isEmpty()
    assertThat(oneColClip.isTruncated).isTrue()
  }

  @Test
  fun layoutText_multiLineOverflow_truncatesAtMaxLines() {
    val endEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "abcdefgh ijklmnop qrst",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 8 * 8f,
            maxLines = 2,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(endEllipsis.lines.map { it.text })
      .containsExactly("abcdefgh", "ijklmno\u2026")
      .inOrder()
    assertThat(endEllipsis.isTruncated).isTrue()

    val startEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "line1\nline2\nline3",
        metrics = metrics,
        options = TextLayoutOptions(maxLines = 2, overflow = CoreText.OVERFLOW_START_ELLIPSIS),
      )
    assertThat(startEllipsis.lines.map { it.text })
      .containsExactly("\u2026line2", "line3")
      .inOrder()
    assertThat(startEllipsis.isTruncated).isTrue()

    val clipped =
      UnicodeTextMeasurer.layoutText(
        text = "line1\nline2\nline3",
        metrics = metrics,
        options = TextLayoutOptions(maxLines = 2, overflow = CoreText.OVERFLOW_CLIP),
      )
    assertThat(clipped.lines.map { it.text }).containsExactly("line1", "line2").inOrder()
    assertThat(clipped.isTruncated).isTrue()
  }

  @Test
  fun layoutText_coreTextEllipsisRetryLoop_terminatesWithClampedVisibleLines() {
    val text = "line1\nline2\nline3\nline4\nline5"
    val testHeights = listOf(32f, 40f, 16f, 10f, 0f, -5f, Float.NaN, Float.POSITIVE_INFINITY)

    for (maxHeightPx in testHeights) {
      var currentMaxLines = 10
      var iterations = 0
      var lastLayout: TerminalTextLayout? = null
      // Mirrors CoreText.textLayout OVERFLOW_ELLIPSIS shrinking loop verbatim.
      while (currentMaxLines >= 1) {
        iterations++
        assertThat(iterations).isAtMost(12)
        val layout =
          UnicodeTextMeasurer.layoutText(
            text = text,
            metrics = metrics,
            options =
              TextLayoutOptions(
                maxWidthPx = 20 * 8f,
                maxHeightPx = maxHeightPx,
                maxLines = currentMaxLines,
                overflow = CoreText.OVERFLOW_ELLIPSIS,
              ),
          )
        lastLayout = layout
        assertThat(layout.visibleLineCount).isAtMost(currentMaxLines)
        if (layout.height <= maxHeightPx) break
        currentMaxLines =
          if (layout.visibleLineCount != currentMaxLines) {
            layout.visibleLineCount
          } else {
            currentMaxLines - 1
          }
      }
      assertThat(lastLayout).isNotNull()
      if (maxHeightPx == 32f) {
        assertThat(iterations).isEqualTo(2)
        assertThat(lastLayout!!.lines.map { it.text })
          .containsExactly("line1", "line2\u2026")
          .inOrder()
        assertThat(lastLayout.height).isEqualTo(32f)
      }
    }
  }

  @Test
  fun layoutText_degenerateDimensionsAndEmptyInputs_handlesSafely() {
    val zeroMaxLines =
      UnicodeTextMeasurer.layoutText(
        text = "Hello",
        metrics = metrics,
        options = TextLayoutOptions(maxLines = 0),
      )
    assertThat(zeroMaxLines.lines).isEmpty()
    assertThat(zeroMaxLines.visibleLineCount).isEqualTo(0)
    assertThat(zeroMaxLines.height).isEqualTo(0f)
    assertThat(zeroMaxLines.isTruncated).isTrue()

    val negativeMaxLines =
      UnicodeTextMeasurer.layoutText(
        text = "Hello",
        metrics = metrics,
        options = TextLayoutOptions(maxLines = -3),
      )
    assertThat(negativeMaxLines.visibleLineCount).isEqualTo(0)

    val emptyText = UnicodeTextMeasurer.layoutText("", metrics)
    assertThat(emptyText.lines).isEmpty()
    assertThat(emptyText.width).isEqualTo(0f)
    assertThat(emptyText.height).isEqualTo(0f)
    assertThat(emptyText.visibleLineCount).isEqualTo(0)
    assertThat(emptyText.isTruncated).isFalse()

    for (degenerateWidth in listOf(0f, -16f, Float.NaN, Float.NEGATIVE_INFINITY)) {
      val layout =
        UnicodeTextMeasurer.layoutText(
          text = "Hello",
          metrics = metrics,
          options =
            TextLayoutOptions(maxWidthPx = degenerateWidth, overflow = CoreText.OVERFLOW_CLIP),
        )
      assertThat(layout.width).isEqualTo(0f)
      assertThat(layout.isTruncated).isTrue()
    }

    for (unconstrainedWidth in listOf(Float.POSITIVE_INFINITY, Float.MAX_VALUE)) {
      val layout =
        UnicodeTextMeasurer.layoutText(
          text = "Hello World",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = unconstrainedWidth),
        )
      assertThat(layout.lines.map { it.text }).containsExactly("Hello World")
      assertThat(layout.isTruncated).isFalse()
    }
  }

  @Test
  fun layoutText_lineHeightMultiplierAndAdd_clampsToMinimumCellHeight() {
    val expanded =
      UnicodeTextMeasurer.layoutText(
        text = "a\nb",
        metrics = metrics,
        options = TextLayoutOptions(lineHeightMultiplier = 1.5f, lineHeightAdd = 4f),
      )
    assertThat(expanded.lineHeightPx).isEqualTo(28f)
    assertThat(expanded.height).isEqualTo(56f)

    // Negative control: sub-1x multiplier, zero, or NaN never shrink below cellPixelHeight.
    val subCell =
      UnicodeTextMeasurer.layoutText(
        text = "a",
        metrics = metrics,
        options = TextLayoutOptions(lineHeightMultiplier = 0.25f, lineHeightAdd = -8f),
      )
    assertThat(subCell.lineHeightPx).isEqualTo(16f)

    val nanLineHeight =
      UnicodeTextMeasurer.layoutText(
        text = "a",
        metrics = metrics,
        options = TextLayoutOptions(lineHeightMultiplier = Float.NaN, lineHeightAdd = Float.NaN),
      )
    assertThat(nanLineHeight.lineHeightPx).isEqualTo(16f)
  }

  @Test
  fun layoutText_rtlHebrewAndArabicWithCombiningMarks_reordersVisualRunsPreservingClusters() {
    val hebrew = "\u05E9\u05DC\u05D5\u05DD" // שלום
    val hebrewLayout = UnicodeTextMeasurer.layoutText(hebrew, metrics)
    assertThat(hebrewLayout.lines.single().text).isEqualTo("\u05DD\u05D5\u05DC\u05E9")

    // Hebrew with combining niqqud: base + mark stay together when reversed.
    val hebrewNiqqud = "\u05E9\u05B8\u05DC\u05D5\u05B9\u05DD"
    val niqqudLayout = UnicodeTextMeasurer.layoutText(hebrewNiqqud, metrics)
    assertThat(niqqudLayout.lines.single().graphemes.map { it.text })
      .containsExactly("\u05DD", "\u05D5\u05B9", "\u05DC", "\u05E9\u05B8")
      .inOrder()

    val arabic = "\u0645\u0631\u062D\u0628\u0627" // مرحبا
    val arabicLayout = UnicodeTextMeasurer.layoutText(arabic, metrics)
    assertThat(arabicLayout.lines.single().text).isEqualTo("\u0627\u0628\u062D\u0631\u0645")
  }

  @Test
  fun layoutText_mixedBidiAndDefaultRtl_reordersVisualRunsCorrectly() {
    // LTR paragraph with embedded Hebrew surrounded by Latin stays in L-R-L order.
    val ltrMixedWords = UnicodeTextMeasurer.layoutText("Hi \u05E9\u05DC\u05D5\u05DD bye", metrics)
    assertThat(ltrMixedWords.lines.single().text).isEqualTo("Hi \u05DD\u05D5\u05DC\u05E9 bye")

    // Per UAX #9 (N1/L2), European numbers after an R run inherit RTL nesting (level 2).
    val ltrMixedDigits = UnicodeTextMeasurer.layoutText("Hi \u05E9\u05DC\u05D5\u05DD 123", metrics)
    assertThat(ltrMixedDigits.lines.single().text).isEqualTo("Hi 123 \u05DD\u05D5\u05DC\u05E9")

    // RTL paragraph containing digits (digits stay LTR inside visual-left run).
    val rtlMixed = UnicodeTextMeasurer.layoutText("\u05E9\u05DC\u05D5\u05DD 123", metrics)
    assertThat(rtlMixed.lines.single().text).isEqualTo("123 \u05DD\u05D5\u05DC\u05E9")

    // Neutral-only text uses defaultRtl to select LEVEL_DEFAULT_RTL vs LEVEL_DEFAULT_LTR.
    val neutralRtl =
      UnicodeTextMeasurer.layoutText(
        text = "12\n123456",
        metrics = metrics,
        options = TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
        defaultRtl = true,
      )
    val neutralLtr =
      UnicodeTextMeasurer.layoutText(
        text = "12\n123456",
        metrics = metrics,
        options = TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
        defaultRtl = false,
      )
    assertThat(neutralRtl.lines.map { it.xOffsetCells }).containsExactly(4, 0).inOrder()
    assertThat(neutralLtr.lines.map { it.xOffsetCells }).containsExactly(0, 0).inOrder()
  }

  @Test
  fun layoutText_allAlignmentsLtrAndRtl_computesExpectedXOffsets() {
    val ltrText = "Hi\nHello World" // widths 2 and 11
    val left =
      UnicodeTextMeasurer.layoutText(
        ltrText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_LEFT),
      )
    val right =
      UnicodeTextMeasurer.layoutText(
        ltrText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_RIGHT),
      )
    val center =
      UnicodeTextMeasurer.layoutText(
        ltrText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_CENTER),
      )
    val justify =
      UnicodeTextMeasurer.layoutText(
        ltrText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_JUSTIFY),
      )
    val ltrStart =
      UnicodeTextMeasurer.layoutText(
        ltrText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
      )
    val ltrEnd =
      UnicodeTextMeasurer.layoutText(
        ltrText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_END),
      )

    assertThat(left.lines.map { it.xOffsetCells }).containsExactly(0, 0).inOrder()
    assertThat(right.lines.map { it.xOffsetCells }).containsExactly(9, 0).inOrder()
    assertThat(center.lines.map { it.xOffsetCells }).containsExactly(4, 0).inOrder()
    assertThat(justify.lines.map { it.xOffsetCells }).containsExactly(0, 0).inOrder()
    assertThat(ltrStart.lines.map { it.xOffsetCells }).containsExactly(0, 0).inOrder()
    assertThat(ltrEnd.lines.map { it.xOffsetCells }).containsExactly(9, 0).inOrder()

    // RTL paragraphs swap START and END alignment offsets.
    val rtlText = "\u05D0\u05D1\n\u05D0\u05D1\u05D2\u05D3\u05D4\u05D5" // widths 2 and 6
    val rtlStart =
      UnicodeTextMeasurer.layoutText(
        rtlText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
      )
    val rtlEnd =
      UnicodeTextMeasurer.layoutText(
        rtlText,
        metrics,
        TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_END),
      )
    assertThat(rtlStart.lines.map { it.xOffsetCells }).containsExactly(4, 0).inOrder()
    assertThat(rtlEnd.lines.map { it.xOffsetCells }).containsExactly(0, 0).inOrder()
  }

  @Test
  fun layoutText_slicedTextWithDecorations_preservesStyleAndBounds() {
    val layout =
      UnicodeTextMeasurer.layoutText(
        text = "prefix:hello:suffix",
        metrics = metrics,
        options = TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_CENTER),
        start = 7,
        end = 12,
        decoration = TextDecoration(useUnderline = true, strikethrough = true),
      )
    assertThat(layout.lines.map { it.text }).containsExactly("hello")
    assertThat(layout.useUnderline).isTrue()
    assertThat(layout.strikethrough).isTrue()
    assertThat(layout.alignment).isEqualTo(CoreText.TEXT_ALIGN_CENTER)
    assertThat(layout.isHyphenatedText).isFalse()
  }
}

class TerminalTextLayoutEdgeCaseTest {
  private val metrics = TerminalMetrics(columns = 80, rows = 24)

  @Test
  fun layoutText_rtlPairedDelimiters_mirrorsInOddRunsOnly() {
    assertThat(
        UnicodeTextMeasurer.layoutText("\u05E9\u05DC\u05D5\u05DD (123)", metrics)
          .lines
          .single()
          .text,
      )
      .isEqualTo("(123) \u05DD\u05D5\u05DC\u05E9")
    assertThat(
        UnicodeTextMeasurer.layoutText("(\u05E9\u05DC\u05D5\u05DD)", metrics).lines.single().text,
      )
      .isEqualTo("(\u05DD\u05D5\u05DC\u05E9)")
    assertThat(
        UnicodeTextMeasurer.layoutText("\u05E9\u05DC\u05D5\u05DD [abc]", metrics)
          .lines
          .single()
          .text,
      )
      .isEqualTo("[abc] \u05DD\u05D5\u05DC\u05E9")
    assertThat(
        UnicodeTextMeasurer.layoutText("\u05E9\u05DC\u05D5\u05DD {1}", metrics).lines.single().text,
      )
      .isEqualTo("{1} \u05DD\u05D5\u05DC\u05E9")
    assertThat(
        UnicodeTextMeasurer.layoutText("\u05E9\u05DC\u05D5\u05DD <1>", metrics).lines.single().text,
      )
      .isEqualTo("<1> \u05DD\u05D5\u05DC\u05E9")
    assertThat(
        UnicodeTextMeasurer.layoutText("(123)", metrics, defaultRtl = true).lines.single().text,
      )
      .isEqualTo("(123)")
    assertThat(UnicodeTextMeasurer.layoutText("(", metrics, defaultRtl = true).lines.single().text)
      .isEqualTo(")")

    // Combining mark attached to a mirrored delimiter is preserved alongside its display width.
    val marked =
      UnicodeTextMeasurer.layoutText("(\u0301\u05E9\u05DC\u05D5\u05DD)", metrics).lines.single()
    assertThat(marked.graphemes.last()).isEqualTo(GraphemeCluster(")\u0301", 1))

    // Negative control: LTR delimiters are never mirrored.
    assertThat(UnicodeTextMeasurer.layoutText("(Hello)", metrics).lines.single().text)
      .isEqualTo("(Hello)")
    assertThat(
        UnicodeTextMeasurer.layoutText("(123)", metrics, defaultRtl = false).lines.single().text,
      )
      .isEqualTo("(123)")
  }

  @Test
  fun layoutText_oneColumnWideCharsMultiLine_emitsCoalescedEllipsisPerLine() {
    val ellipsisOptions =
      TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS)

    val pureWide = UnicodeTextMeasurer.layoutText("漢字", metrics, ellipsisOptions)
    assertThat(pureWide.lines.map { it.text }).containsExactly("\u2026")
    assertThat(pureWide.isTruncated).isTrue()

    val trailingWide = UnicodeTextMeasurer.layoutText("a漢字", metrics, ellipsisOptions)
    assertThat(trailingWide.lines.map { it.text }).containsExactly("a", "\u2026").inOrder()
    assertThat(trailingWide.isTruncated).isTrue()

    val embeddedWide = UnicodeTextMeasurer.layoutText("a漢b", metrics, ellipsisOptions)
    assertThat(embeddedWide.lines.map { it.text }).containsExactly("a", "\u2026", "b").inOrder()
    assertThat(embeddedWide.isTruncated).isTrue()

    val multiPara = UnicodeTextMeasurer.layoutText("漢字\nab", metrics, ellipsisOptions)
    assertThat(multiPara.lines.map { it.text }).containsExactly("\u2026", "a", "b").inOrder()
    assertThat(multiPara.isTruncated).isTrue()

    val trailingEmptyPara = UnicodeTextMeasurer.layoutText("a\n漢\n", metrics, ellipsisOptions)
    assertThat(trailingEmptyPara.lines.map { it.text }).containsExactly("a", "\u2026", "").inOrder()
    assertThat(trailingEmptyPara.isTruncated).isTrue()

    // Negative control: OVERFLOW_CLIP does not emit ellipsis placeholders.
    val clipOptions =
      TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_CLIP)
    val clippedEmbedded = UnicodeTextMeasurer.layoutText("a漢b", metrics, clipOptions)
    assertThat(clippedEmbedded.lines.map { it.text }).containsExactly("a", "b").inOrder()
    assertThat(clippedEmbedded.isTruncated).isTrue()

    val clippedMulti = UnicodeTextMeasurer.layoutText("a\n漢\n", metrics, clipOptions)
    assertThat(clippedMulti.lines.map { it.text }).containsExactly("a", "", "").inOrder()
    assertThat(clippedMulti.isTruncated).isTrue()
  }

  @Test
  fun layoutText_whitespaceOnlyOverflowMultiLine_appliesEllipsisConsistently() {
    val multiLineEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "     ",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 24f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    val singleLineEllipsis =
      UnicodeTextMeasurer.layoutText(
        text = "     ",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 24f, maxLines = 1, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(multiLineEllipsis.lines.map { it.text }).containsExactly("  \u2026")
    assertThat(multiLineEllipsis.lines.map { it.text })
      .isEqualTo(singleLineEllipsis.lines.map { it.text })
    assertThat(multiLineEllipsis.isTruncated).isTrue()

    val wideSpaces =
      UnicodeTextMeasurer.layoutText(
        text = "\u3000\u3000",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 24f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(wideSpaces.lines.map { it.text }).containsExactly("\u3000\u2026")
    assertThat(wideSpaces.isTruncated).isTrue()

    // Negative controls: OVERFLOW_CLIP omits ellipsis; fitting whitespace is not truncated.
    val clipped =
      UnicodeTextMeasurer.layoutText(
        text = "     ",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 24f, maxLines = 5, overflow = CoreText.OVERFLOW_CLIP),
      )
    assertThat(clipped.lines.map { it.text }).containsExactly("   ")
    assertThat(clipped.isTruncated).isTrue()

    val fits =
      UnicodeTextMeasurer.layoutText(
        text = "   ",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 24f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(fits.lines.map { it.text }).containsExactly("   ")
    assertThat(fits.isTruncated).isFalse()
  }

  @Test
  fun layoutText_nonIntegerCellMetrics_avoidsFloat32FloorOffByOne() {
    val nonIntMetrics =
      TerminalMetrics.fromTerminalSize(
        columns = 120,
        rows = 24,
        pixelWidth = 1000,
        pixelHeight = 100,
      )
    val bounds = FloatArray(4)
    UnicodeTextMeasurer.measureBounds("Hello", metrics = nonIntMetrics, outBounds = bounds)

    val exactWidth =
      UnicodeTextMeasurer.layoutText(
        text = "Hello",
        metrics = nonIntMetrics,
        options =
          TextLayoutOptions(
            maxWidthPx = bounds[2],
            maxLines = 1,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(exactWidth.lines.map { it.text }).containsExactly("Hello")
    assertThat(exactWidth.isTruncated).isFalse()

    // Negative control: 1 ULP below measured width truncates.
    val oneUlpShortWidth =
      UnicodeTextMeasurer.layoutText(
        text = "Hello",
        metrics = nonIntMetrics,
        options =
          TextLayoutOptions(
            maxWidthPx = Math.nextDown(bounds[2]),
            maxLines = 1,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(oneUlpShortWidth.lines.map { it.text }).containsExactly("Hel\u2026")
    assertThat(oneUlpShortWidth.isTruncated).isTrue()

    val fiveLineHeightPx = 5 * nonIntMetrics.cellPixelHeight
    val exactHeight =
      UnicodeTextMeasurer.layoutText(
        text = "1\n2\n3\n4\n5",
        metrics = nonIntMetrics,
        options = TextLayoutOptions(maxHeightPx = fiveLineHeightPx, maxLines = 10),
      )
    assertThat(exactHeight.visibleLineCount).isEqualTo(5)

    // Negative control: 1 ULP below 5 line heights fits only 4 lines.
    val oneUlpShortHeight =
      UnicodeTextMeasurer.layoutText(
        text = "1\n2\n3\n4\n5",
        metrics = nonIntMetrics,
        options = TextLayoutOptions(maxHeightPx = Math.nextDown(fiveLineHeightPx), maxLines = 10),
      )
    assertThat(oneUlpShortHeight.visibleLineCount).isEqualTo(4)
  }

  @Test
  fun layoutText_extremeFiniteMetricsAndConstraints_saturatesWithoutOverflow() {
    val hugeLineHeight =
      UnicodeTextMeasurer.layoutText(
        text = "a\nb\nc",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxHeightPx = Float.MAX_VALUE * 0.6f,
            lineHeightAdd = Float.MAX_VALUE,
            maxLines = 10,
            overflow = CoreText.OVERFLOW_ELLIPSIS,
          ),
      )
    assertThat(hugeLineHeight.visibleLineCount).isEqualTo(0)
    assertThat(hugeLineHeight.height.isFinite()).isTrue()

    val hugeMetrics =
      TerminalMetrics(columns = 1, rows = 1, cellPixelWidth = 1e37f, cellPixelHeight = 1e37f)
    val wideLayout = UnicodeTextMeasurer.layoutText("a".repeat(100), hugeMetrics)
    assertThat(wideLayout.width).isEqualTo(Float.MAX_VALUE)
    val tallLayout = UnicodeTextMeasurer.layoutText("a\n".repeat(100), hugeMetrics)
    assertThat(tallLayout.height).isEqualTo(Float.MAX_VALUE)

    val bounds = FloatArray(4)
    UnicodeTextMeasurer.measureBounds("a".repeat(100), metrics = hugeMetrics, outBounds = bounds)
    assertThat(bounds[2]).isEqualTo(Float.MAX_VALUE)

    // Finite maxWidthPx smaller than cellPixelWidth resolves to 0 columns without overflow.
    val giantCellMetrics =
      TerminalMetrics(
        columns = 1,
        rows = 1,
        cellPixelWidth = Float.MAX_VALUE * 0.8f,
        cellPixelHeight = 16f,
      )
    val clipped =
      UnicodeTextMeasurer.layoutText(
        text = "ab",
        metrics = giantCellMetrics,
        options =
          TextLayoutOptions(
            maxWidthPx = Float.MAX_VALUE * 0.6f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_CLIP,
          ),
      )
    assertThat(clipped.lines.map { it.text }).containsExactly("")
    assertThat(clipped.width).isEqualTo(0f)
    assertThat(clipped.isTruncated).isTrue()
  }

  @Test
  fun layoutText_middleEllipsisWithDroppedLines_appendsTrailingEllipsis() {
    val singleLineDropped =
      UnicodeTextMeasurer.layoutText(
        text = "abcdef\nghi",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 10 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(singleLineDropped.lines.map { it.text }).containsExactly("abcdef\u2026")
    assertThat(singleLineDropped.isTruncated).isTrue()

    val exactFitDropped =
      UnicodeTextMeasurer.layoutText(
        text = "0123456789\nghi",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 10 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(exactFitDropped.lines.map { it.text }).containsExactly("012345678\u2026")
    assertThat(exactFitDropped.isTruncated).isTrue()

    val unconstrainedMulti =
      UnicodeTextMeasurer.layoutText(
        text = "first\nsecond\nthird",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = Float.POSITIVE_INFINITY,
            maxLines = 2,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(unconstrainedMulti.lines.map { it.text })
      .containsExactly("first", "second\u2026")
      .inOrder()
    assertThat(unconstrainedMulti.isTruncated).isTrue()

    val constrainedMulti =
      UnicodeTextMeasurer.layoutText(
        text = "first line\nsecond line\nthird line",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 10 * 8f,
            maxLines = 2,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(constrainedMulti.lines.map { it.text })
      .containsExactly("first line", "second\u2026")
      .inOrder()
    assertThat(constrainedMulti.isTruncated).isTrue()

    // Negative control: a single line exceeding maxCols still ellipsizes in the middle.
    val horizontalOverflow =
      UnicodeTextMeasurer.layoutText(
        text = "abcdefghijklm",
        metrics = metrics,
        options =
          TextLayoutOptions(
            maxWidthPx = 7 * 8f,
            maxLines = 1,
            overflow = CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
          ),
      )
    assertThat(horizontalOverflow.lines.map { it.text }).containsExactly("abc\u2026klm")
    assertThat(horizontalOverflow.isTruncated).isTrue()
  }

  @Test
  fun layoutText_fittingTrailingSpacesAndZeroCols_isConsistentAcrossMaxLines() {
    val multiLineTrailing =
      UnicodeTextMeasurer.layoutText(
        text = "hello   ",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 10 * 8f, maxLines = 10),
      )
    val singleLineTrailing =
      UnicodeTextMeasurer.layoutText(
        text = "hello   ",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 10 * 8f, maxLines = 1),
      )
    val unconstrainedTrailing = UnicodeTextMeasurer.layoutText("hello   ", metrics)
    assertThat(multiLineTrailing.lines.map { it.text }).containsExactly("hello   ")
    assertThat(multiLineTrailing.width).isEqualTo(singleLineTrailing.width)
    assertThat(multiLineTrailing.width).isEqualTo(unconstrainedTrailing.width)

    val paddedWord =
      UnicodeTextMeasurer.layoutText(
        text = "  a  ",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 10 * 8f, maxLines = 10),
      )
    assertThat(paddedWord.lines.map { it.text }).containsExactly("  a  ")

    // Negative control: trailing spaces that would overflow maxCols are not appended.
    val overflowingTrailing =
      UnicodeTextMeasurer.layoutText(
        text = "hello     ",
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 8 * 8f, maxLines = 10),
      )
    assertThat(overflowingTrailing.lines.map { it.text }).containsExactly("hello")
    assertThat(overflowingTrailing.lines.single().cellWidth).isAtMost(8)

    // Zero-width cluster at maxCols == 0 behaves identically for maxLines == 1 and maxLines == 2.
    val zeroColSingle =
      UnicodeTextMeasurer.layoutText(
        text = "\u0301",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 0f, maxLines = 1, overflow = CoreText.OVERFLOW_CLIP),
      )
    val zeroColMulti =
      UnicodeTextMeasurer.layoutText(
        text = "\u0301",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 0f, maxLines = 2, overflow = CoreText.OVERFLOW_CLIP),
      )
    assertThat(zeroColSingle.lines.single().graphemes).isEmpty()
    assertThat(zeroColMulti.lines.single().graphemes).isEmpty()
    assertThat(zeroColSingle.isTruncated).isFalse()
    assertThat(zeroColMulti.isTruncated).isFalse()

    // Negative control: OVERFLOW_VISIBLE at maxCols == 0 preserves the zero-width cluster.
    val zeroColVisibleSingle =
      UnicodeTextMeasurer.layoutText(
        text = "\u0301",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 0f, maxLines = 1, overflow = CoreText.OVERFLOW_VISIBLE),
      )
    val zeroColVisibleMulti =
      UnicodeTextMeasurer.layoutText(
        text = "\u0301",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 0f, maxLines = 2, overflow = CoreText.OVERFLOW_VISIBLE),
      )
    assertThat(zeroColVisibleSingle.lines.map { it.text }).containsExactly("\u0301")
    assertThat(zeroColVisibleMulti.lines.map { it.text }).containsExactly("\u0301")
  }

  @Test
  fun layoutText_unknownOverflowAtOneColumn_clipsWithoutEllipsis() {
    for (unknownOverflow in listOf(-1, 0, 6, 999)) {
      val ascii =
        UnicodeTextMeasurer.layoutText(
          text = "abcdef",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 8f, maxLines = 1, overflow = unknownOverflow),
        )
      assertThat(ascii.lines.map { it.text }).containsExactly("a")
      assertThat(ascii.isTruncated).isTrue()

      val spaces =
        UnicodeTextMeasurer.layoutText(
          text = "   ",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = unknownOverflow),
        )
      assertThat(spaces.lines.map { it.text }).containsExactly(" ")
      assertThat(spaces.isTruncated).isTrue()

      val wideSingle =
        UnicodeTextMeasurer.layoutText(
          text = "漢",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 8f, maxLines = 1, overflow = unknownOverflow),
        )
      assertThat(wideSingle.lines.map { it.text }).containsExactly("")
      assertThat(wideSingle.isTruncated).isTrue()

      val wideMulti =
        UnicodeTextMeasurer.layoutText(
          text = "漢",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = unknownOverflow),
        )
      assertThat(wideMulti.lines.map { it.text }).containsExactly("")
      assertThat(wideMulti.isTruncated).isTrue()
    }

    // Negative control: known ellipsis modes at maxCols == 1 still emit an ellipsis.
    for (ellipsisOverflow in
      listOf(
        CoreText.OVERFLOW_ELLIPSIS,
        CoreText.OVERFLOW_START_ELLIPSIS,
        CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
      )) {
      val ellipsized =
        UnicodeTextMeasurer.layoutText(
          text = "abcdef",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 8f, maxLines = 1, overflow = ellipsisOverflow),
        )
      assertThat(ellipsized.lines.map { it.text }).containsExactly("\u2026")
      assertThat(ellipsized.isTruncated).isTrue()
    }
  }

  @Test
  fun resolveLimits_atFloatExactIntBoundary_neverOvercountsBudget() {
    val boundary = 1 shl 24 // 16_777_216
    assertThat(TextLayoutEngine.resolveMaxColumns(boundary.toFloat(), 1f)).isEqualTo(boundary)
    assertThat(
        TextLayoutEngine.resolveVisibleLineCount(20_000_000, 20_000_000, boundary.toFloat(), 1f),
      )
      .isEqualTo(boundary)

    val nonIntMetrics =
      TerminalMetrics.fromTerminalSize(
        columns = 120,
        rows = 24,
        pixelWidth = 1000,
        pixelHeight = 100,
      )
    val widthBudget = saturatingMultiply(boundary, nonIntMetrics.cellPixelWidth)
    val resolvedCols = TextLayoutEngine.resolveMaxColumns(widthBudget, nonIntMetrics.cellPixelWidth)
    assertThat(resolvedCols).isEqualTo(boundary)
    assertThat(saturatingMultiply(resolvedCols, nonIntMetrics.cellPixelWidth)).isAtMost(widthBudget)

    val heightBudget = saturatingMultiply(boundary, nonIntMetrics.cellPixelHeight)
    val resolvedLines =
      TextLayoutEngine.resolveVisibleLineCount(
        lineCount = 20_000_000,
        maxLines = 20_000_000,
        maxHeightPx = heightBudget,
        lineHeightPx = nonIntMetrics.cellPixelHeight,
      )
    assertThat(resolvedLines).isEqualTo(boundary)
    assertThat(saturatingMultiply(resolvedLines, nonIntMetrics.cellPixelHeight))
      .isAtMost(heightBudget)

    // Negative controls below 2^24: exact fit succeeds while 1 ULP below shrinks by one.
    val fiveColWidth = saturatingMultiply(5, nonIntMetrics.cellPixelWidth)
    assertThat(TextLayoutEngine.resolveMaxColumns(fiveColWidth, nonIntMetrics.cellPixelWidth))
      .isEqualTo(5)
    assertThat(
        TextLayoutEngine.resolveMaxColumns(
          Math.nextDown(fiveColWidth),
          nonIntMetrics.cellPixelWidth,
        ),
      )
      .isEqualTo(4)
    assertThat(TextLayoutEngine.resolveMaxColumns((boundary - 1).toFloat(), 1f))
      .isEqualTo(boundary - 1)
  }
}

class TerminalTextLayoutZeroWidthTest {
  private val metrics = TerminalMetrics(columns = 80, rows = 24)

  @Test
  fun layoutText_zeroWidthAdjacentToWideCharAtOneColumn_avoidsPhantomLine() {
    val samples =
      listOf(
        "\u200E漢",
        "漢\u200E",
        "漢\u200E漢",
        "\u200B漢",
        "漢\u200B",
        "\u0301漢",
        "\u200E漢\u200E",
        "\u200E 漢",
      )
    for (sample in samples) {
      for (maxLines in listOf(1, 2, 5)) {
        val layout =
          UnicodeTextMeasurer.layoutText(
            text = sample,
            metrics = metrics,
            options =
              TextLayoutOptions(
                maxWidthPx = 8f,
                maxLines = maxLines,
                overflow = CoreText.OVERFLOW_ELLIPSIS,
              ),
          )
        assertThat(layout.lines.map { it.text }).containsExactly("\u2026")
        assertThat(layout.height).isEqualTo(16f)
        assertThat(layout.isTruncated).isTrue()
      }
    }

    val leadingNarrow =
      UnicodeTextMeasurer.layoutText(
        text = "a漢\u200E",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(leadingNarrow.lines.map { it.text }).containsExactly("a", "\u2026").inOrder()

    val trailingNarrow =
      UnicodeTextMeasurer.layoutText(
        text = "\u200E漢a",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(trailingNarrow.lines.map { it.text }).containsExactly("\u2026", "a").inOrder()

    // Negative controls: standalone zero-width cluster and explicit empty paragraphs are preserved.
    val standaloneMark =
      UnicodeTextMeasurer.layoutText(
        text = "\u0301",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 2, overflow = CoreText.OVERFLOW_CLIP),
      )
    assertThat(standaloneMark.lines.map { it.text }).containsExactly("\u0301")
    assertThat(standaloneMark.height).isEqualTo(16f)
    assertThat(standaloneMark.isTruncated).isFalse()

    val trailingEmptyPara =
      UnicodeTextMeasurer.layoutText(
        text = "a\n漢\n",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(trailingEmptyPara.lines.map { it.text }).containsExactly("a", "\u2026", "").inOrder()
  }

  @Test
  fun layoutText_spaceSeparatedZeroWidthAroundWideCharsAtOneCol_coalescesWithoutLeakingSpace() {
    val samples =
      listOf(
        "漢 \u200E",
        "漢 \u200F",
        "漢 \u200B",
        "漢 \u200E 漢",
        "漢  \u200E  漢",
        "漢  \u200F  漢",
        "漢  \u200B  漢",
        "漢\u3000\u200E\u3000漢",
      )
    val ellipsisModes =
      listOf(
        CoreText.OVERFLOW_ELLIPSIS,
        CoreText.OVERFLOW_START_ELLIPSIS,
        CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
      )
    for (sample in samples) {
      for (overflow in ellipsisModes) {
        for (maxLines in listOf(2, 5)) {
          val layout =
            UnicodeTextMeasurer.layoutText(
              text = sample,
              metrics = metrics,
              options =
                TextLayoutOptions(maxWidthPx = 8f, maxLines = maxLines, overflow = overflow),
            )
          assertThat(layout.lines.map { it.text }).containsExactly("\u2026")
          assertThat(layout.height).isEqualTo(16f)
          assertThat(layout.isTruncated).isTrue()
        }
      }
    }

    for (sample in listOf("漢 \u200E", "漢 ", "漢 \u200E 漢")) {
      val clipped =
        UnicodeTextMeasurer.layoutText(
          text = sample,
          metrics = metrics,
          options =
            TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_CLIP),
        )
      assertThat(clipped.lines.map { it.text }).containsExactly("")
      assertThat(clipped.isTruncated).isTrue()
    }

    // Negative control: positive-width content between dropped wide chars emits separate ellipses.
    val separatedByVisible =
      UnicodeTextMeasurer.layoutText(
        text = "漢 a 漢",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(separatedByVisible.lines.map { it.text })
      .containsExactly("\u2026", "a", "\u2026")
      .inOrder()
    assertThat(separatedByVisible.isTruncated).isTrue()
  }

  @Test
  fun layoutText_visibleOverflowWithZeroWidthAfterWideCharAtOneCol_preservesAllClusters() {
    val singleLineSamples =
      listOf("漢\u200E", "漢\u200F", "漢\u200B", "\u200E漢\u200E", "漢\u200B\u0301")
    for (sample in singleLineSamples) {
      for (maxLines in listOf(2, 5)) {
        val layout =
          UnicodeTextMeasurer.layoutText(
            text = sample,
            metrics = metrics,
            options =
              TextLayoutOptions(
                maxWidthPx = 8f,
                maxLines = maxLines,
                overflow = CoreText.OVERFLOW_VISIBLE,
              ),
          )
        assertThat(layout.lines.map { it.text }).containsExactly(sample)
        assertThat(layout.lines.single().cellWidth).isEqualTo(2)
        assertThat(layout.isTruncated).isFalse()
      }
    }

    val leadingNarrow =
      UnicodeTextMeasurer.layoutText(
        text = "a漢\u200E",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_VISIBLE),
      )
    assertThat(leadingNarrow.lines.map { it.text }).containsExactly("a", "漢\u200E").inOrder()
    assertThat(leadingNarrow.isTruncated).isFalse()

    val spaceSeparated =
      UnicodeTextMeasurer.layoutText(
        text = "漢 \u200E",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_VISIBLE),
      )
    assertThat(spaceSeparated.lines.map { it.text }).containsExactly("漢", "\u200E").inOrder()
    assertThat(spaceSeparated.isTruncated).isFalse()

    // Negative control: OVERFLOW_ELLIPSIS still replaces unrenderable wide char with ellipsis.
    val ellipsized =
      UnicodeTextMeasurer.layoutText(
        text = "漢\u200E",
        metrics = metrics,
        options =
          TextLayoutOptions(maxWidthPx = 8f, maxLines = 5, overflow = CoreText.OVERFLOW_ELLIPSIS),
      )
    assertThat(ellipsized.lines.map { it.text }).containsExactly("\u2026")
    assertThat(ellipsized.isTruncated).isTrue()
  }

  @Test
  fun layoutText_standaloneZeroWidthTokensDuringNormalWrap_preservesAcrossAllOverflowModes() {
    val allModes =
      listOf(
        CoreText.OVERFLOW_VISIBLE,
        CoreText.OVERFLOW_CLIP,
        CoreText.OVERFLOW_ELLIPSIS,
        CoreText.OVERFLOW_START_ELLIPSIS,
        CoreText.OVERFLOW_MIDDLE_ELLIPSIS,
      )
    val twoColCases =
      listOf(
        "\u0301 ab" to listOf("\u0301", "ab"),
        "\u200E ab" to listOf("\u200E", "ab"),
        "ab \u200E" to listOf("ab", "\u200E"),
        "ab \u200B\u0301 cd" to listOf("ab", "\u200B\u0301", "cd"),
        "\u0301 漢" to listOf("\u0301", "漢"),
        "漢 \u200E" to listOf("漢", "\u200E"),
      )
    for (overflow in allModes) {
      for ((input, expectedLines) in twoColCases) {
        val layout =
          UnicodeTextMeasurer.layoutText(
            text = input,
            metrics = metrics,
            options = TextLayoutOptions(maxWidthPx = 16f, maxLines = 5, overflow = overflow),
          )
        assertThat(layout.lines.map { it.text }).containsExactlyElementsIn(expectedLines).inOrder()
        assertThat(layout.isTruncated).isFalse()
      }

      val threeColWrap =
        UnicodeTextMeasurer.layoutText(
          text = "abc \u200E",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 24f, maxLines = 5, overflow = overflow),
        )
      assertThat(threeColWrap.lines.map { it.text }).containsExactly("abc", "\u200E").inOrder()
      assertThat(threeColWrap.isTruncated).isFalse()

      // Negative control: when the token + space + word fit on one line, no wrap occurs.
      val fitsSingleLine =
        UnicodeTextMeasurer.layoutText(
          text = "\u0301 ab",
          metrics = metrics,
          options = TextLayoutOptions(maxWidthPx = 24f, maxLines = 5, overflow = overflow),
        )
      assertThat(fitsSingleLine.lines.map { it.text }).containsExactly("\u0301 ab")
      assertThat(fitsSingleLine.isTruncated).isFalse()
    }
  }
}
