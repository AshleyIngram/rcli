package dev.rcli.core.surface

import kotlin.math.max
import kotlin.math.min

/** Foreground or background terminal color. */
public sealed interface TerminalColor {
  /** Terminal's default foreground or background color. */
  public data object Default : TerminalColor

  /** 32-bit ARGB color (`0xAARRGGBB`). */
  public data class Rgb(public val argb: Int) : TerminalColor {
    public val alpha: Int
      get() = (argb ushr 24) and 0xFF

    public val red: Int
      get() = (argb ushr 16) and 0xFF

    public val green: Int
      get() = (argb ushr 8) and 0xFF

    public val blue: Int
      get() = argb and 0xFF

    public companion object {
      /** Creates an ARGB color (opaque by default) from 8-bit channel components. */
      public fun of(red: Int, green: Int, blue: Int, alpha: Int = 255): Rgb {
        require(red in 0..255) { "red must be in 0..255, was $red" }
        require(green in 0..255) { "green must be in 0..255, was $green" }
        require(blue in 0..255) { "blue must be in 0..255, was $blue" }
        require(alpha in 0..255) { "alpha must be in 0..255, was $alpha" }
        return Rgb((alpha shl 24) or (red shl 16) or (green shl 8) or blue)
      }
    }
  }
}

/** Underline rendering styles supported by standard ANSI and Kitty extensions. */
public enum class UnderlineStyle {
  NONE,
  SINGLE,
  DOUBLE,
  CURLY,
  DOTTED,
  DASHED,
}

/** Visual text attributes applied to a terminal cell. */
public data class CellAttrs(
  public val bold: Boolean = false,
  public val dim: Boolean = false,
  public val italic: Boolean = false,
  public val strikethrough: Boolean = false,
  public val reverse: Boolean = false,
  public val underlineStyle: UnderlineStyle = UnderlineStyle.NONE,
  public val underlineColor: TerminalColor = TerminalColor.Default,
) {
  public val underline: Boolean
    get() = underlineStyle != UnderlineStyle.NONE

  public companion object {
    public val NONE: CellAttrs = CellAttrs()
  }
}

/**
 * Kitty OSC 66 text sizing specification for a cell run.
 *
 * [scale] multiplies cell dimensions (1..7). Fractional sizing uses [numerator]/[denominator] with
 * `1 <= numerator <= denominator` (e.g., `1/2` for half-size text).
 */
public data class TextScale(
  public val scale: Int = 1,
  public val numerator: Int = 1,
  public val denominator: Int = 1,
) {
  init {
    require(scale in MIN_SCALE..MAX_SCALE) {
      "scale must be in $MIN_SCALE..$MAX_SCALE, was $scale"
    }
    require(numerator >= 1) { "numerator must be >= 1, was $numerator" }
    require(denominator >= 1) { "denominator must be >= 1, was $denominator" }
    require(numerator <= denominator) {
      "numerator ($numerator) must be <= denominator ($denominator)"
    }
  }

  public val isNormal: Boolean
    get() = scale == 1 && numerator == 1 && denominator == 1

  public companion object {
    public const val MIN_SCALE: Int = 1
    public const val MAX_SCALE: Int = 7
    public val NORMAL: TextScale = TextScale()
  }
}

/**
 * Single cell in a [CellGrid] or [CellGridSnapshot].
 *
 * Wide characters (e.g., CJK or emoji) set [displayWidth] to 2 on the leading cell, and occupy the
 * adjacent column with a trailing cell whose [isContinuation] is `true`.
 */
public data class Cell(
  public val grapheme: String,
  public val fg: TerminalColor = TerminalColor.Default,
  public val bg: TerminalColor = TerminalColor.Default,
  public val attrs: CellAttrs = CellAttrs.NONE,
  public val textScale: TextScale = TextScale.NORMAL,
  public val displayWidth: Int = 1,
  public val isContinuation: Boolean = false,
) {
  init {
    if (isContinuation) {
      require(grapheme.isEmpty()) { "Continuation cell must have empty grapheme, was '$grapheme'" }
      require(displayWidth == 0) {
        "Continuation cell must have displayWidth 0, was $displayWidth"
      }
    } else {
      require(grapheme.isNotEmpty()) { "Non-continuation cell must have non-empty grapheme" }
      require(displayWidth in 1..2) {
        "Non-continuation cell must have displayWidth in 1..2, was $displayWidth"
      }
    }
  }

  public companion object {
    public val EMPTY: Cell = Cell(grapheme = " ")

    /** Trailing placeholder occupied by the second column of a 2-column grapheme. */
    public fun continuation(bg: TerminalColor = TerminalColor.Default): Cell =
      Cell(grapheme = "", bg = bg, displayWidth = 0, isContinuation = true)
  }
}

