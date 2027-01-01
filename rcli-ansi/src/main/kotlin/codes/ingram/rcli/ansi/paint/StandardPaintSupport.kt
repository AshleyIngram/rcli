package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.canvas.BoxBorderStyle
import codes.ingram.rcli.ansi.text.GraphemeCluster
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.UnderlineStyle
import com.ibm.icu.lang.UCharacter
import com.ibm.icu.text.Bidi
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Cohesive internal geometry, color, BiDi, and cell-row painting helpers shared by
 * [StandardPaintContext] and downstream `:rcli-ansi` drawers.
 */
internal object StandardPaintSupport {
  private const val HEAVY_STROKE_WIDTH_THRESHOLD: Float = 3f
  private const val BOLD_WEIGHT_THRESHOLD: Int = 600
  private const val ALPHA_CHANNEL_MASK: Int = 0xFF
  private const val RGB_CHANNEL_MASK: Int = 0x00FFFFFF
  private const val ALPHA_SHIFT: Int = 24
  private const val SINGULAR_DET_EPSILON: Double = 1e-6

  fun allFinite(vararg values: Float): Boolean {
    for (value in values) {
      if (!value.isFinite()) return false
    }
    return true
  }

  /**
   * Returns `true` when [matrix] is singular or numerically collapsed within Float32 rounding
   * tolerance (relative to its squared Frobenius norm) or non-finite in `Double` precision.
   */
  fun isSingular(matrix: Matrix2D): Boolean {
    val m00 = matrix.m00.toDouble()
    val m01 = matrix.m01.toDouble()
    val m10 = matrix.m10.toDouble()
    val m11 = matrix.m11.toDouble()
    val det = m00 * m11 - m01 * m10
    val normSq = m00 * m00 + m01 * m01 + m10 * m10 + m11 * m11
    return !det.isFinite() ||
      !normSq.isFinite() ||
      normSq == 0.0 ||
      abs(det) <= SINGULAR_DET_EPSILON * normSq
  }

  /**
   * Converts a continuous pixel coordinate to a 0-based cell index via floor division, snapping
   * values within Float32 rounding tolerance of an integer cell boundary upward so non-integer
   * [TerminalMetrics] multiples do not suffer off-by-one drift.
   */
  fun pxToCell(pixel: Float, cellSize: Float): Int = floorDivSaturating(pixel, cellSize)

  /**
   * Resolves the effective foreground/fill color from [paint] by combining base color alpha with
   * [PaintState.alpha], then applying a tint [PaintState.colorFilter]. Returns `null` for
   * `BLEND_MODE_DST` or when alpha is `0` under modes that ignore transparent sources; returns
   * `TerminalColor.Rgb(0)` when alpha is `0` under transparent-active modes (`CLEAR`, `SRC`, etc.).
   */
  fun resolveEffectiveColor(paint: PaintState): TerminalColor.Rgb? {
    if (ArgbBlending.isDst(paint.blendMode)) return null
    val baseArgb = paint.gradient?.colors?.firstOrNull() ?: paint.color
    val baseAlpha = (baseArgb ushr ALPHA_SHIFT) and ALPHA_CHANNEL_MASK
    val paintAlpha = (baseAlpha * paint.alpha).roundToInt().coerceIn(0, ALPHA_CHANNEL_MASK)
    val argb = (paintAlpha shl ALPHA_SHIFT) or (baseArgb and RGB_CHANNEL_MASK)
    val filtered = paint.colorFilter?.let { ArgbBlending.tint(argb, it) } ?: argb
    return when {
      ArgbBlending.alpha(filtered) > 0 -> TerminalColor.Rgb(filtered)
      ArgbBlending.affectsWhenSourceTransparent(paint.blendMode) -> TerminalColor.Rgb(0)
      else -> null
    }
  }

  /** Builds [CellAttrs] from [paint] typeface flags plus optional text decorations. */
  fun resolveTextAttrs(
    paint: PaintState,
    underline: Boolean = false,
    strikethrough: Boolean = false,
  ): CellAttrs =
    CellAttrs(
      bold = paint.typeface.weight >= BOLD_WEIGHT_THRESHOLD,
      italic = paint.typeface.italic,
      strikethrough = strikethrough,
      underlineStyle = if (underline) UnderlineStyle.SINGLE else UnderlineStyle.NONE,
    )

