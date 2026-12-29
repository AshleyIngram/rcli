package codes.ingram.rcli.app

import codes.ingram.rcli.lib.RcliTerminalApp
import codes.ingram.rcli.lib.RcliTerminalAppConfig
import codes.ingram.rcli.tty.FrameScheduler
import codes.ingram.rcli.tty.TerminalBackend
import codes.ingram.rcli.tty.TerminalCapabilities
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.validate
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.path
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

/**
 * Interactive terminal player subcommand (`rcli play <file.rc>`) backed by [RcliTerminalApp],
 * supporting auto/standard/kitty profiles, fullscreen or inline modes, FPS/theme overrides, a live
 * `Ctrl+D` debug HUD toggle, and clean exit via `Esc`, `Ctrl+Q`, or `Ctrl+C`.
 */
public class PlayCommand(
  private val backendProvider: () -> TerminalBackend? = { null },
  private val capabilitiesOverride: TerminalCapabilities? = null,
) : CliktCommand(name = "play") {
  private val file: Path by
    argument(name = "file", help = "Path to a RemoteCompose .rc document")
      .path(mustExist = true, canBeDir = false, mustBeReadable = true)

  private val profileName: String by
    option("--profile", help = "Terminal profile (auto, standard, or kitty)")
      .choice("auto", "standard", "kitty", ignoreCase = true)
      .default("auto")

  private val inline: Boolean by
    option("--inline", help = "Render inline at the current cursor instead of alternate screen")
      .flag()

  private val rows: Int? by
    option("--rows", help = "Inline viewport height in terminal rows").int().validate {
      require(it > 0) { "--rows must be > 0, was $it" }
    }

  private val fps: Int? by
    option("--fps", help = "Target frame rate cap (1..${FrameScheduler.MAX_TARGET_FPS})")
      .int()
      .validate {
        require(it in 1..FrameScheduler.MAX_TARGET_FPS) {
          "--fps must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $it"
        }
      }

  private val themeName: String by
    option("--theme", help = "Terminal color theme (auto, light, or dark)")
      .choice("auto", "light", "dark", ignoreCase = true)
      .default("auto")

  private val debugHud: Boolean by
    option("--debug-hud", help = "Start with the compact debug HUD overlay enabled").flag()

  override fun help(context: Context): String =
    "Play a RemoteCompose (.rc) document interactively in the terminal."

  override fun run() {
    val bytes = readDocumentBytes(file)
    val hudEnabled = AtomicBoolean(debugHud)
    val config =
      RcliTerminalAppConfig(
        mode = resolveSessionMode(inline = inline, rows = rows),
        rendererFactory =
          createInteractiveRendererFactory(
            profileChoice = profileName,
            hudEnabled = hudEnabled,
            statusLabel = { file.fileName?.toString() ?: file.toString() },
          ),
        capabilities = capabilitiesOverride,
        initialTheme = resolveOptionalTheme(themeName),
        targetFpsOverride = fps,
      )
    try {
      RcliTerminalApp(config = config, backend = backendProvider()).use { app ->
        runBlocking {
          app.run(
            initialDocument = bytes,
            onKeyIntercept = { key -> handleInteractiveKey(key, app, hudEnabled) },
          )
        }
      }
    } catch (e: IllegalArgumentException) {
      throw cliError(message = "Failed to play '$file': ${e.message}", cause = e)
    } catch (e: IOException) {
      throw cliError(
        message = "Terminal I/O error playing '$file': ${e.message ?: e.javaClass.simpleName}",
        cause = e,
      )
    }
  }
}
