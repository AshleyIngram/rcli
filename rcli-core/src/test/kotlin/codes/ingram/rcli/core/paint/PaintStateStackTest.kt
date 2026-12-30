package codes.ingram.rcli.core.paint

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintChanges
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import androidx.compose.remote.core.operations.utilities.ArrayAccess
import androidx.compose.remote.core.operations.utilities.DataMap
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class PaintStateStackTest {
  @Test
  fun apply_paintBundleCoreAttributes_updatesStateIncrementally() {
    val paintContext =
      StubPaintContext(
        texts = mapOf(42 to "JetBrains Mono", 50 to "wght", 51 to "slnt"),
      )
    val stack = PaintStateStack()
    val matrixNanId = Utils.asNan(77)
    val dashEffect = PaintPathEffects.dash(0f, 4f, 2f)

    val bundle1 =
      PaintBundle().apply {
        setColor(0xFF112233.toInt())
        setAlpha(0.75f)
        setStyle(PaintBundle.STYLE_STROKE)
        setStrokeWidth(3.5f)
        setStrokeCap(2)
        setStrokeJoin(1)
        setStrokeMiter(8f)
        setTextSize(24f)
        setShader(19)
        setShaderMatrix(matrixNanId)
        setColorFilter(0x80FF0000.toInt(), PaintBundle.BLEND_MODE_MULTIPLY)
        setBlendMode(PaintBundle.BLEND_MODE_SCREEN)
        setFilterBitmap(true)
        setTextStyle(42, 700, true)
        setFallbackTypeFace(PaintBundle.FONT_TYPE_MONOSPACE, 400, false)
        setTextAxis(intArrayOf(50, 51), floatArrayOf(650f, -10f))
        setTextureShader(9, 1, 2, 1, 4)
        setPathEffect(dashEffect)
      }

    stack.apply(paintContext, bundle1)

    val state1 = stack.current
    assertThat(state1.color).isEqualTo(0xFF112233.toInt())
    assertThat(state1.alpha).isWithin(1e-6f).of(0.75f)
    assertThat(state1.style).isEqualTo(PaintBundle.STYLE_STROKE)
    assertThat(state1.strokeWidth).isWithin(1e-6f).of(3.5f)
    assertThat(state1.strokeCap).isEqualTo(2)
    assertThat(state1.strokeJoin).isEqualTo(1)
    assertThat(state1.strokeMiter).isWithin(1e-6f).of(8f)
    assertThat(state1.textSize).isWithin(1e-6f).of(24f)
    // setTextureShader after setShader(19) replaces the active shader slot.
    assertThat(state1.shaderId).isEqualTo(0)
    assertThat(Utils.isNanId(state1.shaderMatrix)).isTrue()
    assertThat(Utils.idFromNan(state1.shaderMatrix)).isEqualTo(77)
    assertThat(state1.colorFilter)
      .isEqualTo(ColorFilterSpec(0x80FF0000.toInt(), PaintBundle.BLEND_MODE_MULTIPLY))
    assertThat(state1.blendMode).isEqualTo(PaintBundle.BLEND_MODE_SCREEN)
    assertThat(state1.filterBitmap).isTrue()
    assertThat(state1.typeface).isEqualTo(TypefaceSpec.Named("JetBrains Mono", 700, true))
    assertThat(state1.fallbackTypeface)
      .isEqualTo(TypefaceSpec.Generic(PaintBundle.FONT_TYPE_MONOSPACE, 400, false))
    assertThat(state1.fontVariationAxes)
      .containsExactly(FontVariationAxis("wght", 650f), FontVariationAxis("slnt", -10f))
      .inOrder()
    assertThat(state1.textureShader).isEqualTo(TextureShaderSpec(9, 1, 2, 1, 4))
    assertThat(state1.pathEffect).isEqualTo(dashEffect.toList())

    // Second partial bundle updates only color & generic typeface while preserving other fields.
    val bundle2 =
      PaintBundle().apply {
        setColor(0xFF445566.toInt())
        setTextStyle(PaintBundle.FONT_TYPE_SERIF, 500, false)
      }
    stack.apply(paintContext, bundle2)

    assertThat(stack.current.color).isEqualTo(0xFF445566.toInt())
    assertThat(stack.current.typeface)
      .isEqualTo(TypefaceSpec.Generic(PaintBundle.FONT_TYPE_SERIF, 500, false))
    assertThat(stack.current.strokeWidth).isWithin(1e-6f).of(3.5f)
    assertThat(stack.current.alpha).isWithin(1e-6f).of(0.75f)
  }

  @Test
  fun replace_existingPaintState_resetsCurrentWithoutPoppingStack() {
    val paintContext = StubPaintContext()
    val stack = PaintStateStack()

    stack.setColor(0xFFABCDEF.toInt())
    stack.setStrokeWidth(6f)
    val savedSnapshot = stack.current
    stack.savePaint()
    assertThat(stack.depth).isEqualTo(1)

    stack.setAlpha(0.25f)
    stack.setLinearGradient(intArrayOf(1, 2), null, 0f, 0f, 10f, 10f, 0)

    val replacement = PaintBundle().apply { setColor(0xFFFF0000.toInt()) }
    stack.replace(paintContext, replacement)

    assertThat(stack.depth).isEqualTo(1)
    assertThat(stack.current).isEqualTo(PaintState.DEFAULT.copy(color = 0xFFFF0000.toInt()))
    // Negative control: prior non-default fields were cleared by replace().
    assertThat(stack.current.strokeWidth).isEqualTo(PaintState.DEFAULT.strokeWidth)
    assertThat(stack.current.alpha).isEqualTo(PaintState.DEFAULT.alpha)
    assertThat(stack.current.gradient).isNull()

    // Saved snapshot must remain completely intact on stack.
    stack.restorePaint()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(savedSnapshot)
  }

  @Test
  fun saveAndRestore_multiLevelStack_isolatesSnapshotsAndGuardsUnderflow() {
    val stack = PaintStateStack()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(PaintState.DEFAULT)
    assertFailsWith<IllegalStateException> { stack.restorePaint() }

    stack.setColor(0xFF101010.toInt())
    val level0 = stack.current
    stack.savePaint()
    assertThat(stack.depth).isEqualTo(1)

    stack.setColor(0xFF202020.toInt())
    stack.setAntiAlias(false)
    val level1 = stack.current
    stack.savePaint()
    assertThat(stack.depth).isEqualTo(2)

    stack.setColor(0xFF303030.toInt())
    stack.setImageFilterQuality(2)
    assertThat(stack.current.color).isEqualTo(0xFF303030.toInt())

    stack.restorePaint()
    assertThat(stack.depth).isEqualTo(1)
    assertThat(stack.current).isEqualTo(level1)

    stack.restorePaint()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(level0)
    assertFailsWith<IllegalStateException> { stack.restorePaint() }

    // reset() discards nested saves and returns to PaintState.DEFAULT.
    stack.savePaint()
    stack.setAlpha(0.1f)
    stack.savePaint()
    stack.reset()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(PaintState.DEFAULT)
    assertFailsWith<IllegalStateException> { stack.restorePaint() }
  }

  @Test
  fun clear_clearRadientMask_resetsGradientOnly() {
    val stack =
      createFullyPopulatedStack().apply {
        setLinearGradient(intArrayOf(1, 2), floatArrayOf(0f, 1f), 0f, 0f, 20f, 20f, 1)
      }
    val before = stack.current
    assertThat(before.gradient).isNotNull()

    // Negative control: empty mask changes nothing.
    stack.clear(0L)
    assertThat(stack.current).isEqualTo(before)

    stack.clear(PaintChanges.CLEAR_RADIENT.toLong())
    assertThat(stack.current.gradient).isNull()
    assertThat(stack.current).isEqualTo(before.copy(gradient = null))
  }

  @Test
  fun setShaderAndGradient_mutuallyExclusiveSlot_clearsPreviousShaderAndGradient() {
    val stack = PaintStateStack()

    // Linear gradient -> setShader(0) clears gradient (PaintBundle.setShader(0) pattern).
    stack.setLinearGradient(intArrayOf(1, 2), null, 0f, 0f, 10f, 10f, 0)
    assertThat(stack.current.gradient).isNotNull()
    stack.setShader(0)
    assertThat(stack.current.gradient).isNull()
    assertThat(stack.current.shaderId).isEqualTo(0)

    // Sweep gradient -> non-zero runtime shader replaces gradient.
    stack.setSweepGradient(intArrayOf(1, 2), null, 5f, 5f)
    assertThat(stack.current.gradient).isNotNull()
    stack.setShader(7)
    assertThat(stack.current.shaderId).isEqualTo(7)
    assertThat(stack.current.gradient).isNull()

    // Negative control: invalid gradient (empty colors) does not clobber active runtime shader.
    stack.setLinearGradient(intArrayOf(), null, 0f, 0f, 10f, 10f, 0)
    assertThat(stack.current.shaderId).isEqualTo(7)

    // Valid radial gradient replaces runtime shader.
    stack.setRadialGradient(intArrayOf(1, 2), null, 5f, 5f, 10f, 0)
    assertThat(stack.current.gradient).isNotNull()
    assertThat(stack.current.shaderId).isEqualTo(0)

    // Texture shader replaces gradient; 9-arg two-point radial gradient replaces texture shader.
    stack.setTextureShader(3, 1, 1, 1, 2)
    assertThat(stack.current.textureShader).isNotNull()
    assertThat(stack.current.gradient).isNull()
    stack.setRadialGradient(intArrayOf(1, 2), null, 0f, 0f, 1f, 5f, 5f, 10f, 0)
    assertThat(stack.current.gradient).isNotNull()
    assertThat(stack.current.textureShader).isNull()

    // Texture shader -> setShader(0) clears texture shader.
    stack.setTextureShader(3, 1, 1, 1, 2)
    assertThat(stack.current.textureShader).isNotNull()
    stack.setShader(0)
    assertThat(stack.current.textureShader).isNull()

    // CLEAR_SHADER clears an active gradient as well as a non-zero runtime shaderId.
    stack.setLinearGradient(intArrayOf(1, 2), null, 0f, 0f, 10f, 10f, 0)
    stack.clear(PaintChanges.CLEAR_SHADER.toLong())
    assertThat(stack.current.gradient).isNull()

    stack.setShader(12)
    stack.setShaderMatrix(Utils.asNan(5))
    stack.clear(PaintChanges.CLEAR_SHADER.toLong())
    assertThat(stack.current.shaderId).isEqualTo(0)
    assertThat(stack.current.shaderMatrix).isEqualTo(0f)

    // Negative control: CLEAR_RADIENT does not clear an active shaderId or textureShader.
    stack.setShader(12)
    stack.clear(PaintChanges.CLEAR_RADIENT.toLong())
    assertThat(stack.current.shaderId).isEqualTo(12)

    stack.setTextureShader(3, 1, 1, 1, 2)
    stack.clear(PaintChanges.CLEAR_RADIENT.toLong())
    assertThat(stack.current.textureShader).isNotNull()
  }

  @Test
  fun clear_individualAndValidBitsMasks_resetsTargetedFieldsOnly() {
    val paintContext = StubPaintContext()
    val defaults = PaintState.DEFAULT

    fun verifySingleFlag(flag: Long, expectedTransform: (PaintState) -> PaintState) {
      val stack = createFullyPopulatedStack()
      val before = stack.current
      stack.clear(flag)
      assertThat(stack.current).isEqualTo(expectedTransform(before))
    }

    verifySingleFlag(PaintChanges.CLEAR_TEXT_SIZE.toLong()) {
      it.copy(textSize = defaults.textSize)
    }
    verifySingleFlag(PaintChanges.CLEAR_COLOR.toLong()) { it.copy(color = defaults.color) }
    verifySingleFlag(PaintChanges.CLEAR_STROKE_WIDTH.toLong()) {
      it.copy(strokeWidth = defaults.strokeWidth)
    }
    verifySingleFlag(PaintChanges.CLEAR_STROKE_MITER.toLong()) {
      it.copy(strokeMiter = defaults.strokeMiter)
    }
    verifySingleFlag(PaintChanges.CLEAR_CAP.toLong()) { it.copy(strokeCap = defaults.strokeCap) }
    verifySingleFlag(PaintChanges.CLEAR_STYLE.toLong()) { it.copy(style = defaults.style) }
    verifySingleFlag(PaintChanges.CLEAR_SHADER.toLong()) {
      it.copy(
        shaderId = defaults.shaderId,
        shaderMatrix = defaults.shaderMatrix,
        textureShader = defaults.textureShader,
        gradient = defaults.gradient,
      )
    }
    verifySingleFlag(PaintChanges.CLEAR_IMAGE_FILTER_QUALITY.toLong()) {
      it.copy(imageFilterQuality = defaults.imageFilterQuality)
    }
    verifySingleFlag(PaintChanges.CLEAR_ALPHA.toLong()) { it.copy(alpha = defaults.alpha) }
    verifySingleFlag(PaintChanges.CLEAR_COLOR_FILTER.toLong()) {
      it.copy(colorFilter = defaults.colorFilter)
    }
    verifySingleFlag(PaintChanges.CLEAR_TEXT_STYLE.toLong()) {
      it.copy(
        typeface = defaults.typeface,
        fallbackTypeface = defaults.fallbackTypeface,
        fontVariationAxes = defaults.fontVariationAxes,
      )
    }

    // PaintBundle.clearColorFilter() emits 1L << PaintBundle.COLOR_FILTER (8192L).
    val bundleClearStack = createFullyPopulatedStack()
    val beforeBundleClear = bundleClearStack.current
    bundleClearStack.apply(paintContext, PaintBundle().apply { clearColorFilter() })
    assertThat(bundleClearStack.current).isEqualTo(beforeBundleClear.copy(colorFilter = null))

    // VALID_BITS (8191) clears bits 0..12 while preserving bit 15 (CLEAR_TEXT_STYLE).
    val validBitsStack = createFullyPopulatedStack()
    val preservedTypeface = validBitsStack.current.typeface
    val preservedFallback = validBitsStack.current.fallbackTypeface
    val preservedAxes = validBitsStack.current.fontVariationAxes
    validBitsStack.clear(PaintChanges.VALID_BITS.toLong())
    assertThat(validBitsStack.current.color).isEqualTo(defaults.color)
    assertThat(validBitsStack.current.gradient).isNull()
    assertThat(validBitsStack.current.colorFilter).isNull()
    assertThat(validBitsStack.current.shaderId).isEqualTo(defaults.shaderId)
    assertThat(validBitsStack.current.typeface).isEqualTo(preservedTypeface)
    assertThat(validBitsStack.current.fallbackTypeface).isEqualTo(preservedFallback)
    assertThat(validBitsStack.current.fontVariationAxes).isEqualTo(preservedAxes)
  }

  @Test
  fun setGradients_postCallArrayMutation_doesNotMutateCurrentOrSavedState() {
    val paintContext = StubPaintContext()
    val stack = PaintStateStack()

    // Linear gradient defensive copy and -0.0f stop normalization.
    val colors = intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt())
    val stops = floatArrayOf(-0.0f, 1f)
    stack.setLinearGradient(colors, stops, 0f, 0f, 100f, 50f, 1)
    stack.savePaint()
    colors[0] = 0
    stops[0] = 0.5f
    assertThat(stack.current.gradient)
      .isEqualTo(
        GradientSpec.Linear(
          colors = listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()),
          stops = listOf(0f, 1f),
          startX = 0f,
          startY = 0f,
          endX = 100f,
          endY = 50f,
          tileMode = 1,
        ),
      )
    assertThat(stack.current.gradient?.stops?.first()?.toRawBits()).isEqualTo(0)

    // Radial gradient via PaintBundle integration.
    val radialBundle =
      PaintBundle().apply {
        setRadialGradient(
          intArrayOf(0xFF00FF00.toInt(), 0xFF000000.toInt()),
          0,
          floatArrayOf(0f, 1f),
          10f,
          20f,
          30f,
          2,
        )
      }
    stack.apply(paintContext, radialBundle)
    assertThat(stack.current.gradient)
      .isEqualTo(
        GradientSpec.Radial(
          colors = listOf(0xFF00FF00.toInt(), 0xFF000000.toInt()),
          stops = listOf(0f, 1f),
          centerX = 10f,
          centerY = 20f,
          radius = 30f,
          tileMode = 2,
        ),
      )

    // Two-point radial gradient defensive copy.
    val twoPointColors = intArrayOf(1, 2)
    val twoPointStops = floatArrayOf(0.1f, 0.9f)
    stack.setRadialGradient(twoPointColors, twoPointStops, 1f, 2f, 3f, 4f, 5f, 6f, 0)
    twoPointColors[1] = 999
    twoPointStops[1] = 0.2f
    assertThat(stack.current.gradient)
      .isEqualTo(
        GradientSpec.TwoPointRadial(
          colors = listOf(1, 2),
          stops = listOf(0.1f, 0.9f),
          startX = 1f,
          startY = 2f,
          startRadius = 3f,
          endX = 4f,
          endY = 5f,
          endRadius = 6f,
          tileMode = 0,
        ),
      )

    // Sweep gradient with null stops and defensive copy.
    val sweepColors = intArrayOf(10, 20, 30)
    stack.setSweepGradient(sweepColors, null, 50f, 60f)
    sweepColors[0] = -1
    assertThat(stack.current.gradient)
      .isEqualTo(GradientSpec.Sweep(listOf(10, 20, 30), null, 50f, 60f))

    // Restoring saved linear gradient confirms saved state was never mutated.
    stack.restorePaint()
    assertThat(stack.current.gradient).isInstanceOf(GradientSpec.Linear::class.java)
    assertThat(stack.current.gradient?.colors)
      .containsExactly(0xFFFF0000.toInt(), 0xFF0000FF.toInt())
      .inOrder()
  }

  @Test
  fun setPathEffectAndFontAxes_postCallMutationAndEdgeCases_isolatesAndSanitizes() {
    val stack = PaintStateStack()

    // PathEffect defensive copy and null/empty clearing.
    val effect = floatArrayOf(1f, 2f, 3f)
    stack.setPathEffect(effect)
    effect[0] = 99f
    assertThat(stack.current.pathEffect).containsExactly(1f, 2f, 3f).inOrder()
    stack.setPathEffect(floatArrayOf())
    assertThat(stack.current.pathEffect).isNull()
    stack.setPathEffect(floatArrayOf(5f))
    stack.setPathEffect(null)
    assertThat(stack.current.pathEffect).isNull()

    // FontVariationAxes defensive copy, mismatched array lengths, and NaN filtering.
    val tags = arrayOf("wght", "wdth", "extra")
    val values = floatArrayOf(700f, Float.NaN)
    stack.setFontVariationAxes(tags, values)
    tags[0] = "MUTATED"
    values[0] = 1f
    assertThat(stack.current.fontVariationAxes).containsExactly(FontVariationAxis("wght", 700f))

    // Null font variation tag or value array clears axes cleanly without throwing.
    stack.setFontVariationAxes(null, floatArrayOf(400f))
    assertThat(stack.current.fontVariationAxes).isEmpty()
    stack.setFontVariationAxes(arrayOf("wght"), floatArrayOf(600f))
    assertThat(stack.current.fontVariationAxes).containsExactly(FontVariationAxis("wght", 600f))
    stack.setFontVariationAxes(arrayOf("wght"), null)
    assertThat(stack.current.fontVariationAxes).isEmpty()

    // PaintBundle with unresolved text ID passes a null element from Java; must skip safely.
    val unresolvedAxisBundle =
      PaintBundle().apply { setTextAxis(intArrayOf(50, 999), floatArrayOf(500f, 100f)) }
    stack.apply(StubPaintContext(texts = mapOf(50 to "wght")), unresolvedAxisBundle)
    assertThat(stack.current.fontVariationAxes).containsExactly(FontVariationAxis("wght", 500f))
  }

  @Test
  fun setTypeFace_unresolvedFontTextId_preservesExistingTypeface() {
    val paintContext = StubPaintContext(texts = mapOf(42 to "JetBrains Mono"))
    val stack = PaintStateStack()

    // Negative control: unresolved font text ID returns null from getText(999) and must not crash.
    val unresolvedBundle = PaintBundle().apply { setTextStyle(999, 700, true) }
    stack.apply(paintContext, unresolvedBundle)
    assertThat(stack.current.typeface).isEqualTo(TypefaceSpec.DEFAULT)

    // Positive control: resolved font text ID updates typeface cleanly.
    val resolvedBundle = PaintBundle().apply { setTextStyle(42, 600, false) }
    stack.apply(paintContext, resolvedBundle)
    val expectedNamed = TypefaceSpec.Named("JetBrains Mono", 600, false)
    assertThat(stack.current.typeface).isEqualTo(expectedNamed)

    // Negative control: subsequent unresolved font ID or direct null call preserves active
    // typeface.
    stack.apply(paintContext, unresolvedBundle)
    assertThat(stack.current.typeface).isEqualTo(expectedNamed)
    stack.setTypeFace(null, 800, true)
    assertThat(stack.current.typeface).isEqualTo(expectedNamed)
  }

  @Test
  fun setFloatAttributes_nonFiniteAndOutOfRangeInputs_sanitizesDeterministically() {
    val stack = PaintStateStack()

    stack.setAlpha(0.5f)
    stack.setAlpha(Float.NaN)
    stack.setAlpha(Float.POSITIVE_INFINITY)
    stack.setAlpha(Float.NEGATIVE_INFINITY)
    assertThat(stack.current.alpha).isEqualTo(0.5f)
    stack.setAlpha(1.75f)
    assertThat(stack.current.alpha).isEqualTo(1f)
    stack.setAlpha(-0.25f)
    assertThat(stack.current.alpha).isEqualTo(0f)

    stack.setTextSize(18f)
    stack.setTextSize(Float.NaN)
    stack.setTextSize(Float.POSITIVE_INFINITY)
    stack.setTextSize(-4f)
    assertThat(stack.current.textSize).isEqualTo(18f)

    stack.setStrokeWidth(4f)
    stack.setStrokeWidth(Float.NaN)
    stack.setStrokeWidth(-1f)
    assertThat(stack.current.strokeWidth).isEqualTo(4f)

    stack.setStrokeMiter(6f)
    stack.setStrokeMiter(Float.NaN)
    stack.setStrokeMiter(-2f)
    assertThat(stack.current.strokeMiter).isEqualTo(6f)

    // Invalid gradients are ignored without overwriting an existing valid gradient.
    val validLinear = GradientSpec.Linear(listOf(1, 2), listOf(0f, 1f), 0f, 0f, 10f, 10f, 0)
    stack.setLinearGradient(intArrayOf(1, 2), floatArrayOf(0f, 1f), 0f, 0f, 10f, 10f, 0)
    stack.setLinearGradient(intArrayOf(), null, 0f, 0f, 1f, 1f, 0)
    stack.setLinearGradient(intArrayOf(1, 2), floatArrayOf(0f), 0f, 0f, 1f, 1f, 0)
    stack.setLinearGradient(intArrayOf(1, 2), floatArrayOf(0f, Float.NaN), 0f, 0f, 1f, 1f, 0)
    stack.setLinearGradient(intArrayOf(1, 2), null, Float.NaN, 0f, 1f, 1f, 0)
    stack.setRadialGradient(intArrayOf(1, 2), null, 0f, 0f, -5f, 0)
    stack.setRadialGradient(intArrayOf(1, 2), null, 0f, 0f, 1f, 2f, 3f, -1f, 0)
    stack.setSweepGradient(intArrayOf(1, 2), null, Float.POSITIVE_INFINITY, 0f)
    assertThat(stack.current.gradient).isEqualTo(validLinear)
  }

  @Test
  fun paintStateAndSpecs_invalidDirectConstruction_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { PaintState(alpha = -0.1f) }
    assertFailsWith<IllegalArgumentException> { PaintState(alpha = 1.1f) }
    assertFailsWith<IllegalArgumentException> { PaintState(alpha = Float.NaN) }
    assertFailsWith<IllegalArgumentException> { PaintState(strokeWidth = -1f) }
    assertFailsWith<IllegalArgumentException> { PaintState(strokeMiter = Float.POSITIVE_INFINITY) }
    assertFailsWith<IllegalArgumentException> { PaintState(textSize = Float.NaN) }

    assertFailsWith<IllegalArgumentException> {
      GradientSpec.Linear(emptyList(), null, 0f, 0f, 1f, 1f, 0)
    }
    assertFailsWith<IllegalArgumentException> {
      GradientSpec.Linear(listOf(1, 2), listOf(0f), 0f, 0f, 1f, 1f, 0)
    }
    assertFailsWith<IllegalArgumentException> {
      GradientSpec.Linear(listOf(1, 2), listOf(0f, Float.NaN), 0f, 0f, 1f, 1f, 0)
    }
    assertFailsWith<IllegalArgumentException> {
      GradientSpec.Radial(listOf(1, 2), null, 0f, 0f, -1f, 0)
    }
    assertFailsWith<IllegalArgumentException> {
      GradientSpec.TwoPointRadial(listOf(1, 2), null, 0f, 0f, -1f, 1f, 1f, 2f, 0)
    }
    assertFailsWith<IllegalArgumentException> {
      GradientSpec.Sweep(listOf(1, 2), null, Float.NaN, 0f)
    }
    assertFailsWith<IllegalArgumentException> { FontVariationAxis("wght", Float.NaN) }
  }

  private fun createFullyPopulatedStack(): PaintStateStack =
    PaintStateStack().apply {
      setColor(0xFF123456.toInt())
      setAlpha(0.4f)
      setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
      setStrokeWidth(5f)
      setStrokeCap(1)
      setStrokeJoin(2)
      setStrokeMiter(10f)
      setTextSize(32f)
      setTypeFace("Fira Code", 600, true)
      setFallbackTypeFace(PaintBundle.FONT_TYPE_SANS_SERIF, 400, false)
      setFontVariationAxes(arrayOf("wght"), floatArrayOf(600f))
      setShaderMatrix(Utils.asNan(5))
      setTextureShader(3, 1, 1, 1, 2)
      setColorFilter(0xFF00FF00.toInt(), PaintBundle.BLEND_MODE_SRC_IN)
      setBlendMode(PaintBundle.BLEND_MODE_OVERLAY)
      setAntiAlias(false)
      setFilterBitmap(true)
      setImageFilterQuality(3)
      setPathEffect(floatArrayOf(1f, 2f))
    }
}

