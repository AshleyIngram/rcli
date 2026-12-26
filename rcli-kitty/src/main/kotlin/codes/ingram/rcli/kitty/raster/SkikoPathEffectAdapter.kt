package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.paint.PaintPathEffects
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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

private class NodeBudget(
  private var remaining: Int = MAX_PATH_EFFECT_NODES,
  private var pathDashDensityUsed: Double = 0.0,
) {
  fun consume(): Boolean {
    if (remaining <= 0) return false
    remaining--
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

private data class ParsedPathEffect(
  val effect: PathEffect?,
  val nextOffset: Int,
  val amplifies: Boolean,
)

private data class MeasuredEffectPad(
  val pad: Float,
  val nextOffset: Int,
  val valid: Boolean,
  val amplifies: Boolean,
)

internal fun buildPathEffect(data: List<Float>, pathResolver: (Int) -> Path?): PathEffect? =
  parsePathEffect(data, offset = 0, depth = 0, NodeBudget(), pathResolver)?.effect

internal fun pathEffectPad(data: List<Float>?, pathResolver: (Int) -> Path?): Float {
  if (data == null || data.isEmpty()) return 0f
  return measurePathEffectPad(data, offset = 0, depth = 0, NodeBudget(), pathResolver)?.pad ?: 0f
}

private fun parsePathEffect(
  data: List<Float>,
  offset: Int,
  depth: Int,
  budget: NodeBudget,
  pathResolver: (Int) -> Path?,
): ParsedPathEffect? {
  if (offset !in data.indices || depth > MAX_PATH_EFFECT_DEPTH || !budget.consume()) return null
  return when (java.lang.Float.floatToRawIntBits(data[offset])) {
    PaintPathEffects.DASH -> parseDashEffect(data, offset)
    PaintPathEffects.DISCRETE_PATH -> parseDiscreteEffect(data, offset)
    PaintPathEffects.PATH_DASH -> parsePathDashEffect(data, offset, budget, pathResolver)
    PaintPathEffects.SUM ->
      parseCombinedEffect(data, offset, depth, budget, isSum = true, pathResolver)
    PaintPathEffects.COMPOSE ->
      parseCombinedEffect(data, offset, depth, budget, isSum = false, pathResolver)
    else -> null
  }
}

private fun parseDashEffect(data: List<Float>, offset: Int): ParsedPathEffect? {
  if (offset + 3 > data.size) return null
  val phase = data[offset + 1]
  val count = java.lang.Float.floatToRawIntBits(data[offset + 2])
  if (count !in 0..MAX_DASH_INTERVALS || offset + 3 + count > data.size) return null
  val intervals = FloatArray(count) { data[offset + 3 + it] }
  val effect = if (isValidDash(intervals, phase)) PathEffect.makeDash(intervals, phase) else null
  return ParsedPathEffect(effect, offset + 3 + count, amplifies = false)
}

private fun isValidDash(intervals: FloatArray, phase: Float): Boolean {
  if (intervals.size < 2 || intervals.size % 2 != 0 || !phase.isFinite()) return false
  var floatSum = 0f
  for (v in intervals) {
    if (!v.isFinite() || v < 0f) return false
    floatSum += v
    if (!floatSum.isFinite()) return false
  }
  return floatSum >= MIN_EFFECT_STEP
}

private fun parseDiscreteEffect(data: List<Float>, offset: Int): ParsedPathEffect? {
  if (offset + 3 > data.size) return null
  val segLen = data[offset + 1]
  val dev = data[offset + 2]
  val valid = allFinite(segLen, dev) && segLen >= MIN_EFFECT_STEP && dev >= 0f
  val effect =
    if (valid) PathEffect.makeDiscrete(segLen, effectiveDiscreteDeviation(segLen, dev), 0) else null
  return ParsedPathEffect(effect, offset + 3, amplifies = valid)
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
  budget: NodeBudget,
): Boolean {
  if (!isValidPathDashStamp(shape) || !allFinite(advance, phase) || advance < MIN_EFFECT_STEP) {
    return false
  }
  val count = max(shape!!.pointsCount, shape.verbsCount).toDouble()
  return budget.consumePathDashDensity(count / advance.toDouble())
}

private fun parsePathDashEffect(
  data: List<Float>,
  offset: Int,
  budget: NodeBudget,
  pathResolver: (Int) -> Path?,
): ParsedPathEffect? {
  if (offset + 5 > data.size) return null
  val shapeId = java.lang.Float.floatToRawIntBits(data[offset + 1])
  val advance = data[offset + 2]
  val phase = data[offset + 3]
  val styleCode = java.lang.Float.floatToRawIntBits(data[offset + 4])
  val shape = pathResolver(shapeId)
  val valid = validatePathDash(shape, advance, phase, budget)
  val effect =
    if (valid) {
      val style = PATH_DASH_STYLES.getOrElse(styleCode) { PathEffect.Style.TRANSLATE }
      PathEffect.makePath1D(shape!!, advance, phase, style)
    } else {
      null
    }
  return ParsedPathEffect(effect, offset + 5, amplifies = valid)
}

private fun parseCombinedEffect(
  data: List<Float>,
  offset: Int,
  depth: Int,
  budget: NodeBudget,
  isSum: Boolean,
  pathResolver: (Int) -> Path?,
): ParsedPathEffect? {
  var e1: PathEffect? = null
  var e2: PathEffect? = null
  try {
    val first = parsePathEffect(data, offset + 1, depth + 1, budget, pathResolver) ?: return null
    e1 = first.effect
    val second =
      parsePathEffect(data, first.nextOffset, depth + 1, budget, pathResolver) ?: return null
    e2 = second.effect
    val allowed = e1 != null && e2 != null && (isSum || !(first.amplifies && second.amplifies))
    val combined =
      if (allowed) {
        if (isSum) e1.makeSum(e2) else e1.makeCompose(e2)
      } else {
        null
      }
    val amplifies = combined != null && (first.amplifies || second.amplifies)
    return ParsedPathEffect(combined, second.nextOffset, amplifies)
  } finally {
    e2?.close()
    e1?.close()
  }
}

private fun measurePathEffectPad(
  data: List<Float>,
  offset: Int,
  depth: Int,
  budget: NodeBudget,
  pathResolver: (Int) -> Path?,
): MeasuredEffectPad? {
  if (offset !in data.indices || depth > MAX_PATH_EFFECT_DEPTH || !budget.consume()) return null
  return when (java.lang.Float.floatToRawIntBits(data[offset])) {
    PaintPathEffects.DASH -> measureDashPad(data, offset)
    PaintPathEffects.DISCRETE_PATH -> measureDiscretePad(data, offset)
    PaintPathEffects.PATH_DASH -> measurePathDashPad(data, offset, budget, pathResolver)
    PaintPathEffects.SUM ->
      measureCombinedPad(data, offset, depth, budget, isSum = true, pathResolver)
    PaintPathEffects.COMPOSE ->
      measureCombinedPad(data, offset, depth, budget, isSum = false, pathResolver)
    else -> null
  }
}

private fun measureDashPad(data: List<Float>, offset: Int): MeasuredEffectPad? {
  if (offset + 3 > data.size) return null
  val phase = data[offset + 1]
  val count = java.lang.Float.floatToRawIntBits(data[offset + 2])
  if (count !in 0..MAX_DASH_INTERVALS || offset + 3 + count > data.size) return null
  val intervals = FloatArray(count) { data[offset + 3 + it] }
  return MeasuredEffectPad(
    pad = 0f,
    nextOffset = offset + 3 + count,
    valid = isValidDash(intervals, phase),
    amplifies = false,
  )
}

private fun measureDiscretePad(data: List<Float>, offset: Int): MeasuredEffectPad? {
  if (offset + 3 > data.size) return null
  val segLen = data[offset + 1]
  val dev = data[offset + 2]
  val valid = allFinite(segLen, dev) && segLen >= MIN_EFFECT_STEP && dev >= 0f
  val pad = if (valid && dev > 0f) effectiveDiscreteDeviation(segLen, dev) else 0f
  return MeasuredEffectPad(pad, offset + 3, valid = valid, amplifies = valid)
}

private fun measureCombinedPad(
  data: List<Float>,
  offset: Int,
  depth: Int,
  budget: NodeBudget,
  isSum: Boolean,
  pathResolver: (Int) -> Path?,
): MeasuredEffectPad? {
  val first = measurePathEffectPad(data, offset + 1, depth + 1, budget, pathResolver) ?: return null
  val second =
    measurePathEffectPad(data, first.nextOffset, depth + 1, budget, pathResolver) ?: return null
  val valid = first.valid && second.valid && (isSum || !(first.amplifies && second.amplifies))
  val pad =
    if (valid) {
      (first.pad.toDouble() + second.pad.toDouble()).coerceAtMost(MAX_DIRTY_PAD).toFloat()
    } else {
      0f
    }
  val amplifies = valid && (first.amplifies || second.amplifies)
  return MeasuredEffectPad(pad, second.nextOffset, valid, amplifies)
}

private fun measurePathDashPad(
  data: List<Float>,
  offset: Int,
  budget: NodeBudget,
  pathResolver: (Int) -> Path?,
): MeasuredEffectPad? {
  if (offset + 5 > data.size) return null
  val shapeId = java.lang.Float.floatToRawIntBits(data[offset + 1])
  val advance = data[offset + 2]
  val phase = data[offset + 3]
  val shape = pathResolver(shapeId)
  val valid = validatePathDash(shape, advance, phase, budget)
  val pad = if (valid) pathDashStampExtent(shape!!) else 0f
  return MeasuredEffectPad(pad, offset + 5, valid = valid, amplifies = valid)
}

private fun pathDashStampExtent(shape: Path): Float {
  val b = shape.bounds
  val maxX = max(abs(b.left), abs(b.right))
  val maxY = max(abs(b.top), abs(b.bottom))
  val extent = hypot(maxX.toDouble(), maxY.toDouble())
  return if (extent.isFinite()) extent.coerceAtMost(MAX_DIRTY_PAD).toFloat() else 0f
}
