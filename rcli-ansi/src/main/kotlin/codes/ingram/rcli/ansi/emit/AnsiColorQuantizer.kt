package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.TerminalColor
import kotlin.math.abs

/** Terminal color quantized to a concrete ANSI wire representation. */
sealed interface QuantizedColor {
  /** Terminal's default foreground or background color (SGR `39` / `49`). */
  data object Default : QuantizedColor

  /** Standard 16-color xterm/VGA palette index (`0..7` normal, `8..15` bright). */
  data class Ansi16(val index: Int) : QuantizedColor {
    init {
      require(index in 0..15) { "ANSI-16 color index must be in 0..15, was $index" }
    }
  }

  /** Extended 256-color xterm palette index (`0..255`). */
  data class Ansi256(val index: Int) : QuantizedColor {
    init {
      require(index in 0..255) { "ANSI-256 color index must be in 0..255, was $index" }
    }
  }

  /** 24-bit RGB truecolor (`0..255` per channel). */
  data class TrueColor(val r: Int, val g: Int, val b: Int) : QuantizedColor {
    init {
      require(r in 0..255 && g in 0..255 && b in 0..255) {
        "RGB channels must be in 0..255, were ($r, $g, $b)"
      }
    }
  }
}

/**
 * Quantizes [TerminalColor] values to a target [AnsiLevel] and formats their SGR parameters.
 *
 * Operates on the 8-bit `(red, green, blue)` channels of [TerminalColor.Rgb].
 */
object AnsiColorQuantizer {
  private val CUBE_LEVELS = intArrayOf(0, 95, 135, 175, 215, 255)

  // Standard 16-color xterm/VGA palette (0..7 normal, 8..15 bright) encoded as 0xRRGGBB.
  private val ANSI16_PALETTE =
    intArrayOf(
      0x000000,
      0x800000,
      0x008000,
      0x808000,
      0x000080,
      0x800080,
      0x008080,
      0xC0C0C0,
      0x808080,
      0xFF0000,
      0x00FF00,
      0xFFFF00,
      0x0000FF,
      0xFF00FF,
      0x00FFFF,
      0xFFFFFF,
    )

  /**
   * Quantizes [color] for [level].
   *
   * [TerminalColor.Default] and [AnsiLevel.NONE] map to [QuantizedColor.Default];
   * [AnsiLevel.ANSI256] picks the closest squared Euclidean RGB match across the 6x6x6 cube
   * (`16..231`) and 24-step grayscale ramp (`232..255`), breaking ties in favor of the cube;
   * [AnsiLevel.ANSI16] picks the closest match in the 16-color palette (`0..15`), breaking ties to
   * the lower index.
   */
  fun quantize(color: TerminalColor, level: AnsiLevel): QuantizedColor =
    when (color) {
      TerminalColor.Default -> QuantizedColor.Default
      is TerminalColor.Rgb ->
        when (level) {
          AnsiLevel.NONE -> QuantizedColor.Default
          AnsiLevel.TRUECOLOR -> QuantizedColor.TrueColor(color.red, color.green, color.blue)
          AnsiLevel.ANSI256 ->
            QuantizedColor.Ansi256(nearestAnsi256(color.red, color.green, color.blue))
          AnsiLevel.ANSI16 ->
            QuantizedColor.Ansi16(nearestAnsi16(color.red, color.green, color.blue))
        }
    }

  /** Returns the foreground SGR parameter fragment for [color] (without `CSI`/`m`). */
  fun fgSgrParam(color: QuantizedColor): String = buildString { appendFgSgr(this, color) }

  /** Returns the background SGR parameter fragment for [color] (without `CSI`/`m`). */
  fun bgSgrParam(color: QuantizedColor): String = buildString { appendBgSgr(this, color) }

  /** Appends the foreground SGR parameter fragment for [color] directly to [target]. */
  fun appendFgSgr(target: StringBuilder, color: QuantizedColor) = appendColorSgr(target, color, 0)

  /** Appends the background SGR parameter fragment for [color] directly to [target]. */
  fun appendBgSgr(target: StringBuilder, color: QuantizedColor) = appendColorSgr(target, color, 10)

  private fun appendColorSgr(target: StringBuilder, color: QuantizedColor, offset: Int) {
    when (color) {
      QuantizedColor.Default -> target.append(39 + offset)
      is QuantizedColor.Ansi16 ->
        target.append(
          if (color.index < 8) 30 + offset + color.index else 90 + offset + color.index - 8,
        )
      is QuantizedColor.Ansi256 -> target.append("${38 + offset};5;${color.index}")
      is QuantizedColor.TrueColor ->
        target.append("${38 + offset};2;${color.r};${color.g};${color.b}")
    }
  }

  private fun nearestAnsi256(r: Int, g: Int, b: Int): Int {
    val ri = nearestCubeChannel(r)
    val gi = nearestCubeChannel(g)
    val bi = nearestCubeChannel(b)
    val cubeDist = sqDist(r - CUBE_LEVELS[ri], g - CUBE_LEVELS[gi], b - CUBE_LEVELS[bi])
    val cubeIndex = 16 + 36 * ri + 6 * gi + bi

    var bestGrayIdx = 232
    var bestGrayDist = Int.MAX_VALUE
    for (i in 0..23) {
      val gray = 8 + 10 * i
      val dist = sqDist(r - gray, g - gray, b - gray)
      if (dist < bestGrayDist) {
        bestGrayDist = dist
        bestGrayIdx = 232 + i
      }
    }
    return if (bestGrayDist < cubeDist) bestGrayIdx else cubeIndex
  }

  private fun nearestCubeChannel(channel: Int): Int =
    CUBE_LEVELS.indices.minBy { abs(channel - CUBE_LEVELS[it]) }

  private fun nearestAnsi16(r: Int, g: Int, b: Int): Int =
    ANSI16_PALETTE.indices.minBy { i ->
      val rgb = ANSI16_PALETTE[i]
      sqDist(r - ((rgb ushr 16) and 0xFF), g - ((rgb ushr 8) and 0xFF), b - (rgb and 0xFF))
    }

  private fun sqDist(dr: Int, dg: Int, db: Int): Int = dr * dr + dg * dg + db * db
}
