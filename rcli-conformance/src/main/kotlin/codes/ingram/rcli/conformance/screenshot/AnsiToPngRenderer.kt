package codes.ingram.rcli.conformance.screenshot

import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.UnderlineStyle
import kotlin.math.ceil
import kotlin.math.min
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface

/**
 * Deterministic Skiko-based renderer that turns a [TerminalFrame] (cell grid + z-ordered RGBA
 * graphics layers) into PNG bytes using bundled monospace fonts and geometric box/block elements.
 *
 * Designed for headless visual verification and PR screenshots with reproducible pixels across
 * OSes.
 */
object AnsiToPngRenderer {
  private const val REGULAR_FONT_PATH = "fonts/DejaVuSansMono.ttf"
  private const val BOLD_FONT_PATH = "fonts/DejaVuSansMono-Bold.ttf"
  private const val DEFAULT_CELL_WIDTH_PX = 10
  private const val DEFAULT_CELL_HEIGHT_PX = 20
  private const val MAX_IMAGE_DIMENSION_PX = 16_384
  internal const val DARK_BG_ARGB = 0xFF181A1F.toInt()
  private const val DARK_FG_ARGB = 0xFFE6EDF3.toInt()
  internal const val LIGHT_BG_ARGB = 0xFFFAFAFA.toInt()
  private const val LIGHT_FG_ARGB = 0xFF1F2328.toInt()
  private const val DIM_ALPHA_FACTOR = 0.55f

  private val regularTypeface: Typeface by lazy { loadBundledTypeface(REGULAR_FONT_PATH) }
  private val boldTypeface: Typeface by lazy { loadBundledTypeface(BOLD_FONT_PATH) }

  /** Renders [frame] to PNG bytes using bundled monospace fonts and z-ordered graphics layers. */
  fun renderToPng(
    frame: TerminalFrame,
    theme: TerminalTheme = TerminalTheme.DARK,
    cellWidthPx: Int = DEFAULT_CELL_WIDTH_PX,
    cellHeightPx: Int = DEFAULT_CELL_HEIGHT_PX,
  ): ByteArray {
    require(cellWidthPx > 0) { "cellWidthPx must be > 0, was $cellWidthPx" }
    require(cellHeightPx > 0) { "cellHeightPx must be > 0, was $cellHeightPx" }
    val grid = frame.grid
    require(grid.columns > 0 && grid.rows > 0) {
      "Cannot render empty grid ${grid.columns}x${grid.rows}"
    }
    val widthPx = grid.columns.toLong() * cellWidthPx.toLong()
    val heightPx = grid.rows.toLong() * cellHeightPx.toLong()
    require(widthPx <= MAX_IMAGE_DIMENSION_PX && heightPx <= MAX_IMAGE_DIMENSION_PX) {
      "Rendered image ${widthPx}x$heightPx exceeds maximum ${MAX_IMAGE_DIMENSION_PX}px"
    }

    val cellSize = CellSizePx(cellWidthPx, cellHeightPx)
    val palette = ThemePalette.forTheme(theme)
    val behindTextLayers = frame.graphicsLayers.filter { it.zIndex < 0 }
    val aboveTextLayers = frame.graphicsLayers.filter { it.zIndex >= 0 }

    return Surface.makeRasterN32Premul(widthPx.toInt(), heightPx.toInt()).use { surface ->
      val canvas = surface.canvas
      canvas.clear(palette.defaultBg)

      drawCellBackgrounds(canvas, grid, palette, cellSize)
      drawGraphicsLayers(canvas, behindTextLayers, cellSize)
      drawCellText(canvas, grid, palette, cellSize, widthPx.toFloat())
      drawGraphicsLayers(canvas, aboveTextLayers, cellSize)

      surface.makeImageSnapshot().use { image ->
        val encoded =
          checkNotNull(image.encodeToData(EncodedImageFormat.PNG)) {
            "Failed to encode TerminalFrame snapshot to PNG"
          }
        encoded.use { it.bytes }
      }
    }
  }

  /** Convenience overload rendering a standalone [CellGridSnapshot] with no graphics layers. */
  fun renderToPng(
    grid: CellGridSnapshot,
    theme: TerminalTheme = TerminalTheme.DARK,
    cellWidthPx: Int = DEFAULT_CELL_WIDTH_PX,
    cellHeightPx: Int = DEFAULT_CELL_HEIGHT_PX,
  ): ByteArray = renderToPng(TerminalFrame(grid), theme, cellWidthPx, cellHeightPx)

  private fun drawCellBackgrounds(
    canvas: Canvas,
    grid: CellGridSnapshot,
    palette: ThemePalette,
    cellSize: CellSizePx,
  ) {
    Paint().use { paint ->
      paint.mode = PaintMode.FILL
      for (row in 0 until grid.rows) {
        drawRowBackgrounds(canvas, grid, row, palette, cellSize, paint)
      }
    }
  }

