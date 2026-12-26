package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.paint.PaintPathEffects
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TypefaceSpec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Gradient
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PaintStrokeCap
import org.jetbrains.skia.PaintStrokeJoin
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathEffect
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface

internal const val MAX_BLUR_SIGMA: Float = 256f
private const val MAX_DASH_INTERVALS: Int = 1_000
private const val MAX_PATH_EFFECT_DEPTH: Int = 8
private const val FULL_WHITE_ARGB: Int = 0xFFFFFFFF.toInt()
private const val RGB_MASK: Int = 0x00FFFFFF

internal fun Matrix2D.toMatrix33(): Matrix33 = Matrix33(m00, m01, m02, m10, m11, m12, 0f, 0f, 1f)

/**
 * Replaces lone or reversed UTF-16 surrogates with `U+FFFD` to prevent FreeType native crashes
 * while preserving valid surrogate pairs on a zero-allocation fast path.
 */
internal fun sanitizeUtf16(text: String): String {
  val firstInvalid = findFirstUnpairedSurrogate(text)
  if (firstInvalid < 0) return text
  val out = StringBuilder(text.length)
  out.append(text, 0, firstInvalid)
  var i = firstInvalid
  while (i < text.length) {
    val ch = text[i]
    if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
      out.append(ch)
      out.append(text[i + 1])
      i += 2
    } else {
      out.append(if (ch.isSurrogate()) '\uFFFD' else ch)
      i++
    }
  }
  return out.toString()
}

private fun findFirstUnpairedSurrogate(text: String): Int {
  var i = 0
  var invalidIndex = -1
  while (i < text.length && invalidIndex < 0) {
    val ch = text[i]
    if (ch.isHighSurrogate()) {
      if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
        i += 2
      } else {
        invalidIndex = i
      }
    } else if (ch.isLowSurrogate()) {
      invalidIndex = i
    } else {
      i++
    }
  }
  return invalidIndex
}

internal fun decodedBitmapToImage(decoded: DecodedBitmap): Image? {
  val w = decoded.width
  val h = decoded.height
  val pixelCount = w.toLong() * h.toLong()
  val validDims =
    w in 1..SkikoCanvasBackend.MAX_SURFACE_DIMENSION &&
      h in 1..SkikoCanvasBackend.MAX_SURFACE_DIMENSION &&
      pixelCount <= SkikoCanvasBackend.MAX_SURFACE_PIXELS
  if (!validDims) return null
  val argb = decoded.copyArgbPixels()
  if (argb.size.toLong() != pixelCount) return null
  val rgba = ByteArray(argb.size * 4)
  for (idx in argb.indices) {
    val p = argb[idx]
    val off = idx * 4
    rgba[off] = ((p ushr 16) and 0xFF).toByte()
    rgba[off + 1] = ((p ushr 8) and 0xFF).toByte()
    rgba[off + 2] = (p and 0xFF).toByte()
    rgba[off + 3] = ((p ushr 24) and 0xFF).toByte()
  }
  return Image.makeRaster(
    ImageInfo(w, h, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL),
    rgba,
    w * 4,
  )
}

internal fun withSkiaPaint(
  paintState: PaintState,
  bitmapResolver: (Int) -> DecodedBitmap?,
  pathResolver: (Int) -> Path?,
  shaderMatrix: Matrix2D? = null,
  overrideShader: Shader? = null,
  block: (Paint) -> Unit,
) {
  val localMatrix = shaderMatrix?.toMatrix33()
  val ownedShader =
    if (overrideShader != null) {
      null
    } else {
      paintState.gradient?.let { buildGradientShader(it, localMatrix) }
        ?: paintState.textureShader?.let { spec ->
          val decoded = bitmapResolver(spec.bitmapId) ?: return@let null
          val sampling =
            if (spec.filterMode.toInt() != 0) SamplingMode.LINEAR else SamplingMode.DEFAULT
          decodedBitmapToImage(decoded)?.use { image ->
            image.makeShader(
              mapTileMode(spec.tileX.toInt()),
              mapTileMode(spec.tileY.toInt()),
              sampling,
              localMatrix,
            )
          }
        }
    }
  val activeShader = overrideShader ?: ownedShader
  val colorFilter =
    paintState.colorFilter?.let { ColorFilter.makeBlend(it.color, mapBlendMode(it.mode)) }
  val pathEffect = paintState.pathEffect?.let { buildPathEffect(it, pathResolver) }
  val paint = Paint()
  try {
    configureSkiaPaint(paint, paintState, activeShader, colorFilter, pathEffect)
    block(paint)
  } finally {
    paint.close()
    ownedShader?.close()
    colorFilter?.close()
    pathEffect?.close()
  }
}

