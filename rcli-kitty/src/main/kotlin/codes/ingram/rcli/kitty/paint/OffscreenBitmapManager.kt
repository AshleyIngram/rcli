package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.DrawToBitmap
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.kitty.raster.FloatRect
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.SkikoPathRegistry
import codes.ingram.rcli.kitty.raster.drawBitmap
import org.jetbrains.skia.Shader

/** Active offscreen `DRAW_TO_BITMAP` target frame owned by [OffscreenBitmapManager]. */
internal class ActiveBitmapTarget(
  val bitmapId: Int,
  val backend: SkikoCanvasBackend,
  val parentMatrix: Matrix2D,
  val savedMatrixFloor: Int,
  val glFrameFloor: Int,
)

/**
 * Manages persistent offscreen [SkikoCanvasBackend] surfaces and ARGB [DecodedBitmap] snapshots for
 * RemoteCompose `DRAW_TO_BITMAP` operations.
 *
 * Offscreen surfaces persist across `drawToBitmap` calls and frames so incremental
 * [DrawToBitmap.MODE_NO_INITIALIZE] drawing preserves prior pixels until [releaseAll] is invoked.
 * Each session pushes a root save (`save()`) and restores to count `1` on completion so clips and
 * transforms never leak across sessions.
 */
internal class OffscreenBitmapManager(
  private val paths: SkikoPathRegistry,
  private val bitmapResolver: (Int) -> DecodedBitmap?,
  private val shaderResolver: (Int) -> Shader? = { null },
) {
  private val surfaces: HashMap<Int, SkikoCanvasBackend> = HashMap()
  private val snapshots: HashMap<Int, DecodedBitmap> = HashMap()
  internal var activeTarget: ActiveBitmapTarget? = null
    private set

  /** Currently targeted offscreen bitmap backend, or `null` when drawing to the main canvas. */
  val activeBackend: SkikoCanvasBackend?
    get() = activeTarget?.backend

  /** Whether a `DRAW_TO_BITMAP` offscreen target is currently active. */
  val isActive: Boolean
    get() = activeTarget != null

  /** Matrix save-stack floor for the active bitmap target (`0` when inactive). */
  val savedMatrixFloor: Int
    get() = activeTarget?.savedMatrixFloor ?: 0

  /** Returns the latest completed snapshot for [bitmapId], or `null` if none exists. */
  fun resolveSnapshot(bitmapId: Int): DecodedBitmap? = snapshots[bitmapId]

  /**
   * Activates offscreen bitmap [bitmapId] with dimensions `[width] x [height]`. Any previously
   * active target is snapshotted and restored to root save count before allocating or reusing
   * `surfaces[bitmapId]`.
   */
  @Suppress(
    "LongParameterList",
  ) // Internal coordinator grouping target dimensions, mode, and state.
  fun beginTarget(
    bitmapId: Int,
    width: Int,
    height: Int,
    mode: Int,
    color: Int,
    parentMatrix: Matrix2D,
    savedMatrixFloor: Int,
    glFrameFloor: Int,
    initialBitmap: DecodedBitmap?,
  ): Pair<ActiveBitmapTarget?, Boolean> {
    val previous = finishActiveTarget()
    val effectiveParentMatrix = previous?.parentMatrix ?: parentMatrix
    val effectiveFloor = previous?.savedMatrixFloor ?: savedMatrixFloor
    val effectiveGlFloor = previous?.glFrameFloor ?: glFrameFloor
    val valid =
      width in 1..SkikoCanvasBackend.MAX_SURFACE_DIMENSION &&
        height in 1..SkikoCanvasBackend.MAX_SURFACE_DIMENSION &&
        width.toLong() * height.toLong() <= SkikoCanvasBackend.MAX_SURFACE_PIXELS
    if (!valid) return previous to false

    val preserveExisting = (mode and DrawToBitmap.MODE_NO_INITIALIZE) != 0
    val existing = surfaces[bitmapId]
    val backend =
      if (existing != null && existing.width == width && existing.height == height) {
        existing
      } else {
        existing?.close()
        SkikoCanvasBackend(width, height, paths, bitmapResolver, shaderResolver).also { created ->
          surfaces[bitmapId] = created
          if (preserveExisting && initialBitmap != null) {
            created.drawBitmap(
              bitmap = initialBitmap,
              dst = FloatRect(0f, 0f, width.toFloat(), height.toFloat()),
              src = null,
              paint = PaintState(),
            )
          }
        }
      }

    if (!preserveExisting) {
      backend.clear(color)
    } else {
      backend.restoreToCount(1)
      backend.setMatrix(Matrix2D.IDENTITY)
    }
    backend.save()
    snapshots.remove(bitmapId)
    activeTarget =
      ActiveBitmapTarget(
        bitmapId = bitmapId,
        backend = backend,
        parentMatrix = effectiveParentMatrix,
        savedMatrixFloor = effectiveFloor,
        glFrameFloor = effectiveGlFloor,
      )
    return previous to true
  }

  /**
   * Restores the active offscreen backend to root save count `1`, snapshots its pixels into
   * [snapshots], and deactivates the target.
   */
  fun finishActiveTarget(): ActiveBitmapTarget? {
    val target = activeTarget ?: return null
    activeTarget = null
    target.backend.restoreToCount(1)
    snapshots[target.bitmapId] = snapshotBackend(target.backend)
    return target
  }

  /** Disposes all allocated offscreen bitmap surfaces and clears cached snapshots. */
  fun releaseAll() {
    activeTarget = null
    for (backend in surfaces.values) {
      backend.close()
    }
    surfaces.clear()
    snapshots.clear()
  }

  private fun snapshotBackend(backend: SkikoCanvasBackend): DecodedBitmap {
    val rgba = backend.readRgbaRegion()
    val pixelCount = backend.width * backend.height
    val argb = IntArray(pixelCount)
    var src = 0
    for (i in 0 until pixelCount) {
      val r = rgba[src].toInt() and BYTE_MASK
      val g = rgba[src + 1].toInt() and BYTE_MASK
      val b = rgba[src + 2].toInt() and BYTE_MASK
      val a = rgba[src + 3].toInt() and BYTE_MASK
      argb[i] = (a shl ALPHA_SHIFT) or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
      src += RGBA_STRIDE
    }
    return DecodedBitmap(backend.width, backend.height, argb)
  }

  private companion object {
    const val BYTE_MASK = 0xFF
    const val RGBA_STRIDE = 4
    const val ALPHA_SHIFT = 24
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
  }
}