@Suppress("TooManyFunctions") // Minimal test stub of upstream 42-method RemoteContext
private class StubRemoteContext : RemoteContext() {
  override fun loadPathData(instanceId: Int, winding: Int, floatPath: FloatArray) = Unit

  override fun getPathData(instanceId: Int): FloatArray? = null

  override fun loadVariableName(varName: String, varId: Int, varType: Int) = Unit

  override fun loadColor(id: Int, color: Int) = Unit

  override fun setNamedColorOverride(colorName: String, color: Int) = Unit

  override fun setNamedStringOverride(stringName: String, value: String) = Unit

  override fun clearNamedStringOverride(stringName: String) = Unit

  override fun setNamedBooleanOverride(booleanName: String, value: Boolean) = Unit

  override fun clearNamedBooleanOverride(booleanName: String) = Unit

  override fun setNamedIntegerOverride(integerName: String, value: Int) = Unit

  override fun clearNamedIntegerOverride(integerName: String) = Unit

  override fun setNamedFloatOverride(floatName: String, value: Float) = Unit

  override fun clearNamedFloatOverride(floatName: String) = Unit

  override fun setNamedLong(name: String, value: Long) = Unit

  override fun setNamedDataOverride(dataName: String, value: Any) = Unit

  override fun clearNamedDataOverride(dataName: String) = Unit