private fun configureSkiaPaint(
  paint: Paint,
  state: PaintState,
  shader: Shader?,
  colorFilter: ColorFilter?,
  pathEffect: PathEffect?,
) {
  paint.isAntiAlias = state.antiAlias
  paint.mode = PAINT_MODES.getOrElse(state.style) { PaintMode.FILL }
  paint.strokeWidth = state.strokeWidth
  paint.strokeMiter = state.strokeMiter
  paint.strokeCap = STROKE_CAPS.getOrElse(state.strokeCap) { PaintStrokeCap.BUTT }
  paint.strokeJoin = STROKE_JOINS.getOrElse(state.strokeJoin) { PaintStrokeJoin.MITER }
  paint.blendMode = mapBlendMode(state.blendMode)
  if (shader == null) {
    val baseAlpha = (state.color ushr 24) and 0xFF
    val effectiveAlpha = (baseAlpha * state.alpha).roundToInt().coerceIn(0, 255)
    paint.color = (effectiveAlpha shl 24) or (state.color and RGB_MASK)
  } else {
    paint.color = FULL_WHITE_ARGB
    paint.setAlphaf(state.alpha.coerceIn(0f, 1f))
    paint.shader = shader
  }
  paint.colorFilter = colorFilter
  paint.pathEffect = pathEffect
}

internal fun buildGradientShader(spec: GradientSpec, localMatrix: Matrix33?): Shader? {
  val colors = spec.colors
  if (colors.isEmpty()) return null
  if (colors.size == 1) return Shader.makeColor(colors[0])
  val stops = spec.stops
  if (stops != null && (stops.size != colors.size || stops.any { !it.isFinite() })) return null
  val color4fs = Array(colors.size) { Color4f(colors[it]) }
  val positions = stops?.toFloatArray()
  return when (spec) {
    is GradientSpec.Linear -> buildLinearShader(spec, color4fs, positions, localMatrix)
    is GradientSpec.Radial ->
      if (spec.radius <= 0f) {
        Shader.makeColor(colors.last())
      } else {
        val grad = Gradient(Gradient.Colors(color4fs, positions, mapTileMode(spec.tileMode)))
        Shader.makeRadialGradient(spec.centerX, spec.centerY, spec.radius, grad, localMatrix)
      }
    is GradientSpec.TwoPointRadial -> buildConicalShader(spec, color4fs, positions, localMatrix)
    is GradientSpec.Sweep -> {
      val grad = Gradient(Gradient.Colors(color4fs, positions, FilterTileMode.CLAMP))
      Shader.makeSweepGradient(spec.centerX, spec.centerY, grad, localMatrix)
    }
  }
}

private fun buildLinearShader(
  spec: GradientSpec.Linear,
  color4fs: Array<Color4f>,
  positions: FloatArray?,
  localMatrix: Matrix33?,
): Shader {
  if (spec.startX == spec.endX && spec.startY == spec.endY) {
    return Shader.makeColor(spec.colors.last())
  }
  val grad = Gradient(Gradient.Colors(color4fs, positions, mapTileMode(spec.tileMode)))
  return Shader.makeLinearGradient(
    spec.startX,
    spec.startY,
    spec.endX,
    spec.endY,
    grad,
    localMatrix,
  )
}

private fun buildConicalShader(
  spec: GradientSpec.TwoPointRadial,
  color4fs: Array<Color4f>,
  positions: FloatArray?,
  localMatrix: Matrix33?,
): Shader {
  val degenerate =
    spec.startX == spec.endX && spec.startY == spec.endY && spec.startRadius == spec.endRadius
  if (degenerate) return Shader.makeColor(spec.colors.last())
  val grad = Gradient(Gradient.Colors(color4fs, positions, mapTileMode(spec.tileMode)))
  return Shader.makeTwoPointConicalGradient(
    spec.startX,
    spec.startY,
    spec.startRadius,
    spec.endX,
    spec.endY,
    spec.endRadius,
    grad,
    localMatrix,
  )
}

internal fun buildPathEffect(data: List<Float>, pathResolver: (Int) -> Path?): PathEffect? =
  parsePathEffect(data, offset = 0, depth = 0, pathResolver)?.effect

private data class ParsedPathEffect(val effect: PathEffect?, val nextOffset: Int)

