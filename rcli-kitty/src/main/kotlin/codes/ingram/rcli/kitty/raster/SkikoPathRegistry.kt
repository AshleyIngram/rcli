package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.MatrixFromPath
import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import codes.ingram.rcli.core.paint.Matrix2D
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.PathMeasure
import org.jetbrains.skia.PathOp
import org.jetbrains.skia.Point

/**
 * Owns compiled native Skia paths keyed by RemoteCompose path ID so multiple [SkikoCanvasBackend]
 * z-layers can share paths without duplicating native allocations or exposing Skia handles.
 */
class SkikoPathRegistry : AutoCloseable {
  private val paths: MutableMap<Int, Path> = LinkedHashMap()
  private var closed: Boolean = false

  /** Whether [close] has been invoked on this registry. */
  val isClosed: Boolean
    get() = closed

  /**
   * Parses RemoteCompose [PathData] floats and stores the compiled path under [id], closing any
   * previously stored path for [id]. [winding] follows `RcPathFillType` (`0` = Winding, `1` =
   * EvenOdd, `2` = InverseEvenOdd, `3` = InverseWinding). Returns `false` if [data] is empty,
   * oversized, or malformed.
   */
  fun put(id: Int, data: FloatArray, winding: Int = 0): Boolean {
    checkNotClosed()
    val built = buildPathFromData(data, winding) ?: return false
    replace(id, built)
    return true
  }

  /**
   * Applies boolean CSG [operation] (`PathCombine.OP_*`) to [path1Id] and [path2Id], storing the
   * result under [outId]. Returns `false` if either input is missing or the op fails.
   */
  fun combine(outId: Int, path1Id: Int, path2Id: Int, operation: Byte): Boolean {
    checkNotClosed()
    val p1 = paths[path1Id]
    val p2 = paths[path2Id]
    val op = mapPathOp(operation)
    if (p1 == null || p2 == null || op == null) return false
    val combined = Path.makeCombining(p1, p2, op) ?: return false
    replace(outId, combined)
    return true
  }

  /**
   * Interpolates between [path1Id] (`tween = 0f`) and [path2Id] (`tween = 1f`), storing the result
   * under [outId]. Returns `false` if inputs are missing, non-interpolatable, or [tween] is
   * non-finite.
   */
  fun tween(outId: Int, path1Id: Int, path2Id: Int, tween: Float): Boolean {
    checkNotClosed()
    val lerped = interpolate(path1Id, path2Id, tween) ?: return false
    replace(outId, lerped)
    return true
  }

  /**
   * Computes a position/tangent [Matrix2D] at normalized arc-length [fraction] along [id], offset
   * along the contour normal by [vOffset], honoring [MatrixFromPath.POSITION_MATRIX_FLAG] and
   * [MatrixFromPath.TANGENT_MATRIX_FLAG].
   */
  fun measureMatrix(id: Int, fraction: Float, vOffset: Float, flags: Int): Matrix2D? {
    checkNotClosed()
    if (!allFinite(fraction, vOffset)) return null
    val path = paths[id] ?: return null
    val totalLength = computeTotalLength(path)
    if (!totalLength.isFinite() || totalLength <= 0f) return null
    val target = fraction.coerceIn(0f, 1f) * totalLength
    return sampleMatrixAtDistance(path, target, vOffset, flags)
  }

  /** Returns `true` if a compiled path is stored under [id]. */
  fun contains(id: Int): Boolean {
    checkNotClosed()
    return id in paths
  }

  /** Disposes and removes the compiled path stored under [id], if present. */
  fun remove(id: Int) {
    checkNotClosed()
    paths.remove(id)?.close()
  }

  /** Disposes and removes all stored paths. */
  fun clear() {
    checkNotClosed()
    for (path in paths.values) {
      path.close()
    }
    paths.clear()
  }

  /** Idempotently disposes all stored native paths and marks this registry closed. */
  override fun close() {
    if (closed) return
    closed = true
    for (path in paths.values) {
      path.close()
    }
    paths.clear()
  }