internal fun KittyHybridPaintContext.executeDrawToBitmap(bitmapId: Int, mode: Int, color: Int) {
  compositor.checkNotClosed()
  val active = compositor.offscreenBitmaps.activeTarget
  if (active != null) {
    while (glFrames.size > active.glFrameFloor) endGraphicsLayer()
    unwindSavesTo(active.savedMatrixFloor)
  }
  if (bitmapId == 0) {
    val finished = compositor.offscreenBitmaps.finishActiveTarget() ?: return
    currentMatrix = finished.parentMatrix
    compositor.setMatrix(currentMatrix)
    return
  }
  val initial = resolveBitmap(bitmapId)
  val dims = resolveBitmapTargetDimensions(context, bitmapId, initial)
  if (dims == null) {
    if (active != null) {
      val finished = compositor.offscreenBitmaps.finishActiveTarget()
      if (finished != null) {
        currentMatrix = finished.parentMatrix
        compositor.setMatrix(currentMatrix)
      }
    }
    return
  }
  val (prev, ok) =
    compositor.offscreenBitmaps.beginTarget(
      bitmapId = bitmapId,
      width = dims.first,
      height = dims.second,
      mode = mode,
      color = color,
      parentMatrix = currentMatrix,
      savedMatrixFloor = matrixSaved.size,
      glFrameFloor = glFrames.size,
      initialBitmap = initial,
    )
  if (ok) {
    currentMatrix = Matrix2D.IDENTITY
  } else if (prev != null) {
    currentMatrix = prev.parentMatrix
    compositor.setMatrix(currentMatrix)
  }
}

internal fun KittyHybridPaintContext.executeEndFrame() {
  compositor.checkNotClosed()
  while (glFrames.isNotEmpty()) endGraphicsLayer()
  if (compositor.offscreenBitmaps.isActive) executeDrawToBitmap(0, 0, 0)
  compositor.flushTo(surface)
}

internal fun KittyHybridPaintContext.executeReleaseOffscreenBitmaps() {
  if (compositor.isClosed) return
  val active = compositor.offscreenBitmaps.activeTarget
  if (active != null) {
    while (glFrames.size > active.glFrameFloor) endGraphicsLayer()
    unwindSavesTo(active.savedMatrixFloor)
    currentMatrix = active.parentMatrix
  }
  compositor.offscreenBitmaps.releaseAll()
  if (active != null) compositor.setMatrix(currentMatrix)
}

internal fun KittyHybridPaintContext.unwindSavesTo(floor: Int) {
  while (matrixSaved.size > floor) {
    matrixSaved.removeLast()
    val targetClipDepth = gridClipDepthStack.removeLast()
    while (gridClipDepth > targetClipDepth) popGridClip()
  }
}

internal fun resolveBitmapTargetDimensions(
  context: RemoteContext,
  bitmapId: Int,
  fallback: DecodedBitmap?,
): Pair<Int, Int>? {
  val data = context.getObject(bitmapId) as? BitmapData
  if (data != null && data.width > 0 && data.height > 0) return data.width to data.height
  if (fallback != null) return fallback.width to fallback.height
  return null
}
