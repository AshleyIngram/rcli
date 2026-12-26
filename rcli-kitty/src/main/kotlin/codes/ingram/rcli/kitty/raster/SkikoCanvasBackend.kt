package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.ClipPath
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** Half-open integer pixel rectangle `[left, right) x [top, bottom)`. */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
  /** Rectangle width clamped to `0` when empty. */
  val width: Int
    get() =
      if (left >= right) {
        0
      } else {
        (right.toLong() - left.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
      }

  /** Rectangle height clamped to `0` when empty. */
  val height: Int
    get() =
      if (top >= bottom) {
        0
      } else {
        (bottom.toLong() - top.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
      }

  /** Whether this rectangle covers zero pixels. */
  val isEmpty: Boolean
    get() = left >= right || top >= bottom

  /** Returns the smallest rectangle containing both `this` and [other]. */
  fun union(other: PixelRect): PixelRect =
    when {
      isEmpty -> other
      other.isEmpty -> this
      else ->
        PixelRect(
          min(left, other.left),
          min(top, other.top),
          max(right, other.right),
          max(bottom, other.bottom),
        )
    }

  /** Returns the overlapping pixel rectangle, or an empty rectangle when disjoint. */
  fun intersect(other: PixelRect): PixelRect {
    val l = max(left, other.left)
    val t = max(top, other.top)
    val r = min(right, other.right)
    val b = min(bottom, other.bottom)
    return if (l < r && t < b) PixelRect(l, t, r, b) else PixelRect(0, 0, 0, 0)
  }
}

/** Floating-point rectangle `[left, right) x [top, bottom)`. */
data class FloatRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  /** Whether all coordinates are finite and define a positive area. */
  val isValid: Boolean
    get() = allFinite(left, top, right, bottom) && right > left && bottom > top
}

/** Per-corner radii for rounded rectangle clipping (negative values clamp to `0f`). */
data class CornerRadii(
  val topStart: Float,
  val topEnd: Float,
  val bottomEnd: Float,
  val bottomStart: Float,
)

/** Pure-Kotlin triangle mesh payload for `DRAW_MESH_2D`. */
data class Mesh2D(
  val vertices: FloatArray,
  val uvs: FloatArray? = null,
  val colors: IntArray? = null,
  val indices: IntArray? = null,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is Mesh2D) return false
    return vertices.contentEquals(other.vertices) &&
      nullableFloatArrayEquals(uvs, other.uvs) &&
      nullableIntArrayEquals(colors, other.colors) &&
      nullableIntArrayEquals(indices, other.indices)
  }

  override fun hashCode(): Int {
    var result = vertices.contentHashCode()
    result = 31 * result + (uvs?.contentHashCode() ?: 0)
    result = 31 * result + (colors?.contentHashCode() ?: 0)
    result = 31 * result + (indices?.contentHashCode() ?: 0)
    return result
  }
}

private fun nullableFloatArrayEquals(a: FloatArray?, b: FloatArray?): Boolean =
  if (a == null || b == null) a === b else a.contentEquals(b)

private fun nullableIntArrayEquals(a: IntArray?, b: IntArray?): Boolean =
  if (a == null || b == null) a === b else a.contentEquals(b)

private class GraphicsLayerFrame(
  val surface: Surface,
  val width: Int,
  val height: Int,
  val isValid: Boolean,
  var attributes: Map<Int, Any> = emptyMap(),
)

/**
 * Headless CPU Skia rasterizer for `:rcli-kitty`.
 *
 * Exposes pure-Kotlin geometry and pixel types with deterministic native disposal and guaranteed
 * cross-platform `RGBA_8888 UNPREMUL` readback.
 */
