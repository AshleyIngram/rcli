package codes.ingram.rcli.core.paint

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintChanges

/**
 * Stateful `PaintChangeAdapter` maintaining an immutable [PaintState] snapshot and a save/restore
 * stack for RemoteCompose `PaintContext` implementations.
 *
 * Non-finite and out-of-range float inputs are sanitized deterministically so malformed `.rc`
 * streams cannot corrupt paint state:
 * - [setAlpha]: finite values are clamped to `0f..1f`; non-finite values (`NaN`, `±Infinity`) are
 *   ignored.
 * - [setTextSize], [setStrokeWidth], [setStrokeMiter]: finite non-negative values update the field;
 *   negative or non-finite values are ignored.
 * - [setTypeFace]: unresolved named font IDs (`fontType == null`) are safely ignored without
 *   overwriting [current]'s `typeface`.
 * - [setShaderMatrix]: stored verbatim because RemoteCompose encodes matrix IDs as `NaN` payloads.
 * - Gradient setters: empty color arrays, mismatched/non-finite stops, or non-finite/negative
 *   geometry arguments are ignored; `-0.0f` values in coordinates and stops are normalized.
 * - Shader slot: [PaintState.shaderId], [PaintState.gradient], and [PaintState.textureShader] share
 *   a single mutually exclusive shader slot (matching Skia/Android `Paint.setShader`);
 *   `setShader(0)` and `clear(CLEAR_SHADER)` clear all three.
 *
 * All array inputs are defensively copied into immutable lists so subsequent caller mutations never
 * affect [current] or saved stack entries.
 */
@Suppress("TooManyFunctions") // Subclass of upstream 26-method PaintChangeAdapter / PaintChanges
public class PaintStateStack : NullSafePaintChangeAdapter() {
  private val saved: ArrayDeque<PaintState> = ArrayDeque()

  /** Active immutable paint state at the top of the stack. */
  public var current: PaintState = PaintState.DEFAULT
    private set

  /** Current save depth (`0` at the root level). */
  public val depth: Int
    get() = saved.size

  /** Applies incremental mutations from [bundle] onto [current]. */
  public fun apply(paintContext: PaintContext, bundle: PaintBundle) {
    bundle.applyPaintChange(paintContext, this)
  }

  /**
   * Resets [current] to [PaintState.DEFAULT] without modifying saved stack entries, then applies
   * [bundle].
   */
  public fun replace(paintContext: PaintContext, bundle: PaintBundle) {
    current = PaintState.DEFAULT
    bundle.applyPaintChange(paintContext, this)
  }

  /** Pushes an immutable snapshot of [current] onto the stack. */
  public fun savePaint() {
    saved.addLast(current)
  }

  /**
   * Restores the most recently saved paint state. Throws [IllegalStateException] if [depth] is `0`.
   */
  public fun restorePaint() {
    check(saved.isNotEmpty()) { "Cannot restore PaintStateStack when depth is 0" }
    current = saved.removeLast()
  }

  /** Clears all saved states and resets [current] to [PaintState.DEFAULT]. */
  public fun reset() {
    saved.clear()
    current = PaintState.DEFAULT
  }

  override fun setTextSize(size: Float) {
    if (size.isFinite() && size >= 0f) {
      current = current.copy(textSize = normalizeZero(size))
    }
  }

  override fun setStrokeWidth(width: Float) {
    if (width.isFinite() && width >= 0f) {
      current = current.copy(strokeWidth = normalizeZero(width))
    }
  }

  override fun setColor(color: Int) {
    current = current.copy(color = color)
  }

  override fun setStrokeCap(cap: Int) {
    current = current.copy(strokeCap = cap)
  }

  override fun setStyle(style: Int) {
    current = current.copy(style = style)
  }

  override fun setShader(shader: Int) {
    current = current.copy(shaderId = shader, gradient = null, textureShader = null)
  }

  override fun setImageFilterQuality(quality: Int) {
    current = current.copy(imageFilterQuality = quality)
  }

  override fun setAlpha(a: Float) {
    if (a.isFinite()) {
      current = current.copy(alpha = normalizeZero(a.coerceIn(0f, 1f)))
    }
  }

  override fun setStrokeMiter(miter: Float) {
    if (miter.isFinite() && miter >= 0f) {
      current = current.copy(strokeMiter = normalizeZero(miter))
    }
  }

  override fun setStrokeJoin(join: Int) {
    current = current.copy(strokeJoin = join)
  }

  override fun setFilterBitmap(filter: Boolean) {
    current = current.copy(filterBitmap = filter)
  }

  override fun setBlendMode(mode: Int) {
    current = current.copy(blendMode = mode)
  }

