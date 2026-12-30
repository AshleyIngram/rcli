package codes.ingram.rcli.app

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.terminal
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.validate
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import com.github.ajalt.clikt.parameters.types.path
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Deterministic headless single-frame render subcommand (`rcli render <file.rc>`), emitting
 * Standard ANSI, Kitty Hybrid wire streams, or plain text to stdout or `--out`.
 */
public class RenderCommand : CliktCommand(name = "render") {
  private val file: Path by
    argument(name = "file", help = "Path to a RemoteCompose .rc document")
      .path(mustExist = true, canBeDir = false, mustBeReadable = true)

  private val profileName: String by
    option("--profile", help = "Render profile (standard, kitty, or plain)")
      .choice("standard", "kitty", "plain", ignoreCase = true)
      .default("standard")

  private val cols: Int by
    option("--cols", help = "Viewport width in terminal columns")
      .int()
      .default(DEFAULT_COLS)
      .validate { require(it > 0) { "--cols must be > 0, was $it" } }

  private val rows: Int by
    option("--rows", help = "Viewport height in terminal rows")
      .int()
      .default(DEFAULT_ROWS)
      .validate { require(it > 0) { "--rows must be > 0, was $it" } }

  private val timeMs: Long by
    option("--time-ms", help = "Fixed document clock timestamp in milliseconds")
      .long()
      .default(0L)
      .validate { require(it >= 0L) { "--time-ms must be >= 0, was $it" } }

  private val themeName: String by
    option("--theme", help = "Terminal color theme (dark or light)")
      .choice("dark", "light", ignoreCase = true)
      .default("dark")

  private val outPath: Path? by
    option("--out", help = "Write rendered output to a file instead of stdout")
      .path(canBeDir = false)

  private val rawVars: List<String> by
    option(
        "--var",
        help = "Override a named variable (name=value, or name=str:|int:|long:|float:|bool:value)",
      )
      .multiple()

  private val rawColors: List<String> by
    option("--color", help = "Override a named color variable (name=#RRGGBB or name=#AARRGGBB)")
      .multiple()

  override fun help(context: Context): String =
    "Render a single deterministic frame of a RemoteCompose (.rc) document headlessly."

  override fun run() {
    val overrides = parseVariableOverrides(rawVars, rawColors)
    val bytes = readDocumentBytes(file)
    val renderProfile = RenderProfile.fromCliValue(profileName)
    val theme = resolveTheme(themeName)
    val clock = ManualRemoteClock(initialMillis = 0L)
    val player = createRenderPlayer(renderProfile, clock)
    val rendered =
      try {
        val viewport = EmbeddedViewport.of(columns = cols, rows = rows)
        withDebugOutputOnStderr {
          player.openEmbeddedView(viewport = viewport, initialTheme = theme).use { view ->
            for ((name, value) in overrides) {
              view.setVariable(name, value)
            }
            view.loadDocument(bytes)
            clock.setMillis(timeMs)
            when (renderProfile) {
              RenderProfile.PLAIN -> formatPlainGrid(view.renderFrame().frame.grid)
              RenderProfile.STANDARD,
              RenderProfile.KITTY -> view.renderFullWire()
            }
          }
        }
      } catch (e: IllegalArgumentException) {
        throw cliError(
          message = "Failed to render '$file': ${e.message}",
          cause = e,
        )
      }

    val destination = outPath
    if (destination != null) {
      writeOutputFile(destination, rendered)
    } else {
      val text = if (renderProfile == RenderProfile.PLAIN) "$rendered\n" else rendered
      terminal.rawPrint(text)
    }
  }

  private fun writeOutputFile(destination: Path, content: String) {
    try {
      destination.parent?.let { Files.createDirectories(it) }
      Files.writeString(destination, content, StandardCharsets.UTF_8)
    } catch (e: IOException) {
      val reason = e.message ?: e.javaClass.simpleName
      throw cliError(message = "Failed to write output to '$destination': $reason", cause = e)
    }
  }

  private companion object {
    private const val DEFAULT_COLS: Int = 80
    private const val DEFAULT_ROWS: Int = 24
  }
}

private enum class RenderProfile {
  STANDARD,
  KITTY,
  PLAIN;

  companion object {
    fun fromCliValue(value: String): RenderProfile =
      when (value.lowercase()) {
        "kitty" -> KITTY
        "plain" -> PLAIN
        else -> STANDARD
      }
  }
}

private fun createRenderPlayer(profile: RenderProfile, clock: ManualRemoteClock): RcliPlayer =
  when (profile) {
    RenderProfile.KITTY -> createKittyPlayer(clock)
    RenderProfile.PLAIN -> RcliPlayer.standard(ansiLevel = AnsiLevel.NONE, clock = clock)
    RenderProfile.STANDARD -> RcliPlayer.standard(clock = clock)
  }

private fun resolveTheme(name: String): TerminalTheme =
  when (name.lowercase()) {
    "light" -> TerminalTheme.LIGHT
    else -> TerminalTheme.DARK
  }