  /** Chooses the Unicode box-drawing border style for a rectangle stroke. */
  fun resolveBorderStyle(paint: PaintState, rounded: Boolean): BoxBorderStyle =
    when {
      rounded -> BoxBorderStyle.ROUNDED
      paint.strokeWidth >= HEAVY_STROKE_WIDTH_THRESHOLD -> BoxBorderStyle.HEAVY
      else -> BoxBorderStyle.SHARP
    }

  /**
   * Maps a local rectangle `[left, right) x [top, bottom)` through [matrix] into an unclamped
   * axis-aligned [CellRect] in grid coordinates, returning [CellRect.EMPTY] for non-finite,
   * singular-transform, or degenerate inputs.
   *
   * Leaving the result unclamped preserves true geometric edges when
   * [codes.ingram.rcli.ansi.canvas.BoxDrawingPainter] draws borders partially outside the viewport,
   * while [CellGrid.pushClip] intersects with grid bounds.
   */
  fun mapRectToCellRect(
    matrix: Matrix2D,
    metrics: TerminalMetrics,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
  ): CellRect {
    if (isSingular(matrix)) return CellRect.EMPTY
    if (!allFinite(left, top, right, bottom) || left >= right || top >= bottom) {
      return CellRect.EMPTY
    }
    val x0 = matrix.mapX(left, top)
    val y0 = matrix.mapY(left, top)
    val x1 = matrix.mapX(right, top)
    val y1 = matrix.mapY(right, top)
    val x2 = matrix.mapX(right, bottom)
    val y2 = matrix.mapY(right, bottom)
    val x3 = matrix.mapX(left, bottom)
    val y3 = matrix.mapY(left, bottom)
    val minX = minOf(x0, x1, x2, x3)
    val minY = minOf(y0, y1, y2, y3)
    val maxX = maxOf(x0, x1, x2, x3)
    val maxY = maxOf(y0, y1, y2, y3)
    if (!allFinite(minX, minY, maxX, maxY) || minX >= maxX || minY >= maxY) {
      return CellRect.EMPTY
    }
    val cellLeft = floorDivSaturating(minX, metrics.cellPixelWidth)
    val cellTop = floorDivSaturating(minY, metrics.cellPixelHeight)
    val cellRight = ceilDivSaturating(maxX, metrics.cellPixelWidth)
    val cellBottom = ceilDivSaturating(maxY, metrics.cellPixelHeight)
    return if (cellLeft >= cellRight || cellTop >= cellBottom) {
      CellRect.EMPTY
    } else {
      CellRect(cellLeft, cellTop, cellRight, cellBottom)
    }
  }

  /**
   * Reorders [graphemes] into visual left-to-right display order using ICU4J BiDi with an explicit
   * LTR or RTL paragraph level and bracket mirroring for odd runs.
   */
  fun reorderForDisplay(graphemes: List<GraphemeCluster>, rtl: Boolean): List<GraphemeCluster> {
    if (graphemes.isEmpty()) return graphemes
    val textBuilder = StringBuilder()
    val startOffsets = IntArray(graphemes.size)
    for (index in graphemes.indices) {
      startOffsets[index] = textBuilder.length
      textBuilder.append(graphemes[index].text)
    }
    val bidi = Bidi()
    bidi.reorderingMode = Bidi.REORDER_DEFAULT.toInt()
    bidi.setPara(textBuilder.toString(), if (rtl) Bidi.RTL else Bidi.LTR, null)
    if (bidi.direction == Bidi.LTR) return graphemes

    val visual = ArrayList<GraphemeCluster>(graphemes.size)
    for (runIndex in 0 until bidi.countRuns()) {
      val run = bidi.getVisualRun(runIndex)
      val fromIdx = lowerBound(startOffsets, run.start)
      val toIdx = lowerBound(startOffsets, run.limit)
      if (run.isOddRun) {
        for (i in toIdx - 1 downTo fromIdx) {
          visual.add(mirrorCluster(graphemes[i]))
        }
      } else {
        for (i in fromIdx until toIdx) {
          visual.add(graphemes[i])
        }
      }
    }
    return visual
  }

