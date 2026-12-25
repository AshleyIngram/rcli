package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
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
        "1\uFE0E\u20E3" to 16f,
        "漢\uFE0E" to 16f,
        "🇺🇸" to 16f,
        "🇺🇸\uFE0E" to 16f,
        "©\uFE0F" to 16f,
        "®\uFE0F" to 16f,
        "©" to 8f,
        "®" to 8f,
        "©\uFE0E" to 8f,
        "❤\u200D❤" to 16f,
        "😀\u200D\u200D😀" to 32f,
        "漢\u200D漢" to 32f,
        "\uD800" to 8f,
      )
    val context = ReferenceHeadlessRemoteContext()
    val fixed = FixedCellReferencePaintContext(context, metrics)
    val standard = createStandardPaintContext(context)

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
  fun layoutComplexText_emptyOrNonPositiveMaxLinesAndSubCellWidth_matchesStandardPaintContext() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "hello world")
    context.loadText(2, "")
    context.loadText(3, "a\nb\nc")
    val fixed = FixedCellReferencePaintContext(context, metrics)
    val standard = createStandardPaintContext(context)

    assertThat(layout(fixed, textId = 999, maxLines = 3, maxWidth = 80f)).isNull()

    val zeroCases =
      listOf(
        layout(fixed, textId = 2, maxLines = 3, maxWidth = 80f),
        layout(fixed, textId = 1, maxLines = 0, maxWidth = 80f),
        layout(fixed, textId = 1, maxLines = -2, maxWidth = 80f),
      )
    for (result in zeroCases) {
      val computed = checkNotNull(result)
      assertThat(computed.width).isEqualTo(0f)
      assertThat(computed.height).isEqualTo(0f)
      assertThat(computed.visibleLineCount).isEqualTo(0)
    }

    val subCellWidths = listOf(0f, -0f, -10f, Float.NaN, Float.NEGATIVE_INFINITY, 3.99f, 4f, 7.99f)
    for (width in subCellWidths) {
      for (overflow in listOf(CoreText.OVERFLOW_CLIP, CoreText.OVERFLOW_ELLIPSIS)) {
        val fRes = checkNotNull(layout(fixed, textId = 1, maxLines = 3, maxWidth = width, overflow))
        val sRes =
          checkNotNull(layout(standard, textId = 1, maxLines = 3, maxWidth = width, overflow))
        assertLayoutMatches(fRes, sRes, expectedWidth = 0f, expectedHeight = 16f, expectedVis = 1)
      }
      val fVis =
        checkNotNull(
          layout(fixed, textId = 1, maxLines = 3, maxWidth = width, CoreText.OVERFLOW_VISIBLE),
        )
      val sVis =
        checkNotNull(
          layout(standard, textId = 1, maxLines = 3, maxWidth = width, CoreText.OVERFLOW_VISIBLE),
        )
      assertLayoutMatches(fVis, sVis, expectedWidth = 88f, expectedHeight = 16f, expectedVis = 1)
    }

    // Multi-paragraph text at sub-cell width produces 1 empty line per paragraph clamped to
    // maxLines.
    val fMulti =
      checkNotNull(layout(fixed, textId = 3, maxLines = 2, maxWidth = 4f, CoreText.OVERFLOW_CLIP))
    val sMulti =
      checkNotNull(
        layout(standard, textId = 3, maxLines = 2, maxWidth = 4f, CoreText.OVERFLOW_CLIP),
      )
    assertLayoutMatches(fMulti, sMulti, expectedWidth = 0f, expectedHeight = 32f, expectedVis = 2)
  }

  @Test
  fun layoutComplexText_crlfAndLoneCarriageReturn_normalizesOnlyCrlfMatchingStandard() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "ab\r\ncd\ref")
    context.loadText(2, "ab\rcd")
    val fixed = FixedCellReferencePaintContext(context, metrics)
    val standard = createStandardPaintContext(context)

    val fMixed =
      checkNotNull(layout(fixed, textId = 1, maxLines = 10, maxWidth = Float.POSITIVE_INFINITY))
    val sMixed =
      checkNotNull(layout(standard, textId = 1, maxLines = 10, maxWidth = Float.POSITIVE_INFINITY))
    assertLayoutMatches(fMixed, sMixed, expectedWidth = 32f, expectedHeight = 32f, expectedVis = 2)

    val fLoneCr =
      checkNotNull(layout(fixed, textId = 2, maxLines = 10, maxWidth = Float.POSITIVE_INFINITY))
    val sLoneCr =
      checkNotNull(layout(standard, textId = 2, maxLines = 10, maxWidth = Float.POSITIVE_INFINITY))
    assertLayoutMatches(
      fLoneCr,
      sLoneCr,
      expectedWidth = 32f,
      expectedHeight = 16f,
      expectedVis = 1,
    )
  }

  @Test
  fun layoutComplexText_lineHeightMultiplierAddAndMaxHeight_matchesStandardPaintContext() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "a\nb\nc")
    val fixed = FixedCellReferencePaintContext(context, metrics)
    val standard = createStandardPaintContext(context)

    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(textId = 1, maxLines = 10, maxWidth = 80f, lineHeightMultiplier = 2f),
      expectedWidth = 8f,
      expectedHeight = 96f,
      expectedVis = 3,
    )
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(textId = 1, maxLines = 10, maxWidth = 80f, lineHeightAdd = 8f, maxHeight = 50f),
      expectedWidth = 8f,
      expectedHeight = 72f,
      expectedVis = 2,
    )
    // Sub-line maxHeight reports visibleLineCount=0 while retaining full laid-out height.
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(textId = 1, maxLines = 10, maxWidth = 80f, maxHeight = 8f),
      expectedWidth = 8f,
      expectedHeight = 48f,
      expectedVis = 0,
    )
    // Non-positive multiplier / negative add clamp cleanly to base cellPixelHeight.
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(
        textId = 1,
        maxLines = 10,
        maxWidth = 80f,
        lineHeightMultiplier = -2f,
        lineHeightAdd = -50f,
      ),
      expectedWidth = 8f,
      expectedHeight = 48f,
      expectedVis = 3,
    )
  }

  @Test
  fun layoutComplexText_multilineAndOneColOverflowVariants_matchesStandardPaintContext() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(1, "a\nb\nc")
    context.loadText(2, "aaaa\nbb\nc")
    context.loadText(3, "漢字a")
    context.loadText(4, "漢a漢")
    context.loadText(5, "漢字")
    context.loadText(6, "a漢字b")
    context.loadText(7, "     ")
    val fixed = FixedCellReferencePaintContext(context, metrics)
    val standard = createStandardPaintContext(context)

    // Multi-line OVERFLOW_ELLIPSIS 3->2 appends ellipsis to line 2 ("b…" = 16px).
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(1, 2, 80f, CoreText.OVERFLOW_ELLIPSIS),
      16f,
      32f,
      2,
    )
    // Multi-line OVERFLOW_START_ELLIPSIS 3->2 keeps last 2 lines ("…bb" = 24px).
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(2, 2, 80f, CoreText.OVERFLOW_START_ELLIPSIS),
      24f,
      32f,
      2,
    )
    // Single-line START_ELLIPSIS on "漢字a" in 4 cols -> "…字a" (32px).
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(3, 1, 32f, CoreText.OVERFLOW_START_ELLIPSIS),
      32f,
      16f,
      1,
    )
    // Single-line MIDDLE_ELLIPSIS on "漢a漢" in 4 cols -> "漢…" (24px).
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(4, 1, 32f, CoreText.OVERFLOW_MIDDLE_ELLIPSIS),
      24f,
      16f,
      1,
    )
    // maxCols == 1 wide CJK under OVERFLOW_VISIBLE preserves full wide cluster widths.
    assertPairMatches(fixed, standard, LayoutSpec(5, 5, 8f, CoreText.OVERFLOW_VISIBLE), 16f, 32f, 2)
    // maxCols == 1 mixed CJK under OVERFLOW_ELLIPSIS emits 1-col ellipsis line ("a", "…", "b").
    assertPairMatches(fixed, standard, LayoutSpec(6, 5, 8f, CoreText.OVERFLOW_ELLIPSIS), 8f, 48f, 3)
    // Spaces-only OVERFLOW_VISIBLE preserves full width (40px); CLIP truncates to 3 cols (24px).
    assertPairMatches(
      fixed,
      standard,
      LayoutSpec(7, 5, 24f, CoreText.OVERFLOW_VISIBLE),
      40f,
      16f,
      1,
    )
    assertPairMatches(fixed, standard, LayoutSpec(7, 5, 24f, CoreText.OVERFLOW_CLIP), 24f, 16f, 1)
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

  private data class LayoutSpec(
    val textId: Int,
    val maxLines: Int,
    val maxWidth: Float,
    val overflow: Int = CoreText.OVERFLOW_CLIP,
    val maxHeight: Float = Float.POSITIVE_INFINITY,
    val lineHeightAdd: Float = 0f,
    val lineHeightMultiplier: Float = 1f,
  )

  private fun createStandardPaintContext(context: ReferenceHeadlessRemoteContext): PaintContext =
    StandardTerminalProfile()
      .createPaintContext(context, metrics, MutableTerminalSurface(metrics.columns, metrics.rows))

  private fun assertPairMatches(
    fixed: PaintContext,
    standard: PaintContext,
    spec: LayoutSpec,
    expectedWidth: Float,
    expectedHeight: Float,
    expectedVis: Int,
  ) {
    assertLayoutMatches(
      checkNotNull(layout(fixed, spec)),
      checkNotNull(layout(standard, spec)),
      expectedWidth,
      expectedHeight,
      expectedVis,
    )
  }

  private fun assertLayoutMatches(
    fixed: RcPlatformServices.ComputedTextLayout,
    standard: RcPlatformServices.ComputedTextLayout,
    expectedWidth: Float,
    expectedHeight: Float,
    expectedVis: Int,
  ) {
    assertThat(fixed.width).isEqualTo(expectedWidth)
    assertThat(fixed.height).isEqualTo(expectedHeight)
    assertThat(fixed.visibleLineCount).isEqualTo(expectedVis)
    assertThat(fixed.width).isEqualTo(standard.width)
    assertThat(fixed.height).isEqualTo(standard.height)
    assertThat(fixed.visibleLineCount).isEqualTo(standard.visibleLineCount)
  }

  private fun layout(
    paintContext: PaintContext,
    textId: Int,
    maxLines: Int,
    maxWidth: Float,
    overflow: Int = CoreText.OVERFLOW_CLIP,
  ) = layout(paintContext, LayoutSpec(textId, maxLines, maxWidth, overflow))

  private fun layout(paintContext: PaintContext, spec: LayoutSpec) =
    paintContext.layoutComplexText(
      spec.textId,
      0,
      -1,
      CoreText.TEXT_ALIGN_START,
      spec.overflow,
      spec.maxLines,
      spec.maxWidth,
      spec.maxHeight,
      0f,
      spec.lineHeightAdd,
      spec.lineHeightMultiplier,
      0,
      0,
      0,
      false,
      false,
      0,
    )
}
