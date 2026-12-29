package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.conformance.corpus.CanvasAndThemeFixtures
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import codes.ingram.rcli.conformance.tier1.TestNoOpPaintContext
import codes.ingram.rcli.core.paint.Matrix2D
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import org.junit.jupiter.api.Test

class SkikoReferencePaintContextTest {
  @Test
  fun getTextBounds_nonEmptyText_returnsNonZeroBaselineRelativeBounds() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    context.loadText(TEXT_ID_HELLO, "Hello")
    context.loadText(TEXT_ID_DOUBLE, "HelloWorld")

    val shortBounds = FloatArray(4)
    val repeatBounds = FloatArray(4)
    val doubleBounds = FloatArray(4)

    paintContext.getTextBounds(TEXT_ID_HELLO, 0, 5, 0, shortBounds)
    paintContext.getTextBounds(TEXT_ID_HELLO, 0, 5, 0, repeatBounds)
    paintContext.getTextBounds(TEXT_ID_DOUBLE, 0, 10, 0, doubleBounds)

    assertThat(shortBounds[0]).isEqualTo(0f)
    assertThat(shortBounds[1]).isLessThan(0f)
    assertThat(shortBounds[2]).isGreaterThan(0f)
    assertThat(shortBounds[3]).isGreaterThan(0f)
    assertThat(shortBounds[3] - shortBounds[1]).isGreaterThan(0f)
    assertThat(repeatBounds).isEqualTo(shortBounds)
    assertThat(doubleBounds[2]).isWithin(0.01f).of(shortBounds[2] * 2f)
  }

  @Test
  fun coreTextLayout_skikoReferenceVsZeroBoundsTrap_measuresNonZeroComponentBounds() {
    val docBytes = buildWrapContentTextDocument("RemoteCompose")

    val skikoDoc = measureAndPaint(docBytes) { SkikoReferencePaintContext(it) }
    val skikoText = requireNotNull(skikoDoc.getComponent(TEXT_COMPONENT_ID))
    assertThat(skikoText.width).isGreaterThan(0f)
    assertThat(skikoText.height).isGreaterThan(0f)

    // Negative control: a zero-bounds PaintContext reproduces the 0x0 headless text trap.
    val zeroBoundsDoc = measureAndPaint(docBytes) { TestNoOpPaintContext(it) }
    val trappedText = requireNotNull(zeroBoundsDoc.getComponent(TEXT_COMPONENT_ID))
    assertThat(trappedText.width).isEqualTo(0f)
    assertThat(trappedText.height).isEqualTo(0f)
  }

  @Test
  fun getTextBounds_endSentinelAndEdgeSlices_clampsSafelyAndRespectsFontHeightFlag() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    context.loadText(TEXT_ID_HELLO, "Hello")
    context.loadText(TEXT_ID_EMPTY, "")

    val full = FloatArray(4)
    val sentinelEnd = FloatArray(4)
    val overflowEnd = FloatArray(4)
    val slice = FloatArray(4)
    val inverted = FloatArray(4)
    val emptyPlain = FloatArray(4)
    val emptyFontHeight = FloatArray(4)
    val missing = FloatArray(4) { 99f }

    paintContext.getTextBounds(TEXT_ID_HELLO, 0, 5, 0, full)
    paintContext.getTextBounds(TEXT_ID_HELLO, 0, -1, 0, sentinelEnd)
    paintContext.getTextBounds(TEXT_ID_HELLO, -3, 999, 0, overflowEnd)
    paintContext.getTextBounds(TEXT_ID_HELLO, 1, 4, 0, slice)
    paintContext.getTextBounds(TEXT_ID_HELLO, 4, 2, 0, inverted)
    paintContext.getTextBounds(TEXT_ID_EMPTY, 0, 0, 0, emptyPlain)
    paintContext.getTextBounds(
      TEXT_ID_EMPTY,
      0,
      0,
      PaintContext.TEXT_MEASURE_FONT_HEIGHT,
      emptyFontHeight,
    )
    paintContext.getTextBounds(9999, 0, -1, 0, missing)
    // Short output buffer must not throw.
    paintContext.getTextBounds(TEXT_ID_HELLO, 0, -1, 0, FloatArray(2))

    assertThat(sentinelEnd).isEqualTo(full)
    assertThat(overflowEnd).isEqualTo(full)
    assertThat(slice[2]).isGreaterThan(0f)
    assertThat(slice[2]).isLessThan(full[2])
    assertThat(inverted).isEqualTo(floatArrayOf(0f, 0f, 0f, 0f))
    assertThat(emptyPlain).isEqualTo(floatArrayOf(0f, 0f, 0f, 0f))
    assertThat(emptyFontHeight[2]).isEqualTo(0f)
    assertThat(emptyFontHeight[1]).isLessThan(0f)
    assertThat(emptyFontHeight[3]).isGreaterThan(0f)
    assertThat(missing).isEqualTo(floatArrayOf(0f, 0f, 0f, 0f))
  }

  @Test
  fun applyAndReplacePaint_textSizeStackChanges_updatesMeasuredBoundsAndRestores() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    context.loadText(TEXT_ID_HELLO, "Hello")

    val baseBounds = FloatArray(4)
    val largeBounds = FloatArray(4)
    val smallBounds = FloatArray(4)
    val restoredBounds = FloatArray(4)

    paintContext.getTextBounds(TEXT_ID_HELLO, 0, -1, 0, baseBounds)
    paintContext.savePaint()
    paintContext.applyPaint(PaintBundle().apply { setTextSize(32f) })
    assertThat(paintContext.currentTextSize).isEqualTo(32f)
    assertThat(paintContext.paintSaveDepth).isEqualTo(1)
    paintContext.getTextBounds(TEXT_ID_HELLO, 0, -1, 0, largeBounds)

    paintContext.replacePaint(PaintBundle().apply { setTextSize(8f) })
    assertThat(paintContext.currentTextSize).isEqualTo(8f)
    paintContext.getTextBounds(TEXT_ID_HELLO, 0, -1, 0, smallBounds)

    paintContext.restorePaint()
    // Negative control: unbalanced restorePaint must not underflow.
    paintContext.restorePaint()
    assertThat(paintContext.paintSaveDepth).isEqualTo(0)
    assertThat(paintContext.currentTextSize).isEqualTo(16f)
    paintContext.getTextBounds(TEXT_ID_HELLO, 0, -1, 0, restoredBounds)

    assertThat(largeBounds[2]).isGreaterThan(baseBounds[2])
    assertThat(smallBounds[2]).isLessThan(baseBounds[2])
    assertThat(restoredBounds).isEqualTo(baseBounds)
  }

  @Test
  fun layoutComplexText_wrappingNewlinesAndSpacing_computesDeterministicLines() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    context.loadText(TEXT_ID_MULTI, "Line1\nLine2\nLine3")
    context.loadText(TEXT_ID_WRAP, "alpha beta gamma delta")
    context.loadText(TEXT_ID_LONG_WORD, "abcdefghij")

    val multiline = layoutText(paintContext, TEXT_ID_MULTI, maxWidth = Float.POSITIVE_INFINITY)
    assertThat(multiline.visibleLineCount).isEqualTo(3)
    assertThat(multiline.lines).containsExactly("Line1", "Line2", "Line3").inOrder()

    val unwrapped = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = Float.POSITIVE_INFINITY)
    assertThat(unwrapped.visibleLineCount).isEqualTo(1)

    val wrapped = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = unwrapped.width * 0.55f)
    assertThat(wrapped.visibleLineCount).isGreaterThan(1)
    assertThat(wrapped.width).isAtMost(unwrapped.width * 0.55f + 0.01f)
    assertThat(wrapped.height).isGreaterThan(unwrapped.height)

    // Extreme narrow width smaller than a single glyph must still make forward progress.
    val narrow = layoutText(paintContext, TEXT_ID_LONG_WORD, maxWidth = 1f)
    assertThat(narrow.visibleLineCount).isEqualTo(10)

    val spaced =
      layoutText(
        paintContext,
        TEXT_ID_WRAP,
        maxWidth = Float.POSITIVE_INFINITY,
        letterSpacing = 2f,
        lineHeightAdd = 4f,
        lineHeightMultiplier = 2f,
      )
    assertThat(spaced.width).isGreaterThan(unwrapped.width)
    assertThat(spaced.height).isWithin(0.01f).of(unwrapped.height * 2f + 4f)

    assertThat(
        paintContext.layoutComplexText(
          9999,
          0,
          -1,
          0,
          0,
          Int.MAX_VALUE,
          100f,
          100f,
          0f,
          0f,
          1f,
          0,
          0,
          0,
          false,
          false,
          0,
        ),
      )
      .isNull()
  }

  @Test
  fun layoutComplexText_maxLinesClampAndTightEllipsis_terminatesCleanly() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    context.loadText(TEXT_ID_WRAP, "one two three four five six seven eight nine ten")

    val singleLine = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = 50f, maxLines = 1)
    val twoLines = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = 50f, maxLines = 2)
    assertThat(singleLine.visibleLineCount).isEqualTo(1)
    assertThat(twoLines.visibleLineCount).isEqualTo(2)
    assertThat(twoLines.height).isWithin(0.01f).of(singleLine.height * 2f)

    // End-to-end CoreText under OVERFLOW_ELLIPSIS with maxHeight tighter than a single line.
    val tightEllipsisDoc = buildTightEllipsisDocument()
    val rendered = measureAndPaint(tightEllipsisDoc) { SkikoReferencePaintContext(it) }
    val component = requireNotNull(rendered.getComponent(TEXT_COMPONENT_ID))
    assertThat(component.width).isEqualTo(60f)
    assertThat(component.height).isEqualTo(10f)

    val syntheticEllipsis = CanvasAndThemeFixtures.byId("text_overflow_ellipsis_single_line")
    val syntheticDoc =
      measureAndPaint(
        syntheticEllipsis.buildBytes(),
        syntheticEllipsis.width.toFloat(),
        syntheticEllipsis.height.toFloat(),
      ) {
        SkikoReferencePaintContext(it)
      }
    assertThat(syntheticDoc.getComponent(CanvasAndThemeFixtures.TEXT_COMPONENT_ID)).isNotNull()
  }

  @Test
  fun clipAndTransform_saveRestoreAndNesting_isolatesClipsAndHandlesUnderflow() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)

    assertThat(paintContext.saveDepth).isEqualTo(0)
    assertThat(paintContext.currentClipRect).isNull()
    assertThat(paintContext.currentMatrix).isEqualTo(Matrix2D.IDENTITY)

    paintContext.save()
    paintContext.translate(10f, 20f)
    paintContext.clipRect(0f, 0f, 100f, 80f)
    assertThat(paintContext.saveDepth).isEqualTo(1)
    assertThat(paintContext.currentClipRect).isEqualTo(ClipRect(10f, 20f, 110f, 100f))

    paintContext.saveLayer(0f, 0f, 50f, 50f)
    paintContext.roundedClipRect(50f, 60f, 8f, 8f, 8f, 8f)
    assertThat(paintContext.saveDepth).isEqualTo(2)
    assertThat(paintContext.currentClipRect).isEqualTo(ClipRect(10f, 20f, 60f, 80f))

    // Disjoint intersection produces an empty clip without throwing.
    paintContext.clipRect(200f, 200f, 250f, 250f)
    assertThat(paintContext.currentClipRect?.isEmpty).isTrue()

    paintContext.restore()
    assertThat(paintContext.saveDepth).isEqualTo(1)
    assertThat(paintContext.currentClipRect).isEqualTo(ClipRect(10f, 20f, 110f, 100f))

    // Negative control: restoring returns to unclipped root so clips never leak to siblings.
    paintContext.restore()
    assertThat(paintContext.saveDepth).isEqualTo(0)
    assertThat(paintContext.currentClipRect).isNull()
    assertThat(paintContext.currentMatrix).isEqualTo(Matrix2D.IDENTITY)

    // Unbalanced restore must be a safe no-op.
    paintContext.restore()
    paintContext.matrixRestore()
    assertThat(paintContext.saveDepth).isEqualTo(0)
    assertThat(paintContext.currentClipRect).isNull()

    // Reset clears nested transforms, clips, and paint stack cleanly.
    paintContext.matrixSave()
    paintContext.matrixTranslate(5f, 5f)
    paintContext.clipRect(0f, 0f, 20f, 20f)
    paintContext.savePaint()
    paintContext.reset()
    assertThat(paintContext.saveDepth).isEqualTo(0)
    assertThat(paintContext.paintSaveDepth).isEqualTo(0)
    assertThat(paintContext.currentClipRect).isNull()
    assertThat(paintContext.currentMatrix).isEqualTo(Matrix2D.IDENTITY)
  }

  @Test
  fun textMeasurement_unpairedSurrogatesAndSplitEmoji_sanitizesWithoutNativeCrash() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    val cases = listOf("\uD83D", "\uDC00", "\uDC00\uD83D", "a\uD83Db", "\uD83D\uDE00\uD83C\uDF89")

    cases.forEachIndexed { index, sample ->
      val id = 200 + index
      context.loadText(id, sample)
      val bounds = FloatArray(4)
      paintContext.getTextBounds(id, 0, -1, 0, bounds)
      assertThat(bounds.all(Float::isFinite)).isTrue()
      assertThat(bounds[2]).isGreaterThan(0f)

      val layout = layoutText(paintContext, id, maxWidth = 40f)
      assertThat(layout.width.isFinite()).isTrue()
      assertThat(layout.height.isFinite()).isTrue()
      assertThat(layout.visibleLineCount).isAtLeast(1)
    }

    // Negative control: intact emoji surrogate pair is preserved without replacement corruption.
    val emojiId = 250
    context.loadText(emojiId, "\uD83D\uDE00")
    val intactEmojiLayout = layoutText(paintContext, emojiId, maxWidth = 200f)
    assertThat(intactEmojiLayout.lines).containsExactly("\uD83D\uDE00")
    assertThat(intactEmojiLayout.width).isGreaterThan(0f)

    // Splitting a surrogate pair in half via start/end must sanitize in both getTextBounds and
    // layoutComplexText rather than crash Skiko.
    val splitHighBounds = FloatArray(4)
    val splitLowBounds = FloatArray(4)
    paintContext.getTextBounds(emojiId, 0, 1, 0, splitHighBounds)
    paintContext.getTextBounds(emojiId, 1, 2, 0, splitLowBounds)
    assertThat(splitHighBounds.all(Float::isFinite)).isTrue()
    assertThat(splitLowBounds.all(Float::isFinite)).isTrue()
    assertThat(splitHighBounds[2]).isGreaterThan(0f)
    assertThat(splitLowBounds[2]).isGreaterThan(0f)

    val splitHighLayout = layoutSlice(paintContext, emojiId, start = 0, end = 1, maxWidth = 200f)
    val splitLowLayout = layoutSlice(paintContext, emojiId, start = 1, end = 2, maxWidth = 200f)
    assertThat(splitHighLayout.lines).containsExactly("\uFFFD")
    assertThat(splitLowLayout.lines).containsExactly("\uFFFD")
    assertThat(splitHighLayout.width).isGreaterThan(0f)
    assertThat(splitLowLayout.width).isGreaterThan(0f)

    // End-to-end CoreDocument with textSubtext splitting an emoji surrogate pair.
    val subtextDocBytes =
      SyntheticFixtureSupport.buildDocument(200, 100, "splitEmojiSubtext") {
        val fullId = textCreateId("\uD83D\uDE00\uD83C\uDF89\uD83D\uDE80")
        val splitId = textSubtext(fullId, 0f, 3f)
        val styleId = addTextStyle(color = 0xFF111111.toInt(), fontSize = 16f)
        root {
          box(RecordingModifier().componentId(ROOT_ID).size(200, 100)) {
            textComponent(RecordingModifier().componentId(TEXT_COMPONENT_ID), splitId, styleId) {}
          }
        }
      }
    val measuredDoc = measureAndPaint(subtextDocBytes) { SkikoReferencePaintContext(it) }
    val component = requireNotNull(measuredDoc.getComponent(TEXT_COMPONENT_ID))
    assertThat(component.width).isGreaterThan(0f)
    assertThat(component.height).isGreaterThan(0f)
  }

  @Test
  fun clipAndTransform_rotateNegativeScaleSkewAndOverflow_handlesAllTransformsSafely() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)

    // 90-degree clockwise rotation maps (0..10, 0..20) to (-20..0, 0..10).
    paintContext.save()
    paintContext.matrixRotate(90f, 0f, 0f)
    paintContext.clipRect(0f, 0f, 10f, 20f)
    val rotated = requireNotNull(paintContext.currentClipRect)
    assertThat(rotated.left).isWithin(0.01f).of(-20f)
    assertThat(rotated.top).isWithin(0.01f).of(0f)
    assertThat(rotated.right).isWithin(0.01f).of(0f)
    assertThat(rotated.bottom).isWithin(0.01f).of(10f)
    paintContext.restore()

    // Negative X reflection produces a non-empty normalized AABB; inverted local rect stays empty.
    paintContext.save()
    paintContext.matrixScale(-1f, 1f, 0f, 0f)
    paintContext.clipRect(0f, 0f, 10f, 20f)
    assertThat(paintContext.currentClipRect).isEqualTo(ClipRect(-10f, 0f, 0f, 20f))
    assertThat(paintContext.currentClipRect?.isEmpty).isFalse()
    paintContext.clipRect(10f, 0f, 0f, 20f)
    assertThat(paintContext.currentClipRect?.isEmpty).isTrue()
    paintContext.restore()

    // Skew maps (0..10, 0..10) with kx=1f to x in 0..20, y in 0..10.
    paintContext.save()
    paintContext.matrixSkew(1f, 0f)
    paintContext.clipRect(0f, 0f, 10f, 10f)
    assertThat(paintContext.currentClipRect).isEqualTo(ClipRect(0f, 0f, 20f, 10f))
    paintContext.restore()

    // Overflowing finite transform compositions must not throw or corrupt matrix state.
    paintContext.save()
    paintContext.matrixTranslate(Float.MAX_VALUE, 0f)
    val afterFirstTranslate = paintContext.currentMatrix
    paintContext.matrixTranslate(Float.MAX_VALUE, 0f)
    assertThat(paintContext.currentMatrix).isEqualTo(afterFirstTranslate)
    paintContext.restore()

    paintContext.save()
    paintContext.matrixScale(1e20f, 1e20f, 1e20f, 1e20f)
    assertThat(paintContext.currentMatrix).isEqualTo(Matrix2D.IDENTITY)
    paintContext.matrixRotate(180f, Float.MAX_VALUE, 0f)
    assertThat(paintContext.currentMatrix).isEqualTo(Matrix2D.IDENTITY)
    paintContext.matrixSkew(1e20f, 1e20f)
    val afterFirstSkew = paintContext.currentMatrix
    paintContext.matrixSkew(1e20f, 1e20f)
    assertThat(paintContext.currentMatrix).isEqualTo(afterFirstSkew)
    paintContext.restore()

    // (NaN, NaN) pivots represent origin (0, 0); partial-NaN, Infinite, and NaN factors are no-ops.
    paintContext.save()
    paintContext.matrixScale(2f, 3f, Float.NaN, Float.NaN)
    val expectedScaled = Matrix2D.IDENTITY.scale(2f, 3f, 0f, 0f)
    assertThat(paintContext.currentMatrix).isEqualTo(expectedScaled)
    paintContext.matrixScale(Float.NaN, 2f, Float.NaN, Float.NaN)
    paintContext.matrixScale(2f, 3f, Float.NaN, 10f)
    paintContext.matrixScale(2f, 3f, 10f, Float.NaN)
    paintContext.matrixScale(2f, 2f, Float.POSITIVE_INFINITY, 0f)
    assertThat(paintContext.currentMatrix).isEqualTo(expectedScaled)
    paintContext.restore()

    paintContext.save()
    paintContext.matrixRotate(90f, Float.NaN, Float.NaN)
    val expectedRotated = Matrix2D.IDENTITY.rotate(90f, 0f, 0f)
    assertThat(paintContext.currentMatrix).isEqualTo(expectedRotated)
    paintContext.matrixRotate(Float.NaN, Float.NaN, Float.NaN)
    paintContext.matrixRotate(90f, Float.NaN, 10f)
    paintContext.matrixRotate(90f, 10f, Float.NaN)
    paintContext.matrixRotate(90f, Float.NEGATIVE_INFINITY, 0f)
    assertThat(paintContext.currentMatrix).isEqualTo(expectedRotated)
    paintContext.restore()

    // Extreme finite ClipRect dimensions saturate to Float.MAX_VALUE rather than Infinity.
    val extreme = ClipRect(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
    assertThat(extreme.width).isEqualTo(Float.MAX_VALUE)
    assertThat(extreme.height).isEqualTo(Float.MAX_VALUE)
  }

  @Test
  fun layoutComplexText_invalidLimitsExtremeSpacingAndEmptyLines_clampsAndSaturates() {
    val context = ReferenceHeadlessRemoteContext(FakeRemoteClock())
    val paintContext = SkikoReferencePaintContext(context)
    context.loadText(TEXT_ID_WRAP, "alpha beta")
    context.loadText(TEXT_ID_MULTI, "a\n\nb")
    context.loadText(TEXT_ID_CRLF, "x\r\ny")
    context.loadText(TEXT_ID_TRAILING, "alpha   beta   ")

    // maxLines <= 0 returns empty layout.
    for (badMaxLines in listOf(0, -1)) {
      val layout = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = 200f, maxLines = badMaxLines)
      assertThat(layout.visibleLineCount).isEqualTo(0)
      assertThat(layout.width).isEqualTo(0f)
      assertThat(layout.height).isEqualTo(0f)
      assertThat(layout.lines).isEmpty()
    }

    // maxWidth <= 0, NaN, or -Infinity returns empty layout; +Infinity remains unconstrained.
    for (badWidth in listOf(0f, -0.0f, -10f, Float.NaN, Float.NEGATIVE_INFINITY)) {
      val layout = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = badWidth)
      assertThat(layout.visibleLineCount).isEqualTo(0)
      assertThat(layout.lines).isEmpty()
    }
    assertThat(layoutText(paintContext, TEXT_ID_WRAP, maxWidth = Float.POSITIVE_INFINITY).lines)
      .containsExactly("alpha beta")

    // Non-positive or NaN lineHeightMultiplier falls back cleanly to 1x line height.
    val normal = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = Float.POSITIVE_INFINITY)
    for (badMult in listOf(0f, -2f, Float.NaN)) {
      val layout =
        layoutText(
          paintContext,
          TEXT_ID_WRAP,
          maxWidth = Float.POSITIVE_INFINITY,
          lineHeightMultiplier = badMult,
        )
      assertThat(layout.height).isWithin(0.01f).of(normal.height)
    }

    // Empty lines, CRLF, and trailing spaces are preserved/trimmed deterministically.
    assertThat(layoutText(paintContext, TEXT_ID_MULTI, maxWidth = 200f).lines)
      .containsExactly("a", "", "b")
      .inOrder()
    assertThat(layoutText(paintContext, TEXT_ID_CRLF, maxWidth = 200f).lines)
      .containsExactly("x", "y")
      .inOrder()
    val wrappedTrailing = layoutText(paintContext, TEXT_ID_TRAILING, maxWidth = normal.width * 0.6f)
    assertThat(wrappedTrailing.lines.all { !it.endsWith(" ") }).isTrue()

    // Zero fontSize returns empty layout and zero text bounds.
    paintContext.savePaint()
    paintContext.applyPaint(PaintBundle().apply { setTextSize(0f) })
    val zeroFontLayout = layoutText(paintContext, TEXT_ID_WRAP, maxWidth = 200f)
    assertThat(zeroFontLayout.visibleLineCount).isEqualTo(0)
    val zeroFontBounds = FloatArray(4) { 1f }
    paintContext.getTextBounds(TEXT_ID_WRAP, 0, -1, 0, zeroFontBounds)
    assertThat(zeroFontBounds).isEqualTo(floatArrayOf(0f, 0f, 0f, 0f))

    // Extreme letterSpacing and extreme fontSize saturate to finite Float values without throwing.
    paintContext.restorePaint()
    val extremeSpacing =
      layoutText(
        paintContext,
        TEXT_ID_WRAP,
        maxWidth = Float.POSITIVE_INFINITY,
        letterSpacing = Float.MAX_VALUE,
      )
    assertThat(extremeSpacing.width.isFinite()).isTrue()
    assertThat(extremeSpacing.width).isEqualTo(Float.MAX_VALUE)

    paintContext.savePaint()
    paintContext.applyPaint(PaintBundle().apply { setTextSize(Float.MAX_VALUE) })
    val extremeFontBounds = FloatArray(4)
    paintContext.getTextBounds(TEXT_ID_WRAP, 0, -1, 0, extremeFontBounds)
    assertThat(extremeFontBounds.all(Float::isFinite)).isTrue()
    val extremeFontLayout =
      layoutText(
        paintContext,
        TEXT_ID_WRAP,
        maxWidth = Float.POSITIVE_INFINITY,
        lineHeightMultiplier = Float.MAX_VALUE,
        lineHeightAdd = Float.MAX_VALUE,
      )
    assertThat(extremeFontLayout.width.isFinite()).isTrue()
    assertThat(extremeFontLayout.height.isFinite()).isTrue()
    assertThat(extremeFontLayout.height).isEqualTo(Float.MAX_VALUE)
    paintContext.restorePaint()
  }
}

