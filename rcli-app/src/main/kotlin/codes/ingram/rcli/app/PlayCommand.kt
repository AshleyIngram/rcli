package codes.ingram.rcli.app

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.lib.DocumentException
import codes.ingram.rcli.lib.DocumentRenderer
import codes.ingram.rcli.lib.InlinePlayer
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.help
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.help
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.inputStream
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.restrictTo
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * `rcli play card.rc`: prints a document to standard output, and with `--animate` plays it there by
 * redrawing only the cells that change.
 */
internal class PlayCommand(
  private val stream: OutputStream = FileOutputStream(FileDescriptor.out),
  private val clock: RemoteClock = RemoteClock.SYSTEM,
  private val sleepNanos: (Long) -> Unit = TimeUnit.NANOSECONDS::sleep,
) : CliktCommand(name = "play") {
  private val document by
    argument().inputStream().help("RemoteCompose document to draw, or - for standard input")

  private val columns by
    option()
      .int()
      .restrictTo(1..MAX_CELLS)
      .default(80)
      .help("Width in character cells; must fit in the window")

  private val rows by
    option()
      .int()
      .restrictTo(1..MAX_CELLS)
      .default(23)
      .help("Height in character cells; must fit in the window")

  private val color by
    option()
      .choice(
        "truecolor" to AnsiLevel.TRUECOLOR,
        "256" to AnsiLevel.ANSI256,
        "16" to AnsiLevel.ANSI16,
        "none" to AnsiLevel.NONE,
      )
      .default(AnsiLevel.TRUECOLOR, defaultForHelp = "truecolor")
      .help("Colors the terminal supports")

  private val theme by
    option()
      .choice("light" to TerminalTheme.LIGHT, "dark" to TerminalTheme.DARK)
      .default(TerminalTheme.UNKNOWN, defaultForHelp = "")
      .help("Theme for documents that define both")

  private val animate by
    option().int().restrictTo(0..MAX_SECONDS).default(0).help("Play for this many seconds")

  private val fps by
    option().int().restrictTo(1..60).default(10).help("Most frames drawn each second")

  override fun help(context: Context): String = "Draw a RemoteCompose document in the terminal."

  override fun run() {
    try {
      playDocument()
    } catch (ignored: OutOfMemoryError) {
      // Most likely an endless input: decoding checks the lengths in a corrupt document.
      throw CliktError("the document needs more memory than there is")
    }
  }

  private fun playDocument() {
    val bytes = readDocument()
    val standardOutput = System.out
    // Upstream prints a document's debug messages there, which would land in the picture.
    System.setOut(System.err)
    try {
      InlineOutput(stream).use { draw(bytes, it) }
    } catch (e: DocumentException) {
      throw CliktError(e.message, cause = e)
    } catch (e: IOException) {
      // When the reader has gone, as when piped to head, there is nobody left to draw for.
      if (!isClosedPipe(e)) throw CliktError("could not write: ${e.message}", cause = e)
    } finally {
      System.setOut(standardOutput)
    }
  }

  private fun readDocument(): ByteArray =
    try {
      document.use { it.readBytes() }
    } catch (e: IOException) {
      throw CliktError("could not read the document: ${e.message}", cause = e)
    }

  private fun draw(bytes: ByteArray, output: InlineOutput) {
    val renderer = DocumentRenderer(bytes, TerminalMetrics(columns, rows), clock, theme)
    val player = InlinePlayer(renderer::renderFrame, output::write, color)
    AutoCloseable(player::finish).use { play(player, output) }
  }

  /** Draws a frame whenever the document asks for one, at most [fps] times a second. */
  private fun play(player: InlinePlayer, output: InlineOutput) {
    val frameNanos = TimeUnit.SECONDS.toNanos(1) / fps
    var now = clock.nanoTime()
    val end = now + TimeUnit.SECONDS.toNanos(animate.toLong())
    var nextFrame = now
    var nextProbe = now + PROBE_NANOS
    while (true) {
      if (now >= nextFrame) {
        val wakeMillis = player.advance()
        nextFrame =
          if (wakeMillis == null) Long.MAX_VALUE
          else now + maxOf(frameNanos, TimeUnit.MILLISECONDS.toNanos(wakeMillis))
      }
      if (now >= end) return
      if (now >= nextProbe) {
        output.probe()
        nextProbe = now + PROBE_NANOS
      }
      val next = minOf(nextFrame, nextProbe, end)
      sleepNanos((next - clock.nanoTime()).coerceAtLeast(0))
      now = clock.nanoTime()
    }
  }

  /** Java has no type for this; the text is the system's, "Broken pipe" on Linux and macOS. */
  private fun isClosedPipe(e: IOException): Boolean =
    e.message.orEmpty().contains("pipe", ignoreCase = true)

  private companion object {
    val PROBE_NANOS = TimeUnit.SECONDS.toNanos(1)
    const val MAX_CELLS = 1000
    const val MAX_SECONDS = 3600
  }
}
