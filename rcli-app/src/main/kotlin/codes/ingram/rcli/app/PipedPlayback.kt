package codes.ingram.rcli.app

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.lib.EmbeddedRemoteComposeView
import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** What `rcli play --pipe` draws: [seconds] of playback, or a single frame when it is zero. */
internal data class PipedPlaybackConfig(
  val viewport: EmbeddedViewport,
  val theme: TerminalTheme,
  val seconds: Int,
  val fps: Int,
  val variableOverrides: Map<String, Any> = emptyMap(),
)

/**
 * Plays a document as inline frames on [stream], without needing a terminal at either end: the
 * first frame whole, each later one as only the cells that changed.
 *
 * The picture must fit in the reader's window, since the cursor cannot move up into scrollback.
 */
internal class PipedPlayback(
  private val player: RcliPlayer,
  private val config: PipedPlaybackConfig,
  private val stream: OutputStream,
  private val clock: RemoteClock,
  private val sleepNanos: (Long) -> Unit = TimeUnit.NANOSECONDS::sleep,
  private val onDocumentLoaded: () -> Unit = {},
) {
  /**
   * Draws [document], returning early if the reader has gone, as when piped to `head`.
   *
   * @throws IllegalArgumentException if [document] is malformed.
   * @throws IOException if writing fails for any other reason.
   */
  fun play(document: ByteArray) {
    withDebugOutputOnStderr {
      try {
        player.openEmbeddedView(config.viewport, config.theme).use { view ->
          for ((name, value) in config.variableOverrides) {
            view.setVariable(name, value)
          }
          view.loadDocument(document)
          onDocumentLoaded()
          InlineOutput(stream).use { output -> play(view, output) }
        }
      } catch (e: IOException) {
        if (!isReaderGone(e)) throw e
      }
    }
  }

  private fun play(view: EmbeddedRemoteComposeView, output: InlineOutput) {
    output.write(view.renderWire())
    // Leaves the cursor below the picture, however playback ends.
    AutoCloseable { output.write("\r\n") }.use { playLaterFrames(view, output) }
  }

  /** Draws whenever the document asks to, at most `fps` times a second. */
  private fun playLaterFrames(view: EmbeddedRemoteComposeView, output: InlineOutput) {
    val start = clock.nanoTime()
    val end = start + TimeUnit.SECONDS.toNanos(config.seconds.toLong())
    var nextFrame = nextFrameTime(view, start)
    var nextProbe = start + PROBE_NANOS
    var now = start
    while (now < end) {
      sleepNanos((minOf(nextFrame, nextProbe, end) - now).coerceAtLeast(0))
      now = clock.nanoTime()
      if (now >= nextFrame) {
        val wire = view.renderWire()
        if (wire.isNotEmpty()) output.write(wire)
        nextFrame = nextFrameTime(view, now)
      }
      if (now >= nextProbe) {
        output.probe()
        nextProbe = now + PROBE_NANOS
      }
      now = clock.nanoTime()
    }
  }

  /** [Long.MAX_VALUE] once the document has settled and will not change by itself. */
  private fun nextFrameTime(view: EmbeddedRemoteComposeView, drawnAt: Long): Long {
    val wakeMillis = view.lastRenderResult?.nextWakeDelayMs ?: return Long.MAX_VALUE
    val frameNanos = TimeUnit.SECONDS.toNanos(1) / config.fps
    return drawnAt + maxOf(frameNanos, TimeUnit.MILLISECONDS.toNanos(wakeMillis))
  }

  /** Java has no type for this; the text is the system's, for a pipe or for a socket. */
  private fun isReaderGone(e: IOException): Boolean =
    listOf("Broken pipe", "Connection reset").any { e.message.orEmpty().contains(it) }

  private companion object {
    val PROBE_NANOS = TimeUnit.SECONDS.toNanos(1)
  }
}
