package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import codes.ingram.rcli.ansi.text.TextDecoration
import codes.ingram.rcli.ansi.text.TextLayoutOptions
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.paint.ColorFilterSpec
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TextureShaderSpec
import codes.ingram.rcli.core.paint.TypefaceSpec
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.core.surface.UnderlineStyle
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.SkikoPathRegistry
import codes.ingram.rcli.kitty.raster.drawRect
import com.google.common.truth.Truth.assertThat
import kotlin.math.ceil
import org.junit.jupiter.api.Test

class HybridTextSupportTest {

  private val metrics =
    TerminalMetrics(columns = 30, rows = 15, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun resolveTextSizing_integerScalesOneToSeven_quantizesWithoutSkikoFallback() {
    for (scale in 1..7) {
      val choice =
        HybridTextSupport.resolveTextSizing(
          textSize = 16f * scale,
          metrics = metrics,
          variableTextSizing = true,
          allowFractional = false,
        )
      assertThat(choice.forceSkiko).isFalse()
      assertThat(choice.cellSpan).isEqualTo(scale)
      assertThat(choice.textScale.factor).isWithin(1e-4f).of(scale.toFloat())
      assertThat(choice.layoutScale).isWithin(1e-4f).of(scale.toFloat())
    }
  }

  @Test
  fun resolveTextSizing_fractionalScaleAllowed_returnsFractionalAndNegativeControlSnapsInteger() {
    val fractional =
      HybridTextSupport.resolveTextSizing(
        textSize = 24f,
        metrics = metrics,
        variableTextSizing = true,
        allowFractional = true,
      )
    assertThat(fractional.forceSkiko).isFalse()
    assertThat(fractional.cellSpan).isEqualTo(2)
    assertThat(fractional.textScale.factor).isWithin(1e-4f).of(1.5f)

    // Negative control: disabling fractional sizing snaps to nearest integer scale.
    val integerOnly =
      HybridTextSupport.resolveTextSizing(
        textSize = 24f,
        metrics = metrics,
        variableTextSizing = true,
        allowFractional = false,
      )
    assertThat(integerOnly.forceSkiko).isFalse()
    assertThat(integerOnly.cellSpan).isEqualTo(2)
    assertThat(integerOnly.textScale.factor).isWithin(1e-4f).of(2f)
  }

  @Test
  fun resolveTextSizing_oversizedAboveMaxNativeScale_forcesSkikoWithUnclampedLayoutScale() {
    val choice =
      HybridTextSupport.resolveTextSizing(
        textSize = 140f,
        metrics = metrics,
        variableTextSizing = true,
        allowFractional = true,
      )
    assertThat(choice.forceSkiko).isTrue()
    assertThat(choice.cellSpan).isEqualTo(1)
    assertThat(choice.textScale).isEqualTo(TextScale.NORMAL)
    assertThat(choice.layoutScale).isWithin(1e-4f).of(140f / 16f)

    // Boundary negative control: exactly 7.5x stays native (scale 7).
    val atLimit =
      HybridTextSupport.resolveTextSizing(
        textSize = 120f,
        metrics = metrics,
        variableTextSizing = true,
        allowFractional = true,
      )
    assertThat(atLimit.forceSkiko).isFalse()
    assertThat(atLimit.cellSpan).isEqualTo(7)
  }

  @Test
  fun resolveTextSizing_disabledOrNonPositiveOrNonFinite_returnsNormalScale() {
    val cases =
      listOf(
        HybridTextSupport.resolveTextSizing(140f, metrics, variableTextSizing = false, true),
        HybridTextSupport.resolveTextSizing(0f, metrics, variableTextSizing = true, true),
        HybridTextSupport.resolveTextSizing(-16f, metrics, variableTextSizing = true, true),
        HybridTextSupport.resolveTextSizing(Float.NaN, metrics, variableTextSizing = true, true),
        HybridTextSupport.resolveTextSizing(
          Float.POSITIVE_INFINITY,
          metrics,
          variableTextSizing = true,
          true,
        ),
      )
    for (choice in cases) {
      assertThat(choice.forceSkiko).isFalse()
      assertThat(choice.cellSpan).isEqualTo(1)
      assertThat(choice.textScale).isEqualTo(TextScale.NORMAL)
      assertThat(choice.layoutScale).isEqualTo(1f)
    }
  }

  @Test
  fun scaledMetrics_oversizedAndExtremeScales_scalesProportionallyWithoutOverflow() {
    val scaled = HybridTextSupport.scaledMetrics(metrics, 8.75f)
    assertThat(scaled.cellPixelWidth).isWithin(1e-3f).of(70f)
    assertThat(scaled.cellPixelHeight).isWithin(1e-3f).of(140f)
    assertThat(scaled.columns).isEqualTo(metrics.columns)
    assertThat(scaled.rows).isEqualTo(metrics.rows)

    // Extreme scale stays finite and valid; non-positive / NaN / 1f returns original metrics.
    val extreme = HybridTextSupport.scaledMetrics(metrics, Float.MAX_VALUE)
    assertThat(extreme.viewportPixelWidth.isFinite()).isTrue()
    assertThat(extreme.viewportPixelHeight.isFinite()).isTrue()
    assertThat(HybridTextSupport.scaledMetrics(metrics, 1f)).isEqualTo(metrics)
    assertThat(HybridTextSupport.scaledMetrics(metrics, -2f)).isEqualTo(metrics)
    assertThat(HybridTextSupport.scaledMetrics(metrics, Float.NaN)).isEqualTo(metrics)
  }

  @Test
  fun canUseNativeText_plainTranslationAndSolidFill_returnsTrueAndRejectsComplexStates() {
    val translated = Matrix2D.IDENTITY.translate(16f, 32f)
    val plain = PaintState(color = 0xFFFFFFFF.toInt(), style = PaintBundle.STYLE_FILL)
    assertThat(HybridTextSupport.canUseNativeText(translated, plain, false, false, false)).isTrue()

    // Transform negative controls: rotation, scale, skew.
    val nonTranslationMatrices =
      listOf(
        Matrix2D.IDENTITY.rotate(15f),
        Matrix2D.IDENTITY.scale(2f, 2f),
        Matrix2D.IDENTITY.skew(0.2f, 0f),
      )
    for (matrix in nonTranslationMatrices) {
      assertThat(HybridTextSupport.canUseNativeText(matrix, plain, false, false, false)).isFalse()
    }

    // Clip / graphics layer / custom font negative controls.
    assertThat(HybridTextSupport.canUseNativeText(translated, plain, true, false, false)).isFalse()
    assertThat(HybridTextSupport.canUseNativeText(translated, plain, false, true, false)).isFalse()
    assertThat(HybridTextSupport.canUseNativeText(translated, plain, false, false, true)).isFalse()
  }

  @Test
  fun canUseNativeText_styledOrShaderOrBlendedPaint_returnsFalse() {
    val gradient =
      GradientSpec.Linear(
        colors = listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
        stops = null,
        startX = 0f,
        startY = 0f,
        endX = 10f,
        endY = 0f,
        tileMode = 0,
      )
    val nonNativePaints =
      listOf(
        PaintState(gradient = gradient),
        PaintState(shaderId = 7),
        PaintState(textureShader = TextureShaderSpec(1, 0, 0, 0, 1)),
        PaintState(pathEffect = PaintPathEffects.discrete(8f, 4f).toList()),
        PaintState(
          colorFilter = ColorFilterSpec(0xFFFF0000.toInt(), PaintBundle.BLEND_MODE_SRC_IN),
        ),
        PaintState(style = PaintBundle.STYLE_STROKE, strokeWidth = 2f),
        PaintState(blendMode = PaintBundle.BLEND_MODE_MULTIPLY),
      )
    for (paint in nonNativePaints) {
      assertThat(
          HybridTextSupport.canUseNativeText(
            matrix = Matrix2D.IDENTITY,
            paint = paint,
            hasNonRectClip = false,
            insideGraphicsLayer = false,
            hasCustomFont = false,
          ),
        )
        .isFalse()
    }
  }

  @Test
  fun canUseNativeText_translucentAlpha_returnsFalseAndAllowsOpaqueOrTransparent() {
    val translucentPaints =
      listOf(
        PaintState(color = 0x80FFFFFF.toInt(), alpha = 1f),
        PaintState(color = 0xFFFFFFFF.toInt(), alpha = 0.3f),
        PaintState(color = 0xFE0000FF.toInt(), alpha = 1f),
        PaintState(color = 0x010000FF, alpha = 1f),
      )
    for (paint in translucentPaints) {
      assertThat(
          HybridTextSupport.canUseNativeText(
            matrix = Matrix2D.IDENTITY,
            paint = paint,
            hasNonRectClip = false,
            insideGraphicsLayer = false,
            hasCustomFont = false,
          ),
        )
        .isFalse()
    }

    // Negative controls: fully opaque and fully transparent stay on the native fast path
    // (transparent text is skipped natively without allocating a Skiko backend).
    val nativePaints =
      listOf(
        PaintState(color = 0xFFFFFFFF.toInt(), alpha = 1f),
        PaintState(color = 0x00FFFFFF, alpha = 1f),
        PaintState(color = 0xFFFFFFFF.toInt(), alpha = 0f),
        PaintState(color = 0x01FFFFFF, alpha = 0.1f),
      )
    for (paint in nativePaints) {
      assertThat(
          HybridTextSupport.canUseNativeText(
            matrix = Matrix2D.IDENTITY,
            paint = paint,
            hasNonRectClip = false,
            insideGraphicsLayer = false,
            hasCustomFont = false,
          ),
        )
        .isTrue()
    }
  }

  @Test
  fun drawComplexTextLinesOnSkiko_oversizedForceSkikoText_rendersUnclippedPixelsWithinBounds() {
    val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 140f)
    val sizing =
      HybridTextSupport.resolveTextSizing(
        paint.textSize,
        metrics,
        variableTextSizing = true,
        allowFractional = true,
      )
    assertThat(sizing.forceSkiko).isTrue()

    val termLayout =
      UnicodeTextMeasurer.layoutText(
        text = "HUGE",
        metrics = HybridTextSupport.scaledMetrics(metrics, sizing.layoutScale),
        options = TextLayoutOptions(maxWidthPx = 400f, maxHeightPx = 240f, maxLines = 1),
      )
    val layout =
      KittyTextLayout(
        terminalLayout = termLayout,
        textScale = sizing.textScale,
        cellSpan = sizing.cellSpan,
        forceSkiko = sizing.forceSkiko,
        layoutScale = sizing.layoutScale,
      )

    // Layout metrics scale proportionally to 140px instead of being clamped to 16px (1x).
    assertThat(layout.getHeight()).isWithin(1e-2f).of(140f)
    assertThat(layout.getWidth()).isWithin(1e-2f).of(280f)

    val drawBounds = computeComplexTextDrawBounds(layout, metrics, paint, fontBytes = null)
    assertThat(drawBounds.isValid).isTrue()
    assertThat(drawBounds.top).isAtMost(0f)
    assertThat(drawBounds.bottom).isAtLeast(140f)
    assertThat(drawBounds.right).isAtLeast(280f)

    SkikoCanvasBackend(400, 240).use { backend ->
      drawComplexTextLinesOnSkiko(backend, layout, metrics, paint, fontBytes = null)
      val dirty = backend.dirtyBounds
      assertThat(dirty).isNotNull()
      val pixels = backend.readRgbaRegion()
      val visibleCount = countOpaquePixels(pixels)
      assertThat(visibleCount).isGreaterThan(1_000)

      // Every painted pixel lies within the conservative drawBounds (zero ascent clipped off top).
      val (minDrawnY, maxDrawnY) = findVerticalPixelRange(pixels, 400, 240)
      assertThat(minDrawnY).isAtLeast(0)
      assertThat(maxDrawnY.toFloat()).isAtMost(ceil(drawBounds.bottom))
      assertThat(maxDrawnY - minDrawnY).isGreaterThan(80)
    }

    // Under a clip covering rows 0..8 (0..128px), mapped bounds intersect non-emptily and pixels
    // are rendered rather than silently dropped.
    val mappedCells =
      HybridTextSupport.mapLocalBoundsToCells(
        Matrix2D.IDENTITY,
        metrics,
        drawBounds.left,
        drawBounds.top,
        drawBounds.right,
        drawBounds.bottom,
      )
    assertThat(mappedCells.intersect(CellRect(0, 0, 30, 8)).isEmpty).isFalse()
    SkikoCanvasBackend(400, 240).use { clippedBackend ->
      clippedBackend.clipRect(0f, 0f, 300f, 128f)
      drawComplexTextLinesOnSkiko(clippedBackend, layout, metrics, paint, fontBytes = null)
      val clippedPixels = clippedBackend.readRgbaRegion()
      assertThat(countOpaquePixelsInRows(clippedPixels, 400, 0, 128)).isGreaterThan(1_000)
    }
  }

