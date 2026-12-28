package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.DrawMesh2D
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.paint.TypefaceSpec
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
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
import org.jetbrains.skia.Typeface

internal const val MAX_BLUR_SIGMA: Float = 256f
private const val FULL_WHITE_ARGB: Int = 0xFFFFFFFF.toInt()
private const val RGB_MASK: Int = 0x00FFFFFF
private const val CONICAL_FOCAL_SCALE_BOUND: Float = 8_192f
private const val SK_CONCENTRIC_EPS: Double = 1e-5
private const val SK_SCALAR_NEARLY_ZERO: Float = 1f / 4_096f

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

internal fun scaleMeshTexCoords(uvs: FloatArray, texture: DecodedBitmap): FloatArray? {
  val scaled =
    FloatArray(uvs.size) { i -> uvs[i] * if (i % 2 == 0) texture.width else texture.height }
  return if (scaled.all { it.isFinite() }) scaled else null
}

internal fun buildMeshTextureShader(texture: DecodedBitmap): Shader? =
  decodedBitmapToImage(texture)?.use { img ->
    img.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null)
  }

internal fun resolveMeshBlendMode(
  hasTexture: Boolean,
  hasColors: Boolean,
  blendMode: Int,
): BlendMode =
  when {
    hasTexture && hasColors && blendMode == DrawMesh2D.BLEND_MODULATE -> BlendMode.MODULATE
    hasColors -> BlendMode.DST
    else -> BlendMode.SRC
  }

internal fun withSkiaPaint(
  paintState: PaintState,
  bitmapResolver: (Int) -> DecodedBitmap?,
  pathResolver: (Int) -> Path?,
  deviceScale: Double,
  overrideShader: Shader? = null,
  block: (Paint) -> Unit,
) {
  var ownedShader: Shader? = null
  var colorFilter: ColorFilter? = null
  var pathEffect: PathEffect? = null
  var paint: Paint? = null
  try {
    if (overrideShader == null) {
      ownedShader = resolvePaintShader(paintState, bitmapResolver)
    }
    val activeShader = overrideShader ?: ownedShader
    colorFilter =
      paintState.colorFilter?.let { ColorFilter.makeBlend(it.color, mapBlendMode(it.mode)) }
    pathEffect = paintState.pathEffect?.let { buildPathEffect(it, pathResolver, deviceScale) }
    paint = Paint()
    configureSkiaPaint(paint, paintState, activeShader, colorFilter, pathEffect)
    block(paint)
  } finally {
    paint?.close()
    ownedShader?.close()
    colorFilter?.close()
    pathEffect?.close()
  }
}

internal fun withBitmapSkiaPaint(paintState: PaintState, block: (Paint) -> Unit) {
  var colorFilter: ColorFilter? = null
  var paint: Paint? = null
  try {
    colorFilter =
      paintState.colorFilter?.let { ColorFilter.makeBlend(it.color, mapBlendMode(it.mode)) }
    paint = Paint()
    paint.isAntiAlias = paintState.antiAlias
    val alpha = if (paintState.alpha.isFinite()) paintState.alpha.coerceIn(0f, 1f) else 1f
    paint.setAlphaf(alpha)
    paint.blendMode = mapBlendMode(paintState.blendMode)
    paint.colorFilter = colorFilter
    block(paint)
  } finally {
    paint?.close()
    colorFilter?.close()
  }
}

