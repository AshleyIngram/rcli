package codes.ingram.rcli.app

import androidx.compose.remote.core.SystemClock
import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.path
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path

/**
 * Bidirectional NDJSON + binary-framed streaming server subcommand (`rcli stream`), wiring
 * `:rcli-lib`'s `StreamProtocol` over stdio or a Unix domain socket (`--socket`).
 */
public class StreamCommand(
  private val input: InputStream = System.`in`,
  private val output: OutputStream = System.out,
  private val acceptSingleConnection: Boolean = false,
  private val envLookup: (String) -> String? = System::getenv,
) : CliktCommand(name = "stream") {
  private val socketPath: Path? by
    option("--socket", help = "Bind and serve over a Unix domain socket path instead of stdio")
      .path(canBeDir = false)

  private val profileName: String by
    option("--profile", help = "Terminal profile (auto, standard, or kitty)")
      .choice("auto", "standard", "kitty", ignoreCase = true)
      .default("auto")

  private val inline: Boolean by
    option("--inline", help = "Emit frames in inline mode using relative cursor movement").flag()

  override fun help(context: Context): String =
    "Serve bidirectional NDJSON/binary RemoteCompose streaming sessions over stdio or Unix socket."

  override fun run() {
    val player = createStreamPlayer(profileName, envLookup)
    val viewport =
      EmbeddedViewport.of(columns = DEFAULT_COLS, rows = DEFAULT_ROWS, inlineMode = inline)
    val protocol = player.createStreamProtocol(initialViewport = viewport)
    val socket = socketPath
    try {
      // `output` was taken before the switch, so it still writes to standard output.
      withDebugOutputOnStderr {
        if (socket != null) {
          protocol.serveUnixSocket(socket, acceptSingleConnection = acceptSingleConnection)
        } else {
          protocol.serve(input, output)
        }
      }
    } catch (e: IOException) {
      throw cliError(
        message = "Stream I/O error: ${e.message ?: e.javaClass.simpleName}",
        cause = e,
      )
    } catch (e: IllegalArgumentException) {
      throw cliError(message = "Invalid stream configuration: ${e.message}", cause = e)
    } catch (e: UnsupportedOperationException) {
      throw cliError(message = "Unix domain sockets are unavailable: ${e.message}", cause = e)
    }
  }

  private companion object {
    private const val DEFAULT_COLS: Int = 80
    private const val DEFAULT_ROWS: Int = 24
  }
}

private fun createStreamPlayer(profileName: String, envLookup: (String) -> String?): RcliPlayer {
  val useKitty =
    when (profileName.lowercase()) {
      "kitty" -> true
      "standard" -> false
      else -> detectKittyEnvironment(envLookup)
    }
  val clock = SystemClock()
  return if (useKitty) createKittyPlayer(clock) else RcliPlayer.standard(clock = clock)
}

private fun detectKittyEnvironment(envLookup: (String) -> String?): Boolean {
  if (!envLookup("KITTY_WINDOW_ID").isNullOrBlank()) return true
  val term = envLookup("TERM").orEmpty()
  return term.contains("kitty", ignoreCase = true)
}
