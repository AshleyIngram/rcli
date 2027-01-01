package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation as GlOp
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.raster.CornerRadii
import codes.ingram.rcli.kitty.raster.MAX_BLUR_SIGMA
import codes.ingram.rcli.kitty.raster.PixelRect
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.SkikoPathRegistry
import codes.ingram.rcli.kitty.raster.mapLocalBoundsToDevice
import codes.ingram.rcli.kitty.raster.toMatrix33
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Path
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface

/** Dual z-order compositing planes relative to native terminal text cells. */
internal enum class LayerPlane {
  /** Composites behind native terminal text (`zIndex < 0`). */
  BACKGROUND,

  /** Composites above native terminal text (`zIndex >= 0`). */
  FOREGROUND,
}

/**
 * Replayable clip command recorded so lazily allocated Skiko planes start with exact clip state.
 */
internal sealed interface RecordedClip {
  data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) :
    RecordedClip

  data class RoundRect(val width: Float, val height: Float, val radii: CornerRadii) : RecordedClip

  data class Path(val pathId: Int, val regionOp: Int) : RecordedClip
}

private class StampedClip(
  val matrix: Matrix2D,
  val clip: RecordedClip,
  val pathSnapshotBytes: ByteArray? = null,
)

private class OffscreenLayerEntry(
  val backend: SkikoCanvasBackend,
  val width: Int,
  val height: Int,
  val isValid: Boolean,
  val parentMatrix: Matrix2D,
  var attributes: Map<Int, Any> = emptyMap(),
)

/**
 * Dual-plane Skiko graphics compositor that splits vector/bitmap draws behind (`z = -10`) and above
 * (`z = +10`) native terminal text cells using per-cell overlap masks.
 *
 * Skiko surfaces are lazily allocated on first draw to each plane and replayed with exact active
 * clip and matrix state (including immutable path clip snapshots), ensuring text-only frames
 * allocate zero native surfaces. Offscreen `GraphicsLayer`s render into isolated surfaces and defer
 * plane selection until [endGraphicsLayer] so layer transforms and blur route to the true z-plane.
 *
 * When provided, [shaderResolver] must return a freshly allocated [Shader] per call; each backend
 * closes the returned [Shader] after completing the draw operation.
 */
