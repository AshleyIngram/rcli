package codes.ingram.rcli.kitty.protocol

import codes.ingram.rcli.core.surface.TextScale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Alignment for fractionally scaled Kitty OSC 66 text (`0` = top/left, `1` = bottom/right, `2` =
 * center).
 */
enum class TextSizingAlign(val wireValue: Int) {
  START(0),
  END(1),
  CENTER(2),
}

/**
 * Validated Kitty Text Sizing Protocol (`OSC 66`) sizing parameters.
 *
 * Fractional scaling is active only when `numerator > 0 && denominator > 0 && numerator <
 * denominator`. Alignment parameters ([verticalAlign], [horizontalAlign]) apply only when
 * [isFractional] is `true`.
 */
data class TextSizeSpec(
  val scale: Int = MIN_SCALE,
  val numerator: Int = 0,
  val denominator: Int = 0,
  val width: Int = 0,
  val verticalAlign: TextSizingAlign = TextSizingAlign.START,
  val horizontalAlign: TextSizingAlign = TextSizingAlign.START,
) {
  init {
    require(scale in MIN_SCALE..MAX_SCALE) {
      "scale must be in $MIN_SCALE..$MAX_SCALE, was $scale"
    }
    require(width in 0..MAX_WIDTH) { "width must be in 0..$MAX_WIDTH, was $width" }
    require(numerator in 0..MAX_FRACTION_DENOMINATOR) {
      "numerator must be in 0..$MAX_FRACTION_DENOMINATOR, was $numerator"
    }
    require(denominator in 0..MAX_FRACTION_DENOMINATOR) {
      "denominator must be in 0..$MAX_FRACTION_DENOMINATOR, was $denominator"
    }
    if (numerator == 0) {
      require(denominator == 0) { "denominator must be 0 when numerator is 0, was $denominator" }
    } else {
      require(denominator > numerator) {
        "denominator ($denominator) must be > numerator ($numerator) when fractional"
      }
    }
  }

  /** Whether fractional sub-cell scaling (`n < d`) is active. */
  val isFractional: Boolean
    get() = numerator > 0 && denominator > 0 && numerator < denominator

  /** Whether all OSC 66 sizing parameters are default and no OSC 66 wrapper is needed. */
  val isDefault: Boolean
    get() = scale == MIN_SCALE && !isFractional && width == 0

  /** Effective rendered text scale (`scale * numerator / denominator` when fractional). */
  val effectiveScale: Float
    get() = if (isFractional) scale.toFloat() * numerator / denominator else scale.toFloat()

  companion object {
    const val MIN_SCALE: Int = 1
    const val MAX_SCALE: Int = 7
    const val MAX_WIDTH: Int = 7
    const val MAX_FRACTION_DENOMINATOR: Int = 15

    val NORMAL: TextSizeSpec = TextSizeSpec()
  }
}

private const val OSC_66_PREFIX: String = "\u001b]66;"
private const val OSC_66_ST: String = "\u001b\\"

/**
 * Encodes variable-size terminal text using the Kitty Text Sizing Protocol (`OSC 66`):
 * `\u001b]66;<k>=<v>:<k>=<v>;<sanitizedText>\u001b\\`.
 */
object KittyTextSizingEncoder {
  const val MAX_PAYLOAD_UTF8_BYTES: Int = 4096

  private const val REPLACEMENT_CHAR: Char = '\uFFFD'
  private const val TIE_EPSILON: Float = 1e-6f