private const val ROOT_ID = 100
private const val TEXT_COMPONENT_ID = 101
private const val TEXT_ID_HELLO = 42
private const val TEXT_ID_DOUBLE = 43
private const val TEXT_ID_EMPTY = 44
private const val TEXT_ID_MULTI = 45
private const val TEXT_ID_WRAP = 46
private const val TEXT_ID_LONG_WORD = 47
private const val TEXT_ID_CRLF = 48
private const val TEXT_ID_TRAILING = 49

private fun layoutText(
  paintContext: SkikoReferencePaintContext,
  textId: Int,
  maxWidth: Float,
  maxLines: Int = Int.MAX_VALUE,
  letterSpacing: Float = 0f,
  lineHeightAdd: Float = 0f,
  lineHeightMultiplier: Float = 1f,
): SkikoComputedTextLayout =
  paintContext.layoutComplexText(
    textId = textId,
    start = 0,
    end = -1,
    alignment = CoreText.TEXT_ALIGN_LEFT,
    overflow = CoreText.OVERFLOW_CLIP,
    maxLines = maxLines,
    maxWidth = maxWidth,
    maxHeight = Float.POSITIVE_INFINITY,
    letterSpacing = letterSpacing,
    lineHeightAdd = lineHeightAdd,
    lineHeightMultiplier = lineHeightMultiplier,
    lineBreakStrategy = 0,
    hyphenationFrequency = 0,
    justificationMode = 0,
    useUnderline = false,
    strikethrough = false,
    flags = 0,
  ) as SkikoComputedTextLayout