class HybridLayerCompositor(
  val metrics: TerminalMetrics,
  private val bitmapResolver: (Int) -> DecodedBitmap? = { null },
  private val shaderResolver: (Int) -> Shader? = { null },
) : AutoCloseable {
  /** Shared compiled path registry used by both background and foreground Skiko planes. */
  val paths: SkikoPathRegistry = SkikoPathRegistry()

  /** Raster surface width in pixels derived from [metrics]. */
  val surfaceWidth: Int =
    metrics.viewportPixelWidth.roundToInt().coerceIn(1, SkikoCanvasBackend.MAX_SURFACE_DIMENSION)

  /** Raster surface height in pixels derived from [metrics]. */
  val surfaceHeight: Int =
    metrics.viewportPixelHeight.roundToInt().coerceIn(1, SkikoCanvasBackend.MAX_SURFACE_DIMENSION)

  private var backgroundBackend: SkikoCanvasBackend? = null
  private var foregroundBackend: SkikoCanvasBackend? = null
  private val textMask: BooleanArray = BooleanArray(metrics.columns * metrics.rows)
  private val foregroundMask: BooleanArray = BooleanArray(metrics.columns * metrics.rows)
  private val clipFrames: ArrayDeque<MutableList<StampedClip>> =
    ArrayDeque<MutableList<StampedClip>>().apply { addLast(mutableListOf()) }
  private val nonRectClipStack: ArrayDeque<Int> = ArrayDeque()
  private var nonRectClipCount: Int = 0
  private val offscreenLayers: ArrayDeque<OffscreenLayerEntry> = ArrayDeque()
  internal val offscreenBitmaps: OffscreenBitmapManager =
    OffscreenBitmapManager(paths, bitmapResolver, shaderResolver)
  private var flushed: Boolean = false
  private var closed: Boolean = false

  init {
    require(
      surfaceWidth.toLong() * surfaceHeight.toLong() <= SkikoCanvasBackend.MAX_SURFACE_PIXELS,
    ) {
      "surface ${surfaceWidth}x$surfaceHeight exceeds maximum pixel count " +
        "${SkikoCanvasBackend.MAX_SURFACE_PIXELS}"
    }
  }

  /** Whether the background Skiko plane has been allocated for the current lifecycle. */
  val hasBackgroundBackend: Boolean
    get() = backgroundBackend != null

  /** Whether the foreground Skiko plane has been allocated for the current lifecycle. */
  val hasForegroundBackend: Boolean
    get() = foregroundBackend != null

  /** Whether any active clip on the root stack is non-rectangular (rounded, path, or rotated). */
  val hasNonRectClip: Boolean
    get() = nonRectClipCount > 0

  /** Whether a `GraphicsLayer` or `DRAW_TO_BITMAP` offscreen capture is currently active. */
  val isInsideGraphicsLayer: Boolean
    get() = offscreenLayers.isNotEmpty() || offscreenBitmaps.isActive

  private val activeOffscreenBackend: SkikoCanvasBackend?
    get() = offscreenLayers.lastOrNull()?.backend ?: offscreenBitmaps.activeBackend

  /** Whether [close] has been invoked. */
  val isClosed: Boolean
    get() = closed

  /** Marks [rect] as occupied by native terminal text cells. */
  fun markTextCells(rect: CellRect) {
    checkNotClosed()
    markMask(textMask, rect, metrics)
  }

  /** Returns `true` if any cell in [rect] is occupied by native terminal text. */
  fun overlapsText(rect: CellRect): Boolean = overlapsMask(textMask, rect, metrics)

  /** Returns `true` if any cell in [rect] is covered by a foreground (`z > 0`) graphic. */
  fun overlapsForeground(rect: CellRect): Boolean = overlapsMask(foregroundMask, rect, metrics)

  internal fun selectPlane(cellBounds: CellRect): LayerPlane =
    if (overlapsText(cellBounds) || overlapsForeground(cellBounds)) {
      LayerPlane.FOREGROUND
    } else {
      LayerPlane.BACKGROUND
    }

  internal fun draw(
    cellBounds: CellRect,
    currentMatrix: Matrix2D,
    forcePlane: LayerPlane? = null,
    block: (SkikoCanvasBackend) -> Unit,
  ) {
    checkNotClosed()
    val offscreen = activeOffscreenBackend
    if (offscreen != null) {
      offscreen.setMatrix(currentMatrix)
      block(offscreen)
      return
    }
    val plane = forcePlane ?: selectPlane(cellBounds)
    executeRootDraw(plane, cellBounds, currentMatrix, block)
  }

  /** Saves transform/clip state on the active root planes or active offscreen graphics layer. */
  fun save() {
    checkNotClosed()
    val offscreen = activeOffscreenBackend
    if (offscreen != null) {
      offscreen.save()
      return
    }
    clipFrames.addLast(mutableListOf())
    nonRectClipStack.addLast(nonRectClipCount)
    backgroundBackend?.save()
    foregroundBackend?.save()
  }

  /** Restores transform/clip state and synchronizes [restoredMatrix] across allocated planes. */
  fun restore(restoredMatrix: Matrix2D) {
    checkNotClosed()
    val offscreen = activeOffscreenBackend
    if (offscreen != null) {
      offscreen.restore()
      offscreen.setMatrix(restoredMatrix)
      return
    }
    if (clipFrames.size <= 1) return
    clipFrames.removeLast()
    nonRectClipCount = nonRectClipStack.removeLast()
    backgroundBackend?.let {
      it.restore()
      it.setMatrix(restoredMatrix)
    }
    foregroundBackend?.let {
      it.restore()
      it.setMatrix(restoredMatrix)
    }
  }

  /** Updates the active transform matrix on allocated planes or the active offscreen layer. */
  fun setMatrix(matrix: Matrix2D) {
    checkNotClosed()
    val offscreen = activeOffscreenBackend
    if (offscreen != null) {
      offscreen.setMatrix(matrix)
      return
    }
    backgroundBackend?.setMatrix(matrix)
    foregroundBackend?.setMatrix(matrix)
  }

  internal fun recordClip(clip: RecordedClip, matrix: Matrix2D, isNonRect: Boolean) {
    checkNotClosed()
    val offscreen = activeOffscreenBackend
    if (offscreen != null) {
      offscreen.setMatrix(matrix)
      applyClip(offscreen, clip)
      return
    }
    val snapshotBytes =
      if (clip is RecordedClip.Path) {
        paths.get(clip.pathId)?.serializeToBytes() ?: return
      } else {
        null
      }
    clipFrames.last().add(StampedClip(matrix, clip, snapshotBytes))
    if (isNonRect) nonRectClipCount++
    backgroundBackend?.let {
      it.setMatrix(matrix)
      applyClip(it, clip)
    }
    foregroundBackend?.let {
      it.setMatrix(matrix)
      applyClip(it, clip)
    }
  }

  /**
   * Begins an isolated offscreen `GraphicsLayer` capture; z-plane selection is deferred until
   * [endGraphicsLayer] so `setGraphicsLayer` transforms and blur route to the true plane.
   */
  fun startGraphicsLayer(w: Int, h: Int, parentMatrix: Matrix2D) {
    checkNotClosed()
    val valid =
      w in 1..SkikoCanvasBackend.MAX_SURFACE_DIMENSION &&
        h in 1..SkikoCanvasBackend.MAX_SURFACE_DIMENSION &&
        w.toLong() * h.toLong() <= SkikoCanvasBackend.MAX_SURFACE_PIXELS
    val allocW = if (valid) w else 1
    val allocH = if (valid) h else 1
    val offscreen = SkikoCanvasBackend(allocW, allocH, paths, bitmapResolver, shaderResolver)
    offscreenLayers.addLast(OffscreenLayerEntry(offscreen, allocW, allocH, valid, parentMatrix))
  }

  /** Updates `GraphicsLayerModifierOperation` attributes on the active offscreen layer. */
  fun setGraphicsLayer(attributes: Map<Int, Any>) {
    checkNotClosed()
    offscreenLayers.lastOrNull()?.attributes = HashMap(attributes)
  }

  /** Composites and disposes the active offscreen layer, restoring [restoredParentMatrix]. */
  fun endGraphicsLayer(restoredParentMatrix: Matrix2D) {
    checkNotClosed()
    val entry = offscreenLayers.removeLastOrNull() ?: return
    try {
      if (entry.isValid && entry.backend.dirtyBounds != null) compositeCompletedLayer(entry)
    } finally {
      entry.backend.close()
    }
    val parentOffscreen = activeOffscreenBackend
    if (parentOffscreen != null) {
      parentOffscreen.setMatrix(restoredParentMatrix)
    } else {
      backgroundBackend?.setMatrix(restoredParentMatrix)
      foregroundBackend?.setMatrix(restoredParentMatrix)
    }
  }

  /**
   * Idempotently flushes dirty background and foreground Skiko planes to [surface] as tightly
   * cropped, content-hashed `RGBA_8888 UNPREMUL` [GraphicsLayer]s.
   */
  fun flushTo(surface: TerminalSurfaceWriter) {
    checkNotClosed()
    if (flushed) return
    while (offscreenLayers.isNotEmpty()) {
      endGraphicsLayer(offscreenLayers.last().parentMatrix)
    }
    offscreenBitmaps.finishActiveTarget()
    emitLayerIfVisible(backgroundBackend, BACKGROUND_LAYER_ID, BACKGROUND_Z_INDEX, surface)
    emitLayerIfVisible(foregroundBackend, FOREGROUND_LAYER_ID, FOREGROUND_Z_INDEX, surface)
    flushed = true
  }

  /** Clears pixels, overlap masks, and clip state for the next frame while reusing surfaces. */
  fun reset() {
    checkNotClosed()
    closeOffscreenLayers()
    offscreenBitmaps.finishActiveTarget()
    backgroundBackend?.clear(0)
    foregroundBackend?.clear(0)
    textMask.fill(false)
    foregroundMask.fill(false)
    clipFrames.clear()
    clipFrames.addLast(mutableListOf())
    nonRectClipStack.clear()
    nonRectClipCount = 0
    flushed = false
  }

  /** Idempotently disposes allocated Skiko surfaces and the shared path registry. */
  override fun close() {
    if (closed) return
    closed = true
    closeOffscreenLayers()
    offscreenBitmaps.releaseAll()
    backgroundBackend?.close()
    backgroundBackend = null
    foregroundBackend?.close()
    foregroundBackend = null
    paths.close()
  }

  internal fun checkNotClosed() {
    check(!closed) { "HybridLayerCompositor is closed" }
  }

  private fun requireBackend(plane: LayerPlane, currentMatrix: Matrix2D): SkikoCanvasBackend {
    val existing = if (plane == LayerPlane.BACKGROUND) backgroundBackend else foregroundBackend
    if (existing != null) {
      existing.setMatrix(currentMatrix)
      return existing
    }
    val created =
      SkikoCanvasBackend(surfaceWidth, surfaceHeight, paths, bitmapResolver, shaderResolver)
    var committed = false
    try {
      replayClips(created, clipFrames, currentMatrix)
      if (plane == LayerPlane.BACKGROUND) {
        backgroundBackend = created
      } else {
        foregroundBackend = created
      }
      committed = true
      return created
    } finally {
      if (!committed) created.close()
    }
  }

  private fun releaseBackend(plane: LayerPlane) {
    if (plane == LayerPlane.BACKGROUND) {
      backgroundBackend?.close()
      backgroundBackend = null
    } else {
      foregroundBackend?.close()
      foregroundBackend = null
    }
  }

  private fun executeRootDraw(
    plane: LayerPlane,
    cellBounds: CellRect,
    currentMatrix: Matrix2D,
    block: (SkikoCanvasBackend) -> Unit,
  ) {
    val hadBackend =
      (if (plane == LayerPlane.BACKGROUND) backgroundBackend else foregroundBackend) != null
    val backend = requireBackend(plane, currentMatrix)
    block(backend)
    val dirtyAfter = backend.dirtyBounds
    if (dirtyAfter == null) {
      if (!hadBackend) releaseBackend(plane)
      return
    }
    if (plane == LayerPlane.FOREGROUND) {
      val gridBounds = CellRect(0, 0, metrics.columns, metrics.rows)
      val scanCells =
        unionCellRects(
          cellBounds.intersect(gridBounds),
          metrics.pixelRectToCellRect(dirtyAfter).intersect(gridBounds),
        )
      val markedAny =
        if (!scanCells.isEmpty) {
          val region = cellRectToPixelRect(scanCells)
          markNewlyVisibleForegroundCells(scanCells, region, backend.readRgbaRegion(region))
        } else {
          false
        }
      if (!hadBackend && !markedAny && !hasVisibleAlpha(backend.readRgbaRegion(dirtyAfter))) {
        releaseBackend(plane)
      }
    } else if (!hadBackend && !hasVisibleAlpha(backend.readRgbaRegion(dirtyAfter))) {
      releaseBackend(plane)
    }
  }

  private fun markNewlyVisibleForegroundCells(
    scanCells: CellRect,
    region: PixelRect,
    pixels: ByteArray,
  ): Boolean {
    var markedAny = false
    for (row in scanCells.top until scanCells.bottom) {
      val pyTop =
        floor(row.toDouble() * metrics.cellPixelHeight).toInt().coerceIn(region.top, region.bottom)
      val rawPyBottom =
        if (row + 1 >= metrics.rows) {
          surfaceHeight
        } else {
          ceil((row + 1).toDouble() * metrics.cellPixelHeight).toInt()
        }
      val pyBottom = rawPyBottom.coerceIn(pyTop, region.bottom)
      val rowOffset = row * metrics.columns
      for (col in scanCells.left until scanCells.right) {
        val index = rowOffset + col
        if (foregroundMask[index]) continue
        val pxLeft =
          floor(col.toDouble() * metrics.cellPixelWidth).toInt().coerceIn(region.left, region.right)
        val rawPxRight =
          if (col + 1 >= metrics.columns) {
            surfaceWidth
          } else {
            ceil((col + 1).toDouble() * metrics.cellPixelWidth).toInt()
          }
        val pxRight = rawPxRight.coerceIn(pxLeft, region.right)
        if (cellHasVisiblePixel(region, pxLeft, pyTop, pxRight, pyBottom, pixels)) {
          foregroundMask[index] = true
          markedAny = true
        }
      }
    }
    return markedAny
  }

  private fun activeRootClipDeviceBounds(): PixelRect? {
    if (clipFrames.all { it.isEmpty() }) {
      return PixelRect(0, 0, surfaceWidth, surfaceHeight)
    }
    return Surface.makeNull(surfaceWidth, surfaceHeight).use { nullSurface ->
      val canvas = nullSurface.canvas
      replayClipsOnCanvas(canvas, clipFrames, paths)
      canvas.resetMatrix()
      val bounds = canvas.localClipBounds
      if (bounds.isEmpty) {
        null
      } else {
        // SkCanvas::getLocalClipBounds outsets device clip bounds by 1px on each side for AA.
        val left = floor(bounds.left + 1f).toInt().coerceIn(0, surfaceWidth)
        val top = floor(bounds.top + 1f).toInt().coerceIn(0, surfaceHeight)
        val right = ceil(bounds.right - 1f).toInt().coerceIn(0, surfaceWidth)
        val bottom = ceil(bounds.bottom - 1f).toInt().coerceIn(0, surfaceHeight)
        if (left < right && top < bottom) PixelRect(left, top, right, bottom) else null
      }
    }
  }

  private fun compositeCompletedLayer(entry: OffscreenLayerEntry) {
    val alpha = floatAttr(entry.attributes, GlOp.ALPHA, 1f).coerceIn(0f, 1f)
    if (alpha <= 0f) return
    val scaleX = floatAttr(entry.attributes, GlOp.SCALE_X, 1f)
    val scaleY = floatAttr(entry.attributes, GlOp.SCALE_Y, 1f)
    if (scaleX == 0f || scaleY == 0f) return
    val rgba = entry.backend.readRgbaRegion()
    if (!hasVisibleAlpha(rgba)) return
    val parentOffscreen = activeOffscreenBackend
    if (parentOffscreen != null) {
      blitOffscreenLayer(parentOffscreen, entry, rgba)
    } else {
      compositeToRootPlane(entry, rgba)
    }
  }

  private fun compositeToRootPlane(entry: OffscreenLayerEntry, rgba: ByteArray) {
    val rawDeviceBounds =
      computeGraphicsLayerDeviceBounds(entry, surfaceWidth, surfaceHeight) ?: return
    val clipBounds = activeRootClipDeviceBounds() ?: return
    val deviceBounds = rawDeviceBounds.intersect(clipBounds)
    if (deviceBounds.isEmpty) return
    val finalCellBounds = metrics.pixelRectToCellRect(deviceBounds)
    if (finalCellBounds.isEmpty) return
    val plane = selectPlane(finalCellBounds)
    executeRootDraw(plane, finalCellBounds, entry.parentMatrix) { target ->
      blitOffscreenLayer(target, entry, rgba)
    }
  }

  private fun closeOffscreenLayers() {
    while (offscreenLayers.isNotEmpty()) offscreenLayers.removeLast().backend.close()
  }

  companion object {
    /** Stable layer ID for the behind-text (`z < 0`) graphics plane. */
    const val BACKGROUND_LAYER_ID: Int = 1

    /** Stable layer ID for the above-text (`z > 0`) graphics plane. */
    const val FOREGROUND_LAYER_ID: Int = 2

    /** Default z-index for the background plane (composites beneath native text). */
    const val BACKGROUND_Z_INDEX: Int = -10

    /** Default z-index for the foreground plane (composites above native text). */
    const val FOREGROUND_Z_INDEX: Int = 10
  }
}