  @Test
  fun drawComplexTextLinesOnSkiko_multiLineOversizedText_spacesBaselinesWithoutOverlap() {
    val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 128f)
    val sizing = HybridTextSupport.resolveTextSizing(128f, metrics, true, true)
    val termLayout =
      UnicodeTextMeasurer.layoutText(
        text = "AA\nBB",
        metrics = HybridTextSupport.scaledMetrics(metrics, sizing.layoutScale),
        options = TextLayoutOptions(maxWidthPx = 400f, maxHeightPx = 400f, maxLines = 4),
      )
    val layout =
      KittyTextLayout(termLayout, sizing.textScale, sizing.cellSpan, true, sizing.layoutScale)
    assertThat(layout.terminalLayout.lines).hasSize(2)
    assertThat(layout.getHeight()).isWithin(1e-2f).of(256f)

    val bounds = computeComplexTextDrawBounds(layout, metrics, paint, fontBytes = null)
    assertThat(bounds.bottom).isAtLeast(256f)

    SkikoCanvasBackend(400, 380).use { backend ->
      drawComplexTextLinesOnSkiko(backend, layout, metrics, paint, fontBytes = null)
      val pixels = backend.readRgbaRegion()
      val topHalfPixels = countOpaquePixelsInRows(pixels, 400, 0, 140)
      val bottomHalfPixels = countOpaquePixelsInRows(pixels, 400, 140, 360)
      assertThat(topHalfPixels).isGreaterThan(200)
      assertThat(bottomHalfPixels).isGreaterThan(200)
    }
  }

  @Test
  fun computeComplexTextDrawBounds_emptyOrZeroTextSize_returnsInvalidEmptyRect() {
    val emptyTerm =
      UnicodeTextMeasurer.layoutText(
        text = "",
        metrics = metrics,
        options = TextLayoutOptions(),
      )
    val emptyLayout = KittyTextLayout(emptyTerm, TextScale.NORMAL, cellSpan = 1, forceSkiko = true)
    assertThat(computeComplexTextDrawBounds(emptyLayout, metrics, PaintState.DEFAULT, null).isValid)
      .isFalse()

    val nonEmptyTerm =
      UnicodeTextMeasurer.layoutText(
        text = "Hi",
        metrics = metrics,
        options = TextLayoutOptions(),
      )
    val nonEmptyLayout =
      KittyTextLayout(nonEmptyTerm, TextScale.NORMAL, cellSpan = 1, forceSkiko = true)
    val zeroSizePaint = PaintState(textSize = 0f)
    assertThat(computeComplexTextDrawBounds(nonEmptyLayout, metrics, zeroSizePaint, null).isValid)
      .isFalse()
  }

  @Test
  fun reorderRtlIfNeeded_rtlHebrewAndMixedText_reordersVisuallyAndNegativeControlPreserves() {
    val hebrew = UnicodeTextMeasurer.graphemes("אבג")
    val reordered = reorderRtlIfNeeded(hebrew, rtl = true)
    assertThat(reordered.joinToString("") { it.text }).isEqualTo("גבא")

    // Negative control: rtl = false preserves logical order.
    val unchanged = reorderRtlIfNeeded(hebrew, rtl = false)
    assertThat(unchanged.joinToString("") { it.text }).isEqualTo("אבג")

    // Mixed RTL + LTR digits: Hebrew runs reverse while digits keep LTR order.
    val mixed = UnicodeTextMeasurer.graphemes("אב 12")
    val reorderedMixed = reorderRtlIfNeeded(mixed, rtl = true)
    assertThat(reorderedMixed.joinToString("") { it.text }).isEqualTo("12 בא")

    // Pure LTR text with rtl = true does not reverse ASCII characters.
    val ltr = UnicodeTextMeasurer.graphemes("ABC")
    assertThat(reorderRtlIfNeeded(ltr, rtl = true).joinToString("") { it.text }).isEqualTo("ABC")
  }

  @Test
  fun computeStrokePad_fillWithDiscreteAndPathDashEffects_includesPathEffectPad() {
    // Negative control: plain fill with no pathEffect has zero pad.
    val plainFill = PaintState(style = PaintBundle.STYLE_FILL)
    assertThat(computeStrokePad(plainFill)).isEqualTo(0f)

    // Challenger 2 Bug #2: STYLE_FILL + DiscretePathEffect MUST include deviation pad.
    val discreteFill =
      PaintState(
        style = PaintBundle.STYLE_FILL,
        pathEffect = PaintPathEffects.discrete(8f, 30f).toList(),
      )
    assertThat(computeStrokePad(discreteFill)).isWithin(1e-3f).of(30f)

    // STYLE_FILL + PathDash MUST include stamp extent when path resolves, and 0 when missing.
    SkikoPathRegistry().use { paths ->
      paths.put(42, rectPathData(-5f, -5f, 5f, 5f))
      val pathDashFill =
        PaintState(
          style = PaintBundle.STYLE_FILL,
          pathEffect = PaintPathEffects.pathDash(42, 12f, 0f, 0).toList(),
        )
      assertThat(computeStrokePad(pathDashFill, pathResolver = paths::get)).isGreaterThan(7f)
      assertThat(computeStrokePad(pathDashFill, pathResolver = { null })).isEqualTo(0f)
    }

    // Extreme downscale invalidates discrete effect in device space, matching SkikoCanvasOps.
    val tinyScale = Matrix2D.IDENTITY.scale(1e-4f, 1e-4f)
    assertThat(computeStrokePad(discreteFill, matrix = tinyScale)).isEqualTo(0f)
  }

  @Test
  fun computeStrokePad_strokeSquareCapMiterAndHairline_matchesSkikoPaddingInvariants() {
    val buttStroke =
      PaintState(
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 10f,
        strokeMiter = 1f,
        strokeCap = 0,
      )
    val squareStroke = buttStroke.copy(strokeCap = 2)
    val buttPad = computeStrokePad(buttStroke)
    val squarePad = computeStrokePad(squareStroke)
    assertThat(buttPad).isWithin(1e-3f).of(6f)
    assertThat(squarePad).isWithin(1e-3f).of(10f * 1.4142136f * 0.5f + 1f)
    assertThat(squarePad).isGreaterThan(buttPad)

    // Higher miter dominates SQRT_2.
    val miterStroke = squareStroke.copy(strokeMiter = 4f)
    assertThat(computeStrokePad(miterStroke)).isWithin(1e-3f).of(21f)

    // Zero-width hairline stroke still produces positive pad (>= 1f).
    val hairline = PaintState(style = PaintBundle.STYLE_STROKE, strokeWidth = 0f, strokeMiter = 1f)
    assertThat(computeStrokePad(hairline)).isGreaterThan(1f)

    // Stroke + pathEffect sums both contributions.
    val combined = squareStroke.copy(pathEffect = PaintPathEffects.discrete(8f, 12f).toList())
    assertThat(computeStrokePad(combined)).isWithin(1e-3f).of(squarePad + 12f)
  }

  @Test
  fun paintNativeTextRunIfEligible_cleanScaledRow_writesGridAndMarksCompositor() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { compositor ->
      val paint = PaintState(color = 0xFF00FF00.toInt(), textSize = 32f)
      val sizing = HybridTextSupport.resolveTextSizing(32f, metrics, true, false)
      val painted =
        paintNativeTextRunIfEligible(
          run = TextRunRequest(text = "Hi", x = 8f, y = 32f, rtl = false),
          paint = paint,
          sizing = sizing,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(painted).isTrue()
      assertThat(grid[1, 0].grapheme).isEqualTo("H")
      assertThat(grid[1, 0].textScale.factor).isWithin(1e-4f).of(2f)
      assertThat(grid[3, 0].grapheme).isEqualTo("i")
      assertThat(compositor.overlapsText(CellRect(1, 0, 5, 2))).isTrue()
    }
  }

  @Test
  fun paintNativeTextRunIfEligible_clippedScaledRowOrForegroundOverlap_returnsFalseForFallback() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    grid.pushClip(CellRect(0, 0, 3, 2))
    HybridLayerCompositor(metrics).use { compositor ->
      val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 32f)
      val sizing = HybridTextSupport.resolveTextSizing(32f, metrics, true, false)
      // 2x text "AB" starting at col 1 spans cols 1..5, crossing clip.right (3).
      val clippedResult =
        paintNativeTextRunIfEligible(
          run = TextRunRequest(text = "AB", x = 8f, y = 32f, rtl = false),
          paint = paint,
          sizing = sizing,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(clippedResult).isFalse()
      assertThat(grid[1, 0].grapheme).isEqualTo(" ")

      // Overlap with foreground graphics forces Skiko fallback too.
      grid.popClip()
      compositor.markTextCells(CellRect(0, 0, 4, 1))
      compositor.draw(CellRect(0, 0, 4, 1), Matrix2D.IDENTITY) { backend ->
        backend.drawRect(0f, 0f, 32f, 16f, PaintState(color = 0xFFFF0000.toInt()))
      }
      val overlapResult =
        paintNativeTextRunIfEligible(
          run = TextRunRequest(text = "XY", x = 0f, y = 16f, rtl = false),
          paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 16f),
          sizing = TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = false),
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(overlapResult).isFalse()
    }
  }

  @Test
  fun paintNativeComplexTextIfEligible_multiLineDecoratedText_paintsLinesWithAttrs() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { compositor ->
      val paint =
        PaintState(
          color = 0xFFFFFFFF.toInt(),
          typeface =
            TypefaceSpec.Generic(PaintBundle.FONT_TYPE_DEFAULT, weight = 700, italic = true),
        )
      val term =
        UnicodeTextMeasurer.layoutText(
          text = "Row1\nRow2",
          metrics = metrics,
          options = TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
          decoration = TextDecoration(useUnderline = true, strikethrough = true),
        )
      val layout = KittyTextLayout(term, TextScale.NORMAL, cellSpan = 1)
      val ok =
        paintNativeComplexTextIfEligible(
          layout = layout,
          paint = paint,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(ok).isTrue()
      assertThat(grid[0, 0].grapheme).isEqualTo("R")
      assertThat(grid[0, 0].attrs.bold).isTrue()
      assertThat(grid[0, 0].attrs.italic).isTrue()
      assertThat(grid[0, 0].attrs.strikethrough).isTrue()
      assertThat(grid[0, 0].attrs.underlineStyle).isEqualTo(UnderlineStyle.SINGLE)
      assertThat(grid[0, 1].grapheme).isEqualTo("R")
      assertThat(grid[3, 1].grapheme).isEqualTo("2")
    }
  }

  @Test
  fun measureTextWithSkiko_loneSurrogatesEmptyAndZeroTextSize_handlesSafely() {
    val bounds = FloatArray(4)
    val paint = PaintState(textSize = 20f)

    // Lone high and low UTF-16 surrogates must be sanitized before native Skiko/FreeType calls.
    measureTextWithSkiko("A\uD800B\uDC00C", paint, fontBytes = null, outBounds = bounds)
    assertThat(bounds[0].isFinite()).isTrue()
    assertThat(bounds[0]).isAtMost(0f)
    assertThat(bounds[1]).isLessThan(0f)
    assertThat(bounds[2]).isGreaterThan(0f)
    assertThat(bounds[3]).isAtLeast(0f)

    // Empty string clears outBounds to all zeros.
    measureTextWithSkiko("", paint, fontBytes = null, outBounds = bounds)
    assertThat(bounds.toList()).containsExactly(0f, 0f, 0f, 0f).inOrder()

    // Zero textSize clears outBounds to all zeros.
    measureTextWithSkiko("Hello", PaintState(textSize = 0f), fontBytes = null, outBounds = bounds)
    assertThat(bounds.toList()).containsExactly(0f, 0f, 0f, 0f).inOrder()
  }

  @Test
  fun buildCircleArcPathData_validCircle_producesClosedPathWithExpectedBounds() {
    val pathData = buildCircleArcPathData(cx = 50f, cy = 60f, radius = 25f, startAngleDeg = 0f)
    SkikoPathRegistry().use { registry ->
      assertThat(registry.put(1, pathData)).isTrue()
      val path = registry.get(1)
      assertThat(path).isNotNull()
      val b = path!!.bounds
      assertThat(b.left).isWithin(0.5f).of(25f)
      assertThat(b.top).isWithin(0.5f).of(35f)
      assertThat(b.right).isWithin(0.5f).of(75f)
      assertThat(b.bottom).isWithin(0.5f).of(85f)
    }
  }

  @Test
  fun mapLocalBoundsToCells_singularOrNonFiniteInputs_returnsEmptyRect() {
    val singular = Matrix2D(0f, 0f, 0f, 0f, 0f, 0f)
    assertThat(
        HybridTextSupport.mapLocalBoundsToCells(singular, metrics, 0f, 0f, 16f, 16f),
      )
      .isEqualTo(CellRect.EMPTY)
    assertThat(
        HybridTextSupport.mapLocalBoundsToCells(
          Matrix2D.IDENTITY,
          metrics,
          Float.NaN,
          0f,
          16f,
          16f,
        ),
      )
      .isEqualTo(CellRect.EMPTY)
    assertThat(
        HybridTextSupport.mapLocalBoundsToCells(
          Matrix2D.IDENTITY,
          metrics,
          20f,
          0f,
          10f,
          16f,
        ),
      )
      .isEqualTo(CellRect.EMPTY)

    // Positive control: valid rect maps accurately.
    assertThat(
        HybridTextSupport.mapLocalBoundsToCells(Matrix2D.IDENTITY, metrics, 8f, 16f, 24f, 48f),
      )
      .isEqualTo(CellRect(1, 1, 3, 3))
  }

  @Test
  fun computeMeshBoundsCells_validAndInvalidVertices_mapsBoundsOrReturnsEmpty() {
    val valid = floatArrayOf(8f, 16f, 32f, 16f, 20f, 48f)
    val rect = computeMeshBoundsCells(valid, Matrix2D.IDENTITY, metrics)
    assertThat(rect.isEmpty).isFalse()
    assertThat(rect.left).isAtMost(1)
    assertThat(rect.right).isAtLeast(4)
    assertThat(rect.top).isAtMost(1)
    assertThat(rect.bottom).isAtLeast(3)

    // Negative controls: too few vertices, odd count, non-finite coordinate.
    assertThat(computeMeshBoundsCells(floatArrayOf(0f, 0f, 1f, 1f), Matrix2D.IDENTITY, metrics))
      .isEqualTo(CellRect.EMPTY)
    assertThat(computeMeshBoundsCells(floatArrayOf(0f, 0f, 1f, 1f, 2f), Matrix2D.IDENTITY, metrics))
      .isEqualTo(CellRect.EMPTY)
    assertThat(
        computeMeshBoundsCells(
          floatArrayOf(0f, 0f, Float.NaN, 1f, 2f, 3f),
          Matrix2D.IDENTITY,
          metrics,
        ),
      )
      .isEqualTo(CellRect.EMPTY)
  }
}

