package codes.ingram.rcli.ansi.canvas

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.TerminalColor
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 2x4 sub-cell dot canvas encoded as Unicode Braille patterns (`U+2800..U+28FF`).
 *
 * Each terminal cell covers 2x4 dots in ISO/TR 11548-1 bit order. Non-finite coordinates (`NaN`,
 * `±Infinity`) and negative radii are ignored safely.
 */
class BrailleCanvas(val columns: Int, val rows: Int) {
  private val masks: ByteArray
  private val colors: Array<TerminalColor?>

  init {
    require(columns in 0..MAX_COLUMNS) { "columns must be in 0..$MAX_COLUMNS, was $columns" }
    require(rows in 0..MAX_ROWS) { "rows must be in 0..$MAX_ROWS, was $rows" }
    val totalCells = columns.toLong() * rows.toLong()
    require(totalCells <= MAX_CELLS) { "canvas ${columns}x$rows exceeds max $MAX_CELLS cells" }
    masks = ByteArray(totalCells.toInt())
    colors = arrayOfNulls(totalCells.toInt())
  }

  /** Horizontal dot resolution (`columns * 2`). */
  val pixelWidth: Int = columns * DOT_COLS

  /** Vertical dot resolution (`rows * 4`). */
  val pixelHeight: Int = rows * DOT_ROWS

  private val isEmpty: Boolean = pixelWidth == 0 || pixelHeight == 0

  /**
   * Sets dot `(x, y)` and optionally updates its cell foreground [color]; ignores out-of-bounds.
   */
  fun setDot(x: Int, y: Int, color: TerminalColor? = null) {
    if (x !in 0 until pixelWidth || y !in 0 until pixelHeight) return
    val idx = (y / DOT_ROWS) * columns + (x / DOT_COLS)
    val bit = DOT_BITS[((x % DOT_COLS) shl 2) or (y % DOT_ROWS)]
    masks[idx] = ((masks[idx].toInt() and 0xFF) or bit).toByte()
    if (color != null) colors[idx] = color
  }

  /** Clears dot `(x, y)` and clears the cell color if its mask becomes zero. */
  fun clearDot(x: Int, y: Int) {
    if (x !in 0 until pixelWidth || y !in 0 until pixelHeight) return
    val idx = (y / DOT_ROWS) * columns + (x / DOT_COLS)
    val bit = DOT_BITS[((x % DOT_COLS) shl 2) or (y % DOT_ROWS)]
    val next = (masks[idx].toInt() and 0xFF) and bit.inv()
    masks[idx] = next.toByte()
    if (next == 0) colors[idx] = null
  }

  /** Returns `true` if dot `(x, y)` is set, or `false` if unset or out of bounds. */
  fun getDot(x: Int, y: Int): Boolean {
    if (x !in 0 until pixelWidth || y !in 0 until pixelHeight) return false
    val idx = (y / DOT_ROWS) * columns + (x / DOT_COLS)
    val bit = DOT_BITS[((x % DOT_COLS) shl 2) or (y % DOT_ROWS)]
    return ((masks[idx].toInt() and 0xFF) and bit) != 0
  }

  /** Returns the Unicode Braille character (`U+2800..U+28FF`) at cell `(col, row)`. */
  fun cellChar(col: Int, row: Int): Char {
    if (col !in 0 until columns || row !in 0 until rows) {
      throw IndexOutOfBoundsException("($col, $row) out of bounds for ${columns}x$rows canvas")
    }
    return (BRAILLE_BASE + (masks[row * columns + col].toInt() and 0xFF)).toChar()
  }

  /** Clears all dots and cell colors. */
  fun clear() {
    masks.fill(0)
    colors.fill(null)
  }

