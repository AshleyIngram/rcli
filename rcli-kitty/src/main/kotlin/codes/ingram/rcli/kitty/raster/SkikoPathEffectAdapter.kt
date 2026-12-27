package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.paint.PaintPathEffects
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathEffect

internal const val MIN_EFFECT_SCALAR: Float = 1e-3f
internal const val MAX_DIRTY_PAD: Double = 1e9

private const val MAX_DASH_INTERVALS: Int = 1_000
private const val MAX_PATH_EFFECT_DEPTH: Int = 8
private const val MAX_PATH_EFFECT_NODES: Int = 16
private const val MAX_PATH_DASH_POINTS: Int = 256
private const val MAX_PATH_DASH_POINTS_PER_PX: Double = 24.0
private const val MAX_TOTAL_PATH_DASH_POINTS_PER_PX: Double = 32.0
private const val MIN_EFFECT_STEP: Float = 0.25f
private const val MAX_DISCRETE_DEVIATION: Float = 4_096f
private const val MAX_DISCRETE_ASPECT_RATIO: Float = 32f

private val PATH_DASH_STYLES: Array<PathEffect.Style> =
  arrayOf(PathEffect.Style.TRANSLATE, PathEffect.Style.ROTATE, PathEffect.Style.MORPH)

/**
 * Returns `min(1.0, sigmaMin)` where `sigmaMin` is the smallest singular value of the linear 2x2
 * part of [ctm], so downscales and shears tighten device-space path-effect step/density bounds
 * without allowing upscales to relax local-space caps.
 */
internal fun effectiveDeviceScale(ctm: Matrix33): Double {
  val m = ctm.mat
  if (!allFinite(m[0], m[1], m[3], m[4])) return 0.0
  val a = m[0].toDouble()
  val b = m[1].toDouble()
  val c = m[3].toDouble()
  val d = m[4].toDouble()
  val s1 = a * a + b * b + c * c + d * d
  val det = abs(a * d - b * c)
  val diff = a * a + b * b - c * c - d * d
  val cross = 2.0 * (a * c + b * d)
  val disc = hypot(diff, cross)
  val sigmaMax = sqrt(0.5 * (s1 + disc))
  val sigmaMin = if (sigmaMax > 0.0 && sigmaMax.isFinite()) det / sigmaMax else 0.0
  return if (sigmaMin.isFinite()) min(1.0, sigmaMin) else 0.0
}

private fun clampDeviceScale(deviceScale: Double): Double =
  if (deviceScale.isFinite() && deviceScale > 0.0) min(1.0, deviceScale) else 0.0

private class EffectParseContext(
  val pathResolver: (Int) -> Path?,
  val deviceScale: Double,
  private var remainingNodes: Int = MAX_PATH_EFFECT_NODES,
  private var pathDashDensityUsed: Double = 0.0,
) {
  fun consumeNode(): Boolean {
    if (remainingNodes <= 0) return false
    remainingNodes--
    return true
  }

  fun consumePathDashDensity(density: Double): Boolean {
    if (!density.isFinite() || density > MAX_PATH_DASH_POINTS_PER_PX) return false
    val next = pathDashDensityUsed + density
    if (!next.isFinite() || next > MAX_TOTAL_PATH_DASH_POINTS_PER_PX) return false
    pathDashDensityUsed = next
    return true
  }
}

private data class EffectFlags(
  val amplifies: Boolean,
  val hasPathDash: Boolean,
  val splitsContours: Boolean,
) {
  fun allowsComposeOver(inner: EffectFlags): Boolean =
    !(amplifies && inner.amplifies) && !(hasPathDash && inner.splitsContours)

  fun mergeWith(other: EffectFlags): EffectFlags =
    EffectFlags(
      amplifies = amplifies || other.amplifies,
      hasPathDash = hasPathDash || other.hasPathDash,
      splitsContours = splitsContours || other.splitsContours,
    )

  companion object {
    val NONE: EffectFlags =
      EffectFlags(amplifies = false, hasPathDash = false, splitsContours = false)
  }
}

