package codes.ingram.rcli.tty

import codes.ingram.rcli.core.surface.TerminalMetrics
import java.nio.charset.StandardCharsets
import java.util.EnumMap

/** Character-cell dimensions of a terminal viewport. */
data class TerminalSize(val columns: Int, val rows: Int) {
  init {
    require(columns > 0) { "columns must be > 0, was $columns" }
    require(rows > 0) { "rows must be > 0, was $rows" }
  }

  /** Converts these cell dimensions into [TerminalMetrics] with the given cell size and density. */
  fun toMetrics(
    cellWidthPx: Int = 8,
    cellHeightPx: Int = 16,
    density: Float = 1.0f,
  ): TerminalMetrics =
    TerminalMetrics(columns, rows, cellWidthPx.toFloat(), cellHeightPx.toFloat(), density)

  companion object {
    /** Default fallback terminal size (`80x24`). */
    val DEFAULT: TerminalSize = TerminalSize(80, 24)
  }
}

/** Terminal lifecycle signals delivered by a [TerminalBackend]. */
enum class TerminalSignal {
  /** Interrupt signal (`SIGINT`; in raw mode `Ctrl+C` arrives as byte `0x03`). */
  INT,

  /** Window-size change signal (`SIGWINCH`). */
  WINCH,
}

/**
 * Narrow, swappable byte-level terminal I/O abstraction isolating platform TTY libraries.
 *
 * After [close], [size], [enterRawMode], [write], [flush], and [onSignal] throw
 * [IllegalStateException], [exitRawMode] and [close] are idempotent no-ops, and [readByte] returns
 * [READ_EOF] (after validating `timeoutMs >= 1L`).
 */
interface TerminalBackend : AutoCloseable {
  /** Whether the terminal is currently in raw input mode. */
  val isRawMode: Boolean

  /** Whether this backend has been closed. */
  val isClosed: Boolean

  /** Returns the current viewport size in character cells (`columns > 0`, `rows > 0`). */
  fun size(): TerminalSize

  /** Enters raw input mode idempotently, preserving the original terminal attributes. */
  fun enterRawMode()

  /** Restores original terminal attributes idempotently; safe to call after [close]. */
  fun exitRawMode()

  /**
   * Reads the next unsigned byte (`0..255`), waiting at most [timeoutMs] ms (`>= 1L`). Returns
   * [READ_TIMEOUT] (`-2`) on timeout or [READ_EOF] (`-1`) on EOF or after [close].
   */
  fun readByte(timeoutMs: Long): Int

  /** Writes raw [bytes] to terminal output. Call [flush] to transmit immediately. */
  fun write(bytes: ByteArray)

  /** Encodes [text] as UTF-8 and writes it to terminal output. */
  fun write(text: String) = write(text.toByteArray(StandardCharsets.UTF_8))

  /** Flushes buffered output written via [write] to the underlying terminal. */
  fun flush()

  /** Registers [handler] for [signal] and returns an idempotent [AutoCloseable] to unregister. */
  fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable

  /** Returns environment variable [name] for this terminal session, or `null`. */
  fun getEnv(name: String): String?

  /** Restores terminal state, removes any shutdown hook, and closes resources idempotently. */
  override fun close()

  companion object {
    /** Returned by [readByte] on end-of-file or after [close]. */
    const val READ_EOF: Int = -1

    /** Returned by [readByte] when `timeoutMs` elapses with no available input. */
    const val READ_TIMEOUT: Int = -2
  }
}

internal class SignalRegistry {
  private class Entry(val handler: () -> Unit)

  private val listeners = EnumMap<TerminalSignal, MutableList<Entry>>(TerminalSignal::class.java)

  fun isEmpty(signal: TerminalSignal): Boolean = listeners[signal].isNullOrEmpty()

  fun add(signal: TerminalSignal, handler: () -> Unit): Any =
    Entry(handler).also { listeners.getOrPut(signal) { mutableListOf() }.add(it) }

  fun remove(signal: TerminalSignal, token: Any): Boolean {
    val list = listeners[signal] ?: return false
    if (!list.remove(token) || list.isNotEmpty()) return false
    listeners.remove(signal)
    return true
  }

  fun snapshot(signal: TerminalSignal): List<() -> Unit> =
    listeners[signal]?.map { it.handler }.orEmpty()

  fun clear() = listeners.clear()
}

// Every caught Throwable is either rethrown as primary or attached via addSuppressed.
@Suppress("TooGenericExceptionCaught")
internal fun runAll(actions: List<() -> Unit>, stop: () -> Boolean = { false }) {
  var firstError: Throwable? = null
  for (action in actions) {
    if (stop()) break
    try {
      action()
    } catch (t: Throwable) {
      if (firstError == null) firstError = t else firstError.addSuppressed(t)
    }
  }
  if (firstError != null) throw firstError
}