  /**
   * Quantizes a semantic [TextScale] into the closest valid [TextSizeSpec], minimizing absolute
   * scale error with deterministic tie-breaking (integer over fractional, smaller `scale`, smaller
   * `denominator`).
   */
  fun quantize(
    textScale: TextScale,
    allowFractional: Boolean = true,
    maxDenominator: Int = TextSizeSpec.MAX_FRACTION_DENOMINATOR,
  ): TextSizeSpec {
    require(maxDenominator in 2..TextSizeSpec.MAX_FRACTION_DENOMINATOR) {
      "maxDenominator must be in 2..${TextSizeSpec.MAX_FRACTION_DENOMINATOR}, was $maxDenominator"
    }
    if (textScale.isNormal) {
      return TextSizeSpec.NORMAL
    }
    if (!allowFractional) {
      val clamped =
        textScale.factor.coerceIn(
          TextSizeSpec.MIN_SCALE.toFloat(),
          TextSizeSpec.MAX_SCALE.toFloat(),
        )
      return TextSizeSpec(
        scale = clamped.roundToInt().coerceIn(TextSizeSpec.MIN_SCALE, TextSizeSpec.MAX_SCALE),
      )
    }

    val clamped =
      textScale.factor.coerceIn(1f / maxDenominator.toFloat(), TextSizeSpec.MAX_SCALE.toFloat())
    var best = TextSizeSpec.NORMAL
    var bestError = Float.POSITIVE_INFINITY

    for (s in TextSizeSpec.MIN_SCALE..TextSizeSpec.MAX_SCALE) {
      val candidate = TextSizeSpec(scale = s)
      val error = abs(candidate.effectiveScale - clamped)
      if (isBetterCandidate(candidate, error, best, bestError)) {
        best = candidate
        bestError = error
      }
    }

    val fractionalScale =
      ceil(clamped.toDouble()).toInt().coerceIn(TextSizeSpec.MIN_SCALE, TextSizeSpec.MAX_SCALE)
    for (d in 2..maxDenominator) {
      for (n in 1 until d) {
        if (gcd(n, d) != 1) continue
        val candidate = TextSizeSpec(scale = fractionalScale, numerator = n, denominator = d)
        val error = abs(candidate.effectiveScale - clamped)
        if (isBetterCandidate(candidate, error, best, bestError)) {
          best = candidate
          bestError = error
        }
      }
    }
    return best
  }

  /** Quantizes [textScale] and encodes [text] as plain text or OSC 66 sequence(s). */
  fun encode(
    text: String,
    textScale: TextScale,
    allowFractional: Boolean = true,
    tmuxPassthrough: Boolean = false,
  ): String = encode(text, quantize(textScale, allowFractional), tmuxPassthrough)

  /**
   * Sanitizes [text] (stripping ISO control code points and replacing unpaired UTF-16 surrogates
   * with `U+FFFD`) and wraps it in OSC 66 using [spec].
   *
   * Returns `""` when the sanitized text is empty, and returns plain sanitized text with no OSC 66
   * envelope when [TextSizeSpec.isDefault] is `true`. Splits payloads exceeding
   * [MAX_PAYLOAD_UTF8_BYTES] along code point boundaries when `spec.width == 0`, or throws
   * [IllegalArgumentException] when `spec.width > 0`.
   */
  fun encode(text: String, spec: TextSizeSpec, tmuxPassthrough: Boolean = false): String {
    val sanitized = sanitizeText(text)
    if (sanitized.isEmpty()) {
      return ""
    }
    if (spec.isDefault) {
      return sanitized
    }
    val metadata = formatMetadata(spec)
    if (spec.width > 0) {
      val utf8Bytes = totalUtf8ByteLength(sanitized)
      require(utf8Bytes <= MAX_PAYLOAD_UTF8_BYTES) {
        "OSC 66 payload with explicit width (${spec.width}) exceeds $MAX_PAYLOAD_UTF8_BYTES " +
          "UTF-8 bytes (was $utf8Bytes)"
      }
      val raw = "$OSC_66_PREFIX$metadata;$sanitized$OSC_66_ST"
      return if (tmuxPassthrough) TmuxPassthrough.wrap(raw) else raw
    }
    return encodeChunkedByUtf8Bytes(sanitized, metadata, tmuxPassthrough)
  }