  private fun drawRowBackgrounds(
    canvas: Canvas,
    grid: CellGridSnapshot,
    row: Int,
    palette: ThemePalette,
    cellSize: CellSizePx,
    paint: Paint,
  ) {
    val top = (row * cellSize.height).toFloat()
    val bottom = top + cellSize.height
    for (col in 0 until grid.columns) {
      val cell = grid[col, row]
      // Skip continuation cells: the leader spans all displayWidth columns with its resolved bg
      // (ensuring reversed wide characters color both columns identically).
      if (cell.isContinuation) continue
      val bg = palette.resolveBg(cell)
      if (bg != palette.defaultBg) {
        paint.color = bg
        val left = (col * cellSize.width).toFloat()
        val width = (cell.displayWidth * cellSize.width).toFloat()
        canvas.drawRect(Rect.makeLTRB(left, top, left + width, bottom), paint)
      }
    }
  }

  private fun drawCellText(
    canvas: Canvas,
    grid: CellGridSnapshot,
    palette: ThemePalette,
    cellSize: CellSizePx,
    surfaceWidthPx: Float,
  ) {
    Paint().use { paint ->
      paint.isAntiAlias = true
      Font(regularTypeface, cellSize.baseFontSize).use { regularFont ->
        Font(boldTypeface, cellSize.baseFontSize).use { boldFont ->
          val ctx =
            TextRenderContext(
              canvas,
              palette,
              cellSize,
              surfaceWidthPx,
              regularFont,
              boldFont,
              paint,
            )
          drawAllTextRows(ctx, grid)
        }
      }
    }
  }

  private fun drawAllTextRows(ctx: TextRenderContext, grid: CellGridSnapshot) {
    for (row in 0 until grid.rows) {
      for (col in 0 until grid.columns) {
        val cell = grid[col, row]
        if (!cell.isContinuation) {
          drawSingleCellGlyph(ctx, cell, col, row)
        }
      }
    }
  }

  private fun drawSingleCellGlyph(ctx: TextRenderContext, cell: Cell, col: Int, row: Int) {
    val fgRaw = ctx.palette.resolveFg(cell)
    val fg = if (cell.attrs.dim) applyAlphaScale(fgRaw, DIM_ALPHA_FACTOR) else fgRaw
    val left = (col * ctx.cellSize.width).toFloat()
    val top = (row * ctx.cellSize.height).toFloat()
    val scale = cell.textScale.factor
    val maxWidthSpan = MAX_IMAGE_DIMENSION_PX.toDouble() / (cell.displayWidth * ctx.cellSize.width)
    val maxHeightSpan = MAX_IMAGE_DIMENSION_PX.toDouble() / ctx.cellSize.height
    val maxSpan = min(maxWidthSpan, maxHeightSpan).coerceAtLeast(1.0)
    val cellSpan = ceil(scale.toDouble()).coerceIn(1.0, maxSpan).toFloat()
    val spanWidth = cell.displayWidth.toFloat() * ctx.cellSize.width * cellSpan
    val spanHeight = ctx.cellSize.height.toFloat() * cellSpan
    val cellBox = Rect.makeXYWH(left, top, spanWidth, spanHeight)

    if (
      cell.grapheme != " " &&
        !BoxAndBlockGlyphPainter.tryDraw(ctx.canvas, cell.grapheme, cellBox, fg, ctx.paint)
    ) {
      drawFontGlyph(ctx, cell, fg, cellBox, scale)
    }

    drawCellDecorations(ctx, cell, fg, cellBox)
  }

  private fun drawFontGlyph(
    ctx: TextRenderContext,
    cell: Cell,
    fg: Int,
    cellBox: Rect,
    scale: Float,
  ) {
    val safeGrapheme = sanitizeUtf16(cell.grapheme)
    ctx.paint.color = fg
    ctx.paint.mode = PaintMode.FILL
    ctx.paint.isAntiAlias = true
    val activeTypeface = if (cell.attrs.bold) boldTypeface else regularTypeface
    val drawWithFont: (Font) -> Unit = { font ->
      val metrics = font.metrics
      val glyphWidth = font.measureTextWidth(safeGrapheme, ctx.paint)
      val drawX = cellBox.left + ((cellBox.width - glyphWidth) / 2f).coerceAtLeast(0f)
      val baseline = cellBox.top + (cellBox.height - (metrics.descent + metrics.ascent)) / 2f
      if (cell.attrs.italic) {
        ctx.canvas.save()
        try {
          ctx.canvas.skew(-0.2f, 0f)
          ctx.canvas.drawString(safeGrapheme, drawX + baseline * 0.2f, baseline, font, ctx.paint)
        } finally {
          ctx.canvas.restore()
        }
      } else {
        ctx.canvas.drawString(safeGrapheme, drawX, baseline, font, ctx.paint)
      }
    }
    if (cell.textScale.isNormal) {
      drawWithFont(if (cell.attrs.bold) ctx.boldFont else ctx.regularFont)
    } else {
      val fontSize =
        (ctx.cellSize.baseFontSize * scale).coerceAtMost(MAX_IMAGE_DIMENSION_PX.toFloat())
      Font(activeTypeface, fontSize).use(drawWithFont)
    }
  }