private data class ParsedPathEffect(
  val effect: PathEffect?,
  val nextOffset: Int,
  val flags: EffectFlags,
)

private data class MeasuredEffectPad(
  val pad: Float,
  val nextOffset: Int,
  val valid: Boolean,
  val flags: EffectFlags,
)

internal fun buildPathEffect(
  data: List<Float>,
  pathResolver: (Int) -> Path?,
  deviceScale: Double = 1.0,
): PathEffect? {
  val ctx = EffectParseContext(pathResolver, clampDeviceScale(deviceScale))
  return parsePathEffect(data, offset = 0, depth = 0, ctx)?.effect
}

internal fun pathEffectPad(
  data: List<Float>?,
  pathResolver: (Int) -> Path?,
  deviceScale: Double = 1.0,
): Float {
  if (data == null || data.isEmpty()) return 0f
  val ctx = EffectParseContext(pathResolver, clampDeviceScale(deviceScale))
  return measurePathEffectPad(data, offset = 0, depth = 0, ctx)?.pad ?: 0f
}

private fun parsePathEffect(
  data: List<Float>,
  offset: Int,
  depth: Int,
  ctx: EffectParseContext,
): ParsedPathEffect? {
  if (offset !in data.indices || depth > MAX_PATH_EFFECT_DEPTH || !ctx.consumeNode()) return null
  return when (java.lang.Float.floatToRawIntBits(data[offset])) {
    PaintPathEffects.DASH -> parseDashEffect(data, offset, ctx)
    PaintPathEffects.DISCRETE_PATH -> parseDiscreteEffect(data, offset, ctx)
    PaintPathEffects.PATH_DASH -> parsePathDashEffect(data, offset, ctx)
    PaintPathEffects.SUM -> parseCombinedEffect(data, offset, depth, ctx, isSum = true)
    PaintPathEffects.COMPOSE -> parseCombinedEffect(data, offset, depth, ctx, isSum = false)
    else -> null
  }
}

private fun parseDashEffect(
  data: List<Float>,
  offset: Int,
  ctx: EffectParseContext,
): ParsedPathEffect? {
  if (offset + 3 > data.size) return null
  val phase = data[offset + 1]
  val count = java.lang.Float.floatToRawIntBits(data[offset + 2])
  if (count !in 0..MAX_DASH_INTERVALS || offset + 3 + count > data.size) return null
  val intervals = FloatArray(count) { data[offset + 3 + it] }
  val valid = isValidDash(intervals, phase, ctx.deviceScale)
  val effect = if (valid) PathEffect.makeDash(intervals, phase) else null
  val flags = EffectFlags(amplifies = false, hasPathDash = false, splitsContours = valid)
  return ParsedPathEffect(effect, offset + 3 + count, flags)
}

private fun isValidDash(intervals: FloatArray, phase: Float, deviceScale: Double): Boolean {
  if (!deviceScale.isFinite() || deviceScale <= 0.0) return false
  if (intervals.size < 2 || intervals.size % 2 != 0 || !phase.isFinite()) return false
  var floatSum = 0f
  var doubleSum = 0.0
  for (v in intervals) {
    if (!v.isFinite() || v < 0f) return false
    floatSum += v
    if (!floatSum.isFinite()) return false
    doubleSum += v.toDouble()
  }
  val pairCount = intervals.size / 2
  val effectivePairPeriod = (doubleSum / pairCount.toDouble()) * deviceScale
  return floatSum >= MIN_EFFECT_STEP &&
    effectivePairPeriod.isFinite() &&
    effectivePairPeriod >= MIN_EFFECT_STEP.toDouble()
}

private fun isValidDiscrete(segLen: Float, dev: Float, deviceScale: Double): Boolean {
  if (!deviceScale.isFinite() || deviceScale <= 0.0) return false
  if (!allFinite(segLen, dev) || dev < 0f || segLen < MIN_EFFECT_STEP) return false
  val effectiveSegLen = segLen.toDouble() * deviceScale
  return effectiveSegLen.isFinite() && effectiveSegLen >= MIN_EFFECT_STEP.toDouble()
}

