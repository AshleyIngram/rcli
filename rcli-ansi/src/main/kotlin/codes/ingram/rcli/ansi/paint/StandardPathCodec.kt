package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Flattened contour polyline in local RemoteCompose pixel coordinates. */
internal class PathContour(val xs: DoubleArray, val ys: DoubleArray, val closed: Boolean) {
  val size: Int
    get() = xs.size
}

/**
 * Pure-JVM codec for upstream [PathData] float streams: validates and parses verbs (`MOVE`, `LINE`,
 * `QUADRATIC`, `CONIC`, `CUBIC`, `CLOSE`, `DONE`), flattens curves with bounded subdivision, trims
 * contours by normalized arc length, and implements `tweenPath` / `combinePath`.
 */
internal object StandardPathCodec {

  /**
   * Parses and flattens [data] into contours. Returns `null` if [data] is malformed, truncated,
   * exceeds [MAX_PATH_FLOATS], or contains unknown verbs or non-finite coordinates.
   */
  fun parseContours(data: FloatArray): List<PathContour>? {
    if (data.isEmpty()) return emptyList()
    if (data.size > MAX_PATH_FLOATS) return null
    val builder = ContourBuilder()
    var i = 0
    while (i < data.size) {
      val verb = decodeVerb(data[i]) ?: return null
      if (verb == PathData.DONE) break
      val stride = verbStride(verb)
      if (i + stride > data.size) return null
      if (!builder.consumeVerb(verb, data, i)) return null
      i += stride
    }
    return builder.finish()
  }

  /**
   * Trims [contours] to the normalized arc-length interval `[startFraction, endFraction]`. Returns
   * empty when the interval is invalid, inverted, or out of range.
   */
  fun trimContours(
    contours: List<PathContour>,
    startFraction: Float,
    endFraction: Float,
  ): List<PathContour> {
    if (contours.isEmpty() || !StandardPaintSupport.allFinite(startFraction, endFraction)) {
      return emptyList()
    }
    if (startFraction >= endFraction || endFraction <= 0f || startFraction >= 1f) {
      return emptyList()
    }
    val s = startFraction.coerceIn(0f, 1f).toDouble()
    val e = endFraction.coerceIn(0f, 1f).toDouble()
    if (s == 0.0 && e == 1.0) return contours
    val totalLength = computeTotalLength(contours)
    if (!totalLength.isFinite() || totalLength <= 0.0) return emptyList()
    return sliceByArcLength(contours, totalLength * s, totalLength * e)
  }

  /**
   * Linearly interpolates two structurally compatible [PathData] arrays by [tween]. Returns `null`
   * if [tween] is non-finite, arrays differ in length or verb structure, or any output overflows.
   */
  fun interpolatePathData(path1: FloatArray, path2: FloatArray, tween: Float): FloatArray? {
    if (!tween.isFinite() || path1.size != path2.size || path1.size > MAX_PATH_FLOATS) return null
    if (path1.isEmpty()) return FloatArray(0)
    val out = FloatArray(path1.size)
    val length = interpolatePathLoop(path1, path2, out, tween.toDouble())
    return if (length < 0) null else out.copyOf(length)
  }

  /**
   * Combines two validated [PathData] arrays using a [PathCombine] operation byte. Returns `null`
   * if either path is malformed, exceeds size limits, or [operation] is unrecognized.
   *
   * Note: [PathCombine.OP_XOR], [PathCombine.OP_DIFFERENCE], [PathCombine.OP_REVERSE_DIFFERENCE],
   * and [PathCombine.OP_INTERSECT] are pure-JVM approximations rather than exact planar CSG boolean
   * operations.
   */
  fun combinePathData(path1: FloatArray, path2: FloatArray, operation: Byte): FloatArray? {
    val len1 = validPrefixLength(path1)
    val len2 = validPrefixLength(path2)
    if (len1 < 0 || len2 < 0) return null
    return when (operation) {
      PathCombine.OP_UNION,
      PathCombine.OP_XOR -> concatPathData(path1, len1, path2, len2)
      PathCombine.OP_DIFFERENCE -> path1.copyOf(len1)
      PathCombine.OP_REVERSE_DIFFERENCE -> path2.copyOf(len2)
      PathCombine.OP_INTERSECT -> intersectPathData(path1, len1, path2)
      else -> null
    }
  }