private fun rectPathData(l: Float, t: Float, r: Float, b: Float): FloatArray =
  floatArrayOf(
    Utils.asNan(PathData.MOVE),
    l,
    t,
    Utils.asNan(PathData.LINE),
    l,
    t,
    r,
    t,
    Utils.asNan(PathData.LINE),
    r,
    t,
    r,
    b,
    Utils.asNan(PathData.LINE),
    r,
    b,
    l,
    b,
    Utils.asNan(PathData.CLOSE),
    Utils.asNan(PathData.DONE),
  )

private fun countOpaquePixels(rgba: ByteArray): Int {
  var count = 0
  var i = 3
  while (i < rgba.size) {
    if ((rgba[i].toInt() and 0xFF) > 0) count++
    i += 4
  }
  return count
}

private fun countOpaquePixelsInRows(rgba: ByteArray, width: Int, topY: Int, bottomY: Int): Int {
  var count = 0
  for (y in topY until bottomY) {
    val rowStart = y * width * 4
    for (x in 0 until width) {
      if ((rgba[rowStart + x * 4 + 3].toInt() and 0xFF) > 0) count++
    }
  }
  return count
}

private fun findVerticalPixelRange(rgba: ByteArray, width: Int, height: Int): Pair<Int, Int> {
  var minY = height
  var maxY = -1
  for (y in 0 until height) {
    val rowStart = y * width * 4
    val hasPixel = (0 until width).any { x -> (rgba[rowStart + x * 4 + 3].toInt() and 0xFF) > 0 }
    if (hasPixel) {
      if (y < minY) minY = y
      if (y > maxY) maxY = y
    }
  }
  return minY to maxY
}