  /** Rasterizes a line from `(x0, y0)` to `(x1, y1)` using clipped Bresenham stepping. */
  fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, color: TerminalColor? = null) {
    if (isEmpty || !allFinite(x0, y0, x1, y1)) return
    drawClippedLine(x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble(), color)
  }

  /** Rasterizes a circle centered at `(cx, cy)` with [radius]; negative radii are ignored. */
  fun drawCircle(
    cx: Float,
    cy: Float,
    radius: Float,
    filled: Boolean = false,
    color: TerminalColor? = null,
  ) {
    if (isEmpty || !allFinite(cx, cy, radius) || radius < 0f) return
    val dcx = cx.toDouble()
    val dcy = cy.toDouble()
    val dr = radius.toDouble()
    if (dr == 0.0) setDotDouble(dcx, dcy, color)
    else renderEllipse(Ellipse.of(dcx - dr, dcy - dr, dcx + dr, dcy + dr), filled, null, color)
  }

  /** Rasterizes an axis-aligned oval bounded by `[left, right] x [top, bottom]`. */
  fun drawOval(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    filled: Boolean = false,
    color: TerminalColor? = null,
  ) {
    if (isEmpty || !allFinite(left, top, right, bottom)) return
    val bounds = Ellipse.of(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    renderEllipse(bounds, filled, null, color)
  }

  /** Rasterizes an elliptical arc (`0°` = 3 o'clock, positive [sweepAngleDeg] clockwise). */
  fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngleDeg: Float,
    sweepAngleDeg: Float,
    color: TerminalColor? = null,
  ) {
    if (
      isEmpty ||
        sweepAngleDeg == 0f ||
        !allFinite(left, top, right, bottom, startAngleDeg, sweepAngleDeg)
    )
      return
    val e = Ellipse.of(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    val arc =
      if (abs(sweepAngleDeg) >= FULL_CIRCLE_DEG) null
      else Arc(startAngleDeg.toDouble(), sweepAngleDeg.toDouble())
    renderEllipse(e, filled = false, arc = arc, color = color)
  }

  /**
   * Rasterizes an outlined pie-wedge sector (`0°` = 3 o'clock, positive [sweepAngleDeg] clockwise).
   */
  fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngleDeg: Float,
    sweepAngleDeg: Float,
    color: TerminalColor? = null,
  ) {
    if (
      isEmpty ||
        sweepAngleDeg == 0f ||
        !allFinite(left, top, right, bottom, startAngleDeg, sweepAngleDeg)
    )
      return
    val e = Ellipse.of(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    if (e.isOutside(pixelWidth, pixelHeight)) return
    if (abs(sweepAngleDeg) >= FULL_CIRCLE_DEG) {
      renderEllipse(e, filled = false, arc = null, color = color)
      return
    }
    val arc = Arc(startAngleDeg.toDouble(), sweepAngleDeg.toDouble())
    renderEllipse(e, filled = false, arc = arc, color = color)
    if (e.rx > 0.0 && e.ry > 0.0) {
      val sTrig = trigDeg(arc.startDeg)
      val eTrig = trigDeg(arc.startDeg + arc.sweepDeg)
      drawClippedLine(e.cx, e.cy, e.cx + e.rx * sTrig[0], e.cy + e.ry * sTrig[1], color)
      drawClippedLine(e.cx, e.cy, e.cx + e.rx * eTrig[0], e.cy + e.ry * eTrig[1], color)
    }
  }

  /**
   * Rasterizes a filled pie-wedge sector (`0°` = 3 o'clock, positive [sweepAngleDeg] clockwise).
   */
  fun fillSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngleDeg: Float,
    sweepAngleDeg: Float,
    color: TerminalColor? = null,
  ) {
    if (
      isEmpty ||
        sweepAngleDeg == 0f ||
        !allFinite(left, top, right, bottom, startAngleDeg, sweepAngleDeg)
    )
      return
    val e = Ellipse.of(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    val arc =
      if (abs(sweepAngleDeg) >= FULL_CIRCLE_DEG) null
      else Arc(startAngleDeg.toDouble(), sweepAngleDeg.toDouble())
    renderEllipse(e, filled = true, arc = arc, color = color)
  }

  /** Connects [count] consecutive `(xs[i], ys[i])` vertices with lines, closing if [closed]. */
  fun drawPolyline(
    xs: FloatArray,
    ys: FloatArray,
    count: Int = minOf(xs.size, ys.size),
    closed: Boolean = false,
    color: TerminalColor? = null,
  ) {
    require(count in 0..minOf(xs.size, ys.size)) { "count $count out of bounds" }
    if (count == 0 || isEmpty) return
    if (count == 1) {
      if (allFinite(xs[0], ys[0])) setDotDouble(xs[0].toDouble(), ys[0].toDouble(), color)
      return
    }
    for (i in 0 until count - 1) drawLine(xs[i], ys[i], xs[i + 1], ys[i + 1], color)
    if (closed) drawLine(xs[count - 1], ys[count - 1], xs[0], ys[0], color)
  }

  /** Fills a simple or concave polygon of [count] vertices using scanline even-odd winding. */
  fun fillPolygon(
    xs: FloatArray,
    ys: FloatArray,
    count: Int = minOf(xs.size, ys.size),
    color: TerminalColor? = null,
  ) {
    require(count in 0..minOf(xs.size, ys.size)) { "count $count out of bounds" }
    if (count < 3 || isEmpty) return
    var minY = Double.POSITIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    for (i in 0 until count) {
      if (!allFinite(xs[i], ys[i])) return
      minY = min(minY, ys[i].toDouble())
      maxY = max(maxY, ys[i].toDouble())
    }
    val maxYBound = (pixelHeight - 1).toDouble()
    if (maxY < 0.0 || minY > maxYBound) return
    val xsBuf = DoubleArray(count)
    for (py in max(0.0, floor(minY)).toInt()..min(maxYBound, ceil(maxY)).toInt()) {
      fillScanline(py, xs, ys, count, xsBuf, color)
    }
  }

  /** Composites non-empty Braille cells onto [grid] starting at `(originCol, originRow)`. */
  fun compositeOnto(
    grid: CellGrid,
    originCol: Int = 0,
    originRow: Int = 0,
    defaultFg: TerminalColor = TerminalColor.Default,
    attrs: CellAttrs = CellAttrs.NONE,
    preserveBackground: Boolean = true,
  ) {
    val clip = grid.currentClip
    if (clip.isEmpty || isEmpty) return
    val rStart = max(0L, clip.top.toLong() - originRow.toLong())
    val rEnd = min(rows.toLong(), clip.bottom.toLong() - originRow.toLong())
    val cStart = max(0L, clip.left.toLong() - originCol.toLong())
    val cEnd = min(columns.toLong(), clip.right.toLong() - originCol.toLong())
    if (rStart >= rEnd || cStart >= cEnd) return
    val colRange = cStart.toInt() until cEnd.toInt()
    val paint = CompositePaint(defaultFg, attrs, preserveBackground)
    for (row in rStart.toInt() until rEnd.toInt()) {
      compositeRow(grid, row, originRow + row, originCol, colRange, paint)
    }
  }

  private fun compositeRow(
    grid: CellGrid,
    srcRow: Int,
    dstRow: Int,
    originCol: Int,
    colRange: IntRange,
    paint: CompositePaint,
  ) {
    val rowOffset = srcRow * columns
    var savedContCol = -1
    var savedContBg: TerminalColor = TerminalColor.Default
    for (col in colRange) {
      val bits = masks[rowOffset + col].toInt() and 0xFF
      if (bits == 0) continue
      val dstCol = originCol + col
      val existing = grid[dstCol, dstRow]
      val bg =
        when {
          !paint.preserveBackground -> TerminalColor.Default
          dstCol == savedContCol -> savedContBg
          else -> existing.bg
        }
      if (paint.preserveBackground && existing.displayWidth == 2 && dstCol + 1 < grid.columns) {
        savedContCol = dstCol + 1
        savedContBg = grid[dstCol + 1, dstRow].bg
      }
      val rawChar = (BRAILLE_BASE + bits).toChar()
      val mergedChar =
        if (paint.preserveBackground) mergeBrailleChar(rawChar, existing.grapheme) else rawChar
      val fg = colors[rowOffset + col] ?: paint.defaultFg
      grid[dstCol, dstRow] = Cell(mergedChar.toString(), fg, bg, paint.attrs)
    }
  }

  private fun renderEllipse(e: Ellipse, filled: Boolean, arc: Arc?, color: TerminalColor?) {
    if (e.isOutside(pixelWidth, pixelHeight)) return
    if (e.rx == 0.0 && e.ry == 0.0) {
      setDotDouble(e.cx, e.cy, color)
      return
    }
    if (e.rx == 0.0 || e.ry == 0.0) {
      drawClippedLine(e.x0, e.y0, e.x1, e.y1, color)
      return
    }
    if (filled) {
      fillEllipse(e, arc, color)
      outlineEllipse(e, arc, color)
    } else {
      outlineEllipse(e, arc, color)
    }
  }

  private fun fillEllipse(e: Ellipse, arc: Arc?, color: TerminalColor?) {
    val maxX = (pixelWidth - 1).toDouble()
    for (py in
      max(0.0, floor(e.y0)).toInt()..min((pixelHeight - 1).toDouble(), ceil(e.y1)).toInt()) {
      val rem = 1.0 - ((py - e.cy) / e.ry).let { it * it }
      if (rem < 0.0) continue
      val span = e.rx * sqrt(rem)
      for (px in
        max(0.0, ceil(e.cx - span - EPS)).toInt()..min(maxX, floor(e.cx + span + EPS)).toInt()) {
        if (arc == null || isPointInArc(e, px.toDouble(), py.toDouble(), arc)) setDot(px, py, color)
      }
    }
  }

  private fun outlineEllipse(e: Ellipse, arc: Arc?, color: TerminalColor?) {
    if (arc != null) {
      val sTrig = trigDeg(arc.startDeg)
      val eTrig = trigDeg(arc.startDeg + arc.sweepDeg)
      setDotDouble(e.cx + e.rx * sTrig[0], e.cy + e.ry * sTrig[1], color)
      setDotDouble(e.cx + e.rx * eTrig[0], e.cy + e.ry * eTrig[1], color)
    }
    val yEnd = min((pixelHeight - 1).toDouble(), ceil(e.y1)).toInt()
    for (py in max(0.0, floor(e.y0)).toInt()..yEnd) {
      val rem = 1.0 - ((py - e.cy) / e.ry).let { it * it }
      if (rem < 0.0) continue
      val span = e.rx * sqrt(rem)
      plotArcDot(e, e.cx - span, py.toDouble(), arc, color)
      plotArcDot(e, e.cx + span, py.toDouble(), arc, color)
    }
    val xEnd = min((pixelWidth - 1).toDouble(), ceil(e.x1)).toInt()
    for (px in max(0.0, floor(e.x0)).toInt()..xEnd) {
      val rem = 1.0 - ((px - e.cx) / e.rx).let { it * it }
      if (rem < 0.0) continue
      val span = e.ry * sqrt(rem)
      plotArcDot(e, px.toDouble(), e.cy - span, arc, color)
      plotArcDot(e, px.toDouble(), e.cy + span, arc, color)
    }
  }

  private fun plotArcDot(e: Ellipse, x: Double, y: Double, arc: Arc?, color: TerminalColor?) {
    if (arc == null || isPointInArc(e, x, y, arc)) setDotDouble(x, y, color)
  }

  private fun fillScanline(
    py: Int,
    xs: FloatArray,
    ys: FloatArray,
    count: Int,
    buf: DoubleArray,
    color: TerminalColor?,
  ) {
    val scanY = py.toDouble()
    var n = 0
    var prev = count - 1
    for (curr in 0 until count) {
      val yi = ys[curr].toDouble()
      val yj = ys[prev].toDouble()
      if ((yi <= scanY) != (yj <= scanY)) {
        buf[n++] =
          scanlineCrossingX(scanY, xs[curr].toDouble(), yi, xs[prev].toDouble(), yj, pixelWidth)
      }
      prev = curr
    }
    if (n < 2) return
    buf.sort(0, n)
    val maxX = (pixelWidth - 1).toDouble()
    var idx = 0
    while (idx + 1 < n) {
      if (buf[idx + 1] >= 0.0 && buf[idx] <= maxX) {
        for (px in
          max(0.0, ceil(buf[idx] - EPS)).toInt()..min(maxX, floor(buf[idx + 1] + EPS)).toInt()) {
          setDot(px, py, color)
        }
      }
      idx += 2
    }
  }

  internal fun drawClippedLine(
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
    color: TerminalColor?,
  ) {
    if (isEmpty || !allFiniteDoubles(x0, y0, x1, y1)) return
    val seg = doubleArrayOf(x0, y0, x1, y1)
    if (!clipSegment(seg, (pixelWidth - 1).toDouble(), (pixelHeight - 1).toDouble())) return
    var x = seg[0].roundToInt().coerceIn(0, pixelWidth - 1)
    var y = seg[1].roundToInt().coerceIn(0, pixelHeight - 1)
    val ex = seg[2].roundToInt().coerceIn(0, pixelWidth - 1)
    val ey = seg[3].roundToInt().coerceIn(0, pixelHeight - 1)
    val dx = abs(ex - x)
    val sx = if (x < ex) 1 else -1
    val dy = -abs(ey - y)
    val sy = if (y < ey) 1 else -1
    var err = dx + dy
    while (true) {
      setDot(x, y, color)
      if (x == ex && y == ey) break
      val e2 = err * 2
      if (e2 >= dy) {
        err += dy
        x += sx
      }
      if (e2 <= dx) {
        err += dx
        y += sy
      }
    }
  }

  private fun setDotDouble(x: Double, y: Double, color: TerminalColor?) {
    if (x in -0.5..(pixelWidth - 0.5) && y in -0.5..(pixelHeight - 0.5))
      setDot(x.roundToInt(), y.roundToInt(), color)
  }
}

