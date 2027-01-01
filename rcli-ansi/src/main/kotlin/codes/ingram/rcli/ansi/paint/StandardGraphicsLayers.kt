package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.layout.modifiers.GraphicsLayerModifierOperation as GlOp
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.MatrixStack
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.util.HashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** Active pure-JVM `GraphicsLayer` frame pushed onto [StandardGraphicsLayers]. */
internal class GraphicsLayerFrame(
  val width: Int,
  val height: Int,
  val metrics: TerminalMetrics,
  val surface: TerminalSurfaceWriter,
  val parentState: SavedCanvasState,
  val sameCellMetrics: Boolean,
  val skipped: Boolean,
) {
  val grid: CellGrid
    get() = surface.grid

  var attributes: Map<Int, Any> = emptyMap()
}

/**
 * Pure-JVM `GraphicsLayer` stack backing [StandardPaintContext] for `MODIFIER_GRAPHICS_LAYER`.
 *
 * Axis-aligned 1:1 translations blit cells directly onto the parent grid (preserving text,
 * box-drawing, Braille, and wide characters with alpha and shape clipping); rotated, scaled, or
 * fractionally translated layers snapshot into a [DecodedBitmap] and composite through
 * [HalfBlockBitmapDrawer].
 */
internal class StandardGraphicsLayers {
  private val frames: ArrayDeque<GraphicsLayerFrame> = ArrayDeque()

  val isEmpty: Boolean
    get() = frames.isEmpty()

  fun push(frame: GraphicsLayerFrame) {
    frames.addLast(frame)
  }

  fun setAttributes(attributes: Map<Int, Any>) {
    frames.lastOrNull()?.attributes = HashMap(attributes)
  }

  fun pop(): GraphicsLayerFrame? = frames.removeLastOrNull()

  fun clear() {
    frames.clear()
  }
}

private data class LayerTransformParams(
  val sx: Float,
  val sy: Float,
  val rotZ: Float,
  val ox: Float,
  val oy: Float,
  val tx: Float,
  val ty: Float,
  val alpha: Float,
  val shape: Int,
  val shapeRadius: Float,
)

internal fun StandardPaintContext.executeStartGraphicsLayer(w: Int, h: Int) {
  val parentState =
    SavedCanvasState(
      surface = surface,
      metrics = metrics,
      matrixStack = matrixStack,
      clipDepthStack = clipDepthStack,
      pixelClipStack = pixelClipStack,
      currentClipDepth = currentClipDepth,
    )
  val validDims =
    w in 1..MAX_LAYER_DIM && h in 1..MAX_LAYER_DIM && w.toLong() * h.toLong() <= MAX_LAYER_PIXELS
  val frame =
    if (!validDims) {
      createSkippedLayerFrame(w, h, parentState)
    } else {
      createActiveLayerFrame(w, h, metrics, parentState)
    }
  graphicsLayers.push(frame)
  swapCanvasState(
    newSurface = frame.surface,
    newMetrics = frame.metrics,
    newMatrixStack = MatrixStack(),
    newClipDepthStack = ArrayDeque(),
    newPixelClipStack = ArrayDeque(),
    newClipDepth = 0,
  )
}

internal fun StandardPaintContext.executeSetGraphicsLayer(attributes: HashMap<Int, Any>) {
  graphicsLayers.setAttributes(attributes)
}

internal fun StandardPaintContext.executeEndGraphicsLayer() {
  val frame = graphicsLayers.pop() ?: return
  restoreCanvasState(frame.parentState)
  if (frame.skipped) return
  unwindLayerClips(frame.grid)

  val params = parseLayerParams(frame.attributes)
  if (params.alpha <= 0f || params.sx == 0f || params.sy == 0f) return

  val parentMatrix = matrixStack.current
  val cellShift = tryComputeAlignedCellShift(frame, params, parentMatrix, metrics)
  if (cellShift != null) {
    blitAlignedLayerCells(frame, params, cellShift.first, cellShift.second)
  } else {
    compositeTransformedLayer(frame, params, parentMatrix)
  }
}

internal fun StandardPaintContext.executeReset() {
  if (savedMainState != null) {
    offscreenBitmaps.finishActiveTarget()
    savedMainState = null
  }
  graphicsLayers.clear()
  swapCanvasState(
    newSurface = rootSurface,
    newMetrics = rootMetrics,
    newMatrixStack = MatrixStack(),
    newClipDepthStack = ArrayDeque(),
    newPixelClipStack = ArrayDeque(),
    newClipDepth = 0,
  )
  unwindLayerClips(rootSurface.grid)
  paintStateStack.reset()
}

