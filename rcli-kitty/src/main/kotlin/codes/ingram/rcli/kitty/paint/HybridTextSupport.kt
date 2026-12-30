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
import codes.ingram.rcli.kitty.raster.FloatRect
import codes.ingram.rcli.kitty.raster.MAX_DIRTY_PAD
import codes.ingram.rcli.kitty.raster.SkikoCanvasBackend
import codes.ingram.rcli.kitty.raster.allFinite
import codes.ingram.rcli.kitty.raster.drawText
import codes.ingram.rcli.kitty.raster.effectiveDeviceScale
import codes.ingram.rcli.kitty.raster.pathEffectPad
import codes.ingram.rcli.kitty.raster.sanitizeUtf16
import codes.ingram.rcli.kitty.raster.toMatrix33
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
import org.jetbrains.skia.Font
import org.jetbrains.skia.Path

/**
 * Computed text layout carrying OSC 66 scaling metadata and proportional Skiko layout scale
 * alongside the underlying [TerminalTextLayout].
 */
internal class KittyTextLayout(
  val terminalLayout: TerminalTextLayout,
  val textScale: TextScale,
  val cellSpan: Int,
  val forceSkiko: Boolean = false,
  val layoutScale: Float = cellSpan.toFloat(),
) : RcPlatformServices.ComputedTextLayout by terminalLayout

/** Resolved OSC 66 cell sizing and Skiko fallback routing decision for a font size. */
internal data class TextSizingChoice(
  val textScale: TextScale,
  val cellSpan: Int,
  val forceSkiko: Boolean,
  val layoutScale: Float = cellSpan.toFloat(),
)

