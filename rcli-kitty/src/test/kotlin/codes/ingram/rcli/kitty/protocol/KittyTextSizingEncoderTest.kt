package codes.ingram.rcli.kitty.protocol

import codes.ingram.rcli.core.surface.TextScale
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class KittyTextSizingEncoderTest {

  @Test
  fun textSizeSpec_invalidParameters_throwsIllegalArgument() {
    assertThrows<IllegalArgumentException> { TextSizeSpec(scale = 0) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(scale = 8) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(width = -1) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(width = 8) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = -1, denominator = 2) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = 16, denominator = 15) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = 0, denominator = 2) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = 2, denominator = 0) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = 2, denominator = 2) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = 3, denominator = 2) }
    assertThrows<IllegalArgumentException> { TextSizeSpec(numerator = 1, denominator = 16) }
    assertThrows<IllegalArgumentException> {
      KittyTextSizingEncoder.quantize(TextScale(1.5f), maxDenominator = 1)
    }
    assertThrows<IllegalArgumentException> {
      KittyTextSizingEncoder.quantize(TextScale(1.5f), maxDenominator = 16)
    }
  }

  @Test
  fun quantize_normalAndIntegerScales_returnsExactIntegerSpecsAndClampsExtremes() {
    assertThat(KittyTextSizingEncoder.quantize(TextScale.NORMAL)).isEqualTo(TextSizeSpec.NORMAL)
    assertThat(KittyTextSizingEncoder.quantize(TextScale(2f))).isEqualTo(TextSizeSpec(scale = 2))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(7f))).isEqualTo(TextSizeSpec(scale = 7))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(Float.MAX_VALUE)))
      .isEqualTo(TextSizeSpec(scale = 7))

    assertThat(KittyTextSizingEncoder.quantize(TextScale(0.5f), allowFractional = false))
      .isEqualTo(TextSizeSpec(scale = 1))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(1.6f), allowFractional = false))
      .isEqualTo(TextSizeSpec(scale = 2))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(Float.MAX_VALUE), allowFractional = false))
      .isEqualTo(TextSizeSpec(scale = 7))
  }

  @Test
  fun quantize_fractionalScales_picksReducedFractionsAndDeterministicTies() {
    assertThat(KittyTextSizingEncoder.quantize(TextScale(0.5f)))
      .isEqualTo(TextSizeSpec(scale = 1, numerator = 1, denominator = 2))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(0.75f)))
      .isEqualTo(TextSizeSpec(scale = 1, numerator = 3, denominator = 4))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(1.5f)))
      .isEqualTo(TextSizeSpec(scale = 2, numerator = 3, denominator = 4))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(2.5f)))
      .isEqualTo(TextSizeSpec(scale = 3, numerator = 5, denominator = 6))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(0.001f)))
      .isEqualTo(TextSizeSpec(scale = 1, numerator = 1, denominator = 15))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(0.001f), maxDenominator = 7))
      .isEqualTo(TextSizeSpec(scale = 1, numerator = 1, denominator = 7))
    assertThat(KittyTextSizingEncoder.quantize(TextScale(1.01f))).isEqualTo(TextSizeSpec.NORMAL)
  }

  @Test
  fun encode_normalScaleAndZeroWidth_returnsPlainTextWithoutOsc66() {
    val encoded = KittyTextSizingEncoder.encode("Hello World", TextScale.NORMAL)
    assertThat(encoded).isEqualTo("Hello World")
    assertThat(encoded).doesNotContain("\u001b]66;")
  }

  @Test
  fun encode_emptyOrControlOnlyText_returnsEmptyString() {
    assertThat(KittyTextSizingEncoder.encode("", TextSizeSpec(scale = 3))).isEmpty()
    assertThat(KittyTextSizingEncoder.encode("", TextSizeSpec.NORMAL)).isEmpty()
    assertThat(
        KittyTextSizingEncoder.encode(
          "\u001b\u0007\u009c\u0000\r\n\u007f",
          TextSizeSpec(scale = 2),
        ),
      )
      .isEmpty()
  }

  @Test
  fun encode_integerAndFractionalSpecs_emitsCanonicalMetadataAndOmitsDefaults() {
    assertThat(KittyTextSizingEncoder.encode("Title", TextScale(2f)))
      .isEqualTo("\u001b]66;s=2;Title\u001b\\")
    assertThat(KittyTextSizingEncoder.encode("Max", TextScale(7f)))
      .isEqualTo("\u001b]66;s=7;Max\u001b\\")
    assertThat(KittyTextSizingEncoder.encode("Half", TextScale(0.5f)))
      .isEqualTo("\u001b]66;n=1:d=2;Half\u001b\\")
    assertThat(KittyTextSizingEncoder.encode("Mid", TextScale(1.5f)))
      .isEqualTo("\u001b]66;s=2:n=3:d=4;Mid\u001b\\")

    val alignedFractional =
      TextSizeSpec(
        scale = 2,
        numerator = 3,
        denominator = 4,
        width = 3,
        verticalAlign = TextSizingAlign.END,
        horizontalAlign = TextSizingAlign.CENTER,
      )
    assertThat(KittyTextSizingEncoder.encode("Sub", alignedFractional))
      .isEqualTo("\u001b]66;s=2:w=3:n=3:d=4:v=1:h=2;Sub\u001b\\")

    // Width-only on scale=1 omits s=1.
    assertThat(KittyTextSizingEncoder.encode("🐈", TextSizeSpec(scale = 1, width = 2)))
      .isEqualTo("\u001b]66;w=2;🐈\u001b\\")

    // Negative control: alignment keys MUST be omitted when spec is non-fractional.
    val nonFractionalAligned =
      TextSizeSpec(
        scale = 3,
        verticalAlign = TextSizingAlign.CENTER,
        horizontalAlign = TextSizingAlign.END,
      )
    assertThat(KittyTextSizingEncoder.encode("Big", nonFractionalAligned))
      .isEqualTo("\u001b]66;s=3;Big\u001b\\")
  }

  @Test
  fun encode_controlCharsAndUnpairedSurrogates_sanitizesWithoutEscapeBreakout() {
    val malicious = "A\u001b\\B\u0007C\u009cD\u0000E\r\nF\u007fG\uD83DH\uDC08I🐈J"
    val encoded = KittyTextSizingEncoder.encode(malicious, TextSizeSpec(scale = 2))

    assertThat(encoded).isEqualTo("\u001b]66;s=2;A\\BCDEFG\uFFFDH\uFFFDI🐈J\u001b\\")
    val payload = encoded.removePrefix("\u001b]66;s=2;").removeSuffix("\u001b\\")
    assertThat(payload.codePoints().anyMatch { Character.isISOControl(it) }).isFalse()
  }

  @Test
  fun encode_multiByteTextExceeding4096Utf8Bytes_chunksOnCodePointBoundaries() {
    // 1400 * 3-byte CJK = 4200 UTF-8 bytes -> splits into 1365 chars (4095B) + 35 chars (105B).
    val cjk = "中".repeat(1400)
    val encodedCjk = KittyTextSizingEncoder.encode(cjk, TextSizeSpec(scale = 2))
    val cjkChunks = extractOsc66Payloads(encodedCjk, "s=2")
    assertThat(cjkChunks).hasSize(2)
    assertThat(cjkChunks[0].toByteArray(Charsets.UTF_8).size).isEqualTo(4095)
    assertThat(cjkChunks[1].toByteArray(Charsets.UTF_8).size).isEqualTo(105)
    assertThat(cjkChunks.joinToString("")).isEqualTo(cjk)

    // 1100 * 4-byte emoji = 4400 UTF-8 bytes -> splits into 1024 emoji (4096B) + 76 emoji (304B).
    val emoji = "🐈".repeat(1100)
    val encodedEmoji = KittyTextSizingEncoder.encode(emoji, TextSizeSpec(scale = 2))
    val emojiChunks = extractOsc66Payloads(encodedEmoji, "s=2")
    assertThat(emojiChunks).hasSize(2)
    assertThat(emojiChunks[0].toByteArray(Charsets.UTF_8).size).isEqualTo(4096)
    assertThat(emojiChunks[1].toByteArray(Charsets.UTF_8).size).isEqualTo(304)
    assertThat(emojiChunks.joinToString("")).isEqualTo(emoji)

    // Negative control: explicit width > 0 rejects > 4096 UTF-8 bytes.
    assertThrows<IllegalArgumentException> {
      KittyTextSizingEncoder.encode("a".repeat(4097), TextSizeSpec(scale = 2, width = 4))
    }
  }

  private fun extractOsc66Payloads(wire: String, expectedMeta: String): List<String> {
    val prefix = "\u001b]66;$expectedMeta;"
    val payloads = mutableListOf<String>()
    var cursor = 0
    while (cursor < wire.length) {
      assertThat(wire.startsWith(prefix, cursor)).isTrue()
      val end = wire.indexOf("\u001b\\", cursor + prefix.length)
      assertThat(end).isGreaterThan(cursor)
      payloads.add(wire.substring(cursor + prefix.length, end))
      cursor = end + 2
    }
    return payloads
  }
}