class SkikoCanvasBackend
private constructor(
  val width: Int,
  val height: Int,
  val paths: SkikoPathRegistry,
  private val ownsPaths: Boolean,
  internal val bitmapResolver: (Int) -> DecodedBitmap?,
) : AutoCloseable {
  private val rootSurface: Surface
  private val graphicsLayerStack: ArrayDeque<GraphicsLayerFrame> = ArrayDeque()
  private var closed: Boolean = false

  /** Tight pixel bounding box touched on the root surface since the last [clear]. */
  var dirtyBounds: PixelRect? = null
    private set

  /** Whether [close] has been invoked on this backend. */
  val isClosed: Boolean
    get() = closed

  /** Current save stack depth on the active canvas (`1` at root). */
  val saveCount: Int
    get() {
      checkNotClosed()
      return activeCanvas.saveCount
    }

  internal val activeCanvas: Canvas
    get() = graphicsLayerStack.lastOrNull()?.surface?.canvas ?: rootSurface.canvas

  /** Creates a backend owning a dedicated [SkikoPathRegistry]. */
  constructor(
    width: Int,
    height: Int,
    bitmapResolver: (Int) -> DecodedBitmap? = { null },
  ) : this(width, height, SkikoPathRegistry(), ownsPaths = true, bitmapResolver = bitmapResolver)

  /** Creates a backend sharing an externally managed [sharedPaths] registry. */
  constructor(
    width: Int,
    height: Int,
    sharedPaths: SkikoPathRegistry,
    bitmapResolver: (Int) -> DecodedBitmap? = { null },
  ) : this(width, height, sharedPaths, ownsPaths = false, bitmapResolver = bitmapResolver)

  init {
    require(width in 1..MAX_SURFACE_DIMENSION) {
      "width must be in 1..$MAX_SURFACE_DIMENSION, was $width"
    }
    require(height in 1..MAX_SURFACE_DIMENSION) {
      "height must be in 1..$MAX_SURFACE_DIMENSION, was $height"
    }
    require(width.toLong() * height.toLong() <= MAX_SURFACE_PIXELS) {
      "surface ${width}x$height exceeds maximum pixel count $MAX_SURFACE_PIXELS"
    }
    check(!paths.isClosed) { "shared SkikoPathRegistry is closed" }
    rootSurface = Surface.makeRasterN32Premul(width, height)
    rootSurface.canvas.clear(0)
  }

  /**
   * Resets transform, clip, and any abandoned graphics layers, then fills the root surface with
   * ARGB [argb].
   */
  fun clear(argb: Int = 0) {
    checkNotClosed()
    closeGraphicsLayerStack()
    rootSurface.canvas.restoreToCount(1)
    rootSurface.canvas.resetMatrix()
    rootSurface.canvas.clear(argb)
    dirtyBounds = if ((argb ushr 24) == 0) null else PixelRect(0, 0, width, height)
  }

  /** Pushes the current transform and clip state and returns the prior save count. */
  fun save(): Int {
    checkNotClosed()
    return activeCanvas.save()
  }

  /** Pops the top transform/clip state; safe no-op when already at root depth (`1`). */
  fun restore() {
    checkNotClosed()
    if (activeCanvas.saveCount > 1) {
      activeCanvas.restore()
    }
  }

  /** Restores the active canvas to [count], clamped to at least `1`. */
  fun restoreToCount(count: Int) {
    checkNotClosed()
    activeCanvas.restoreToCount(count.coerceAtLeast(1))
  }

  /** Replaces the active canvas transform matrix with [matrix]. */
  fun setMatrix(matrix: Matrix2D) {
    checkNotClosed()
    activeCanvas.setMatrix(matrix.toMatrix33())
  }

  /** Post-concatenates [matrix] onto the active canvas transform. */
  fun concatMatrix(matrix: Matrix2D) {
    checkNotClosed()
    activeCanvas.concat(matrix.toMatrix33())
  }

  /** Clips the active canvas to the axis-aligned rectangle `[left, right) x [top, bottom)`. */
  fun clipRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    difference: Boolean = false,
  ) {
    checkNotClosed()
    if (!allFinite(left, top, right, bottom)) return
    if (right <= left || bottom <= top) {
      if (!difference) {
        activeCanvas.clipRect(Rect.makeLTRB(0f, 0f, 0f, 0f), ClipMode.INTERSECT, false)
      }
      return
    }
    val mode = if (difference) ClipMode.DIFFERENCE else ClipMode.INTERSECT
    activeCanvas.clipRect(Rect.makeLTRB(left, top, right, bottom), mode, true)
  }

  /** Clips the active canvas to a rounded rectangle with clockwise `(TL, TR, BR, BL)` radii. */
  fun clipRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radii: CornerRadii,
    difference: Boolean = false,
  ) {
    checkNotClosed()
    val finite =
      allFinite(
        left,
        top,
        right,
        bottom,
        radii.topStart,
        radii.topEnd,
        radii.bottomEnd,
        radii.bottomStart,
      )
    if (!finite) return
    if (right <= left || bottom <= top) {
      if (!difference) {
        activeCanvas.clipRect(Rect.makeLTRB(0f, 0f, 0f, 0f), ClipMode.INTERSECT, false)
      }
      return
    }
    val tl = radii.topStart.coerceAtLeast(0f)
    val tr = radii.topEnd.coerceAtLeast(0f)
    val br = radii.bottomEnd.coerceAtLeast(0f)
    val bl = radii.bottomStart.coerceAtLeast(0f)
    val rrect =
      RRect.makeComplexLTRB(left, top, right, bottom, floatArrayOf(tl, tl, tr, tr, br, br, bl, bl))
    val mode = if (difference) ClipMode.DIFFERENCE else ClipMode.INTERSECT
    activeCanvas.clipRRect(rrect, mode, true)
  }

  /** Clips the active canvas using compiled path [pathId] and RemoteCompose [regionOp]. */
  fun clipPath(pathId: Int, regionOp: Int = ClipPath.INTERSECT) {
    checkNotClosed()
    val path = paths.get(pathId) ?: return
    val mode = if (regionOp == ClipPath.DIFFERENCE) ClipMode.DIFFERENCE else ClipMode.INTERSECT
    activeCanvas.clipPath(path, mode, true)
  }

  /**
   * Saves an offscreen compositing layer with optional [bounds], clamped [alpha], and optional
   * positive finite Gaussian blur (`[blurRadiusX]`, `[blurRadiusY]`).
   */
  fun saveLayer(
    bounds: FloatRect? = null,
    alpha: Float = 1f,
    blurRadiusX: Float = 0f,
    blurRadiusY: Float = 0f,
  ): Int {
    checkNotClosed()
    val rect =
      when {
        bounds == null -> null
        bounds.isValid -> Rect.makeLTRB(bounds.left, bounds.top, bounds.right, bounds.bottom)
        allFinite(bounds.left, bounds.top, bounds.right, bounds.bottom) ->
          Rect.makeLTRB(0f, 0f, 0f, 0f)
        else -> null
      }
    val effectiveAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
    val blurFilter = buildBlurFilter(blurRadiusX, blurRadiusY, FilterTileMode.CLAMP)
    val paint = Paint()
    return try {
      paint.setAlphaf(effectiveAlpha)
      paint.imageFilter = blurFilter
      if (blurFilter != null && bounds != null && bounds.isValid) {
        val blurPad = max(blurRadiusX, blurRadiusY).coerceAtMost(MAX_BLUR_SIGMA) * 3f
        markDirtyLocalRect(bounds.left, bounds.top, bounds.right, bounds.bottom, blurPad)
      }
      activeCanvas.saveLayer(Canvas.SaveLayerRec(bounds = rect, paint = paint))
    } finally {
      paint.close()
      blurFilter?.close()
    }
  }

  /** Pushes an offscreen `GraphicsLayer` surface onto the layer stack. */
  fun startGraphicsLayer(layerWidth: Int, layerHeight: Int) {
    checkNotClosed()
    val valid =
      layerWidth in 1..MAX_SURFACE_DIMENSION &&
        layerHeight in 1..MAX_SURFACE_DIMENSION &&
        layerWidth.toLong() * layerHeight.toLong() <= MAX_SURFACE_PIXELS
    val allocW = if (valid) layerWidth else 1
    val allocH = if (valid) layerHeight else 1
    val surface = Surface.makeRasterN32Premul(allocW, allocH)
    surface.canvas.clear(0)
    graphicsLayerStack.addLast(GraphicsLayerFrame(surface, allocW, allocH, isValid = valid))
  }

  /** Records `GraphicsLayerModifierOperation` attributes for the active graphics layer. */
  fun setGraphicsLayer(attributes: Map<Int, Any>) {
    checkNotClosed()
    val top = graphicsLayerStack.lastOrNull() ?: return
    top.attributes = HashMap(attributes)
  }

  /** Pops, composites, and disposes the active graphics layer; safe no-op if stack is empty. */
  fun endGraphicsLayer() {
    checkNotClosed()
    val frame = graphicsLayerStack.removeLastOrNull() ?: return
    try {
      if (frame.isValid) {
        val dirty =
          compositeGraphicsLayer(
            activeCanvas,
            frame.surface,
            frame.width,
            frame.height,
            frame.attributes,
            width,
            height,
          )
        if (graphicsLayerStack.isEmpty()) {
          mergeDirtyDeviceRect(dirty)
        }
      }
    } finally {
      frame.surface.close()
    }
  }

  /**
   * Reads [region] from the root surface as exact `RGBA_8888 UNPREMUL` bytes (`width * height *
   * 4`), independent of the host platform's native N32 byte order.
   */
  fun readRgbaRegion(region: PixelRect = PixelRect(0, 0, width, height)): ByteArray {
    checkNotClosed()
    val validRegion =
      region.left >= 0 &&
        region.top >= 0 &&
        region.right > region.left &&
        region.bottom > region.top &&
        region.right <= width &&
        region.bottom <= height
    require(validRegion) { "region $region out of bounds for ${width}x$height surface" }
    val info = ImageInfo(region.width, region.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    return Bitmap().use { bitmap ->
      check(bitmap.allocPixels(info)) {
        "Failed to allocate ${region.width}x${region.height} RGBA bitmap"
      }
      check(rootSurface.readPixels(bitmap, region.left, region.top)) {
        "Surface.readPixels failed for $region"
      }
      checkNotNull(bitmap.readPixels(info, region.width * 4, 0, 0)) {
        "Bitmap.readPixels returned null for $region"
      }
    }
  }

  /** Extracts [region] as a content-hashed [GraphicsLayer] positioned at [bounds]. */
  fun toGraphicsLayer(id: Int, zIndex: Int, bounds: CellRect, region: PixelRect): GraphicsLayer {
    val pixels = readRgbaRegion(region)
    val hash = fnv1a64(pixels)
    return GraphicsLayer(id, zIndex, bounds, region.width, region.height, hash, pixels)
  }

  /** Encodes the full root surface as an in-memory PNG byte array. */
  fun encodePng(): ByteArray {
    checkNotClosed()
    return rootSurface.makeImageSnapshot().use { image ->
      val data = checkNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encoding failed" }
      data.use { it.bytes }
    }
  }

  /** Idempotently disposes the root surface, any active offscreen layers, and owned paths. */
  override fun close() {
    if (closed) return
    closed = true
    closeGraphicsLayerStack()
    rootSurface.close()
    if (ownsPaths) {
      paths.close()
    }
  }

  internal fun checkNotClosed() {
    check(!closed) { "SkikoCanvasBackend is closed" }
  }

  internal fun markDirtyLocalRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    localPad: Float = 0f,
  ) {
    if (graphicsLayerStack.isNotEmpty()) return
    val pad = if (localPad.isFinite() && localPad > 0f) localPad else 0f
    val rect =
      mapLocalBoundsToDevice(
        activeCanvas.localToDeviceAsMatrix33,
        left - pad,
        top - pad,
        right + pad,
        bottom + pad,
        width,
        height,
      )
    mergeDirtyDeviceRect(rect)
  }

  internal fun mergeDirtyDeviceRect(rect: PixelRect?) {
    if (rect == null || rect.isEmpty) return
    dirtyBounds = dirtyBounds?.union(rect) ?: rect
  }

  private fun closeGraphicsLayerStack() {
    while (graphicsLayerStack.isNotEmpty()) {
      graphicsLayerStack.removeLast().surface.close()
    }
  }

  companion object {
    /** Maximum allowed surface width or height in pixels. */
    const val MAX_SURFACE_DIMENSION: Int = 16_384

    /** Maximum allowed total pixel count (`8192 x 8192` = 256 MiB RGBA8888). */
    const val MAX_SURFACE_PIXELS: Long = 67_108_864L

    private const val FNV_OFFSET_BASIS: Long = -3750763034362895579L
    private const val FNV_PRIME: Long = 1099511628211L

    private fun fnv1a64(bytes: ByteArray): Long {
      var hash = FNV_OFFSET_BASIS
      for (b in bytes) {
        hash = (hash xor (b.toLong() and 0xFFL)) * FNV_PRIME
      }
      return hash
    }
  }
}