  private fun drawCellDecorations(ctx: TextRenderContext, cell: Cell, fg: Int, cellBox: Rect) {
    val clippedRight = min(cellBox.right, ctx.surfaceWidthPx)
    if (clippedRight <= cellBox.left) return
    val visibleBox = Rect.makeLTRB(cellBox.left, cellBox.top, clippedRight, cellBox.bottom)
    drawUnderline(ctx.canvas, cell, fg, visibleBox, ctx.paint)
    if (cell.attrs.strikethrough) {
      ctx.paint.mode = PaintMode.STROKE
      ctx.paint.isAntiAlias = true
      ctx.paint.color = fg
      ctx.paint.strokeWidth = (visibleBox.height * 0.065f).coerceIn(0.75f, 1.25f)
      val midY = (visibleBox.top + visibleBox.bottom) / 2f
      ctx.canvas.drawLine(visibleBox.left, midY, visibleBox.right, midY, ctx.paint)
    }
  }

  private fun loadBundledTypeface(resourcePath: String): Typeface {
    val stream =
      checkNotNull(AnsiToPngRenderer::class.java.classLoader.getResourceAsStream(resourcePath)) {
        "Missing bundled font resource: $resourcePath"
      }
    val bytes = stream.use { it.readBytes() }
    return Data.makeFromBytes(bytes).use { data ->
      checkNotNull(FontMgr.default.makeFromData(data)) {
        "Failed to decode bundled font: $resourcePath"
      }
    }
  }

  private data class ThemePalette(val defaultFg: Int, val defaultBg: Int) {
    fun resolveFg(cell: Cell): Int =
      if (cell.attrs.reverse) {
        resolveColor(cell.bg, defaultBg)
      } else {
        resolveColor(cell.fg, defaultFg)
      }

    fun resolveBg(cell: Cell): Int =
      if (cell.attrs.reverse) {
        resolveColor(cell.fg, defaultFg)
      } else {
        resolveColor(cell.bg, defaultBg)
      }

    companion object {
      fun forTheme(theme: TerminalTheme): ThemePalette =
        when (theme) {
          TerminalTheme.LIGHT -> ThemePalette(defaultFg = LIGHT_FG_ARGB, defaultBg = LIGHT_BG_ARGB)
          TerminalTheme.DARK,
          TerminalTheme.UNKNOWN -> ThemePalette(defaultFg = DARK_FG_ARGB, defaultBg = DARK_BG_ARGB)
        }
    }
  }

  private class TextRenderContext(
    val canvas: Canvas,
    val palette: ThemePalette,
    val cellSize: CellSizePx,
    val surfaceWidthPx: Float,
    val regularFont: Font,
    val boldFont: Font,
    val paint: Paint,
  )
}

private data class CellSizePx(val width: Int, val height: Int) {
  val baseFontSize: Float
    get() = height * 0.72f
}

private fun drawUnderline(canvas: Canvas, cell: Cell, fg: Int, cellBox: Rect, paint: Paint) {
  if (cell.attrs.underlineStyle == UnderlineStyle.NONE) return
  val strokeWidth = (cellBox.height * 0.075f).coerceIn(0.75f, 1.5f)
  val y =
    (cellBox.bottom - strokeWidth * 1.3f).coerceIn(cellBox.top + strokeWidth / 2f, cellBox.bottom)
  paint.mode = PaintMode.STROKE
  paint.isAntiAlias = true
  paint.color = resolveColor(cell.attrs.underlineColor, fg)
  paint.strokeWidth = strokeWidth

  when (cell.attrs.underlineStyle) {
    UnderlineStyle.NONE -> Unit
    UnderlineStyle.SINGLE -> canvas.drawLine(cellBox.left, y, cellBox.right, y, paint)
    UnderlineStyle.DOUBLE -> {
      val gap = (strokeWidth * 1.7f).coerceAtMost(cellBox.height * 0.25f)
      val upperY = (y - gap).coerceAtLeast(cellBox.top + strokeWidth / 2f)
      canvas.drawLine(cellBox.left, y, cellBox.right, y, paint)
      canvas.drawLine(cellBox.left, upperY, cellBox.right, upperY, paint)
    }
    UnderlineStyle.DOTTED -> {
      val dotLen = strokeWidth.coerceAtLeast(1f)
      drawSegmentedLine(canvas, cellBox, DashSpec(y, dotLen, dotLen * 2f), paint)
    }
    UnderlineStyle.DASHED -> {
      val dashLen = (cellBox.width * 0.35f).coerceAtLeast(strokeWidth * 1.5f)
      drawSegmentedLine(canvas, cellBox, DashSpec(y, dashLen, dashLen * 1.7f), paint)
    }
    UnderlineStyle.CURLY -> drawCurlyUnderline(canvas, cellBox, y, paint)
  }
}

