package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.TerminalColor
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class AnsiColorQuantizerTest {
  @Test
  fun quantize_defaultColorAllLevels_returnsDefault() {
    for (level in AnsiLevel.entries) {
      assertThat(AnsiColorQuantizer.quantize(TerminalColor.Default, level))
        .isEqualTo(QuantizedColor.Default)
    }
  }

  @Test
  fun quantize_ansiLevelNone_mapsRgbToDefault() {
    val samples =
      listOf(
        TerminalColor.Rgb.of(0, 0, 0),
        TerminalColor.Rgb.of(255, 128, 64),
        TerminalColor.Rgb.of(255, 255, 255),
      )
    for (color in samples) {
      assertThat(AnsiColorQuantizer.quantize(color, AnsiLevel.NONE))
        .isEqualTo(QuantizedColor.Default)
    }
  }

  @Test
  fun quantize_trueColorLevel_preservesExactRgbChannels() {
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(0, 0, 0), AnsiLevel.TRUECOLOR))
      .isEqualTo(QuantizedColor.TrueColor(0, 0, 0))
    assertThat(
        AnsiColorQuantizer.quantize(
          TerminalColor.Rgb.of(12, 34, 56, alpha = 128),
          AnsiLevel.TRUECOLOR,
        ),
      )
      .isEqualTo(QuantizedColor.TrueColor(12, 34, 56))
    assertThat(
        AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(255, 255, 255), AnsiLevel.TRUECOLOR),
      )
      .isEqualTo(QuantizedColor.TrueColor(255, 255, 255))
  }

  @Test
  fun quantize_ansi256Boundaries_matchesExactCubeAndGrayscaleIndices() {
    val cases =
      listOf(
        Triple(0, 0, 0) to 16,
        Triple(255, 255, 255) to 231,
        Triple(128, 128, 128) to 244,
        Triple(8, 8, 8) to 232,
        Triple(238, 238, 238) to 255,
        Triple(95, 135, 175) to 67,
        Triple(95, 95, 95) to 59,
      )
    for ((rgb, expectedIndex) in cases) {
      val color = TerminalColor.Rgb.of(rgb.first, rgb.second, rgb.third)
      assertThat(AnsiColorQuantizer.quantize(color, AnsiLevel.ANSI256))
        .isEqualTo(QuantizedColor.Ansi256(expectedIndex))
    }
  }

  @Test
  fun quantize_ansi256GrayVsCubeCompetition_picksCloserAndBreaksTiesToCube() {
    // Exact tie: (4,4,4) is distance 48 from cube (0,0,0) [16] and grayscale (8,8,8) [232].
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(4, 4, 4), AnsiLevel.ANSI256))
      .isEqualTo(QuantizedColor.Ansi256(16))
    // Closer to grayscale (8,8,8) [dist=27] than cube (0,0,0) [dist=75].
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(5, 5, 5), AnsiLevel.ANSI256))
      .isEqualTo(QuantizedColor.Ansi256(232))
    // Near-gray (126,130,128) is closer to grayscale 244 (128,128,128) [dist=8] than cube
    // (135,135,135).
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(126, 130, 128), AnsiLevel.ANSI256))
      .isEqualTo(QuantizedColor.Ansi256(244))
    // Pure saturated red maps into cube (16 + 36*5 = 196), never grayscale.
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(255, 0, 0), AnsiLevel.ANSI256))
      .isEqualTo(QuantizedColor.Ansi256(196))
  }

  @Test
  fun quantize_ansi16ExactPaletteAndMidtones_picksNearestPaletteIndex() {
    val palette =
      listOf(
        Triple(0, 0, 0),
        Triple(128, 0, 0),
        Triple(0, 128, 0),
        Triple(128, 128, 0),
        Triple(0, 0, 128),
        Triple(128, 0, 128),
        Triple(0, 128, 128),
        Triple(192, 192, 192),
        Triple(128, 128, 128),
        Triple(255, 0, 0),
        Triple(0, 255, 0),
        Triple(255, 255, 0),
        Triple(0, 0, 255),
        Triple(255, 0, 255),
        Triple(0, 255, 255),
        Triple(255, 255, 255),
      )
    palette.forEachIndexed { index, (r, g, b) ->
      assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(r, g, b), AnsiLevel.ANSI16))
        .isEqualTo(QuantizedColor.Ansi16(index))
    }

    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(240, 10, 10), AnsiLevel.ANSI16))
      .isEqualTo(QuantizedColor.Ansi16(9))
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(100, 0, 0), AnsiLevel.ANSI16))
      .isEqualTo(QuantizedColor.Ansi16(1))
    assertThat(AnsiColorQuantizer.quantize(TerminalColor.Rgb.of(165, 165, 165), AnsiLevel.ANSI16))
      .isEqualTo(QuantizedColor.Ansi16(7))
  }

  @Test
  fun sgrParams_allQuantizedVariants_formatsFgAndBgCorrectly() {
    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.Default)).isEqualTo("39")
    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.Default)).isEqualTo("49")

    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.Ansi16(0))).isEqualTo("30")
    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.Ansi16(7))).isEqualTo("37")
    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.Ansi16(8))).isEqualTo("90")
    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.Ansi16(15))).isEqualTo("97")

    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.Ansi16(0))).isEqualTo("40")
    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.Ansi16(7))).isEqualTo("47")
    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.Ansi16(8))).isEqualTo("100")
    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.Ansi16(15))).isEqualTo("107")

    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.Ansi256(67))).isEqualTo("38;5;67")
    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.Ansi256(244))).isEqualTo("48;5;244")

    assertThat(AnsiColorQuantizer.fgSgrParam(QuantizedColor.TrueColor(1, 2, 3)))
      .isEqualTo("38;2;1;2;3")
    assertThat(AnsiColorQuantizer.bgSgrParam(QuantizedColor.TrueColor(255, 128, 0)))
      .isEqualTo("48;2;255;128;0")
  }

  @Test
  fun quantizedColor_outOfRangeComponents_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { QuantizedColor.Ansi16(-1) }
    assertFailsWith<IllegalArgumentException> { QuantizedColor.Ansi16(16) }
    assertFailsWith<IllegalArgumentException> { QuantizedColor.Ansi256(-1) }
    assertFailsWith<IllegalArgumentException> { QuantizedColor.Ansi256(256) }
    assertFailsWith<IllegalArgumentException> { QuantizedColor.TrueColor(-1, 0, 0) }
    assertFailsWith<IllegalArgumentException> { QuantizedColor.TrueColor(0, 256, 0) }
    assertFailsWith<IllegalArgumentException> { QuantizedColor.TrueColor(0, 0, 256) }
  }
}