internal fun allFinite(vararg values: Float): Boolean = values.all { it.isFinite() }

internal fun mapLocalBoundsToDevice(
  matrix: Matrix33,
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
  surfaceWidth: Int,
  surfaceHeight: Int,
): PixelRect? {
  if (!allFinite(left, top, right, bottom)) return null
  val m = matrix.mat
  val xs =
    floatArrayOf(
      m[0] * left + m[1] * top + m[2],
      m[0] * right + m[1] * top + m[2],
      m[0] * left + m[1] * bottom + m[2],
      m[0] * right + m[1] * bottom + m[2],
    )
  val ys =
    floatArrayOf(
      m[3] * left + m[4] * top + m[5],
      m[3] * right + m[4] * top + m[5],
      m[3] * left + m[4] * bottom + m[5],
      m[3] * right + m[4] * bottom + m[5],
    )
  if (xs.any { !it.isFinite() } || ys.any { !it.isFinite() }) return null
  val minX = floor(xs.min().toDouble() - 1.0).toInt().coerceIn(0, surfaceWidth)
  val minY = floor(ys.min().toDouble() - 1.0).toInt().coerceIn(0, surfaceHeight)
  val maxX = ceil(xs.max().toDouble() + 1.0).toInt().coerceIn(0, surfaceWidth)
  val maxY = ceil(ys.max().toDouble() + 1.0).toInt().coerceIn(0, surfaceHeight)
  return if (minX < maxX && minY < maxY) PixelRect(minX, minY, maxX, maxY) else null
}
