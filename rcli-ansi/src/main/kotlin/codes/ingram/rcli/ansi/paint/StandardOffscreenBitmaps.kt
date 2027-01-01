package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.DrawToBitmap
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.MatrixStack
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter

/** Active offscreen `DRAW_TO_BITMAP` target surface and metrics. */
internal class OffscreenTarget(
  val bitmapId: Int,
  val width: Int,
  val height: Int,
  val grid: CellGrid,
  val metrics: TerminalMetrics,
  val surface: TerminalSurfaceWriter,
)

/**
 * Pure-JVM manager for RemoteCompose `DRAW_TO_BITMAP` offscreen targets in `:rcli-ansi`.
 *
 * Each offscreen target renders through the same [StandardPaintContext] pipeline onto a capped
 * [CellGrid] and snapshots into an ARGB [DecodedBitmap] when finalized so subsequent `drawBitmap`
 * and `textureShader` calls can sample it.
 */
internal class StandardOffscreenBitmaps {
  private val targets: HashMap<Int, OffscreenTarget> = HashMap()
  private val snapshots: HashMap<Int, DecodedBitmap> = HashMap()
  internal var activeTarget: OffscreenTarget? = null
    private set

  /** Returns the latest finalized [DecodedBitmap] snapshot for [bitmapId], or `null`. */
  fun resolveSnapshot(bitmapId: Int): DecodedBitmap? = snapshots[bitmapId]

  /**
   * Activates offscreen target [bitmapId] (`width x height`), finalizing any previously active
   * target first. Returns the activated [OffscreenTarget], or `null` if dimensions are invalid.
   */
  fun beginTarget(
    bitmapId: Int,
    width: Int,
    height: Int,
    mode: Int,
    color: Int,
    initialBitmap: DecodedBitmap?,
  ): OffscreenTarget? {
    finishActiveTarget()
    if (!isValidTargetDimensions(width, height)) return null
    val preserveExisting = (mode and DrawToBitmap.MODE_NO_INITIALIZE) != 0
    val existing = targets[bitmapId]
    val target =
      if (existing != null && existing.width == width && existing.height == height) {
        existing
      } else {
        createTarget(bitmapId, width, height).also { created ->
          targets[bitmapId] = created
          if (preserveExisting && initialBitmap != null) {
            seedGridFromBitmap(created.grid, initialBitmap)
          }
        }
      }
    if (!preserveExisting) {
      clearTargetGrid(target.grid, color)
    } else {
      unwindGridClips(target.grid)
    }
    snapshots.remove(bitmapId)
    activeTarget = target
    return target
  }

  /** Finalizes and snapshots the currently active offscreen target, if any. */
  fun finishActiveTarget(): OffscreenTarget? {
    val active = activeTarget ?: return null
    activeTarget = null
    unwindGridClips(active.grid)
    snapshots[active.bitmapId] = snapshotGridToBitmap(active.grid, active.width, active.height)
    return active
  }

  /** Releases all offscreen targets and snapshots. */
  fun releaseAll() {
    activeTarget = null
    targets.clear()
    snapshots.clear()
  }

  private fun createTarget(bitmapId: Int, width: Int, height: Int): OffscreenTarget {
    val cols = width.coerceIn(1, MAX_OFFSCREEN_COLS)
    val rows = ((height + 1) / 2).coerceIn(1, MAX_OFFSCREEN_ROWS)
    val grid = CellGrid(cols, rows)
    val metrics =
      TerminalMetrics(
        columns = cols,
        rows = rows,
        cellPixelWidth = width.toFloat() / cols.toFloat(),
        cellPixelHeight = height.toFloat() / rows.toFloat(),
      )
    val surface = OffscreenSurfaceWriter(grid)
    return OffscreenTarget(bitmapId, width, height, grid, metrics, surface)
  }

  companion object {
    internal const val MAX_BITMAP_DIM: Int = 4096
    internal const val MAX_BITMAP_PIXELS: Long = 4_194_304L
    private const val MAX_OFFSCREEN_COLS: Int = 128
    private const val MAX_OFFSCREEN_ROWS: Int = 64

    fun resolveTargetDimensions(
      context: RemoteContext,
      bitmapId: Int,
      fallback: DecodedBitmap?,
    ): Pair<Int, Int>? {
      val data = context.getObject(bitmapId) as? BitmapData
      if (data != null && data.width > 0 && data.height > 0) return data.width to data.height
      if (fallback != null) return fallback.width to fallback.height
      return null
    }
  }
}

private class OffscreenSurfaceWriter(override val grid: CellGrid) : TerminalSurfaceWriter {
  override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

  override fun setCursor(cursor: CursorState?) = Unit

  override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot())
}

private fun isValidTargetDimensions(width: Int, height: Int): Boolean {
  val inRange =
    width in 1..StandardOffscreenBitmaps.MAX_BITMAP_DIM &&
      height in 1..StandardOffscreenBitmaps.MAX_BITMAP_DIM
  return inRange && width.toLong() * height.toLong() <= StandardOffscreenBitmaps.MAX_BITMAP_PIXELS
}

private fun unwindGridClips(grid: CellGrid) {
  while (true) {
    try {
      grid.popClip()
    } catch (_: IllegalStateException) {
      return
    }
  }
}

private fun clearTargetGrid(grid: CellGrid, color: Int) {
  val fill =
    if (ArgbBlending.alpha(color) == 0) Cell.EMPTY
    else Cell(grapheme = " ", bg = TerminalColor.Rgb(color))
  grid.reset(fill)
}