private fun layoutSlice(
  paintContext: SkikoReferencePaintContext,
  textId: Int,
  start: Int,
  end: Int,
  maxWidth: Float,
): SkikoComputedTextLayout =
  paintContext.layoutComplexText(
    textId = textId,
    start = start,
    end = end,
    alignment = CoreText.TEXT_ALIGN_LEFT,
    overflow = CoreText.OVERFLOW_CLIP,
    maxLines = Int.MAX_VALUE,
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
  ) as SkikoComputedTextLayout

private fun buildWrapContentTextDocument(text: String): ByteArray =
  SyntheticFixtureSupport.buildDocument(200, 100, "wrapText") {
    val textId = textCreateId(text)
    val styleId = addTextStyle(color = 0xFF111111.toInt(), fontSize = 16f)
    root {
      box(RecordingModifier().componentId(ROOT_ID).size(200, 100)) {
        textComponent(RecordingModifier().componentId(TEXT_COMPONENT_ID), textId, styleId) {}
      }
    }
  }

private fun buildTightEllipsisDocument(): ByteArray =
  SyntheticFixtureSupport.buildDocument(200, 100, "tightEllipsis") {
    val textId =
      textCreateId("RemoteCompose long ellipsis stress text that exceeds tight box height")
    val styleId =
      addTextStyle(
        color = 0xFF111111.toInt(),
        fontSize = 16f,
        textAlign = CoreText.TEXT_ALIGN_LEFT,
        overflow = CoreText.OVERFLOW_ELLIPSIS,
        maxLines = 5,
      )
    root {
      box(RecordingModifier().componentId(ROOT_ID).size(200, 100)) {
        textComponent(
          RecordingModifier().componentId(TEXT_COMPONENT_ID).size(60, 10),
          textId,
          styleId,
        ) {}
      }
    }
  }

private fun measureAndPaint(
  bytes: ByteArray,
  width: Float = 200f,
  height: Float = 100f,
  paintContextFactory: (ReferenceHeadlessRemoteContext) -> PaintContext,
): CoreDocument {
  val clock = FakeRemoteClock()
  val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes))
  val document = CoreDocument(clock)
  document.initFromBuffer(buffer)
  val context = ReferenceHeadlessRemoteContext(clock)
  val paintContext = paintContextFactory(context)
  context.setPaintContext(paintContext)
  document.initializeContext(context)
  document.measure(context, 0f, width, 0f, height)
  document.paint(context, Theme.UNSPECIFIED)
  if (document.rootLayoutComponent?.needsMeasure() == true) {
    document.measure(context, 0f, width, 0f, height)
    document.paint(context, Theme.UNSPECIFIED)
  }
  return document
}