private fun resolvePaintShader(
  paintState: PaintState,
  bitmapResolver: (Int) -> DecodedBitmap?,
): Shader? =
  paintState.gradient?.let { buildGradientShader(it) }
    ?: paintState.textureShader?.let { spec ->
      val decoded = bitmapResolver(spec.bitmapId) ?: return@let null
      val sampling = if (spec.filterMode.toInt() != 0) SamplingMode.LINEAR else SamplingMode.DEFAULT
      decodedBitmapToImage(decoded)?.use { image ->
        image.makeShader(
          mapTileMode(spec.tileX.toInt()),
          mapTileMode(spec.tileY.toInt()),
          sampling,
          null,
        )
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
  val clampedAlpha = if (state.alpha.isFinite()) state.alpha.coerceIn(0f, 1f) else 1f
  if (shader == null) {
    val baseAlpha = (state.color ushr 24) and 0xFF
    val effectiveAlpha = (baseAlpha * clampedAlpha).roundToInt().coerceIn(0, 255)
    paint.color = (effectiveAlpha shl 24) or (state.color and RGB_MASK)
  } else {
    paint.color = FULL_WHITE_ARGB
    paint.setAlphaf(clampedAlpha)
    paint.shader = shader
  }
  paint.colorFilter = colorFilter
  paint.pathEffect = pathEffect
}

internal fun buildGradientShader(spec: GradientSpec): Shader? {
  val colors = spec.colors
  if (colors.isEmpty()) return null
  if (colors.size == 1) return Shader.makeColor(colors[0])
  val stops = spec.stops
  if (stops != null && (stops.size != colors.size || stops.any { !it.isFinite() })) return null
  val color4fs = Array(colors.size) { Color4f(colors[it]) }
  val positions = stops?.toFloatArray()
  return when (spec) {
    is GradientSpec.Linear -> buildLinearShader(spec, color4fs, positions)
    is GradientSpec.Radial -> buildRadialShader(spec, color4fs, positions)
    is GradientSpec.TwoPointRadial ->
      if (!isValidConicalGeometry(spec)) {
        Shader.makeColor(colors.last())
      } else {
        val grad = Gradient(Gradient.Colors(color4fs, positions, mapTileMode(spec.tileMode)))
        Shader.makeTwoPointConicalGradient(
          spec.startX,
          spec.startY,
          spec.startRadius,
          spec.endX,
          spec.endY,
          spec.endRadius,
          grad,
        )
      }
    is GradientSpec.Sweep ->
      if (!allFinite(spec.centerX, spec.centerY)) {
        Shader.makeColor(colors.last())
      } else {
        val grad = Gradient(Gradient.Colors(color4fs, positions, FilterTileMode.CLAMP))
        Shader.makeSweepGradient(spec.centerX, spec.centerY, grad)
      }
  }
}

private fun buildLinearShader(
  spec: GradientSpec.Linear,
  color4fs: Array<Color4f>,
  positions: FloatArray?,
): Shader {
  val dx = spec.endX - spec.startX
  val dy = spec.endY - spec.startY
  val distF = hypot(dx, dy)
  val invDist = if (distF > 0f) 1f / distF else Float.NaN
  val startMag = abs(spec.startX) + abs(spec.startY)
  val endMag = abs(spec.endX) + abs(spec.endY)
  val valid =
    allFinite(spec.startX, spec.startY, spec.endX, spec.endY, dx, dy, distF, invDist) &&
      hypot(dx.toDouble(), dy.toDouble()) > MIN_EFFECT_SCALAR &&
      allFinite(startMag, startMag * 2f, startMag * invDist, endMag, endMag * invDist)
  if (!valid) return Shader.makeColor(spec.colors.last())
  val grad = Gradient(Gradient.Colors(color4fs, positions, mapTileMode(spec.tileMode)))
  return Shader.makeLinearGradient(spec.startX, spec.startY, spec.endX, spec.endY, grad)
}

private fun buildRadialShader(
  spec: GradientSpec.Radial,
  color4fs: Array<Color4f>,
  positions: FloatArray?,
): Shader {
  val invR = if (spec.radius > 0f) 1f / spec.radius else Float.NaN
  val valid =
    allFinite(spec.centerX, spec.centerY, spec.radius, invR) &&
      spec.radius > MIN_EFFECT_SCALAR &&
      allFinite(spec.centerX * invR, spec.centerY * invR)
  if (!valid) return Shader.makeColor(spec.colors.last())
  val grad = Gradient(Gradient.Colors(color4fs, positions, mapTileMode(spec.tileMode)))
  return Shader.makeRadialGradient(spec.centerX, spec.centerY, spec.radius, grad)
}

private fun isValidConicalGeometry(spec: GradientSpec.TwoPointRadial): Boolean {
  val dx = spec.endX - spec.startX
  val dy = spec.endY - spec.startY
  val dr = spec.endRadius - spec.startRadius
  val distF = hypot(dx, dy)
  val distD = hypot(dx.toDouble(), dy.toDouble())
  val drAbsD = abs(spec.endRadius.toDouble() - spec.startRadius.toDouble())
  val maxR = max(spec.startRadius, spec.endRadius)
  val startMag = abs(spec.startX) + abs(spec.startY)
  val endMag = abs(spec.endX) + abs(spec.endY)
  val baseValid =
    allFinite(
      spec.startX,
      spec.startY,
      spec.startRadius,
      spec.endX,
      spec.endY,
      spec.endRadius,
      dx,
      dy,
      dr,
      spec.startRadius + spec.endRadius,
      distF,
      startMag,
      startMag * 2f,
      endMag,
      endMag * 2f,
    ) &&
      min(spec.startRadius, spec.endRadius) >= 0f &&
      maxR > MIN_EFFECT_SCALAR &&
      max(distD, drAbsD) > MIN_EFFECT_SCALAR
  if (!baseValid) return false
  val invMaxR = 1f / maxR
  val concentricValid = allFinite(invMaxR, startMag * invMaxR, endMag * invMaxR)
  if (distD <= SK_CONCENTRIC_EPS) return concentricValid
  val invDist = 1f / distF
  val maxCoordUnit = max(startMag, endMag) * invDist
  val maxRUnit = maxR * invDist
  val r0Div = spec.startRadius / distF
  val r1Div = spec.endRadius / distF
  val r0Mul = spec.startRadius * invDist
  val r1Mul = spec.endRadius * invDist
  val unitValid =
    allFinite(
      invDist,
      maxCoordUnit,
      maxRUnit,
      abs(dr) * invDist,
      r0Div,
      r1Div,
      r0Mul,
      r1Mul,
      invDist * CONICAL_FOCAL_SCALE_BOUND,
      maxCoordUnit * CONICAL_FOCAL_SCALE_BOUND,
      maxRUnit * CONICAL_FOCAL_SCALE_BOUND,
    )
  val focalValid =
    abs(dr) <= SK_CONCENTRIC_EPS ||
      (allFinite(spec.startRadius / dr, spec.endRadius / dr) &&
        abs(dr) > Math.ulp(maxR) &&
        isValidConicalFocal(r0Div, r1Div, invDist, maxCoordUnit) &&
        isValidConicalFocal(r0Mul, r1Mul, invDist, maxCoordUnit))
  return unitValid && focalValid && (distD > MIN_EFFECT_SCALAR || concentricValid)
}

private fun isValidConicalFocal(
  r0u: Float,
  r1u: Float,
  invDist: Float,
  maxCoordUnit: Float,
): Boolean {
  val drU = r1u - r0u
  if (drU == 0f) return false
  val rawFx = r0u / (r0u - r1u)
  if (!allFinite(r0u, r1u, drU, rawFx, r1u / drU)) return false
  val swapped = abs(rawFx - 1f) <= SK_SCALAR_NEARLY_ZERO
  val fx = if (swapped) 0f else rawFx
  val r1After = if (swapped) r0u else r1u
  val oneMinusFx = 1f - fx
  if (abs(oneMinusFx) <= SK_SCALAR_NEARLY_ZERO) return false
  val r1Norm = r1After / abs(oneMinusFx)
  val focalOnCircle = abs(1f - r1Norm) <= SK_SCALAR_NEARLY_ZERO
  val denom = if (focalOnCircle) 1f else r1Norm * r1Norm - 1f
  val scaleX = if (focalOnCircle) 0.5f else r1Norm / denom
  val scaleY = if (focalOnCircle) 0.5f else 1f / sqrt(abs(denom))
  val invOneMinus = invDist / oneMinusFx
  val totalScaleX = invDist * scaleX
  val totalScaleY = invDist * scaleY
  return allFinite(
    oneMinusFx,
    r1Norm,
    denom,
    scaleX,
    scaleY,
    invOneMinus,
    invOneMinus * scaleX,
    invOneMinus * scaleY,
    totalScaleX,
    totalScaleY,
    (maxCoordUnit + abs(fx)) * scaleX,
  ) && totalScaleX != 0f && totalScaleY != 0f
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
          PaintBundle.FONT_TYPE_SERIF -> "serif"
          PaintBundle.FONT_TYPE_MONOSPACE -> "monospace"
          else -> "sans-serif"
        }
    }
  return listOf(family, "sans-serif", "serif", "monospace", null).firstNotNullOfOrNull {
    FontMgr.default.matchFamilyStyle(it, style)
  } ?: Typeface.makeEmpty()
}