private fun parsePathEffect(
  data: List<Float>,
  offset: Int,
  depth: Int,
  pathResolver: (Int) -> Path?,
): ParsedPathEffect? {
  if (offset !in data.indices || depth > MAX_PATH_EFFECT_DEPTH) return null
  return when (java.lang.Float.floatToRawIntBits(data[offset])) {
    PaintPathEffects.DASH -> parseDashEffect(data, offset)
    PaintPathEffects.DISCRETE_PATH -> parseDiscreteEffect(data, offset)
    PaintPathEffects.PATH_DASH -> parsePathDashEffect(data, offset, pathResolver)
    PaintPathEffects.SUM -> parseCombinedEffect(data, offset, depth, isSum = true, pathResolver)
    PaintPathEffects.COMPOSE ->
      parseCombinedEffect(data, offset, depth, isSum = false, pathResolver)
    else -> null
  }
}

private fun parseDashEffect(data: List<Float>, offset: Int): ParsedPathEffect? {
  if (offset + 3 > data.size) return null
  val phase = data[offset + 1]
  val count = java.lang.Float.floatToRawIntBits(data[offset + 2])
  if (count !in 0..MAX_DASH_INTERVALS || offset + 3 + count > data.size) return null
  val intervals = FloatArray(count) { data[offset + 3 + it] }
  val effect = if (isValidDash(intervals, phase)) PathEffect.makeDash(intervals, phase) else null
  return ParsedPathEffect(effect, offset + 3 + count)
}

private fun isValidDash(intervals: FloatArray, phase: Float): Boolean {
  if (intervals.size < 2 || intervals.size % 2 != 0 || !phase.isFinite()) return false
  var sum = 0.0
  for (v in intervals) {
    if (!v.isFinite() || v < 0f) return false
    sum += v.toDouble()
  }
  return sum.isFinite() && sum > 0.0 && sum <= Float.MAX_VALUE.toDouble()
}

private fun parseDiscreteEffect(data: List<Float>, offset: Int): ParsedPathEffect? {
  if (offset + 3 > data.size) return null
  val segLen = data[offset + 1]
  val dev = data[offset + 2]
  val valid = allFinite(segLen, dev) && segLen > 0f && dev >= 0f
  val effect = if (valid) PathEffect.makeDiscrete(segLen, dev, 0) else null
  return ParsedPathEffect(effect, offset + 3)
}

private fun parsePathDashEffect(
  data: List<Float>,
  offset: Int,
  pathResolver: (Int) -> Path?,
): ParsedPathEffect? {
  if (offset + 5 > data.size) return null
  val shapeId = java.lang.Float.floatToRawIntBits(data[offset + 1])
  val advance = data[offset + 2]
  val phase = data[offset + 3]
  val styleCode = java.lang.Float.floatToRawIntBits(data[offset + 4])
  val shape = pathResolver(shapeId)
  val valid = shape != null && allFinite(advance, phase) && advance > 0f
  val effect =
    if (valid) {
      val style = PATH_DASH_STYLES.getOrElse(styleCode) { PathEffect.Style.TRANSLATE }
      PathEffect.makePath1D(shape, advance, phase, style)
    } else {
      null
    }
  return ParsedPathEffect(effect, offset + 5)
}

private fun parseCombinedEffect(
  data: List<Float>,
  offset: Int,
  depth: Int,
  isSum: Boolean,
  pathResolver: (Int) -> Path?,
): ParsedPathEffect? {
  val first = parsePathEffect(data, offset + 1, depth + 1, pathResolver) ?: return null
  val second = parsePathEffect(data, first.nextOffset, depth + 1, pathResolver)
  if (second == null) {
    first.effect?.close()
    return null
  }
  val e1 = first.effect
  val e2 = second.effect
  if (e1 == null || e2 == null) {
    e1?.close()
    e2?.close()
    return ParsedPathEffect(null, second.nextOffset)
  }
  val combined = e1.use { a -> e2.use { b -> if (isSum) a.makeSum(b) else a.makeCompose(b) } }
  return ParsedPathEffect(combined, second.nextOffset)
}

internal fun withResolvedFont(
  paintState: PaintState,
  fontBytes: ByteArray?,
  block: (Font) -> Unit,
) {
  val size = paintState.textSize
  if (!size.isFinite() || size <= 0f) return
  val clampedSize = size.coerceAtMost(SkikoCanvasBackend.MAX_SURFACE_DIMENSION.toFloat())
  val typeface = resolveTypeface(paintState.typeface, fontBytes)
  typeface.use { tf -> Font(tf, clampedSize).use(block) }
}

