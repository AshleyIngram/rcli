package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.DrawMesh2D
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathMeasure
import org.jetbrains.skia.RRect
import org.jetbrains.skia.RSXform
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.VertexMode

private const val MAX_MESH_VERTICES: Int = 32_768
private const val SQRT_2: Float = 1.4142136f

/** Post-concatenates a translation by `([dx], [dy])`; ignores non-finite values. */
fun SkikoCanvasBackend.translate(dx: Float, dy: Float) {
  checkNotClosed()
  if (!allFinite(dx, dy)) return
  concatMatrix(Matrix2D.IDENTITY.translate(dx, dy))
}

/**
 * Post-concatenates a scale about `([pivotX], [pivotY])`; ignores non-finite or overflowing values.
 */
fun SkikoCanvasBackend.scale(sx: Float, sy: Float, pivotX: Float = 0f, pivotY: Float = 0f) {
  checkNotClosed()
  if (!allFinite(sx, sy, pivotX, pivotY)) return
  val tx = (pivotX.toDouble() * (1.0 - sx.toDouble())).toFloat()
  val ty = (pivotY.toDouble() * (1.0 - sy.toDouble())).toFloat()
  if (!allFinite(tx, ty)) return
  concatMatrix(Matrix2D(sx, 0f, tx, 0f, sy, ty))
}

/**
 * Post-concatenates a clockwise rotation about `([pivotX], [pivotY])`; ignores non-finite or
 * overflowing values.
 */
fun SkikoCanvasBackend.rotate(degrees: Float, pivotX: Float = 0f, pivotY: Float = 0f) {
  checkNotClosed()
  if (!allFinite(degrees, pivotX, pivotY)) return
  val radians = degrees.toDouble() * (PI / 180.0)
  val cosVal = cos(radians)
  val sinVal = sin(radians)
  val px = pivotX.toDouble()
  val py = pivotY.toDouble()
  val m00 = cosVal.toFloat()
  val m01 = (-sinVal).toFloat()
  val m10 = sinVal.toFloat()
  val m11 = cosVal.toFloat()
  val tx = (px - px * cosVal + py * sinVal).toFloat()
  val ty = (py - px * sinVal - py * cosVal).toFloat()
  if (!allFinite(m00, m01, tx, m10, m11, ty)) return
  concatMatrix(Matrix2D(m00, m01, tx, m10, m11, ty))
}

/** Post-concatenates a shear by `([kx], [ky])`; ignores non-finite values. */
fun SkikoCanvasBackend.skew(kx: Float, ky: Float) {
  checkNotClosed()
  if (!allFinite(kx, ky)) return
  concatMatrix(Matrix2D.IDENTITY.skew(kx, ky))
}

/**
 * Draws an axis-aligned rectangle, normalizing inverted edge pairs to match Skia/Android Canvas.
 */
fun SkikoCanvasBackend.drawRect(
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
  paint: PaintState,
) {
  checkNotClosed()
  val rect = FloatRect.normalizedOrNull(left, top, right, bottom) ?: return
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawRect(Rect.makeLTRB(rect.left, rect.top, rect.right, rect.bottom), skPaint)
  }
  markDirtyLocalRect(rect.left, rect.top, rect.right, rect.bottom, drawPad(paint))
}

/**
 * Draws a rounded rectangle with uniform `(radiusX, radiusY)` corner radii, normalizing inverted
 * edges.
 */
fun SkikoCanvasBackend.drawRoundRect(
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
  radiusX: Float,
  radiusY: Float,
  paint: PaintState,
) {
  checkNotClosed()
  val rect = FloatRect.normalizedOrNull(left, top, right, bottom) ?: return
  if (!allFinite(radiusX, radiusY)) return
  val rrect =
    RRect.makeLTRB(
      rect.left,
      rect.top,
      rect.right,
      rect.bottom,
      radiusX.coerceAtLeast(0f),
      radiusY.coerceAtLeast(0f),
    )
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawRRect(rrect, skPaint)
  }
  markDirtyLocalRect(rect.left, rect.top, rect.right, rect.bottom, drawPad(paint))
}

