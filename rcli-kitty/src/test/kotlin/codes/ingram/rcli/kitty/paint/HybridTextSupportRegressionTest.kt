package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import codes.ingram.rcli.ansi.text.TextLayoutOptions
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.paint.ColorFilterSpec
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TextureShaderSpec
import codes.ingram.rcli.core.paint.TypefaceSpec
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.kitty.raster.CornerRadii
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.drawText
import com.google.common.truth.Truth.assertThat
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.jupiter.api.Test

class HybridTextSupportRegressionTest {

  private val metrics =
    TerminalMetrics(columns = 30, rows = 15, cellPixelWidth = 8f, cellPixelHeight = 16f)

  @Test
  fun computeComplexTextDrawBounds_boldItalicOverhangingGlyphs_enclosesAllRenderedSkikoPixels() {
    val largeMetrics =
      TerminalMetrics(columns = 100, rows = 40, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val serifBoldItalic =
      TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, weight = 700, italic = true)
    val sansRegular =
      TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SANS_SERIF, weight = 400, italic = false)
    val cases =
      listOf(
        Triple("jjj", 160f, sansRegular),
        Triple("jjj", 320f, serifBoldItalic),
        Triple("jfgf", 48f, serifBoldItalic),
        Triple("jfgf", 140f, serifBoldItalic),
        Triple("WgQ", 160f, serifBoldItalic),
        Triple("fff", 32f, serifBoldItalic),
      )
    val tx = 80f
    val ty = 80f
    val matrix = Matrix2D.IDENTITY.translate(tx, ty)
    val canvasW = largeMetrics.viewportPixelWidth.toInt()
    val canvasH = largeMetrics.viewportPixelHeight.toInt()

    for ((text, textSize, typeface) in cases) {
      val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = textSize, typeface = typeface)
      val sizing = HybridTextSupport.resolveTextSizing(textSize, largeMetrics, true, true)
      val scaled = HybridTextSupport.scaledMetrics(largeMetrics, sizing.layoutScale)
      val term =
        UnicodeTextMeasurer.layoutText(
          text = text,
          metrics = scaled,
          options =
            TextLayoutOptions(
              maxWidthPx = scaled.viewportPixelWidth,
              maxHeightPx = scaled.viewportPixelHeight,
              maxLines = 1,
            ),
        )
      val layout =
        KittyTextLayout(
          term,
          sizing.textScale,
          sizing.cellSpan,
          sizing.forceSkiko,
          sizing.layoutScale,
        )
      val bounds = computeComplexTextDrawBounds(layout, largeMetrics, paint, fontBytes = null)
      assertThat(bounds.isValid).isTrue()

      val cellBounds =
        HybridTextSupport.mapLocalBoundsToCells(
          matrix,
          largeMetrics,
          bounds.left,
          bounds.top,
          bounds.right,
          bounds.bottom,
        )

