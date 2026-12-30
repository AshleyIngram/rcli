package codes.ingram.rcli.app

import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread

/** Writes ANSI text to [stream], leaving the terminal usable if the process is interrupted. */
internal class InlineOutput(private val stream: OutputStream) : AutoCloseable {
  @Volatile private var interrupted = false
  private val hook = Thread(::interrupt)

  init {
    Runtime.getRuntime().addShutdownHook(hook)
  }

  fun write(text: String) {
    if (interrupted) return
    synchronized(this) { if (!interrupted) emit(text) }
  }

  private fun emit(text: String) {
    stream.write(text.toByteArray(Charsets.UTF_8))
    stream.flush()
  }

  /**
   * Fails if the reader has gone, which only a write can tell. The cursor rests in the first column
   * between frames, so a carriage return changes nothing.
   */
  fun probe() = write("\r")

  /**
   * Resets the colors and ends the line. The reader may have stopped reading, which blocks any
   * write, so this gives up after [RESTORE_MILLIS] rather than keep the process alive.
   */
  fun interrupt() {
    // Set before waiting for the lock, so that writes stop even if this gives up.
    interrupted = true
    thread(isDaemon = true) {
        try {
          synchronized(this) { emit("\u001b[0m\r\n") }
        } catch (ignored: IOException) {
          // Nobody is left to restore the terminal for.
        }
      }
      .join(RESTORE_MILLIS)
  }

  override fun close() {
    try {
      Runtime.getRuntime().removeShutdownHook(hook)
    } catch (ignored: IllegalStateException) {
      // Already shutting down; the hook is running.
    }
  }

  private companion object {
    const val RESTORE_MILLIS = 500L
  }
}