/** Draws an oval inscribed inside `[left, right) x [top, bottom)`. */
fun SkikoCanvasBackend.drawOval(
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
  paint: PaintState,
) {
  checkNotClosed()
  if (!FloatRect(left, top, right, bottom).isValid) return
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawOval(Rect.makeLTRB(left, top, right, bottom), skPaint)
  }
  markDirtyLocalRect(left, top, right, bottom, drawPad(paint))
}

/** Draws a circle centered at `([centerX], [centerY])` with positive finite [radius]. */
fun SkikoCanvasBackend.drawCircle(
  centerX: Float,
  centerY: Float,
  radius: Float,
  paint: PaintState,
) {
  checkNotClosed()
  if (!allFinite(centerX, centerY, radius) || radius <= 0f) return
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawCircle(centerX, centerY, radius, skPaint)
  }
  markDirtyLocalRect(
    centerX - radius,
    centerY - radius,
    centerX + radius,
    centerY + radius,
    drawPad(paint),
  )
}

/** Draws an elliptical arc or pie sector (`useCenter = true`) in degrees within [bounds]. */
fun SkikoCanvasBackend.drawArc(
  bounds: FloatRect,
  startAngle: Float,
  sweepAngle: Float,
  useCenter: Boolean,
  paint: PaintState,
) {
  checkNotClosed()
  if (!bounds.isValid || !allFinite(startAngle, sweepAngle) || sweepAngle == 0f) return
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawArc(
      bounds.left,
      bounds.top,
      bounds.right,
      bounds.bottom,
      startAngle,
      sweepAngle,
      useCenter,
      skPaint,
    )
  }
  markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, drawPad(paint))
}

/** Draws a line segment between `([x1], [y1])` and `([x2], [y2])`. */
fun SkikoCanvasBackend.drawLine(
  x1: Float,
  y1: Float,
  x2: Float,
  y2: Float,
  paint: PaintState,
) {
  checkNotClosed()
  if (!allFinite(x1, y1, x2, y2)) return
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawLine(x1, y1, x2, y2, skPaint)
  }
  val pad = max(1f, drawPad(paint, forceStroke = true))
  markDirtyLocalRect(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2), pad)
}

/** Draws compiled path [pathId], optionally trimmed to normalized arc-length `[start, end]`. */
fun SkikoCanvasBackend.drawPath(
  pathId: Int,
  paint: PaintState,
  start: Float = 0f,
  end: Float = 1f,
) {
  checkNotClosed()
  if (!isValidTrimRange(start, end)) return
  val basePath = paths.get(pathId) ?: return
  if (start <= 0f && end >= 1f) {
    drawSkiaPath(basePath, paint)
  } else {
    paths.trimPath(basePath, start, end)?.use { trimmed -> drawSkiaPath(trimmed, paint) }
  }
}

/** Draws an interpolated path between [path1Id] and [path2Id] without mutating [paths]. */
fun SkikoCanvasBackend.drawTweenPath(
  path1Id: Int,
  path2Id: Int,
  tween: Float,
  paint: PaintState,
  start: Float = 0f,
  end: Float = 1f,
) {
  checkNotClosed()
  if (!tween.isFinite() || !isValidTrimRange(start, end)) return
  paths.interpolate(path1Id, path2Id, tween)?.use { lerped ->
    if (start <= 0f && end >= 1f) {
      drawSkiaPath(lerped, paint)
    } else {
      paths.trimPath(lerped, start, end)?.use { trimmed -> drawSkiaPath(trimmed, paint) }
    }
  }
}

