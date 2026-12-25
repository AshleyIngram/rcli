package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.operations.layout.managers.CoreText
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.surface.MutableTerminalSurface
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class FixedCellReferencePaintContextTest {
  private val metrics = TerminalMetrics(columns = 40, rows = 20)

  @Test
  fun getTextBounds_endSentinelAndBoundarySlices_matchesCellWidthAndBaseline() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "abcdef")
    context.loadText(2, "")
    val paintContext = FixedCellReferencePaintContext(context, metrics)

    val full = FloatArray(4)
    paintContext.getTextBounds(1, 0, -1, 0, full)
    assertThat(full).usingExactEquality().containsExactly(0f, -16f, 48f, 0f).inOrder()

    val clampedEnd = FloatArray(4)
    paintContext.getTextBounds(1, 2, 99, 0, clampedEnd)
    assertThat(clampedEnd).usingExactEquality().containsExactly(0f, -16f, 32f, 0f).inOrder()

    val invertedRange = FloatArray(4) { 7f }
    paintContext.getTextBounds(1, 5, 2, 0, invertedRange)
    assertThat(invertedRange).usingExactEquality().containsExactly(0f, 0f, 0f, 0f).inOrder()

    val emptyText = FloatArray(4) { 9f }
    paintContext.getTextBounds(2, 0, -1, 0, emptyText)
    assertThat(emptyText).usingExactEquality().containsExactly(0f, 0f, 0f, 0f).inOrder()

    val missingText = FloatArray(4) { 5f }
    paintContext.getTextBounds(999, 0, -1, 0, missingText)
    assertThat(missingText).usingExactEquality().containsExactly(0f, 0f, 0f, 0f).inOrder()

    val shortArray = floatArrayOf(1f, 2f, 3f)
    paintContext.getTextBounds(1, 0, -1, 0, shortArray)
    assertThat(shortArray).usingExactEquality().containsExactly(1f, 2f, 3f).inOrder()
  }

  @Test
  fun getTextBounds_unicodeCjkCombiningEmojiAndSurrogates_matchesStandardPaintContext() {
    val samples =
      listOf(
        "漢字" to 32f,
        "漢字テスト" to 80f,
        "e\u0301" to 8f,
        "e\u0301e\u0301e\u0301" to 24f,
        "😀" to 16f,
        "👨‍👩‍👧‍👦" to 16f,
        "a\u200Bb" to 16f,
        "a\u200Db" to 16f,
        "👍🏽" to 16f,
        "👩‍❤️‍👨" to 16f,
        "❤\uFE0F" to 16f,
        "❤\uFE0E" to 8f,
        "1\uFE0F\u20E3" to 16f,
        "🇺🇸" to 16f,
        "\uD800" to 8f,
      )
    val context = ReferenceHeadlessRemoteContext()
    val fixed = FixedCellReferencePaintContext(context, metrics)
    val standard =
      StandardTerminalProfile()
        .createPaintContext(context, metrics, MutableTerminalSurface(metrics.columns, metrics.rows))

    samples.forEachIndexed { index, (sample, expectedWidthPx) ->
      val textId = 10 + index
      context.loadText(textId, sample)
      val fixedBounds = FloatArray(4)
      val standardBounds = FloatArray(4)
      fixed.getTextBounds(textId, 0, -1, 0, fixedBounds)
      standard.getTextBounds(textId, 0, -1, 0, standardBounds)

      assertThat(fixedBounds[2]).isEqualTo(expectedWidthPx)
      assertThat(fixedBounds)
        .usingExactEquality()
        .containsExactlyElementsIn(standardBounds.toList())
    }
  }

  @Test
  fun layoutComplexText_nonPositiveOrInvalidConstraints_returnsZeroLayoutAndNullForMissingText() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "hello world")
    context.loadText(2, "")
    val paintContext = FixedCellReferencePaintContext(context, metrics)

    assertThat(layout(paintContext, textId = 999, maxLines = 3, maxWidth = 80f)).isNull()

    val zeroCases =
      listOf(
        layout(paintContext, textId = 2, maxLines = 3, maxWidth = 80f),
        layout(paintContext, textId = 1, maxLines = 0, maxWidth = 80f),
        layout(paintContext, textId = 1, maxLines = -2, maxWidth = 80f),
        layout(paintContext, textId = 1, maxLines = 3, maxWidth = 0f),
        layout(paintContext, textId = 1, maxLines = 3, maxWidth = -10f),
        layout(paintContext, textId = 1, maxLines = 3, maxWidth = Float.NaN),
        layout(paintContext, textId = 1, maxLines = 3, maxWidth = Float.NEGATIVE_INFINITY),
        layout(paintContext, textId = 1, maxLines = 3, maxWidth = 4f),
      )

    for (result in zeroCases) {
      val computed = checkNotNull(result)
      assertThat(computed.width).isEqualTo(0f)
      assertThat(computed.height).isEqualTo(0f)
      assertThat(computed.visibleLineCount).isEqualTo(0)
    }
  }

  @Test
  fun layoutComplexText_crlfAndLoneCarriageReturn_normalizesLineBreaksWithoutExtraWidth() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "ab\r\ncd\ref")
    val paintContext = FixedCellReferencePaintContext(context, metrics)

    val computed =
      checkNotNull(
        layout(paintContext, textId = 1, maxLines = 10, maxWidth = Float.POSITIVE_INFINITY),
      )

    assertThat(computed.visibleLineCount).isEqualTo(3)
    assertThat(computed.width).isEqualTo(16f)
    assertThat(computed.height).isEqualTo(48f)
  }

  @Test
  fun layoutComplexText_wordWrapAndMaxLinesClamp_wrapsAtWordBoundariesAndClampsVisibleLines() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "abcd efgh ijkl")
    context.loadText(2, "漢字漢字漢字")
    val paintContext = FixedCellReferencePaintContext(context, metrics)

    // 7 cells (56px): word-wraps to 3 lines ("abcd", "efgh", "ijkl"), each 4 cells (32px).
    val wrapped = checkNotNull(layout(paintContext, textId = 1, maxLines = 10, maxWidth = 56f))
    assertThat(wrapped.visibleLineCount).isEqualTo(3)
    assertThat(wrapped.width).isEqualTo(32f)
    assertThat(wrapped.height).isEqualTo(48f)

    // maxLines = 2 clamps visibleLineCount <= maxLines.
    val clamped = checkNotNull(layout(paintContext, textId = 1, maxLines = 2, maxWidth = 56f))
    assertThat(clamped.visibleLineCount).isEqualTo(2)
    assertThat(clamped.height).isEqualTo(32f)

    // Unconstrained (+Infinity) stays single line (14 cells = 112px).
    val unconstrained =
      checkNotNull(
        layout(paintContext, textId = 1, maxLines = 10, maxWidth = Float.POSITIVE_INFINITY),
      )
    assertThat(unconstrained.visibleLineCount).isEqualTo(1)
    assertThat(unconstrained.width).isEqualTo(112f)
    assertThat(unconstrained.height).isEqualTo(16f)

    // Overlong CJK word (12 cells) in 5 cells (40px) wraps at 2-cell grapheme boundaries: 4+4+4.
    val cjkWrapped = checkNotNull(layout(paintContext, textId = 2, maxLines = 10, maxWidth = 40f))
    assertThat(cjkWrapped.visibleLineCount).isEqualTo(3)
    assertThat(cjkWrapped.width).isEqualTo(32f)
    assertThat(cjkWrapped.height).isEqualTo(48f)

    // Single-line ellipsis on "abcd efgh ijkl" in 7 cols fills 7 cells (56px).
    val singleEllipsis =
      checkNotNull(
        layout(
          paintContext,
          textId = 1,
          maxLines = 1,
          maxWidth = 56f,
          overflow = CoreText.OVERFLOW_ELLIPSIS,
        ),
      )
    assertThat(singleEllipsis.visibleLineCount).isEqualTo(1)
    assertThat(singleEllipsis.width).isEqualTo(56f)
    assertThat(singleEllipsis.height).isEqualTo(16f)
  }

  private fun layout(
    paintContext: FixedCellReferencePaintContext,
    textId: Int,
    maxLines: Int,
    maxWidth: Float,
    overflow: Int = CoreText.OVERFLOW_CLIP,
  ) =
    paintContext.layoutComplexText(
      textId = textId,
      start = 0,
      end = -1,
      alignment = CoreText.TEXT_ALIGN_START,
      overflow = overflow,
      maxLines = maxLines,
      maxWidth = maxWidth,
      maxHeight = Float.POSITIVE_INFINITY,
      letterSpacing = 0f,
      lineHeightAdd = 0f,
      lineHeightMultiplier = 1f,
      lineBreakStrategy = 0,
      hyphenationFrequency = 0,
      justificationMode = 0,
      useUnderline = false,
      strikethrough = false,
      flags = 0,
    )
}
