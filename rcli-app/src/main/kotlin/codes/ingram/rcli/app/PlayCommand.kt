package codes.ingram.rcli.app

import androidx.compose.remote.core.SystemClock
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import codes.ingram.rcli.lib.RcliTerminalApp
import codes.ingram.rcli.lib.RcliTerminalAppConfig
import codes.ingram.rcli.tty.FrameScheduler
import codes.ingram.rcli.tty.TerminalBackend
import codes.ingram.rcli.tty.TerminalCapabilities
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.validate
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import com.github.ajalt.clikt.parameters.types.path
import com.github.ajalt.clikt.parameters.types.restrictTo
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

/**
 * Interactive terminal player subcommand (`rcli play <file.rc>`) backed by [RcliTerminalApp],
 * supporting auto/standard/kitty profiles, fullscreen or inline modes, FPS/theme overrides, a live
 * `Ctrl+D` debug HUD toggle, and clean exit via `Esc`, `Ctrl+Q`, or `Ctrl+C`.
 *
 * With `--pipe` it needs no terminal: it writes inline frames to standard output and reads no
 * input, so the output can go through a pipe, a file, or a network response.
 */
public class PlayCommand(
  private val backendProvider: () -> TerminalBackend? = { null },
  private val capabilitiesOverride: TerminalCapabilities? = null,
  private val pipeOutput: () -> OutputStream = { FileOutputStream(FileDescriptor.out) },
) : CliktCommand(name = "play") {
  private val file: Path by
    argument(name = "file", help = "Path to a RemoteCompose .rc document")
      .path(mustExist = true, canBeDir = false, mustBeReadable = true)

  private val profileName: String by
    option(
        "--profile",
        help = "Terminal profile (auto, standard, or kitty); auto is standard with --pipe",
      )
      .choice("auto", "standard", "kitty", ignoreCase = true)
      .default("auto")

  private val inline: Boolean by
    option("--inline", help = "Render inline at the current cursor instead of alternate screen")
      .flag()

  private val pipe: Boolean by
    option("--pipe", help = "Write inline frames to stdout without a terminal, reading no input")
      .flag()

  private val animateSeconds: Int? by
    option("--animate", help = "With --pipe, play for this many seconds, not a single frame")
      .int()
      .restrictTo(1..MAX_ANIMATE_SECONDS)

  private val timeMs: Long? by
    option("--time-ms", help = "With --pipe, fixed document clock timestamp in milliseconds")
      .long()
      .validate { require(it >= 0L) { "--time-ms must be >= 0, was $it" } }

  private val cols: Int? by
    option("--cols", help = "With --pipe, picture width in terminal columns (default: 80)")
      .int()
      .restrictTo(1..MAX_PIPE_CELLS)

  private val rows: Int? by
    option("--rows", help = "Viewport height in terminal rows with --inline or --pipe")
      .int()
      .validate {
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
    "Play a RemoteCompose (.rc) document in the terminal, or with --pipe to any output."

  override fun run() {
    checkPipeOptions()
    val overrides = parseVariableOverrides(rawVars, rawColors)
    val bytes = readDocumentBytes(file)
    if (pipe) playToPipe(bytes, overrides) else playInTerminal(bytes, overrides)
  }

  private fun checkPipeOptions() {
    val problem = if (pipe) findPipeOptionProblem() else findTerminalOptionProblem()
    if (problem != null) throw UsageError(problem)
  }

  private fun findPipeOptionProblem(): String? =
    when {
      inline || debugHud -> "--pipe cannot be combined with --inline or --debug-hud"
      (rows ?: 0) > MAX_PIPE_CELLS -> "--rows must be at most $MAX_PIPE_CELLS with --pipe"
      animateSeconds != null && timeMs != null ->
        "--time-ms cannot be combined with --animate in --pipe mode"
      animateSeconds == null && fps != null -> "--fps with --pipe requires --animate"
      else -> null
    }

  private fun findTerminalOptionProblem(): String? =
    when {
      animateSeconds != null || cols != null || timeMs != null ->
        "--animate, --cols, and --time-ms need --pipe"
      !inline && rows != null -> "--rows requires --inline or --pipe"
      else -> null
    }

  private fun playToPipe(bytes: ByteArray, overrides: Map<String, Any>) {
    val fixedTime = timeMs
    val manualClock = if (fixedTime != null) ManualRemoteClock(initialMillis = 0L) else null
    val clock = manualClock ?: SystemClock()
    val player =
      if (profileName.equals("kitty", ignoreCase = true)) createKittyPlayer(clock)
      else RcliPlayer.standard(clock = clock)
    val playbackConfig =
      PipedPlaybackConfig(
        viewport =
          EmbeddedViewport.of(
            columns = cols ?: DEFAULT_PIPE_COLS,
            rows = rows ?: DEFAULT_INLINE_ROWS,
            inlineMode = true,
          ),
        theme = resolveOptionalTheme(themeName) ?: TerminalTheme.UNKNOWN,
        seconds = animateSeconds ?: 0,
        fps = fps ?: DEFAULT_PIPE_FPS,
        variableOverrides = overrides,
      )
    try {
      PipedPlayback(
          player = player,
          config = playbackConfig,
          stream = pipeOutput(),
          clock = clock,
          onDocumentLoaded = {
            if (manualClock != null && fixedTime != null) {
              manualClock.setMillis(fixedTime)
            }
          },
        )
        .play(bytes)
    } catch (e: IllegalArgumentException) {
      throw cliError(message = "Failed to play '$file': ${e.message}", cause = e)
    } catch (e: IOException) {
      throw cliError(message = "Could not write '$file': ${e.message}", cause = e)
    }
  }

  private fun playInTerminal(bytes: ByteArray, overrides: Map<String, Any>) {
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
        for ((name, value) in overrides) {
          app.setVariableOverride(name, value)
        }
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

  private companion object {
    private const val DEFAULT_PIPE_COLS: Int = 80
    private const val DEFAULT_PIPE_FPS: Int = 10
    private const val MAX_PIPE_CELLS: Int = 1000
    private const val MAX_ANIMATE_SECONDS: Int = 3600
  }
}
