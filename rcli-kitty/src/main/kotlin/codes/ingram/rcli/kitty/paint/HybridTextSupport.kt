package codes.ingram.rcli.kitty.paint

import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.text.GraphemeCluster
import codes.ingram.rcli.ansi.text.TerminalTextLayout
import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.paint.Matrix2D
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.core.surface.UnderlineStyle
import codes.ingram.rcli.kitty.protocol.KittyTextSizingEncoder
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.allFinite
import codes.ingram.rcli.kitty.raster.drawText
import codes.ingram.rcli.kitty.raster.sanitizeUtf16
import codes.ingram.rcli.kitty.raster.withResolvedFont
import java.text.Bidi
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Computed text layout carrying OSC 66 scaling metadata alongside the underlying
 * [TerminalTextLayout] for [KittyHybridPaintContext].
 */
class KittyTextLayout(
  val terminalLayout: TerminalTextLayout,
  val textScale: TextScale,
  val cellSpan: Int,
  val forceSkiko: Boolean = false,
) : RcPlatformServices.ComputedTextLayout {
  override fun getWidth(): Float = terminalLayout.getWidth()

  override fun getHeight(): Float = terminalLayout.getHeight()

  override fun getVisibleLineCount(): Int = terminalLayout.getVisibleLineCount()

  override fun isHyphenatedText(): Boolean = terminalLayout.isHyphenatedText()
}

internal data class TextSizingChoice(
  val textScale: TextScale,
  val cellSpan: Int,
  val forceSkiko: Boolean,
)

internal data class ScaledTextStyle(
  val fg: TerminalColor,
  val attrs: CellAttrs,
  val textScale: TextScale,
  val cellSpan: Int,
)

/**
 * Helpers for OSC 66 text sizing quantization, native-vs-Skiko text routing, and scaled cell
 * painting.
 */
internal object HybridTextSupport {
  const val MAX_NATIVE_TEXT_SCALE: Float = 7.5f
  const val CIRCLE_TEMP_PATH_ID: Int = Int.MIN_VALUE

  private const val BOLD_WEIGHT_THRESHOLD: Int = 600
  private const val ALPHA_SHIFT: Int = 24
  private const val ALPHA_MASK: Int = 0xFF
  private const val RGB_MASK: Int = 0x00FFFFFF
  private const val SINGULAR_DET_EPSILON: Double = 1e-6
  private const val CELL_SNAP_EPSILON: Double = 1e-5
  private const val MAX_CELL_SNAP_EPSILON: Double = 1e-2