private fun resolveTypeface(spec: TypefaceSpec, fontBytes: ByteArray?): Typeface {
  if (fontBytes != null && fontBytes.isNotEmpty()) {
    val custom = Data.makeFromBytes(fontBytes).use { FontMgr.default.makeFromData(it) }
    if (custom != null) return custom
  }
  val slant = if (spec.italic) FontSlant.ITALIC else FontSlant.UPRIGHT
  val style = FontStyle.NORMAL.withWeight(spec.weight.coerceIn(0, 1000)).withSlant(slant)
  val family =
    when (spec) {
      is TypefaceSpec.Named -> spec.familyName
      is TypefaceSpec.Generic ->
        when (spec.family) {
          PaintBundle.FONT_TYPE_SANS_SERIF -> "sans-serif"
          PaintBundle.FONT_TYPE_SERIF -> "serif"
          PaintBundle.FONT_TYPE_MONOSPACE -> "monospace"
          else -> null
        }
    }
  return FontMgr.default.matchFamilyStyle(family, style)
    ?: FontMgr.default.matchFamilyStyle(null, style)
    ?: Typeface.makeEmpty()
}

internal fun buildBlurFilter(
  sigmaX: Float,
  sigmaY: Float,
  tileMode: FilterTileMode,
): ImageFilter? {
  val valid = allFinite(sigmaX, sigmaY) && sigmaX >= 0f && sigmaY >= 0f
  if (!valid || (sigmaX <= 0f && sigmaY <= 0f)) return null
  return ImageFilter.makeBlur(
    sigmaX.coerceAtMost(MAX_BLUR_SIGMA),
    sigmaY.coerceAtMost(MAX_BLUR_SIGMA),
    tileMode,
  )
}

internal fun compositeGraphicsLayer(
  parentCanvas: Canvas,
  layerSurface: Surface,
  width: Int,
  height: Int,
  attributes: Map<Int, Any>,
  surfaceWidth: Int,
  surfaceHeight: Int,
): PixelRect? {
  val sx = floatAttr(attributes, GraphicsLayerModifierOperation.SCALE_X, 1f)
  val sy = floatAttr(attributes, GraphicsLayerModifierOperation.SCALE_Y, 1f)
  val rotZ = floatAttr(attributes, GraphicsLayerModifierOperation.ROTATION_Z, 0f)
  val ox = floatAttr(attributes, GraphicsLayerModifierOperation.TRANSFORM_ORIGIN_X, 0.5f)
  val oy = floatAttr(attributes, GraphicsLayerModifierOperation.TRANSFORM_ORIGIN_Y, 0.5f)
  val tx = floatAttr(attributes, GraphicsLayerModifierOperation.TRANSLATION_X, 0f)
  val ty = floatAttr(attributes, GraphicsLayerModifierOperation.TRANSLATION_Y, 0f)
  val alpha = floatAttr(attributes, GraphicsLayerModifierOperation.ALPHA, 1f).coerceIn(0f, 1f)
  val hasBlur =
    when (val v = attributes[GraphicsLayerModifierOperation.HAS_BLUR]) {
      is Boolean -> v
      is Number -> v.toInt() != 0
      else -> false
    }
  val blurX = floatAttr(attributes, GraphicsLayerModifierOperation.BLUR_RADIUS_X, 0f)
  val blurY = floatAttr(attributes, GraphicsLayerModifierOperation.BLUR_RADIUS_Y, 0f)
  val tileModeVal = (attributes[GraphicsLayerModifierOperation.BLUR_TILE_MODE] as? Number)?.toInt()
  val blurFilter =
    if (hasBlur) buildBlurFilter(blurX, blurY, mapTileMode(tileModeVal ?: 0)) else null
  val paint = Paint()
  val saved = parentCanvas.save()
  try {
    parentCanvas.translate(tx + ox * width, ty + oy * height)
    if (rotZ != 0f) parentCanvas.rotate(rotZ)
    if (sx != 1f || sy != 1f) parentCanvas.scale(sx, sy)
    parentCanvas.translate(-ox * width, -oy * height)
    applyGraphicsLayerShapeClip(parentCanvas, width.toFloat(), height.toFloat(), attributes)
    paint.setAlphaf(alpha)
    paint.imageFilter = blurFilter
    layerSurface.makeImageSnapshot().use { img -> parentCanvas.drawImage(img, 0f, 0f, paint) }
    val blurPad =
      if (blurFilter != null) max(blurX, blurY).coerceAtMost(MAX_BLUR_SIGMA) * 3f else 0f
    return mapLocalBoundsToDevice(
      parentCanvas.localToDeviceAsMatrix33,
      -blurPad,
      -blurPad,
      width + blurPad,
      height + blurPad,
      surfaceWidth,
      surfaceHeight,
    )
  } finally {
    parentCanvas.restoreToCount(saved)
    paint.close()
    blurFilter?.close()
  }
}

