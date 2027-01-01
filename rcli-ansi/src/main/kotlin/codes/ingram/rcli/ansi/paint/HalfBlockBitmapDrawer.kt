package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.ColorFilterSpec
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Source sub-rectangle in bitmap pixel coordinates. */
internal data class BitmapSourceRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Destination rectangle in local RemoteCompose coordinates. */
internal data class BitmapDestRect(
  val left: Double,
  val top: Double,
  val right: Double,
  val bottom: Double,
) {
  val isValid: Boolean
    get() {
      val finiteX = left.isFinite() && right.isFinite()
      val finiteY = top.isFinite() && bottom.isFinite()
      val nonEmpty = left < right && top < bottom
      return finiteX && finiteY && nonEmpty
    }

  fun contains(x: Double, y: Double): Boolean {
    val inX = x >= left && x < right
    val inY = y >= top && y < bottom
    return inX && inY
  }
}

/**
 * Unicode half-block (`▀` / `▄` / space) bitmap drawer backing [StandardPaintContext].
 *
 * Encodes two vertically stacked RGB samples per terminal cell via inverse-affine mapping so
 * translations, scales, rotations, non-integer [codes.ingram.rcli.core.surface.TerminalMetrics],
 * active [CellGrid] clipping, and pixel/paint alpha compositing all behave cleanly without mutating
 * untouched or clipped cells.
 */