  fun resolveTextSizing(
    textSize: Float,
    metrics: TerminalMetrics,
    variableTextSizing: Boolean,
    allowFractional: Boolean,
  ): TextSizingChoice {
    if (!variableTextSizing || !textSize.isFinite() || textSize <= 0f) {
      return TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    }
    val raw = textSize / metrics.cellPixelHeight
    if (raw > MAX_NATIVE_TEXT_SCALE) {
      return TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = true)
    }
    val spec = KittyTextSizingEncoder.quantize(TextScale(raw), allowFractional = allowFractional)
    return TextSizingChoice(
      TextScale(spec.effectiveScale),
      cellSpan = spec.scale,
      forceSkiko = false,
    )
  }

  fun scaledMetrics(metrics: TerminalMetrics, cellSpan: Int): TerminalMetrics =
    if (cellSpan <= 1) {
      metrics
    } else {
      TerminalMetrics(
        columns = metrics.columns,
        rows = metrics.rows,
        cellPixelWidth = metrics.cellPixelWidth * cellSpan,
        cellPixelHeight = metrics.cellPixelHeight * cellSpan,
        density = metrics.density,
      )
    }

  fun canUseNativeText(
    matrix: Matrix2D,
    paint: PaintState,
    hasNonRectClip: Boolean,
    insideGraphicsLayer: Boolean,
    hasCustomFont: Boolean,
  ): Boolean =
    matrix.isAxisAlignedTranslation &&
      !hasNonRectClip &&
      !insideGraphicsLayer &&
      !hasCustomFont &&
      paint.gradient == null &&
      paint.shaderId == 0 &&
      paint.textureShader == null &&
      paint.pathEffect == null &&
      paint.colorFilter == null &&
      paint.style == PaintBundle.STYLE_FILL &&
      (paint.blendMode == PaintBundle.BLEND_MODE_SRC_OVER ||
        paint.blendMode == PaintBundle.BLEND_MODE_NULL)

  fun resolveEffectiveColor(paint: PaintState): TerminalColor.Rgb? {
    val baseArgb = paint.color
    val baseAlpha = (baseArgb ushr ALPHA_SHIFT) and ALPHA_MASK
    val effectiveAlpha = (baseAlpha * paint.alpha).roundToInt().coerceIn(0, ALPHA_MASK)
    if (effectiveAlpha == 0) return null
    return TerminalColor.Rgb((effectiveAlpha shl ALPHA_SHIFT) or (baseArgb and RGB_MASK))
  }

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

  fun pxToCell(pixel: Float, cellSize: Float): Int {
    if (pixel.isNaN()) return 0
    val scaled = pixel.toDouble() / cellSize.toDouble()
    val eps = min(CELL_SNAP_EPSILON * max(1.0, abs(scaled)), MAX_CELL_SNAP_EPSILON)
    return floor(scaled + eps).coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
  }

  fun mapLocalBoundsToCells(
    matrix: Matrix2D,
    metrics: TerminalMetrics,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    pad: Float = 0f,
  ): CellRect {
    if (isSingular(matrix) || !allFinite(left, top, right, bottom, pad)) return CellRect.EMPTY
    val safePad = pad.coerceAtLeast(0f)
    val l = left - safePad
    val t = top - safePad
    val r = right + safePad
    val b = bottom + safePad
    if (l >= r || t >= b) return CellRect.EMPTY
    val x0 = matrix.mapX(l, t)
    val y0 = matrix.mapY(l, t)
    val x1 = matrix.mapX(r, t)
    val y1 = matrix.mapY(r, t)
    val x2 = matrix.mapX(r, b)
    val y2 = matrix.mapY(r, b)
    val x3 = matrix.mapX(l, b)
    val y3 = matrix.mapY(l, b)
    return metrics.pxRectToCellRect(
      minOf(x0, x1, x2, x3),
      minOf(y0, y1, y2, y3),
      maxOf(x0, x1, x2, x3),
      maxOf(y0, y1, y2, y3),
    )
  }

  fun paintScaledGraphemeRow(
    grid: CellGrid,
    startCol: Int,
    row: Int,
    graphemes: List<GraphemeCluster>,
    style: ScaledTextStyle,
  ): CellRect {
    val clip = grid.currentClip
    if (clip.isEmpty || row < clip.top || row + style.cellSpan > clip.bottom) return CellRect.EMPTY
    var col = startCol.toLong()
    var minCol = Int.MAX_VALUE
    var maxCol = Int.MIN_VALUE
    var index = 0
    while (index < graphemes.size && col < clip.right) {
      val cluster = graphemes[index++]
      val width = cluster.displayWidth
      if (width > 0) {
        val spanCols = width.toLong() * style.cellSpan.toLong()
        if (col >= clip.left && col + spanCols <= clip.right) {
          val targetCol = col.toInt()
          grid[targetCol, row] =
            Cell(
              grapheme = cluster.text,
              fg = style.fg,
              bg = TerminalColor.Default,
              attrs = style.attrs,
              textScale = style.textScale,
              displayWidth = width,
            )
          minCol = min(minCol, targetCol)
          maxCol = max(maxCol, (col + spanCols).toInt())
        }
        col += spanCols
      }
    }
    return if (minCol < maxCol) {
      CellRect(minCol, row, maxCol, row + style.cellSpan)
    } else {
      CellRect.EMPTY
    }
  }
}

