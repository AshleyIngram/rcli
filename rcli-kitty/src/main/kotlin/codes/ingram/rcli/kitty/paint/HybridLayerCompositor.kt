package codes.ingram.rcli.kitty.paint

import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.raster.CornerRadii
import codes.ingram.rcli.kitty.raster.PixelRect
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.SkikoPathRegistry
import kotlin.math.roundToInt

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

private data class StampedClip(val matrix: Matrix2D, val clip: RecordedClip)

/**
 * Dual-plane Skiko graphics compositor that splits vector/bitmap draws behind (`z = -10`) and above
 * (`z = +10`) native terminal text cells using per-cell overlap masks.
 *
 * Skiko surfaces are lazily allocated on first draw to each plane and replayed with exact active
 * clip and matrix state, ensuring text-only frames allocate zero native surfaces.
 */
class HybridLayerCompositor(
  val metrics: TerminalMetrics,
  private val bitmapResolver: (Int) -> DecodedBitmap? = { null },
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
  private var graphicsLayerDepth: Int = 0
  private var pinnedPlane: LayerPlane? = null
  private var pinnedGlBounds: CellRect = CellRect.EMPTY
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

  /** Whether a `GraphicsLayer` offscreen capture is currently active. */
  val isInsideGraphicsLayer: Boolean
    get() = graphicsLayerDepth > 0

  /** Whether [close] has been invoked. */
  val isClosed: Boolean
    get() = closed

  /** Marks [rect] as occupied by native terminal text cells. */
  fun markTextCells(rect: CellRect) {
    checkNotClosed()
    markMask(textMask, rect)
  }

  /** Returns `true` if any cell in [rect] is occupied by native terminal text. */
  fun overlapsText(rect: CellRect): Boolean = overlapsMask(textMask, rect)

  /** Returns `true` if any cell in [rect] is covered by a foreground (`z > 0`) graphic. */
  fun overlapsForeground(rect: CellRect): Boolean = overlapsMask(foregroundMask, rect)

  internal fun selectPlane(cellBounds: CellRect): LayerPlane {
    if (graphicsLayerDepth > 0) return checkNotNull(pinnedPlane)
    return if (overlapsText(cellBounds) || overlapsForeground(cellBounds)) {
      LayerPlane.FOREGROUND
    } else {
      LayerPlane.BACKGROUND
    }
  }

  internal inline fun draw(
    cellBounds: CellRect,
    currentMatrix: Matrix2D,
    forcePlane: LayerPlane? = null,
    block: (SkikoCanvasBackend) -> Unit,
  ) {
    checkNotClosed()
    val plane =
      if (graphicsLayerDepth > 0) {
        checkNotNull(pinnedPlane)
      } else {
        forcePlane ?: selectPlane(cellBounds)
      }
    val backend = requireBackend(plane, currentMatrix)
    block(backend)
    if (graphicsLayerDepth == 0 && plane == LayerPlane.FOREGROUND && !cellBounds.isEmpty) {
      markMask(foregroundMask, cellBounds)
    }
  }

  /** Saves transform/clip state on the active root planes or pinned graphics layer. */
  fun save() {
    checkNotClosed()
    if (graphicsLayerDepth > 0) {
      requirePinnedBackend().save()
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
    if (graphicsLayerDepth > 0) {
      val backend = requirePinnedBackend()
      backend.restore()
      backend.setMatrix(restoredMatrix)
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

  /** Updates the active transform matrix on allocated planes or the pinned graphics layer. */
  fun setMatrix(matrix: Matrix2D) {
    checkNotClosed()
    if (graphicsLayerDepth > 0) {
      requirePinnedBackend().setMatrix(matrix)
      return
    }
    backgroundBackend?.setMatrix(matrix)
    foregroundBackend?.setMatrix(matrix)
  }

  internal fun recordClip(clip: RecordedClip, matrix: Matrix2D, isNonRect: Boolean) {
    checkNotClosed()
    if (graphicsLayerDepth > 0) {
      applyClip(requirePinnedBackend(), clip)
      return
    }
    clipFrames.last().add(StampedClip(matrix, clip))
    if (isNonRect) nonRectClipCount++
    backgroundBackend?.let { applyClip(it, clip) }
    foregroundBackend?.let { applyClip(it, clip) }
  }

  /** Begins an offscreen `GraphicsLayer` pinned to a single plane for atomic compositing. */
  fun startGraphicsLayer(w: Int, h: Int, parentMatrix: Matrix2D, cellBounds: CellRect) {
    checkNotClosed()
    val backend =
      if (graphicsLayerDepth == 0) {
        val plane = selectPlane(cellBounds)
        pinnedPlane = plane
        pinnedGlBounds = cellBounds
        requireBackend(plane, parentMatrix)
      } else {
        requirePinnedBackend()
      }
    backend.startGraphicsLayer(w, h)
    backend.setMatrix(Matrix2D.IDENTITY)
    graphicsLayerDepth++
  }

  /** Updates `GraphicsLayerModifierOperation` attributes on the active offscreen layer. */
  fun setGraphicsLayer(attributes: Map<Int, Any>) {
    checkNotClosed()
    if (graphicsLayerDepth > 0) {
      requirePinnedBackend().setGraphicsLayer(attributes)
    }
  }

  /** Composites and disposes the active offscreen layer, restoring [restoredParentMatrix]. */
  fun endGraphicsLayer(restoredParentMatrix: Matrix2D) {
    checkNotClosed()
    if (graphicsLayerDepth == 0) return
    val backend = requirePinnedBackend()
    backend.endGraphicsLayer()
    graphicsLayerDepth--
    if (graphicsLayerDepth == 0) {
      if (pinnedPlane == LayerPlane.FOREGROUND && !pinnedGlBounds.isEmpty) {
        markMask(foregroundMask, pinnedGlBounds)
      }
      pinnedPlane = null
      pinnedGlBounds = CellRect.EMPTY
    }
    backend.setMatrix(restoredParentMatrix)
  }

  /**
   * Idempotently flushes dirty background and foreground Skiko planes to [surface] as tightly
   * cropped, content-hashed `RGBA_8888 UNPREMUL` [GraphicsLayer]s.
   */
  fun flushTo(surface: TerminalSurfaceWriter) {
    checkNotClosed()
    if (flushed) return
    while (graphicsLayerDepth > 0) {
      endGraphicsLayer(Matrix2D.IDENTITY)
    }
    emitLayerIfVisible(backgroundBackend, BACKGROUND_LAYER_ID, BACKGROUND_Z_INDEX, surface)
    emitLayerIfVisible(foregroundBackend, FOREGROUND_LAYER_ID, FOREGROUND_Z_INDEX, surface)
    flushed = true
  }

  /** Clears pixels, overlap masks, and clip state for the next frame while reusing surfaces. */
  fun reset() {
    checkNotClosed()
    backgroundBackend?.clear(0)
    foregroundBackend?.clear(0)
    textMask.fill(false)
    foregroundMask.fill(false)
    clipFrames.clear()
    clipFrames.addLast(mutableListOf())
    nonRectClipStack.clear()
    nonRectClipCount = 0
    graphicsLayerDepth = 0
    pinnedPlane = null
    pinnedGlBounds = CellRect.EMPTY
    flushed = false
  }

  /** Idempotently disposes allocated Skiko surfaces and the shared path registry. */
  override fun close() {
    if (closed) return
    closed = true
    backgroundBackend?.close()
    backgroundBackend = null
    foregroundBackend?.close()
    foregroundBackend = null
    paths.close()
  }

  internal fun checkNotClosed() {
    check(!closed) { "HybridLayerCompositor is closed" }
  }

  private fun requirePinnedBackend(): SkikoCanvasBackend =
    checkNotNull(
      when (checkNotNull(pinnedPlane)) {
        LayerPlane.BACKGROUND -> backgroundBackend
        LayerPlane.FOREGROUND -> foregroundBackend
      },
    )

  private fun requireBackend(plane: LayerPlane, currentMatrix: Matrix2D): SkikoCanvasBackend {
    val existing =
      when (plane) {
        LayerPlane.BACKGROUND -> backgroundBackend
        LayerPlane.FOREGROUND -> foregroundBackend
      }
    if (existing != null) return existing
    val created = SkikoCanvasBackend(surfaceWidth, surfaceHeight, paths, bitmapResolver)
    replayClips(created, currentMatrix)
    when (plane) {
      LayerPlane.BACKGROUND -> backgroundBackend = created
      LayerPlane.FOREGROUND -> foregroundBackend = created
    }
    return created
  }

  private fun replayClips(backend: SkikoCanvasBackend, currentMatrix: Matrix2D) {
    for (idx in clipFrames.indices) {
      if (idx > 0) backend.save()
      for (stamped in clipFrames[idx]) {
        backend.setMatrix(stamped.matrix)
        applyClip(backend, stamped.clip)
      }
    }
    backend.setMatrix(currentMatrix)
  }

  private fun applyClip(backend: SkikoCanvasBackend, clip: RecordedClip) {
    when (clip) {
      is RecordedClip.Rect -> backend.clipRect(clip.left, clip.top, clip.right, clip.bottom)
      is RecordedClip.RoundRect ->
        backend.clipRoundRect(0f, 0f, clip.width, clip.height, clip.radii)
      is RecordedClip.Path -> backend.clipPath(clip.pathId, clip.regionOp)
    }
  }

  private fun emitLayerIfVisible(
    backend: SkikoCanvasBackend?,
    id: Int,
    zIndex: Int,
    surface: TerminalSurfaceWriter,
  ) {
    val dirty = backend?.dirtyBounds ?: return
    val cellRect =
      metrics.pxRectToCellRect(
        dirty.left.toFloat(),
        dirty.top.toFloat(),
        dirty.right.toFloat(),
        dirty.bottom.toFloat(),
      )
    if (cellRect.isEmpty) return
    val cropLeft =
      (cellRect.left.toDouble() * metrics.cellPixelWidth).roundToInt().coerceIn(0, surfaceWidth - 1)
    val cropTop =
      (cellRect.top.toDouble() * metrics.cellPixelHeight)
        .roundToInt()
        .coerceIn(0, surfaceHeight - 1)
    val cropRight =
      (cellRect.right.toDouble() * metrics.cellPixelWidth)
        .roundToInt()
        .coerceIn(cropLeft + 1, surfaceWidth)
    val cropBottom =
      (cellRect.bottom.toDouble() * metrics.cellPixelHeight)
        .roundToInt()
        .coerceIn(cropTop + 1, surfaceHeight)
    val cropRect = PixelRect(cropLeft, cropTop, cropRight, cropBottom)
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

  private fun markMask(mask: BooleanArray, rect: CellRect) {
    val clamped = rect.intersect(CellRect(0, 0, metrics.columns, metrics.rows))
    if (clamped.isEmpty) return
    for (row in clamped.top until clamped.bottom) {
      val rowOffset = row * metrics.columns
      for (col in clamped.left until clamped.right) {
        mask[rowOffset + col] = true
      }
    }
  }

  private fun overlapsMask(mask: BooleanArray, rect: CellRect): Boolean {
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

  companion object {
    /** Stable layer ID for the behind-text (`z < 0`) graphics plane. */
    const val BACKGROUND_LAYER_ID: Int = 1

    /** Stable layer ID for the above-text (`z > 0`) graphics plane. */
    const val FOREGROUND_LAYER_ID: Int = 2

    /** Default z-index for the background plane (composites beneath native text). */
    const val BACKGROUND_Z_INDEX: Int = -10

    /** Default z-index for the foreground plane (composites above native text). */
    const val FOREGROUND_Z_INDEX: Int = 10

    private const val FNV_OFFSET_BASIS: Long = -3750763034362895579L
    private const val FNV_PRIME: Long = 1099511628211L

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
      for (b in bytes) {
        hash = (hash xor (b.toLong() and 0xFFL)) * FNV_PRIME
      }
      return hash
    }
  }
}