/** Draws [bitmap] from optional [src] pixel sub-rect into destination [dst]. */
fun SkikoCanvasBackend.drawBitmap(
  bitmap: DecodedBitmap,
  dst: FloatRect,
  src: PixelRect? = null,
  paint: PaintState = PaintState.DEFAULT,
) {
  checkNotClosed()
  if (!dst.isValid) return
  val srcRect = resolveBitmapSrcRect(bitmap, src) ?: return
  val dstRect = Rect.makeLTRB(dst.left, dst.top, dst.right, dst.bottom)
  val sampling = if (paint.filterBitmap) SamplingMode.LINEAR else SamplingMode.DEFAULT
  decodedBitmapToImage(bitmap)?.use { image ->
    withBitmapSkiaPaint(paint) { skPaint ->
      activeCanvas.drawImageRect(image, srcRect, dstRect, sampling, skPaint, true)
    }
    markDirtyLocalRect(dst.left, dst.top, dst.right, dst.bottom)
  }
}

/** Draws a validated `DRAW_MESH_2D` triangle mesh with optional vertex colors and texture. */
fun SkikoCanvasBackend.drawMesh2D(
  mesh: Mesh2D,
  paint: PaintState,
  blendMode: Int = DrawMesh2D.BLEND_COLORS_ONLY,
  texture: DecodedBitmap? = null,
) {
  checkNotClosed()
  val validated = validateMesh(mesh) ?: return
  val ignoreTexture = blendMode == DrawMesh2D.BLEND_COLORS_ONLY && validated.colors != null
  val activeTexture = if (ignoreTexture) null else texture
  val scaledTexCoords =
    if (activeTexture != null && validated.uvs != null) {
      scaleMeshTexCoords(validated.uvs, activeTexture) ?: return
    } else {
      null
    }
  var textureShader: Shader? = null
  try {
    if (activeTexture != null && scaledTexCoords != null) {
      textureShader = buildMeshTextureShader(activeTexture)
    }
    val texCoords = scaledTexCoords?.takeIf { textureShader != null }
    val vertexBlend =
      resolveMeshBlendMode(textureShader != null, validated.colors != null, blendMode)
    withSkiaPaint(
      paint,
      bitmapResolver,
      paths::get,
      activeDeviceScale,
      shaderResolver = shaderResolver,
      overrideShader = textureShader,
    ) { skPaint ->
      activeCanvas.drawVertices(
        VertexMode.TRIANGLES,
        validated.vertices,
        validated.colors,
        texCoords,
        validated.indices,
        vertexBlend,
        skPaint,
      )
    }
    markDirtyMeshVertices(validated.vertices)
  } finally {
    textureShader?.close()
  }
}

/** Draws UTF-16 sanitized text at baseline `([x], [y])` using system or embedded [fontBytes]. */
fun SkikoCanvasBackend.drawText(
  text: String,
  x: Float,
  y: Float,
  paint: PaintState,
  fontBytes: ByteArray? = null,
) {
  checkNotClosed()
  if (text.isEmpty() || !allFinite(x, y)) return
  val safeText = sanitizeUtf16(text)
  withResolvedFont(paint, fontBytes) { font ->
    var ink: Rect? = null
    withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
      activeCanvas.drawString(safeText, x, y, font, skPaint)
      ink = font.measureText(safeText, skPaint)
    }
    val advance = font.measureTextWidth(safeText).coerceAtLeast(0f)
    val metrics = font.metrics
    val fontSize = font.size
    val inkRect = ink
    val left = if (inkRect != null && inkRect.left.isFinite()) x + min(0f, inkRect.left) else x
    val right =
      if (inkRect != null && inkRect.right.isFinite()) {
        x + max(max(advance, inkRect.right), 1f)
      } else {
        x + max(advance, 1f)
      }
    val baseTop = min(metrics.top, -fontSize)
    val top =
      y + if (inkRect != null && inkRect.top.isFinite()) min(baseTop, inkRect.top) else baseTop
    val baseBottom = max(metrics.bottom, fontSize * 0.25f)
    val bottom =
      y +
        if (inkRect != null && inkRect.bottom.isFinite()) {
          max(baseBottom, inkRect.bottom)
        } else {
          baseBottom
        }
    markDirtyLocalRect(left, top, right, bottom, drawPad(paint))
  }
}