private fun parseDiscreteEffect(
  data: List<Float>,
  offset: Int,
  ctx: EffectParseContext,
): ParsedPathEffect? {
  if (offset + 3 > data.size) return null
  val segLen = data[offset + 1]
  val dev = data[offset + 2]
  val valid = isValidDiscrete(segLen, dev, ctx.deviceScale)
  val effect =
    if (valid) PathEffect.makeDiscrete(segLen, effectiveDiscreteDeviation(segLen, dev), 0) else null
  val flags = EffectFlags(amplifies = valid, hasPathDash = false, splitsContours = valid)
  return ParsedPathEffect(effect, offset + 3, flags)
}

private fun effectiveDiscreteDeviation(segLen: Float, dev: Float): Float =
  dev.coerceAtMost(min(MAX_DISCRETE_DEVIATION, segLen * MAX_DISCRETE_ASPECT_RATIO))

private fun isValidPathDashStamp(shape: Path?): Boolean =
  shape != null &&
    !shape.isEmpty &&
    shape.pointsCount <= MAX_PATH_DASH_POINTS &&
    shape.verbsCount <= MAX_PATH_DASH_POINTS

private fun validatePathDash(
  shape: Path?,
  advance: Float,
  phase: Float,
  ctx: EffectParseContext,
): Boolean {
  if (!isValidPathDashStamp(shape) || !allFinite(advance, phase) || advance < MIN_EFFECT_STEP) {
    return false
  }
  val effectiveAdvance = advance.toDouble() * ctx.deviceScale
  if (!effectiveAdvance.isFinite() || effectiveAdvance < MIN_EFFECT_STEP.toDouble()) return false
  val count = max(shape!!.pointsCount, shape.verbsCount).toDouble()
  return ctx.consumePathDashDensity(count / effectiveAdvance)
}

private fun parsePathDashEffect(
  data: List<Float>,
  offset: Int,
  ctx: EffectParseContext,
): ParsedPathEffect? {
  if (offset + 5 > data.size) return null
  val shapeId = java.lang.Float.floatToRawIntBits(data[offset + 1])
  val advance = data[offset + 2]
  val phase = data[offset + 3]
  val styleCode = java.lang.Float.floatToRawIntBits(data[offset + 4])
  val shape = ctx.pathResolver(shapeId)
  val valid = validatePathDash(shape, advance, phase, ctx)
  val effect =
    if (valid) {
      val style = PATH_DASH_STYLES.getOrElse(styleCode) { PathEffect.Style.TRANSLATE }
      PathEffect.makePath1D(shape!!, advance, phase, style)
    } else {
      null
    }
  val flags = EffectFlags(amplifies = valid, hasPathDash = valid, splitsContours = valid)
  return ParsedPathEffect(effect, offset + 5, flags)
}

private fun parseCombinedEffect(
  data: List<Float>,
  offset: Int,
  depth: Int,
  ctx: EffectParseContext,
  isSum: Boolean,
): ParsedPathEffect? {
  var e1: PathEffect? = null
  var e2: PathEffect? = null
  try {
    val first = parsePathEffect(data, offset + 1, depth + 1, ctx) ?: return null
    e1 = first.effect
    val second = parsePathEffect(data, first.nextOffset, depth + 1, ctx) ?: return null
    e2 = second.effect
    val allowed = e1 != null && e2 != null && (isSum || first.flags.allowsComposeOver(second.flags))
    val combined =
      if (allowed) {
        if (isSum) e1.makeSum(e2) else e1.makeCompose(e2)
      } else {
        null
      }
    val flags = if (combined != null) first.flags.mergeWith(second.flags) else EffectFlags.NONE
    return ParsedPathEffect(combined, second.nextOffset, flags)
  } finally {
    e2?.close()
    e1?.close()
  }
}

