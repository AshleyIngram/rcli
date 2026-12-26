package codes.ingram.rcli.lib

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics

/** Thrown when a document can't be loaded, or fails while it is being drawn. */
public class DocumentException(message: String, cause: Throwable) : RuntimeException(message, cause)

/**
 * Renders one RemoteCompose document with a [TerminalDocumentPlayer], drawing for [profile].
 *
 * Document state and animations persist between frames and follow [clock], so calling [renderFrame]
 * repeatedly plays the document. Not thread-safe.
 *
 * A malformed document throws [DocumentException], here or from [renderFrame]. Decoding checks
 * lengths against the file's size, but this is not a sandbox: drawing runs the document's own
 * expressions and loops, so a host drawing untrusted documents should limit their size and time.
 */
public class DocumentRenderer(
  documentBytes: ByteArray,
  metrics: TerminalMetrics,
  clock: RemoteClock = RemoteClock.SYSTEM,
  theme: TerminalTheme = TerminalTheme.UNKNOWN,
  profile: TerminalProfile = StandardTerminalProfile(),
) {
  private val player = TerminalDocumentPlayer(profile, clock)

  init {
    player.setViewport(metrics)
    player.setTheme(theme)
    reportingFailures("not a readable RemoteCompose document") { player.load(documentBytes) }
  }

  /**
   * Paints the document as it looks at the clock's current time. The result also says when it next
   * needs drawing.
   */
  public fun renderFrame(): RenderResult =
    reportingFailures("the RemoteCompose document failed to draw") {
      player.renderFrame()
    }

  @Suppress("TooGenericExceptionCaught") // Upstream throws assorted types for bad documents.
  private fun <T> reportingFailures(message: String, action: () -> T): T =
    try {
      action()
    } catch (e: RuntimeException) {
      throw DocumentException("$message: ${e.message}", e)
    }
}
