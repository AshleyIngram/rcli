package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TypefaceSpec
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

class SkikoCanvasBackendDirtyAndEdgeTest {

  @Test
  fun dirtyBounds_unboundedBlurredSaveLayerDirectAndNestedGraphicsLayer_enclosesAllBlurPixels() {
    SkikoCanvasBackend(128, 128).use { backend ->
      val mark = backend.saveLayer(bounds = null, alpha = 1f, blurRadiusX = 8f, blurRadiusY = 8f)
      backend.drawRect(54f, 54f, 74f, 74f, PaintState(color = 0xFFFF0000.toInt()))
      backend.restoreToCount(mark)
      assertThat(backend.saveCount).isEqualTo(1)
      // Verify blur actually spread beyond the 54..74 rect and dirtyBounds contains every pixel.
      val directPx = backend.readRgbaRegion()
      assertThat(alphaAt(directPx, 128, 45, 64)).isGreaterThan(0)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Unbounded blurred saveLayer enclosing a nested GraphicsLayer.
      backend.clear(0)
      val mark2 = backend.saveLayer(bounds = null, alpha = 1f, blurRadiusX = 8f, blurRadiusY = 8f)
      backend.startGraphicsLayer(20, 20)
      backend.drawRect(0f, 0f, 20f, 20f, PaintState(color = 0xFF00FF00.toInt()))
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 54f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 54f,
        ),
      )
      backend.endGraphicsLayer()
      backend.restoreToCount(mark2)
      val nestedPx = backend.readRgbaRegion()
      assertThat(alphaAt(nestedPx, 128, 45, 64)).isGreaterThan(0)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun dirtyBounds_inverseFillPathsIncludingEmptyInverse_marksFullSurfaceAndEnclosesAllPixels() {
    SkikoCanvasBackend(64, 64).use { backend ->
      val red = PaintState(color = 0xFFFF0000.toInt(), antiAlias = false)
      backend.paths.put(1, squarePathData(24f, 24f, 40f, 40f), winding = 2)
      backend.drawPath(1, red)
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 64, 64))
      assertThat(alphaAt(backend.readRgbaRegion(), 64, 2, 2)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)