  override fun setAntiAlias(aa: Boolean) {
    current = current.copy(antiAlias = aa)
  }

  override fun clear(mask: Long) {
    if (mask == 0L) return
    val d = PaintState.DEFAULT
    val c = current
    val shaderFlag = PaintChanges.CLEAR_SHADER.toLong()
    val gradientClearMask = PaintChanges.CLEAR_RADIENT.toLong() or shaderFlag
    val textStyleFlag = PaintChanges.CLEAR_TEXT_STYLE.toLong()
    current =
      c.copy(
        textSize = pick(mask, PaintChanges.CLEAR_TEXT_SIZE.toLong(), d.textSize, c.textSize),
        color = pick(mask, PaintChanges.CLEAR_COLOR.toLong(), d.color, c.color),
        strokeWidth =
          pick(mask, PaintChanges.CLEAR_STROKE_WIDTH.toLong(), d.strokeWidth, c.strokeWidth),
        strokeMiter =
          pick(mask, PaintChanges.CLEAR_STROKE_MITER.toLong(), d.strokeMiter, c.strokeMiter),
        strokeCap = pick(mask, PaintChanges.CLEAR_CAP.toLong(), d.strokeCap, c.strokeCap),
        style = pick(mask, PaintChanges.CLEAR_STYLE.toLong(), d.style, c.style),
        shaderId = pick(mask, shaderFlag, d.shaderId, c.shaderId),
        shaderMatrix = pick(mask, shaderFlag, d.shaderMatrix, c.shaderMatrix),
        textureShader = pick(mask, shaderFlag, d.textureShader, c.textureShader),
        imageFilterQuality =
          pick(
            mask,
            PaintChanges.CLEAR_IMAGE_FILTER_QUALITY.toLong(),
            d.imageFilterQuality,
            c.imageFilterQuality,
          ),
        gradient = pick(mask, gradientClearMask, d.gradient, c.gradient),
        alpha = pick(mask, PaintChanges.CLEAR_ALPHA.toLong(), d.alpha, c.alpha),
        colorFilter = pick(mask, CLEAR_COLOR_FILTER_MASK, d.colorFilter, c.colorFilter),
        typeface = pick(mask, textStyleFlag, d.typeface, c.typeface),
        fallbackTypeface = pick(mask, textStyleFlag, d.fallbackTypeface, c.fallbackTypeface),
        fontVariationAxes = pick(mask, textStyleFlag, d.fontVariationAxes, c.fontVariationAxes),
      )
  }

  override fun setLinearGradient(
    colorsArray: IntArray,
    stopsArray: FloatArray?,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    tileMode: Int,
  ) {
    if (!isValidGradientStops(colorsArray, stopsArray)) return
    if (!allFinite(startX, startY, endX, endY)) return
    current =
      current.copy(
        gradient =
          GradientSpec.Linear(
            colors = colorsArray.toList(),
            stops = stopsArray?.map(::normalizeZero),
            startX = normalizeZero(startX),
            startY = normalizeZero(startY),
            endX = normalizeZero(endX),
            endY = normalizeZero(endY),
            tileMode = tileMode,
          ),
        shaderId = 0,
        textureShader = null,
      )
  }

  override fun setRadialGradient(
    colorsArray: IntArray,
    stopsArray: FloatArray?,
    centerX: Float,
    centerY: Float,
    radius: Float,
    tileMode: Int,
  ) {
    if (!isValidGradientStops(colorsArray, stopsArray)) return
    if (!allFinite(centerX, centerY) || !isValidRadius(radius)) return
    current =
      current.copy(
        gradient =
          GradientSpec.Radial(
            colors = colorsArray.toList(),
            stops = stopsArray?.map(::normalizeZero),
            centerX = normalizeZero(centerX),
            centerY = normalizeZero(centerY),
            radius = normalizeZero(radius),
            tileMode = tileMode,
          ),
        shaderId = 0,
        textureShader = null,
      )
  }

  @Suppress("LongParameterList") // Direct override of upstream 9-arg PaintChanges.setRadialGradient
  override fun setRadialGradient(
    colorsArray: IntArray,
    stopsArray: FloatArray?,
    startX: Float,
    startY: Float,
    startRadius: Float,
    endX: Float,
    endY: Float,
    endRadius: Float,
    tileMode: Int,
  ) {
    if (!isValidGradientStops(colorsArray, stopsArray)) return
    if (!allFinite(startX, startY, endX, endY)) return
    if (!isValidRadius(startRadius) || !isValidRadius(endRadius)) return
    current =
      current.copy(
        gradient =
          GradientSpec.TwoPointRadial(
            colors = colorsArray.toList(),
            stops = stopsArray?.map(::normalizeZero),
            startX = normalizeZero(startX),
            startY = normalizeZero(startY),
            startRadius = normalizeZero(startRadius),
            endX = normalizeZero(endX),
            endY = normalizeZero(endY),
            endRadius = normalizeZero(endRadius),
            tileMode = tileMode,
          ),
        shaderId = 0,
        textureShader = null,
      )
  }

