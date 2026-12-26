package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.DrawMesh2D
import androidx.compose.remote.core.operations.MatrixFromPath
import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TextureShaderSpec
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.jupiter.api.Test

class SkikoCanvasBackendAdvancedTest {

  @Test
  fun pathRegistry_allPathDataVerbsAndWindingModes_rasterizesCurvesAndEvenOddHole() {
    val curvePath =
      floatArrayOf(
        PathData.MOVE_NAN,
        2f,
        2f,
        PathData.LINE_NAN,
        0f,
        0f,
        22f,
        2f,
        PathData.QUADRATIC_NAN,
        0f,
        0f,
        22f,
        12f,
        22f,
        22f,
        PathData.CONIC_NAN,
        0f,
        0f,
        12f,
        22f,
        2f,
        22f,
        0.707f,
        PathData.CUBIC_NAN,
        0f,
        0f,
        2f,
        16f,
        2f,
        8f,
        2f,
        2f,
        PathData.CLOSE_NAN,
        PathData.DONE_NAN,
      )

    // Two concentric clockwise squares: EVEN_ODD punches center hole; WINDING fills center.
    val concentric = rectPathData(2f, 2f, 22f, 22f) + rectPathData(8f, 8f, 16f, 16f)

    SkikoCanvasBackend(24, 24).use { backend ->
      val red = PaintState(color = 0xFFFF0000.toInt(), antiAlias = false)
      assertThat(backend.paths.put(1, curvePath)).isTrue()
      backend.drawPath(1, red)
      val curvePixels = backend.readRgbaRegion()
      assertThat(pixelRgba(curvePixels, 24, 12, 12)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(curvePixels, 24, 0, 0)[3]).isEqualTo(0)

      backend.clear(0)
      assertThat(backend.paths.put(2, concentric, winding = 0)).isTrue()
      backend.drawPath(2, red)
      assertThat(pixelRgba(backend.readRgbaRegion(), 24, 12, 12)).isEqualTo(listOf(255, 0, 0, 255))

      backend.clear(0)
      assertThat(backend.paths.put(3, concentric, winding = 1)).isTrue()
      backend.drawPath(3, red)
      val evenOddPixels = backend.readRgbaRegion()
      assertThat(pixelRgba(evenOddPixels, 24, 5, 12)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(evenOddPixels, 24, 12, 12)[3]).isEqualTo(0)

      // Winding 2 = INVERSE_EVEN_ODD (fills outside AND center hole, leaves ring transparent).
      backend.clear(0)
      assertThat(backend.paths.put(4, concentric, winding = 2)).isTrue()
      backend.drawPath(4, red)
      val invEvenOdd = backend.readRgbaRegion()
      assertThat(pixelRgba(invEvenOdd, 24, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(invEvenOdd, 24, 12, 12)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(invEvenOdd, 24, 5, 12)[3]).isEqualTo(0)

      // Winding 3 = INVERSE_WINDING (fills outside only, leaves both ring and center transparent).
      backend.clear(0)
      assertThat(backend.paths.put(5, concentric, winding = 3)).isTrue()
      backend.drawPath(5, red)
      val invWinding = backend.readRgbaRegion()
      assertThat(pixelRgba(invWinding, 24, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(invWinding, 24, 5, 12)[3]).isEqualTo(0)
      assertThat(pixelRgba(invWinding, 24, 12, 12)[3]).isEqualTo(0)

      // SkikoPathRegistry.clear() disposes stored paths and keeps registry reusable.
      backend.paths.clear()
      assertThat(backend.paths.contains(1)).isFalse()
      assertThat(backend.paths.contains(5)).isFalse()
      assertThat(backend.paths.put(1, rectPathData(0f, 0f, 4f, 4f))).isTrue()
      assertThat(backend.paths.contains(1)).isTrue()
    }
  }

  @Test
  fun pathRegistry_malformedTruncatedNanAndNegativeConicWeight_rejectsCleanly() {
    SkikoPathRegistry().use { registry ->
      val malformedInputs =
        listOf(
          FloatArray(0),
          floatArrayOf(1.5f, 0f, 0f), // Non-NaN verb token.
          floatArrayOf(Utils.asNan(99), 0f, 0f), // Unknown verb ID.
          floatArrayOf(PathData.MOVE_NAN, 1f), // Truncated MOVE.
          floatArrayOf(PathData.MOVE_NAN, 0f, 0f, PathData.LINE_NAN, 0f, 0f, 5f), // Truncated LINE.
          floatArrayOf(PathData.MOVE_NAN, Float.NaN, 0f), // NaN coord.
          floatArrayOf(PathData.MOVE_NAN, Float.POSITIVE_INFINITY, 0f), // Inf coord.
          floatArrayOf(
            PathData.MOVE_NAN,
            0f,
            0f,
            PathData.CONIC_NAN,
            0f,
            0f,
            5f,
            5f,
            10f,
            0f,
            -0.5f, // Negative conic weight.
          ),
          FloatArray(SkikoPathRegistry.MAX_PATH_FLOATS + 1) { PathData.CLOSE_NAN },
        )

      for ((idx, data) in malformedInputs.withIndex()) {
        assertThat(registry.put(idx + 1, data)).isFalse()
        assertThat(registry.contains(idx + 1)).isFalse()
      }
    }
  }

  @Test
  fun combinePath_allFiveBooleanOps_matchesExactPlanarRegionPixels() {
    SkikoCanvasBackend(24, 16).use { backend ->
      val paint = PaintState(color = 0xFFFF0000.toInt(), antiAlias = false)
      backend.paths.put(1, rectPathData(0f, 0f, 16f, 16f))
      backend.paths.put(2, rectPathData(8f, 0f, 24f, 16f))

      val expected =
        mapOf(
          PathCombine.OP_UNION to Triple(true, true, true),
          PathCombine.OP_INTERSECT to Triple(false, true, false),
          PathCombine.OP_DIFFERENCE to Triple(true, false, false),
          PathCombine.OP_REVERSE_DIFFERENCE to Triple(false, false, true),
          PathCombine.OP_XOR to Triple(true, false, true),
        )

      for ((op, zones) in expected) {
        backend.clear(0)
        assertThat(backend.paths.combine(10, 1, 2, op)).isTrue()
        backend.drawPath(10, paint)
        val pixels = backend.readRgbaRegion()
        assertThat(pixelRgba(pixels, 24, 4, 8)[3] > 0).isEqualTo(zones.first)
        assertThat(pixelRgba(pixels, 24, 12, 8)[3] > 0).isEqualTo(zones.second)
        assertThat(pixelRgba(pixels, 24, 20, 8)[3] > 0).isEqualTo(zones.third)
      }

      assertThat(backend.paths.combine(11, 1, 2, 99.toByte())).isFalse()
      assertThat(backend.paths.combine(11, 1, 999, PathCombine.OP_UNION)).isFalse()
    }
  }

  @Test
  fun tweenPath_interpolatablePathsAcrossRange_interpolatesInCorrectDirection() {
    SkikoCanvasBackend(24, 8).use { backend ->
      val paint = PaintState(color = 0xFFFF0000.toInt(), antiAlias = false)
      backend.paths.put(1, rectPathData(0f, 0f, 8f, 8f))
      backend.paths.put(2, rectPathData(16f, 0f, 24f, 8f))

      // tween = 0f must yield path1 (catches Skia SkPath::interpolate inverted weight polarity!).
      backend.drawTweenPath(1, 2, tween = 0f, paint = paint)
      val atZero = backend.readRgbaRegion()
      assertThat(pixelRgba(atZero, 24, 4, 4)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(atZero, 24, 20, 4)[3]).isEqualTo(0)

      // tween = 1f must yield path2.
      backend.clear(0)
      backend.drawTweenPath(1, 2, tween = 1f, paint = paint)
      val atOne = backend.readRgbaRegion()
      assertThat(pixelRgba(atOne, 24, 20, 4)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(atOne, 24, 4, 4)[3]).isEqualTo(0)

      // tween = 0.5f lands at midpoint [8..16).
      backend.clear(0)
      assertThat(backend.paths.tween(3, 1, 2, 0.5f)).isTrue()
      backend.drawPath(3, paint)
      val atMid = backend.readRgbaRegion()
      assertThat(pixelRgba(atMid, 24, 12, 4)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(atMid, 24, 4, 4)[3]).isEqualTo(0)
      assertThat(pixelRgba(atMid, 24, 20, 4)[3]).isEqualTo(0)

      // Out-of-range tween clamps to [0, 1].
      backend.clear(0)
      backend.drawTweenPath(1, 2, tween = -0.5f, paint = paint)
      assertThat(backend.readRgbaRegion()).isEqualTo(atZero)

      backend.clear(0)
      backend.drawTweenPath(1, 2, tween = 1.5f, paint = paint)
      assertThat(backend.readRgbaRegion()).isEqualTo(atOne)
    }
  }

  @Test
  fun tweenPath_incompatibleStructureOrNanTween_returnsFalseWithoutThrowing() {
    val triangle =
      floatArrayOf(
        PathData.MOVE_NAN,
        0f,
        0f,
        PathData.LINE_NAN,
        0f,
        0f,
        10f,
        0f,
        PathData.LINE_NAN,
        0f,
        0f,
        5f,
        10f,
        PathData.CLOSE_NAN,
      )
    SkikoCanvasBackend(16, 16).use { backend ->
      backend.paths.put(1, triangle)
      backend.paths.put(2, rectPathData(0f, 0f, 10f, 10f))

      assertThat(backend.paths.tween(3, 1, 2, 0.5f)).isFalse()
      assertThat(backend.paths.tween(3, 1, 1, Float.NaN)).isFalse()
      assertThat(backend.paths.tween(3, 1, 1, Float.POSITIVE_INFINITY)).isFalse()

      backend.drawTweenPath(1, 2, 0.5f, PaintState(color = 0xFFFF0000.toInt()))
      backend.drawTweenPath(1, 1, Float.NaN, PaintState(color = 0xFFFF0000.toInt()))
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()
    }
  }

  @Test
  fun drawPath_trimRangeAndClipPath_slicesArcLengthAndMasksIntersectVsDifference() {
    val line =
      floatArrayOf(
        PathData.MOVE_NAN,
        0f,
        8f,
        PathData.LINE_NAN,
        0f,
        0f,
        24f,
        8f,
        PathData.DONE_NAN,
      )
    val stroke =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(24, 16).use { backend ->
      backend.paths.put(1, line)
      backend.drawPath(1, stroke, start = 0f, end = 0.5f)
      val trimmed = backend.readRgbaRegion()
      assertThat(pixelRgba(trimmed, 24, 6, 8)).isEqualTo(listOf(255, 255, 255, 255))
      assertThat(pixelRgba(trimmed, 24, 18, 8)[3]).isEqualTo(0)

      // Negative controls: inverted and NaN trim ranges draw nothing.
      backend.clear(0)
      backend.drawPath(1, stroke, start = 0.8f, end = 0.2f)
      backend.drawPath(1, stroke, start = Float.NaN, end = 1f)
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()

      // clipPath INTERSECT vs DIFFERENCE.
      backend.paths.put(2, rectPathData(6f, 2f, 18f, 14f))
      val blue = PaintState(color = 0xFF0000FF.toInt(), antiAlias = false)
      backend.save()
      backend.clipPath(2, ClipPath.INTERSECT)
      backend.drawRect(0f, 0f, 24f, 16f, blue)
      backend.restore()
      val intersect = backend.readRgbaRegion()
      assertThat(pixelRgba(intersect, 24, 12, 8)).isEqualTo(listOf(0, 0, 255, 255))
      assertThat(pixelRgba(intersect, 24, 2, 8)[3]).isEqualTo(0)

      backend.clear(0)
      backend.save()
      backend.clipPath(2, ClipPath.DIFFERENCE)
      backend.drawRect(0f, 0f, 24f, 16f, blue)
      backend.restore()
      val diff = backend.readRgbaRegion()
      assertThat(pixelRgba(diff, 24, 12, 8)[3]).isEqualTo(0)
      assertThat(pixelRgba(diff, 24, 2, 8)).isEqualTo(listOf(0, 0, 255, 255))
    }
  }

  @Test
  fun measureMatrix_positionTangentAndVerticalOffset_matchesExpectedTransform() {
    val verticalLine =
      floatArrayOf(
        PathData.MOVE_NAN,
        10f,
        0f,
        PathData.LINE_NAN,
        0f,
        0f,
        10f,
        20f,
        PathData.DONE_NAN,
      )
    SkikoPathRegistry().use { registry ->
      registry.put(1, verticalLine)
      val flags = MatrixFromPath.POSITION_MATRIX_FLAG or MatrixFromPath.TANGENT_MATRIX_FLAG
      val matrix = registry.measureMatrix(1, fraction = 0.5f, vOffset = 4f, flags = flags)
      assertThat(matrix).isNotNull()
      // Downward tangent (0, 1) -> normal is (-1, 0), so vOffset=4 shifts X from 10 to 6.
      assertThat(abs(matrix!!.m02 - 6f)).isLessThan(0.01f)
      assertThat(abs(matrix.m12 - 10f)).isLessThan(0.01f)
      assertThat(abs(matrix.m10 - 1f)).isLessThan(0.01f)

      assertThat(registry.measureMatrix(1, Float.NaN, 0f, flags)).isNull()
      assertThat(registry.measureMatrix(999, 0.5f, 0f, flags)).isNull()
    }
  }

  @Test
  fun gradients_linearRadialTwoPointAndSweep_rendersExpectedColorTransitions() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val green = 0xFF00FF00.toInt()

    SkikoCanvasBackend(32, 32).use { backend ->
      // Linear gradient with custom alpha modulation.
      val linear =
        PaintState(
          alpha = 0.5f,
          gradient = GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 32f, 0f, tileMode = 0),
        )
      backend.drawRect(0f, 0f, 32f, 32f, linear)
      val linPx = backend.readRgbaRegion()
      assertThat(pixelRgba(linPx, 32, 1, 16)[0]).isGreaterThan(220)
      assertThat(pixelRgba(linPx, 32, 30, 16)[2]).isGreaterThan(220)
      assertThat(abs(pixelRgba(linPx, 32, 16, 16)[3] - 128)).isAtMost(2)

      // Radial gradient: red center -> blue outer ring.
      backend.clear(0)
      val radial =
        PaintState(
          gradient = GradientSpec.Radial(listOf(red, blue), listOf(0f, 1f), 16f, 16f, 14f, 0),
        )
      backend.drawRect(0f, 0f, 32f, 32f, radial)
      val radPx = backend.readRgbaRegion()
      assertThat(pixelRgba(radPx, 32, 16, 16)[0]).isGreaterThan(220)
      assertThat(pixelRgba(radPx, 32, 1, 16)[2]).isGreaterThan(220)

      // Two-point conical gradient.
      backend.clear(0)
      val conical =
        PaintState(
          gradient =
            GradientSpec.TwoPointRadial(listOf(red, blue), null, 12f, 16f, 2f, 20f, 16f, 14f, 0),
        )
      backend.drawRect(0f, 0f, 32f, 32f, conical)
      val conPx = backend.readRgbaRegion()
      assertThat(pixelRgba(conPx, 32, 12, 16)[0]).isGreaterThan(200)
      assertThat(pixelRgba(conPx, 32, 31, 16)[2]).isGreaterThan(200)

      // Sweep gradient: distinct colors across angular quadrants.
      backend.clear(0)
      val sweep =
        PaintState(gradient = GradientSpec.Sweep(listOf(red, green, blue), null, 16f, 16f))
      backend.drawRect(0f, 0f, 32f, 32f, sweep)
      val swpPx = backend.readRgbaRegion()
      assertThat(pixelRgba(swpPx, 32, 30, 17)[0]).isGreaterThan(200)
      assertThat(pixelRgba(swpPx, 32, 4, 24)[1]).isGreaterThan(100)
      assertThat(pixelRgba(swpPx, 32, 30, 14)[2]).isGreaterThan(200)
    }
  }