private const val BRAILLE_BASE = 0x2800
private const val BRAILLE_END = 0x28FF

/**
 * Merges incoming Braille glyph [incoming] (`U+2800..U+28FF`) with any existing Braille cell
 * [existingGrapheme] so crossing strokes preserve earlier dots instead of punching holes in them.
 */
internal fun mergeBrailleChar(incoming: Char, existingGrapheme: String): Char {
  if (incoming.code !in BRAILLE_BASE..BRAILLE_END || existingGrapheme.length != 1) return incoming
  val existingCode = existingGrapheme[0].code
  return if (existingCode in BRAILLE_BASE..BRAILLE_END) {
    val mergedBits = (incoming.code - BRAILLE_BASE) or (existingCode - BRAILLE_BASE)
    (BRAILLE_BASE + mergedBits).toChar()
  } else {
    incoming
  }
}

private const val DOT_COLS = 2
private const val DOT_ROWS = 4
private const val MAX_COLUMNS = Int.MAX_VALUE / DOT_COLS
private const val MAX_ROWS = Int.MAX_VALUE / DOT_ROWS
private const val MAX_CELLS = 1_000_000L
private const val FULL_CIRCLE_DEG = 360f
private const val EPS = 1e-9
private const val ANGLE_EPS = 1e-6
internal const val LARGE_COORD_THRESHOLD = 1e12
private const val CLIP_LEFT = 1
private const val CLIP_RIGHT = 2
private const val CLIP_BOTTOM = 4
private const val CLIP_TOP = 8
internal val HIGH_PRECISION_MC = MathContext(160, RoundingMode.HALF_EVEN)
private val SQRT_HALF = sqrt(0.5)
private val DOT_BITS = intArrayOf(0x01, 0x02, 0x04, 0x40, 0x08, 0x10, 0x20, 0x80)

