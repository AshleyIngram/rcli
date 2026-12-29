package codes.ingram.rcli.demos

import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class DemosCliArgsTest {

  @Test
  fun parse_emptyArgs_returnsDefaultOptions() {
    val result = DemosCliArgs.parse(emptyArray())
    assertThat(result).isEqualTo(DemosParseResult.Success(DemosOptions()))
  }

  @Test
  fun parse_helpFlags_setsShowHelpTrue() {
    assertThat(DemosCliArgs.parse(arrayOf("--help")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(showHelp = true)))
    assertThat(DemosCliArgs.parse(arrayOf("-h")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(showHelp = true)))
    assertThat(DemosCliArgs.parse(arrayOf("--demo", "layouts", "--help")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(demoId = "layouts", showHelp = true)))
  }

  @Test
  fun parse_demoFlagSpaceAndEquals_setsDemoId() {
    assertThat(DemosCliArgs.parse(arrayOf("--demo", "layouts")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(demoId = "layouts")))
    assertThat(DemosCliArgs.parse(arrayOf("--demo=interactivity-counter-buttons")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(demoId = "interactivity-counter-buttons")))
  }

  @Test
  fun parse_themeFlagCaseInsensitive_setsLightOrDark() {
    assertThat(DemosCliArgs.parse(arrayOf("--theme", "light")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(theme = TerminalTheme.LIGHT)))
    assertThat(DemosCliArgs.parse(arrayOf("--theme=LIGHT")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(theme = TerminalTheme.LIGHT)))
    assertThat(DemosCliArgs.parse(arrayOf("--theme", "Dark")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(theme = TerminalTheme.DARK)))
    assertThat(DemosCliArgs.parse(arrayOf("--theme=dark")))
      .isEqualTo(DemosParseResult.Success(DemosOptions(theme = TerminalTheme.DARK)))
  }

  @Test
  fun parse_combinedFlags_setsAllOptions() {
    assertThat(DemosCliArgs.parse(arrayOf("--demo", "themes-adaptive", "--theme=light")))
      .isEqualTo(
        DemosParseResult.Success(
          DemosOptions(demoId = "themes-adaptive", theme = TerminalTheme.LIGHT),
        ),
      )
  }

  @Test
  fun parse_missingFlagValues_returnsError() {
    val cases =
      listOf(
        arrayOf("--demo"),
        arrayOf("--demo="),
        arrayOf("--demo", "   "),
        arrayOf("--demo", "--theme", "dark"),
        arrayOf("--theme"),
        arrayOf("--theme="),
        arrayOf("--theme", "   "),
        arrayOf("--theme", "--demo", "layouts"),
      )
    for (args in cases) {
      val result = DemosCliArgs.parse(args)
      assertThat(result).isInstanceOf(DemosParseResult.Error::class.java)
      assertThat((result as DemosParseResult.Error).message).contains("Missing value")
    }
  }

  @Test
  fun parse_invalidThemeUnknownFlagAndPositional_returnsError() {
    val invalidTheme = DemosCliArgs.parse(arrayOf("--theme", "solarized"))
    assertThat(invalidTheme).isInstanceOf(DemosParseResult.Error::class.java)
    assertThat((invalidTheme as DemosParseResult.Error).message).contains("Invalid value")

    val invalidThemeEq = DemosCliArgs.parse(arrayOf("--theme=sepia"))
    assertThat(invalidThemeEq).isInstanceOf(DemosParseResult.Error::class.java)
    assertThat((invalidThemeEq as DemosParseResult.Error).message).contains("Invalid value")

    val unknownLong = DemosCliArgs.parse(arrayOf("--unknown"))
    assertThat(unknownLong).isInstanceOf(DemosParseResult.Error::class.java)
    assertThat((unknownLong as DemosParseResult.Error).message).contains("Unknown option")

    val unknownShort = DemosCliArgs.parse(arrayOf("-x"))
    assertThat(unknownShort).isInstanceOf(DemosParseResult.Error::class.java)
    assertThat((unknownShort as DemosParseResult.Error).message).contains("Unknown option")

    val positional = DemosCliArgs.parse(arrayOf("layouts"))
    assertThat(positional).isInstanceOf(DemosParseResult.Error::class.java)
    assertThat((positional as DemosParseResult.Error).message).contains("Unexpected argument")
  }
}