internal fun buildBlurFilter(
  sigmaX: Float,
  sigmaY: Float,
  tileMode: FilterTileMode,
): ImageFilter? {
  if (!allFinite(sigmaX, sigmaY) || sigmaX < 0f || sigmaY < 0f) return null
  val rx = sigmaX.coerceAtMost(MAX_BLUR_SIGMA)
  val ry = sigmaY.coerceAtMost(MAX_BLUR_SIGMA)
  if (rx <= MIN_EFFECT_SCALAR && ry <= MIN_EFFECT_SCALAR) return null
  return ImageFilter.makeBlur(rx, ry, tileMode)
}

internal fun compositeGraphicsLayer(
  parentCanvas: Canvas,
  frame: GraphicsLayerFrame,
  surfaceWidth: Int,
  surfaceHeight: Int,
  extraDevicePadX: Float = 0f,
  extraDevicePadY: Float = 0f,
): PixelRect? {
  val attributes = frame.attributes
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
  var blurFilter: ImageFilter? = null
  var paint: Paint? = null
  var saved = false
  var saveMark = 0
  try {
    blurFilter = if (hasBlur) buildBlurFilter(blurX, blurY, mapTileMode(tileModeVal ?: 0)) else null
    paint = Paint()
    saveMark = parentCanvas.save()
    saved = true
    parentCanvas.translate(tx + ox * frame.width, ty + oy * frame.height)
    if (rotZ != 0f) parentCanvas.rotate(rotZ)
    if (sx != 1f || sy != 1f) parentCanvas.scale(sx, sy)
    parentCanvas.translate(-ox * frame.width, -oy * frame.height)
    applyGraphicsLayerShapeClip(
      parentCanvas,
      frame.width.toFloat(),
      frame.height.toFloat(),
      attributes,
    )
    paint.setAlphaf(alpha)
    paint.imageFilter = blurFilter
    frame.surface.makeImageSnapshot().use { img -> parentCanvas.drawImage(img, 0f, 0f, paint) }
    val blurPadX = if (blurFilter != null) blurX.coerceIn(0f, MAX_BLUR_SIGMA) * 3f + 1f else 0f
    val blurPadY = if (blurFilter != null) blurY.coerceIn(0f, MAX_BLUR_SIGMA) * 3f + 1f else 0f
    val blurDevicePad = if (blurFilter != null) 3f else 0f
    val localBounds =
      Rect.makeLTRB(-blurPadX, -blurPadY, frame.width + blurPadX, frame.height + blurPadY)
    return mapLocalBoundsToDevice(
      parentCanvas.localToDeviceAsMatrix33,
      localBounds,
      surfaceWidth,
      surfaceHeight,
      extraDevicePadX + blurDevicePad,
      extraDevicePadY + blurDevicePad,
    )
  } finally {
    if (saved) parentCanvas.restoreToCount(saveMark)
    paint?.close()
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
