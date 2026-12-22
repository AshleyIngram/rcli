package dev.rcli.conformance.screenshot

import dev.rcli.core.profile.TerminalTheme
import dev.rcli.core.surface.Cell
import dev.rcli.core.surface.CellGridSnapshot
import dev.rcli.core.surface.GraphicsLayer
import dev.rcli.core.surface.TerminalColor
import dev.rcli.core.surface.TerminalFrame
import dev.rcli.core.surface.UnderlineStyle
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
  private const val DARK_BG_ARGB = 0xFF181A1F.toInt()
  private const val DARK_FG_ARGB = 0xFFE6EDF3.toInt()
  private const val LIGHT_BG_ARGB = 0xFFFAFAFA.toInt()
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
    val sortedLayers = frame.graphicsLayers.sortedBy { it.zIndex }
    val behindTextLayers = sortedLayers.filter { it.zIndex < 0 }
    val aboveTextLayers = sortedLayers.filter { it.zIndex >= 0 }

    return Surface.makeRasterN32Premul(widthPx.toInt(), heightPx.toInt()).use { surface ->
      val canvas = surface.canvas
      canvas.clear(palette.defaultBg)

      drawCellBackgrounds(canvas, grid, palette, cellSize)
      drawGraphicsLayers(canvas, behindTextLayers, cellSize)
      drawCellText(canvas, grid, palette, cellSize)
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
  ) {
    Paint().use { paint ->
      paint.isAntiAlias = true
      Font(regularTypeface, cellSize.baseFontSize).use { regularFont ->
        Font(boldTypeface, cellSize.baseFontSize).use { boldFont ->
          val ctx = TextRenderContext(canvas, palette, cellSize, regularFont, boldFont, paint)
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
    val scale =
      cell.textScale.scale.toFloat() * cell.textScale.numerator / cell.textScale.denominator
    val spanWidth = (cell.displayWidth * ctx.cellSize.width * cell.textScale.scale).toFloat()
    val spanHeight = (ctx.cellSize.height * cell.textScale.scale).toFloat()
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
    ctx.paint.color = fg
    ctx.paint.mode = PaintMode.FILL
    ctx.paint.isAntiAlias = true
    val activeTypeface = if (cell.attrs.bold) boldTypeface else regularTypeface
    val drawWithFont: (Font) -> Unit = { font ->
      val metrics = font.metrics
      val glyphWidth = font.measureTextWidth(cell.grapheme, ctx.paint)
      val drawX = cellBox.left + ((cellBox.width - glyphWidth) / 2f).coerceAtLeast(0f)
      val baseline = cellBox.top + (cellBox.height - (metrics.descent + metrics.ascent)) / 2f
      if (cell.attrs.italic) {
        ctx.canvas.save()
        try {
          ctx.canvas.skew(-0.2f, 0f)
          ctx.canvas.drawString(cell.grapheme, drawX + baseline * 0.2f, baseline, font, ctx.paint)
        } finally {
          ctx.canvas.restore()
        }
      } else {
        ctx.canvas.drawString(cell.grapheme, drawX, baseline, font, ctx.paint)
      }
    }
    if (cell.textScale.isNormal) {
      drawWithFont(if (cell.attrs.bold) ctx.boldFont else ctx.regularFont)
    } else {
      Font(activeTypeface, ctx.cellSize.baseFontSize * scale).use(drawWithFont)
    }
  }

  private fun drawCellDecorations(ctx: TextRenderContext, cell: Cell, fg: Int, cellBox: Rect) {
    ctx.paint.mode = PaintMode.STROKE
    ctx.paint.isAntiAlias = true
    if (cell.attrs.underlineStyle != UnderlineStyle.NONE) {
      ctx.paint.color = resolveColor(cell.attrs.underlineColor, fg)
      ctx.paint.strokeWidth = 1.5f
      val y = cellBox.bottom - 2f
      ctx.canvas.drawLine(cellBox.left, y, cellBox.right, y, ctx.paint)
      if (cell.attrs.underlineStyle == UnderlineStyle.DOUBLE) {
        ctx.canvas.drawLine(cellBox.left, y - 2.5f, cellBox.right, y - 2.5f, ctx.paint)
      }
    }
    if (cell.attrs.strikethrough) {
      ctx.paint.color = fg
      ctx.paint.strokeWidth = 1.25f
      val midY = (cellBox.top + cellBox.bottom) / 2f
      ctx.canvas.drawLine(cellBox.left, midY, cellBox.right, midY, ctx.paint)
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
    val regularFont: Font,
    val boldFont: Font,
    val paint: Paint,
  )
}

private data class CellSizePx(val width: Int, val height: Int) {
  val baseFontSize: Float
    get() = height * 0.72f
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
          (layer.bounds.left * cellSize.width).toFloat(),
          (layer.bounds.top * cellSize.height).toFloat(),
          (layer.bounds.right * cellSize.width).toFloat(),
          (layer.bounds.bottom * cellSize.height).toFloat(),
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
