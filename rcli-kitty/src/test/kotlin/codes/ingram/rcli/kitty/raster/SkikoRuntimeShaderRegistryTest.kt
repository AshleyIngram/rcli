package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.ShaderData
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.PaintState
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class SkikoRuntimeShaderRegistryTest {
  @Test
  fun buildShader_floatUniformsScalarVecAndMatrix_rendersExpectedRgbaPixels() {
    val source =
      """
      uniform float uRed;
      uniform vec2 uGreenBlue;
      uniform vec3 uOffset;
      uniform vec4 uScale;
      uniform float3x3 uMat;
      half4 main(float2 coord) {
        vec3 base = vec3(uRed, uGreenBlue.x, uGreenBlue.y) + uOffset;
        vec3 transformed = (uMat * base) * uScale.rgb;
        return half4(transformed, uScale.a);
      }
      """
        .trimIndent()
    val shaderData =
      ShaderData(
        1,
        10,
        hashMapOf(
          "uRed" to floatArrayOf(0.5f),
          "uGreenBlue" to floatArrayOf(0.25f, 0.0f),
          "uOffset" to floatArrayOf(0.5f, 0.25f, 0.0f),
          "uScale" to floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f),
          "uMat" to floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
        ),
        null,
        null,
      )

    SkikoRuntimeShaderRegistry().use { registry ->
      SkikoCanvasBackend(
          16,
          16,
          shaderResolver = { registry.buildShader(shaderData, source) { null } },
        )
        .use { backend ->
          backend.drawRect(0f, 0f, 16f, 16f, PaintState(shaderId = 1))
          val rgba = backend.readRgbaRegion()
          assertThat(rgba[0].toInt() and 0xFF).isAtLeast(250)
          assertThat(rgba[1].toInt() and 0xFF).isIn(124..132)
          assertThat(rgba[2].toInt() and 0xFF).isAtMost(4)
          assertThat(rgba[3].toInt() and 0xFF).isEqualTo(255)
        }
    }
  }

  @Test
  fun buildShader_intUniforms_selectsExpectedBranchColor() {
    val source =
      """
      uniform int uMode;
      uniform ivec2 uPair;
      half4 main(float2 coord) {
        if (uMode == 2 && uPair.x == 1 && uPair.y == 3) {
          return half4(0.0, 1.0, 0.0, 1.0);
        }
        return half4(1.0, 0.0, 0.0, 1.0);
      }
      """
        .trimIndent()
    val matching =
      ShaderData(
        1,
        10,
        null,
        hashMapOf("uMode" to intArrayOf(2), "uPair" to intArrayOf(1, 3)),
        null,
      )
    val nonMatching =
      ShaderData(
        2,
        10,
        null,
        hashMapOf("uMode" to intArrayOf(1), "uPair" to intArrayOf(1, 3)),
        null,
      )

    SkikoRuntimeShaderRegistry().use { registry ->
      SkikoCanvasBackend(
          16,
          16,
          shaderResolver = { id ->
            val data = if (id == 1) matching else nonMatching
            registry.buildShader(data, source) { null }
          },
        )
        .use { backend ->
          backend.drawRect(0f, 0f, 16f, 16f, PaintState(shaderId = 1))
          val green = backend.readRgbaRegion()
          assertThat(green[0].toInt() and 0xFF).isAtMost(4)
          assertThat(green[1].toInt() and 0xFF).isAtLeast(250)

          backend.clear(0)
          backend.drawRect(0f, 0f, 16f, 16f, PaintState(shaderId = 2))
          val red = backend.readRgbaRegion()
          assertThat(red[0].toInt() and 0xFF).isAtLeast(250)
          assertThat(red[1].toInt() and 0xFF).isAtMost(4)
        }
      // Both calls shared the same compiled RuntimeEffect cache entry.
      assertThat(registry.cacheSize).isEqualTo(1)
    }
  }

  @Test
  fun buildShader_bitmapChildUniform_samplesDecodedBitmapPixels() {
    val source =
      """
      uniform shader uTex;
      half4 main(float2 coord) {
        return uTex.eval(coord);
      }
      """
        .trimIndent()
    val blueBitmap =
      DecodedBitmap(width = 4, height = 4, argbPixels = IntArray(16) { 0xFF1020F0.toInt() })
    val shaderData = ShaderData(1, 10, null, null, hashMapOf("uTex" to 42))

    SkikoRuntimeShaderRegistry().use { registry ->
      SkikoCanvasBackend(
          8,
          8,
          shaderResolver = {
            registry.buildShader(shaderData, source) { id -> if (id == 42) blueBitmap else null }
          },
        )
        .use { backend ->
          backend.drawRect(0f, 0f, 8f, 8f, PaintState(shaderId = 1))
          val rgba = backend.readRgbaRegion()
          assertThat(rgba[0].toInt() and 0xFF).isIn(12..20)
          assertThat(rgba[1].toInt() and 0xFF).isIn(28..36)
          assertThat(rgba[2].toInt() and 0xFF).isIn(236..244)
          assertThat(rgba[3].toInt() and 0xFF).isEqualTo(255)
        }
    }
  }

  @Test
  fun buildShader_invalidSyntaxOrUnknownIntrinsic_returnsNullAndNegativeCaches() {
    val badSyntax = ShaderData(1, 10, null, null, null)
    val unknownCall = ShaderData(2, 11, null, null, null)
    val unknownSource =
      """
      half4 main(float2 coord) {
        return half4(unknownAgslIntrinsic(coord), 1.0, 1.0);
      }
      """
        .trimIndent()

    SkikoRuntimeShaderRegistry().use { registry ->
      assertThat(registry.buildShader(badSyntax, "not valid sksl {{{") { null }).isNull()
      assertThat(registry.buildShader(unknownCall, unknownSource) { null }).isNull()
      assertThat(registry.buildShader(badSyntax, "   ") { null }).isNull()
      assertThat(registry.cacheSize).isEqualTo(2)
    }
  }

  @Test
  fun buildShader_missingBitmapOrNonFiniteFloat_returnsNull() {
    val bitmapSource = "uniform shader uTex; half4 main(float2 c) { return uTex.eval(c); }"
    val floatSource = "uniform float uV; half4 main(float2 c) { return half4(uV, 0, 0, 1); }"
    val missingBmp = ShaderData(1, 10, null, null, hashMapOf("uTex" to 99))
    val nanFloat = ShaderData(2, 11, hashMapOf("uV" to floatArrayOf(Float.NaN)), null, null)
    val infFloat =
      ShaderData(3, 11, hashMapOf("uV" to floatArrayOf(Float.POSITIVE_INFINITY)), null, null)

    SkikoRuntimeShaderRegistry().use { registry ->
      assertThat(registry.buildShader(missingBmp, bitmapSource) { null }).isNull()
      assertThat(registry.buildShader(nanFloat, floatSource) { null }).isNull()
      assertThat(registry.buildShader(infFloat, floatSource) { null }).isNull()
    }
  }

  @Test
  fun buildShader_lruEvictionAndClose_disposesEffectsAndRejectsAfterClose() {
    val registry = SkikoRuntimeShaderRegistry(maxCachedEffects = 2)
    val s1 = "half4 main(float2 c) { return half4(1, 0, 0, 1); }"
    val s2 = "half4 main(float2 c) { return half4(0, 1, 0, 1); }"
    val s3 = "half4 main(float2 c) { return half4(0, 0, 1, 1); }"
    val data = ShaderData(1, 10, null, null, null)

    registry.buildShader(data, s1) { null }?.close()
    registry.buildShader(data, s2) { null }?.close()
    registry.buildShader(data, s3) { null }?.close()
    assertThat(registry.cacheSize).isEqualTo(2)

    registry.close()
    registry.close() // idempotent
    assertThat(registry.isClosed).isTrue()
    assertThat(registry.cacheSize).isEqualTo(0)
    assertThat(registry.buildShader(data, s1) { null }).isNull()
  }

  @Test
  fun constructor_nonPositiveCacheCapacity_throwsIllegalArgument() {
    kotlin.test.assertFailsWith<IllegalArgumentException> { SkikoRuntimeShaderRegistry(0) }
    kotlin.test.assertFailsWith<IllegalArgumentException> { SkikoRuntimeShaderRegistry(-4) }
    SkikoRuntimeShaderRegistry(Int.MAX_VALUE).use { assertThat(it.isClosed).isFalse() }
  }

  @Test
  fun buildShader_emptyOversizedOrInvalidUniforms_returnsNull() {
    val floatSource = "uniform float uV; half4 main(float2 c) { return half4(uV, 0, 0, 1); }"
    val intSource = "uniform int uI; half4 main(float2 c) { return half4(float(uI), 0, 0, 1); }"
    val bitmapSource = "uniform shader uTex; half4 main(float2 c) { return uTex.eval(c); }"
    val emptyFloat = ShaderData(1, 10, hashMapOf("uV" to floatArrayOf()), null, null)
    val emptyInt = ShaderData(2, 11, null, hashMapOf("uI" to intArrayOf()), null)
    val tooManyInts = ShaderData(3, 11, null, hashMapOf("uI" to intArrayOf(1, 2, 3, 4, 5)), null)
    val negBitmapId = ShaderData(4, 12, null, null, hashMapOf("uTex" to -1))
    val oversizedSource = "half4 main(float2 c) { return half4(1); } // " + "a".repeat(65 * 1024)

    SkikoRuntimeShaderRegistry().use { registry ->
      assertThat(registry.buildShader(emptyFloat, floatSource) { null }).isNull()
      assertThat(registry.buildShader(emptyInt, intSource) { null }).isNull()
      assertThat(registry.buildShader(tooManyInts, intSource) { null }).isNull()
      assertThat(registry.buildShader(negBitmapId, bitmapSource) { null }).isNull()
      assertThat(
          registry.buildShader(ShaderData(5, 13, null, null, null), oversizedSource) { null },
        )
        .isNull()
    }
  }
}