  private fun concatPathData(
    path1: FloatArray,
    len1: Int,
    path2: FloatArray,
    len2: Int,
  ): FloatArray? {
    var start2 = 0
    while (start2 < len2 && decodeVerb(path2[start2]) == PathData.CLOSE) {
      start2++
    }
    if (start2 >= len2) return path1.copyOf(len1)
    val tailLen2 = len2 - start2
    val needsMovePrefix = decodeVerb(path2[start2]) != PathData.MOVE
    val prefixLen = if (needsMovePrefix) MOVE_STRIDE else 0
    val total = len1 + prefixLen + tailLen2
    if (total > MAX_PATH_FLOATS) return null
    return FloatArray(total).also { out ->
      path1.copyInto(out, 0, 0, len1)
      if (needsMovePrefix) {
        out[len1] = PathData.MOVE_NAN
        out[len1 + 1] = 0f
        out[len1 + 2] = 0f
      }
      path2.copyInto(out, len1 + prefixLen, start2, len2)
    }
  }

  private fun intersectPathData(path1: FloatArray, len1: Int, path2: FloatArray): FloatArray {
    val c1 = parseContours(path1) ?: return FloatArray(0)
    val c2 = parseContours(path2) ?: return FloatArray(0)
    val b1 = computeBounds(c1) ?: return FloatArray(0)
    val b2 = computeBounds(c2) ?: return FloatArray(0)
    val overlaps = b1[0] <= b2[2] && b1[2] >= b2[0] && b1[1] <= b2[3] && b1[3] >= b2[1]
    return if (overlaps) path1.copyOf(len1) else FloatArray(0)
  }

  private class ContourBuilder {
    private val contours = ArrayList<PathContour>()
    private val curXs = ArrayList<Double>()
    private val curYs = ArrayList<Double>()
    private var totalPoints = 0
    private var curX = 0.0
    private var curY = 0.0
    private var startX = 0.0
    private var startY = 0.0
    private var hasCurrent = false

    fun consumeVerb(verb: Int, data: FloatArray, i: Int): Boolean =
      when (verb) {
        PathData.MOVE -> handleMove(data[i + 1], data[i + 2])
        PathData.LINE -> handleLine(data[i + 3], data[i + 4])
        PathData.QUADRATIC -> handleConic(data[i + 3], data[i + 4], data[i + 5], data[i + 6], 1f)
        PathData.CONIC ->
          handleConic(data[i + 3], data[i + 4], data[i + 5], data[i + 6], data[i + 7])
        PathData.CUBIC ->
          handleCubic(
            data[i + 3],
            data[i + 4],
            data[i + 5],
            data[i + 6],
            data[i + 7],
            data[i + 8],
          )
        PathData.CLOSE -> handleClose()
        else -> false
      }

    fun finish(): List<PathContour> {
      flushContour(closed = false)
      return contours
    }

    private fun handleMove(x: Float, y: Float): Boolean {
      if (!StandardPaintSupport.allFinite(x, y)) return false
      flushContour(closed = false)
      startX = x.toDouble()
      startY = y.toDouble()
      curX = startX
      curY = startY
      hasCurrent = true
      return appendPoint(curX, curY)
    }

    private fun handleLine(x: Float, y: Float): Boolean {
      if (!StandardPaintSupport.allFinite(x, y)) return false
      if (!ensureStarted()) return false
      curX = x.toDouble()
      curY = y.toDouble()
      return appendPoint(curX, curY)
    }

    private fun handleConic(cx: Float, cy: Float, x: Float, y: Float, w: Float): Boolean {
      if (!StandardPaintSupport.allFinite(cx, cy, x, y, w) || w < 0f || !ensureStarted()) {
        return false
      }
      val x0 = curX
      val y0 = curY
      val dcx = cx.toDouble()
      val dcy = cy.toDouble()
      val x1 = x.toDouble()
      val y1 = y.toDouble()
      val dw = w.toDouble()
      for (step in 1..CONIC_SUBDIVISIONS) {
        val t = step.toDouble() / CONIC_SUBDIVISIONS
        val u = 1.0 - t
        val a = u * u
        val b = 2.0 * u * t * dw
        val c = t * t
        val denom = a + b + c
        val px = (a * x0 + b * dcx + c * x1) / denom
        val py = (a * y0 + b * dcy + c * y1) / denom
        if (!appendPoint(px, py)) return false
      }
      curX = x1
      curY = y1
      return true
    }

    private fun handleCubic(
      c1x: Float,
      c1y: Float,
      c2x: Float,
      c2y: Float,
      x: Float,
      y: Float,
    ): Boolean {
      if (!StandardPaintSupport.allFinite(c1x, c1y, c2x, c2y, x, y) || !ensureStarted()) {
        return false
      }
      val x0 = curX
      val y0 = curY
      val dx1 = c1x.toDouble()
      val dy1 = c1y.toDouble()
      val dx2 = c2x.toDouble()
      val dy2 = c2y.toDouble()
      val x3 = x.toDouble()
      val y3 = y.toDouble()
      for (step in 1..CUBIC_SUBDIVISIONS) {
        val t = step.toDouble() / CUBIC_SUBDIVISIONS
        val u = 1.0 - t
        val u2 = u * u
        val t2 = t * t
        val px = u2 * u * x0 + 3.0 * u2 * t * dx1 + 3.0 * u * t2 * dx2 + t2 * t * x3
        val py = u2 * u * y0 + 3.0 * u2 * t * dy1 + 3.0 * u * t2 * dy2 + t2 * t * y3
        if (!appendPoint(px, py)) return false
      }
      curX = x3
      curY = y3
      return true
    }

