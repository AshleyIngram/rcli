package codes.ingram.rcli.ansi.paint

import codes.ingram.rcli.ansi.canvas.BrailleCanvas
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Half-width of a thick stroke in Braille dot coordinates `(rx, ry)`. */
internal data class StrokeDotRadii(val rx: Double, val ry: Double)

/**
 * Expands wide `STYLE_STROKE` / `STYLE_FILL_AND_STROKE` segments and polylines into filled Braille
 * dot-space ribbons and join/cap disks so thick strokes render as bold bands rather than 1-dot
 * hairlines.
 */
internal object ThickStrokeRasterizer {
  private const val MIN_THICK_DOT_RADIUS = 0.75
  private const val DEGENERATE_LEN_EPS = 1e-6

  /**
   * Computes the Braille dot-space half-width for [strokeWidth] under [matrix] and [metrics], or
   * returns `null` when the stroke is hairline (`< 1.5` Braille dots wide) or non-finite.
   */
  fun resolveDotRadii(
    strokeWidth: Float,
    matrix: Matrix2D,
    metrics: TerminalMetrics,
  ): StrokeDotRadii? {
    if (!strokeWidth.isFinite() || strokeWidth <= 0f) return null
    val det =
      abs(
        matrix.m00.toDouble() * matrix.m11.toDouble() -
          matrix.m01.toDouble() * matrix.m10.toDouble(),
      )
    if (!det.isFinite() || det <= 0.0) return null
    val halfWidth = 0.5 * strokeWidth.toDouble()
    val scaleX = hypot(matrix.m00.toDouble(), matrix.m01.toDouble())
    val scaleY = hypot(matrix.m10.toDouble(), matrix.m11.toDouble())
    val rx = halfWidth * scaleX * (2.0 / metrics.cellPixelWidth.toDouble())
    val ry = halfWidth * scaleY * (4.0 / metrics.cellPixelHeight.toDouble())
    val finite = rx.isFinite() && ry.isFinite()
    val positive = rx > 0.0 && ry > 0.0
    if (!finite || !positive || max(rx, ry) < MIN_THICK_DOT_RADIUS) return null
    return StrokeDotRadii(rx = rx, ry = ry)
  }

  /** Rasterizes a single thick stroked segment in Braille dot coordinates onto [canvas]. */
  fun drawThickSegment(
    canvas: BrailleCanvas,
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
    radii: StrokeDotRadii,
    color: TerminalColor,
  ) {
    if (radii.rx <= 0.0 || radii.ry <= 0.0) return
    if (!isSegmentNearCanvas(canvas, x0, y0, x1, y1, radii)) return
    val du = (x1 - x0) / radii.rx
    val dv = (y1 - y0) / radii.ry
    val norm = hypot(du, dv)
    if (!norm.isFinite() || norm <= DEGENERATE_LEN_EPS) {
      drawCapDisk(canvas, x0, y0, radii, color)
      return
    }
    val ox = (-dv / norm) * radii.rx
    val oy = (du / norm) * radii.ry
    val xs =
      floatArrayOf(
        (x0 + ox).toFloat(),
        (x1 + ox).toFloat(),
        (x1 - ox).toFloat(),
        (x0 - ox).toFloat(),
      )
    val ys =
      floatArrayOf(
        (y0 + oy).toFloat(),
        (y1 + oy).toFloat(),
        (y1 - oy).toFloat(),
        (y0 - oy).toFloat(),
      )
    if (xs.all { it.isFinite() } && ys.all { it.isFinite() }) {
      canvas.fillPolygon(xs, ys, xs.size, color)
    }
    drawCapDisk(canvas, x0, y0, radii, color)
    drawCapDisk(canvas, x1, y1, radii, color)
  }

  private fun drawCapDisk(
    canvas: BrailleCanvas,
    cx: Double,
    cy: Double,
    radii: StrokeDotRadii,
    color: TerminalColor,
  ) {
    val l = (cx - radii.rx).toFloat()
    val t = (cy - radii.ry).toFloat()
    val r = (cx + radii.rx).toFloat()
    val b = (cy + radii.ry).toFloat()
    if (StandardPaintSupport.allFinite(l, t, r, b)) {
      canvas.drawOval(l, t, r, b, filled = true, color = color)
    }
  }

  private fun isSegmentNearCanvas(
    canvas: BrailleCanvas,
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
    radii: StrokeDotRadii,
  ): Boolean {
    val startFinite = x0.isFinite() && y0.isFinite()
    val endFinite = x1.isFinite() && y1.isFinite()
    if (!startFinite || !endFinite) return false
    val minX = min(x0, x1) - radii.rx
    val maxX = max(x0, x1) + radii.rx
    val minY = min(y0, y1) - radii.ry
    val maxY = max(y0, y1) + radii.ry
    val outsideX = maxX < -1.0 || minX > canvas.pixelWidth
    val outsideY = maxY < -1.0 || minY > canvas.pixelHeight
    return !outsideX && !outsideY
  }
}