/** Draws UTF-16 sanitized text laid out along compiled path [pathId] via `RSXform` glyphs. */
fun SkikoCanvasBackend.drawTextOnPath(
  text: String,
  pathId: Int,
  hOffset: Float,
  vOffset: Float,
  paint: PaintState,
  fontBytes: ByteArray? = null,
) {
  checkNotClosed()
  val path = paths.get(pathId) ?: return
  drawTextOnPath(text, path, hOffset, vOffset, paint, fontBytes)
}

internal fun SkikoCanvasBackend.drawTextOnPath(
  text: String,
  path: Path,
  hOffset: Float,
  vOffset: Float,
  paint: PaintState,
  fontBytes: ByteArray? = null,
) {
  checkNotClosed()
  if (text.isEmpty() || !allFinite(hOffset, vOffset)) return
  val safeText = sanitizeUtf16(text)
  withResolvedFont(paint, fontBytes) { font ->
    val glyphs = font.getStringGlyphs(safeText)
    if (glyphs.isNotEmpty()) {
      val widths = font.getWidths(glyphs)
      val visibleGlyphs = ArrayList<Short>(glyphs.size)
      val xforms = ArrayList<RSXform>(glyphs.size)
      PathMeasure(path, false).use { pm ->
        collectPathGlyphs(pm, glyphs, widths, hOffset, vOffset, visibleGlyphs, xforms)
      }
      if (visibleGlyphs.isNotEmpty()) {
        TextBlob.makeFromRSXform(visibleGlyphs.toShortArray(), xforms.toTypedArray(), font)?.use {
          blob ->
          withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) {
            skPaint ->
            activeCanvas.drawTextBlob(blob, 0f, 0f, skPaint)
          }
          val bounds = path.bounds
          val pad = abs(vOffset).toDouble() + font.size.toDouble() + drawPad(paint).toDouble()
          if (pad <= MAX_DIRTY_PAD) {
            markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, pad.toFloat())
          } else {
            markDirtyFull()
          }
        }
      }
    }
  }
}

private fun collectPathGlyphs(
  pm: PathMeasure,
  glyphs: ShortArray,
  widths: FloatArray,
  hOffset: Float,
  vOffset: Float,
  visibleGlyphs: MutableList<Short>,
  xforms: MutableList<RSXform>,
) {
  var contourStart = 0f
  var contourLen = pm.length
  var hasContour = true
  var dist = hOffset
  for (i in glyphs.indices) {
    val advance = widths[i].coerceAtLeast(0f)
    val center = dist + advance * 0.5f
    while (hasContour && (contourLen <= 0f || center > contourStart + contourLen)) {
      contourStart += contourLen
      hasContour = pm.nextContour()
      contourLen = if (hasContour) pm.length else 0f
    }
    if (!hasContour) break
    val localCenter = center - contourStart
    val pos = if (localCenter in 0f..contourLen) pm.getPosition(localCenter) else null
    val tan = if (pos != null) pm.getTangent(localCenter) else null
    if (pos != null && tan != null) {
      val tx = pos.x - tan.x * (advance * 0.5f) - tan.y * vOffset
      val ty = pos.y - tan.y * (advance * 0.5f) + tan.x * vOffset
      visibleGlyphs.add(glyphs[i])
      xforms.add(RSXform(tan.x, tan.y, tx, ty))
    }
    dist += advance
  }
}