private const val CIRCLE_KAPPA: Double = 0.5522847498307936

internal fun computeScaledRowBounds(
  startCol: Int,
  row: Int,
  graphemes: List<GraphemeCluster>,
  cellSpan: Int,
): CellRect {
  var totalCols = 0L
  for (cluster in graphemes) {
    totalCols += cluster.displayWidth.toLong() * cellSpan.toLong()
  }
  if (totalCols <= 0L) return CellRect.EMPTY
  val right = (startCol.toLong() + totalCols).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  val bottom = (row.toLong() + cellSpan.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  return CellRect(startCol, row, right, bottom)
}

internal fun canPaintScaledRowCleanly(
  clip: CellRect,
  startCol: Int,
  row: Int,
  graphemes: List<GraphemeCluster>,
  cellSpan: Int,
): Boolean {
  if (cellSpan <= 1) return true
  val bounds = computeScaledRowBounds(startCol, row, graphemes, cellSpan)
  if (bounds.isEmpty || bounds.intersect(clip).isEmpty) return true
  return bounds.left >= clip.left &&
    bounds.right <= clip.right &&
    bounds.top >= clip.top &&
    bounds.bottom <= clip.bottom
}

internal fun reorderRtlIfNeeded(
  graphemes: List<GraphemeCluster>,
  rtl: Boolean,
): List<GraphemeCluster> {
  if (!rtl || graphemes.size <= 1) return graphemes
  val sb = StringBuilder()
  val offsets = IntArray(graphemes.size)
  for (i in graphemes.indices) {
    offsets[i] = sb.length
    sb.append(graphemes[i].text)
  }
  val bidi = Bidi(sb.toString(), Bidi.DIRECTION_RIGHT_TO_LEFT)
  if (bidi.isLeftToRight) return graphemes
  val runCount = bidi.runCount
  val levels = ByteArray(runCount) { bidi.getRunLevel(it).toByte() }
  val runIndices = Array(runCount) { it }
  Bidi.reorderVisually(levels, 0, runIndices, 0, runCount)
  val result = ArrayList<GraphemeCluster>(graphemes.size)
  for (runIdx in runIndices) {
    val from = lowerBound(offsets, bidi.getRunStart(runIdx))
    val to = lowerBound(offsets, bidi.getRunLimit(runIdx))
    if ((bidi.getRunLevel(runIdx) and 1) != 0) {
      for (i in to - 1 downTo from) result.add(graphemes[i])
    } else {
      for (i in from until to) result.add(graphemes[i])
    }
  }
  return result
}

internal fun buildCircleArcPathData(
  cx: Float,
  cy: Float,
  radius: Float,
  startAngleDeg: Float,
): FloatArray {
  val out = FloatArray(41)
  val startRad = startAngleDeg.toDouble() * (PI / 180.0)
  var prevX = (cx + radius * cos(startRad)).toFloat()
  var prevY = (cy + radius * sin(startRad)).toFloat()
  var idx = 0
  out[idx++] = Utils.asNan(PathData.MOVE)
  out[idx++] = prevX
  out[idx++] = prevY
  val step = PI * 0.5
  val k = radius.toDouble() * CIRCLE_KAPPA
  for (q in 0 until 4) {
    val a0 = startRad + q * step
    val a1 = a0 + step
    val c1x = (prevX - k * sin(a0)).toFloat()
    val c1y = (prevY + k * cos(a0)).toFloat()
    val endX = (cx + radius * cos(a1)).toFloat()
    val endY = (cy + radius * sin(a1)).toFloat()
    val c2x = (endX + k * sin(a1)).toFloat()
    val c2y = (endY - k * cos(a1)).toFloat()
    out[idx++] = Utils.asNan(PathData.CUBIC)
    out[idx++] = prevX
    out[idx++] = prevY
    out[idx++] = c1x
    out[idx++] = c1y
    out[idx++] = c2x
    out[idx++] = c2y
    out[idx++] = endX
    out[idx++] = endY
    prevX = endX
    prevY = endY
  }
  out[idx++] = Utils.asNan(PathData.CLOSE)
  out[idx] = Utils.asNan(PathData.DONE)
  return out
}

internal fun measureTextWithSkiko(
  text: String,
  paint: PaintState,
  fontBytes: ByteArray?,
  outBounds: FloatArray,
) {
  val safe = sanitizeUtf16(text)
  var measured = false
  withResolvedFont(paint, fontBytes) { font ->
    val width = font.measureTextWidth(safe).coerceAtLeast(0f)
    val fm = font.metrics
    outBounds[0] = 0f
    outBounds[1] = if (fm.ascent.isFinite()) fm.ascent else -paint.textSize
    outBounds[2] = width
    outBounds[3] = if (fm.descent.isFinite()) fm.descent else 0f
    measured = true
  }
  if (!measured) {
    outBounds.fill(0f, 0, 4)
  }
}

internal fun isInvisibleSolidDraw(paint: PaintState): Boolean {
  val isSrcOver =
    paint.blendMode == PaintBundle.BLEND_MODE_SRC_OVER ||
      paint.blendMode == PaintBundle.BLEND_MODE_NULL
  return isSrcOver &&
    paint.gradient == null &&
    paint.shaderId == 0 &&
    paint.textureShader == null &&
    paint.colorFilter == null &&
    HybridTextSupport.resolveEffectiveColor(paint) == null
}

internal fun computeStrokePad(paint: PaintState, forceStroke: Boolean = false): Float =
  if (!forceStroke && paint.style == PaintBundle.STYLE_FILL) {
    0f
  } else {
    max(1f, paint.strokeWidth) * max(1f, paint.strokeMiter) * 0.5f + 1f
  }

internal fun computeMeshBoundsCells(
  verts: FloatArray,
  matrix: Matrix2D,
  metrics: TerminalMetrics,
): CellRect {
  if (verts.size < 6 || verts.size % 2 != 0) return CellRect.EMPTY
  var minX = Float.POSITIVE_INFINITY
  var minY = Float.POSITIVE_INFINITY
  var maxX = Float.NEGATIVE_INFINITY
  var maxY = Float.NEGATIVE_INFINITY
  var i = 0
  while (i < verts.size) {
    val vx = verts[i]
    val vy = verts[i + 1]
    if (!allFinite(vx, vy)) return CellRect.EMPTY
    minX = min(minX, vx)
    maxX = max(maxX, vx)
    minY = min(minY, vy)
    maxY = max(maxY, vy)
    i += 2
  }
  return HybridTextSupport.mapLocalBoundsToCells(matrix, metrics, minX, minY, maxX, maxY, 1f)
}

internal data class TextRunRequest(
  val text: String,
  val x: Float,
  val y: Float,
  val rtl: Boolean,
)

internal fun paintNativeTextRunIfEligible(
  run: TextRunRequest,
  paint: PaintState,
  sizing: TextSizingChoice,
  matrix: Matrix2D,
  grid: CellGrid,
  compositor: HybridLayerCompositor,
): Boolean {
  val fg = HybridTextSupport.resolveEffectiveColor(paint) ?: return true
  val metrics = compositor.metrics
  val topY = run.y - metrics.cellPixelHeight * sizing.cellSpan
  val mappedX = matrix.mapX(run.x, topY)
  val mappedY = matrix.mapY(run.x, topY)
  if (!allFinite(mappedX, mappedY)) return true
  val graphemes = reorderRtlIfNeeded(UnicodeTextMeasurer.graphemes(run.text), run.rtl)
  val startCol = HybridTextSupport.pxToCell(mappedX, metrics.cellPixelWidth)
  val row = HybridTextSupport.pxToCell(mappedY, metrics.cellPixelHeight)
  val clip = grid.currentClip
  val target = computeScaledRowBounds(startCol, row, graphemes, sizing.cellSpan).intersect(clip)
  val canPaint =
    canPaintScaledRowCleanly(clip, startCol, row, graphemes, sizing.cellSpan) &&
      !compositor.overlapsForeground(target)
  if (!canPaint) return false
  val style =
    ScaledTextStyle(
      fg,
      HybridTextSupport.resolveTextAttrs(paint),
      sizing.textScale,
      sizing.cellSpan,
    )
  val occupied = HybridTextSupport.paintScaledGraphemeRow(grid, startCol, row, graphemes, style)
  if (!occupied.isEmpty) compositor.markTextCells(occupied)
  return true
}

internal fun drawComplexTextLinesOnSkiko(
  backend: SkikoCanvasBackend,
  layout: KittyTextLayout,
  metrics: TerminalMetrics,
  paint: PaintState,
  fontBytes: ByteArray?,
) {
  val term = layout.terminalLayout
  val cellW = metrics.cellPixelWidth * layout.cellSpan
  val descent = metrics.cellPixelHeight * 0.2f * layout.cellSpan
  for (lineIndex in term.lines.indices) {
    val line = term.lines[lineIndex]
    if (line.graphemes.isEmpty()) continue
    val baselineY = (lineIndex + 1) * term.lineHeightPx - descent
    backend.drawText(line.text, line.xOffsetCells * cellW, baselineY, paint, fontBytes)
  }
}

internal fun paintNativeComplexTextIfEligible(
  layout: KittyTextLayout,
  paint: PaintState,
  matrix: Matrix2D,
  grid: CellGrid,
  compositor: HybridLayerCompositor,
): Boolean {
  val fg = HybridTextSupport.resolveEffectiveColor(paint) ?: return true
  val metrics = compositor.metrics
  val term = layout.terminalLayout
  val clip = grid.currentClip
  val cellW = metrics.cellPixelWidth * layout.cellSpan
  val lineStarts = ArrayList<Pair<Int, Int>>(term.lines.size)
  var allNative = true
  for (lineIndex in term.lines.indices) {
    val line = term.lines[lineIndex]
    val mappedX = matrix.mapX(line.xOffsetCells * cellW, lineIndex * term.lineHeightPx)
    val mappedY = matrix.mapY(line.xOffsetCells * cellW, lineIndex * term.lineHeightPx)
    if (!allFinite(mappedX, mappedY)) return true
    val col = HybridTextSupport.pxToCell(mappedX, metrics.cellPixelWidth)
    val row = HybridTextSupport.pxToCell(mappedY, metrics.cellPixelHeight)
    val rowBounds =
      computeScaledRowBounds(col, row, line.graphemes, layout.cellSpan).intersect(clip)
    if (
      !canPaintScaledRowCleanly(clip, col, row, line.graphemes, layout.cellSpan) ||
        compositor.overlapsForeground(rowBounds)
    ) {
      allNative = false
      break
    }
    lineStarts.add(col to row)
  }
  if (!allNative) return false
  val style =
    ScaledTextStyle(
      fg = fg,
      attrs = HybridTextSupport.resolveTextAttrs(paint, term.useUnderline, term.strikethrough),
      textScale = layout.textScale,
      cellSpan = layout.cellSpan,
    )
  for (lineIndex in term.lines.indices) {
    val line = term.lines[lineIndex]
    if (line.graphemes.isEmpty()) continue
    val (col, row) = lineStarts[lineIndex]
    val occupied = HybridTextSupport.paintScaledGraphemeRow(grid, col, row, line.graphemes, style)
    if (!occupied.isEmpty) compositor.markTextCells(occupied)
  }
  return true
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
