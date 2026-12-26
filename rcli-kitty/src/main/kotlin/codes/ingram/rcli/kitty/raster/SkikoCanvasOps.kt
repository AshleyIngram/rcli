package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.DrawMesh2D
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathMeasure
import org.jetbrains.skia.RRect
import org.jetbrains.skia.RSXform
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.VertexMode

private const val MAX_MESH_VERTICES: Int = 32_768

/** Post-concatenates a translation by `([dx], [dy])`; ignores non-finite values. */
fun SkikoCanvasBackend.translate(dx: Float, dy: Float) {
  checkNotClosed()
  if (!allFinite(dx, dy)) return
  concatMatrix(Matrix2D.IDENTITY.translate(dx, dy))
}

/** Post-concatenates a scale about `([pivotX], [pivotY])`; ignores non-finite values. */
fun SkikoCanvasBackend.scale(sx: Float, sy: Float, pivotX: Float = 0f, pivotY: Float = 0f) {
  checkNotClosed()
  if (!allFinite(sx, sy, pivotX, pivotY)) return
  concatMatrix(Matrix2D.IDENTITY.scale(sx, sy, pivotX, pivotY))
}

/**
 * Post-concatenates a clockwise rotation about `([pivotX], [pivotY])`; ignores non-finite values.
 */
fun SkikoCanvasBackend.rotate(degrees: Float, pivotX: Float = 0f, pivotY: Float = 0f) {
  checkNotClosed()
  if (!allFinite(degrees, pivotX, pivotY)) return
  concatMatrix(Matrix2D.IDENTITY.rotate(degrees, pivotX, pivotY))
}

/** Post-concatenates a shear by `([kx], [ky])`; ignores non-finite values. */
fun SkikoCanvasBackend.skew(kx: Float, ky: Float) {
  checkNotClosed()
  if (!allFinite(kx, ky)) return
  concatMatrix(Matrix2D.IDENTITY.skew(kx, ky))
}

/** Draws an axis-aligned rectangle `[left, right) x [top, bottom)`. */
fun SkikoCanvasBackend.drawRect(
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
  paint: PaintState,
) {
  checkNotClosed()
  if (!FloatRect(left, top, right, bottom).isValid) return
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
    activeCanvas.drawRect(Rect.makeLTRB(left, top, right, bottom), skPaint)
  }
  markDirtyLocalRect(left, top, right, bottom, strokePad(paint))
}

/** Draws a rounded rectangle with uniform `(radiusX, radiusY)` corner radii. */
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
  if (!FloatRect(left, top, right, bottom).isValid || !allFinite(radiusX, radiusY)) return
  val rrect =
    RRect.makeLTRB(left, top, right, bottom, radiusX.coerceAtLeast(0f), radiusY.coerceAtLeast(0f))
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
    activeCanvas.drawRRect(rrect, skPaint)
  }
  markDirtyLocalRect(left, top, right, bottom, strokePad(paint))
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
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
    activeCanvas.drawOval(Rect.makeLTRB(left, top, right, bottom), skPaint)
  }
  markDirtyLocalRect(left, top, right, bottom, strokePad(paint))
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
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
    activeCanvas.drawCircle(centerX, centerY, radius, skPaint)
  }
  markDirtyLocalRect(
    centerX - radius,
    centerY - radius,
    centerX + radius,
    centerY + radius,
    strokePad(paint),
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
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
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
  markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, strokePad(paint))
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
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
    activeCanvas.drawLine(x1, y1, x2, y2, skPaint)
  }
  val pad = max(1f, strokePad(paint))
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
    withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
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
  val textureShader =
    if (texture != null && validated.uvs != null) {
      decodedBitmapToImage(texture)?.use { img ->
        img.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null)
      }
    } else {
      null
    }
  val texCoords =
    if (texture != null && validated.uvs != null && textureShader != null) {
      FloatArray(validated.uvs.size) { i ->
        validated.uvs[i] * if (i % 2 == 0) texture.width else texture.height
      }
    } else {
      null
    }
  val vertexBlend =
    when {
      textureShader != null && validated.colors != null && blendMode == DrawMesh2D.BLEND_MODULATE ->
        BlendMode.MODULATE
      validated.colors != null -> BlendMode.DST
      else -> BlendMode.SRC
    }
  try {
    withSkiaPaint(paint, bitmapResolver, paths::get, overrideShader = textureShader) { skPaint ->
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
    withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
      activeCanvas.drawString(safeText, x, y, font, skPaint)
    }
    val textWidth = font.measureTextWidth(safeText).coerceAtLeast(0f)
    val metrics = font.metrics
    val top = y + min(metrics.top, -paint.textSize)
    val bottom = y + max(metrics.bottom, paint.textSize * 0.25f)
    markDirtyLocalRect(x, top, x + max(textWidth, 1f), bottom, strokePad(paint))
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
  if (text.isEmpty() || !allFinite(hOffset, vOffset)) return
  val path = paths.get(pathId) ?: return
  val safeText = sanitizeUtf16(text)
  withResolvedFont(paint, fontBytes) { font ->
    buildTextOnPathBlob(safeText, path, hOffset, vOffset, font)?.use { blob ->
      withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
        activeCanvas.drawTextBlob(blob, 0f, 0f, skPaint)
      }
      val bounds = path.bounds
      val pad = abs(vOffset) + paint.textSize + strokePad(paint)
      markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, pad)
    }
  }
}

private fun buildTextOnPathBlob(
  safeText: String,
  path: Path,
  hOffset: Float,
  vOffset: Float,
  font: Font,
): TextBlob? {
  val glyphs = font.getStringGlyphs(safeText)
  if (glyphs.isEmpty()) return null
  val widths = font.getWidths(glyphs)
  val visibleGlyphs = ArrayList<Short>(glyphs.size)
  val xforms = ArrayList<RSXform>(glyphs.size)
  PathMeasure(path, false).use { pm ->
    collectPathGlyphs(pm, glyphs, widths, hOffset, vOffset, visibleGlyphs, xforms)
  }
  return if (visibleGlyphs.isEmpty()) {
    null
  } else {
    TextBlob.makeFromRSXform(visibleGlyphs.toShortArray(), xforms.toTypedArray(), font)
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
  val length = pm.length
  if (length <= 0f) return
  var dist = hOffset
  for (i in glyphs.indices) {
    val advance = widths[i]
    val center = dist + advance * 0.5f
    val pos = if (center in 0f..length) pm.getPosition(center) else null
    val tan = if (pos != null) pm.getTangent(center) else null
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
  if (path.isEmpty) return
  withSkiaPaint(paint, bitmapResolver, paths::get) { skPaint ->
    activeCanvas.drawPath(path, skPaint)
  }
  val bounds = path.bounds
  markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, strokePad(paint))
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

private fun strokePad(paint: PaintState): Float =
  if (paint.style == PaintBundle.STYLE_FILL) {
    0f
  } else {
    val width = max(1f, paint.strokeWidth)
    val miter = max(1f, paint.strokeMiter)
    (width * miter * 0.5f).coerceAtMost(MAX_BLUR_SIGMA)
  }