/** Resolved foreground color, terminal attributes, and OSC 66 cell scaling for native text. */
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

  private const val BOLD_WEIGHT_THRESHOLD: Int = 600
  private const val ALPHA_SHIFT: Int = 24
  private const val ALPHA_MASK: Int = 0xFF
  private const val RGB_MASK: Int = 0x00FFFFFF
  private val NATIVE_TEXT_BLEND_MODES =
    intArrayOf(PaintBundle.BLEND_MODE_SRC_OVER, PaintBundle.BLEND_MODE_NULL)
  private const val SINGULAR_DET_EPSILON: Double = 1e-6
  private const val CELL_SNAP_EPSILON: Double = 1e-5
  private const val MAX_CELL_SNAP_EPSILON: Double = 1e-2

  /**
   * Resolves OSC 66 quantization for [textSize] relative to [metrics]. Sizes exceeding
   * [MAX_NATIVE_TEXT_SCALE] set `forceSkiko = true` and preserve the unclamped proportional
   * `layoutScale` (`textSize / cellPixelHeight`) so Skiko layout metrics and bounds stay accurate.
   */
  fun resolveTextSizing(
    textSize: Float,
    metrics: TerminalMetrics,
    variableTextSizing: Boolean,
    allowFractional: Boolean,
  ): TextSizingChoice {
    if (!variableTextSizing || !textSize.isFinite() || textSize <= 0f) {
      return TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    }
    val rawDouble = textSize.toDouble() / metrics.cellPixelHeight.toDouble()
    if (!rawDouble.isFinite() || rawDouble <= 0.0) {
      return TextSizingChoice(TextScale.NORMAL, cellSpan = 1, forceSkiko = false)
    }
    if (rawDouble > MAX_NATIVE_TEXT_SCALE.toDouble()) {
      return TextSizingChoice(
        textScale = TextScale.NORMAL,
        cellSpan = 1,
        forceSkiko = true,
        layoutScale = rawDouble.coerceAtMost(Float.MAX_VALUE.toDouble()).toFloat(),
      )
    }
    val raw = rawDouble.coerceAtLeast(Float.MIN_VALUE.toDouble()).toFloat()
    val spec = KittyTextSizingEncoder.quantize(TextScale(raw), allowFractional = allowFractional)
    return TextSizingChoice(
      textScale = TextScale(spec.effectiveScale),
      cellSpan = spec.scale,
      forceSkiko = false,
      layoutScale = spec.scale.toFloat(),
    )
  }

  /**
   * Scales [metrics]'s cell pixel dimensions by [scale] while keeping viewport pixel extents finite
   * for `TerminalMetrics` invariants.
   */
  fun scaledMetrics(metrics: TerminalMetrics, scale: Float): TerminalMetrics {
    if (!scale.isFinite() || scale <= 0f || scale == 1f) return metrics
    val maxWScale = Float.MAX_VALUE / (metrics.columns.toDouble() * metrics.cellPixelWidth)
    val maxHScale = Float.MAX_VALUE / (metrics.rows.toDouble() * metrics.cellPixelHeight)
    val safeScale = min(scale.toDouble(), min(maxWScale, maxHScale) * 0.5).toFloat()
    if (!safeScale.isFinite() || safeScale <= 0f || safeScale == 1f) return metrics
    val scaledW = metrics.cellPixelWidth * safeScale
    val scaledH = metrics.cellPixelHeight * safeScale
    if (
      !allFinite(scaledW, scaledH, metrics.columns * scaledW, metrics.rows * scaledH) ||
        scaledW <= 0f ||
        scaledH <= 0f
    ) {
      return metrics
    }
    return TerminalMetrics(
      columns = metrics.columns,
      rows = metrics.rows,
      cellPixelWidth = scaledW,
      cellPixelHeight = scaledH,
      density = metrics.density,
    )
  }

  /** Returns `true` when text can be emitted natively to terminal cells without Skiko fallback. */
  fun canUseNativeText(
    matrix: Matrix2D,
    paint: PaintState,
    hasNonRectClip: Boolean,
    insideGraphicsLayer: Boolean,
    hasCustomFont: Boolean,
  ): Boolean {
    val alpha = ((resolveEffectiveColor(paint)?.argb ?: 0) ushr ALPHA_SHIFT) and ALPHA_MASK
    return matrix.isAxisAlignedTranslation &&
      !hasNonRectClip &&
      !insideGraphicsLayer &&
      !hasCustomFont &&
      paint.gradient == null &&
      paint.shaderId == 0 &&
      paint.textureShader == null &&
      paint.pathEffect == null &&
      paint.colorFilter == null &&
      paint.style == PaintBundle.STYLE_FILL &&
      paint.blendMode in NATIVE_TEXT_BLEND_MODES &&
      alpha !in 1 until ALPHA_MASK
  }

  /** Combines paint color alpha and `paint.alpha`, returning `null` when fully transparent. */
  fun resolveEffectiveColor(paint: PaintState): TerminalColor.Rgb? {
    val baseArgb = paint.color
    val baseAlpha = (baseArgb ushr ALPHA_SHIFT) and ALPHA_MASK
    val effectiveAlpha = (baseAlpha * paint.alpha).roundToInt().coerceIn(0, ALPHA_MASK)
    if (effectiveAlpha == 0) return null
    return TerminalColor.Rgb((effectiveAlpha shl ALPHA_SHIFT) or (baseArgb and RGB_MASK))
  }

  /** Maps [paint] typeface weight/italic and text decoration flags to [CellAttrs]. */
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

  /** Returns `true` if [matrix] is degenerate or non-finite. */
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

  /** Snaps a pixel coordinate to a terminal cell index with small floating-point tolerance. */
  fun pxToCell(pixel: Float, cellSize: Float): Int {
    if (pixel.isNaN()) return 0
    val scaled = pixel.toDouble() / cellSize.toDouble()
    val eps = min(CELL_SNAP_EPSILON * max(1.0, abs(scaled)), MAX_CELL_SNAP_EPSILON)
    return floor(scaled + eps).coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
  }

  /** Maps a local padded rectangle through [matrix] into clamped terminal cell bounds. */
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

  /** Paints a single row of [graphemes] onto [grid] using OSC 66 [style] within `currentClip`. */
  fun paintScaledGraphemeRow(
    grid: CellGrid,
    startCol: Int,
    row: Int,
    graphemes: List<GraphemeCluster>,
    style: ScaledTextStyle,
  ): CellRect {
    val clip = grid.currentClip
    if (style.cellSpan <= 0 || clip.isEmpty) return CellRect.EMPTY
    if (row < clip.top || row.toLong() + style.cellSpan.toLong() > clip.bottom.toLong()) {
      return CellRect.EMPTY
    }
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
private const val STROKE_CAP_SQUARE: Int = 2
private const val SQRT_2: Float = 1.4142136f

private data class SkikoLineMetrics(
  val cellWidthPx: Float,
  val lineHeightPx: Float,
  val baselineOffsetPx: Float,
  val ascentExtentPx: Float,
  val descentExtentPx: Float,
)

private fun positiveFiniteOr(value: Float, fallback: Float): Float =
  if (value.isFinite() && value > 0f) value else fallback

private fun resolveEffectiveSkikoScale(
  rawLayoutScale: Float,
  fontSize: Float,
  metrics: TerminalMetrics,
  widthSpanCols: Double,
): Float {
  val maxSurfaceScale =
    positiveFiniteOr(
      SkikoCanvasBackend.MAX_SURFACE_DIMENSION.toFloat() / metrics.cellPixelHeight,
      Float.MAX_VALUE,
    )
  val fontScale = positiveFiniteOr(fontSize / metrics.cellPixelHeight, 1f)
  val maxFiniteWidthScale =
    positiveFiniteOr(
      (Float.MAX_VALUE.toDouble() * 0.25 / (widthSpanCols * metrics.cellPixelWidth.toDouble()))
        .toFloat(),
      1f,
    )
  val clampedLayoutScale = rawLayoutScale.coerceAtMost(maxSurfaceScale)
  return max(clampedLayoutScale, fontScale).coerceAtMost(maxFiniteWidthScale)
}

private fun resolveScaledLineHeight(
  termLineHeightPx: Float,
  rawLayoutScale: Float,
  effectiveScale: Float,
  minLineHeight: Float,
): Float {
  val scaledTerm =
    if (!termLineHeightPx.isFinite()) {
      0f
    } else if (rawLayoutScale > effectiveScale) {
      val ratio = effectiveScale.toDouble() / rawLayoutScale.toDouble()
      positiveFiniteOr((termLineHeightPx.toDouble() * ratio).toFloat(), 0f)
    } else {
      termLineHeightPx
    }
  return max(scaledTerm, minLineHeight)
}

private fun resolveSkikoLineMetrics(
  layout: KittyTextLayout,
  metrics: TerminalMetrics,
  font: Font,
): SkikoLineMetrics {
  val term = layout.terminalLayout
  val fontSize = font.size
  val rawLayoutScale =
    if (layout.layoutScale.isFinite()) layout.layoutScale.coerceAtLeast(1f) else 1f
  val maxLineCols =
    term.lines.maxOfOrNull { line ->
      max(line.cellWidth.toLong(), line.xOffsetCells.toLong() + line.cellWidth.toLong())
    } ?: 1L
  val widthSpanCols = max(1L, max(metrics.columns.toLong(), maxLineCols)).toDouble()
  val effectiveScale = resolveEffectiveSkikoScale(rawLayoutScale, fontSize, metrics, widthSpanCols)
  val cellW = positiveFiniteOr(metrics.cellPixelWidth * effectiveScale, metrics.cellPixelWidth)
  val fm = font.metrics
  val ascent = positiveFiniteOr(-fm.ascent, fontSize * 0.8f)
  val descent = positiveFiniteOr(fm.descent, fontSize * 0.2f)
  val ascentExtent = max(ascent, positiveFiniteOr(-fm.top, 0f))
  val descentExtent = max(descent, positiveFiniteOr(fm.bottom, 0f))
  val lineHeight =
    resolveScaledLineHeight(
      term.lineHeightPx,
      rawLayoutScale,
      effectiveScale,
      max(fontSize, ascent + descent),
    )
  val leading = (lineHeight - (ascent + descent)).coerceAtLeast(0f)
  return SkikoLineMetrics(
    cellWidthPx = cellW,
    lineHeightPx = lineHeight,
    baselineOffsetPx = leading * 0.5f + ascent,
    ascentExtentPx = ascentExtent,
    descentExtentPx = descentExtent,
  )
}

internal fun computeScaledRowBounds(
  startCol: Int,
  row: Int,
  graphemes: List<GraphemeCluster>,
  cellSpan: Int,
): CellRect {
  if (cellSpan <= 0) return CellRect.EMPTY
  var totalCols = 0L
  for (cluster in graphemes) totalCols += cluster.displayWidth.toLong() * cellSpan.toLong()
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
    val endX = (cx + radius * cos(a1)).toFloat()
    val endY = (cy + radius * sin(a1)).toFloat()
    out[idx++] = Utils.asNan(PathData.CUBIC)
    out[idx++] = prevX
    out[idx++] = prevY
    out[idx++] = (prevX - k * sin(a0)).toFloat()
    out[idx++] = (prevY + k * cos(a0)).toFloat()
    out[idx++] = (endX + k * sin(a1)).toFloat()
    out[idx++] = (endY - k * cos(a1)).toFloat()
    out[idx++] = endX
    out[idx++] = endY
    prevX = endX
    prevY = endY
  }
  out[idx++] = Utils.asNan(PathData.CLOSE)
  out[idx] = Utils.asNan(PathData.DONE)
  return out
}