private const val FNV_OFFSET_BASIS: Long = -3750763034362895579L
private const val FNV_PRIME: Long = 1099511628211L
private const val MIN_BLUR_SIGMA: Float = 1e-4f

private fun replayClips(
  backend: SkikoCanvasBackend,
  clipFrames: ArrayDeque<MutableList<StampedClip>>,
  currentMatrix: Matrix2D,
) {
  for (idx in clipFrames.indices) {
    if (idx > 0) backend.save()
    for (stamped in clipFrames[idx]) {
      backend.setMatrix(stamped.matrix)
      if (stamped.clip is RecordedClip.Path && stamped.pathSnapshotBytes != null) {
        applyPathSnapshotClip(backend, stamped.pathSnapshotBytes, stamped.clip.regionOp)
      } else {
        applyClip(backend, stamped.clip)
      }
    }
  }
  backend.setMatrix(currentMatrix)
}

private fun applyClip(backend: SkikoCanvasBackend, clip: RecordedClip) {
  when (clip) {
    is RecordedClip.Rect -> backend.clipRect(clip.left, clip.top, clip.right, clip.bottom)
    is RecordedClip.RoundRect -> backend.clipRoundRect(0f, 0f, clip.width, clip.height, clip.radii)
    is RecordedClip.Path -> backend.clipPath(clip.pathId, clip.regionOp)
  }
}