private fun StandardPaintContext.restoreCanvasState(saved: SavedCanvasState) {
  swapCanvasState(
    newSurface = saved.surface,
    newMetrics = saved.metrics,
    newMatrixStack = saved.matrixStack,
    newClipDepthStack = saved.clipDepthStack,
    newPixelClipStack = saved.pixelClipStack,
    newClipDepth = saved.currentClipDepth,
  )
}

private fun createSkippedLayerFrame(
  w: Int,
  h: Int,
  parentState: SavedCanvasState,
): GraphicsLayerFrame {
  val grid = CellGrid(1, 1)
  grid.pushClip(CellRect.EMPTY)
  val metrics = TerminalMetrics(1, 1, 1f, 1f)
  return GraphicsLayerFrame(
    width = w,
    height = h,
    metrics = metrics,
    surface = LayerSurfaceWriter(grid),
    parentState = parentState,
    sameCellMetrics = false,
    skipped = true,
  )
}

private fun createActiveLayerFrame(
  w: Int,
  h: Int,
  parentMetrics: TerminalMetrics,
  parentState: SavedCanvasState,
): GraphicsLayerFrame {
  val rawCols =
    ceil(w.toDouble() / parentMetrics.cellPixelWidth.toDouble()).toInt().coerceAtLeast(1)
  val rawRows =
    ceil(h.toDouble() / parentMetrics.cellPixelHeight.toDouble()).toInt().coerceAtLeast(1)
  val cols = rawCols.coerceAtMost(MAX_LAYER_COLS)
  val rows = rawRows.coerceAtMost(MAX_LAYER_ROWS)
  val sameCellMetrics = rawCols <= MAX_LAYER_COLS && rawRows <= MAX_LAYER_ROWS
  val cellW = if (sameCellMetrics) parentMetrics.cellPixelWidth else w.toFloat() / cols.toFloat()
  val cellH = if (sameCellMetrics) parentMetrics.cellPixelHeight else h.toFloat() / rows.toFloat()
  val grid = CellGrid(cols, rows)
  val layerMetrics = TerminalMetrics(cols, rows, cellW, cellH, parentMetrics.density)
  return GraphicsLayerFrame(
    width = w,
    height = h,
    metrics = layerMetrics,
    surface = LayerSurfaceWriter(grid),
    parentState = parentState,
    sameCellMetrics = sameCellMetrics,
    skipped = false,
  )
}

private class LayerSurfaceWriter(override val grid: CellGrid) : TerminalSurfaceWriter {
  override fun addGraphicsLayer(layer: GraphicsLayer) = Unit

  override fun setCursor(cursor: CursorState?) = Unit

  override fun buildFrame(): TerminalFrame = TerminalFrame(grid.snapshot())
}

private fun parseLayerParams(attributes: Map<Int, Any>): LayerTransformParams =
  LayerTransformParams(
    sx = floatAttr(attributes, GlOp.SCALE_X, 1f),
    sy = floatAttr(attributes, GlOp.SCALE_Y, 1f),
    rotZ = floatAttr(attributes, GlOp.ROTATION_Z, 0f),
    ox = floatAttr(attributes, GlOp.TRANSFORM_ORIGIN_X, 0.5f),
    oy = floatAttr(attributes, GlOp.TRANSFORM_ORIGIN_Y, 0.5f),
    tx = floatAttr(attributes, GlOp.TRANSLATION_X, 0f),
    ty = floatAttr(attributes, GlOp.TRANSLATION_Y, 0f),
    alpha = floatAttr(attributes, GlOp.ALPHA, 1f).coerceIn(0f, 1f),
    shape = (attributes[GlOp.SHAPE] as? Number)?.toInt() ?: -1,
    shapeRadius = floatAttr(attributes, GlOp.SHAPE_RADIUS, 0f).coerceAtLeast(0f),
  )

private fun floatAttr(attrs: Map<Int, Any>, key: Int, default: Float): Float {
  val value = (attrs[key] as? Number)?.toFloat() ?: return default
  return if (value.isFinite()) value else default
}