internal class TextBoundsInput(
  val text: String,
  val paint: PaintState,
  val fontBytes: ByteArray?,
)

internal data class NativeTextBoundsMeasurement(
  val textId: Int,
  val text: String,
  val textSize: Float,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

internal data class FallbackTextOrigin(val x: Float, val y: Float)

internal fun measureHybridTextBounds(
  input: TextBoundsInput,
  sizing: TextSizingChoice,
  nativeEligible: Boolean,
  metrics: TerminalMetrics,
  clip: CellRect,
  bounds: FloatArray,
): Boolean {
  val exceedsClip =
    !clip.isEmpty &&
      sizing.cellSpan > 1 &&
      run {
        val displayWidth = UnicodeTextMeasurer.displayWidth(input.text)
        displayWidth > 0 &&
          (displayWidth.toLong() * sizing.cellSpan.toLong() > clip.width.toLong() ||
            sizing.cellSpan > clip.height)
      }
  if (sizing.forceSkiko || !nativeEligible || exceedsClip) {
    measureTextWithSkiko(input.text, input.paint, input.fontBytes, bounds)
    return false
  }
  UnicodeTextMeasurer.measureBounds(
    text = input.text,
    start = 0,
    end = input.text.length,
    metrics = HybridTextSupport.scaledMetrics(metrics, sizing.layoutScale),
    outBounds = bounds,
  )
  return true
}

/**
 * Adjusts `([x], [y])` when `DrawTextAnchored` measured native terminal cell bounds in
 * `getTextBounds` and the immediately following `drawTextRun` fell back to Skiko (due to clip-edge
 * or foreground-plane overlap), aligning Skiko's horizontal and vertical midpoints with the native
 * cell box midpoints.
 */
internal fun adjustFallbackOrigin(
  x: Float,
  y: Float,
  textId: Int,
  text: String,
  paint: PaintState,
  fontBytes: ByteArray?,
  lastNativeMeasurement: NativeTextBoundsMeasurement?,
): FallbackTextOrigin {
  val prev = lastNativeMeasurement ?: return FallbackTextOrigin(x, y)
  if (prev.textId != textId || prev.text != text || prev.textSize != paint.textSize) {
    return FallbackTextOrigin(x, y)
  }
  val skikoBounds = FloatArray(4)
  measureTextWithSkiko(text, paint, fontBytes, skikoBounds)
  val adjustedX = alignAxisMidpoint(x, prev.left, prev.right, skikoBounds[0], skikoBounds[2])
  val adjustedY = alignAxisMidpoint(y, prev.top, prev.bottom, skikoBounds[1], skikoBounds[3])
  return FallbackTextOrigin(adjustedX, adjustedY)
}

private fun alignAxisMidpoint(
  coord: Float,
  nativeMin: Float,
  nativeMax: Float,
  skikoMin: Float,
  skikoMax: Float,
): Float {
  if (
    nativeMax <= nativeMin ||
      skikoMax <= skikoMin ||
      !allFinite(nativeMin, nativeMax, skikoMin, skikoMax)
  ) {
    return coord
  }
  val adjusted = coord + ((nativeMin + nativeMax) - (skikoMin + skikoMax)) * 0.5f
  return if (adjusted.isFinite()) adjusted else coord
}

internal fun KittyHybridPaintContext.executeGetTextBounds(
  textId: Int,
  start: Int,
  end: Int,
  flags: Int,
  bounds: FloatArray,
) {
  lastNativeTextBounds = null
  if (bounds.size < 4) return
  val sliced = getText(textId)?.let { UnicodeTextMeasurer.sliceText(it, start, end) }.orEmpty()
  val paint = paintStack.current
  val fontBytes = resolveFontBytes(paint)
  val sizing = resolveSizing(paint)
  if (sliced.isEmpty()) {
    fillEmptyTextBounds(bounds, flags, metrics, sizing)
    return
  }
  val usedNative =
    measureHybridTextBounds(
      TextBoundsInput(sliced, paint, fontBytes),
      sizing,
      canUseNative(paint, fontBytes),
      metrics,
      surface.grid.currentClip,
      bounds,
    )
  if (usedNative) {
    lastNativeTextBounds =
      NativeTextBoundsMeasurement(
        textId = textId,
        text = sliced,
        textSize = paint.textSize,
        left = bounds[0],
        top = bounds[1],
        right = bounds[2],
        bottom = bounds[3],
      )
  }
}

internal fun KittyHybridPaintContext.executeDrawTextRun(
  textID: Int,
  start: Int,
  end: Int,
  x: Float,
  y: Float,
  rtl: Boolean,
) {
  compositor.checkNotClosed()
  val priorNativeBounds = lastNativeTextBounds
  lastNativeTextBounds = null
  if (!allFinite(x, y) || HybridTextSupport.isSingular(currentMatrix)) return
  val sliced = getText(textID)?.let { UnicodeTextMeasurer.sliceText(it, start, end) } ?: return
  if (sliced.isEmpty()) return
  val paint = paintStack.current
  val fontBytes = resolveFontBytes(paint)
  val sizing = resolveSizing(paint)
  val run = TextRunRequest(sliced, x, y, rtl)
  val nativeEligible = !sizing.forceSkiko && canUseNative(paint, fontBytes)
  if (
    nativeEligible &&
      paintNativeTextRunIfEligible(run, paint, sizing, currentMatrix, surface.grid, compositor)
  ) {
    return
  }
  val origin =
    if (nativeEligible) {
      adjustFallbackOrigin(x, y, textID, sliced, paint, fontBytes, priorNativeBounds)
    } else {
      FallbackTextOrigin(x, y)
    }
  val tb = computeTextRunFallbackBounds(sliced, origin.x, origin.y, paint, fontBytes, metrics)
  drawVector(mapDrawBounds(tb.left, tb.top, tb.right, tb.bottom, strokePad(paint)), paint) {
    it.drawText(sliced, origin.x, origin.y, paint, fontBytes)
  }
}

internal fun measureTextWithSkiko(
  text: String,
  paint: PaintState,
  fontBytes: ByteArray?,
  outBounds: FloatArray,
) {
  if (outBounds.size < 4) return
  if (text.isEmpty()) {
    outBounds.fill(0f, 0, 4)
    return
  }
  val safe = sanitizeUtf16(text)
  var measured = false
  withResolvedFont(paint, fontBytes) { font ->
    val width = font.measureTextWidth(safe).coerceAtLeast(0f)
    val ink = font.measureText(safe)
    val fm = font.metrics
    val ascent = if (fm.ascent.isFinite()) fm.ascent else -font.size
    val descent = if (fm.descent.isFinite()) fm.descent else 0f
    outBounds[0] = if (ink.left.isFinite()) min(0f, ink.left) else 0f
    outBounds[1] = min(ascent, if (ink.top.isFinite()) ink.top else 0f)
    outBounds[2] = max(width, if (ink.right.isFinite()) ink.right else 0f)
    outBounds[3] = max(descent, if (ink.bottom.isFinite()) ink.bottom else 0f)
    measured = true
  }
  if (!measured) outBounds.fill(0f, 0, 4)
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

/**
 * Computes conservative local-space padding for [paint], covering stroke miter/square-cap
 * extensions (`SQRT_2` for square caps) and `pathEffectPad` (which Skia applies even on fills).
 */
internal fun computeStrokePad(
  paint: PaintState,
  forceStroke: Boolean = false,
  pathResolver: (Int) -> Path? = { null },
  matrix: Matrix2D = Matrix2D.IDENTITY,
): Float {
  val stroke =
    if (!forceStroke && paint.style == PaintBundle.STYLE_FILL) {
      0.0
    } else {
      val strokeW = if (paint.strokeWidth.isFinite()) max(1f, paint.strokeWidth) else 1f
      val miter = if (paint.strokeMiter.isFinite()) max(1f, paint.strokeMiter) else 1f
      val capFactor = if (paint.strokeCap == STROKE_CAP_SQUARE) SQRT_2 else 1f
      strokeW.toDouble() * max(miter, capFactor).toDouble() * 0.5 + 1.0
    }
  val effect =
    pathEffectPad(paint.pathEffect, pathResolver, effectiveDeviceScale(matrix.toMatrix33()))
      .toDouble()
  return (stroke + effect).coerceAtMost(MAX_DIRTY_PAD).toFloat()
}

private const val BORDER_STROKE_TOLERANCE_PX: Float = 2f

/**
 * Computes conservative local-space padding for z-plane selection on stroked shapes. Thin
 * device-space strokes (`<= 2px`, e.g. container borders sitting on a cell boundary) do not expand
 * into adjacent sibling text rows, while thicker strokes (including miter/cap extensions), scaled
 * strokes, and path effects still trigger foreground promotion when they intrude into neighboring
 * text cells.
 */
internal fun computePlaneStrokePad(
  paint: PaintState,
  pathResolver: (Int) -> Path? = { null },
  matrix: Matrix2D = Matrix2D.IDENTITY,
): Float {
  val maxAxisScale =
    max(
      kotlin.math.hypot(matrix.m00.toDouble(), matrix.m10.toDouble()),
      kotlin.math.hypot(matrix.m01.toDouble(), matrix.m11.toDouble()),
    )
  val stroke =
    if (paint.style == PaintBundle.STYLE_FILL) {
      0.0
    } else {
      val strokeW = if (paint.strokeWidth.isFinite()) max(0f, paint.strokeWidth) else 0f
      val deviceStrokeW = strokeW.toDouble() * maxAxisScale
      if (deviceStrokeW <= BORDER_STROKE_TOLERANCE_PX.toDouble()) {
        0.0
      } else {
        val miter = if (paint.strokeMiter.isFinite()) max(1f, paint.strokeMiter) else 1f
        val capFactor = if (paint.strokeCap == STROKE_CAP_SQUARE) SQRT_2 else 1f
        val halfExtent = strokeW.toDouble() * max(miter, capFactor).toDouble() * 0.5
        val toleranceLocal =
          if (maxAxisScale > 0.0) (BORDER_STROKE_TOLERANCE_PX * 0.5) / maxAxisScale else 0.0
        max(0.0, halfExtent - toleranceLocal)
      }
    }
  val effect =
    pathEffectPad(paint.pathEffect, pathResolver, effectiveDeviceScale(matrix.toMatrix33()))
      .toDouble()
  return (stroke + effect).coerceAtMost(MAX_DIRTY_PAD).toFloat()
}

@Suppress("LongParameterList") // Internal shape-bounds helper grouping geometry and paint state.
internal fun mapShapeCullAndPlaneBounds(
  matrix: Matrix2D,
  metrics: TerminalMetrics,
  l: Float,
  t: Float,
  r: Float,
  b: Float,
  paint: PaintState,
  pathResolver: (Int) -> Path?,
): Pair<CellRect, CellRect> {
  val cull =
    HybridTextSupport.mapLocalBoundsToCells(
      matrix,
      metrics,
      l,
      t,
      r,
      b,
      computeStrokePad(paint, false, pathResolver, matrix),
    )
  val plane =
    HybridTextSupport.mapLocalBoundsToCells(
      matrix,
      metrics,
      l,
      t,
      r,
      b,
      computePlaneStrokePad(paint, pathResolver, matrix),
    )
  return cull to if (plane.isEmpty) cull else plane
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
  if (
    sizing.forceSkiko ||
      !HybridTextSupport.canUseNativeText(
        matrix = matrix,
        paint = paint,
        hasNonRectClip = compositor.hasNonRectClip,
        insideGraphicsLayer = compositor.isInsideGraphicsLayer,
        hasCustomFont = false,
      )
  ) {
    return false
  }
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

/**
 * Computes conservative local-space draw bounds for [layout] when rendered via
 * [drawComplexTextLinesOnSkiko], using actual Skiko font metrics and proportional scaling.
 */
internal fun computeComplexTextDrawBounds(
  layout: KittyTextLayout,
  metrics: TerminalMetrics,
  paint: PaintState,
  fontBytes: ByteArray?,
): FloatRect {
  val term = layout.terminalLayout
  if (term.lines.isEmpty()) return FloatRect(0f, 0f, 0f, 0f)
  var result = FloatRect(0f, 0f, 0f, 0f)
  withResolvedFont(paint, fontBytes) { font ->
    val lm = resolveSkikoLineMetrics(layout, metrics, font)
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    for (lineIndex in term.lines.indices) {
      val line = term.lines[lineIndex]
      if (line.graphemes.isEmpty()) continue
      val x = line.xOffsetCells * lm.cellWidthPx
      val baselineY = lineIndex * lm.lineHeightPx + lm.baselineOffsetPx
      val safe = sanitizeUtf16(line.text)
      val measuredW = font.measureTextWidth(safe).coerceAtLeast(0f)
      val lineW = max(measuredW, line.cellWidth * lm.cellWidthPx)
      val ink = font.measureText(safe)
      val lineLeft = x + if (ink.left.isFinite()) min(0f, ink.left) else 0f
      val lineRight = x + max(lineW, if (ink.right.isFinite()) ink.right else 0f)
      val lineTop =
        baselineY + min(-max(lm.ascentExtentPx, font.size), if (ink.top.isFinite()) ink.top else 0f)
      val lineBottom =
        baselineY + max(lm.descentExtentPx, if (ink.bottom.isFinite()) ink.bottom else 0f)
      minX = min(minX, lineLeft)
      maxX = max(maxX, lineRight)
      minY = min(minY, lineTop)
      maxY = max(maxY, lineBottom)
    }
    if (allFinite(minX, minY, maxX, maxY)) {
      val termW = if (term.getWidth().isFinite()) term.getWidth() else 0f
      val termH = if (term.getHeight().isFinite()) term.getHeight() else 0f
      result =
        FloatRect(
          left = min(0f, minX),
          top = min(0f, minY),
          right = max(termW, maxX),
          bottom = max(termH, maxY),
        )
    }
  }
  return result
}

internal fun drawComplexTextLinesOnSkiko(
  backend: SkikoCanvasBackend,
  layout: KittyTextLayout,
  metrics: TerminalMetrics,
  paint: PaintState,
  fontBytes: ByteArray?,
) {
  val term = layout.terminalLayout
  if (term.lines.isEmpty()) return
  withResolvedFont(paint, fontBytes) { font ->
    val lm = resolveSkikoLineMetrics(layout, metrics, font)
    for (lineIndex in term.lines.indices) {
      val line = term.lines[lineIndex]
      if (line.graphemes.isEmpty()) continue
      val x = line.xOffsetCells * lm.cellWidthPx
      val baselineY = lineIndex * lm.lineHeightPx + lm.baselineOffsetPx
      backend.drawText(line.text, x, baselineY, paint, fontBytes)
    }
  }
}

internal fun paintNativeComplexTextIfEligible(
  layout: KittyTextLayout,
  paint: PaintState,
  matrix: Matrix2D,
  grid: CellGrid,
  compositor: HybridLayerCompositor,
): Boolean {
  if (
    layout.forceSkiko ||
      !HybridTextSupport.canUseNativeText(
        matrix = matrix,
        paint = paint,
        hasNonRectClip = compositor.hasNonRectClip,
        insideGraphicsLayer = compositor.isInsideGraphicsLayer,
        hasCustomFont = false,
      )
  ) {
    return false
  }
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