private class CompositePaint(
  val defaultFg: TerminalColor,
  val attrs: CellAttrs,
  val preserveBackground: Boolean,
)

private class Arc(val startDeg: Double, val sweepDeg: Double)

private class Ellipse(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
  val cx = (x0 + x1) * 0.5
  val cy = (y0 + y1) * 0.5
  val rx = (x1 - x0) * 0.5
  val ry = (y1 - y0) * 0.5

  fun isOutside(w: Int, h: Int): Boolean = x1 < -0.5 || x0 > w - 0.5 || y1 < -0.5 || y0 > h - 0.5

  companion object {
    fun of(l: Double, t: Double, r: Double, b: Double): Ellipse =
      Ellipse(min(l, r), min(t, b), max(l, r), max(t, b))
  }
}

private fun allFinite(vararg values: Float): Boolean = values.all { it.isFinite() }

private fun allFiniteDoubles(vararg values: Double): Boolean = values.all { it.isFinite() }

private fun trigDeg(deg: Double): DoubleArray {
  val norm = ((deg % 360.0) + 360.0) % 360.0
  val q = floor((norm + 45.0) / 90.0).toInt()
  val rem = norm - q * 90.0
  val c: Double
  val s: Double
  if (abs(rem) == 45.0) {
    c = SQRT_HALF
    s = if (rem > 0.0) SQRT_HALF else -SQRT_HALF
  } else {
    val rad = Math.toRadians(rem)
    c = cos(rad)
    s = sin(rad)
  }
  return when (q and 3) {
    0 -> doubleArrayOf(c, s)
    1 -> doubleArrayOf(-s, c)
    2 -> doubleArrayOf(-c, -s)
    else -> doubleArrayOf(s, -c)
  }
}