      SkikoCanvasBackend(canvasW, canvasH).use { backend ->
        backend.concatMatrix(matrix)
        drawComplexTextLinesOnSkiko(backend, layout, largeMetrics, paint, fontBytes = null)
        val px = findPixelBounds(backend.readRgbaRegion(), canvasW, canvasH)
        assertThat(px).isNotNull()
        val nonNullPx = px!!
        // Zero pixels may leak outside local bounds translated to canvas space or mapped cell rect.
        assertThat(nonNullPx.minX.toFloat()).isAtLeast(floor(tx + bounds.left))
        assertThat((nonNullPx.maxX + 1).toFloat()).isAtMost(ceil(tx + bounds.right))
        assertThat(nonNullPx.minY.toFloat()).isAtLeast(floor(ty + bounds.top))
        assertThat((nonNullPx.maxY + 1).toFloat()).isAtMost(ceil(ty + bounds.bottom))

        assertThat(nonNullPx.minX.toFloat())
          .isAtLeast(cellBounds.left * largeMetrics.cellPixelWidth)
        assertThat((nonNullPx.maxX + 1).toFloat())
          .isAtMost(cellBounds.right * largeMetrics.cellPixelWidth)
        assertThat(nonNullPx.minY.toFloat())
          .isAtLeast(cellBounds.top * largeMetrics.cellPixelHeight)
        assertThat((nonNullPx.maxY + 1).toFloat())
          .isAtMost(cellBounds.bottom * largeMetrics.cellPixelHeight)
      }
    }
  }

  @Test
  fun measureTextWithSkiko_italicOverhangingGlyphs_enclosesAllRenderedSkikoPixels() {
    val cases =
      listOf(
        Triple(
          "fff",
          32f,
          TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SANS_SERIF, weight = 400, italic = true),
        ),
        Triple(
          "jjj",
          48f,
          TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, weight = 700, italic = true),
        ),
        Triple(
          "jjj",
          140f,
          TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, weight = 700, italic = true),
        ),
      )
    val bx = 60f
    val by = 240f
    val canvasW = 400
    val canvasH = 360

    for ((text, textSize, typeface) in cases) {
      val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = textSize, typeface = typeface)
      val outBounds = FloatArray(4)
      measureTextWithSkiko(text, paint, fontBytes = null, outBounds = outBounds)

      SkikoCanvasBackend(canvasW, canvasH).use { backend ->
        backend.drawText(text, bx, by, paint, fontBytes = null)
        val px = findPixelBounds(backend.readRgbaRegion(), canvasW, canvasH)
        assertThat(px).isNotNull()
        val nonNullPx = px!!
        assertThat(nonNullPx.minX.toFloat()).isAtLeast(floor(bx + outBounds[0]))
        assertThat((nonNullPx.maxX + 1).toFloat()).isAtMost(ceil(bx + outBounds[2]))
        assertThat(nonNullPx.minY.toFloat()).isAtLeast(floor(by + outBounds[1]))
        assertThat((nonNullPx.maxY + 1).toFloat()).isAtMost(ceil(by + outBounds[3]))
      }
    }
  }

  @Test
  fun computeComplexTextDrawBounds_floatMaxTextSizeWideCells_remainsFiniteAndRendersPixels() {
    val wideMetrics =
      TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 20f, cellPixelHeight = 16f)
    val maxSizing =
      HybridTextSupport.resolveTextSizing(
        Float.MAX_VALUE,
        wideMetrics,
        true,
        allowFractional = true,
      )
    val maxPaint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = Float.MAX_VALUE)
    val maxTerm =
      UnicodeTextMeasurer.layoutText(
        text = "X",
        metrics = HybridTextSupport.scaledMetrics(wideMetrics, maxSizing.layoutScale),
        options =
          TextLayoutOptions(
            maxWidthPx = Float.MAX_VALUE,
            maxHeightPx = Float.MAX_VALUE,
            maxLines = 1,
          ),
      )
    val maxLayout =
      KittyTextLayout(
        terminalLayout = maxTerm,
        textScale = maxSizing.textScale,
        cellSpan = maxSizing.cellSpan,
        forceSkiko = maxSizing.forceSkiko,
        layoutScale = maxSizing.layoutScale,
      )
    val maxBounds = computeComplexTextDrawBounds(maxLayout, wideMetrics, maxPaint, fontBytes = null)
    assertThat(maxBounds.isValid).isTrue()
    assertThat(maxBounds.left.isFinite()).isTrue()
    assertThat(maxBounds.top.isFinite()).isTrue()
    assertThat(maxBounds.right.isFinite()).isTrue()
    assertThat(maxBounds.bottom.isFinite()).isTrue()
    assertThat(maxBounds.right).isGreaterThan(0f)
    assertThat(maxBounds.bottom).isGreaterThan(0f)

    // Drawing with downscaled CTM maps the clamped 16384px glyph into the viewport and renders
    // pixels rather than silently dropping via 0 * Infinity = NaN.
    SkikoCanvasBackend(256, 256).use { backend ->
      backend.concatMatrix(Matrix2D.IDENTITY.scale(0.01f, 0.01f))
      drawComplexTextLinesOnSkiko(backend, maxLayout, wideMetrics, maxPaint, fontBytes = null)
      assertThat(backend.dirtyBounds).isNotNull()
      assertThat(countNonTransparentPixels(backend.readRgbaRegion())).isGreaterThan(50)
    }
  }

  @Test
  fun scaledMetrics_tinySubnormalScale_returnsOriginalMetricsWithoutCrash() {
    val halfPxMetrics =
      TerminalMetrics(columns = 10, rows = 10, cellPixelWidth = 0.5f, cellPixelHeight = 0.5f)
    assertThat(HybridTextSupport.scaledMetrics(halfPxMetrics, Float.MIN_VALUE))
      .isEqualTo(halfPxMetrics)

    val tinyMetrics =
      TerminalMetrics(
        columns = 10,
        rows = 10,
        cellPixelWidth = 1e-25f,
        cellPixelHeight = 1e-25f,
        density = 1f,
      )
    assertThat(HybridTextSupport.scaledMetrics(tinyMetrics, 1e-25f)).isEqualTo(tinyMetrics)
  }

  @Test
  fun paintScaledGraphemeRow_intMaxValueRowWithMultiSpan_returnsEmptyWithoutOverflow() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    val style =
      ScaledTextStyle(
        fg = TerminalColor.Rgb(0xFFFFFFFF.toInt()),
        attrs = CellAttrs(),
        textScale = TextScale(2f),
        cellSpan = 2,
      )
    val occupied =
      HybridTextSupport.paintScaledGraphemeRow(
        grid = grid,
        startCol = 0,
        row = Int.MAX_VALUE,
        graphemes = UnicodeTextMeasurer.graphemes("AB"),
        style = style,
      )
    assertThat(occupied).isEqualTo(CellRect.EMPTY)
    assertThat(grid[0, 0].grapheme).isEqualTo(" ")
  }

  @Test
  fun paintNativeTextRunIfEligible_forceSkikoTrue_returnsFalseWithoutPaintingGrid() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { compositor ->
      val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 140f)
      val sizing = HybridTextSupport.resolveTextSizing(140f, metrics, true, allowFractional = true)
      assertThat(sizing.forceSkiko).isTrue()
      val painted =
        paintNativeTextRunIfEligible(
          run = TextRunRequest(text = "HI", x = 0f, y = 140f, rtl = false),
          paint = paint,
          sizing = sizing,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(painted).isFalse()
      assertThat(grid[0, 0].grapheme).isEqualTo(" ")
    }
  }

  @Test
  fun paintNativeComplexTextIfEligible_forceSkikoTrue_returnsFalseWithoutPaintingGrid() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    HybridLayerCompositor(metrics).use { compositor ->
      val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 140f)
      val sizing = HybridTextSupport.resolveTextSizing(140f, metrics, true, allowFractional = true)
      assertThat(sizing.forceSkiko).isTrue()
      val term =
        UnicodeTextMeasurer.layoutText(
          text = "HI",
          metrics = HybridTextSupport.scaledMetrics(metrics, sizing.layoutScale),
          options = TextLayoutOptions(maxWidthPx = 400f, maxHeightPx = 240f, maxLines = 1),
        )
      val layout =
        KittyTextLayout(
          terminalLayout = term,
          textScale = sizing.textScale,
          cellSpan = sizing.cellSpan,
          forceSkiko = true,
          layoutScale = sizing.layoutScale,
        )
      val painted =
        paintNativeComplexTextIfEligible(
          layout = layout,
          paint = paint,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(painted).isFalse()
      assertThat(grid[0, 0].grapheme).isEqualTo(" ")
    }
  }

  @Test
  fun resolveTextSizing_subUnitCellHeightWithFloatMaxTextSize_forcesSkikoMonotonically() {
    val subUnit =
      TerminalMetrics(columns = 10, rows = 10, cellPixelWidth = 0.5f, cellPixelHeight = 0.5f)
    for (allowFractional in listOf(false, true)) {
      val huge =
        HybridTextSupport.resolveTextSizing(1e38f, subUnit, true, allowFractional = allowFractional)
      val overflow =
        HybridTextSupport.resolveTextSizing(2e38f, subUnit, true, allowFractional = allowFractional)
      val maxFloat =
        HybridTextSupport.resolveTextSizing(
          Float.MAX_VALUE,
          subUnit,
          true,
          allowFractional = allowFractional,
        )
      assertThat(huge.forceSkiko).isTrue()
      assertThat(overflow.forceSkiko).isTrue()
      assertThat(overflow.layoutScale).isEqualTo(Float.MAX_VALUE)
      assertThat(maxFloat.forceSkiko).isTrue()
      assertThat(maxFloat.layoutScale).isEqualTo(Float.MAX_VALUE)
      assertThat(maxFloat.cellSpan).isEqualTo(1)
      assertThat(maxFloat.textScale).isEqualTo(TextScale.NORMAL)
    }

    // Negative control: subnormal underflow ratio stays 1x native without throwing.
    val underflow =
      HybridTextSupport.resolveTextSizing(Float.MIN_VALUE, metrics, true, allowFractional = true)
    assertThat(underflow.forceSkiko).isFalse()
    assertThat(underflow.cellSpan).isEqualTo(1)
    assertThat(underflow.layoutScale).isEqualTo(1f)
  }

  @Test
  fun paintNativeTextRunIfEligible_ineligibleMatrixOrPaint_returnsFalseWithoutMutatingGrid() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    val sizing = TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    val plainPaint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 16f)
    val gradient =
      GradientSpec.Linear(listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()), null, 0f, 0f, 10f, 0f, 0)
    val ineligibleCases =
      listOf(
        Matrix2D.IDENTITY.rotate(30f) to plainPaint,
        Matrix2D.IDENTITY.scale(2f, 2f) to plainPaint,
        Matrix2D.IDENTITY.skew(0.2f, 0f) to plainPaint,
        Matrix2D(0f, 0f, 0f, 0f, 0f, 0f) to plainPaint,
        Matrix2D.IDENTITY to plainPaint.copy(style = PaintBundle.STYLE_STROKE, strokeWidth = 2f),
        Matrix2D.IDENTITY to
          plainPaint.copy(style = PaintBundle.STYLE_FILL_AND_STROKE, strokeWidth = 2f),
        Matrix2D.IDENTITY to plainPaint.copy(gradient = gradient),
        Matrix2D.IDENTITY to plainPaint.copy(shaderId = 7),
        Matrix2D.IDENTITY to plainPaint.copy(textureShader = TextureShaderSpec(1, 0, 0, 0, 1)),
        Matrix2D.IDENTITY to
          plainPaint.copy(pathEffect = PaintPathEffects.discrete(8f, 4f).toList()),
        Matrix2D.IDENTITY to
          plainPaint.copy(
            colorFilter = ColorFilterSpec(0xFFFF0000.toInt(), PaintBundle.BLEND_MODE_SRC_IN),
          ),
        Matrix2D.IDENTITY to plainPaint.copy(blendMode = PaintBundle.BLEND_MODE_MULTIPLY),
        Matrix2D.IDENTITY to PaintState(color = 0x00FFFFFF, gradient = gradient),
        Matrix2D.IDENTITY to
          PaintState(color = 0x00FFFFFF, blendMode = PaintBundle.BLEND_MODE_CLEAR),
        Matrix2D.IDENTITY to PaintState(color = 0x00FFFFFF, blendMode = PaintBundle.BLEND_MODE_SRC),
      )

    HybridLayerCompositor(metrics).use { compositor ->
      for ((matrix, paint) in ineligibleCases) {
        val painted =
          paintNativeTextRunIfEligible(
            run = TextRunRequest(text = "HELLO", x = 8f, y = 16f, rtl = false),
            paint = paint,
            sizing = sizing,
            matrix = matrix,
            grid = grid,
            compositor = compositor,
          )
        assertThat(painted).isFalse()
        assertThat(grid[1, 0].grapheme).isEqualTo(" ")
        assertThat(compositor.overlapsText(CellRect(0, 0, metrics.columns, metrics.rows))).isFalse()
      }

      // Negative control: plain transparent fill is a native no-op; plain opaque fill paints grid.
      val transparentPlain =
        paintNativeTextRunIfEligible(
          run = TextRunRequest(text = "HELLO", x = 8f, y = 16f, rtl = false),
          paint = PaintState(color = 0x00FFFFFF, textSize = 16f),
          sizing = sizing,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(transparentPlain).isTrue()
      assertThat(grid[1, 0].grapheme).isEqualTo(" ")

      val eligible =
        paintNativeTextRunIfEligible(
          run = TextRunRequest(text = "HELLO", x = 8f, y = 16f, rtl = false),
          paint = plainPaint,
          sizing = sizing,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(eligible).isTrue()
      assertThat(grid[1, 0].grapheme).isEqualTo("H")
    }
  }

  @Test
  fun paintNativeComplexTextIfEligible_ineligibleMatrixOrPaint_returnsFalseWithoutMutatingGrid() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    val term =
      UnicodeTextMeasurer.layoutText(
        text = "AB",
        metrics = metrics,
        options = TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
      )
    val layout = KittyTextLayout(term, TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    val plainPaint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 16f)
    val gradient =
      GradientSpec.Linear(listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()), null, 0f, 0f, 10f, 0f, 0)
    val ineligibleCases =
      listOf(
        Matrix2D.IDENTITY.rotate(45f) to plainPaint,
        Matrix2D(0f, 0f, 0f, 0f, 0f, 0f) to plainPaint,
        Matrix2D.IDENTITY to plainPaint.copy(style = PaintBundle.STYLE_STROKE, strokeWidth = 2f),
        Matrix2D.IDENTITY to PaintState(color = 0x00FFFFFF, gradient = gradient),
        Matrix2D.IDENTITY to
          PaintState(color = 0x00FFFFFF, blendMode = PaintBundle.BLEND_MODE_CLEAR),
      )

    HybridLayerCompositor(metrics).use { compositor ->
      for ((matrix, paint) in ineligibleCases) {
        val painted =
          paintNativeComplexTextIfEligible(
            layout = layout,
            paint = paint,
            matrix = matrix,
            grid = grid,
            compositor = compositor,
          )
        assertThat(painted).isFalse()
        assertThat(grid[0, 0].grapheme).isEqualTo(" ")
        assertThat(compositor.overlapsText(CellRect(0, 0, metrics.columns, metrics.rows))).isFalse()
      }

      // Negative control: eligible identity matrix + plain fill paints cleanly.
      val eligible =
        paintNativeComplexTextIfEligible(
          layout = layout,
          paint = plainPaint,
          matrix = Matrix2D.IDENTITY,
          grid = grid,
          compositor = compositor,
        )
      assertThat(eligible).isTrue()
      assertThat(grid[0, 0].grapheme).isEqualTo("A")
    }
  }

  @Test
  fun computeComplexTextDrawBounds_tinyCellHeightWideCells_remainsFiniteAcrossAlignments() {
    val ultraWide =
      TerminalMetrics(columns = 40, rows = 20, cellPixelWidth = 100f, cellPixelHeight = 1e-35f)
    val alignments =
      listOf(CoreText.TEXT_ALIGN_START, CoreText.TEXT_ALIGN_CENTER, CoreText.TEXT_ALIGN_END)

    for (textSize in listOf(16f, 100f)) {
      val sizing =
        HybridTextSupport.resolveTextSizing(textSize, ultraWide, true, allowFractional = true)
      assertThat(sizing.forceSkiko).isTrue()
      val scaled = HybridTextSupport.scaledMetrics(ultraWide, sizing.layoutScale)
      val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = textSize)

      for (alignment in alignments) {
        val term =
          UnicodeTextMeasurer.layoutText(
            text = "ABCDEFGHIJ",
            metrics = scaled,
            options =
              TextLayoutOptions(
                maxWidthPx = scaled.viewportPixelWidth,
                maxHeightPx = scaled.viewportPixelHeight,
                maxLines = 2,
                alignment = alignment,
              ),
          )
        val layout =
          KittyTextLayout(
            terminalLayout = term,
            textScale = sizing.textScale,
            cellSpan = sizing.cellSpan,
            forceSkiko = sizing.forceSkiko,
            layoutScale = sizing.layoutScale,
          )
        val bounds = computeComplexTextDrawBounds(layout, ultraWide, paint, fontBytes = null)
        assertThat(bounds.isValid).isTrue()
        assertThat(bounds.left.isFinite()).isTrue()
        assertThat(bounds.top.isFinite()).isTrue()
        assertThat(bounds.right.isFinite()).isTrue()
        assertThat(bounds.bottom.isFinite()).isTrue()
        assertThat(bounds.right).isGreaterThan(0f)
        assertThat(bounds.bottom).isGreaterThan(0f)
      }
    }
  }

  @Test
  fun paintNativeTextRunIfEligible_nonRectClipOrLayerActive_returnsFalseNoMutation() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    val sizing = TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 16f)
    val run = TextRunRequest(text = "HELLO", x = 8f, y = 16f, rtl = false)
    val fullRect = CellRect(0, 0, metrics.columns, metrics.rows)

    HybridLayerCompositor(metrics).use { compositor ->
      compositor.save()
      compositor.recordClip(
        RecordedClip.RoundRect(80f, 40f, CornerRadii(8f, 8f, 8f, 8f)),
        Matrix2D.IDENTITY,
        isNonRect = true,
      )
      assertThat(compositor.hasNonRectClip).isTrue()
      assertThat(
          paintNativeTextRunIfEligible(run, paint, sizing, Matrix2D.IDENTITY, grid, compositor),
        )
        .isFalse()
      assertThat(grid[1, 0].grapheme).isEqualTo(" ")
      assertThat(compositor.overlapsText(fullRect)).isFalse()
      compositor.restore(Matrix2D.IDENTITY)

      compositor.startGraphicsLayer(80, 40, Matrix2D.IDENTITY)
      assertThat(compositor.isInsideGraphicsLayer).isTrue()
      assertThat(
          paintNativeTextRunIfEligible(run, paint, sizing, Matrix2D.IDENTITY, grid, compositor),
        )
        .isFalse()
      assertThat(grid[1, 0].grapheme).isEqualTo(" ")
      assertThat(compositor.overlapsText(fullRect)).isFalse()
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)

      // Negative control: once clip is restored and layer ends, native text paints normally.
      assertThat(compositor.hasNonRectClip).isFalse()
      assertThat(compositor.isInsideGraphicsLayer).isFalse()
      assertThat(
          paintNativeTextRunIfEligible(run, paint, sizing, Matrix2D.IDENTITY, grid, compositor),
        )
        .isTrue()
      assertThat(grid[1, 0].grapheme).isEqualTo("H")
      assertThat(compositor.overlapsText(CellRect(1, 0, 2, 1))).isTrue()
    }
  }

  @Test
  fun paintNativeComplexTextIfEligible_nonRectClipOrLayerActive_returnsFalseNoMutation() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    val term =
      UnicodeTextMeasurer.layoutText(
        text = "AB",
        metrics = metrics,
        options = TextLayoutOptions(alignment = CoreText.TEXT_ALIGN_START),
      )
    val layout = KittyTextLayout(term, TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    val paint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 16f)
    val fullRect = CellRect(0, 0, metrics.columns, metrics.rows)

    HybridLayerCompositor(metrics).use { compositor ->
      compositor.save()
      compositor.recordClip(
        RecordedClip.RoundRect(80f, 40f, CornerRadii(8f, 8f, 8f, 8f)),
        Matrix2D.IDENTITY,
        isNonRect = true,
      )
      assertThat(compositor.hasNonRectClip).isTrue()
      assertThat(
          paintNativeComplexTextIfEligible(layout, paint, Matrix2D.IDENTITY, grid, compositor),
        )
        .isFalse()
      assertThat(grid[0, 0].grapheme).isEqualTo(" ")
      assertThat(compositor.overlapsText(fullRect)).isFalse()
      compositor.restore(Matrix2D.IDENTITY)

      compositor.startGraphicsLayer(80, 40, Matrix2D.IDENTITY)
      assertThat(compositor.isInsideGraphicsLayer).isTrue()
      assertThat(
          paintNativeComplexTextIfEligible(layout, paint, Matrix2D.IDENTITY, grid, compositor),
        )
        .isFalse()
      assertThat(grid[0, 0].grapheme).isEqualTo(" ")
      assertThat(compositor.overlapsText(fullRect)).isFalse()
      compositor.endGraphicsLayer(Matrix2D.IDENTITY)

      // Negative control: once clip is restored and layer ends, native complex text paints.
      assertThat(compositor.hasNonRectClip).isFalse()
      assertThat(compositor.isInsideGraphicsLayer).isFalse()
      assertThat(
          paintNativeComplexTextIfEligible(layout, paint, Matrix2D.IDENTITY, grid, compositor),
        )
        .isTrue()
      assertThat(grid[0, 0].grapheme).isEqualTo("A")
      assertThat(compositor.overlapsText(CellRect(0, 0, 1, 1))).isTrue()
    }
  }

  @Test
  fun resolveTextSizing_subnormalUnderflowRatio_preservesMonotonicMinimumScale() {
    val underflow =
      HybridTextSupport.resolveTextSizing(9.8e-45f, metrics, true, allowFractional = true)
    val larger =
      HybridTextSupport.resolveTextSizing(9.9e-44f, metrics, true, allowFractional = true)
    val normal = HybridTextSupport.resolveTextSizing(16f, metrics, true, allowFractional = true)

    assertThat(underflow.forceSkiko).isFalse()
    assertThat(underflow.cellSpan).isEqualTo(1)
    assertThat(underflow.textScale.factor).isWithin(1e-6f).of(1f / 15f)
    assertThat(underflow.textScale.factor).isAtMost(larger.textScale.factor)
    assertThat(larger.textScale.factor).isAtMost(normal.textScale.factor)

    val hugeCell =
      TerminalMetrics(columns = 10, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 1e35f)
    val hugeUnderflow =
      HybridTextSupport.resolveTextSizing(1e-20f, hugeCell, true, allowFractional = true)
    val hugeLarger =
      HybridTextSupport.resolveTextSizing(1e-10f, hugeCell, true, allowFractional = true)
    assertThat(hugeUnderflow.textScale.factor).isWithin(1e-6f).of(1f / 15f)
    assertThat(hugeUnderflow.textScale.factor).isAtMost(hugeLarger.textScale.factor)

    // Negative control: integer-only mode clamps tiny positive ratios to 1.0x.
    val integerMode =
      HybridTextSupport.resolveTextSizing(9.8e-45f, metrics, true, allowFractional = false)
    assertThat(integerMode.textScale).isEqualTo(TextScale.NORMAL)
    assertThat(integerMode.cellSpan).isEqualTo(1)
    assertThat(integerMode.forceSkiko).isFalse()
  }

  @Test
  fun paintScaledGraphemeRow_nonPositiveCellSpan_returnsEmptyWithoutMutatingGrid() {
    val grid = CellGrid(metrics.columns, metrics.rows)
    val graphemes = UnicodeTextMeasurer.graphemes("Hello")

    for (badSpan in listOf(0, -1, -2, Int.MIN_VALUE)) {
      assertThat(computeScaledRowBounds(startCol = 2, row = 0, graphemes, cellSpan = badSpan))
        .isEqualTo(CellRect.EMPTY)
      val style =
        ScaledTextStyle(
          fg = TerminalColor.Rgb(0xFFFFFFFF.toInt()),
          attrs = CellAttrs(),
          textScale = TextScale.NORMAL,
          cellSpan = badSpan,
        )
      val occupied =
        HybridTextSupport.paintScaledGraphemeRow(grid, startCol = 2, row = 0, graphemes, style)
      assertThat(occupied).isEqualTo(CellRect.EMPTY)
      for (col in 0 until metrics.columns) {
        assertThat(grid[col, 0].grapheme).isEqualTo(" ")
      }
    }

    // Negative control: positive cellSpan paints cleanly and returns occupied bounds.
    val validStyle =
      ScaledTextStyle(
        fg = TerminalColor.Rgb(0xFFFFFFFF.toInt()),
        attrs = CellAttrs(),
        textScale = TextScale.NORMAL,
        cellSpan = 1,
      )
    val painted =
      HybridTextSupport.paintScaledGraphemeRow(grid, startCol = 2, row = 0, graphemes, validStyle)
    assertThat(painted).isEqualTo(CellRect(2, 0, 7, 1))
    assertThat(grid[2, 0].grapheme).isEqualTo("H")
  }
}

private data class PixelBounds(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int)

private fun countNonTransparentPixels(rgba: ByteArray): Int {
  var count = 0
  var i = 3
  while (i < rgba.size) {
    if ((rgba[i].toInt() and 0xFF) > 0) count++
    i += 4
  }
  return count
}

private fun findPixelBounds(rgba: ByteArray, width: Int, height: Int): PixelBounds? {
  var minX = width
  var minY = height
  var maxX = -1
  var maxY = -1
  for (y in 0 until height) {
    val rowStart = y * width * 4
    for (x in 0 until width) {
      if ((rgba[rowStart + x * 4 + 3].toInt() and 0xFF) == 0) continue
      minX = minOf(minX, x)
      maxX = maxOf(maxX, x)
      minY = minOf(minY, y)
      maxY = maxOf(maxY, y)
    }
  }
  return if (maxX >= minX && maxY >= minY) PixelBounds(minX, minY, maxX, maxY) else null
}
