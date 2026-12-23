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