  /**
   * Paints a single visual row of [graphemes] onto [grid] starting at `([startCol], [row])`,
   * honoring [CellGrid.currentClip], wide graphemes, and existing cell backgrounds.
   */
  @Suppress("LongParameterList")
  fun paintGraphemeRow(
    grid: CellGrid,
    startCol: Int,
    row: Int,
    graphemes: List<GraphemeCluster>,
    fg: TerminalColor,
    attrs: CellAttrs,
    defaultBackdrop: TerminalColor.Rgb? = null,
    blendMode: Int = PaintBundle.BLEND_MODE_SRC_OVER,
  ) {
    val clip = grid.currentClip
    if (clip.isEmpty || row !in clip.top until clip.bottom) return
    var col = startCol.toLong()
    var savedContCol = Long.MIN_VALUE
    var savedContBg: TerminalColor = TerminalColor.Default
    var index = 0
    while (index < graphemes.size && col < clip.right) {
      val cluster = graphemes[index++]
      val width = cluster.displayWidth
      if (width == 0) continue
      if (col >= clip.left && (width == 1 || col + 1L < clip.right)) {
        val targetCol = col.toInt()
        val existing = grid[targetCol, row]
        val resolvedBg = if (col == savedContCol) savedContBg else existing.bg
        val trailingCol = targetCol + width - 1
        val trailingExisting = if (width == 2) grid[trailingCol, row] else existing
        if (trailingExisting.displayWidth == 2 && trailingCol + 1 < grid.columns) {
          savedContCol = trailingCol.toLong() + 1L
          savedContBg = grid[trailingCol + 1, row].bg
        }
        grid[targetCol, row] =
          Cell(
            grapheme = cluster.text,
            fg = resolveTextForeground(fg, resolvedBg, defaultBackdrop, blendMode),
            bg = resolvedBg,
            attrs = attrs,
            displayWidth = width,
          )
      }
      col += width.toLong()
    }
  }
}

private fun resolveTextForeground(
  fg: TerminalColor,
  bg: TerminalColor,
  defaultBackdrop: TerminalColor.Rgb?,
  blendMode: Int,
): TerminalColor {
  if (fg !is TerminalColor.Rgb) return fg
  val blended = blendWithMode(fg, bg, blendMode, defaultBackdrop)
  return if (blended == TerminalColor.Default) defaultBackdrop ?: TerminalColor.Default else blended
}

/**
 * Alpha-blends translucent [sampled] over [backdrop], falling back to [defaultBackdrop] when
 * [backdrop] is [TerminalColor.Default]. Returns [sampled] unchanged when opaque or when no RGB
 * backdrop is available.
 */
internal fun blendOverBackdrop(
  sampled: TerminalColor.Rgb,
  backdrop: TerminalColor,
  defaultBackdrop: TerminalColor.Rgb? = null,
): TerminalColor.Rgb {
  if (ArgbBlending.isOpaque(sampled.argb)) return sampled
  val effectiveBackdrop =
    when (backdrop) {
      is TerminalColor.Rgb -> backdrop
      TerminalColor.Default -> defaultBackdrop
    }
  return if (effectiveBackdrop != null) {
    TerminalColor.Rgb(ArgbBlending.over(sampled.argb, effectiveBackdrop.argb))
  } else {
    sampled
  }
}

/**
 * Composites [sampled] with [backdrop] using Porter-Duff [blendMode]. For `SRC_OVER` / `NULL`,
 * preserves [blendOverBackdrop] semantics; for other modes, treats [TerminalColor.Default] as
 * transparent (`0x00000000`) and returns [TerminalColor.Default] when the composited alpha is `0`.
 */
internal fun blendWithMode(
  sampled: TerminalColor.Rgb,
  backdrop: TerminalColor,
  blendMode: Int,
  defaultBackdrop: TerminalColor.Rgb? = null,
): TerminalColor {
  if (ArgbBlending.isSrcOver(blendMode)) {
    return blendOverBackdrop(sampled, backdrop, defaultBackdrop)
  }
  val dstArgb = (backdrop as? TerminalColor.Rgb)?.argb ?: 0
  val resultArgb = ArgbBlending.blend(sampled.argb, dstArgb, blendMode)
  return when {
    ArgbBlending.alpha(resultArgb) == 0 -> TerminalColor.Default
    !ArgbBlending.isOpaque(resultArgb) && defaultBackdrop != null ->
      TerminalColor.Rgb(ArgbBlending.over(resultArgb, defaultBackdrop.argb))
    else -> TerminalColor.Rgb(resultArgb)
  }
}

/**
 * Draws a box-drawing border for non-`SRC_OVER` [blendMode]s. Resolves each perimeter cell through
 * [blendWithMode]: cells that composite to transparent (`TerminalColor.Default`) are cleared to
 * [Cell.EMPTY], while cells that resolve to an RGB color receive the box-drawing glyph.
 */