  @Test
  fun gradients_singleColorAndDegenerateGeometry_fallsBackToSolidWithoutCrash() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val degenerateSpecs =
      listOf(
        GradientSpec.Linear(listOf(red), null, 0f, 0f, 16f, 0f, 0),
        GradientSpec.Linear(listOf(red, blue), null, 5f, 5f, 5f, 5f, 0),
        GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 1e-20f, 0f, 0),
        GradientSpec.Linear(listOf(red, blue), null, -1.8e38f, 0f, 1.8e38f, 0f, 0),
        GradientSpec.Linear(listOf(red, blue), null, 0f, 0f, 3.0e38f, 3.0e38f, 0),
        GradientSpec.Radial(listOf(red, blue), null, 8f, 8f, 0f, 0),
        GradientSpec.Radial(listOf(red, blue), null, 8f, 8f, Float.MIN_VALUE, 0),
        GradientSpec.TwoPointRadial(listOf(red, blue), null, 8f, 8f, 4f, 8f, 8f, 4f, 0),
        GradientSpec.TwoPointRadial(listOf(red, blue), null, -1e-4f, 0f, 0f, 1e-4f, 0f, 1e-4f, 0),
        GradientSpec.TwoPointRadial(
          listOf(red, blue),
          null,
          -Float.MAX_VALUE,
          0f,
          0f,
          Float.MAX_VALUE,
          0f,
          Float.MAX_VALUE,
          0,
        ),
      )
    SkikoCanvasBackend(16, 16).use { backend ->
      for (spec in degenerateSpecs) {
        backend.clear(0)
        backend.drawRect(0f, 0f, 16f, 16f, PaintState(gradient = spec))
        assertThat(pixelRgba(backend.readRgbaRegion(), 16, 8, 8)[3]).isEqualTo(255)
      }
    }
  }

  @Test
  fun pathEffects_dashDiscreteSumComposeAndTextureShader_rendersExpectedPatterns() {
    val checker =
      DecodedBitmap(
        width = 2,
        height = 2,
        argbPixels =
          intArrayOf(
            0xFFFF0000.toInt(),
            0xFF0000FF.toInt(),
            0xFF0000FF.toInt(),
            0xFFFF0000.toInt(),
          ),
      )
    SkikoCanvasBackend(40, 16, bitmapResolver = { id -> if (id == 7) checker else null }).use {
      backend ->
      val dash0 = PaintPathEffects.encode(PaintPathEffects.Dash(0f, 6f, 6f)).toList()
      val stroke =
        PaintState(
          color = 0xFFFFFFFF.toInt(),
          style = PaintBundle.STYLE_STROKE,
          strokeWidth = 2f,
          antiAlias = false,
          pathEffect = dash0,
        )
      backend.drawLine(0f, 8f, 40f, 8f, stroke)
      val dashed0 = backend.readRgbaRegion()
      assertThat(pixelRgba(dashed0, 40, 3, 8)).isEqualTo(listOf(255, 255, 255, 255))
      assertThat(pixelRgba(dashed0, 40, 9, 8)[3]).isEqualTo(0)

      // Negative control: shifting phase by 6f flips dash and gap positions.
      backend.clear(0)
      val dash6 = PaintPathEffects.encode(PaintPathEffects.Dash(6f, 6f, 6f)).toList()
      backend.drawLine(0f, 8f, 40f, 8f, stroke.copy(pathEffect = dash6))
      val dashed6 = backend.readRgbaRegion()
      assertThat(pixelRgba(dashed6, 40, 3, 8)[3]).isEqualTo(0)
      assertThat(pixelRgba(dashed6, 40, 9, 8)).isEqualTo(listOf(255, 255, 255, 255))

      // Sum & Compose path effects render cleanly without leaking intermediate effects.
      val discrete = PaintPathEffects.Discrete(4f, 1f)
      val sumEncoded =
        PaintPathEffects.encode(PaintPathEffects.Sum(PaintPathEffects.Dash(0f, 6f, 6f), discrete))
      val composeEncoded =
        PaintPathEffects.encode(
          PaintPathEffects.Compose(PaintPathEffects.Dash(0f, 6f, 6f), discrete),
        )
      backend.clear(0)
      backend.drawLine(0f, 8f, 40f, 8f, stroke.copy(pathEffect = sumEncoded.toList()))
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()
      backend.clear(0)
      backend.drawLine(0f, 8f, 40f, 8f, stroke.copy(pathEffect = composeEncoded.toList()))
      assertThat(backend.readRgbaRegion().any { it != 0.toByte() }).isTrue()

      // PathDash stamps valid shape along path, leaving gaps between stamps.
      backend.clear(0)
      backend.paths.put(42, rectPathData(-2f, -2f, 2f, 2f))
      val pathDash = PaintPathEffects.pathDash(42, 12f, 0f, 0).toList()
      backend.drawLine(4f, 8f, 36f, 8f, stroke.copy(pathEffect = pathDash))
      val stamped = backend.readRgbaRegion()
      assertThat(stamped.any { it != 0.toByte() }).isTrue()
      assertThat(pixelRgba(stamped, 40, 10, 8)[3]).isEqualTo(0)

      // Repeating texture shader tiles the 2x2 checker across the target rect.
      backend.clear(0)
      val textured =
        PaintState(
          textureShader =
            TextureShaderSpec(
              bitmapId = 7,
              tileX = 1,
              tileY = 1,
              filterMode = 0,
              maxAnisotropy = 1,
            ),
        )
      backend.drawRect(0f, 0f, 6f, 6f, textured)
      val texPx = backend.readRgbaRegion()
      assertThat(pixelRgba(texPx, 40, 0, 0)).isEqualTo(listOf(255, 0, 0, 255))
      assertThat(pixelRgba(texPx, 40, 1, 0)).isEqualTo(listOf(0, 0, 255, 255))
      assertThat(pixelRgba(texPx, 40, 2, 0)).isEqualTo(listOf(255, 0, 0, 255))
    }
  }

  @Test
  fun pathEffects_invalidDashIntervalsOrZeroPtrTraps_ignoresEffectWithoutCrash() {
    val dashTag = java.lang.Float.intBitsToFloat(PaintPathEffects.DASH)
    val baseStroke =
      PaintState(
        color = 0xFFFFFFFF.toInt(),
        style = PaintBundle.STYLE_STROKE,
        strokeWidth = 2f,
        antiAlias = false,
      )
    SkikoCanvasBackend(24, 16).use { backend ->
      backend.paths.put(1, floatArrayOf(PathData.DONE_NAN)) // Empty path -> makePath1D 0L trap.
      backend.paths.put(2, rectPathData(-2f, -2f, 2f, 2f))
      val invalidPayloads =
        listOf(
          emptyList(),
          listOf(java.lang.Float.intBitsToFloat(99)),
          listOf(dashTag, 0f), // Truncated.
          PaintPathEffects.encode(PaintPathEffects.Dash(0f)).toList(), // Empty intervals.
          PaintPathEffects.encode(PaintPathEffects.Dash(0f, 4f)).toList(), // Odd count.
          PaintPathEffects.encode(PaintPathEffects.Dash(0f, 0f, 0f)).toList(), // Zero sum.
          PaintPathEffects.encode(PaintPathEffects.Dash(0f, Float.MIN_VALUE, Float.MIN_VALUE))
            .toList(), // Subnormal sum.
          PaintPathEffects.encode(PaintPathEffects.Dash(0f, 4f, -2f)).toList(), // Negative.
          PaintPathEffects.encode(PaintPathEffects.Dash(0f, Float.NaN, 4f)).toList(),
          PaintPathEffects.encode(PaintPathEffects.Dash(Float.NaN, 4f, 4f)).toList(),
          PaintPathEffects.encode(PaintPathEffects.Dash(0f, Float.MAX_VALUE, Float.MAX_VALUE))
            .toList(),
          PaintPathEffects.discrete(1e-5f, 1f).toList(), // Below SK_ScalarNearlyZero.
          PaintPathEffects.discrete(2.4e-4f, 2f).toList(), // Below SK_ScalarNearlyZero.
          PaintPathEffects.pathDash(1, 10f, 0f, 0).toList(), // Empty stamp path.
          PaintPathEffects.pathDash(2, 1e-5f, 0f, 0).toList(), // Tiny advance.
        )
      for (payload in invalidPayloads) {
        backend.clear(0)
        backend.drawLine(0f, 8f, 24f, 8f, baseStroke.copy(pathEffect = payload))
        // Fallback solid stroke must paint continuously without gaps or Skiko 0L crashes.
        assertThat(pixelRgba(backend.readRgbaRegion(), 24, 9, 8))
          .isEqualTo(listOf(255, 255, 255, 255))
      }
    }
  }

  @Test
  fun drawMesh2D_coloredIndexedTexturedAndMalformedInputs_rendersValidAndRejectsInvalid() {
    val whitePaint = PaintState(color = 0xFFFFFFFF.toInt(), antiAlias = false)
    val solidGreen =
      DecodedBitmap(
        2,
        2,
        intArrayOf(0xFF00FF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FF00.toInt()),
      )

    SkikoCanvasBackend(24, 24).use { backend ->
      // Unindexed RGB triangle -> centroid is blended, outside corner stays transparent.
      val triMesh =
        Mesh2D(
          vertices = floatArrayOf(12f, 2f, 2f, 22f, 22f, 22f),
          colors = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()),
        )
      backend.drawMesh2D(triMesh, whitePaint)
      val triPx = backend.readRgbaRegion()
      val center = pixelRgba(triPx, 24, 12, 15)
      assertThat(center[0]).isGreaterThan(40)
      assertThat(center[1]).isGreaterThan(40)
      assertThat(center[2]).isGreaterThan(40)
      assertThat(pixelRgba(triPx, 24, 1, 1)[3]).isEqualTo(0)

      // Indexed quad with texture UVs (BLEND_MODULATE with white vertex colors -> green).
      backend.clear(0)
      val quadMesh =
        Mesh2D(
          vertices = floatArrayOf(0f, 0f, 24f, 0f, 24f, 24f, 0f, 24f),
          uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
          colors =
            intArrayOf(
              0xFFFFFFFF.toInt(),
              0xFFFFFFFF.toInt(),
              0xFFFFFFFF.toInt(),
              0xFFFFFFFF.toInt(),
            ),
          indices = intArrayOf(0, 1, 2, 0, 2, 3),
        )
      backend.drawMesh2D(quadMesh, whitePaint, DrawMesh2D.BLEND_MODULATE, texture = solidGreen)
      val quadPx = backend.readRgbaRegion()
      assertThat(pixelRgba(quadPx, 24, 6, 18)).isEqualTo(listOf(0, 255, 0, 255))
      assertThat(pixelRgba(quadPx, 24, 18, 6)).isEqualTo(listOf(0, 255, 0, 255))

      // Negative controls: malformed vertices, colors, uvs, and indices leave canvas untouched.
      backend.clear(0)
      val validVerts = floatArrayOf(0f, 0f, 10f, 0f, 5f, 10f)
      val badMeshes =
        listOf(
          Mesh2D(FloatArray(0)),
          Mesh2D(floatArrayOf(0f, 0f, 10f, 0f, 5f)), // Odd float count.
          Mesh2D(floatArrayOf(0f, 0f, 10f, 0f)), // < 3 vertices.
          Mesh2D(floatArrayOf(0f, 0f, Float.NaN, 0f, 5f, 10f)),
          Mesh2D(validVerts, colors = intArrayOf(0xFFFF0000.toInt())), // Wrong color count.
          Mesh2D(validVerts, uvs = floatArrayOf(0f, 0f)), // Wrong UV count.
          Mesh2D(validVerts, uvs = floatArrayOf(0f, 0f, Float.NaN, 0f, 1f, 1f)),
          Mesh2D(validVerts, indices = IntArray(0)),
          Mesh2D(validVerts, indices = intArrayOf(-1, 1, 2)),
          Mesh2D(validVerts, indices = intArrayOf(0, 1, 3)), // Out-of-range index.
          Mesh2D(validVerts, indices = intArrayOf(0, 1, 32_768)), // Short overflow wrap trap.
        )
      for (bad in badMeshes) {
        backend.drawMesh2D(bad, whitePaint)
      }
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()
    }
  }

  @Test
  fun drawMesh2D_uvOverflowAndColorsOnly_rejectsOverflowAndIgnoresTexture() {
    val whitePaint = PaintState(color = 0xFFFFFFFF.toInt(), antiAlias = false)
    val solidGreen =
      DecodedBitmap(
        2,
        2,
        intArrayOf(0xFF00FF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FF00.toInt()),
      )
    SkikoCanvasBackend(24, 24).use { backend ->
      val overflowUvMesh =
        Mesh2D(
          vertices = floatArrayOf(0f, 0f, 10f, 0f, 5f, 10f),
          uvs = floatArrayOf(0f, 0f, 2e38f, 0f, 0f, 2e38f),
        )
      backend.drawMesh2D(
        overflowUvMesh,
        whitePaint,
        DrawMesh2D.BLEND_MODULATE,
        texture = solidGreen,
      )
      assertThat(backend.readRgbaRegion().all { it == 0.toByte() }).isTrue()
      assertThat(backend.dirtyBounds).isNull()

      val redVerts = intArrayOf(0xFFFF0000.toInt(), 0xFFFF0000.toInt(), 0xFFFF0000.toInt())
      val colorOnlyMesh =
        Mesh2D(
          vertices = floatArrayOf(0f, 0f, 24f, 0f, 0f, 24f),
          uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
          colors = redVerts,
        )
      backend.drawMesh2D(
        colorOnlyMesh,
        whitePaint,
        DrawMesh2D.BLEND_COLORS_ONLY,
        texture = solidGreen,
      )
      assertThat(pixelRgba(backend.readRgbaRegion(), 24, 4, 4)).isEqualTo(listOf(255, 0, 0, 255))
    }
  }
}

private fun rectPathData(l: Float, t: Float, r: Float, b: Float): FloatArray =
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

private fun pixelRgba(bytes: ByteArray, width: Int, x: Int, y: Int): List<Int> {
  val offset = (y * width + x) * 4
  return listOf(
    bytes[offset].toInt() and 0xFF,
    bytes[offset + 1].toInt() and 0xFF,
    bytes[offset + 2].toInt() and 0xFF,
    bytes[offset + 3].toInt() and 0xFF,
  )
}