private fun measurePathEffectPad(
  data: List<Float>,
  offset: Int,
  depth: Int,
  ctx: EffectParseContext,
): MeasuredEffectPad? {
  if (offset !in data.indices || depth > MAX_PATH_EFFECT_DEPTH || !ctx.consumeNode()) return null
  return when (java.lang.Float.floatToRawIntBits(data[offset])) {
    PaintPathEffects.DASH -> measureDashPad(data, offset, ctx)
    PaintPathEffects.DISCRETE_PATH -> measureDiscretePad(data, offset, ctx)
    PaintPathEffects.PATH_DASH -> measurePathDashPad(data, offset, ctx)
    PaintPathEffects.SUM -> measureCombinedPad(data, offset, depth, ctx, isSum = true)
    PaintPathEffects.COMPOSE -> measureCombinedPad(data, offset, depth, ctx, isSum = false)
    else -> null
  }
}

private fun measureDashPad(
  data: List<Float>,
  offset: Int,
  ctx: EffectParseContext,
): MeasuredEffectPad? {
  if (offset + 3 > data.size) return null
  val phase = data[offset + 1]
  val count = java.lang.Float.floatToRawIntBits(data[offset + 2])
  if (count !in 0..MAX_DASH_INTERVALS || offset + 3 + count > data.size) return null
  val intervals = FloatArray(count) { data[offset + 3 + it] }
  val valid = isValidDash(intervals, phase, ctx.deviceScale)
  val flags = EffectFlags(amplifies = false, hasPathDash = false, splitsContours = valid)
  return MeasuredEffectPad(pad = 0f, nextOffset = offset + 3 + count, valid = valid, flags = flags)
}

private fun measureDiscretePad(
  data: List<Float>,
  offset: Int,
  ctx: EffectParseContext,
): MeasuredEffectPad? {
  if (offset + 3 > data.size) return null
  val segLen = data[offset + 1]
  val dev = data[offset + 2]
  val valid = isValidDiscrete(segLen, dev, ctx.deviceScale)
  val pad = if (valid && dev > 0f) effectiveDiscreteDeviation(segLen, dev) else 0f
  val flags = EffectFlags(amplifies = valid, hasPathDash = false, splitsContours = valid)
  return MeasuredEffectPad(pad = pad, nextOffset = offset + 3, valid = valid, flags = flags)
}

private fun measureCombinedPad(
  data: List<Float>,
  offset: Int,
  depth: Int,
  ctx: EffectParseContext,
  isSum: Boolean,
): MeasuredEffectPad? {
  val first = measurePathEffectPad(data, offset + 1, depth + 1, ctx) ?: return null
  val second = measurePathEffectPad(data, first.nextOffset, depth + 1, ctx) ?: return null
  val valid = first.valid && second.valid && (isSum || first.flags.allowsComposeOver(second.flags))
  val pad =
    if (valid) {
      (first.pad.toDouble() + second.pad.toDouble()).coerceAtMost(MAX_DIRTY_PAD).toFloat()
    } else {
      0f
    }
  val flags = if (valid) first.flags.mergeWith(second.flags) else EffectFlags.NONE
  return MeasuredEffectPad(pad, second.nextOffset, valid, flags)
}

private fun measurePathDashPad(
  data: List<Float>,
  offset: Int,
  ctx: EffectParseContext,
): MeasuredEffectPad? {
  if (offset + 5 > data.size) return null
  val shapeId = java.lang.Float.floatToRawIntBits(data[offset + 1])
  val advance = data[offset + 2]
  val phase = data[offset + 3]
  val shape = ctx.pathResolver(shapeId)
  val valid = validatePathDash(shape, advance, phase, ctx)
  val pad = if (valid) pathDashStampExtent(shape!!) else 0f
  val flags = EffectFlags(amplifies = valid, hasPathDash = valid, splitsContours = valid)
  return MeasuredEffectPad(pad = pad, nextOffset = offset + 5, valid = valid, flags = flags)
}

private fun pathDashStampExtent(shape: Path): Float {
  val b = shape.bounds
  val maxX = max(abs(b.left), abs(b.right))
  val maxY = max(abs(b.top), abs(b.bottom))
  val extent = hypot(maxX.toDouble(), maxY.toDouble())
  return if (extent.isFinite()) extent.coerceAtMost(MAX_DIRTY_PAD).toFloat() else 0f
}