private fun replayClipsOnCanvas(
  canvas: Canvas,
  clipFrames: ArrayDeque<MutableList<StampedClip>>,
  paths: SkikoPathRegistry,
) {
  for (idx in clipFrames.indices) {
    if (idx > 0) canvas.save()
    for (stamped in clipFrames[idx]) {
      canvas.setMatrix(stamped.matrix.toMatrix33())
      applyClipToCanvas(canvas, stamped, paths)
    }
  }
}

private fun applyClipToCanvas(canvas: Canvas, stamped: StampedClip, paths: SkikoPathRegistry) {
  when (val clip = stamped.clip) {
    is RecordedClip.Rect -> {
      if (!allFinite(clip.left, clip.top, clip.right, clip.bottom)) return
      val empty = clip.right <= clip.left || clip.bottom <= clip.top
      val rect =
        if (empty) Rect.makeLTRB(0f, 0f, 0f, 0f)
        else Rect.makeLTRB(clip.left, clip.top, clip.right, clip.bottom)
      canvas.clipRect(rect, ClipMode.INTERSECT, !empty)
    }
    is RecordedClip.RoundRect -> {
      val r = clip.radii
      if (!allFinite(clip.width, clip.height, r.topStart, r.topEnd, r.bottomEnd, r.bottomStart)) {
        return
      }
      if (clip.width <= 0f || clip.height <= 0f) {
        canvas.clipRect(Rect.makeLTRB(0f, 0f, 0f, 0f), ClipMode.INTERSECT, false)
      } else {
        val tl = r.topStart.coerceAtLeast(0f)
        val tr = r.topEnd.coerceAtLeast(0f)
        val br = r.bottomEnd.coerceAtLeast(0f)
        val bl = r.bottomStart.coerceAtLeast(0f)
        val radii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
        canvas.clipRRect(
          RRect.makeComplexLTRB(0f, 0f, clip.width, clip.height, radii),
          ClipMode.INTERSECT,
          true,
        )
      }
    }
    is RecordedClip.Path -> {
      val mode =
        if (clip.regionOp == ClipPath.DIFFERENCE) ClipMode.DIFFERENCE else ClipMode.INTERSECT
      val bytes = stamped.pathSnapshotBytes
      if (bytes != null) {
        Path.makeFromBytes(bytes).use { snapshot -> canvas.clipPath(snapshot, mode, true) }
      } else {
        paths.get(clip.pathId)?.let { canvas.clipPath(it, mode, true) }
      }
    }
  }
}