private fun isPointInArc(e: Ellipse, x: Double, y: Double, arc: Arc): Boolean {
  val nx = (x - e.cx) / e.rx
  val ny = (y - e.cy) / e.ry
  if (nx == 0.0 && ny == 0.0) return true
  val angle = Math.toDegrees(atan2(ny, nx))
  val raw = (if (arc.sweepDeg > 0.0) angle - arc.startDeg else arc.startDeg - angle) % 360.0
  val delta = if (raw < 0.0) raw + 360.0 else raw
  return delta <= abs(arc.sweepDeg) + ANGLE_EPS || delta >= 360.0 - ANGLE_EPS
}

private fun scanlineCrossingX(
  scanY: Double,
  xi: Double,
  yi: Double,
  xj: Double,
  yj: Double,
  pixelWidth: Int,
): Double {
  if (max(max(abs(xi), abs(yi)), max(abs(xj), abs(yj))) <= LARGE_COORD_THRESHOLD) {
    return xi + (scanY - yi) * (xj - xi) / (yj - yi)
  }
  val bXi = BigDecimal(xi)
  val bYi = BigDecimal(yi)
  val num =
    BigDecimal(scanY)
      .subtract(bYi, HIGH_PRECISION_MC)
      .multiply(BigDecimal(xj).subtract(bXi, HIGH_PRECISION_MC), HIGH_PRECISION_MC)
  val den = BigDecimal(yj).subtract(bYi, HIGH_PRECISION_MC)
  val crossing = bXi.add(num.divide(den, HIGH_PRECISION_MC), HIGH_PRECISION_MC)
  val lo = BigDecimal(-1.0)
  val hi = BigDecimal(pixelWidth.toDouble() + 1.0)
  return when {
    crossing < lo -> -1.0
    crossing > hi -> pixelWidth.toDouble() + 1.0
    else -> crossing.toDouble()
  }
}