private fun applyGraphicsLayerShapeClip(
  canvas: Canvas,
  w: Float,
  h: Float,
  attributes: Map<Int, Any>,
) {
  val shape = (attributes[GraphicsLayerModifierOperation.SHAPE] as? Number)?.toInt() ?: -1
  when (shape) {
    GraphicsLayerModifierOperation.SHAPE_RECT -> canvas.clipRect(Rect.makeLTRB(0f, 0f, w, h))
    GraphicsLayerModifierOperation.SHAPE_ROUND_RECT -> {
      val radius =
        floatAttr(attributes, GraphicsLayerModifierOperation.SHAPE_RADIUS, 0f).coerceAtLeast(0f)
      canvas.clipRRect(RRect.makeLTRB(0f, 0f, w, h, radius), antiAlias = true)
    }
    GraphicsLayerModifierOperation.SHAPE_CIRCLE -> {
      val r = min(w, h) * 0.5f
      val cx = w * 0.5f
      val cy = h * 0.5f
      canvas.clipRRect(RRect.makeOvalLTRB(cx - r, cy - r, cx + r, cy + r), antiAlias = true)
    }
  }
}

private fun floatAttr(attrs: Map<Int, Any>, key: Int, default: Float): Float {
  val value = (attrs[key] as? Number)?.toFloat() ?: return default
  return if (value.isFinite()) value else default
}

internal fun mapTileMode(mode: Int): FilterTileMode =
  TILE_MODES.getOrElse(mode) { FilterTileMode.CLAMP }

internal fun mapBlendMode(mode: Int): BlendMode =
  when (mode) {
    PaintBundle.BLEND_MODE_NULL -> BlendMode.SRC_OVER
    PaintBundle.PORTER_MODE_ADD -> BlendMode.PLUS
    in BLEND_MODES.indices -> BLEND_MODES[mode]
    else -> BlendMode.SRC_OVER
  }

private val TILE_MODES: Array<FilterTileMode> =
  arrayOf(
    FilterTileMode.CLAMP,
    FilterTileMode.REPEAT,
    FilterTileMode.MIRROR,
    FilterTileMode.DECAL,
  )

private val PAINT_MODES: Array<PaintMode> =
  arrayOf(PaintMode.FILL, PaintMode.STROKE, PaintMode.STROKE_AND_FILL)

private val STROKE_CAPS: Array<PaintStrokeCap> =
  arrayOf(PaintStrokeCap.BUTT, PaintStrokeCap.ROUND, PaintStrokeCap.SQUARE)

private val STROKE_JOINS: Array<PaintStrokeJoin> =
  arrayOf(PaintStrokeJoin.MITER, PaintStrokeJoin.ROUND, PaintStrokeJoin.BEVEL)

private val PATH_DASH_STYLES: Array<PathEffect.Style> =
  arrayOf(PathEffect.Style.TRANSLATE, PathEffect.Style.ROTATE, PathEffect.Style.MORPH)

private val BLEND_MODES: Array<BlendMode> =
  arrayOf(
    BlendMode.CLEAR,
    BlendMode.SRC,
    BlendMode.DST,
    BlendMode.SRC_OVER,
    BlendMode.DST_OVER,
    BlendMode.SRC_IN,
    BlendMode.DST_IN,
    BlendMode.SRC_OUT,
    BlendMode.DST_OUT,
    BlendMode.SRC_ATOP,
    BlendMode.DST_ATOP,
    BlendMode.XOR,
    BlendMode.PLUS,
    BlendMode.MODULATE,
    BlendMode.SCREEN,
    BlendMode.OVERLAY,
    BlendMode.DARKEN,
    BlendMode.LIGHTEN,
    BlendMode.COLOR_DODGE,
    BlendMode.COLOR_BURN,
    BlendMode.HARD_LIGHT,
    BlendMode.SOFT_LIGHT,
    BlendMode.DIFFERENCE,
    BlendMode.EXCLUSION,
    BlendMode.MULTIPLY,
    BlendMode.HUE,
    BlendMode.SATURATION,
    BlendMode.COLOR,
    BlendMode.LUMINOSITY,
  )