private fun allFinite(vararg values: Float): Boolean = values.all { it.isFinite() }

private fun applyPathSnapshotClip(backend: SkikoCanvasBackend, bytes: ByteArray, regionOp: Int) {
  Path.makeFromBytes(bytes).use { snapshot ->
    val mode = if (regionOp == ClipPath.DIFFERENCE) ClipMode.DIFFERENCE else ClipMode.INTERSECT
    backend.activeCanvas.clipPath(snapshot, mode, true)
  }
}

private fun blitOffscreenLayer(
  target: SkikoCanvasBackend,
  entry: OffscreenLayerEntry,
  rgba: ByteArray,
) {
  target.setMatrix(entry.parentMatrix)
  target.startGraphicsLayer(entry.width, entry.height)
  try {
    val info = ImageInfo(entry.width, entry.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    Image.makeRaster(info, rgba, entry.width * 4).use { img ->
      target.activeCanvas.drawImage(img, 0f, 0f)
    }
    target.setGraphicsLayer(entry.attributes)
  } finally {
    target.endGraphicsLayer()
  }
}

private fun computeGraphicsLayerDeviceBounds(
  entry: OffscreenLayerEntry,
  surfaceWidth: Int,
  surfaceHeight: Int,
): PixelRect? {
  val attrs = entry.attributes
  val blurX = floatAttr(attrs, GlOp.BLUR_RADIUS_X, 0f)
  val blurY = floatAttr(attrs, GlOp.BLUR_RADIUS_Y, 0f)
  val activeBlur = isBlurActive(attrs, blurX, blurY)
  val blurPadX = if (activeBlur) blurX.coerceIn(0f, MAX_BLUR_SIGMA) * 3f + 1f else 0f
  val blurPadY = if (activeBlur) blurY.coerceIn(0f, MAX_BLUR_SIGMA) * 3f + 1f else 0f
  val blurDevicePad = if (activeBlur) 3f else 0f
  val combined = buildGraphicsLayerMatrix(entry.parentMatrix, entry.width, entry.height, attrs)
  val localBounds =
    Rect.makeLTRB(-blurPadX, -blurPadY, entry.width + blurPadX, entry.height + blurPadY)
  return mapLocalBoundsToDevice(
    combined,
    localBounds,
    surfaceWidth,
    surfaceHeight,
    blurDevicePad,
    blurDevicePad,
  )
}

private fun isBlurActive(attrs: Map<Int, Any>, blurX: Float, blurY: Float): Boolean {
  val hasBlur =
    when (val v = attrs[GlOp.HAS_BLUR]) {
      is Boolean -> v
      is Number -> v.toInt() != 0
      else -> false
    }
  return hasBlur &&
    blurX >= 0f &&
    blurY >= 0f &&
    (blurX.coerceAtMost(MAX_BLUR_SIGMA) > MIN_BLUR_SIGMA ||
      blurY.coerceAtMost(MAX_BLUR_SIGMA) > MIN_BLUR_SIGMA)
}

private fun buildGraphicsLayerMatrix(
  parentMatrix: Matrix2D,
  width: Int,
  height: Int,
  attrs: Map<Int, Any>,
): Matrix33 {
  val sx = floatAttr(attrs, GlOp.SCALE_X, 1f)
  val sy = floatAttr(attrs, GlOp.SCALE_Y, 1f)
  val rotZ = floatAttr(attrs, GlOp.ROTATION_Z, 0f)
  val ox = floatAttr(attrs, GlOp.TRANSFORM_ORIGIN_X, 0.5f)
  val oy = floatAttr(attrs, GlOp.TRANSFORM_ORIGIN_Y, 0.5f)
  val tx = floatAttr(attrs, GlOp.TRANSLATION_X, 0f)
  val ty = floatAttr(attrs, GlOp.TRANSLATION_Y, 0f)
  var combined = parentMatrix.toMatrix33()
  combined = combined.makeConcat(Matrix33.makeTranslate(tx + ox * width, ty + oy * height))
  if (rotZ != 0f) combined = combined.makeConcat(Matrix33.makeRotate(rotZ))
  if (sx != 1f || sy != 1f) combined = combined.makeConcat(Matrix33.makeScale(sx, sy))
  return combined.makeConcat(Matrix33.makeTranslate(-ox * width, -oy * height))
}

private fun floatAttr(attrs: Map<Int, Any>, key: Int, default: Float): Float {
  val value = (attrs[key] as? Number)?.toFloat() ?: return default
  return if (value.isFinite()) value else default
}

private fun TerminalMetrics.pixelRectToCellRect(rect: PixelRect): CellRect =
  pxRectToCellRect(
    rect.left.toFloat(),
    rect.top.toFloat(),
    rect.right.toFloat(),
    rect.bottom.toFloat(),
  )

private fun HybridLayerCompositor.emitLayerIfVisible(
  backend: SkikoCanvasBackend?,
  id: Int,
  zIndex: Int,
  surface: TerminalSurfaceWriter,
) {
  val dirty = backend?.dirtyBounds ?: return
  val cellRect = metrics.pixelRectToCellRect(dirty)
  if (cellRect.isEmpty) return
  val cropRect = cellRectToPixelRect(cellRect)
  val pixels = backend.readRgbaRegion(cropRect)
  if (!hasVisibleAlpha(pixels)) return
  surface.addGraphicsLayer(
    GraphicsLayer(
      id = id,
      zIndex = zIndex,
      bounds = cellRect,
      pixelWidth = cropRect.width,
      pixelHeight = cropRect.height,
      contentHash = fnv1a64(pixels),
      rgbaPixels = pixels,
    ),
  )
}

private fun cellHasVisiblePixel(
  region: PixelRect,
  pxLeft: Int,
  pyTop: Int,
  pxRight: Int,
  pyBottom: Int,
  pixels: ByteArray,
): Boolean {
  val width = region.width
  for (y in pyTop until pyBottom) {
    val rowStart = (y - region.top) * width
    for (x in pxLeft until pxRight) {
      val alphaOff = (rowStart + (x - region.left)) * 4 + 3
      if (pixels[alphaOff].toInt() != 0) return true
    }
  }
  return false
}

private fun unionCellRects(a: CellRect, b: CellRect): CellRect =
  when {
    a.isEmpty -> b
    b.isEmpty -> a
    else ->
      CellRect(
        left = minOf(a.left, b.left),
        top = minOf(a.top, b.top),
        right = maxOf(a.right, b.right),
        bottom = maxOf(a.bottom, b.bottom),
      )
  }

private fun HybridLayerCompositor.cellRectToPixelRect(cellRect: CellRect): PixelRect {
  val cropLeft =
    floor(cellRect.left.toDouble() * metrics.cellPixelWidth).toInt().coerceIn(0, surfaceWidth - 1)
  val cropTop =
    floor(cellRect.top.toDouble() * metrics.cellPixelHeight).toInt().coerceIn(0, surfaceHeight - 1)
  val rawRight =
    if (cellRect.right >= metrics.columns) {
      surfaceWidth
    } else {
      ceil(cellRect.right.toDouble() * metrics.cellPixelWidth).toInt()
    }
  val rawBottom =
    if (cellRect.bottom >= metrics.rows) {
      surfaceHeight
    } else {
      ceil(cellRect.bottom.toDouble() * metrics.cellPixelHeight).toInt()
    }
  val cropRight = rawRight.coerceIn(cropLeft + 1, surfaceWidth)
  val cropBottom = rawBottom.coerceIn(cropTop + 1, surfaceHeight)
  return PixelRect(cropLeft, cropTop, cropRight, cropBottom)
}

private fun markMask(mask: BooleanArray, rect: CellRect, metrics: TerminalMetrics) {
  val clamped = rect.intersect(CellRect(0, 0, metrics.columns, metrics.rows))
  if (clamped.isEmpty) return
  for (row in clamped.top until clamped.bottom) {
    val rowOffset = row * metrics.columns
    for (col in clamped.left until clamped.right) mask[rowOffset + col] = true
  }
}

private fun overlapsMask(mask: BooleanArray, rect: CellRect, metrics: TerminalMetrics): Boolean {
  val clamped = rect.intersect(CellRect(0, 0, metrics.columns, metrics.rows))
  if (clamped.isEmpty) return false
  for (row in clamped.top until clamped.bottom) {
    val rowOffset = row * metrics.columns
    for (col in clamped.left until clamped.right) {
      if (mask[rowOffset + col]) return true
    }
  }
  return false
}

private fun hasVisibleAlpha(rgbaPixels: ByteArray): Boolean {
  var i = 3
  while (i < rgbaPixels.size) {
    if (rgbaPixels[i].toInt() != 0) return true
    i += 4
  }
  return false
}

private fun fnv1a64(bytes: ByteArray): Long {
  var hash = FNV_OFFSET_BASIS
  for (b in bytes) hash = (hash xor (b.toLong() and 0xFFL)) * FNV_PRIME
  return hash
}
