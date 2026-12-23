package codes.ingram.rcli.core.paint

import androidx.compose.remote.core.operations.paint.PaintBundle

/**
 * Immutable gradient shader specification captured from `PaintChanges` gradient callbacks.
 *
 * Color and stop lists are read-only snapshots decoupled from caller arrays.
 */
public sealed interface GradientSpec {
  /** ARGB color stops in declaration order. Always non-empty. */
  public val colors: List<Int>

  /** Optional normalized stop positions matching [colors] in length, or `null` for even stops. */
  public val stops: List<Float>?

  /** Linear gradient between `([startX], [startY])` and `([endX], [endY])`. */
  public data class Linear(
    override val colors: List<Int>,
    override val stops: List<Float>?,
    public val startX: Float,
    public val startY: Float,
    public val endX: Float,
    public val endY: Float,
    public val tileMode: Int,
  ) : GradientSpec {
    init {
      validateGradientStops(colors, stops)
      require(startX.isFinite() && startY.isFinite() && endX.isFinite() && endY.isFinite()) {
        "Linear gradient coordinates must be finite"
      }
    }
  }

  /** Single-center radial gradient centered at `([centerX], [centerY])` with [radius]. */
  public data class Radial(
    override val colors: List<Int>,
    override val stops: List<Float>?,
    public val centerX: Float,
    public val centerY: Float,
    public val radius: Float,
    public val tileMode: Int,
  ) : GradientSpec {
    init {
      validateGradientStops(colors, stops)
      require(centerX.isFinite() && centerY.isFinite() && radius.isFinite() && radius >= 0f) {
        "Radial gradient center must be finite and radius must be finite and >= 0"
      }
    }
  }

  /**
   * Two-point conical radial gradient from `(startX, startY, startRadius)` to `(endX, endY,
   * endRadius)`.
   */
  @Suppress("LongParameterList") // Matches upstream 9-argument PaintChanges.setRadialGradient
  public data class TwoPointRadial(
    override val colors: List<Int>,
    override val stops: List<Float>?,
    public val startX: Float,
    public val startY: Float,
    public val startRadius: Float,
    public val endX: Float,
    public val endY: Float,
    public val endRadius: Float,
    public val tileMode: Int,
  ) : GradientSpec {
    init {
      validateGradientStops(colors, stops)
      require(
        startX.isFinite() &&
          startY.isFinite() &&
          startRadius.isFinite() &&
          startRadius >= 0f &&
          endX.isFinite() &&
          endY.isFinite() &&
          endRadius.isFinite() &&
          endRadius >= 0f,
      ) {
        "TwoPointRadial gradient coordinates must be finite and radii must be >= 0"
      }
    }
  }

  /** Sweep (angular) gradient centered at `([centerX], [centerY])`. */
  public data class Sweep(
    override val colors: List<Int>,
    override val stops: List<Float>?,
    public val centerX: Float,
    public val centerY: Float,
  ) : GradientSpec {
    init {
      validateGradientStops(colors, stops)
      require(centerX.isFinite() && centerY.isFinite()) {
        "Sweep gradient center coordinates must be finite"
      }
    }
  }
}

/** Immutable blend-mode color filter specification (`color` blended using `mode`). */
public data class ColorFilterSpec(public val color: Int, public val mode: Int)

/**
 * Immutable typeface selection supporting both generic RemoteCompose family IDs and named fonts.
 */
public sealed interface TypefaceSpec {
  /** Font weight (typically `1..1000`, where `400` is regular and `700` is bold). */
  public val weight: Int

  /** Whether italic styling is requested. */
  public val italic: Boolean

  /** Generic font family identified by `PaintBundle.FONT_TYPE_*` or a custom font resource ID. */
  public data class Generic(
    public val family: Int,
    override val weight: Int,
    override val italic: Boolean,
  ) : TypefaceSpec

  /** Named font family resolved from a text string in the RemoteCompose document. */
  public data class Named(
    public val familyName: String,
    override val weight: Int,
    override val italic: Boolean,
  ) : TypefaceSpec

  public companion object {
    /** Default regular font weight (`400`). */
    public const val DEFAULT_WEIGHT: Int = 400

    /** Default generic typeface (`FONT_TYPE_DEFAULT`, regular weight, non-italic). */
    public val DEFAULT: Generic =
      Generic(family = PaintBundle.FONT_TYPE_DEFAULT, weight = DEFAULT_WEIGHT, italic = false)
  }
}