private data class DashSpec(val y: Float, val segmentLen: Float, val step: Float)

private fun drawSegmentedLine(canvas: Canvas, cellBox: Rect, spec: DashSpec, paint: Paint) {
  var x = cellBox.left
  while (x < cellBox.right) {
    val endX = (x + spec.segmentLen).coerceAtMost(cellBox.right)
    canvas.drawLine(x, spec.y, endX, spec.y, paint)
    x += spec.step
  }
}

private fun drawCurlyUnderline(canvas: Canvas, cellBox: Rect, baseY: Float, paint: Paint) {
  val amp = (cellBox.height * 0.08f).coerceIn(0.6f, 2f)
  val halfWave = (cellBox.width / 4f).coerceAtLeast(1.5f)
  PathBuilder().use { builder ->
    var x = cellBox.left
    var sign = -1f
    builder.moveTo(x, baseY)
    while (x < cellBox.right) {
      val nextX = (x + halfWave).coerceAtMost(cellBox.right)
      val midX = (x + nextX) / 2f
      val ctrlY = (baseY + sign * amp).coerceIn(cellBox.top, cellBox.bottom)
      builder.quadTo(midX, ctrlY, nextX, baseY)
      x = nextX
      sign = -sign
    }
    builder.detach().use { path -> canvas.drawPath(path, paint) }
  }
}

private fun drawGraphicsLayers(
  canvas: Canvas,
  layers: List<GraphicsLayer>,
  cellSize: CellSizePx,
) {
  for (layer in layers) {
    val info =
      ImageInfo(
        width = layer.pixelWidth,
        height = layer.pixelHeight,
        colorType = ColorType.RGBA_8888,
        alphaType = ColorAlphaType.UNPREMUL,
      )
    val pixels = layer.copyRgbaPixels()
    Image.makeRaster(info, pixels, layer.pixelWidth * 4).use { image ->
      val dst =
        Rect.makeLTRB(
          layer.bounds.left.toFloat() * cellSize.width,
          layer.bounds.top.toFloat() * cellSize.height,
          layer.bounds.right.toFloat() * cellSize.width,
          layer.bounds.bottom.toFloat() * cellSize.height,
        )
      canvas.drawImageRect(image, dst)
    }
  }
}

private fun resolveColor(color: TerminalColor, fallback: Int): Int =
  when (color) {
    TerminalColor.Default -> fallback
    is TerminalColor.Rgb -> color.argb
  }

private fun applyAlphaScale(argb: Int, factor: Float): Int {
  val alpha = (((argb ushr 24) and 0xFF) * factor).toInt().coerceIn(0, 255)
  return (alpha shl 24) or (argb and 0x00FFFFFF)
}

/**
 * Replaces unpaired UTF-16 surrogate code units with U+FFFD while preserving valid surrogate pairs
 * intact, avoiding native Skiko FreeType crashes (`SkTypeface_FreeType::onCharsToGlyphs`). Returns
 * [text] directly without allocation on the common well-formed fast path.
 */
internal fun sanitizeUtf16(text: String): String {
  val firstInvalid = findFirstUnpairedSurrogate(text)
  if (firstInvalid < 0) return text
  val sb = StringBuilder(text.length)
  sb.append(text, 0, firstInvalid)
  var i = firstInvalid
  while (i < text.length) {
    val ch = text[i]
    if (
      Character.isHighSurrogate(ch) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])
    ) {
      sb.append(ch).append(text[i + 1])
      i += 2
    } else if (Character.isSurrogate(ch)) {
      sb.append('\uFFFD')
      i++
    } else {
      sb.append(ch)
      i++
    }
  }
  return sb.toString()
}

private fun findFirstUnpairedSurrogate(text: String): Int {
  var i = 0
  while (i < text.length) {
    val ch = text[i]
    if (Character.isHighSurrogate(ch)) {
      if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
        i += 2
        continue
      }
      return i
    }
    if (Character.isLowSurrogate(ch)) return i
    i++
  }
  return -1
}