private fun outCode(x: Double, y: Double, maxX: Double, maxY: Double): Int {
  var code = 0
  if (x < 0.0) code = code or CLIP_LEFT else if (x > maxX) code = code or CLIP_RIGHT
  if (y < 0.0) code = code or CLIP_TOP else if (y > maxY) code = code or CLIP_BOTTOM
  return code
}

private fun clipSegment(seg: DoubleArray, maxX: Double, maxY: Double): Boolean {
  if (max(max(abs(seg[0]), abs(seg[1])), max(abs(seg[2]), abs(seg[3]))) > LARGE_COORD_THRESHOLD) {
    val coords =
      arrayOf(
        BigDecimal(seg[0]),
        BigDecimal(seg[1]),
        BigDecimal(seg[2]),
        BigDecimal(seg[3]),
      )
    val clipped = clipBigDecimalSegment(coords, 0.0, 0.0, maxX, maxY) ?: return false
    clipped.copyInto(seg)
    return true
  }
  var c0 = outCode(seg[0], seg[1], maxX, maxY)
  var c1 = outCode(seg[2], seg[3], maxX, maxY)
  var remaining = 8
  while (remaining-- > 0) {
    if ((c0 or c1) == 0) return true
    if ((c0 and c1) != 0) return false
    val out = if (c0 != 0) c0 else c1
    val pt = intersectClipEdge(out, seg, maxX, maxY) ?: return false
    if (out == c0) {
      seg[0] = pt[0]
      seg[1] = pt[1]
      c0 = outCode(seg[0], seg[1], maxX, maxY)
    } else {
      seg[2] = pt[0]
      seg[3] = pt[1]
      c1 = outCode(seg[2], seg[3], maxX, maxY)
    }
  }
  return false
}

