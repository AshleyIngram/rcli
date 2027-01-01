package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.ClipPath
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Shader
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

  companion object {
    /**
     * Returns a positive-area [FloatRect] with sorted edges (`left < right`, `top < bottom`), or
     * `null` when any coordinate is non-finite or the rectangle has zero width/height.
     */
    fun normalizedOrNull(left: Float, top: Float, right: Float, bottom: Float): FloatRect? {
      if (!allFinite(left, top, right, bottom) || left == right || top == bottom) return null
      return FloatRect(min(left, right), min(top, bottom), max(left, right), max(top, bottom))
    }
  }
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

internal class GraphicsLayerFrame(
  val surface: Surface,
  val width: Int,
  val height: Int,
  val isValid: Boolean,
  var attributes: Map<Int, Any> = emptyMap(),
)

private data class BlurPadEntry(val saveCount: Int, val devPadX: Float, val devPadY: Float)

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
  internal val shaderResolver: (Int) -> Shader?,
) : AutoCloseable {
  private val rootSurface: Surface
  private val graphicsLayerStack: ArrayDeque<GraphicsLayerFrame> = ArrayDeque()
  private val rootBlurPadStack: ArrayDeque<BlurPadEntry> = ArrayDeque()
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
      return activeCanvas.saveCount - rootSaveOffset
    }

  internal val activeCanvas: Canvas
    get() = graphicsLayerStack.lastOrNull()?.surface?.canvas ?: rootSurface.canvas

  internal val activeDeviceScale: Double
    get() = effectiveDeviceScale(activeCanvas.localToDeviceAsMatrix33)

  private val rootSaveOffset: Int
    get() = if (graphicsLayerStack.isEmpty()) 1 else 0

  /**
   * Creates a backend owning a dedicated [SkikoPathRegistry].
   *
   * When provided, [shaderResolver] must return a freshly allocated [Shader] per call; the backend
   * closes the returned [Shader] at the end of each draw operation.
   */
  constructor(
    width: Int,
    height: Int,
    bitmapResolver: (Int) -> DecodedBitmap? = { null },
    shaderResolver: (Int) -> Shader? = { null },
  ) : this(
    width = width,
    height = height,
    paths = SkikoPathRegistry(),
    ownsPaths = true,
    bitmapResolver = bitmapResolver,
    shaderResolver = shaderResolver,
  )

  /**
   * Creates a backend sharing an externally managed [sharedPaths] registry.
   *
   * When provided, [shaderResolver] must return a freshly allocated [Shader] per call; the backend
   * closes the returned [Shader] at the end of each draw operation.
   */
  constructor(
    width: Int,
    height: Int,
    sharedPaths: SkikoPathRegistry,
    bitmapResolver: (Int) -> DecodedBitmap? = { null },
    shaderResolver: (Int) -> Shader? = { null },
  ) : this(
    width = width,
    height = height,
    paths = sharedPaths,
    ownsPaths = false,
    bitmapResolver = bitmapResolver,
    shaderResolver = shaderResolver,
  )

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
    // Permanent sentinel save so root-level clips can always be unwound cleanly in clear().
    rootSurface.canvas.save()
  }

  /**
   * Resets transform, clip, and any abandoned graphics layers, then fills the root surface with
   * ARGB [argb].
   */
  fun clear(argb: Int = 0) {
    checkNotClosed()
    closeGraphicsLayerStack()
    rootBlurPadStack.clear()
    rootSurface.canvas.restoreToCount(1)
    rootSurface.canvas.resetMatrix()
    rootSurface.canvas.clear(argb)
    rootSurface.canvas.save()
    dirtyBounds = if ((argb ushr 24) == 0) null else PixelRect(0, 0, width, height)
  }

  /** Pushes the current transform and clip state and returns the prior save count. */
  fun save(): Int {
    checkNotClosed()
    return activeCanvas.save() - rootSaveOffset
  }

  /** Pops the top transform/clip state; safe no-op when already at root depth (`1`). */
  fun restore() {
    checkNotClosed()
    if (activeCanvas.saveCount > 1 + rootSaveOffset) {
      activeCanvas.restore()
      if (graphicsLayerStack.isEmpty()) {
        popBlurPadsAbove(rootSurface.canvas.saveCount)
      }
    }
  }

  /** Restores the active canvas to [count], clamped to `[1, saveCount]`. */
  fun restoreToCount(count: Int) {
    checkNotClosed()
    val maxCount = (activeCanvas.saveCount - rootSaveOffset).coerceAtLeast(1)
    activeCanvas.restoreToCount(count.coerceIn(1, maxCount) + rootSaveOffset)
    if (graphicsLayerStack.isEmpty()) {
      popBlurPadsAbove(rootSurface.canvas.saveCount)
    }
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
    var blurFilter: ImageFilter? = null
    var paint: Paint? = null
    return try {
      blurFilter = buildBlurFilter(blurRadiusX, blurRadiusY, FilterTileMode.CLAMP)
      paint = Paint()
      paint.setAlphaf(effectiveAlpha)
      paint.imageFilter = blurFilter
      val priorSave = activeCanvas.saveLayer(Canvas.SaveLayerRec(bounds = rect, paint = paint))
      if (blurFilter != null && graphicsLayerStack.isEmpty()) {
        rootBlurPadStack.addLast(
          computeSaveLayerBlurEntry(
            rootSurface.canvas.saveCount,
            rootSurface.canvas.localToDeviceAsMatrix33.mat,
            blurRadiusX,
            blurRadiusY,
          ),
        )
      }
      priorSave - rootSaveOffset
    } finally {
      paint?.close()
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
        val isRoot = graphicsLayerStack.isEmpty()
        val blurPadX =
          if (isRoot) {
            rootBlurPadStack.sumOf { it.devPadX.toDouble() }.coerceAtMost(MAX_DIRTY_PAD).toFloat()
          } else {
            0f
          }
        val blurPadY =
          if (isRoot) {
            rootBlurPadStack.sumOf { it.devPadY.toDouble() }.coerceAtMost(MAX_DIRTY_PAD).toFloat()
          } else {
            0f
          }
        val dirty = compositeGraphicsLayer(activeCanvas, frame, width, height, blurPadX, blurPadY)
        if (isRoot) {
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

  /** Idempotently disposes the root surface, any active offscreen layers, and owned paths. */
  override fun close() {
    if (closed) return
    closed = true
    closeGraphicsLayerStack()
    rootBlurPadStack.clear()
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
    var blurPadX = 0.0
    var blurPadY = 0.0
    for (entry in rootBlurPadStack) {
      blurPadX += entry.devPadX.toDouble()
      blurPadY += entry.devPadY.toDouble()
    }
    val rect =
      mapLocalBoundsToDevice(
        activeCanvas.localToDeviceAsMatrix33,
        Rect.makeLTRB(left - pad, top - pad, right + pad, bottom + pad),
        width,
        height,
        blurPadX.coerceAtMost(MAX_DIRTY_PAD).toFloat(),
        blurPadY.coerceAtMost(MAX_DIRTY_PAD).toFloat(),
      )
    mergeDirtyDeviceRect(rect)
  }

  internal fun markDirtyFull() {
    if (graphicsLayerStack.isEmpty()) {
      mergeDirtyDeviceRect(PixelRect(0, 0, width, height))
    }
  }

  internal fun mergeDirtyDeviceRect(rect: PixelRect?) {
    if (rect == null || rect.isEmpty) return
    dirtyBounds = dirtyBounds?.union(rect) ?: rect
  }

  private fun popBlurPadsAbove(currentSaveCount: Int) {
    while (rootBlurPadStack.isNotEmpty() && rootBlurPadStack.last().saveCount > currentSaveCount) {
      rootBlurPadStack.removeLast()
    }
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

private fun computeSaveLayerBlurEntry(
  saveCount: Int,
  mat: FloatArray,
  blurRadiusX: Float,
  blurRadiusY: Float,
): BlurPadEntry {
  val localPadX = blurRadiusX.coerceIn(0f, MAX_BLUR_SIGMA).toDouble() * 3.0 + 1.0
  val localPadY = blurRadiusY.coerceIn(0f, MAX_BLUR_SIGMA).toDouble() * 3.0 + 1.0
  val m0 = mat[0].toDouble()
  val m1 = mat[1].toDouble()
  val m3 = mat[3].toDouble()
  val m4 = mat[4].toDouble()
  val dot = abs(m0 * m1 + m3 * m4)
  val normSq = m0 * m0 + m1 * m1 + m3 * m3 + m4 * m4
  val det = abs(m0 * m4 - m1 * m3)
  val shearedOrSingular =
    !normSq.isFinite() ||
      !dot.isFinite() ||
      !det.isFinite() ||
      dot > 1e-4 * normSq ||
      dot > 1e-5 ||
      det < 1e-4 * normSq
  val rawX: Double
  val rawY: Double
  if (shearedOrSingular) {
    if (!det.isFinite() || det <= 0.0 || det < 0.05 * normSq) {
      rawX = MAX_DIRTY_PAD
      rawY = MAX_DIRTY_PAD
    } else {
      val maxLocalPad = max(localPadX, localPadY)
      val amp = (normSq / det).coerceAtLeast(1.0)
      rawX = ((abs(m0) + abs(m1)) * maxLocalPad + 3.0) * amp
      rawY = ((abs(m3) + abs(m4)) * maxLocalPad + 3.0) * amp
    }
  } else {
    rawX = abs(m0) * localPadX + abs(m1) * localPadY + 3.0
    rawY = abs(m3) * localPadX + abs(m4) * localPadY + 3.0
  }
  val maxPad = MAX_DIRTY_PAD.toFloat()
  val devPadX = if (rawX.isFinite()) rawX.coerceAtMost(MAX_DIRTY_PAD).toFloat() else maxPad
  val devPadY = if (rawY.isFinite()) rawY.coerceAtMost(MAX_DIRTY_PAD).toFloat() else maxPad
  return BlurPadEntry(saveCount, devPadX, devPadY)
}

internal fun mapLocalBoundsToDevice(
  matrix: Matrix33,
  localBounds: Rect,
  surfaceWidth: Int,
  surfaceHeight: Int,
  extraDevicePadX: Float = 0f,
  extraDevicePadY: Float = 0f,
): PixelRect? {
  val l = localBounds.left
  val t = localBounds.top
  val r = localBounds.right
  val b = localBounds.bottom
  val m = matrix.mat
  if (!allFinite(l, t, r, b, m[0], m[1], m[2], m[3], m[4], m[5])) return null
  val m0 = m[0].toDouble()
  val m1 = m[1].toDouble()
  val m2 = m[2].toDouble()
  val m3 = m[3].toDouble()
  val m4 = m[4].toDouble()
  val m5 = m[5].toDouble()
  val ld = l.toDouble()
  val td = t.toDouble()
  val rd = r.toDouble()
  val bd = b.toDouble()
  val xs =
    doubleArrayOf(
      m0 * ld + m1 * td + m2,
      m0 * rd + m1 * td + m2,
      m0 * ld + m1 * bd + m2,
      m0 * rd + m1 * bd + m2,
    )
  val ys =
    doubleArrayOf(
      m3 * ld + m4 * td + m5,
      m3 * rd + m4 * td + m5,
      m3 * ld + m4 * bd + m5,
      m3 * rd + m4 * bd + m5,
    )
  if (xs.any { !it.isFinite() } || ys.any { !it.isFinite() }) return null
  val padX =
    if (extraDevicePadX.isFinite() && extraDevicePadX > 0f) extraDevicePadX.toDouble() else 0.0
  val padY =
    if (extraDevicePadY.isFinite() && extraDevicePadY > 0f) extraDevicePadY.toDouble() else 0.0
  val maxW = surfaceWidth.toDouble()
  val maxH = surfaceHeight.toDouble()
  val minX = floor((xs.min() - 1.0 - padX).coerceIn(0.0, maxW)).toInt()
  val minY = floor((ys.min() - 1.0 - padY).coerceIn(0.0, maxH)).toInt()
  val maxX = ceil((xs.max() + 1.0 + padX).coerceIn(0.0, maxW)).toInt()
  val maxY = ceil((ys.max() + 1.0 + padY).coerceIn(0.0, maxH)).toInt()
  return if (minX < maxX && minY < maxY) PixelRect(minX, minY, maxX, maxY) else null
}