private fun SkikoCanvasBackend.drawSkiaPath(path: Path, paint: PaintState) {
  val isInverseFill = path.fillMode.isInverse
  if (!isInverseFill && path.isEmpty) return
  withSkiaPaint(paint, bitmapResolver, paths::get, activeDeviceScale, shaderResolver) { skPaint ->
    activeCanvas.drawPath(path, skPaint)
  }
  if (isInverseFill) {
    markDirtyFull()
  } else {
    val bounds = path.bounds
    markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, drawPad(paint))
  }
}

private fun resolveBitmapSrcRect(bitmap: DecodedBitmap, src: PixelRect?): Rect? {
  if (src == null) return Rect.makeLTRB(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
  val valid =
    !src.isEmpty &&
      src.left >= 0 &&
      src.top >= 0 &&
      src.right <= bitmap.width &&
      src.bottom <= bitmap.height
  return if (valid) {
    Rect.makeLTRB(src.left.toFloat(), src.top.toFloat(), src.right.toFloat(), src.bottom.toFloat())
  } else {
    null
  }
}

private class ValidatedMesh(
  val vertices: FloatArray,
  val colors: IntArray?,
  val uvs: FloatArray?,
  val indices: ShortArray?,
)

private fun validateMesh(mesh: Mesh2D): ValidatedMesh? {
  val verts = mesh.vertices
  val vertexCount = verts.size / 2
  val validVerts =
    verts.size >= 6 &&
      verts.size % 2 == 0 &&
      vertexCount <= MAX_MESH_VERTICES &&
      verts.all { it.isFinite() }
  val colors = mesh.colors
  val uvs = mesh.uvs
  val colorsOk = colors == null || colors.size == vertexCount
  val uvsOk = uvs == null || (uvs.size == verts.size && uvs.all { it.isFinite() })
  if (!validVerts || !colorsOk || !uvsOk) return null
  val rawIndices = mesh.indices
  val shortIndices =
    if (rawIndices == null) {
      if (vertexCount % 3 != 0) return null
      null
    } else {
      convertMeshIndices(rawIndices, vertexCount) ?: return null
    }
  return ValidatedMesh(verts, colors, uvs, shortIndices)
}

private fun convertMeshIndices(indices: IntArray, vertexCount: Int): ShortArray? {
  if (indices.size < 3 || indices.size % 3 != 0) return null
  val limit = min(vertexCount, MAX_MESH_VERTICES)
  val shorts = ShortArray(indices.size)
  for (i in indices.indices) {
    val idx = indices[i]
    if (idx !in 0 until limit) return null
    shorts[i] = idx.toShort()
  }
  return shorts
}

private fun SkikoCanvasBackend.markDirtyMeshVertices(verts: FloatArray) {
  var minX = Float.POSITIVE_INFINITY
  var minY = Float.POSITIVE_INFINITY
  var maxX = Float.NEGATIVE_INFINITY
  var maxY = Float.NEGATIVE_INFINITY
  var i = 0
  while (i < verts.size) {
    minX = min(minX, verts[i])
    maxX = max(maxX, verts[i])
    minY = min(minY, verts[i + 1])
    maxY = max(maxY, verts[i + 1])
    i += 2
  }
  markDirtyLocalRect(minX, minY, maxX, maxY)
}

private fun SkikoCanvasBackend.drawPad(paint: PaintState, forceStroke: Boolean = false): Float {
  val stroke =
    if (!forceStroke && paint.style == PaintBundle.STYLE_FILL) {
      0.0
    } else {
      val strokeW = if (paint.strokeWidth.isFinite()) max(1f, paint.strokeWidth) else 1f
      val miter = if (paint.strokeMiter.isFinite()) max(1f, paint.strokeMiter) else 1f
      val factor = max(miter, SQRT_2)
      strokeW.toDouble() * factor.toDouble() * 0.5
    }
  val effect = pathEffectPad(paint.pathEffect, paths::get, activeDeviceScale).toDouble()
  return (stroke + effect).coerceAtMost(MAX_DIRTY_PAD).toFloat()
}
