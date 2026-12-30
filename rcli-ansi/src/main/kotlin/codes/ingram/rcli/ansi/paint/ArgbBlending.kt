package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.paint.ColorFilterSpec

/** Blending of packed, non-premultiplied ARGB colors. */
internal object ArgbBlending {
  private const val MAX = 0xFF
  private const val RGB_MASK = 0x00FFFFFF
  private const val ALPHA_SHIFT = 24
  private val RGB_SHIFTS = intArrayOf(16, 8, 0)

  fun alpha(argb: Int): Int = argb ushr ALPHA_SHIFT

  fun isOpaque(argb: Int): Boolean = alpha(argb) == MAX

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
