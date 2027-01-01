package codes.ingram.rcli.ansi.paint

import codes.ingram.rcli.core.paint.GradientSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.TerminalColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-math evaluator for [GradientSpec] shaders in local RemoteCompose coordinates.
 *
 * Supports linear, radial, two-point conical radial, and sweep gradients with `CLAMP`, `REPEAT`,
 * `MIRROR`, and `DECAL` tile modes, plus paint alpha modulation and [PaintState.colorFilter]
 * tinting matching [StandardPaintSupport.resolveEffectiveColor].
 */
internal object GradientSampler {
  private const val TILE_CLAMP = 0
  private const val TILE_REPEAT = 1
  private const val TILE_MIRROR = 2
  private const val TILE_DECAL = 3
  private const val CHANNEL_MASK = 0xFF
  private const val RGB_MASK = 0x00FFFFFF
  private const val ALPHA_SHIFT = 24
  private const val RED_SHIFT = 16
  private const val GREEN_SHIFT = 8
  private const val TWO_PI = 2.0 * PI
  private const val EPSILON = 1e-12

  /**
   * Evaluates [paint]'s gradient at local coordinates `([localX], [localY])`, applies
   * [PaintState.alpha] and [PaintState.colorFilter], and returns `null` when the resulting alpha is
   * fully transparent (`0`). Falls back to [StandardPaintSupport.resolveEffectiveColor] when
   * [PaintState.gradient] is `null`.
   */
  fun sampleEffectiveColor(
    paint: PaintState,
    localX: Double,
    localY: Double,
  ): TerminalColor.Rgb? {
    val spec = paint.gradient ?: return StandardPaintSupport.resolveEffectiveColor(paint)
    if (!localX.isFinite() || !localY.isFinite()) return null
    val rawArgb = sampleGradient(spec, localX, localY)
    val baseAlpha = ArgbBlending.alpha(rawArgb)
    val modulatedAlpha = (baseAlpha * paint.alpha).roundToInt().coerceIn(0, CHANNEL_MASK)
    val modulated = (modulatedAlpha shl ALPHA_SHIFT) or (rawArgb and RGB_MASK)
    val filtered = paint.colorFilter?.let { ArgbBlending.tint(modulated, it) } ?: modulated
    return when {
      ArgbBlending.alpha(filtered) > 0 -> TerminalColor.Rgb(filtered)
      ArgbBlending.affectsWhenSourceTransparent(paint.blendMode) -> TerminalColor.Rgb(0)
      else -> null
    }
  }

  /** Evaluates [spec] at local coordinates `([x], [y])` and returns a packed ARGB int. */
  fun sampleGradient(spec: GradientSpec, x: Double, y: Double): Int {
    if (!x.isFinite() || !y.isFinite()) return 0
    return when (spec) {
      is GradientSpec.Linear -> sampleLinear(spec, x, y)
      is GradientSpec.Radial -> sampleRadial(spec, x, y)
      is GradientSpec.TwoPointRadial -> sampleTwoPointRadial(spec, x, y)
      is GradientSpec.Sweep -> sampleSweep(spec, x, y)
    }
  }

  private fun sampleLinear(spec: GradientSpec.Linear, x: Double, y: Double): Int {
    val dx = spec.endX.toDouble() - spec.startX.toDouble()
    val dy = spec.endY.toDouble() - spec.startY.toDouble()
    val lenSq = dx * dx + dy * dy
    if (!lenSq.isFinite() || lenSq <= EPSILON) {
      return spec.colors.last()
    }
    val rawT = ((x - spec.startX.toDouble()) * dx + (y - spec.startY.toDouble()) * dy) / lenSq
    return evaluateTiled(spec, rawT, spec.tileMode)
  }

  private fun sampleRadial(spec: GradientSpec.Radial, x: Double, y: Double): Int {
    val r = spec.radius.toDouble()
    if (!r.isFinite() || r <= EPSILON) {
      return spec.colors.last()
    }
    val dist = hypot(x - spec.centerX.toDouble(), y - spec.centerY.toDouble())
    return evaluateTiled(spec, dist / r, spec.tileMode)
  }

  private fun sampleTwoPointRadial(spec: GradientSpec.TwoPointRadial, x: Double, y: Double): Int {
    val sx = spec.startX.toDouble()
    val sy = spec.startY.toDouble()
    val r0 = spec.startRadius.toDouble()
    val cdx = spec.endX.toDouble() - sx
    val cdy = spec.endY.toDouble() - sy
    val dr = spec.endRadius.toDouble() - r0
    val px = x - sx
    val py = y - sy

    val a = cdx * cdx + cdy * cdy - dr * dr
    val halfB = -(px * cdx + py * cdy + r0 * dr)
    val c = px * px + py * py - r0 * r0

    val rawT =
      if (abs(a) <= EPSILON) {
        if (abs(halfB) <= EPSILON) {
          Double.NaN
        } else {
          val t = -c / (2.0 * halfB)
          if (t.isFinite() && r0 + t * dr >= -EPSILON) t else Double.NaN
        }
      } else {
        val disc = halfB * halfB - a * c
        if (!disc.isFinite() || disc < 0.0) {
          Double.NaN
        } else {
          val sqrtDisc = sqrt(disc)
          val t1 = (-halfB + sqrtDisc) / a
          val t2 = (-halfB - sqrtDisc) / a
          val hi = maxOf(t1, t2)
          val lo = minOf(t1, t2)
          when {
            hi.isFinite() && r0 + hi * dr >= -EPSILON -> hi
            lo.isFinite() && r0 + lo * dr >= -EPSILON -> lo
            else -> Double.NaN
          }
        }
      }
    return if (rawT.isFinite()) evaluateTiled(spec, rawT, spec.tileMode) else 0
  }

