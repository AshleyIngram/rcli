package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.ClipPath
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalMetrics
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

private const val CELL_SNAP_EPS: Double = 1e-5

/**
 * Approximates `ClipPath` and `ClipPathModifierOperation` on the rectangular terminal
 * [codes.ingram.rcli.core.surface.CellGrid] by transforming all flattened path vertices into device
 * coordinates, taking their tight bounding box, and pushing either an intersected or
 * edge-subtracted clip onto [StandardPaintContext].
 */
internal fun StandardPaintContext.executeClipPath(pathId: Int, regionOp: Int) {
  val data = context.getPathData(pathId) ?: return
  val contours = StandardPathCodec.parseContours(data) ?: return
  val matrix = matrixStack.current
  val bounds = computeTransformedPathBounds(contours, matrix)
  val isDifference = regionOp == ClipPath.DIFFERENCE
  if (bounds == null || bounds.isEmpty) {
    if (!isDifference) pushClipRect(CellRect.EMPTY, PixelClipRect.EMPTY)
    return
  }
  val pathCellRect = mapDeviceBoundsToCellRect(bounds, metrics)
  if (!isDifference) {
    pushClipRect(pathCellRect, bounds)
    return
  }
  val currentCell = surface.grid.currentClip
  val subtractedCell = subtractRectIfExact(currentCell, pathCellRect) ?: return
  val currentPx =
    pixelClipStack.lastOrNull()
      ?: PixelClipRect(
        0.0,
        0.0,
        metrics.viewportPixelWidth.toDouble(),
        metrics.viewportPixelHeight.toDouble(),
      )
  val subtractedPx =
    if (subtractedCell.isEmpty) {
      PixelClipRect.EMPTY
    } else {
      subtractPixelRectIfExact(currentPx, bounds) ?: currentPx
    }
  pushClipRect(subtractedCell, subtractedPx)
}

private fun computeTransformedPathBounds(
  contours: List<PathContour>,
  matrix: Matrix2D,
): PixelClipRect? {
  if (StandardPaintSupport.isSingular(matrix)) return null
  var minX = Double.POSITIVE_INFINITY
  var minY = Double.POSITIVE_INFINITY
  var maxX = Double.NEGATIVE_INFINITY
  var maxY = Double.NEGATIVE_INFINITY
  var count = 0
  val m00 = matrix.m00.toDouble()
  val m01 = matrix.m01.toDouble()
  val m02 = matrix.m02.toDouble()
  val m10 = matrix.m10.toDouble()
  val m11 = matrix.m11.toDouble()
  val m12 = matrix.m12.toDouble()
  for (contour in contours) {
    for (i in contour.xs.indices) {
      count++
      val lx = contour.xs[i]
      val ly = contour.ys[i]
      val dx = m00 * lx + m01 * ly + m02
      val dy = m10 * lx + m11 * ly + m12
      if (!dx.isFinite() || !dy.isFinite()) return null
      if (dx < minX) minX = dx
      if (dy < minY) minY = dy
      if (dx > maxX) maxX = dx
      if (dy > maxY) maxY = dy
    }
  }
  return if (count == 0 || minX >= maxX || minY >= maxY) {
    null
  } else {
    PixelClipRect(minX, minY, maxX, maxY)
  }
}

private fun mapDeviceBoundsToCellRect(bounds: PixelClipRect, metrics: TerminalMetrics): CellRect {
  val cellW = metrics.cellPixelWidth.toDouble()
  val cellH = metrics.cellPixelHeight.toDouble()
  val left = floorCellCoord(bounds.left / cellW)
  val top = floorCellCoord(bounds.top / cellH)
  val right = ceilCellCoord(bounds.right / cellW)
  val bottom = ceilCellCoord(bounds.bottom / cellH)
  return if (left >= right || top >= bottom) CellRect.EMPTY else CellRect(left, top, right, bottom)
}

private fun floorCellCoord(scaled: Double): Int {
  val rounded = round(scaled)
  val snapped = if (abs(scaled - rounded) <= CELL_SNAP_EPS) rounded else floor(scaled)
  return snapped.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}

private fun ceilCellCoord(scaled: Double): Int {
  val rounded = round(scaled)
  val snapped = if (abs(scaled - rounded) <= CELL_SNAP_EPS) rounded else ceil(scaled)
  return snapped.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}

/**
 * Subtracts [cut] from [current] when the result is still a single axis-aligned [CellRect] (full
 * coverage -> [CellRect.EMPTY], or cleanly trimming one full edge). Returns `null` if [cut] does
 * not intersect [current] or punches an interior/corner notch that cannot be represented by a
 * single rectangle.
 */
private fun subtractRectIfExact(current: CellRect, cut: CellRect): CellRect? {
  if (current.isEmpty || cut.isEmpty) return null
  val overlap = current.intersect(cut)
  if (overlap.isEmpty) return null
  val coversHoriz = overlap.left <= current.left && overlap.right >= current.right
  val coversVert = overlap.top <= current.top && overlap.bottom >= current.bottom
  return when {
    coversHoriz && coversVert -> CellRect.EMPTY
    coversHoriz -> trimCellVertical(current, overlap)
    coversVert -> trimCellHorizontal(current, overlap)
    else -> null
  }
}

private fun trimCellVertical(current: CellRect, overlap: CellRect): CellRect? =
  when {
    overlap.top <= current.top ->
      CellRect(current.left, overlap.bottom, current.right, current.bottom)
    overlap.bottom >= current.bottom ->
      CellRect(current.left, current.top, current.right, overlap.top)
    else -> null
  }

private fun trimCellHorizontal(current: CellRect, overlap: CellRect): CellRect? =
  when {
    overlap.left <= current.left ->
      CellRect(overlap.right, current.top, current.right, current.bottom)
    overlap.right >= current.right ->
      CellRect(current.left, current.top, overlap.left, current.bottom)
    else -> null
  }

private fun subtractPixelRectIfExact(current: PixelClipRect, cut: PixelClipRect): PixelClipRect? {
  val overlap = current.intersect(cut)
  if (overlap.isEmpty) return null
  val coversHoriz = overlap.left <= current.left && overlap.right >= current.right
  val coversVert = overlap.top <= current.top && overlap.bottom >= current.bottom
  return when {
    coversHoriz && coversVert -> PixelClipRect.EMPTY
    coversHoriz -> trimPixelVertical(current, overlap)
    coversVert -> trimPixelHorizontal(current, overlap)
    else -> null
  }
}

private fun trimPixelVertical(current: PixelClipRect, overlap: PixelClipRect): PixelClipRect? =
  when {
    overlap.top <= current.top ->
      PixelClipRect(current.left, overlap.bottom, current.right, current.bottom)
    overlap.bottom >= current.bottom ->
      PixelClipRect(current.left, current.top, current.right, overlap.top)
    else -> null
  }

private fun trimPixelHorizontal(current: PixelClipRect, overlap: PixelClipRect): PixelClipRect? =
  when {
    overlap.left <= current.left ->
      PixelClipRect(overlap.right, current.top, current.right, current.bottom)
    overlap.right >= current.right ->
      PixelClipRect(current.left, current.top, overlap.left, current.bottom)
    else -> null
  }