  private fun isBetterCandidate(
    candidate: TextSizeSpec,
    error: Float,
    best: TextSizeSpec,
    bestError: Float,
  ): Boolean =
    when {
      error + TIE_EPSILON < bestError -> true
      bestError + TIE_EPSILON < error -> false
      candidate.isFractional != best.isFractional -> !candidate.isFractional
      candidate.scale != best.scale -> candidate.scale < best.scale
      else -> candidate.denominator < best.denominator
    }

  private fun formatMetadata(spec: TextSizeSpec): String {
    val parts = ArrayList<String>(6)
    if (spec.scale > TextSizeSpec.MIN_SCALE) {
      parts.add("s=${spec.scale}")
    }
    if (spec.width > 0) {
      parts.add("w=${spec.width}")
    }
    if (spec.isFractional) {
      parts.add("n=${spec.numerator}")
      parts.add("d=${spec.denominator}")
      if (spec.verticalAlign != TextSizingAlign.START) {
        parts.add("v=${spec.verticalAlign.wireValue}")
      }
      if (spec.horizontalAlign != TextSizingAlign.START) {
        parts.add("h=${spec.horizontalAlign.wireValue}")
      }
    }
    return parts.joinToString(":")
  }

  private fun encodeChunkedByUtf8Bytes(
    sanitized: String,
    metadata: String,
    tmuxPassthrough: Boolean,
  ): String {
    val sb = StringBuilder(sanitized.length + metadata.length + 16)
    var chunkStart = 0
    var chunkBytes = 0
    var index = 0
    while (index < sanitized.length) {
      val cp = sanitized.codePointAt(index)
      val charCount = Character.charCount(cp)
      val cpBytes = utf8ByteLength(cp)
      if (chunkBytes + cpBytes > MAX_PAYLOAD_UTF8_BYTES) {
        appendOsc66Chunk(sb, metadata, sanitized.substring(chunkStart, index), tmuxPassthrough)
        chunkStart = index
        chunkBytes = 0
      }
      chunkBytes += cpBytes
      index += charCount
    }
    if (chunkStart < sanitized.length) {
      appendOsc66Chunk(
        sb,
        metadata,
        sanitized.substring(chunkStart, sanitized.length),
        tmuxPassthrough,
      )
    }
    return sb.toString()
  }

  private fun sanitizeText(text: String): String {
    val sb = StringBuilder(text.length)
    var index = 0
    while (index < text.length) {
      val ch = text[index]
      val hasPair =
        Character.isHighSurrogate(ch) &&
          index + 1 < text.length &&
          Character.isLowSurrogate(text[index + 1])
      when {
        hasPair -> {
          val low = text[index + 1]
          if (!Character.isISOControl(Character.toCodePoint(ch, low))) {
            sb.append(ch).append(low)
          }
          index += 2
        }
        Character.isSurrogate(ch) -> {
          sb.append(REPLACEMENT_CHAR)
          index += 1
        }
        else -> {
          if (!Character.isISOControl(ch.code)) {
            sb.append(ch)
          }
          index += 1
        }
      }
    }
    return sb.toString()
  }

  private fun totalUtf8ByteLength(text: String): Int {
    var total = 0
    var index = 0
    while (index < text.length) {
      val cp = text.codePointAt(index)
      total += utf8ByteLength(cp)
      index += Character.charCount(cp)
    }
    return total
  }

  private fun utf8ByteLength(codePoint: Int): Int =
    when {
      codePoint <= 0x7F -> 1
      codePoint <= 0x7FF -> 2
      codePoint <= 0xFFFF -> 3
      else -> 4
    }

  private fun gcd(a: Int, b: Int): Int {
    var x = a
    var y = b
    while (y != 0) {
      val rem = x % y
      x = y
      y = rem
    }
    return x
  }
}

private fun appendOsc66Chunk(
  sb: StringBuilder,
  metadata: String,
  chunk: String,
  tmuxPassthrough: Boolean,
) {
  val raw = "$OSC_66_PREFIX$metadata;$chunk$OSC_66_ST"
  sb.append(if (tmuxPassthrough) TmuxPassthrough.wrap(raw) else raw)
}