      backend.clear(0)
      backend.paths.put(2, squarePathData(24f, 24f, 40f, 40f), winding = 3)
      backend.drawPath(2, red)
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 64, 64))
      assertThat(alphaAt(backend.readRgbaRegion(), 64, 2, 2)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Empty inverse-fill path fills the entire surface rather than returning early.
      backend.clear(0)
      backend.paths.put(3, floatArrayOf(PathData.DONE_NAN), winding = 2)
      backend.drawPath(3, red)
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 64, 64))
      assertThat(alphaAt(backend.readRgbaRegion(), 64, 32, 32)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun dirtyBounds_diagonalSquareCapAndLargeStrokeWidth_enclosesAllStrokedPixels() {
    SkikoCanvasBackend(180, 180).use { backend ->
      val squareStroke =
        PaintState(
          color = 0xFFFFFFFF.toInt(),
          style = PaintBundle.STYLE_STROKE,
          strokeWidth = 40f,
          strokeCap = 2, // SQUARE cap.
          strokeMiter = 1f,
          antiAlias = false,
        )
      backend.drawLine(60f, 60f, 120f, 120f, squareStroke)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }

    SkikoCanvasBackend(800, 800).use { large ->
      val hugeStroke =
        PaintState(
          color = 0xFFFF0000.toInt(),
          style = PaintBundle.STYLE_STROKE,
          strokeWidth = 600f,
          antiAlias = false,
        )
      large.drawRect(380f, 380f, 420f, 420f, hugeStroke)
      assertThat(alphaAt(large.readRgbaRegion(), 800, 90, 400)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(large)
    }
  }

  @Test
  fun dirtyBounds_drawLineDefaultStyleFillAndStrokeWidth_enclosesAllStrokedPixels() {
    SkikoCanvasBackend(200, 200).use { backend ->
      // Default PaintState has style = STYLE_FILL, yet Skia drawLine always strokes.
      val defaultFillThickLine =
        PaintState(
          color = 0xFFFF0000.toInt(),
          strokeWidth = 40f,
          strokeCap = 2, // SQUARE cap.
          antiAlias = false,
        )
      backend.drawLine(60f, 100f, 140f, 100f, defaultFillThickLine)
      val pixels = backend.readRgbaRegion()
      assertThat(alphaAt(pixels, 200, 42, 82)).isEqualTo(255)
      assertThat(alphaAt(pixels, 200, 158, 118)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Diagonal 45-degree SQUARE cap line under default STYLE_FILL with small miter.
      backend.clear(0)
      backend.drawLine(60f, 60f, 140f, 140f, defaultFillThickLine.copy(strokeMiter = 1f))
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Hairline (strokeWidth = 0f) under downscale still encloses all rendered pixels.
      backend.clear(0)
      backend.save()
      backend.scale(0.25f, 0.25f)
      backend.drawLine(80f, 200f, 640f, 200f, PaintState(color = 0xFF00FF00.toInt()))
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun dirtyBounds_strokedInverseFillPaths_marksFullSurfaceWithTightNegativeControl() {
    val stroke =
      PaintState(
        color = 0xFF0000FF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(100, 100).use { backend ->
      // Direct stroked INVERSE_EVEN_ODD (2) and INVERSE_WINDING (3).
      for (winding in listOf(2, 3)) {
        backend.clear(0)
        backend.paths.put(1, squarePathData(40f, 40f, 60f, 60f), winding = winding)
        backend.drawPath(1, stroke)
        assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 100, 100))
        assertThat(alphaAt(backend.readRgbaRegion(), 100, 2, 2)).isEqualTo(255)
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Trimmed stroked inverse-fill path.
      backend.clear(0)
      backend.paths.put(2, squarePathData(30f, 30f, 70f, 70f), winding = 2)
      backend.drawPath(2, stroke, start = 0.1f, end = 0.7f)
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 100, 100))
      assertThat(alphaAt(backend.readRgbaRegion(), 100, 2, 2)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Stroked drawTweenPath with inverse winding.
      backend.clear(0)
      backend.paths.put(3, squarePathData(25f, 25f, 55f, 55f), winding = 3)
      backend.paths.put(4, squarePathData(45f, 45f, 75f, 75f), winding = 3)
      backend.drawTweenPath(3, 4, tween = 0.5f, paint = stroke)
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 100, 100))
      assertThat(alphaAt(backend.readRgbaRegion(), 100, 2, 2)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Negative control: non-inverse winding keeps tight dirtyBounds strictly inside surface.
      backend.clear(0)
      backend.paths.put(5, squarePathData(40f, 40f, 60f, 60f), winding = 0)
      backend.drawPath(5, stroke)
      val tight = backend.dirtyBounds
      assertThat(tight).isNotNull()
      assertThat(tight!!.left).isGreaterThan(0)
      assertThat(tight.right).isLessThan(100)
      assertThat(alphaAt(backend.readRgbaRegion(), 100, 2, 2)).isEqualTo(0)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun dirtyBounds_nestedExtremeScaleBlurredSaveLayers_saturatesWithoutInfinityCollapse() {
    SkikoCanvasBackend(64, 64).use { backend ->
      backend.save()
      backend.scale(1e37f, 1e37f)
      backend.saveLayer(bounds = null, blurRadiusX = 8f, blurRadiusY = 8f)
      backend.saveLayer(bounds = null, blurRadiusX = 8f, blurRadiusY = 8f)
      backend.setMatrix(Matrix2D.IDENTITY)
      backend.drawRect(24f, 24f, 40f, 40f, PaintState(color = 0xFFFF0000.toInt()))
      backend.restoreToCount(1)
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 64, 64))
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun gradients_extremeConicalLinearAndRadialRatios_fallsBackWithoutNullptr() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val colors = listOf(red, blue)
    val extremeSpecs =
      listOf(
        // radius / dist overflows float32
        GradientSpec.TwoPointRadial(colors, null, 0f, 0f, 1e38f, 0.1f, 0f, 0f, 0),
        // center / dist overflows float32
        GradientSpec.TwoPointRadial(colors, null, 1e36f, 0f, 0f, 1e36f, 2e-3f, 2e-3f, 0),
        // focal scale * (center / dist) overflows float32
        GradientSpec.TwoPointRadial(colors, null, 1e34f, 0f, 1f, 1e34f, 2e-3f, 1e-3f, 0),
        // concentric center / maxRadius overflows float32
        GradientSpec.TwoPointRadial(colors, null, 1e36f, 0f, 0f, 1e36f, 0f, 2e-3f, 0),
        // unit-space radius underflow
        GradientSpec.TwoPointRadial(colors, null, 0f, 0f, 1e-2f, 1e37f, 0f, 2e-2f, 0),
        // distD in (SK_ScalarNearlyZero, 1e-3] with extreme radius/coords
        GradientSpec.TwoPointRadial(colors, null, 0f, 0f, 1e37f, 5e-4f, 0f, 0f, 0),
        GradientSpec.TwoPointRadial(colors, null, 0f, 1e36f, 0f, 5e-4f, 1e36f, 1f, 0),
        GradientSpec.TwoPointRadial(colors, null, 1e37f, 0f, 1e37f, 1e37f, 2.45e-4f, 0f, 0),
        GradientSpec.TwoPointRadial(colors, null, 0f, 0f, 1e37f, 1e-3f, 0f, 0f, 0),
        // linear center / dist overflows float32
        GradientSpec.Linear(colors, null, 1e36f, 0f, 1e36f, 2e-3f, 0),
        // radial center / radius overflows float32
        GradientSpec.Radial(colors, null, 1e36f, 0f, 2e-3f, 0),
      )
    SkikoCanvasBackend(16, 16).use { backend ->
      for (spec in extremeSpecs) {
        backend.clear(0)
        backend.drawRect(0f, 0f, 16f, 16f, PaintState(gradient = spec))
        assertThat(alphaAt(backend.readRgbaRegion(), 16, 8, 8)).isEqualTo(255)
      }
      // Negative control: normal finite conical gradient with small distD renders distinct colors.
      backend.clear(0)
      val normalSmallDist =
        GradientSpec.TwoPointRadial(colors, null, 8f, 8f, 0f, 8.0005f, 8f, 8f, 0)
      backend.drawRect(0f, 0f, 16f, 16f, PaintState(gradient = normalSmallDist))
      val px = backend.readRgbaRegion()
      assertThat(px[(8 * 16 + 8) * 4].toInt() and 0xFF).isGreaterThan(200)
      assertThat(px[(0 * 16 + 0) * 4 + 2].toInt() and 0xFF).isGreaterThan(200)
    }
  }

  @Test
  fun gradients_conicalUnitSpaceRadiusCollapse_fallsBackWithoutNullptr() {
    val colors = listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt())
    fun conical(r0: Float, x1: Float, y1: Float, r1: Float, mode: Int = 0) =
      GradientSpec.TwoPointRadial(colors, null, 0f, 0f, r0, x1, y1, r1, mode)

    val collapsedSpecs =
      listOf(
        // 1-ULP radius difference collapses under float32 division (r0 / d == r1 / d)
        conical(8190f, 1.999f, 0f, Math.nextUp(8190f)),
        conical(8190f, 1.4f, 1.4f, Math.nextUp(8190f)),
        conical(1_000_000f, 1.5f, 0f, Math.nextUp(1_000_000f)),
        conical(1_000_000f, 0.7f, 0f, Math.nextUp(1_000_000f)),
        conical(1_000_000f, 3.0f, 0f, Math.nextUp(1_000_000f)),
        conical(1e30f, 100f, 0f, Math.nextUp(1e30f)),
        conical(1e30f, 0f, 1e13f, Math.nextUp(1e30f), mode = 2),
        // Extreme unit-space r1Norm^2 overflow in Skia FocalData::set
        conical(0f, 1f, 0f, 1e20f),
        conical(1e20f, 1f, 0f, 0f),
      )
    SkikoCanvasBackend(16, 16).use { backend ->
      for (spec in collapsedSpecs) {
        backend.clear(0)
        backend.drawRect(0f, 0f, 16f, 16f, PaintState(gradient = spec))
        val px = backend.readRgbaRegion()
        assertThat(alphaAt(px, 16, 8, 8)).isEqualTo(255)
        // Fallback shader is solid colors.last() (blue).
        assertThat(px[(8 * 16 + 8) * 4 + 2].toInt() and 0xFF).isEqualTo(255)
      }

      // Negative control 1: normal non-degenerate conical gradient (r0=2, r1=12, d=4) renders
      // distinct start (red) and end (blue) pixels instead of solid fallback.
      backend.clear(0)
      val normalConical = GradientSpec.TwoPointRadial(colors, null, 4f, 8f, 2f, 8f, 8f, 12f, 0)
      backend.drawRect(0f, 0f, 16f, 16f, PaintState(gradient = normalConical))
      val normalPx = backend.readRgbaRegion()
      assertThat(normalPx[(8 * 16 + 4) * 4].toInt() and 0xFF).isGreaterThan(200)
      assertThat(normalPx[(8 * 16 + 4) * 4 + 2].toInt() and 0xFF).isLessThan(50)
      assertThat(normalPx[(15 * 16 + 15) * 4 + 2].toInt() and 0xFF).isGreaterThan(150)

      // Negative control 2: equal-radii strip conical gradient still renders distinct colors.
      backend.clear(0)
      val stripConical = GradientSpec.TwoPointRadial(colors, null, 8f, 8f, 4f, 14f, 8f, 4f, 0)
      backend.drawRect(0f, 0f, 16f, 16f, PaintState(gradient = stripConical))
      val stripPx = backend.readRgbaRegion()
      assertThat(stripPx[(8 * 16 + 4) * 4].toInt() and 0xFF).isGreaterThan(200)
      assertThat(stripPx[(8 * 16 + 4) * 4 + 2].toInt() and 0xFF).isLessThan(50)
      assertThat(stripPx[(8 * 16 + 14) * 4 + 2].toInt() and 0xFF).isGreaterThan(200)
    }
  }

  @Test
  fun pathEffects_extremeDiscreteDeviationComposedWithDash_completesPromptlyWithoutHang() {
    val composed =
      PaintPathEffects.compose(
          PaintPathEffects.discrete(1.001e-3f, Float.MAX_VALUE),
          PaintPathEffects.dash(0f, 6e-4f, 6e-4f),
        )
        .toList()
    val paint =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        pathEffect = composed,
      )
    SkikoCanvasBackend(32, 32).use { backend ->
      backend.drawLine(0f, 16f, 32f, 16f, paint)
      assertThat(backend.dirtyBounds).isNotNull()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Boundary-threshold composed Discrete + Dash with Float.MAX_VALUE deviation stays fast.
      val boundaryComposed =
        PaintPathEffects.compose(
            PaintPathEffects.discrete(0.25f, Float.MAX_VALUE),
            PaintPathEffects.dash(0f, 0.15f, 0.15f),
          )
          .toList()
      backend.clear(0)
      backend.drawLine(0f, 16f, 32f, 16f, paint.copy(pathEffect = boundaryComposed))
      assertThat(backend.dirtyBounds).isNotNull()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Large segLen with Float.MAX_VALUE deviation is capped at MAX_DISCRETE_DEVIATION.
      backend.clear(0)
      backend.drawLine(
        0f,
        16f,
        32f,
        16f,
        paint.copy(pathEffect = PaintPathEffects.discrete(200f, Float.MAX_VALUE).toList()),
      )
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 32, 32))
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun dirtyBounds_fillWithDiscreteAndPathDashEffects_enclosesExpandedGeometry() {
    SkikoCanvasBackend(200, 200).use { backend ->
      val discreteFill =
        PaintState(
          color = 0xFFFF0000.toInt(),
          style = PaintBundle.STYLE_FILL,
          pathEffect = PaintPathEffects.discrete(5f, 30f).toList(),
        )
      backend.drawRect(80f, 80f, 120f, 120f, discreteFill)
      assertAllNonTransparentInsideDirtyBounds(backend)

      backend.clear(0)
      backend.paths.put(1, squarePathData(-15f, -15f, 15f, 15f))
      val pathDashFill =
        PaintState(
          color = 0xFF00FF00.toInt(),
          style = PaintBundle.STYLE_FILL,
          pathEffect = PaintPathEffects.pathDash(1, 30f, 0f, 0).toList(),
        )
      backend.drawLine(40f, 100f, 160f, 100f, pathDashFill)
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun dirtyBounds_italicSerifTextOverhangs_enclosesAllGlyphInkPixels() {
    SkikoCanvasBackend(220, 120).use { backend ->
      val italic =
        PaintState(
          color = 0xFFFFFFFF.toInt(),
          textSize = 64f,
          typeface = TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, 400, italic = true),
        )
      backend.drawText("jjjjj", 50f, 80f, italic)
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)

      backend.clear(0)
      backend.drawText("fWjQ", 40f, 70f, italic.copy(textSize = 48f))
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun graphicsLayer_positiveBlurRotationScaleRoundRectAndNestedStack_rendersAndEnclosesDirty() {
    SkikoCanvasBackend(120, 120).use { backend ->
      // Positive HAS_BLUR spreads halo outside 40..80 box and dirtyBounds contains all halo pixels.
      backend.startGraphicsLayer(40, 40)
      backend.drawRect(10f, 10f, 30f, 30f, PaintState(color = 0xFFFF0000.toInt()))
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 40f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 40f,
          GraphicsLayerModifierOperation.HAS_BLUR to true,
          GraphicsLayerModifierOperation.BLUR_RADIUS_X to 6f,
          GraphicsLayerModifierOperation.BLUR_RADIUS_Y to 6f,
        ),
      )
      backend.endGraphicsLayer()
      val blurredPx = backend.readRgbaRegion()
      assertThat(alphaAt(blurredPx, 120, 45, 60)).isGreaterThan(0)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // ROTATION_Z (90 deg) + SCALE_X/Y (2x) + TRANSFORM_ORIGIN (0, 0) + SHAPE_ROUND_RECT.
      backend.clear(0)
      backend.startGraphicsLayer(20, 20)
      backend.drawRect(0f, 0f, 20f, 20f, PaintState(color = 0xFF0000FF.toInt(), antiAlias = false))
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 60f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 40f,
          GraphicsLayerModifierOperation.TRANSFORM_ORIGIN_X to 0f,
          GraphicsLayerModifierOperation.TRANSFORM_ORIGIN_Y to 0f,
          GraphicsLayerModifierOperation.ROTATION_Z to 90f,
          GraphicsLayerModifierOperation.SCALE_X to 2f,
          GraphicsLayerModifierOperation.SCALE_Y to 2f,
          GraphicsLayerModifierOperation.SHAPE to GraphicsLayerModifierOperation.SHAPE_ROUND_RECT,
          GraphicsLayerModifierOperation.SHAPE_RADIUS to 8f,
        ),
      )
      backend.endGraphicsLayer()
      val transformed = backend.readRgbaRegion()
      // [0..20]x[0..20] scaled 2x -> [0..40]x[0..40], rotated +90 deg CW around (60,40) ->
      // [20..60]x[40..80].
      assertThat(alphaAt(transformed, 120, 40, 60)).isEqualTo(255)
      // Rounded corner at (59, 40) is clipped outside round-rect radius.
      assertThat(alphaAt(transformed, 120, 59, 40)).isEqualTo(0)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Nested startGraphicsLayer stack: inner blue layer composites into outer red layer onto
      // root.
      backend.clear(0)
      backend.startGraphicsLayer(40, 40)
      backend.drawRect(0f, 0f, 40f, 40f, PaintState(color = 0xFFFF0000.toInt(), antiAlias = false))
      backend.startGraphicsLayer(16, 16)
      backend.drawRect(0f, 0f, 16f, 16f, PaintState(color = 0xFF0000FF.toInt(), antiAlias = false))
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 12f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 12f,
        ),
      )
      backend.endGraphicsLayer()
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 10f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 10f,
        ),
      )
      backend.endGraphicsLayer()
      val nested = backend.readRgbaRegion()
      // Outer red at (12, 12); inner blue at (10+20, 10+20) = (30, 30).
      assertThat(nested[(12 * 120 + 12) * 4].toInt() and 0xFF).isEqualTo(255)
      assertThat(nested[(30 * 120 + 30) * 4 + 2].toInt() and 0xFF).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun transforms_extremePivotOverflowInScaleAndRotate_ignoresWithoutThrowing() {
    val red = PaintState(color = 0xFFFF0000.toInt(), antiAlias = false)
    SkikoCanvasBackend(64, 64).use { backend ->
      // Overflowing pivot translations must be ignored cleanly rather than throwing.
      backend.scale(sx = 1e20f, sy = 1f, pivotX = 1e20f, pivotY = 0f)
      backend.scale(sx = 1f, sy = 1e20f, pivotX = 0f, pivotY = 1e20f)
      backend.scale(sx = -Float.MAX_VALUE, sy = 1f, pivotX = 2f, pivotY = 0f)
      backend.rotate(degrees = 180f, pivotX = 0f, pivotY = 3e38f)
      backend.rotate(degrees = 90f, pivotX = 3e38f, pivotY = 3e38f)

      // Matrix stays identity after ignored transforms.
      backend.drawRect(4f, 4f, 12f, 12f, red)
      val idPx = backend.readRgbaRegion()
      assertThat(alphaAt(idPx, 64, 8, 8)).isEqualTo(255)
      assertThat(alphaAt(idPx, 64, 24, 24)).isEqualTo(0)

      // Extreme finite scale projecting past Float.MAX_VALUE saturates dirtyBounds in Double.
      backend.clear(0)
      backend.save()
      backend.scale(1e30f, 1e30f)
      backend.drawRect(-1e20f, -1e20f, 1e20f, 1e20f, red)
      backend.restore()
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 64, 64))
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Negative control: normal finite pivot scale maps [10..20] around pivot (10,10) to [10..30].
      backend.clear(0)
      backend.save()
      backend.scale(2f, 2f, pivotX = 10f, pivotY = 10f)
      backend.drawRect(10f, 10f, 20f, 20f, red)
      backend.restore()
      val scaledPx = backend.readRgbaRegion()
      assertThat(alphaAt(scaledPx, 64, 25, 25)).isEqualTo(255)
      assertThat(alphaAt(scaledPx, 64, 5, 5)).isEqualTo(0)

      // Negative control: normal 90-degree CW pivot rotation around (32,32) moves [32..48]x[16..32]
      // into [32..48]x[32..48].
      backend.clear(0)
      backend.save()
      backend.rotate(90f, pivotX = 32f, pivotY = 32f)
      backend.drawRect(32f, 16f, 48f, 32f, red)
      backend.restore()
      val rotPx = backend.readRgbaRegion()
      assertThat(alphaAt(rotPx, 64, 40, 40)).isEqualTo(255)
      assertThat(alphaAt(rotPx, 64, 40, 24)).isEqualTo(0)
    }
  }

  @Test
  fun pathEffects_nestedAmplifyingComposeAndLargePathDashStamp_completesPromptly() {
    val baseStroke =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(64, 64).use { backend ->
      backend.paths.put(1, squarePathData(-4f, -4f, 4f, 4f))
      backend.paths.put(2, manySegmentPathData(5_000))

      val pd = PaintPathEffects.pathDash(1, 0.25f, 0f, 0)
      val disc = PaintPathEffects.discrete(0.25f, 8f)
      var deepDiscrete = disc
      repeat(7) { deepDiscrete = PaintPathEffects.compose(disc, deepDiscrete) }
      var oversizedSum = PaintPathEffects.dash(0f, 4f, 4f)
      repeat(4) { oversizedSum = PaintPathEffects.sum(oversizedSum, oversizedSum) }

      val rejectedPayloads =
        listOf(
          // 3-leaf PathDash compose
          PaintPathEffects.compose(pd, PaintPathEffects.compose(pd, pd)).toList(),
          // 4-leaf Discrete compose
          PaintPathEffects.compose(
              disc,
              PaintPathEffects.compose(disc, PaintPathEffects.compose(disc, disc)),
            )
            .toList(),
          // depth-8 Discrete compose
          deepDiscrete.toList(),
          // 5,000-segment PathDash stamp
          PaintPathEffects.pathDash(2, 0.25f, 0f, 0).toList(),
          // depth-4 balanced 31-node SUM tree exceeding MAX_PATH_EFFECT_NODES (16)
          oversizedSum.toList(),
        )

      for (payload in rejectedPayloads) {
        assertThat(pathEffectPad(payload, backend.paths::get)).isEqualTo(0f)
        backend.clear(0)
        backend.drawLine(0f, 32f, 64f, 32f, baseStroke.copy(pathEffect = payload))
        assertThat(alphaAt(backend.readRgbaRegion(), 64, 32, 32)).isEqualTo(255)
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Negative control 1: valid Compose(Discrete, Dash) still renders distinct pixels vs solid.
      backend.clear(0)
      backend.drawLine(0f, 32f, 64f, 32f, baseStroke)
      val solidPx = backend.readRgbaRegion()

      val validCompose =
        PaintPathEffects.compose(
            PaintPathEffects.discrete(4f, 2f),
            PaintPathEffects.dash(0f, 8f, 8f),
          )
          .toList()
      assertThat(pathEffectPad(validCompose, backend.paths::get)).isGreaterThan(0f)
      backend.clear(0)
      backend.drawLine(0f, 32f, 64f, 32f, baseStroke.copy(pathEffect = validCompose))
      assertThat(backend.readRgbaRegion()).isNotEqualTo(solidPx)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Negative control 2: valid small-stamp PathDash renders stamps with gaps.
      val validPathDash = PaintPathEffects.pathDash(1, 16f, 0f, 0).toList()
      assertThat(pathEffectPad(validPathDash, backend.paths::get)).isGreaterThan(0f)
      backend.clear(0)
      backend.drawLine(8f, 32f, 56f, 32f, baseStroke.copy(pathEffect = validPathDash))
      val stampedPx = backend.readRgbaRegion()
      assertThat(stampedPx.any { it != 0.toByte() }).isTrue()
      assertThat(alphaAt(stampedPx, 64, 16, 32)).isEqualTo(0)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }
}

class SkikoCanvasBackendHardeningTest {

  @Test
  fun dirtyBounds_blurredRotatedScaledGraphicsLayer_enclosesAllPixels() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    SkikoCanvasBackend(256, 256).use { backend ->
      // Reproducers 1 & 2: rotated scaled blurred GraphicsLayer across CLAMP/REPEAT/MIRROR.
      for (tileMode in listOf(0, 1, 2)) {
        for (scale in listOf(0.5f, 1.0f)) {
          backend.clear(0)
          backend.startGraphicsLayer(10, 10)
          backend.drawRect(0f, 0f, 10f, 10f, red)
          backend.setGraphicsLayer(
            mapOf(
              GraphicsLayerModifierOperation.TRANSLATION_X to 123f,
              GraphicsLayerModifierOperation.TRANSLATION_Y to 123f,
              GraphicsLayerModifierOperation.ROTATION_Z to 30f,
              GraphicsLayerModifierOperation.SCALE_X to scale,
              GraphicsLayerModifierOperation.SCALE_Y to scale,
              GraphicsLayerModifierOperation.HAS_BLUR to true,
              GraphicsLayerModifierOperation.BLUR_RADIUS_X to 2.7f,
              GraphicsLayerModifierOperation.BLUR_RADIUS_Y to 2.7f,
              GraphicsLayerModifierOperation.BLUR_TILE_MODE to tileMode,
            ),
          )
          backend.endGraphicsLayer()
          assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
          assertAllNonTransparentInsideDirtyBounds(backend)
        }

        // Reproducer 3: outer scale + skew with rotated anisotropic blurred GraphicsLayer.
        backend.clear(0)
        backend.save()
        backend.scale(1.1504455f, 1f, pivotX = 128f, pivotY = 128f)
        backend.skew(-0.06097114f, 0f)
        backend.startGraphicsLayer(40, 40)
        backend.drawRect(0f, 0f, 40f, 40f, red)
        backend.setGraphicsLayer(
          mapOf(
            GraphicsLayerModifierOperation.TRANSLATION_X to 108f,
            GraphicsLayerModifierOperation.TRANSLATION_Y to 108f,
            GraphicsLayerModifierOperation.ROTATION_Z to 232.18663f,
            GraphicsLayerModifierOperation.SCALE_X to 1.4885505f,
            GraphicsLayerModifierOperation.SCALE_Y to 0.54012674f,
            GraphicsLayerModifierOperation.HAS_BLUR to true,
            GraphicsLayerModifierOperation.BLUR_RADIUS_X to 1.7768736f,
            GraphicsLayerModifierOperation.BLUR_RADIUS_Y to 3.3302002f,
            GraphicsLayerModifierOperation.BLUR_TILE_MODE to tileMode,
          ),
        )
        backend.endGraphicsLayer()
        backend.restore()
        assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Negative control: non-blurred GraphicsLayer keeps tight dirtyBounds without blur padding.
      backend.clear(0)
      backend.startGraphicsLayer(20, 20)
      backend.drawRect(0f, 0f, 20f, 20f, red.copy(antiAlias = false))
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 50f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 50f,
          GraphicsLayerModifierOperation.HAS_BLUR to false,
          GraphicsLayerModifierOperation.BLUR_RADIUS_X to 8f,
          GraphicsLayerModifierOperation.BLUR_RADIUS_Y to 8f,
        ),
      )
      backend.endGraphicsLayer()
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(49, 49, 71, 71))
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun pathEffects_densePathDashAndSumTree_completesPromptly() {
    val stroke =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(700, 120).use { backend ->
      backend.paths.put(1, squarePathData(-2f, -2f, 2f, 2f))
      backend.paths.put(2, manySegmentPathData(250))

      val denseLeaf = PaintPathEffects.pathDash(2, 0.25f, 0f, 0)
      val sum3 = PaintPathEffects.sum(denseLeaf, denseLeaf)
      val sum7 = PaintPathEffects.sum(sum3, sum3)
      val sum15Dense = PaintPathEffects.sum(sum7, sum7).toList()

      val sqLeaf = PaintPathEffects.pathDash(1, 0.25f, 0f, 0)
      val sumSq3 = PaintPathEffects.sum(sqLeaf, sqLeaf)
      val sumSq7 = PaintPathEffects.sum(sumSq3, sumSq3)
      val sum15Squares = PaintPathEffects.sum(sumSq7, sumSq7).toList()

      val blockedCases =
        listOf(
          sum15Dense to 180f, // Reproducer A: 15-node SUM of 250-seg PathDash at adv=0.25f.
          denseLeaf.toList() to 660f, // Reproducer B: single 250-seg PathDash on 640px line.
          sum15Squares to 660f, // 8-leaf SUM of 4-pt squares exceeding cumulative density budget.
        )
      for ((payload, endX) in blockedCases) {
        assertThat(pathEffectPad(payload, backend.paths::get)).isEqualTo(0f)
        backend.clear(0)
        backend.drawLine(20f, 60f, endX, 60f, stroke.copy(pathEffect = payload))
        assertThat(alphaAt(backend.readRgbaRegion(), 700, 100, 60)).isEqualTo(255)
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Negative control 1: normal sparse PathDash stamps visible squares with gaps between them.
      val sparsePathDash = PaintPathEffects.pathDash(1, 16f, 0f, 0).toList()
      assertThat(pathEffectPad(sparsePathDash, backend.paths::get)).isGreaterThan(0f)
      backend.clear(0)
      backend.drawLine(20f, 60f, 180f, 60f, stroke.copy(pathEffect = sparsePathDash))
      val sparsePx = backend.readRgbaRegion()
      assertThat(alphaAt(sparsePx, 700, 20, 60)).isEqualTo(255)
      assertThat(alphaAt(sparsePx, 700, 28, 60)).isEqualTo(0)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Negative control 2: 2-leaf SUM of sparse PathDash within budget renders both offset stamps.
      val validSum =
        PaintPathEffects.sum(
            PaintPathEffects.pathDash(1, 16f, 0f, 0),
            PaintPathEffects.pathDash(1, 16f, 8f, 0),
          )
          .toList()
      assertThat(pathEffectPad(validSum, backend.paths::get)).isGreaterThan(0f)
      backend.clear(0)
      backend.drawLine(20f, 60f, 180f, 60f, stroke.copy(pathEffect = validSum))
      val sumPx = backend.readRgbaRegion()
      assertThat(alphaAt(sumPx, 700, 20, 60)).isEqualTo(255)
      assertThat(alphaAt(sumPx, 700, 28, 60)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun saveLayer_boundedRotatedScaledBlur_enclosesAllPixels() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    val bitmap = DecodedBitmap(8, 8, IntArray(64) { 0xFF00FF00.toInt() })
    SkikoCanvasBackend(256, 256).use { backend ->
      // Reproducer S1: pure rotation + uniform scale (zero skew), bounded saveLayer with drawRect.
      for (sigma in listOf(0.5f, 2.7f)) {
        backend.clear(0)
        backend.save()
        backend.translate(128f, 128f)
        backend.rotate(30f)
        backend.scale(0.25f, 0.25f)
        backend.translate(-128f, -128f)
        val s =
          backend.saveLayer(
            bounds = FloatRect(118f, 118f, 138f, 138f),
            blurRadiusX = sigma,
            blurRadiusY = sigma,
          )
        backend.drawRect(118f, 118f, 138f, 138f, red)
        backend.restoreToCount(s)
        backend.restore()
        assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Reproducer S2: high-alpha bounded saveLayer with drawRect and drawBitmap under skew/rot.
      for (useBitmap in listOf(false, true)) {
        backend.clear(0)
        backend.save()
        backend.translate(128f, 128f)
        backend.rotate(219.95541f)
        backend.skew(0.027164936f, 1.2631974f)
        backend.scale(1.6034455f, -1.2752292f)
        backend.translate(-128f, -128f)
        val bounds = FloatRect(113f, 113f, 143f, 143f)
        val s =
          backend.saveLayer(bounds = bounds, blurRadiusX = 1.8259844f, blurRadiusY = 6.310699f)
        if (useBitmap) {
          backend.drawBitmap(bitmap, bounds)
        } else {
          backend.drawRect(bounds.left, bounds.top, bounds.right, bounds.bottom, red)
        }
        backend.restoreToCount(s)
        backend.restore()
        assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Negative control: non-blurred saveLayer under rotation/scale/skew matches plain drawRect
      // dirtyBounds with zero blur inflation.
      backend.clear(0)
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(30f)
      backend.skew(0.2f, -0.1f)
      backend.scale(0.5f, 0.5f)
      backend.translate(-128f, -128f)
      backend.drawRect(118f, 118f, 138f, 138f, red.copy(antiAlias = false))
      val plainDirty = backend.dirtyBounds
      backend.restore()

      backend.clear(0)
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(30f)
      backend.skew(0.2f, -0.1f)
      backend.scale(0.5f, 0.5f)
      backend.translate(-128f, -128f)
      val s = backend.saveLayer(bounds = FloatRect(118f, 118f, 138f, 138f))
      backend.drawRect(118f, 118f, 138f, 138f, red.copy(antiAlias = false))
      backend.restoreToCount(s)
      backend.restore()
      assertThat(backend.dirtyBounds).isEqualTo(plainDirty)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun saveLayer_unboundedSkewedAnisotropicBlur_enclosesAllPixels() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    SkikoCanvasBackend(256, 256).use { backend ->
      // Reproducer S3: near-singular skew + strongly anisotropic blur (bounds = null).
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(232.40721f)
      backend.skew(-0.79965186f, -1.2576236f)
      backend.scale(1.9646655f, -0.06348338f)
      backend.translate(-128f, -128f)
      val s3 = backend.saveLayer(bounds = null, blurRadiusX = 0.38858277f, blurRadiusY = 69.51408f)
      backend.drawRect(118f, 118f, 138f, 138f, red)
      backend.restoreToCount(s3)
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Reproducer S4: skewed anisotropic blur variant (bounds = null).
      backend.clear(0)
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(232.40721f)
      backend.skew(-0.8f, -1.24f)
      backend.scale(2.0f, -0.1f)
      backend.translate(-128f, -128f)
      val s4 = backend.saveLayer(bounds = null, blurRadiusX = 0.5f, blurRadiusY = 60f)
      backend.drawRect(108f, 108f, 148f, 148f, red)
      backend.restoreToCount(s4)
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Negative control: non-skewed anisotropic blur keeps tight horizontal dirtyBounds.
      backend.clear(0)
      val sAniso = backend.saveLayer(bounds = null, blurRadiusX = 0.5f, blurRadiusY = 20f)
      backend.drawRect(118f, 118f, 138f, 138f, red)
      backend.restoreToCount(sAniso)
      val dirty = backend.dirtyBounds!!
      assertThat(dirty.left).isAtLeast(110)
      assertThat(dirty.right).isAtMost(146)
      assertThat(dirty.top).isLessThan(70)
      assertThat(dirty.bottom).isGreaterThan(186)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun saveLayer_nearSingularShearedBlur_enclosesAllPixelsWithTightNegativeControl() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    SkikoCanvasBackend(256, 256).use { backend ->
      // Reproducer 1: pure near-singular skew with isotropic 1f blur.
      backend.save()
      backend.translate(128f, 128f)
      backend.skew(1.0f, 0.995f)
      backend.translate(-128f, -128f)
      val s1 = backend.saveLayer(bounds = null, blurRadiusX = 1.0f, blurRadiusY = 1.0f)
      backend.drawRect(108f, 108f, 148f, 148f, red)
      backend.restoreToCount(s1)
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Reproducer 2: rotated + scaled near-singular skew with isotropic 1f blur.
      backend.clear(0)
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(30f)
      backend.skew(1.0f, 0.99f)
      backend.scale(0.5f, 0.5f)
      backend.translate(-128f, -128f)
      val s2 = backend.saveLayer(bounds = null, blurRadiusX = 1.0f, blurRadiusY = 1.0f)
      backend.drawRect(108f, 108f, 148f, 148f, red)
      backend.restoreToCount(s2)
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Reproducer 3: rotated + downscaled near-singular skew with anisotropic blur.
      backend.clear(0)
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(21.590624f)
      backend.skew(1.7083881f, 0.58959186f)
      backend.scale(0.17116356f, 0.19750327f)
      backend.translate(-128f, -128f)
      val s3 = backend.saveLayer(bounds = null, blurRadiusX = 1.2157595f, blurRadiusY = 0.17734757f)
      backend.drawRect(108f, 108f, 148f, 148f, red)
      backend.restoreToCount(s3)
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Negative control: non-blurred saveLayer under skew(1.0f, 0.995f) does not inflate to full.
      backend.clear(0)
      backend.save()
      backend.translate(128f, 128f)
      backend.skew(1.0f, 0.995f)
      backend.translate(-128f, -128f)
      val sNoBlur = backend.saveLayer(bounds = null)
      backend.drawRect(108f, 108f, 148f, 148f, red)
      backend.restoreToCount(sNoBlur)
      backend.restore()
      val nonBlurredDirty = backend.dirtyBounds!!
      assertThat(nonBlurredDirty).isNotEqualTo(PixelRect(0, 0, 256, 256))
      assertThat(nonBlurredDirty.left).isGreaterThan(50)
      assertThat(nonBlurredDirty.right).isLessThan(206)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun saveLayer_generalShearedAnisotropicBlur_enclosesAllPixels() {
    val red = PaintState(color = 0xFFFF0000.toInt())
    val rng = kotlin.random.Random(20261228)
    SkikoCanvasBackend(256, 256).use { backend ->
      // Mild well-conditioned shear stays tighter than full surface while enclosing all blur.
      backend.save()
      backend.translate(128f, 128f)
      backend.rotate(35f)
      backend.skew(0.6f, -0.4f)
      backend.scale(0.8f, 1.2f)
      backend.translate(-128f, -128f)
      val sMild = backend.saveLayer(bounds = null, blurRadiusX = 2.0f, blurRadiusY = 0.5f)
      backend.drawRect(118f, 118f, 138f, 138f, red)
      backend.restoreToCount(sMild)
      backend.restore()
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      assertThat(backend.dirtyBounds).isNotEqualTo(PixelRect(0, 0, 256, 256))
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Deterministic sweep across general sheared CTMs (skew in -2..2, rotation, scale, blur).
      repeat(60) {
        backend.clear(0)
        backend.save()
        backend.translate(128f, 128f)
        backend.rotate(rng.nextFloat() * 360f)
        backend.skew(rng.nextFloat() * 4f - 2f, rng.nextFloat() * 4f - 2f)
        val sx = (0.15f + rng.nextFloat() * 1.85f) * if (rng.nextBoolean()) 1f else -1f
        val sy = (0.15f + rng.nextFloat() * 1.85f) * if (rng.nextBoolean()) 1f else -1f
        backend.scale(sx, sy)
        backend.translate(-128f, -128f)
        val rx = 0.2f + rng.nextFloat() * 15f
        val ry = 0.2f + rng.nextFloat() * 15f
        val s = backend.saveLayer(bounds = null, blurRadiusX = rx, blurRadiusY = ry)
        backend.drawRect(108f, 108f, 148f, 148f, red)
        backend.restoreToCount(s)
        backend.restore()
        assertAllNonTransparentInsideDirtyBounds(backend)
      }
    }
  }

  @Test
  fun pathEffects_composePathDashOverContourSplitting_rejectsPromptlyWithValidNegativeControls() {
    val stroke =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(240, 120).use { backend ->
      backend.paths.put(1, squarePathData(-3f, -3f, 3f, 3f))
      backend.paths.put(2, manySegmentPathData(250))

      val tinyDash = PaintPathEffects.dash(0f, 0.125f, 0.125f)
      val pd1000 = PaintPathEffects.pathDash(2, 1000f, 0f, 0)
      val sum2 = PaintPathEffects.sum(pd1000, pd1000)
      val sum4 = PaintPathEffects.sum(sum2, sum2)
      val burstIntervals = FloatArray(802) { i -> if (i < 800) 0.01f else 50f }
      val burstDash = PaintPathEffects.dash(0f, *burstIntervals)

      val blocked =
        listOf(
          PaintPathEffects.compose(pd1000, tinyDash).toList(),
          PaintPathEffects.compose(sum4, tinyDash).toList(),
          PaintPathEffects.compose(pd1000, burstDash).toList(),
        )
      for (payload in blocked) {
        assertThat(pathEffectPad(payload, backend.paths::get)).isEqualTo(0f)
        backend.clear(0)
        backend.drawLine(20f, 60f, 220f, 60f, stroke.copy(pathEffect = payload))
        assertThat(alphaAt(backend.readRgbaRegion(), 240, 120, 60)).isEqualTo(255)
        assertAllNonTransparentInsideDirtyBounds(backend)
      }

      // Negative controls: COMPOSE(Dash, PathDash) and COMPOSE(Discrete, Dash) still render.
      backend.clear(0)
      backend.drawLine(20f, 60f, 220f, 60f, stroke)
      val solidPx = backend.readRgbaRegion()

      val validOrder =
        PaintPathEffects.compose(
            PaintPathEffects.dash(0f, 12f, 12f),
            PaintPathEffects.pathDash(1, 16f, 0f, 0),
          )
          .toList()
      assertThat(pathEffectPad(validOrder, backend.paths::get)).isGreaterThan(0f)
      backend.clear(0)
      backend.drawLine(20f, 60f, 220f, 60f, stroke.copy(pathEffect = validOrder))
      assertThat(backend.readRgbaRegion()).isNotEqualTo(solidPx)
      assertAllNonTransparentInsideDirtyBounds(backend)

      val validDiscreteDash =
        PaintPathEffects.compose(
            PaintPathEffects.discrete(6f, 2f),
            PaintPathEffects.dash(0f, 10f, 10f),
          )
          .toList()
      assertThat(pathEffectPad(validDiscreteDash, backend.paths::get)).isGreaterThan(0f)
      backend.clear(0)
      backend.drawLine(20f, 60f, 220f, 60f, stroke.copy(pathEffect = validDiscreteDash))
      assertThat(backend.readRgbaRegion()).isNotEqualTo(solidPx)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }

  @Test
  fun pathEffects_downscaledAndShearedCanvas_scalesCapsToDeviceSpace() {
    val stroke =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(240, 120).use { backend ->
      backend.paths.put(1, squarePathData(-3f, -3f, 3f, 3f))
      backend.paths.put(2, manySegmentPathData(250))

      // Downscale 0.01x turns local advance=10.51f into 0.1051 device px -> rejected symmetrically.
      val downscalePd = PaintPathEffects.pathDash(2, 10.51f, 0f, 0).toList()
      assertThat(pathEffectPad(downscalePd, backend.paths::get, deviceScale = 0.01)).isEqualTo(0f)
      backend.save()
      backend.scale(0.01f, 0.01f)
      backend.drawLine(
        0f,
        6000f,
        24000f,
        6000f,
        stroke.copy(strokeWidth = 200f, pathEffect = downscalePd),
      )
      backend.restore()
      assertThat(alphaAt(backend.readRgbaRegion(), 240, 120, 60)).isEqualTo(255)
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Downscaled Dash and Discrete also enforce device-space MIN_EFFECT_STEP symmetrically.
      val smallDash = PaintPathEffects.dash(0f, 4f, 4f).toList()
      val smallDiscrete = PaintPathEffects.discrete(10f, 5f).toList()
      assertThat(buildPathEffect(smallDash, backend.paths::get, deviceScale = 0.01)).isNull()
      assertThat(buildPathEffect(smallDiscrete, backend.paths::get, deviceScale = 0.01)).isNull()
      assertThat(pathEffectPad(smallDiscrete, backend.paths::get, deviceScale = 0.01)).isEqualTo(0f)

      // Strong shear reduces sigmaMin so dense PathDash is rejected under skew too.
      backend.clear(0)
      backend.save()
      backend.skew(100f, 0f)
      assertThat(backend.activeDeviceScale).isLessThan(0.02)
      backend.drawLine(0f, 60f, 240f, 60f, stroke.copy(pathEffect = downscalePd))
      backend.restore()
      assertAllNonTransparentInsideDirtyBounds(backend)

      // Upscaling never relaxes local-space caps (clamped to <= 1.0).
      val tinyLocal = PaintPathEffects.pathDash(1, 0.1f, 0f, 0).toList()
      assertThat(buildPathEffect(tinyLocal, backend.paths::get, deviceScale = 10.0)).isNull()
      assertThat(pathEffectPad(tinyLocal, backend.paths::get, deviceScale = 10.0)).isEqualTo(0f)

      // Negative control: normal-scale sparse PathDash still stamps distinct squares with gaps.
      backend.clear(0)
      val sparsePd = PaintPathEffects.pathDash(1, 20f, 0f, 0).toList()
      assertThat(pathEffectPad(sparsePd, backend.paths::get, deviceScale = 1.0)).isGreaterThan(0f)
      backend.drawLine(20f, 60f, 200f, 60f, stroke.copy(pathEffect = sparsePd))
      val px = backend.readRgbaRegion()
      assertThat(alphaAt(px, 240, 20, 60)).isEqualTo(255)
      assertThat(alphaAt(px, 240, 30, 60)).isEqualTo(0)
      assertAllNonTransparentInsideDirtyBounds(backend)
    }
  }
}

private fun assertAllNonTransparentInsideDirtyBounds(backend: SkikoCanvasBackend) {
  val dirty = backend.dirtyBounds
  val pixels = backend.readRgbaRegion()
  val w = backend.width
  val h = backend.height
  var leaks = 0
  var firstLeak: String? = null
  for (y in 0 until h) {
    for (x in 0 until w) {
      val a = pixels[(y * w + x) * 4 + 3].toInt() and 0xFF
      val inside =
        dirty != null && x >= dirty.left && x < dirty.right && y >= dirty.top && y < dirty.bottom
      if (a > 0 && !inside) {
        firstLeak = firstLeak ?: "($x,$y) alpha=$a outside dirtyBounds=$dirty"
        leaks++
      }
    }
  }
  assertWithMessage("non-transparent pixel leaks (${firstLeak.orEmpty()})").that(leaks).isEqualTo(0)
}

private fun alphaAt(bytes: ByteArray, width: Int, x: Int, y: Int): Int =
  bytes[(y * width + x) * 4 + 3].toInt() and 0xFF

private fun squarePathData(l: Float, t: Float, r: Float, b: Float): FloatArray =
  floatArrayOf(
    PathData.MOVE_NAN,
    l,
    t,
    PathData.LINE_NAN,
    0f,
    0f,
    r,
    t,
    PathData.LINE_NAN,
    0f,
    0f,
    r,
    b,
    PathData.LINE_NAN,
    0f,
    0f,
    l,
    b,
    PathData.CLOSE_NAN,
  )

private fun manySegmentPathData(segments: Int): FloatArray {
  val out = FloatArray(3 + segments * 5)
  out[0] = PathData.MOVE_NAN
  out[1] = 0f
  out[2] = 0f
  var idx = 3
  for (i in 1..segments) {
    out[idx] = PathData.LINE_NAN
    out[idx + 1] = 0f
    out[idx + 2] = 0f
    out[idx + 3] = (i % 8).toFloat() - 4f
    out[idx + 4] = if (i % 2 == 0) 2f else -2f
    idx += 5
  }
  return out
}