private fun tryComputeAlignedCellShift(
  frame: GraphicsLayerFrame,
  params: LayerTransformParams,
  parentMatrix: Matrix2D,
  parentMetrics: TerminalMetrics,
): Pair<Int, Int>? {
  val unitScale = params.sx == 1f && params.sy == 1f && params.rotZ == 0f
  val pureTranslateParent =
    parentMatrix.m00 == 1f &&
      parentMatrix.m01 == 0f &&
      parentMatrix.m10 == 0f &&
      parentMatrix.m11 == 1f
  if (!frame.sameCellMetrics || !unitScale || !pureTranslateParent) return null

  val totalX = parentMatrix.m02.toDouble() + params.tx.toDouble()
  val totalY = parentMatrix.m12.toDouble() + params.ty.toDouble()
  val colF = totalX / parentMetrics.cellPixelWidth.toDouble()
  val rowF = totalY / parentMetrics.cellPixelHeight.toDouble()
  if (!colF.isFinite() || !rowF.isFinite()) return null
  val colI = colF.roundToInt()
  val rowI = rowF.roundToInt()
  val aligned = abs(colF - colI) <= ALIGN_EPSILON && abs(rowF - rowI) <= ALIGN_EPSILON
  return if (aligned) colI to rowI else null
}

private fun StandardPaintContext.blitAlignedLayerCells(
  frame: GraphicsLayerFrame,
  params: LayerTransformParams,
  shiftCol: Int,
  shiftRow: Int,
) {
  val dstGrid = surface.grid
  val clip = dstGrid.currentClip
  if (clip.isEmpty) return
  for (srcRow in 0 until frame.grid.rows) {
    val dstRow = srcRow + shiftRow
    if (dstRow in clip.top until clip.bottom) {
      blitAlignedLayerRow(dstGrid, clip, frame, params, srcRow, dstRow, shiftCol)
    }
  }
}

private fun StandardPaintContext.blitAlignedLayerRow(
  dstGrid: CellGrid,
  clip: CellRect,
  frame: GraphicsLayerFrame,
  params: LayerTransformParams,
  srcRow: Int,
  dstRow: Int,
  shiftCol: Int,
) {
  val srcGrid = frame.grid
  val cellW = frame.metrics.cellPixelWidth.toDouble()
  val cy = (srcRow + 0.5) * frame.metrics.cellPixelHeight.toDouble()
  val w = frame.width.toDouble()
  val h = frame.height.toDouble()
  val dstBgs = Array(dstGrid.columns) { c -> dstGrid[c, dstRow].bg }
  var srcCol = 0
  while (srcCol < srcGrid.columns) {
    val srcCell = srcGrid[srcCol, srcRow]
    if (srcCell == Cell.EMPTY || srcCell.isContinuation) {
      srcCol++
      continue
    }
    val dstCol = srcCol + shiftCol
    val cx = (srcCol + 0.5) * cellW
    val inside =
      isPointInsideShape(cx, cy, w, h, params.shape, params.shapeRadius.toDouble()) &&
        dstCol in clip.left until clip.right
    if (inside) {
      dstGrid[dstCol, dstRow] =
        blendLayerCell(dstBgs[dstCol], srcCell, params.alpha, activeDefaultBackdrop)
    }
    srcCol += srcCell.displayWidth.coerceAtLeast(1)
  }
}

private fun blendLayerCell(
  dstBg: TerminalColor,
  src: Cell,
  alpha: Float,
  defaultBackdrop: TerminalColor.Rgb?,
): Cell {
  val newBg = blendLayerBg(src.bg, dstBg, alpha, defaultBackdrop)
  val fgBackdrop = (newBg as? TerminalColor.Rgb) ?: (dstBg as? TerminalColor.Rgb) ?: defaultBackdrop
  val newFg = blendLayerFg(src.fg, fgBackdrop, alpha)
  return src.copy(fg = newFg, bg = newBg)
}

private fun blendLayerBg(
  srcBg: TerminalColor,
  dstBg: TerminalColor,
  alpha: Float,
  defaultBackdrop: TerminalColor.Rgb?,
): TerminalColor {
  if (srcBg !is TerminalColor.Rgb) return dstBg
  val scaledA = (ArgbBlending.alpha(srcBg.argb) * alpha).roundToInt().coerceIn(0, 0xFF)
  if (scaledA == 0) return dstBg
  val scaledArgb = (scaledA shl 24) or (srcBg.argb and 0x00FFFFFF)
  if (scaledA == 0xFF) return TerminalColor.Rgb(scaledArgb)
  val backdrop =
    (dstBg as? TerminalColor.Rgb) ?: defaultBackdrop ?: return TerminalColor.Rgb(scaledArgb)
  return TerminalColor.Rgb(
    ArgbBlending.blend(scaledArgb, backdrop.argb, PaintBundle.BLEND_MODE_SRC_OVER),
  )
}

