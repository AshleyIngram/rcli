package codes.ingram.rcli.demos

import codes.ingram.rcli.core.profile.TerminalTheme
import java.util.Locale

/** Parsed command-line options for the `:rcli-demos` interactive runner. */
internal data class DemosOptions(
  val demoId: String? = null,
  val theme: TerminalTheme? = null,
  val profile: DemosProfileMode = DemosProfileMode.AUTO,
  val listDemos: Boolean = false,
  val showHelp: Boolean = false,
)

/** Structured outcome of parsing CLI arguments via [DemosCliArgs.parse]. */
internal sealed interface DemosParseResult {
  data class Success(val options: DemosOptions) : DemosParseResult

  data class Error(val message: String) : DemosParseResult
}

/** Command-line argument parser and usage formatter for `rcli-demos`. */
internal object DemosCliArgs {
  fun parse(args: Array<String>): DemosParseResult {
    var options = DemosOptions()
    var index = 0
    while (index < args.size) {
      when (val step = parseStep(args, index, options)) {
        is ParseStep.Advance -> {
          options = step.options
          index = step.nextIndex
        }
        is ParseStep.Fail -> return DemosParseResult.Error(step.message)
      }
    }
    return DemosParseResult.Success(options)
  }

  fun usageText(): String =
    """
    Usage: rcli-demos [OPTIONS]

    Interactive RemoteCompose terminal demo browser.

    Options:
      --demo <id>                        Launch directly into a demo or category ID
      --theme <light|dark>               Force initial theme (default: auto-detect)
      --profile <auto|standard|kitty>    Select terminal profile (default: auto)
      -l, --list                         List all available category and demo IDs and exit
      -h, --help                         Show this help message and exit

    Keybindings:
      Up/Down, j/k, Tab     Move menu selection
      Enter, Space, Right   Open selected category or demo
      Esc, Backspace, Left  Navigate back (Esc exits fullscreen demo)
      t                     Toggle Light/Dark theme live
      p                     Toggle Standard/Kitty profile live
      q (menu), Ctrl+Q/C    Quit
    """
      .trimIndent()

  private sealed interface ParseStep {
    data class Advance(val options: DemosOptions, val nextIndex: Int) : ParseStep

    data class Fail(val message: String) : ParseStep
  }

  private fun parseStep(args: Array<String>, index: Int, current: DemosOptions): ParseStep {
    val arg = args[index]
    return when {
      arg == "-h" || arg == "--help" -> ParseStep.Advance(current.copy(showHelp = true), index + 1)
      arg == "-l" || arg == "--list" -> ParseStep.Advance(current.copy(listDemos = true), index + 1)
      arg == "--demo" || arg.startsWith("--demo=") -> parseDemoFlag(args, index, current)
      arg == "--theme" || arg.startsWith("--theme=") -> parseThemeFlag(args, index, current)
      arg == "--profile" || arg.startsWith("--profile=") -> parseProfileFlag(args, index, current)
      arg.startsWith("-") -> ParseStep.Fail("Unknown option: $arg")
      else -> ParseStep.Fail("Unexpected argument: $arg")
    }
  }

  private fun parseDemoFlag(args: Array<String>, index: Int, current: DemosOptions): ParseStep {
    val extracted = extractFlagValue(args, index, "--demo")
    return if (extracted == null) {
      ParseStep.Fail("Missing value for --demo")
    } else {
      ParseStep.Advance(current.copy(demoId = extracted.first), extracted.second)
    }
  }

  private fun parseThemeFlag(args: Array<String>, index: Int, current: DemosOptions): ParseStep {
    val extracted =
      extractFlagValue(args, index, "--theme") ?: return ParseStep.Fail("Missing value for --theme")
    val parsed =
      parseTheme(extracted.first)
        ?: return ParseStep.Fail(
          "Invalid value for --theme: '${extracted.first}' (expected 'light' or 'dark')",
        )
    return ParseStep.Advance(current.copy(theme = parsed), extracted.second)
  }

  private fun parseProfileFlag(args: Array<String>, index: Int, current: DemosOptions): ParseStep {
    val extracted =
      extractFlagValue(args, index, "--profile")
        ?: return ParseStep.Fail("Missing value for --profile")
    val parsed =
      parseProfile(extracted.first)
        ?: return ParseStep.Fail(
          "Invalid value for --profile: '${extracted.first}' " +
            "(expected 'auto', 'standard', or 'kitty')",
        )
    return ParseStep.Advance(current.copy(profile = parsed), extracted.second)
  }

  private fun extractFlagValue(args: Array<String>, index: Int, flag: String): Pair<String, Int>? {
    val arg = args[index]
    if (arg == flag) {
      val value = args.getOrNull(index + 1) ?: return null
      return if (value.isBlank() || value.startsWith("-")) null else value to (index + 2)
    }
    val value = arg.substringAfter('=')
    return if (value.isBlank()) null else value to (index + 1)
  }

  private fun parseTheme(raw: String): TerminalTheme? =
    when (raw.lowercase(Locale.ROOT)) {
      "light" -> TerminalTheme.LIGHT
      "dark" -> TerminalTheme.DARK
      else -> null
    }

  private fun parseProfile(raw: String): DemosProfileMode? =
    when (raw.lowercase(Locale.ROOT)) {
      "auto" -> DemosProfileMode.AUTO
      "standard" -> DemosProfileMode.STANDARD
      "kitty" -> DemosProfileMode.KITTY
      else -> null
    }
}
