package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.ColorFilterSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TypefaceSpec
import codes.ingram.rcli.core.surface.CellRect
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SkikoCanvasBackendTest {

  @Test
  fun constructor_invalidOrOversizedDimensions_throwsIllegalArgument() {
    assertThrows<IllegalArgumentException> { SkikoCanvasBackend(0, 10) }
    assertThrows<IllegalArgumentException> { SkikoCanvasBackend(10, 0) }
    assertThrows<IllegalArgumentException> { SkikoCanvasBackend(-4, 10) }
    assertThrows<IllegalArgumentException> { SkikoCanvasBackend(10, -4) }
    assertThrows<IllegalArgumentException> {
      SkikoCanvasBackend(SkikoCanvasBackend.MAX_SURFACE_DIMENSION + 1, 1)
    }
    assertThrows<IllegalArgumentException> {
      SkikoCanvasBackend(1, SkikoCanvasBackend.MAX_SURFACE_DIMENSION + 1)
    }
    // 16384 * 16384 exceeds MAX_SURFACE_PIXELS (256 MiB RGBA budget).
    assertThrows<IllegalArgumentException> { SkikoCanvasBackend(16_384, 16_384) }
    // 65536 * 65536 * 4 overflows 32-bit Int to 0; Long math must reject it.
    assertThrows<IllegalArgumentException> { SkikoCanvasBackend(65_536, 65_536) }

    val closedPaths = SkikoPathRegistry().apply { close() }
    assertThrows<IllegalStateException> { SkikoCanvasBackend(8, 8, sharedPaths = closedPaths) }

    SkikoCanvasBackend(1, 1).use { tiny ->
      assertThat(tiny.width).isEqualTo(1)
      assertThat(tiny.height).isEqualTo(1)
      assertThat(tiny.dirtyBounds).isNull()
    }
  }

  @Test
  fun close_repeatedCallsAndUseAfterClose_isIdempotentAndRejectsSubsequentOps() {
    val sharedPaths = SkikoPathRegistry()
    val backend = SkikoCanvasBackend(16, 16, sharedPaths = sharedPaths)
    backend.close()
    backend.close() // Must not trigger Skiko Managed double-close RuntimeException.

    assertThat(backend.isClosed).isTrue()
    assertThat(sharedPaths.isClosed).isFalse()

    assertThrows<IllegalStateException> { backend.clear() }
    assertThrows<IllegalStateException> { backend.save() }
    assertThrows<IllegalStateException> { backend.clipRect(0f, 0f, 4f, 4f) }
    assertThrows<IllegalStateException> { backend.drawRect(0f, 0f, 4f, 4f, PaintState.DEFAULT) }
    assertThrows<IllegalStateException> { backend.readRgbaRegion() }

    sharedPaths.close()
    sharedPaths.close()
    assertThat(sharedPaths.isClosed).isTrue()
    assertThrows<IllegalStateException> { sharedPaths.contains(1) }
  }

  @Test
  fun readRgbaRegion_opaqueRedBlueAndSemiTransparent_matchesExactRgba8888UnpremulBytes() {
    SkikoCanvasBackend(4, 1).use { backend ->
      backend.clear(0)
      backend.drawRect(0f, 0f, 1f, 1f, fillPaint(0xFFFF0000.toInt()))
      backend.drawRect(1f, 0f, 2f, 1f, fillPaint(0xFF0000FF.toInt()))
      backend.drawRect(2f, 0f, 3f, 1f, fillPaint(0xFF00C800.toInt()))
      backend.drawRect(3f, 0f, 4f, 1f, fillPaint(0x80FF0000.toInt()))

      val pixels = backend.readRgbaRegion()
      assertThat(pixels.size).isEqualTo(16)
      assertThat(rgbaAt(pixels, 4, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(pixels, 4, 1, 0)).isEqualTo(listOf(0, 0, 255, 255))
      assertThat(rgbaAt(pixels, 4, 2, 0)).isEqualTo(listOf(0, 200, 0, 255))

      val semiRed = rgbaAt(pixels, 4, 3, 0)
      assertThat(abs(semiRed[0] - 255)).isAtMost(2)
      assertThat(semiRed[1]).isEqualTo(0)
      assertThat(semiRed[2]).isEqualTo(0)
      assertThat(abs(semiRed[3] - 128)).isAtMost(1)
    }
  }

  @Test
  fun readRgbaRegion_subRectCrop_extractsExactRegionAndRejectsOutOfBounds() {
    SkikoCanvasBackend(8, 8).use { backend ->
      backend.drawRect(0f, 0f, 4f, 4f, fillPaint(0xFFFF0000.toInt()))
      backend.drawRect(4f, 0f, 8f, 4f, fillPaint(0xFF00FF00.toInt()))
      backend.drawRect(0f, 4f, 4f, 8f, fillPaint(0xFF0000FF.toInt()))
      backend.drawRect(4f, 4f, 8f, 8f, fillPaint(0xFFFFFF00.toInt()))

      val crop = backend.readRgbaRegion(PixelRect(4, 4, 8, 8))
      assertThat(crop.size).isEqualTo(4 * 4 * 4)
      for (y in 0 until 4) {
        for (x in 0 until 4) {
          assertThat(rgbaAt(crop, 4, x, y)).isEqualTo(listOf(255, 255, 0, 255))
        }
      }

      assertThrows<IllegalArgumentException> { backend.readRgbaRegion(PixelRect(-1, 0, 2, 2)) }
      assertThrows<IllegalArgumentException> { backend.readRgbaRegion(PixelRect(0, -1, 2, 2)) }
      assertThrows<IllegalArgumentException> { backend.readRgbaRegion(PixelRect(2, 2, 2, 4)) }
      assertThrows<IllegalArgumentException> { backend.readRgbaRegion(PixelRect(4, 0, 2, 4)) }
      assertThrows<IllegalArgumentException> { backend.readRgbaRegion(PixelRect(6, 0, 9, 2)) }
      assertThrows<IllegalArgumentException> {
        backend.readRgbaRegion(PixelRect(Int.MAX_VALUE, 0, Int.MAX_VALUE, 1))
      }
    }
  }

  @Test
  fun clear_transparentThenOpaque_overwritesPixelsAndResetsDirtyBounds() {
    SkikoCanvasBackend(6, 6).use { backend ->
      backend.drawRect(1f, 1f, 3f, 3f, fillPaint(0xFFFF0000.toInt()))
      assertThat(backend.dirtyBounds).isNotNull()

      backend.clear(0x00000000)
      assertThat(backend.dirtyBounds).isNull()
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()

      backend.clear(0xFF112233.toInt())
      assertThat(backend.dirtyBounds).isEqualTo(PixelRect(0, 0, 6, 6))
      val pixels = backend.readRgbaRegion()
      assertThat(rgbaAt(pixels, 6, 0, 0)).isEqualTo(listOf(0x11, 0x22, 0x33, 0xFF))
      assertThat(rgbaAt(pixels, 6, 5, 5)).isEqualTo(listOf(0x11, 0x22, 0x33, 0xFF))
    }
  }

  @Test
  fun clear_afterRootLevelClips_resetsClipClearsFullSurfaceAndAllowsUnclippedDraws() {
    SkikoCanvasBackend(32, 32).use { backend ->
      val red = fillPaint(0xFFFF0000.toInt())
      val green = fillPaint(0xFF00FF00.toInt())

      // Root-level clipRect without enclosing save(): clear(0) must still clear entire surface.
      backend.drawRect(0f, 0f, 32f, 32f, red)
      backend.clipRect(0f, 0f, 6f, 6f)
      assertThat(backend.saveCount).isEqualTo(1)
      backend.clear(0)
      assertThat(backend.dirtyBounds).isNull()
      assertThat(backend.saveCount).isEqualTo(1)
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()

      // Subsequent draw outside the old root clip must succeed unclipped.
      backend.drawRect(16f, 16f, 28f, 28f, green)
      assertThat(rgbaAt(backend.readRgbaRegion(), 32, 22, 22)).isEqualTo(listOf(0, 255, 0, 255))

      // Root-level clipRoundRect and clipPath must also be reset by clear().
      backend.clipRoundRect(0f, 0f, 6f, 6f, CornerRadii(2f, 2f, 2f, 2f))
      backend.clear(0)
      backend.drawRect(16f, 16f, 28f, 28f, red)
      assertThat(rgbaAt(backend.readRgbaRegion(), 32, 22, 22)).isEqualTo(listOf(255, 0, 0, 255))

      backend.paths.put(1, horizontalLinePath(0f, 0f, 4f))
      backend.clipPath(1)
      backend.clear(0)
      backend.drawRect(16f, 16f, 28f, 28f, green)
      assertThat(rgbaAt(backend.readRgbaRegion(), 32, 22, 22)).isEqualTo(listOf(0, 255, 0, 255))
    }
  }

  @Test
  fun pixelRectIntersect_overlappingDisjointAndEmpty_returnsExpectedRegion() {
    val a = PixelRect(2, 4, 10, 12)
    val b = PixelRect(6, 2, 14, 10)
    assertThat(a.intersect(b)).isEqualTo(PixelRect(6, 4, 10, 10))
    assertThat(a.intersect(PixelRect(10, 4, 16, 12)).isEmpty).isTrue()
    assertThat(a.intersect(PixelRect(0, 0, 0, 0)).isEmpty).isTrue()
  }

  @Test
  fun paintAlphaAndColorFilter_combinedAlphaAndBlendFilter_modulatesWithoutOverwriting() {
    SkikoCanvasBackend(4, 1).use { backend ->
      backend.drawRect(0f, 0f, 1f, 1f, fillPaint(0x80FF0000.toInt(), alpha = 0.5f))
      backend.drawRect(1f, 0f, 2f, 1f, fillPaint(0x80FF0000.toInt(), alpha = 1f))
      backend.drawRect(2f, 0f, 3f, 1f, fillPaint(0x80FF0000.toInt(), alpha = 0f))
      val tinted =
        fillPaint(0xFFFF0000.toInt())
          .copy(colorFilter = ColorFilterSpec(0xFF00FF00.toInt(), PaintBundle.BLEND_MODE_SRC_IN))
      backend.drawRect(3f, 0f, 4f, 1f, tinted)

      val pixels = backend.readRgbaRegion()
      assertThat(abs(rgbaAt(pixels, 4, 0, 0)[3] - 64)).isAtMost(2)
      assertThat(abs(rgbaAt(pixels, 4, 1, 0)[3] - 128)).isAtMost(1)
      assertThat(rgbaAt(pixels, 4, 2, 0)).isEqualTo(listOf(0, 0, 0, 0))
      assertThat(rgbaAt(pixels, 4, 3, 0)).isEqualTo(listOf(0, 255, 0, 255))
    }
  }

  @Test
  fun drawPrimitives_rectRoundRectOvalCircleArcSectorLine_rendersInsideAndExcludesOutside() {
    SkikoCanvasBackend(64, 32).use { backend ->
      val red = fillPaint(0xFFFF0000.toInt())
      val green = fillPaint(0xFF00FF00.toInt())
      val blue = fillPaint(0xFF0000FF.toInt())
      val strokeWhite =
        PaintState(
          color = 0xFFFFFFFF.toInt(),
          style = PaintBundle.STYLE_STROKE,
          strokeWidth = 2f,
          antiAlias = false,
        )

      backend.drawRoundRect(0f, 0f, 16f, 16f, 6f, 6f, red)
      backend.drawOval(16f, 0f, 32f, 16f, green)
      backend.drawCircle(40f, 8f, 7f, blue)
      // Arc without center vs sector with center on same top-right quadrant.
      backend.drawArc(FloatRect(0f, 16f, 16f, 32f), 0f, 90f, useCenter = false, paint = red)
      backend.drawArc(FloatRect(16f, 16f, 32f, 32f), 0f, 90f, useCenter = true, paint = green)
      backend.drawLine(34f, 24f, 62f, 24f, strokeWhite)

      // Negative controls: degenerate and non-finite primitives must not paint or throw.
      backend.drawRect(50f, 0f, 48f, 10f, red)
      backend.drawCircle(56f, 8f, 0f, red)
      backend.drawCircle(56f, 8f, -5f, red)
      backend.drawCircle(56f, 8f, Float.NaN, red)
      backend.drawArc(FloatRect(48f, 0f, 64f, 16f), 0f, 0f, useCenter = true, paint = red)
      backend.drawLine(48f, 0f, Float.POSITIVE_INFINITY, 10f, strokeWhite)

      val pixels = backend.readRgbaRegion()
      assertThat(rgbaAt(pixels, 64, 8, 8)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(pixels, 64, 0, 0)[3]).isEqualTo(0)
      assertThat(rgbaAt(pixels, 64, 24, 8)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(rgbaAt(pixels, 64, 16, 0)[3]).isEqualTo(0)
      assertThat(rgbaAt(pixels, 64, 40, 8)).isEqualTo(listOf(0, 0, 255, 255))
      assertThat(rgbaAt(pixels, 64, 33, 1)[3]).isEqualTo(0)
      // Chord arc excludes near-center (9, 25), whereas pie sector includes near-center (25, 25).
      assertThat(rgbaAt(pixels, 64, 9, 25)[3]).isEqualTo(0)
      assertThat(rgbaAt(pixels, 64, 25, 25)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(rgbaAt(pixels, 64, 48, 24)).isEqualTo(listOf(255, 255, 255, 255))
      assertThat(rgbaAt(pixels, 64, 56, 8)[3]).isEqualTo(0)
    }
  }

  @Test
  fun transforms_translateScaleRotateSkewAndMatrix2D_mapsGeometryAndIgnoresNonFinite() {
    SkikoCanvasBackend(24, 24).use { backend ->
      val red = fillPaint(0xFFFF0000.toInt())
      val blue = fillPaint(0xFF0000FF.toInt())

      backend.save()
      backend.translate(10f, 4f)
      backend.scale(2f, 2f)
      // Non-finite transforms must be ignored cleanly.
      backend.translate(Float.NaN, 5f)
      backend.scale(Float.POSITIVE_INFINITY, 1f)
      backend.rotate(Float.NaN)
      backend.skew(Float.NEGATIVE_INFINITY, 0f)
      backend.drawRect(0f, 0f, 2f, 2f, red)
      backend.restore()

      backend.save()
      backend.setMatrix(Matrix2D.IDENTITY.rotate(90f, pivotX = 12f, pivotY = 12f))
      backend.drawRect(12f, 4f, 16f, 8f, blue)
      backend.restore()

      val pixels = backend.readRgbaRegion()
      // Translated (10,4) + scaled 2x: [10..14) x [4..8) is red; origin (0,0) untouched.
      assertThat(rgbaAt(pixels, 24, 11, 5)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(pixels, 24, 13, 7)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(pixels, 24, 0, 0)[3]).isEqualTo(0)
      // Rotating [12..16) x [4..8) by +90° clockwise about (12,12) lands in [16..20) x [12..16).
      assertThat(rgbaAt(pixels, 24, 18, 14)).isEqualTo(listOf(0, 0, 255, 255))
      assertThat(rgbaAt(pixels, 24, 14, 6)[3]).isEqualTo(0)
    }
  }

  @Test
  fun clipRectAndRoundRect_asymmetricCornersAndNegativeRadii_masksClockwiseAndRestores() {
    SkikoCanvasBackend(24, 24).use { backend ->
      val red = fillPaint(0xFFFF0000.toInt())
      val green = fillPaint(0xFF00FF00.toInt())

      // Only bottomStart (BL) has a large radius -> verifies clockwise (TL, TR, BR, BL) order!
      backend.save()
      backend.clipRoundRect(
        0f,
        0f,
        24f,
        24f,
        CornerRadii(topStart = 0f, topEnd = 0f, bottomEnd = 0f, bottomStart = 12f),
      )
      backend.drawRect(0f, 0f, 24f, 24f, red)
      backend.restore()

      val afterAsymmetric = backend.readRgbaRegion()
      assertThat(rgbaAt(afterAsymmetric, 24, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(afterAsymmetric, 24, 23, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(afterAsymmetric, 24, 23, 23)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(afterAsymmetric, 24, 0, 23)[3]).isEqualTo(0)

      // Negative radii clamp to 0f (sharp corner) and difference clip punches a hole.
      backend.clear(0)
      backend.save()
      backend.clipRoundRect(0f, 0f, 24f, 24f, CornerRadii(-8f, -8f, -8f, -8f))
      backend.clipRect(8f, 8f, 16f, 16f, difference = true)
      backend.clipRect(Float.NaN, 0f, 10f, 10f)
      backend.drawRect(0f, 0f, 24f, 24f, green)
      backend.restore()

      val afterDiff = backend.readRgbaRegion()
      assertThat(rgbaAt(afterDiff, 24, 0, 0)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(rgbaAt(afterDiff, 24, 12, 12)[3]).isEqualTo(0)

      // After restore, the hole is no longer clipped.
      backend.drawRect(10f, 10f, 14f, 14f, red)
      assertThat(rgbaAt(backend.readRgbaRegion(), 24, 12, 12)).isEqualTo(listOf(255, 0, 0, 255))
    }
  }

  @Test
  fun saveAndRestore_unbalancedRestoreAndRestoreToCount_clampsSafelyAtRoot() {
    SkikoCanvasBackend(16, 16).use { backend ->
      assertThat(backend.saveCount).isEqualTo(1)
      backend.restore()
      backend.restore()
      backend.restoreToCount(0)
      backend.restoreToCount(-10)
      backend.restoreToCount(Int.MIN_VALUE)
      backend.restoreToCount(99)
      backend.restoreToCount(Int.MAX_VALUE)
      assertThat(backend.saveCount).isEqualTo(1)

      // Negative control: normal restoreToCount(mark) still restores prior state, whereas
      // restoreToCount(Int.MAX_VALUE) at depth 2 must remain a no-op without popping sentinel.
      val mark = backend.save()
      assertThat(backend.saveCount).isEqualTo(2)
      backend.restoreToCount(Int.MAX_VALUE)
      assertThat(backend.saveCount).isEqualTo(2)
      backend.translate(8f, 0f)
      backend.save()
      backend.clipRect(0f, 0f, 2f, 2f)
      backend.restoreToCount(mark)
      assertThat(backend.saveCount).isEqualTo(1)

      // Sentinel root save must still be intact after Int.MAX_VALUE: root clip + clear(0) clears
      // entire surface and allows unclipped subsequent drawing.
      backend.drawRect(0f, 0f, 16f, 16f, fillPaint(0xFFFF0000.toInt()))
      backend.clipRect(0f, 0f, 2f, 2f)
      backend.clear(0)
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()
      backend.drawRect(8f, 8f, 14f, 14f, fillPaint(0xFF00FF00.toInt()))
      assertThat(rgbaAt(backend.readRgbaRegion(), 16, 10, 10)).isEqualTo(listOf(0, 255, 0, 255))
    }
  }

  @Test
  fun saveLayer_alphaBlurAndInvalidBounds_compositesAndGuardsInvalidBlur() {
    SkikoCanvasBackend(24, 16).use { backend ->
      val red = fillPaint(0xFFFF0000.toInt())

      backend.saveLayer(bounds = FloatRect(0f, 0f, 8f, 16f), alpha = 0.5f)
      backend.drawRect(0f, 0f, 8f, 16f, red)
      backend.restore()
      assertThat(abs(rgbaAt(backend.readRgbaRegion(), 24, 4, 8)[3] - 128)).isAtMost(2)

      // Positive blur spreads red alpha past x = 16; invalid blur values must not crash.
      backend.clear(0)
      backend.saveLayer(bounds = FloatRect(8f, 0f, 24f, 16f), blurRadiusX = 3f, blurRadiusY = 3f)
      backend.drawRect(10f, 4f, 16f, 12f, red)
      backend.restore()
      assertThat(rgbaAt(backend.readRgbaRegion(), 24, 18, 8)[3]).isGreaterThan(0)

      // Negative control: invalid blur sigma & empty/NaN bounds produce crisp draw / no crash.
      backend.clear(0)
      for (badBlur in listOf(0f, -4f, Float.NaN, Float.POSITIVE_INFINITY)) {
        backend.saveLayer(alpha = Float.NaN, blurRadiusX = badBlur, blurRadiusY = badBlur)
        backend.drawRect(2f, 2f, 6f, 6f, red)
        backend.restore()
      }
      val crisp = backend.readRgbaRegion()
      assertThat(rgbaAt(crisp, 24, 4, 4)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(crisp, 24, 8, 4)[3]).isEqualTo(0)

      // Alpha clamping (>1 -> 1, <0 -> 0) and empty/NaN bounds keep save stack balanced.
      backend.clear(0)
      backend.saveLayer(bounds = FloatRect(Float.NaN, 0f, 10f, 10f), alpha = 2.5f)
      backend.drawRect(0f, 0f, 4f, 4f, red)
      backend.restore()
      assertThat(rgbaAt(backend.readRgbaRegion(), 24, 2, 2)[3]).isEqualTo(255)

      backend.clear(0)
      backend.saveLayer(bounds = FloatRect(0f, 0f, 8f, 8f), alpha = -1f)
      backend.drawRect(0f, 0f, 4f, 4f, red)
      backend.restore()
      assertThat(rgbaAt(backend.readRgbaRegion(), 24, 2, 2)[3]).isEqualTo(0)

      backend.saveLayer(bounds = FloatRect(10f, 10f, 5f, 5f), alpha = 1f)
      backend.restore()
      assertThat(backend.saveCount).isEqualTo(1)
    }
  }

  @Test
  fun graphicsLayer_alphaBlurTransformAndCircleShape_compositesAndDisposesCleanly() {
    SkikoCanvasBackend(24, 24).use { backend ->
      // Unbalanced endGraphicsLayer & invalid dimensions are safe no-ops.
      backend.endGraphicsLayer()
      backend.startGraphicsLayer(0, 10)
      backend.endGraphicsLayer()
      assertThat(backend.dirtyBounds).isNull()

      backend.startGraphicsLayer(16, 16)
      backend.drawRect(0f, 0f, 16f, 16f, fillPaint(0xFFFF0000.toInt()))
      backend.setGraphicsLayer(
        mapOf(
          GraphicsLayerModifierOperation.TRANSLATION_X to 4f,
          GraphicsLayerModifierOperation.TRANSLATION_Y to 4f,
          GraphicsLayerModifierOperation.ALPHA to 0.5f,
          GraphicsLayerModifierOperation.SHAPE to GraphicsLayerModifierOperation.SHAPE_CIRCLE,
          GraphicsLayerModifierOperation.HAS_BLUR to 1,
          GraphicsLayerModifierOperation.BLUR_RADIUS_X to -2f, // Invalid blur ignored safely.
          GraphicsLayerModifierOperation.BLUR_RADIUS_Y to Float.NaN,
        ),
      )
      backend.endGraphicsLayer()

      val pixels = backend.readRgbaRegion()
      // Center (12, 12) is inside circle at 50% alpha; corner (4, 4) is clipped outside circle.
      assertThat(abs(rgbaAt(pixels, 24, 12, 12)[3] - 128)).isAtMost(2)
      assertThat(rgbaAt(pixels, 24, 4, 4)[3]).isEqualTo(0)
      assertThat(backend.dirtyBounds).isNotNull()
    }
  }

  @Test
  fun drawBitmap_fullAndSrcSubRect_copiesExactPixelsAndGuardsInvalidRects() {
    val bmp =
      DecodedBitmap(
        width = 2,
        height = 2,
        argbPixels =
          intArrayOf(
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFFFFFFFF.toInt(),
          ),
      )

    SkikoCanvasBackend(8, 8).use { backend ->
      backend.drawBitmap(bmp, dst = FloatRect(0f, 0f, 4f, 4f))
      val full = backend.readRgbaRegion()
      assertThat(rgbaAt(full, 8, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(rgbaAt(full, 8, 3, 0)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(rgbaAt(full, 8, 0, 3)).isEqualTo(listOf(0, 0, 255, 255))
      assertThat(rgbaAt(full, 8, 3, 3)).isEqualTo(listOf(255, 255, 255, 255))

      backend.clear(0)
      backend.drawBitmap(bmp, dst = FloatRect(0f, 0f, 4f, 4f), src = PixelRect(1, 0, 2, 1))
      val cropped = backend.readRgbaRegion()
      assertThat(rgbaAt(cropped, 8, 0, 0)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(rgbaAt(cropped, 8, 3, 3)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(rgbaAt(cropped, 8, 5, 5)[3]).isEqualTo(0)

      // Negative controls: out-of-bounds src and invalid/NaN dst must be safe no-ops.
      backend.clear(0)
      backend.drawBitmap(bmp, dst = FloatRect(0f, 0f, 4f, 4f), src = PixelRect(-1, 0, 1, 1))
      backend.drawBitmap(bmp, dst = FloatRect(0f, 0f, 4f, 4f), src = PixelRect(0, 0, 3, 1))
      backend.drawBitmap(bmp, dst = FloatRect(0f, 0f, 4f, 4f), src = PixelRect(1, 1, 1, 1))
      backend.drawBitmap(bmp, dst = FloatRect(4f, 4f, 2f, 2f))
      backend.drawBitmap(bmp, dst = FloatRect(Float.NaN, 0f, 4f, 4f))
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()

      // Transparent paint.color must NOT hide bitmap pixels; only paint.alpha modulates bitmap.
      val transparentColorPaint = PaintState(color = 0x00000000, alpha = 1f)
      backend.drawBitmap(bmp, dst = FloatRect(0f, 0f, 4f, 4f), paint = transparentColorPaint)
      assertThat(rgbaAt(backend.readRgbaRegion(), 8, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))

      backend.clear(0)
      backend.drawBitmap(
        bmp,
        dst = FloatRect(0f, 0f, 4f, 4f),
        paint = PaintState(color = 0x00000000, alpha = 0.5f),
      )
      assertThat(abs(rgbaAt(backend.readRgbaRegion(), 8, 0, 0)[3] - 128)).isAtMost(2)
    }
  }

  @Test
  fun toGraphicsLayer_renderedRegion_producesHashedLayerAndDetectsChanges() {
    SkikoCanvasBackend(16, 16).use { backend ->
      backend.drawRect(2f, 2f, 10f, 10f, fillPaint(0xFFFF0000.toInt()))
      val layer1 = backend.toGraphicsLayer(7, -1, CellRect(0, 0, 2, 1), PixelRect(0, 0, 12, 12))
      assertThat(layer1.id).isEqualTo(7)
      assertThat(layer1.zIndex).isEqualTo(-1)
      assertThat(layer1.pixelWidth).isEqualTo(12)
      assertThat(layer1.pixelHeight).isEqualTo(12)

      backend.drawRect(2f, 2f, 10f, 10f, fillPaint(0xFF0000FF.toInt()))
      val layer2 = backend.toGraphicsLayer(7, -1, CellRect(0, 0, 2, 1), PixelRect(0, 0, 12, 12))
      assertThat(layer2.contentHash).isNotEqualTo(layer1.contentHash)
    }
  }

  @Test
  fun sanitizeUtf16_unpairedSurrogatesAndValidEmoji_replacesOnlyInvalidOnSlowPath() {
    for (valid in listOf("", "Hello", "漢", "\uD83D\uDE00", "A\uD83D\uDE00B")) {
      assertThat(sanitizeUtf16(valid)).isSameInstanceAs(valid)
    }
    assertThat(sanitizeUtf16("\uD800")).isEqualTo("\uFFFD")
    assertThat(sanitizeUtf16("\uDC00")).isEqualTo("\uFFFD")
    assertThat(sanitizeUtf16("\uDC00\uD800")).isEqualTo("\uFFFD\uFFFD")
    assertThat(sanitizeUtf16("\uD800\uD83D\uDE00")).isEqualTo("\uFFFD\uD83D\uDE00")
    assertThat(sanitizeUtf16("\uD83D\uDE00\uD800")).isEqualTo("\uD83D\uDE00\uFFFD")
  }

  @Test
  fun drawTextAndTextOnPath_unpairedSurrogatesAndMultiContour_rendersInkAndMatchesReplacement() {
    val textPaint = PaintState(color = 0xFFFFFFFF.toInt(), textSize = 14f)
    SkikoCanvasBackend(80, 32).use { bad ->
      SkikoCanvasBackend(80, 32).use { replacement ->
        bad.drawText("A\uD800B", 4f, 18f, textPaint)
        replacement.drawText("A\uFFFDB", 4f, 18f, textPaint)
        val badBytes = bad.readRgbaRegion()
        assertThat(badBytes.any { it != 0.toByte() }).isTrue()
        assertThat(badBytes).isEqualTo(replacement.readRgbaRegion())

        bad.clear(0)
        replacement.clear(0)
        bad.drawText("A\uDC00\uD800B", 4f, 18f, textPaint)
        replacement.drawText("A\uFFFD\uFFFDB", 4f, 18f, textPaint)
        val reversedBytes = bad.readRgbaRegion()
        assertThat(reversedBytes.any { it != 0.toByte() }).isTrue()
        assertThat(reversedBytes).isEqualTo(replacement.readRgbaRegion())

        // Valid emoji surrogate pair renders/measures cleanly without replacing code points.
        bad.clear(0)
        bad.drawText("\uD83D\uDE00", 4f, 18f, textPaint)
        assertThat(bad.dirtyBounds).isNotNull()

        // Negative controls: textSize = 0f and non-finite coordinates produce no pixels.
        bad.clear(0)
        bad.drawText("Hi", 4f, 18f, textPaint.copy(textSize = 0f))
        bad.drawText("Hi", Float.NaN, 18f, textPaint)
        assertThat(bad.readRgbaRegion().all { it == 0.toByte() }).isTrue()

        // drawTextOnPath unpaired surrogate matches U+FFFD byte-for-byte with non-zero ink.
        bad.paths.put(1, horizontalLinePath(4f, 18f, 76f))
        replacement.paths.put(1, horizontalLinePath(4f, 18f, 76f))
        bad.clear(0)
        replacement.clear(0)
        bad.drawTextOnPath("Hi\uD800", pathId = 1, hOffset = 0f, vOffset = 0f, paint = textPaint)
        replacement.drawTextOnPath(
          "Hi\uFFFD",
          pathId = 1,
          hOffset = 0f,
          vOffset = 0f,
          paint = textPaint,
        )
        val onPathBytes = bad.readRgbaRegion()
        assertThat(onPathBytes.any { it != 0.toByte() }).isTrue()
        assertThat(onPathBytes).isEqualTo(replacement.readRgbaRegion())

        // Multi-contour path: short contour 0 (10px) + contour 1 (60px) at y=28 draws glyphs on
        // y=28.
        val twoContours =
          horizontalLinePath(4f, 10f, 14f).dropLast(1).toFloatArray() +
            horizontalLinePath(4f, 28f, 64f)
        bad.clear(0)
        bad.paths.put(2, twoContours)
        bad.drawTextOnPath("ABCDEF", pathId = 2, hOffset = 0f, vOffset = 0f, paint = textPaint)
        val lowerHalf = bad.readRgbaRegion(PixelRect(0, 16, 80, 32))
        assertThat(lowerHalf.any { it != 0.toByte() }).isTrue()

        // Negative controls: missing path ID and non-finite offset.
        bad.clear(0)
        bad.drawTextOnPath("Hi", pathId = 999, hOffset = 0f, vOffset = 0f, paint = textPaint)
        bad.drawTextOnPath("Hi", pathId = 1, hOffset = Float.NaN, vOffset = 0f, paint = textPaint)
        assertThat(bad.readRgbaRegion().all { it == 0.toByte() }).isTrue()
      }
    }
  }

  @Test
  fun familyCandidates_genericAndNamedSpecs_prioritizesMatchingCrossPlatformFallbacks() {
    val sans =
      SkikoTypefaceResolver.familyCandidates(
        TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SANS_SERIF, weight = 400, italic = false),
      )
    assertThat(sans.first()).isEqualTo("sans-serif")
    assertThat(sans).contains("Helvetica Neue")
    assertThat(sans.last()).isNull()
    assertThat(sans).containsNoDuplicates()

    val serif =
      SkikoTypefaceResolver.familyCandidates(
        TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, weight = 400, italic = false),
      )
    assertThat(serif.first()).isEqualTo("serif")
    assertThat(serif.indexOf("Times New Roman")).isLessThan(serif.indexOf("Helvetica Neue"))

    val mono =
      SkikoTypefaceResolver.familyCandidates(
        TypefaceSpec.Generic(PaintBundle.FONT_TYPE_MONOSPACE, weight = 400, italic = false),
      )
    assertThat(mono.first()).isEqualTo("monospace")
    assertThat(mono.indexOf("Menlo")).isLessThan(mono.indexOf("Helvetica Neue"))

    val named =
      SkikoTypefaceResolver.familyCandidates(
        TypefaceSpec.Named("NonExistentCustomFont", weight = 400, italic = false),
      )
    assertThat(named.first()).isEqualTo("NonExistentCustomFont")
    assertThat(named).contains("Helvetica Neue")
    assertThat(named.last()).isNull()
  }

  @Test
  fun resolve_genericAndUnknownNamedSpecs_returnsNonEmptyGlyphBearingTypeface() {
    val specs =
      listOf(
        TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SANS_SERIF, weight = 400, italic = false),
        TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, weight = 400, italic = true),
        TypefaceSpec.Generic(PaintBundle.FONT_TYPE_MONOSPACE, weight = 700, italic = false),
        TypefaceSpec.Named("DefinitelyNonExistentFontFamily_12345", weight = 400, italic = false),
      )
    for (spec in specs) {
      SkikoTypefaceResolver.resolve(spec, fontBytes = null).use { tf ->
        assertThat(tf.getUTF32Glyph('A'.code)).isNotEqualTo(0.toShort())
      }
    }
  }

  @Test
  fun drawRectAndRoundRect_invertedCoordinates_normalizesBoundsAndMatchesCanonical() {
    val red = fillPaint(0xFFFF0000.toInt())
    SkikoCanvasBackend(64, 64).use { canonical ->
      SkikoCanvasBackend(64, 64).use { inverted ->
        canonical.drawRect(10f, 12f, 42f, 36f, red)
        for (rect in
          listOf(
            FloatRect(42f, 36f, 10f, 12f),
            FloatRect(10f, 36f, 42f, 12f),
            FloatRect(42f, 12f, 10f, 36f),
          )) {
          inverted.clear(0)
          inverted.drawRect(rect.left, rect.top, rect.right, rect.bottom, red)
          assertThat(inverted.dirtyBounds).isEqualTo(canonical.dirtyBounds)
          assertThat(inverted.readRgbaRegion()).isEqualTo(canonical.readRgbaRegion())
        }

        canonical.clear(0)
        canonical.drawRoundRect(8f, 14f, 48f, 44f, 6f, 6f, red)
        for (rect in
          listOf(
            FloatRect(48f, 44f, 8f, 14f),
            FloatRect(8f, 44f, 48f, 14f),
            FloatRect(48f, 14f, 8f, 44f),
          )) {
          inverted.clear(0)
          inverted.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, 6f, 6f, red)
          assertThat(inverted.dirtyBounds).isEqualTo(canonical.dirtyBounds)
          assertThat(inverted.readRgbaRegion()).isEqualTo(canonical.readRgbaRegion())
        }

        // Negative controls: zero-area and non-finite bounds remain no-ops.
        inverted.clear(0)
        inverted.drawRect(10f, 10f, 10f, 30f, red)
        inverted.drawRect(Float.NaN, 10f, 30f, 30f, red)
        inverted.drawRoundRect(10f, 20f, 30f, 20f, 4f, 4f, red)
        inverted.drawRoundRect(10f, 10f, Float.POSITIVE_INFINITY, 30f, 4f, 4f, red)
        assertThat(inverted.dirtyBounds).isNull()
        assertThat(inverted.readRgbaRegion().all { it == 0.toByte() }).isTrue()
      }
    }
  }
}

private fun fillPaint(argb: Int, alpha: Float = 1f): PaintState =
  PaintState(color = argb, alpha = alpha, style = PaintBundle.STYLE_FILL, antiAlias = false)

private fun rgbaAt(bytes: ByteArray, width: Int, x: Int, y: Int): List<Int> {
  val offset = (y * width + x) * 4
  return listOf(
    bytes[offset].toInt() and 0xFF,
    bytes[offset + 1].toInt() and 0xFF,
    bytes[offset + 2].toInt() and 0xFF,
    bytes[offset + 3].toInt() and 0xFF,
  )
}

private fun horizontalLinePath(x0: Float, y: Float, x1: Float): FloatArray =
  floatArrayOf(
    androidx.compose.remote.core.operations.PathData.MOVE_NAN,
    x0,
    y,
    androidx.compose.remote.core.operations.PathData.LINE_NAN,
    0f,
    0f,
    x1,
    y,
    androidx.compose.remote.core.operations.PathData.DONE_NAN,
  )