    private fun handleClose(): Boolean {
      if (!hasCurrent) return true
      if (curX != startX || curY != startY) {
        if (!appendPoint(startX, startY)) return false
      }
      curX = startX
      curY = startY
      flushContour(closed = true)
      return true
    }

    private fun ensureStarted(): Boolean {
      if (!hasCurrent) {
        startX = 0.0
        startY = 0.0
        curX = 0.0
        curY = 0.0
        hasCurrent = true
      }
      return if (curXs.isEmpty()) appendPoint(curX, curY) else true
    }

    private fun appendPoint(x: Double, y: Double): Boolean {
      if (!x.isFinite() || !y.isFinite() || totalPoints >= MAX_TOTAL_POINTS) return false
      curXs.add(x)
      curYs.add(y)
      totalPoints++
      return true
    }

    private fun flushContour(closed: Boolean) {
      if (curXs.isNotEmpty()) {
        contours.add(PathContour(curXs.toDoubleArray(), curYs.toDoubleArray(), closed))
        curXs.clear()
        curYs.clear()
      }
    }
  }

  /**
   * Samples position and unit tangent along [contours] at normalized arc-length [fraction]
   * (`0f..1f`), returning `null` if [fraction] is non-finite or total path length is zero.
   */
  fun samplePosTan(contours: List<PathContour>, fraction: Float): PathPosTan? {
    if (!fraction.isFinite()) return null
    val totalLength = computeTotalLength(contours)
    if (!totalLength.isFinite() || totalLength <= 0.0) return null
    val target = fraction.coerceIn(0f, 1f).toDouble() * totalLength
    return findPosTanAtDistance(contours, target)
  }
}

/** Sampled point and unit tangent vector along a parsed path contour. */
internal data class PathPosTan(
  val x: Double,
  val y: Double,
  val tanX: Double,
  val tanY: Double,
)

private fun findPosTanAtDistance(contours: List<PathContour>, target: Double): PathPosTan? {
  var cursor = 0.0
  var lastValid: PathPosTan? = null
  for (c in contours) {
    for (i in 0 until c.size - 1) {
      val dx = c.xs[i + 1] - c.xs[i]
      val dy = c.ys[i + 1] - c.ys[i]
      val segLen = hypot(dx, dy)
      if (!segLen.isFinite() || segLen <= 0.0) continue
      val tanX = dx / segLen
      val tanY = dy / segLen
      if (target <= cursor + segLen) {
        val t = ((target - cursor) / segLen).coerceIn(0.0, 1.0)
        return PathPosTan(c.xs[i] + dx * t, c.ys[i] + dy * t, tanX, tanY)
      }
      cursor += segLen
      lastValid = PathPosTan(c.xs[i + 1], c.ys[i + 1], tanX, tanY)
    }
  }
  return lastValid
}

private const val MAX_PATH_FLOATS = 100_000
private const val MAX_TOTAL_POINTS = 16_384
private const val CONIC_SUBDIVISIONS = 12
private const val CUBIC_SUBDIVISIONS = 16
private const val MOVE_STRIDE = 3
private const val LINE_STRIDE = 5
private const val QUAD_STRIDE = 7
private const val CONIC_STRIDE = 8
private const val CUBIC_STRIDE = 9

private fun interpolatePathLoop(
  path1: FloatArray,
  path2: FloatArray,
  out: FloatArray,
  t: Double,
): Int {
  var i = 0
  while (i < path1.size) {
    val verb = decodeVerb(path1[i])
    val stride = if (verb != null && verb == decodeVerb(path2[i])) verbStride(verb) else -1
    if (verb == null || stride < 0 || i + stride > path1.size) return -1
    out[i] = path1[i]
    val opStart = firstOperandOffset(verb)
    if (opStart == PADDED_OPERAND_OFFSET) {
      out[i + 1] = 0f
      out[i + 2] = 0f
    }
    val operandsOk =
      interpolateOperands(path1, path2, out, i + opStart, i + stride, t) &&
        (verb != PathData.CONIC || (path1[i + 7] >= 0f && path2[i + 7] >= 0f && out[i + 7] >= 0f))
    if (!operandsOk) return -1
    if (verb == PathData.DONE) return i + 1
    i += stride
  }
  return path1.size
}

private fun validPrefixLength(data: FloatArray): Int {
  if (data.size > MAX_PATH_FLOATS) return -1
  var i = 0
  while (i < data.size) {
    val verb = decodeVerb(data[i]) ?: return -1
    if (verb == PathData.DONE) return i
    val stride = verbStride(verb)
    if (i + stride > data.size || !operandsValid(verb, data, i)) return -1
    i += stride
  }
  return data.size
}