@Suppress("LongParameterList")
internal fun drawNonSrcOverBorder(
  grid: CellGrid,
  rect: CellRect,
  color: TerminalColor.Rgb,
  blendMode: Int,
  style: BoxBorderStyle,
  defaultBackdrop: TerminalColor.Rgb?,
) {
  val visible = rect.intersect(grid.currentClip)
  if (visible.isEmpty) return
  val scratch = CellGrid(visible.width, visible.height)
  val shiftedRect =
    CellRect(
      left = rect.left - visible.left,
      top = rect.top - visible.top,
      right = rect.right - visible.left,
      bottom = rect.bottom - visible.top,
    )
  codes.ingram.rcli.ansi.canvas.BoxDrawingPainter.drawBorder(
    grid = scratch,
    rect = shiftedRect,
    style = style,
    fg = color,
    bg = null,
  )
  for (row in 0 until visible.height) {
    val dstRow = visible.top + row
    for (col in 0 until visible.width) {
      val glyph = scratch[col, row].grapheme
      if (glyph == " ") continue
      val dstCol = visible.left + col
      val backdrop = grid[dstCol, dstRow].bg
      val resolved = blendWithMode(color, backdrop, blendMode, defaultBackdrop)
      grid[dstCol, dstRow] =
        if (resolved == TerminalColor.Default) {
          Cell.EMPTY
        } else {
          Cell(grapheme = glyph, fg = resolved, bg = backdrop)
        }
    }
  }
}

private const val CELL_SNAP_EPSILON: Double = 1e-5
private const val MAX_CELL_SNAP_EPSILON: Double = 1e-2
private const val AXIS_ALIGN_EPS: Double = 1e-5

/**
 * Returns `true` when [matrix] has negligible off-diagonal shear/rotation relative to its scale.
 */
internal fun isScaleRelativeAxisAligned(matrix: Matrix2D): Boolean {
  val sx = abs(matrix.m00.toDouble())
  val sy = abs(matrix.m11.toDouble())
  return sx > 0.0 &&
    sy > 0.0 &&
    abs(matrix.m01.toDouble()) <= AXIS_ALIGN_EPS * sy &&
    abs(matrix.m10.toDouble()) <= AXIS_ALIGN_EPS * sx
}

/**
 * Returns `true` when [matrix] maps axis-aligned rectangles to screen-axis-aligned rectangles (0°,
 * 90°, 180°, or 270° rotations plus scale/reflection, with negligible shear).
 */
internal fun isRectScreenAxisAligned(matrix: Matrix2D): Boolean {
  if (isScaleRelativeAxisAligned(matrix)) return true
  val m00 = abs(matrix.m00.toDouble())
  val m01 = abs(matrix.m01.toDouble())
  val m10 = abs(matrix.m10.toDouble())
  val m11 = abs(matrix.m11.toDouble())
  return m01 > 0.0 && m10 > 0.0 && m00 <= AXIS_ALIGN_EPS * m10 && m11 <= AXIS_ALIGN_EPS * m01
}

private fun cellSnapEpsilon(scaled: Double): Double =
  minOf(CELL_SNAP_EPSILON * maxOf(1.0, abs(scaled)), MAX_CELL_SNAP_EPSILON)

private fun floorDivSaturating(value: Float, divisor: Float): Int {
  if (value.isNaN()) return 0
  val scaled = value.toDouble() / divisor.toDouble()
  val eps = cellSnapEpsilon(scaled)
  return floor(scaled + eps).coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}

private fun ceilDivSaturating(value: Float, divisor: Float): Int {
  if (value.isNaN()) return 0
  val scaled = value.toDouble() / divisor.toDouble()
  val eps = cellSnapEpsilon(scaled)
  return ceil(scaled - eps).coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}

private fun lowerBound(offsets: IntArray, target: Int): Int {
  var low = 0
  var high = offsets.size
  while (low < high) {
    val mid = (low + high) ushr 1
    if (offsets[mid] < target) low = mid + 1 else high = mid
  }
  return low
}

private fun mirrorCluster(cluster: GraphemeCluster): GraphemeCluster {
  if (cluster.text.isEmpty()) return cluster
  val baseCp = UCharacter.codePointAt(cluster.text, 0)
  if (!UCharacter.isMirrored(baseCp)) return cluster
  val mirrored = UCharacter.getMirror(baseCp)
  if (mirrored == baseCp) return cluster
  val baseLen = Character.charCount(baseCp)
  val mirroredBase = String(Character.toChars(mirrored))
  val mirroredText =
    if (baseLen == cluster.text.length) {
      mirroredBase
    } else {
      mirroredBase + cluster.text.substring(baseLen)
    }
  return cluster.copy(text = mirroredText)
}
