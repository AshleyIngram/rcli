package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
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