private fun operandsValid(verb: Int, data: FloatArray, index: Int): Boolean {
  val stride = verbStride(verb)
  for (k in firstOperandOffset(verb) until stride) {
    if (!data[index + k].isFinite()) return false
  }
  return verb != PathData.CONIC || data[index + 7] >= 0f
}

private fun interpolateOperands(
  p1: FloatArray,
  p2: FloatArray,
  out: FloatArray,
  from: Int,
  until: Int,
  t: Double,
): Boolean {
  for (k in from until until) {
    val a = p1[k]
    val b = p2[k]
    if (!a.isFinite() || !b.isFinite()) return false
    val v = a.toDouble() + (b.toDouble() - a.toDouble()) * t
    if (!v.isFinite() || abs(v) > Float.MAX_VALUE) return false
    out[k] = v.toFloat()
  }
  return true
}

private fun decodeVerb(token: Float): Int? {
  if (!token.isNaN() || !Utils.isNanId(token)) return null
  val verb = Utils.idFromNan(token)
  return if (verb in PathData.MOVE..PathData.DONE) verb else null
}

private fun firstOperandOffset(verb: Int): Int =
  when (verb) {
    PathData.MOVE -> 1
    PathData.LINE,
    PathData.QUADRATIC,
    PathData.CONIC,
    PathData.CUBIC -> PADDED_OPERAND_OFFSET
    else -> verbStride(verb)
  }

private fun verbStride(verb: Int): Int =
  when (verb) {
    PathData.MOVE -> MOVE_STRIDE
    PathData.LINE -> LINE_STRIDE
    PathData.QUADRATIC -> QUAD_STRIDE
    PathData.CONIC -> CONIC_STRIDE
    PathData.CUBIC -> CUBIC_STRIDE
    else -> 1
  }

private const val PADDED_OPERAND_OFFSET = 3

private fun computeTotalLength(contours: List<PathContour>): Double {
  var total = 0.0
  for (c in contours) {
    for (i in 0 until c.size - 1) {
      total += hypot(c.xs[i + 1] - c.xs[i], c.ys[i + 1] - c.ys[i])
    }
  }
  return total
}

private fun computeBounds(contours: List<PathContour>): DoubleArray? {
  var minX = Double.POSITIVE_INFINITY
  var minY = Double.POSITIVE_INFINITY
  var maxX = Double.NEGATIVE_INFINITY
  var maxY = Double.NEGATIVE_INFINITY
  var found = false
  for (c in contours) {
    for (i in 0 until c.size) {
      minX = min(minX, c.xs[i])
      minY = min(minY, c.ys[i])
      maxX = max(maxX, c.xs[i])
      maxY = max(maxY, c.ys[i])
      found = true
    }
  }
  return if (found) doubleArrayOf(minX, minY, maxX, maxY) else null
}

private fun sliceByArcLength(
  contours: List<PathContour>,
  targetStart: Double,
  targetEnd: Double,
): List<PathContour> {
  val result = ArrayList<PathContour>()
  val cursor = DoubleArray(1)
  for (c in contours) {
    if (c.size < 2) continue
    sliceSingleContour(c, cursor, targetStart, targetEnd)?.let(result::add)
  }
  return result
}

private fun sliceSingleContour(
  contour: PathContour,
  cursor: DoubleArray,
  targetStart: Double,
  targetEnd: Double,
): PathContour? {
  val xs = ArrayList<Double>()
  val ys = ArrayList<Double>()
  for (i in 0 until contour.size - 1) {
    val segLen = hypot(contour.xs[i + 1] - contour.xs[i], contour.ys[i + 1] - contour.ys[i])
    val dist = cursor[0]
    val nextDist = dist + segLen
    cursor[0] = nextDist
    if (segLen <= 0.0 || nextDist <= targetStart || dist >= targetEnd) continue
    val t0 = ((targetStart - dist) / segLen).coerceIn(0.0, 1.0)
    val t1 = ((targetEnd - dist) / segLen).coerceIn(0.0, 1.0)
    if (xs.isEmpty()) {
      xs.add(contour.xs[i] + (contour.xs[i + 1] - contour.xs[i]) * t0)
      ys.add(contour.ys[i] + (contour.ys[i + 1] - contour.ys[i]) * t0)
    }
    xs.add(contour.xs[i] + (contour.xs[i + 1] - contour.xs[i]) * t1)
    ys.add(contour.ys[i] + (contour.ys[i + 1] - contour.ys[i]) * t1)
  }
  return if (xs.size >= 2) PathContour(xs.toDoubleArray(), ys.toDoubleArray(), closed = false)
  else null
}