/** Immutable texture/bitmap shader specification from `PaintChanges.setTextureShader`. */
public data class TextureShaderSpec(
  public val bitmapId: Int,
  public val tileX: Short,
  public val tileY: Short,
  public val filterMode: Short,
  public val maxAnisotropy: Short,
)

/** Single OpenType font variation axis setting (e.g., `"wght" = 700f`). */
public data class FontVariationAxis(public val tag: String, public val value: Float) {
  init {
    require(value.isFinite()) { "FontVariationAxis value must be finite, was $value" }
  }
}

/**
 * Immutable snapshot of RemoteCompose paint attributes tracked by [PaintStateStack].
 *
 * Numeric attributes enforce finite, non-negative bounds ([alpha] in `0f..1f`; [strokeWidth],
 * [strokeMiter], and [textSize] >= `0f`). Note that [shaderMatrix] and [pathEffect] may carry
 * NaN-encoded RemoteCompose variable IDs (`Utils.asNan(id)`): raw NaN bit payloads are preserved
 * verbatim (extractable via `Utils.idFromNan`), whereas Kotlin `data class` `Float` equality
 * canonicalizes distinct NaN payloads.
 */
@Suppress("LongParameterList") // Full immutable snapshot of RemoteCompose PaintChanges state
public data class PaintState(
  public val color: Int = DEFAULT_COLOR,
  public val alpha: Float = 1f,
  public val style: Int = PaintBundle.STYLE_FILL,
  public val strokeWidth: Float = 0f,
  public val strokeCap: Int = 0,
  public val strokeJoin: Int = 0,
  public val strokeMiter: Float = DEFAULT_STROKE_MITER,
  public val textSize: Float = DEFAULT_TEXT_SIZE,
  public val typeface: TypefaceSpec = TypefaceSpec.DEFAULT,
  public val fallbackTypeface: TypefaceSpec.Generic? = null,
  public val gradient: GradientSpec? = null,
  public val shaderId: Int = 0,
  /**
   * Shader matrix float or NaN-encoded matrix variable ID. Raw NaN bit payloads are preserved
   * (`Utils.idFromNan`), while Kotlin `data class` `Float` equality canonicalizes NaN payloads.
   */
  public val shaderMatrix: Float = 0f,
  public val colorFilter: ColorFilterSpec? = null,
  public val blendMode: Int = PaintBundle.BLEND_MODE_SRC_OVER,
  public val antiAlias: Boolean = true,
  public val filterBitmap: Boolean = false,
  public val imageFilterQuality: Int = 0,
  public val fontVariationAxes: List<FontVariationAxis> = emptyList(),
  public val textureShader: TextureShaderSpec? = null,
  /**
   * Encoded path effect floats from `PaintPathEffects`. Raw NaN bit payloads are preserved
   * (`Utils.idFromNan`), while Kotlin `data class` `Float` equality canonicalizes NaN payloads.
   */
  public val pathEffect: List<Float>? = null,
) {
  init {
    require(alpha.isFinite() && alpha in 0f..1f) { "alpha must be finite in 0..1, was $alpha" }
    require(strokeWidth.isFinite() && strokeWidth >= 0f) {
      "strokeWidth must be finite and >= 0, was $strokeWidth"
    }
    require(strokeMiter.isFinite() && strokeMiter >= 0f) {
      "strokeMiter must be finite and >= 0, was $strokeMiter"
    }
    require(textSize.isFinite() && textSize >= 0f) {
      "textSize must be finite and >= 0, was $textSize"
    }
  }

  public companion object {
    /** Default opaque black ARGB color (`0xFF000000`). */
    public const val DEFAULT_COLOR: Int = 0xFF000000.toInt()

    /** Default stroke miter limit (`4f`). */
    public const val DEFAULT_STROKE_MITER: Float = 4f

    /** Default text size in pixels (`16f`). */
    public const val DEFAULT_TEXT_SIZE: Float = 16f

    /** Default initial paint state. */
    public val DEFAULT: PaintState = PaintState()
  }
}

private fun validateGradientStops(colors: List<Int>, stops: List<Float>?) {
  require(colors.isNotEmpty()) { "Gradient colors must not be empty" }
  if (stops != null) {
    require(stops.size == colors.size) {
      "Gradient stops size (${stops.size}) must match colors size (${colors.size})"
    }
    require(stops.all { it.isFinite() }) { "Gradient stops must all be finite" }
  }
}