  internal fun get(id: Int): Path? {
    checkNotClosed()
    return paths[id]
  }

  internal fun interpolate(path1Id: Int, path2Id: Int, tween: Float): Path? {
    checkNotClosed()
    val p1 = paths[path1Id]
    val p2 = paths[path2Id]
    if (!tween.isFinite() || p1 == null || p2 == null) return null
    if (!p1.isInterpolatable(p2)) return null
    // Skia's SkPath::interpolate(ending, weight) computes this * weight + ending * (1 - weight),
    // which is inverted relative to RemoteCompose tween (0 -> path1, 1 -> path2).
    return p1.makeLerp(p2, 1f - tween.coerceIn(0f, 1f))
  }

  internal fun trimPath(path: Path, start: Float, end: Float): Path? {
    if (!isValidTrimRange(start, end)) return null
    val totalLength = computeTotalLength(path)
    if (!totalLength.isFinite() || totalLength <= 0f) return null
    val startDist = start.coerceIn(0f, 1f) * totalLength
    val endDist = end.coerceIn(0f, 1f) * totalLength
    return PathBuilder(path.fillMode).use { dst ->
      collectTrimmedContours(path, startDist, endDist, dst)
      dst.detach()
    }
  }

  private fun replace(id: Int, path: Path) {
    paths.put(id, path)?.close()
  }

  private fun checkNotClosed() {
    check(!closed) { "SkikoPathRegistry is closed" }
  }

  companion object {
    /** Maximum accepted float count for a single RemoteCompose `PathData` payload. */
    const val MAX_PATH_FLOATS: Int = 100_000
  }
}

internal fun isValidTrimRange(start: Float, end: Float): Boolean =
  allFinite(start, end) && start < end && end > 0f && start < 1f

private fun collectTrimmedContours(
  path: Path,
  startDist: Float,
  endDist: Float,
  dst: PathBuilder,
) {
  var cursor = 0f
  PathMeasure(path, false).use { pm ->
    do {
      val len = pm.length
      val segStart = max(0f, startDist - cursor)
      val segEnd = min(len, endDist - cursor)
      if (len > 0f && segEnd > segStart) {
        pm.getSegment(segStart, segEnd, dst, true)
      }
      cursor += len
    } while (pm.nextContour() && cursor < endDist)
  }
}

internal fun buildPathFromData(data: FloatArray, winding: Int = 0): Path? {
  if (data.isEmpty() || data.size > SkikoPathRegistry.MAX_PATH_FLOATS) return null
  return PathBuilder(mapFillMode(winding)).use { builder ->
    var i = 0
    while (i < data.size) {
      val token = data[i]
      if (!Utils.isNanId(token)) return null
      val verb = Utils.idFromNan(token)
      if (verb == PathData.DONE) break
      val stride = verbStride(verb)
      if (stride <= 0 || i + stride > data.size || !appendVerb(builder, verb, data, i)) {
        return null
      }
      i += stride
    }
    builder.detach()
  }
}

private fun verbStride(verb: Int): Int =
  when (verb) {
    PathData.MOVE -> 3
    PathData.LINE -> 5
    PathData.QUADRATIC -> 7
    PathData.CONIC -> 8
    PathData.CUBIC -> 9
    PathData.CLOSE -> 1
    else -> -1
  }

private fun appendVerb(builder: PathBuilder, verb: Int, d: FloatArray, i: Int): Boolean =
  when (verb) {
    PathData.MOVE -> appendMoveOrLine(builder, isMove = true, d[i + 1], d[i + 2])
    PathData.LINE -> appendMoveOrLine(builder, isMove = false, d[i + 3], d[i + 4])
    PathData.QUADRATIC -> appendQuad(builder, d, i)
    PathData.CONIC -> appendConic(builder, d, i)
    PathData.CUBIC -> appendCubic(builder, d, i)
    PathData.CLOSE -> {
      builder.closePath()
      true
    }
    else -> false
  }

