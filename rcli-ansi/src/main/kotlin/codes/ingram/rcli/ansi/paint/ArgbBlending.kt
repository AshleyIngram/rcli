package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.paint.ColorFilterSpec
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX = 0xFF
private const val MAX_D = 255.0
private const val RGB_MASK = 0x00FFFFFF
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private val RGB_SHIFTS = intArrayOf(RED_SHIFT, GREEN_SHIFT, 0)

/** Blending of packed, non-premultiplied ARGB colors. */
internal object ArgbBlending {
  fun alpha(argb: Int): Int = argb ushr ALPHA_SHIFT

  fun isOpaque(argb: Int): Boolean = alpha(argb) == MAX

  fun isSrcOver(mode: Int): Boolean =
    mode == PaintBundle.BLEND_MODE_SRC_OVER || mode == PaintBundle.BLEND_MODE_NULL

  fun isDst(mode: Int): Boolean = mode == PaintBundle.BLEND_MODE_DST

  /**
   * Whether [mode] can still modify or clear the destination when the source pixel has `alpha == 0`
   * (for example, `CLEAR`, `SRC`, `SRC_IN`, `DST_IN`, `SRC_OUT`, and `DST_ATOP`).
   */
  fun affectsWhenSourceTransparent(mode: Int): Boolean =
    when (mode) {
      PaintBundle.BLEND_MODE_CLEAR,
      PaintBundle.BLEND_MODE_SRC,
      PaintBundle.BLEND_MODE_SRC_IN,
      PaintBundle.BLEND_MODE_DST_IN,
      PaintBundle.BLEND_MODE_SRC_OUT,
      PaintBundle.BLEND_MODE_DST_ATOP -> true
      else -> false
    }

  /** Draws [source] over [backdrop], keeping the alpha of [backdrop]. */
  fun over(source: Int, backdrop: Int): Int {
    val sourceAlpha = alpha(source)
    return RGB_SHIFTS.fold(backdrop and RGB_MASK.inv()) { argb, shift ->
      val from = (backdrop ushr shift) and MAX
      val to = (source ushr shift) and MAX
      argb or (((from * (MAX - sourceAlpha) + to * sourceAlpha + MAX / 2) / MAX) shl shift)
    }
  }

  /**
   * Composites non-premultiplied ARGB [source] with [backdrop] using Porter-Duff [mode] (plus
   * `PLUS` / `PORTER_MODE_ADD`). Unrecognized or separable modes fall back to `SRC_OVER`.
   */
  fun blend(source: Int, backdrop: Int, mode: Int): Int =
    when {
      mode == PaintBundle.BLEND_MODE_DST -> backdrop
      mode == PaintBundle.BLEND_MODE_CLEAR -> 0
      mode == PaintBundle.BLEND_MODE_SRC -> source
      isSrcOver(mode) && isOpaque(source) -> source
      mode == PaintBundle.BLEND_MODE_PLUS || mode == PaintBundle.PORTER_MODE_ADD ->
        blendPlus(source, backdrop)
      else -> blendPorterDuff(source, backdrop, mode)
    }

  /**
   * Applies [filter] to [argb] for the blend modes used to tint icons. Any other mode leaves [argb]
   * unchanged.
   */
  fun tint(argb: Int, filter: ColorFilterSpec): Int =
    when (filter.mode) {
      PaintBundle.BLEND_MODE_SRC -> filter.color
      PaintBundle.BLEND_MODE_SRC_IN ->
        (((alpha(argb) * alpha(filter.color) + MAX / 2) / MAX) shl ALPHA_SHIFT) or
          (filter.color and RGB_MASK)
      PaintBundle.BLEND_MODE_SRC_ATOP -> over(filter.color, argb)
      else -> argb
    }
}

private fun blendPlus(source: Int, backdrop: Int): Int {
  val sa = ArgbBlending.alpha(source) / MAX_D
  val da = ArgbBlending.alpha(backdrop) / MAX_D
  val outA = min(1.0, sa + da)
  if (outA <= 0.0) return 0
  val r = unpremultiplyChannel(min(MAX_D, red(source) * sa + red(backdrop) * da), outA)
  val g = unpremultiplyChannel(min(MAX_D, green(source) * sa + green(backdrop) * da), outA)
  val b = unpremultiplyChannel(min(MAX_D, blue(source) * sa + blue(backdrop) * da), outA)
  return packArgb(outA, r, g, b)
}

private fun blendPorterDuff(source: Int, backdrop: Int, mode: Int): Int {
  val sa = ArgbBlending.alpha(source) / MAX_D
  val da = ArgbBlending.alpha(backdrop) / MAX_D
  val fs = sourceFactor(mode, da)
  val fd = destFactor(mode, sa)
  val outA = (sa * fs + da * fd).coerceIn(0.0, 1.0)
  if (outA <= 0.0) return 0
  val r = unpremultiplyChannel(red(source) * sa * fs + red(backdrop) * da * fd, outA)
  val g = unpremultiplyChannel(green(source) * sa * fs + green(backdrop) * da * fd, outA)
  val b = unpremultiplyChannel(blue(source) * sa * fs + blue(backdrop) * da * fd, outA)
  return packArgb(outA, r, g, b)
}

private fun sourceFactor(mode: Int, da: Double): Double =
  when (mode) {
    PaintBundle.BLEND_MODE_DST_OVER,
    PaintBundle.BLEND_MODE_SRC_OUT,
    PaintBundle.BLEND_MODE_XOR -> 1.0 - da
    PaintBundle.BLEND_MODE_SRC_IN,
    PaintBundle.BLEND_MODE_SRC_ATOP -> da
    PaintBundle.BLEND_MODE_DST_IN,
    PaintBundle.BLEND_MODE_DST_OUT -> 0.0
    PaintBundle.BLEND_MODE_DST_ATOP -> 1.0 - da
    else -> 1.0 // SRC_OVER / BLEND_MODE_NULL / fallback
  }

private fun destFactor(mode: Int, sa: Double): Double =
  when (mode) {
    PaintBundle.BLEND_MODE_SRC_IN,
    PaintBundle.BLEND_MODE_SRC_OUT -> 0.0
    PaintBundle.BLEND_MODE_DST_OVER -> 1.0
    PaintBundle.BLEND_MODE_DST_IN,
    PaintBundle.BLEND_MODE_DST_ATOP -> sa
    else -> 1.0 - sa // SRC_OVER / DST_OUT / SRC_ATOP / XOR / BLEND_MODE_NULL / fallback
  }

private fun unpremultiplyChannel(premul: Double, outA: Double): Int =
  (premul / outA).roundToInt().coerceIn(0, MAX)

private fun packArgb(outA: Double, r: Int, g: Int, b: Int): Int {
  val a = (outA * MAX_D).roundToInt().coerceIn(0, MAX)
  return if (a == 0) 0 else (a shl ALPHA_SHIFT) or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
}

private fun red(argb: Int): Int = (argb ushr RED_SHIFT) and MAX

private fun green(argb: Int): Int = (argb ushr GREEN_SHIFT) and MAX

private fun blue(argb: Int): Int = argb and MAX