private fun blendLayerFg(
  srcFg: TerminalColor,
  backdrop: TerminalColor.Rgb?,
  alpha: Float,
): TerminalColor {
  if (srcFg !is TerminalColor.Rgb) return TerminalColor.Default
  val scaledA = (ArgbBlending.alpha(srcFg.argb) * alpha).roundToInt().coerceIn(0, 0xFF)
  if (scaledA == 0) return TerminalColor.Default
  val scaledArgb = (scaledA shl 24) or (srcFg.argb and 0x00FFFFFF)
  if (scaledA == 0xFF || backdrop == null) return TerminalColor.Rgb(scaledArgb)
  return TerminalColor.Rgb(
    ArgbBlending.blend(scaledArgb, backdrop.argb, PaintBundle.BLEND_MODE_SRC_OVER),
  )
}

private fun StandardPaintContext.compositeTransformedLayer(
  frame: GraphicsLayerFrame,
  params: LayerTransformParams,
  parentMatrix: Matrix2D,
) {
  val combined =
    buildLayerMatrix(parentMatrix, frame.width.toFloat(), frame.height.toFloat(), params) ?: return
  val snapshot = snapshotGridToBitmap(frame.grid, frame.width, frame.height)
  val masked =
    if (params.shape == GlOp.SHAPE_ROUND_RECT || params.shape == GlOp.SHAPE_CIRCLE) {
      maskBitmapToShape(snapshot, params.shape, params.shapeRadius.toDouble())
    } else {
      snapshot
    }
  bitmapDrawer.drawBitmapDirect(
    bitmap = masked,
    dst = BitmapDestRect(0.0, 0.0, frame.width.toDouble(), frame.height.toDouble()),
    alpha = params.alpha,
    matrix = combined,
  )
}

private fun buildLayerMatrix(
  parentMatrix: Matrix2D,
  w: Float,
  h: Float,
  params: LayerTransformParams,
): Matrix2D? =
  try {
    var m = parentMatrix.translate(params.tx + params.ox * w, params.ty + params.oy * h)
    if (params.rotZ != 0f) m = m.rotate(params.rotZ)
    if (params.sx != 1f || params.sy != 1f) m = m.scale(params.sx, params.sy)
    m.translate(-params.ox * w, -params.oy * h)
  } catch (_: IllegalArgumentException) {
    null
  }

private fun maskBitmapToShape(bitmap: DecodedBitmap, shape: Int, radius: Double): DecodedBitmap {
  val w = bitmap.width
  val h = bitmap.height
  val masked = IntArray(w * h)
  for (y in 0 until h) {
    val rowOffset = y * w
    for (x in 0 until w) {
      if (isPointInsideShape(x + 0.5, y + 0.5, w.toDouble(), h.toDouble(), shape, radius)) {
        masked[rowOffset + x] = bitmap.getPixel(x, y)
      }
    }
  }
  return DecodedBitmap(w, h, masked)
}

private fun isPointInsideShape(
  x: Double,
  y: Double,
  w: Double,
  h: Double,
  shape: Int,
  radius: Double,
): Boolean =
  when (shape) {
    GlOp.SHAPE_RECT -> x >= 0.0 && x <= w && y >= 0.0 && y <= h
    GlOp.SHAPE_CIRCLE -> {
      val r = min(w, h) * 0.5
      val dx = x - w * 0.5
      val dy = y - h * 0.5
      dx * dx + dy * dy <= r * r
    }
    GlOp.SHAPE_ROUND_RECT -> isPointInsideRoundedRect(x, y, w, h, radius)
    else -> true
  }

private fun isPointInsideRoundedRect(
  x: Double,
  y: Double,
  w: Double,
  h: Double,
  radius: Double,
): Boolean {
  val inX = x in 0.0..w
  val inY = y in 0.0..h
  if (!inX || !inY) return false
  val r = min(radius, min(w, h) * 0.5)
  val dx = maxOf(r - x, 0.0, x - (w - r))
  val dy = maxOf(r - y, 0.0, y - (h - r))
  return r <= 0.0 || dx * dx + dy * dy <= r * r
}

private fun unwindLayerClips(grid: CellGrid) {
  while (true) {
    try {
      grid.popClip()
    } catch (_: IllegalStateException) {
      return
    }
  }
}

private const val MAX_LAYER_DIM: Int = 4096
private const val MAX_LAYER_PIXELS: Long = 4_194_304L
private const val MAX_LAYER_COLS: Int = 256
private const val MAX_LAYER_ROWS: Int = 128
private const val ALIGN_EPSILON: Double = 1e-3