  override fun setSweepGradient(
    colorsArray: IntArray,
    stopsArray: FloatArray?,
    centerX: Float,
    centerY: Float,
  ) {
    if (
      !isValidGradientStops(colorsArray, stopsArray) || !centerX.isFinite() || !centerY.isFinite()
    ) {
      return
    }
    current =
      current.copy(
        gradient =
          GradientSpec.Sweep(
            colors = colorsArray.toList(),
            stops = stopsArray?.map(::normalizeZero),
            centerX = normalizeZero(centerX),
            centerY = normalizeZero(centerY),
          ),
        shaderId = 0,
        textureShader = null,
      )
  }

  override fun setColorFilter(color: Int, mode: Int) {
    current = current.copy(colorFilter = ColorFilterSpec(color = color, mode = mode))
  }

  override fun setTypeFace(fontType: Int, weight: Int, italic: Boolean) {
    current =
      current.copy(
        typeface = TypefaceSpec.Generic(family = fontType, weight = weight, italic = italic),
      )
  }

  override fun onSetTypeFace(fontType: String?, weight: Int, italic: Boolean) {
    if (fontType == null) return
    current =
      current.copy(
        typeface = TypefaceSpec.Named(familyName = fontType, weight = weight, italic = italic),
      )
  }

  override fun setFallbackTypeFace(fontType: Int, weight: Int, italic: Boolean) {
    current =
      current.copy(
        fallbackTypeface =
          TypefaceSpec.Generic(family = fontType, weight = weight, italic = italic),
      )
  }

  override fun setShaderMatrix(matrixId: Float) {
    current = current.copy(shaderMatrix = matrixId)
  }

  override fun onSetFontVariationAxes(tags: Array<out String?>?, values: FloatArray?) {
    if (tags == null || values == null) {
      current = current.copy(fontVariationAxes = emptyList())
      return
    }
    val count = minOf(tags.size, values.size)
    val axes = ArrayList<FontVariationAxis>(count)
    for (i in 0 until count) {
      val tag = tags[i] ?: continue
      val value = values[i]
      if (value.isFinite()) {
        axes.add(FontVariationAxis(tag = tag, value = normalizeZero(value)))
      }
    }
    current = current.copy(fontVariationAxes = axes)
  }

  override fun setTextureShader(
    bitmapId: Int,
    tileX: Short,
    tileY: Short,
    filterMode: Short,
    maxAnisotropy: Short,
  ) {
    current =
      current.copy(
        textureShader =
          TextureShaderSpec(
            bitmapId = bitmapId,
            tileX = tileX,
            tileY = tileY,
            filterMode = filterMode,
            maxAnisotropy = maxAnisotropy,
          ),
        shaderId = 0,
        gradient = null,
      )
  }

  override fun setPathEffect(pathEffect: FloatArray?) {
    val copied = if (pathEffect == null || pathEffect.isEmpty()) null else pathEffect.toList()
    current = current.copy(pathEffect = copied)
  }

  private companion object {
    /**
     * Covers both [PaintChanges.CLEAR_COLOR_FILTER] (`4096`) and the `1L << 13` (`8192`) bit
     * emitted by `PaintBundle.clearColorFilter()` via `PaintBundle.applyPaintChange`.
     */
    private const val CLEAR_COLOR_FILTER_MASK: Long =
      PaintChanges.CLEAR_COLOR_FILTER.toLong() or (1L shl PaintBundle.COLOR_FILTER)

    private fun <T> pick(mask: Long, flag: Long, cleared: T, existing: T): T =
      if ((mask and flag) != 0L) cleared else existing

    private fun isValidRadius(radius: Float): Boolean = radius.isFinite() && radius >= 0f

    private fun allFinite(vararg values: Float): Boolean {
      for (value in values) {
        if (!value.isFinite()) return false
      }
      return true
    }

    private fun isValidGradientStops(colors: IntArray, stops: FloatArray?): Boolean {
      if (colors.isEmpty()) return false
      if (stops != null) {
        if (stops.size != colors.size) return false
        for (stop in stops) {
          if (!stop.isFinite()) return false
        }
      }
      return true
    }
  }
}
