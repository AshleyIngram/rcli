package codes.ingram.rcli.conformance.screenshot

import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Rect

/**
 * Renders box-drawing (`─│┌┐└┘╭╮╰╯├┤┬┴┼`), core block-element (`█▀▄▌▐`), and 2×4 Braille pattern
 * (`U+2800..U+28FF`) glyphs geometrically across exact cell bounds so terminal borders, block
 * graphics, and Braille vectors render crisply with zero seams or missing-glyph tofu boxes.
 */
internal object BoxAndBlockGlyphPainter {
  private const val BRAILLE_BASE: Int = 0x2800
  private const val BRAILLE_END: Int = 0x28FF
  private const val BRAILLE_DOT_COLS: Int = 2
  private const val BRAILLE_DOT_ROWS: Int = 4
  private const val BRAILLE_DOT_RADIUS_RATIO: Float = 0.35f

  // ISO/TR 11548-1 bit layout matching BrailleCanvas: indexed by (dotCol shl 2) or dotRow.
  private val BRAILLE_DOT_BITS: IntArray =
    intArrayOf(0x01, 0x02, 0x04, 0x40, 0x08, 0x10, 0x20, 0x80)

  /**
   * Attempts to draw [grapheme] geometrically inside [box] with [fgColor]. Returns `true` if
   * handled, or `false` if the caller should render [grapheme] with the monospace font.
   */
  fun tryDraw(canvas: Canvas, grapheme: String, box: Rect, fgColor: Int, paint: Paint): Boolean {
    if (grapheme.length != 1) return false
    val ch = grapheme[0]
    if (tryDrawBlockElement(canvas, ch, box, fgColor, paint)) return true
    if (tryDrawBraille(canvas, ch, box, fgColor, paint)) return true
    return tryDrawBoxLine(canvas, ch, box, fgColor, paint)
  }

  private fun tryDrawBraille(
    canvas: Canvas,
    ch: Char,
    box: Rect,
    fgColor: Int,
    paint: Paint,
  ): Boolean {
    val code = ch.code
    if (code !in BRAILLE_BASE..BRAILLE_END) return false
    val mask = code - BRAILLE_BASE
    if (mask == 0) return true

    val subW = box.width / BRAILLE_DOT_COLS
    val subH = box.height / BRAILLE_DOT_ROWS
    val radius = min(subW, subH) * BRAILLE_DOT_RADIUS_RATIO
    if (!radius.isFinite() || radius <= 0f) return true

    val prevColor = paint.color
    val prevMode = paint.mode
    val prevAntiAlias = paint.isAntiAlias
    try {
      paint.color = fgColor
      paint.mode = PaintMode.FILL
      paint.isAntiAlias = true
      for (idx in BRAILLE_DOT_BITS.indices) {
        if ((mask and BRAILLE_DOT_BITS[idx]) != 0) {
          val cx = box.left + ((idx shr 2) + 0.5f) * subW
          val cy = box.top + ((idx and 3) + 0.5f) * subH
          canvas.drawCircle(cx, cy, radius, paint)
        }
      }
    } finally {
      paint.color = prevColor
      paint.mode = prevMode
      paint.isAntiAlias = prevAntiAlias
    }
    return true
  }

  private fun tryDrawBlockElement(
    canvas: Canvas,
    ch: Char,
    box: Rect,
    fgColor: Int,
    paint: Paint,
  ): Boolean {
    val midX = (box.left + box.right) / 2f
    val midY = (box.top + box.bottom) / 2f
    val rect =
      when (ch) {
        '█' -> box
        '▀' -> Rect.makeLTRB(box.left, box.top, box.right, midY)
        '▄' -> Rect.makeLTRB(box.left, midY, box.right, box.bottom)
        '▌' -> Rect.makeLTRB(box.left, box.top, midX, box.bottom)
        '▐' -> Rect.makeLTRB(midX, box.top, box.right, box.bottom)
        else -> return false
      }
    paint.color = fgColor
    paint.mode = PaintMode.FILL
    paint.isAntiAlias = false
    canvas.drawRect(rect, paint)
    return true
  }