/**
 * Clips a high-precision [BigDecimal] segment `[x0, y0, x1, y1]` to `[minX, maxX] x [minY, maxY]`
 * using 160-digit Liang-Barsky arithmetic, preventing IEEE-754 cancellation on huge coordinates.
 */
internal fun clipBigDecimalSegment(
  coords: Array<BigDecimal>,
  minX: Double,
  minY: Double,
  maxX: Double,
  maxY: Double,
): DoubleArray? {
  if (!allFiniteDoubles(minX, minY, maxX, maxY)) return null
  val x0 = coords[0]
  val y0 = coords[1]
  val dx = coords[2].subtract(x0, HIGH_PRECISION_MC)
  val dy = coords[3].subtract(y0, HIGH_PRECISION_MC)
  val range = arrayOf(BigDecimal.ZERO, BigDecimal.ONE)
  val inside =
    clipEdgeHighPrecision(
      dx.negate(),
      x0.subtract(BigDecimal(minX), HIGH_PRECISION_MC),
      range,
    ) &&
      clipEdgeHighPrecision(dx, BigDecimal(maxX).subtract(x0, HIGH_PRECISION_MC), range) &&
      clipEdgeHighPrecision(
        dy.negate(),
        y0.subtract(BigDecimal(minY), HIGH_PRECISION_MC),
        range,
      ) &&
      clipEdgeHighPrecision(dy, BigDecimal(maxY).subtract(y0, HIGH_PRECISION_MC), range)
  if (!inside) return null
  val nx0 = x0.add(dx.multiply(range[0], HIGH_PRECISION_MC), HIGH_PRECISION_MC).toDouble()
  val ny0 = y0.add(dy.multiply(range[0], HIGH_PRECISION_MC), HIGH_PRECISION_MC).toDouble()
  val nx1 = x0.add(dx.multiply(range[1], HIGH_PRECISION_MC), HIGH_PRECISION_MC).toDouble()
  val ny1 = y0.add(dy.multiply(range[1], HIGH_PRECISION_MC), HIGH_PRECISION_MC).toDouble()
  return if (allFiniteDoubles(nx0, ny0, nx1, ny1)) {
    doubleArrayOf(nx0, ny0, nx1, ny1)
  } else {
    null
  }
}

private fun clipEdgeHighPrecision(
  p: BigDecimal,
  q: BigDecimal,
  range: Array<BigDecimal>,
): Boolean {
  val sign = p.signum()
  if (sign == 0) return q.signum() >= 0
  val r = q.divide(p, HIGH_PRECISION_MC)
  return if (sign < 0) {
    if (r > range[1]) {
      false
    } else {
      if (r > range[0]) range[0] = r
      true
    }
  } else {
    if (r < range[0]) {
      false
    } else {
      if (r < range[1]) range[1] = r
      true
    }
  }
}

private fun intersectClipEdge(
  out: Int,
  seg: DoubleArray,
  maxX: Double,
  maxY: Double,
): DoubleArray? {
  val dx = seg[2] - seg[0]
  val dy = seg[3] - seg[1]
  val pt =
    when {
      (out and CLIP_TOP) != 0 -> doubleArrayOf(seg[0] + dx * (-seg[1] / dy), 0.0)
      (out and CLIP_BOTTOM) != 0 -> doubleArrayOf(seg[0] + dx * ((maxY - seg[1]) / dy), maxY)
      (out and CLIP_RIGHT) != 0 -> doubleArrayOf(maxX, seg[1] + dy * ((maxX - seg[0]) / dx))
      else -> doubleArrayOf(0.0, seg[1] + dy * (-seg[0] / dx))
    }
  return if (pt[0].isFinite() && pt[1].isFinite()) pt else null
}