  private fun sampleSweep(spec: GradientSpec.Sweep, x: Double, y: Double): Int {
    val angle = atan2(y - spec.centerY.toDouble(), x - spec.centerX.toDouble())
    val normalized = ((angle / TWO_PI) + 1.0) % 1.0
    return interpolateStops(spec.colors, spec.stops, normalized)
  }

  private fun evaluateTiled(spec: GradientSpec, rawT: Double, tileMode: Int): Int {
    if (!rawT.isFinite()) return 0
    val t =
      when (tileMode) {
        TILE_REPEAT -> rawT - floor(rawT)
        TILE_MIRROR -> {
          val period = floor(rawT)
          val frac = rawT - period
          if ((period.toLong() and 1L) == 0L) frac else 1.0 - frac
        }
        TILE_DECAL -> {
          if (rawT < 0.0 || rawT > 1.0) return 0
          rawT
        }
        TILE_CLAMP -> rawT.coerceIn(0.0, 1.0)
        else -> rawT.coerceIn(0.0, 1.0)
      }
    return interpolateStops(spec.colors, spec.stops, t)
  }

  private fun interpolateStops(colors: List<Int>, stops: List<Float>?, t: Double): Int {
    val n = colors.size
    var s0 = stopAt(stops, 0, n)
    if (n == 1 || t <= s0) return colors[0]
    var result = colors[n - 1]
    for (i in 0 until n - 1) {
      val s1 = maxOf(s0, stopAt(stops, i + 1, n))
      if (t <= s1) {
        val span = s1 - s0
        result =
          if (span <= EPSILON) {
            colors[i + 1]
          } else {
            lerpArgb(colors[i], colors[i + 1], ((t - s0) / span).coerceIn(0.0, 1.0))
          }
        break
      }
      s0 = s1
    }
    return result
  }

  private fun stopAt(stops: List<Float>?, index: Int, count: Int): Double =
    stops?.get(index)?.toDouble() ?: (index.toDouble() / (count - 1).toDouble())

  private fun lerpArgb(c0: Int, c1: Int, f: Double): Int {
    val inv = 1.0 - f
    val a =
      (((c0 ushr ALPHA_SHIFT) and CHANNEL_MASK) * inv +
          ((c1 ushr ALPHA_SHIFT) and CHANNEL_MASK) * f)
        .roundToInt()
        .coerceIn(0, CHANNEL_MASK)
    val r =
      (((c0 ushr RED_SHIFT) and CHANNEL_MASK) * inv + ((c1 ushr RED_SHIFT) and CHANNEL_MASK) * f)
        .roundToInt()
        .coerceIn(0, CHANNEL_MASK)
    val g =
      (((c0 ushr GREEN_SHIFT) and CHANNEL_MASK) * inv +
          ((c1 ushr GREEN_SHIFT) and CHANNEL_MASK) * f)
        .roundToInt()
        .coerceIn(0, CHANNEL_MASK)
    val b =
      ((c0 and CHANNEL_MASK) * inv + (c1 and CHANNEL_MASK) * f)
        .roundToInt()
        .coerceIn(0, CHANNEL_MASK)
    return (a shl ALPHA_SHIFT) or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
  }
}

/**
 * Precomputed inverse of an affine [Matrix2D] for mapping world pixel centers back to local space.
 */
internal class InverseAffine2D(matrix: Matrix2D) {
  private val m00 = matrix.m00.toDouble()
  private val m01 = matrix.m01.toDouble()
  private val m02 = matrix.m02.toDouble()
  private val m10 = matrix.m10.toDouble()
  private val m11 = matrix.m11.toDouble()
  private val m12 = matrix.m12.toDouble()
  private val invDet = 1.0 / (m00 * m11 - m01 * m10)

  val isValid: Boolean = invDet.isFinite() && m02.isFinite() && m12.isFinite()

  fun mapLocalX(worldX: Double, worldY: Double): Double =
    (m11 * (worldX - m02) - m01 * (worldY - m12)) * invDet

  fun mapLocalY(worldX: Double, worldY: Double): Double =
    (-m10 * (worldX - m02) + m00 * (worldY - m12)) * invDet
}