  override fun addCollection(id: Int, collection: ArrayAccess) = Unit

  override fun putDataMap(id: Int, map: DataMap) = Unit

  override fun getDataMap(id: Int): DataMap? = null

  override fun runAction(id: Int, metadata: String) = Unit

  override fun runNamedAction(id: Int, value: Any?) = Unit

  override fun putObject(id: Int, value: Any) = Unit

  override fun getObject(id: Int): Any? = null

  override fun hapticEffect(type: Int) = Unit

  override fun loadBitmap(
    imageId: Int,
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    bitmap: ByteArray,
  ) = Unit

  override fun loadText(id: Int, text: String) = Unit

  override fun getText(id: Int): String? = null

  override fun loadFloat(id: Int, value: Float) = Unit

  override fun overrideFloat(id: Int, value: Float) = Unit

  override fun loadInteger(id: Int, value: Int) = Unit

  override fun overrideInteger(id: Int, value: Int) = Unit

  override fun overrideText(id: Int, valueId: Int) = Unit

  override fun loadAnimatedFloat(id: Int, animatedFloat: FloatExpression) = Unit

  override fun loadShader(id: Int, value: ShaderData) = Unit

  override fun getFloat(id: Int): Float = 0f

  override fun getInteger(id: Int): Int = 0

  override fun getLong(id: Int): Long = 0L