/** Half-open cell rectangle `[left, right) x [top, bottom)`. */
public data class CellRect(
  public val left: Int,
  public val top: Int,
  public val right: Int,
  public val bottom: Int,
) {
  public val width: Int
    get() =
      if (left >= right) {
        0
      } else {
        (right.toLong() - left.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
      }

  public val height: Int
    get() =
      if (top >= bottom) {
        0
      } else {
        (bottom.toLong() - top.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
      }

  public val isEmpty: Boolean
    get() = left >= right || top >= bottom

  /** Returns true if `(col, row)` falls inside this half-open rectangle. */
  public fun contains(col: Int, row: Int): Boolean =
    col >= left && col < right && row >= top && row < bottom

  /** Returns the intersection of this rectangle with [other], or [EMPTY] if disjoint. */
  public fun intersect(other: CellRect): CellRect {
    val newLeft = max(left, other.left)
    val newTop = max(top, other.top)
    val newRight = min(right, other.right)
    val newBottom = min(bottom, other.bottom)
    return if (newLeft >= newRight || newTop >= newBottom) {
      EMPTY
    } else {
      CellRect(newLeft, newTop, newRight, newBottom)
    }
  }

  public companion object {
    public val EMPTY: CellRect = CellRect(0, 0, 0, 0)
  }
}

/**
 * Offscreen RGBA pixel layer positioned on the terminal grid for graphics-capable profiles (e.g.,
 * Kitty Graphics Protocol). Negative [zIndex] values composite beneath text; positive values
 * composite above text.
 */
public class GraphicsLayer(
  public val id: Int,
  public val zIndex: Int,
  public val bounds: CellRect,
  public val pixelWidth: Int,
  public val pixelHeight: Int,
  public val contentHash: Long,
  rgbaPixels: ByteArray,
) {
  private val backingPixels: ByteArray

  init {
    require(!bounds.isEmpty) { "bounds must not be empty, was $bounds" }
    require(bounds.left >= 0 && bounds.top >= 0) {
      "bounds origin must be non-negative, was $bounds"
    }
    require(pixelWidth > 0) { "pixelWidth must be > 0, was $pixelWidth" }
    require(pixelHeight > 0) { "pixelHeight must be > 0, was $pixelHeight" }
    val pixelCount = pixelWidth.toLong() * pixelHeight.toLong()
    require(pixelCount <= MAX_PIXEL_COUNT) {
      "pixel dimensions ${pixelWidth}x$pixelHeight exceed maximum RGBA buffer capacity"
    }
    val expectedBytes = pixelCount * BYTES_PER_PIXEL
    require(rgbaPixels.size.toLong() == expectedBytes) {
      "rgbaPixels length (${rgbaPixels.size}) != $expectedBytes for ${pixelWidth}x$pixelHeight"
    }
    backingPixels = rgbaPixels.copyOf()
  }

  /** Returns a defensive copy of the RGBA8888 pixel buffer. */
  public fun copyRgbaPixels(): ByteArray = backingPixels.copyOf()

  /** Byte size of the RGBA8888 pixel buffer. */
  public val pixelByteSize: Int
    get() = backingPixels.size

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is GraphicsLayer) return false
    return id == other.id &&
      zIndex == other.zIndex &&
      bounds == other.bounds &&
      pixelWidth == other.pixelWidth &&
      pixelHeight == other.pixelHeight &&
      contentHash == other.contentHash &&
      backingPixels.contentEquals(other.backingPixels)
  }

  override fun hashCode(): Int {
    var result = id
    result = 31 * result + zIndex
    result = 31 * result + bounds.hashCode()
    result = 31 * result + pixelWidth
    result = 31 * result + pixelHeight
    result = 31 * result + contentHash.hashCode()
    result = 31 * result + backingPixels.contentHashCode()
    return result
  }

  public companion object {
    private const val BYTES_PER_PIXEL: Long = 4L
    private const val MAX_PIXEL_COUNT: Long = Int.MAX_VALUE / BYTES_PER_PIXEL
  }
}

/** Terminal cursor state at the end of a rendered frame. */
public data class CursorState(
  public val col: Int,
  public val row: Int,
  public val visible: Boolean,
) {
  init {
    require(col >= 0) { "col must be >= 0, was $col" }
    require(row >= 0) { "row must be >= 0, was $row" }
  }
}

/**
 * Immutable snapshot of a single rendered terminal frame.
 *
 * Both [grid] and [graphicsLayers] are defensively isolated from subsequent writer mutations.
 */
public class TerminalFrame(
  public val grid: CellGridSnapshot,
  graphicsLayers: List<GraphicsLayer> = emptyList(),
  public val cursor: CursorState? = null,
) {
  /** Z-ordered offscreen graphics layers attached to this frame. */
  public val graphicsLayers: List<GraphicsLayer> = graphicsLayers.toList()

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is TerminalFrame) return false
    return grid == other.grid && graphicsLayers == other.graphicsLayers && cursor == other.cursor
  }

  override fun hashCode(): Int {
    var result = grid.hashCode()
    result = 31 * result + graphicsLayers.hashCode()
    result = 31 * result + (cursor?.hashCode() ?: 0)
    return result
  }

  override fun toString(): String =
    "TerminalFrame(grid=${grid.columns}x${grid.rows}, " +
      "graphicsLayers=${graphicsLayers.size}, cursor=$cursor)"
}

/** Mutable write target handed to profile-specific [androidx.compose.remote.core.PaintContext]s. */
public interface TerminalSurfaceWriter {
  /** Character-cell grid being painted for the current frame. */
  public val grid: CellGrid

  /** Appends an offscreen RGBA graphics layer to the current frame. */
  public fun addGraphicsLayer(layer: GraphicsLayer)

  /** Updates the desired terminal cursor state for the current frame. */
  public fun setCursor(cursor: CursorState?)

  /** Finalizes the current frame into an immutable [TerminalFrame] snapshot. */
  public fun buildFrame(): TerminalFrame
}