  private fun tryDrawBoxLine(
    canvas: Canvas,
    ch: Char,
    box: Rect,
    fgColor: Int,
    paint: Paint,
  ): Boolean {
    val spec = BOX_SPECS[ch] ?: return false
    val midX = (box.left + box.right) / 2f
    val midY = (box.top + box.bottom) / 2f
    val strokeWidth = max(1.5f, min(box.width, box.height) * 0.14f)

    paint.color = fgColor
    paint.isAntiAlias = true

    if (spec.roundedCorner != null) {
      paint.mode = PaintMode.STROKE
      paint.strokeWidth = strokeWidth
      drawRoundedCorner(canvas, box, midX, midY, spec.roundedCorner, paint)
      return true
    }

    val halfStroke = strokeWidth / 2f
    paint.mode = PaintMode.FILL
    PathBuilder().use { builder ->
      if (spec.left || spec.right) {
        val x0 = if (spec.left) box.left else midX - halfStroke
        val x1 = if (spec.right) box.right else midX + halfStroke
        builder.addRect(Rect.makeLTRB(x0, midY - halfStroke, x1, midY + halfStroke))
      }
      if (spec.up || spec.down) {
        val y0 = if (spec.up) box.top else midY - halfStroke
        val y1 = if (spec.down) box.bottom else midY + halfStroke
        builder.addRect(Rect.makeLTRB(midX - halfStroke, y0, midX + halfStroke, y1))
      }
      builder.detach().use { path -> canvas.drawPath(path, paint) }
    }
    return true
  }

  private fun drawRoundedCorner(
    canvas: Canvas,
    box: Rect,
    midX: Float,
    midY: Float,
    corner: RoundedCorner,
    paint: Paint,
  ) {
    val radius = min(box.width, box.height) * 0.45f
    PathBuilder().use { builder ->
      when (corner) {
        RoundedCorner.TOP_LEFT -> {
          builder.moveTo(box.right, midY)
          builder.lineTo(midX + radius, midY)
          builder.quadTo(midX, midY, midX, midY + radius)
          builder.lineTo(midX, box.bottom)
        }
        RoundedCorner.TOP_RIGHT -> {
          builder.moveTo(box.left, midY)
          builder.lineTo(midX - radius, midY)
          builder.quadTo(midX, midY, midX, midY + radius)
          builder.lineTo(midX, box.bottom)
        }
        RoundedCorner.BOTTOM_LEFT -> {
          builder.moveTo(midX, box.top)
          builder.lineTo(midX, midY - radius)
          builder.quadTo(midX, midY, midX + radius, midY)
          builder.lineTo(box.right, midY)
        }
        RoundedCorner.BOTTOM_RIGHT -> {
          builder.moveTo(midX, box.top)
          builder.lineTo(midX, midY - radius)
          builder.quadTo(midX, midY, midX - radius, midY)
          builder.lineTo(box.left, midY)
        }
      }
      builder.detach().use { path -> canvas.drawPath(path, paint) }
    }
  }

  private enum class RoundedCorner {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
  }

  private data class BoxSpec(
    val left: Boolean = false,
    val right: Boolean = false,
    val up: Boolean = false,
    val down: Boolean = false,
    val roundedCorner: RoundedCorner? = null,
  )

  private val BOX_SPECS: Map<Char, BoxSpec> =
    mapOf(
      '─' to BoxSpec(left = true, right = true),
      '│' to BoxSpec(up = true, down = true),
      '┌' to BoxSpec(right = true, down = true),
      '┐' to BoxSpec(left = true, down = true),
      '└' to BoxSpec(right = true, up = true),
      '┘' to BoxSpec(left = true, up = true),
      '├' to BoxSpec(right = true, up = true, down = true),
      '┤' to BoxSpec(left = true, up = true, down = true),
      '┬' to BoxSpec(left = true, right = true, down = true),
      '┴' to BoxSpec(left = true, right = true, up = true),
      '┼' to BoxSpec(left = true, right = true, up = true, down = true),
      '╭' to BoxSpec(roundedCorner = RoundedCorner.TOP_LEFT),
      '╮' to BoxSpec(roundedCorner = RoundedCorner.TOP_RIGHT),
      '╰' to BoxSpec(roundedCorner = RoundedCorner.BOTTOM_LEFT),
      '╯' to BoxSpec(roundedCorner = RoundedCorner.BOTTOM_RIGHT),
    )
}