  override fun getColor(id: Int): Int = 0

  override fun listensTo(id: Int, variableSupport: VariableSupport) = Unit

  override fun updateOps(): Int = 0

  override fun getShader(id: Int): ShaderData? = null

  override fun addClickArea(
    id: Int,
    contentDescriptionId: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    metadataId: Int,
  ) = Unit
}

@Suppress("TooManyFunctions", "LongParameterList") // Minimal test stub of upstream PaintContext
private class StubPaintContext(
  private val texts: Map<Int, String> = emptyMap(),
) : PaintContext(StubRemoteContext()) {
  override fun getText(textId: Int): String? = texts[textId]

  override fun drawBitmap(
    id: Int,
    srcLeft: Int,
    srcTop: Int,
    srcRight: Int,
    srcBottom: Int,
    dstLeft: Int,
    dstTop: Int,
    dstRight: Int,
    dstBottom: Int,
    cdId: Int,
  ) = Unit

  override fun scale(scaleX: Float, scaleY: Float) = Unit

  override fun translate(translateX: Float, translateY: Float) = Unit

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) = Unit

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) = Unit

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawPath(id: Int, start: Float, end: Float) = Unit

  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun savePaint() = Unit

  override fun restorePaint() = Unit

  override fun replacePaint(paint: PaintBundle) = Unit

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) = Unit

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) = Unit

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) = Unit

  override fun layoutComplexText(
    textId: Int,
    start: Int,
    end: Int,
    alignment: Int,
    overflow: Int,
    maxLines: Int,
    maxWidth: Float,
    maxHeight: Float,
    letterSpacing: Float,
    lineHeightAdd: Float,
    lineHeightMultiplier: Float,
    lineBreakStrategy: Int,
    hyphenationFrequency: Int,
    justificationMode: Int,
    underline: Boolean,
    strikethrough: Boolean,
    flags: Int,
  ): RcPlatformServices.ComputedTextLayout? = null

  override fun drawTextRun(
    textId: Int,
    start: Int,
    end: Int,
    contextStart: Int,
    contextEnd: Int,
    x: Float,
    y: Float,
    rtl: Boolean,
  ) = Unit

  override fun drawComplexText(textLayout: RcPlatformServices.ComputedTextLayout?) = Unit

  override fun drawTweenPath(
    path1Id: Int,
    path2Id: Int,
    tween: Float,
    start: Float,
    end: Float,
  ) = Unit

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) = Unit

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) = Unit

  override fun applyPaint(mPaintData: PaintBundle) = Unit

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) = Unit

  override fun matrixTranslate(translateX: Float, translateY: Float) = Unit

  override fun matrixSkew(skewX: Float, skewY: Float) = Unit

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) = Unit

  override fun matrixSave() = Unit

  override fun matrixRestore() = Unit

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = Unit

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun reset() = Unit

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit
}