private fun seedGridFromBitmap(grid: CellGrid, bitmap: DecodedBitmap) {
  val cols = grid.columns
  val rows = grid.rows
  for (row in 0 until rows) {
    val topY = (((row * 2L) * bitmap.height) / (rows * 2L)).toInt().coerceIn(0, bitmap.height - 1)
    val botY =
      (((row * 2L + 1L) * bitmap.height) / (rows * 2L)).toInt().coerceIn(0, bitmap.height - 1)
    for (col in 0 until cols) {
      val sx = ((col.toLong() * bitmap.width) / cols).toInt().coerceIn(0, bitmap.width - 1)
      val topArgb = bitmap.getPixel(sx, topY)
      val botArgb = bitmap.getPixel(sx, botY)
      grid[col, row] = halfBlockCellFromArgb(topArgb, botArgb)
    }
  }
}

private fun halfBlockCellFromArgb(topArgb: Int, botArgb: Int): Cell {
  val topColor =
    if (ArgbBlending.alpha(topArgb) == 0) TerminalColor.Default else TerminalColor.Rgb(topArgb)
  val botColor =
    if (ArgbBlending.alpha(botArgb) == 0) TerminalColor.Default else TerminalColor.Rgb(botArgb)
  return when {
    topColor == botColor -> Cell(grapheme = " ", fg = TerminalColor.Default, bg = topColor)
    topColor == TerminalColor.Default -> Cell(grapheme = "▄", fg = botColor, bg = topColor)
    else -> Cell(grapheme = "▀", fg = topColor, bg = botColor)
  }
}

internal fun snapshotGridToBitmap(grid: CellGrid, width: Int, height: Int): DecodedBitmap {
  val cols = grid.columns
  val rows = grid.rows
  val pixels = IntArray(width * height)
  for (py in 0 until height) {
    val row = ((py.toLong() * rows) / height).toInt().coerceIn(0, rows - 1)
    val subY4 = (((py.toLong() * rows * 4L) / height) - row * 4L).toInt().coerceIn(0, 3)
    val rowOffset = py * width
    for (px in 0 until width) {
      val col = ((px.toLong() * cols) / width).toInt().coerceIn(0, cols - 1)
      val subX = (((px.toLong() * cols * 2L) / width) - col * 2L).toInt().coerceIn(0, 1)
      pixels[rowOffset + px] = sampleCellPixel(grid[col, row], subX, subY4)
    }
  }
  return DecodedBitmap(width, height, pixels)
}

private fun sampleCellPixel(cell: Cell, subX: Int, subY4: Int): Int {
  val bg = (cell.bg as? TerminalColor.Rgb)?.argb ?: 0
  val fg = (cell.fg as? TerminalColor.Rgb)?.argb ?: 0
  val grapheme = cell.grapheme
  return when (grapheme) {
    "",
    " " -> bg
    "▀" -> if (subY4 < 2) fg else bg
    "▄" -> if (subY4 >= 2) fg else bg
    else -> sampleNonBlockPixel(grapheme, fg, bg, subX, subY4)
  }
}

private fun sampleNonBlockPixel(grapheme: String, fg: Int, bg: Int, subX: Int, subY4: Int): Int {
  if (grapheme.length == 1 && grapheme[0].code in BRAILLE_START..BRAILLE_END) {
    val bits = grapheme[0].code - BRAILLE_START
    return if ((bits and BRAILLE_DOT_BITS[subX * 4 + subY4]) != 0) fg else bg
  }
  return if (fg != 0 && subY4 in 1..2) fg else bg
}

internal fun StandardPaintContext.executeDrawToBitmap(bitmapId: Int, mode: Int, color: Int) {
  if (bitmapId == 0) {
    offscreenBitmaps.finishActiveTarget()
    restoreMainCanvasState()
    return
  }
  val initial = resolveBitmap(bitmapId)
  val dims = StandardOffscreenBitmaps.resolveTargetDimensions(context, bitmapId, initial)
  if (dims == null) {
    offscreenBitmaps.finishActiveTarget()
    restoreMainCanvasState()
    return
  }
  val target =
    offscreenBitmaps.beginTarget(
      bitmapId = bitmapId,
      width = dims.first,
      height = dims.second,
      mode = mode,
      color = color,
      initialBitmap = initial,
    )
  if (target == null) {
    restoreMainCanvasState()
    return
  }
  if (savedMainState == null) {
    savedMainState =
      SavedCanvasState(
        surface = surface,
        metrics = metrics,
        matrixStack = matrixStack,
        clipDepthStack = clipDepthStack,
        pixelClipStack = pixelClipStack,
        currentClipDepth = currentClipDepth,
      )
  }
  swapCanvasState(
    newSurface = target.surface,
    newMetrics = target.metrics,
    newMatrixStack = MatrixStack(),
    newClipDepthStack = ArrayDeque(),
    newPixelClipStack = ArrayDeque(),
    newClipDepth = 0,
  )
}

internal fun StandardPaintContext.executeReleaseOffscreenBitmaps() {
  restoreMainCanvasState()
  offscreenBitmaps.releaseAll()
}

internal fun StandardPaintContext.restoreMainCanvasState() {
  val saved = savedMainState ?: return
  savedMainState = null
  swapCanvasState(
    newSurface = saved.surface,
    newMetrics = saved.metrics,
    newMatrixStack = saved.matrixStack,
    newClipDepthStack = saved.clipDepthStack,
    newPixelClipStack = saved.pixelClipStack,
    newClipDepth = saved.currentClipDepth,
  )
}

private const val BRAILLE_START: Int = 0x2800
private const val BRAILLE_END: Int = 0x28FF
private val BRAILLE_DOT_BITS = intArrayOf(0x01, 0x02, 0x04, 0x40, 0x08, 0x10, 0x20, 0x80)