internal class HalfBlockBitmapDrawer(private val owner: StandardPaintContext) {
  fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) {
    if (!StandardPaintSupport.allFinite(left, top, right, bottom)) return
    val bitmap = lookupBitmap(id) ?: return
    drawSampled(
      bitmap = bitmap,
      src = BitmapSourceRect(0, 0, bitmap.width, bitmap.height),
      dst = BitmapDestRect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()),
    )
  }

  fun drawBitmap(id: Int, src: BitmapSourceRect, dst: BitmapDestRect) {
    val bitmap = lookupBitmap(id) ?: return
    if (src.left >= src.right || src.top >= src.bottom || !dst.isValid) return
    val clamped =
      BitmapSourceRect(
        left = src.left.coerceIn(0, bitmap.width),
        top = src.top.coerceIn(0, bitmap.height),
        right = src.right.coerceIn(0, bitmap.width),
        bottom = src.bottom.coerceIn(0, bitmap.height),
      )
    if (clamped.left >= clamped.right || clamped.top >= clamped.bottom) return
    val adjDst =
      if (clamped == src) {
        dst
      } else {
        val srcW = src.right.toDouble() - src.left.toDouble()
        val srcH = src.bottom.toDouble() - src.top.toDouble()
        val dstW = dst.right - dst.left
        val dstH = dst.bottom - dst.top
        BitmapDestRect(
          left = dst.left + ((clamped.left.toDouble() - src.left.toDouble()) / srcW) * dstW,
          top = dst.top + ((clamped.top.toDouble() - src.top.toDouble()) / srcH) * dstH,
          right = dst.left + ((clamped.right.toDouble() - src.left.toDouble()) / srcW) * dstW,
          bottom = dst.top + ((clamped.bottom.toDouble() - src.top.toDouble()) / srcH) * dstH,
        )
      }
    drawSampled(bitmap, clamped, adjDst)
  }

  internal fun drawBitmapDirect(
    bitmap: DecodedBitmap,
    dst: BitmapDestRect,
    alpha: Float,
    matrix: Matrix2D,
  ) {
    drawSampled(
      bitmap = bitmap,
      src = BitmapSourceRect(0, 0, bitmap.width, bitmap.height),
      dst = dst,
      matrix = matrix,
      paintAlpha = alpha,
      colorFilter = null,
      blendMode = PaintBundle.BLEND_MODE_SRC_OVER,
    )
  }

  private fun lookupBitmap(id: Int): DecodedBitmap? {
    val bitmap = owner.resolveBitmap(id) ?: return null
    return if (bitmap.width > 0 && bitmap.height > 0) bitmap else null
  }

  private fun drawSampled(
    bitmap: DecodedBitmap,
    src: BitmapSourceRect,
    dst: BitmapDestRect,
    matrix: Matrix2D = owner.matrixStack.current,
    paintAlpha: Float = owner.paintStateStack.current.alpha,
    colorFilter: ColorFilterSpec? = owner.paintStateStack.current.colorFilter,
    blendMode: Int = owner.paintStateStack.current.blendMode,
  ) {
    if (ArgbBlending.isDst(blendMode)) return
    val grid = owner.surface.grid
    val srcFilterOpaque =
      colorFilter != null &&
        colorFilter.mode == PaintBundle.BLEND_MODE_SRC &&
        ArgbBlending.alpha(colorFilter.color) > 0
    val transparentActive = ArgbBlending.affectsWhenSourceTransparent(blendMode)
    val validAlpha =
      paintAlpha.isFinite() && (paintAlpha > 0f || srcFilterOpaque || transparentActive)
    val canDraw =
      validAlpha &&
        !StandardPaintSupport.isSingular(matrix) &&
        StandardPaintSupport.allFinite(matrix.m02, matrix.m12)
    if (!canDraw || !dst.isValid || grid.currentClip.isEmpty) return

    val destCells = mapDestRectToCellRect(matrix, dst, grid.currentClip)
    val visible = destCells.intersect(grid.currentClip)
    if (visible.isEmpty) return

    val sampler =
      InverseBitmapSampler(
        matrix = matrix,
        bitmap = bitmap,
        src = src,
        dst = dst,
        paintAlpha = paintAlpha.toDouble(),
        colorFilter = colorFilter,
        blendMode = blendMode,
      )
    for (row in visible.top until visible.bottom) {
      paintRow(grid, visible.left until visible.right, row, sampler, blendMode)
    }
  }

  private fun mapDestRectToCellRect(
    matrix: Matrix2D,
    dst: BitmapDestRect,
    fallback: CellRect,
  ): CellRect {
    val m00 = matrix.m00.toDouble()
    val m01 = matrix.m01.toDouble()
    val m02 = matrix.m02.toDouble()
    val m10 = matrix.m10.toDouble()
    val m11 = matrix.m11.toDouble()
    val m12 = matrix.m12.toDouble()
    val x0 = m00 * dst.left + m01 * dst.top + m02
    val y0 = m10 * dst.left + m11 * dst.top + m12
    val x1 = m00 * dst.right + m01 * dst.top + m02
    val y1 = m10 * dst.right + m11 * dst.top + m12
    val x2 = m00 * dst.right + m01 * dst.bottom + m02
    val y2 = m10 * dst.right + m11 * dst.bottom + m12
    val x3 = m00 * dst.left + m01 * dst.bottom + m02
    val y3 = m10 * dst.left + m11 * dst.bottom + m12
    val minX = minOf(x0, x1, x2, x3)
    val minY = minOf(y0, y1, y2, y3)
    val maxX = maxOf(x0, x1, x2, x3)
    val maxY = maxOf(y0, y1, y2, y3)
    val finiteX = minX.isFinite() && maxX.isFinite()
    val finiteY = minY.isFinite() && maxY.isFinite()
    if (!finiteX || !finiteY) {
      return fallback
    }
    if (minX >= maxX || minY >= maxY) return CellRect.EMPTY
    val cellW = owner.metrics.cellPixelWidth.toDouble()
    val cellH = owner.metrics.cellPixelHeight.toDouble()
    val cellLeft = floorDivSaturatingDouble(minX, cellW)
    val cellTop = floorDivSaturatingDouble(minY, cellH)
    val cellRight = ceilDivSaturatingDouble(maxX, cellW)
    val cellBottom = ceilDivSaturatingDouble(maxY, cellH)
    return if (cellLeft >= cellRight || cellTop >= cellBottom) {
      CellRect.EMPTY
    } else {
      CellRect(cellLeft, cellTop, cellRight, cellBottom)
    }
  }

  private fun paintRow(
    grid: CellGrid,
    colRange: IntRange,
    row: Int,
    sampler: InverseBitmapSampler,
    blendMode: Int,
  ) {
    val cellW = owner.metrics.cellPixelWidth.toDouble()
    val cellH = owner.metrics.cellPixelHeight.toDouble()
    val wyTop = (row + 0.25) * cellH
    val wyBot = (row + 0.75) * cellH
    var savedContCol = -1
    var savedContBg: TerminalColor = TerminalColor.Default
    for (col in colRange) {
      val wx = (col + 0.5) * cellW
      val topSample = sampler.sample(wx, wyTop)
      val botSample = sampler.sample(wx, wyBot)
      if (topSample == null && botSample == null) continue
      val existing = grid[col, row]
      val baseTop =
        when {
          col == savedContCol -> savedContBg
          existing.grapheme == UPPER_HALF_BLOCK -> existing.fg
          else -> existing.bg
        }
      val baseBot =
        when {
          col == savedContCol -> savedContBg
          existing.grapheme == LOWER_HALF_BLOCK -> existing.fg
          else -> existing.bg
        }
      if (existing.displayWidth == 2 && col + 1 < grid.columns) {
        savedContCol = col + 1
        savedContBg = grid[col + 1, row].bg
      }
      composeHalfBlockCell(topSample, botSample, baseTop, baseBot, blendMode)?.let {
        grid[col, row] = it
      }
    }
  }

  private fun composeHalfBlockCell(
    topSample: AlphaSample?,
    botSample: AlphaSample?,
    baseTop: TerminalColor,
    baseBot: TerminalColor,
    blendMode: Int,
  ): Cell? {
    if (topSample == null && botSample == null) return null
    val topColor = topSample?.let { blendSample(it, baseTop, blendMode) } ?: baseTop
    val botColor = botSample?.let { blendSample(it, baseBot, blendMode) } ?: baseBot
    return when {
      topColor == botColor -> Cell(grapheme = " ", fg = TerminalColor.Default, bg = topColor)
      topColor == TerminalColor.Default ->
        Cell(grapheme = LOWER_HALF_BLOCK, fg = botColor, bg = topColor)
      botColor == TerminalColor.Default ->
        Cell(grapheme = UPPER_HALF_BLOCK, fg = topColor, bg = botColor)
      topSample == null -> Cell(grapheme = LOWER_HALF_BLOCK, fg = botColor, bg = topColor)
      else -> Cell(grapheme = UPPER_HALF_BLOCK, fg = topColor, bg = botColor)
    }
  }

  private fun blendSample(sample: AlphaSample, dst: TerminalColor, blendMode: Int): TerminalColor {
    val sampled = TerminalColor.Rgb((sample.alpha shl ALPHA_SHIFT) or sample.rgb)
    return blendWithMode(sampled, dst, blendMode, owner.activeDefaultBackdrop)
  }

  private class AlphaSample(val rgb: Int, val alpha: Int)

  @Suppress("LongParameterList")
  private class InverseBitmapSampler(
    matrix: Matrix2D,
    private val bitmap: DecodedBitmap,
    private val src: BitmapSourceRect,
    private val dst: BitmapDestRect,
    private val paintAlpha: Double,
    private val colorFilter: ColorFilterSpec?,
    blendMode: Int,
  ) {
    private val m00 = matrix.m00.toDouble()
    private val m01 = matrix.m01.toDouble()
    private val m02 = matrix.m02.toDouble()
    private val m10 = matrix.m10.toDouble()
    private val m11 = matrix.m11.toDouble()
    private val m12 = matrix.m12.toDouble()
    private val invDet = 1.0 / (m00 * m11 - m01 * m10)
    private val dstWidth = dst.right - dst.left
    private val dstHeight = dst.bottom - dst.top
    private val srcWidth = (src.right - src.left).toDouble()
    private val srcHeight = (src.bottom - src.top).toDouble()
    private val transparentActive = ArgbBlending.affectsWhenSourceTransparent(blendMode)

    fun sample(wx: Double, wy: Double): AlphaSample? {
      val tx = wx - m02
      val ty = wy - m12
      val lx = (m11 * tx - m01 * ty) * invDet
      val ly = (-m10 * tx + m00 * ty) * invDet
      if (!lx.isFinite() || !ly.isFinite() || !dst.contains(lx, ly)) return null
      val u = (lx - dst.left) / dstWidth
      val v = (ly - dst.top) / dstHeight
      if (!u.isFinite() || !v.isFinite()) return null
      val sx = (src.left + floor(u * srcWidth).toInt()).coerceIn(src.left, src.right - 1)
      val sy = (src.top + floor(v * srcHeight).toInt()).coerceIn(src.top, src.bottom - 1)
      val rawArgb = bitmap.getPixel(sx, sy)
      val rawAlpha = (rawArgb ushr ALPHA_SHIFT) and CHANNEL_MASK
      val modulatedAlpha = (rawAlpha * paintAlpha).roundToInt().coerceIn(0, CHANNEL_MASK)
      val modulatedArgb = (modulatedAlpha shl ALPHA_SHIFT) or (rawArgb and RGB_MASK)
      val filteredArgb = colorFilter?.let { ArgbBlending.tint(modulatedArgb, it) } ?: modulatedArgb
      val effAlpha = ArgbBlending.alpha(filteredArgb)
      return when {
        effAlpha > 0 -> AlphaSample(filteredArgb and RGB_MASK, effAlpha)
        transparentActive -> AlphaSample(0, 0)
        else -> null
      }
    }
  }

  private companion object {
    const val UPPER_HALF_BLOCK = "\u2580"
    const val LOWER_HALF_BLOCK = "\u2584"
    const val ALPHA_SHIFT = 24
    const val CHANNEL_MASK = 0xFF
    const val RGB_MASK = 0x00FFFFFF
  }
}

private const val CELL_SNAP_EPSILON: Double = 1e-5
private const val MAX_CELL_SNAP_EPSILON: Double = 1e-2

private fun floorDivSaturatingDouble(value: Double, divisor: Double): Int {
  val scaled = value / divisor
  val eps = minOf(CELL_SNAP_EPSILON * maxOf(1.0, abs(scaled)), MAX_CELL_SNAP_EPSILON)
  return floor(scaled + eps).coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}

private fun ceilDivSaturatingDouble(value: Double, divisor: Double): Int {
  val scaled = value / divisor
  val eps = minOf(CELL_SNAP_EPSILON * maxOf(1.0, abs(scaled)), MAX_CELL_SNAP_EPSILON)
  return ceil(scaled - eps).coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}