private fun appendMoveOrLine(builder: PathBuilder, isMove: Boolean, x: Float, y: Float): Boolean {
  if (!allFinite(x, y)) return false
  if (isMove) builder.moveTo(x, y) else builder.lineTo(x, y)
  return true
}

private fun appendQuad(builder: PathBuilder, d: FloatArray, i: Int): Boolean {
  val cx = d[i + 3]
  val cy = d[i + 4]
  val x = d[i + 5]
  val y = d[i + 6]
  if (!allFinite(cx, cy, x, y)) return false
  builder.quadTo(cx, cy, x, y)
  return true
}

private fun appendConic(builder: PathBuilder, d: FloatArray, i: Int): Boolean {
  val cx = d[i + 3]
  val cy = d[i + 4]
  val x = d[i + 5]
  val y = d[i + 6]
  val w = d[i + 7]
  if (!allFinite(cx, cy, x, y, w) || w < 0f) return false
  builder.conicTo(cx, cy, x, y, w)
  return true
}

private fun appendCubic(builder: PathBuilder, d: FloatArray, i: Int): Boolean {
  val c1x = d[i + 3]
  val c1y = d[i + 4]
  val c2x = d[i + 5]
  val c2y = d[i + 6]
  val x = d[i + 7]
  val y = d[i + 8]
  if (!allFinite(c1x, c1y, c2x, c2y, x, y)) return false
  builder.cubicTo(c1x, c1y, c2x, c2y, x, y)
  return true
}

private fun computeTotalLength(path: Path): Float {
  var total = 0f
  PathMeasure(path, false).use { pm ->
    do {
      total += pm.length
    } while (pm.nextContour())
  }
  return total
}

private fun sampleMatrixAtDistance(
  path: Path,
  target: Float,
  vOffset: Float,
  flags: Int,
): Matrix2D? = PathMeasure(path, false).use { pm -> findContourMatrix(pm, target, vOffset, flags) }

private fun findContourMatrix(
  pm: PathMeasure,
  target: Float,
  vOffset: Float,
  flags: Int,
): Matrix2D? {
  var cursor = 0f
  while (true) {
    val len = pm.length
    if (target <= cursor + len || !pm.nextContour()) {
      val local = (target - cursor).coerceIn(0f, len)
      val pos = pm.getPosition(local)
      val tan = pm.getTangent(local)
      return if (pos != null && tan != null) buildPathMatrix(pos, tan, vOffset, flags) else null
    }
    cursor += len
  }
}

private fun buildPathMatrix(pos: Point, tan: Point, vOffset: Float, flags: Int): Matrix2D? {
  val hasPos = (flags and MatrixFromPath.POSITION_MATRIX_FLAG) != 0
  val hasTan = (flags and MatrixFromPath.TANGENT_MATRIX_FLAG) != 0
  val cosVal = if (hasTan) tan.x else 1f
  val sinVal = if (hasTan) tan.y else 0f
  val tx = (if (hasPos) pos.x else 0f) - tan.y * vOffset
  val ty = (if (hasPos) pos.y else 0f) + tan.x * vOffset
  return if (allFinite(cosVal, sinVal, tx, ty)) {
    Matrix2D(cosVal, -sinVal, tx, sinVal, cosVal, ty)
  } else {
    null
  }
}

private fun mapFillMode(winding: Int): PathFillMode =
  when (winding) {
    1 -> PathFillMode.EVEN_ODD
    2 -> PathFillMode.INVERSE_EVEN_ODD
    3 -> PathFillMode.INVERSE_WINDING
    else -> PathFillMode.WINDING
  }

private fun mapPathOp(operation: Byte): PathOp? =
  when (operation) {
    PathCombine.OP_DIFFERENCE -> PathOp.DIFFERENCE
    PathCombine.OP_INTERSECT -> PathOp.INTERSECT
    PathCombine.OP_REVERSE_DIFFERENCE -> PathOp.REVERSE_DIFFERENCE
    PathCombine.OP_UNION -> PathOp.UNION
    PathCombine.OP_XOR -> PathOp.XOR
    else -> null
  }
