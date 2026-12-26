package codes.ingram.rcli.tty

import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Deterministic, thread-safe in-memory [TerminalBackend] backed by a byte pipe and output capture
 * buffer for headless tests across `:rcli-tty`, `:rcli-lib`, and `:rcli-demos`.
 */
class TestTerminalBackend(
  initialSize: TerminalSize = TerminalSize.DEFAULT,
  env: Map<String, String> = emptyMap(),
  @Volatile var autoResponder: ((ByteArray) -> ByteArray?)? = null,
  @Volatile var onWrite: ((ByteArray) -> Unit)? = null,
) : TerminalBackend {

  private val envVars: Map<String, String> = env.toMap()
  private val lock = ReentrantLock()
  private val inputAvailable = lock.newCondition()
  private val inputQueue = ArrayDeque<Int>()
  private val outputBuffer = ByteArrayOutputStream()
  private val signals = SignalRegistry()
  private var currentSize: TerminalSize = initialSize
  private var rawMode = false
  private var closed = false
  private var eofSignaled = false
  private var flushes = 0
  private var rawTransitions = 0

  override val isRawMode: Boolean
    get() = lock.withLock { rawMode }

  override val isClosed: Boolean
    get() = lock.withLock { closed }

  /** Total number of [flush] calls since construction (unaffected by [clearOutput]). */
  val flushCount: Int
    get() = lock.withLock { flushes }

  /** Total number of actual raw-mode state transitions (`false -> true` or `true -> false`). */
  val rawModeTransitions: Int
    get() = lock.withLock { rawTransitions }

  override fun size(): TerminalSize = lock.withLock {
    checkNotClosed()
    currentSize
  }

  override fun enterRawMode() = lock.withLock {
    checkNotClosed()
    if (!rawMode) {
      rawMode = true
      rawTransitions++
    }
  }

  override fun exitRawMode() {
    lock.withLock {
      if (closed || !rawMode) return
      rawMode = false
      rawTransitions++
    }
  }

  override fun readByte(timeoutMs: Long): Int {
    require(timeoutMs >= 1L) { "timeoutMs must be >= 1, was $timeoutMs" }
    var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    return lock.withLock {
      while (shouldWaitForInput() && remainingNanos > 0L) {
        try {
          remainingNanos = inputAvailable.awaitNanos(remainingNanos)
        } catch (e: InterruptedException) {
          Thread.currentThread().interrupt()
          throw InterruptedIOException("Interrupted reading input").apply { initCause(e) }
        }
      }
      when {
        closed -> TerminalBackend.READ_EOF
        inputQueue.isNotEmpty() -> inputQueue.removeFirst()
        eofSignaled -> TerminalBackend.READ_EOF
        else -> TerminalBackend.READ_TIMEOUT
      }
    }
  }

  override fun write(bytes: ByteArray) {
    lock.withLock {
      checkNotClosed()
      if (bytes.isEmpty()) return
      outputBuffer.write(bytes)
    }
    onWrite?.invoke(bytes.copyOf())
    if (isClosed) return
    val reply = autoResponder?.invoke(bytes.copyOf()) ?: return
    if (reply.isNotEmpty()) {
      lock.withLock { if (!closed && !eofSignaled) enqueueBytesLocked(reply) }
    }
  }

  override fun flush() {
    lock.withLock {
      checkNotClosed()
      flushes++
    }
  }

  override fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable {
    val token = lock.withLock {
      checkNotClosed()
      signals.add(signal, handler)
    }
    return AutoCloseable { lock.withLock { signals.remove(signal, token) } }
  }

  override fun getEnv(name: String): String? = envVars[name]

  override fun close() {
    lock.withLock {
      if (closed) return
      closed = true
      if (rawMode) {
        rawMode = false
        rawTransitions++
      }
      signals.clear()
      inputAvailable.signalAll()
    }
  }

  /** Appends raw input [bytes] into the input queue and wakes any blocked [readByte] callers. */
  fun pushInput(bytes: ByteArray) = lock.withLock {
    checkNotClosed()
    check(!eofSignaled) { "Cannot push input after EOF has been signaled" }
    if (bytes.isNotEmpty()) enqueueBytesLocked(bytes)
  }

  /** Encodes [text] as UTF-8 and appends it to the input queue. */
  fun pushInput(text: String) = pushInput(text.toByteArray(StandardCharsets.UTF_8))

  /**
   * Signals EOF; already-queued bytes drain before [readByte] returns [TerminalBackend.READ_EOF].
   */
  fun pushEof() = lock.withLock {
    checkNotClosed()
    eofSignaled = true
    inputAvailable.signalAll()
  }

  /** Updates the terminal size and optionally emits [TerminalSignal.WINCH]. */
  fun resize(columns: Int, rows: Int, emitSignal: Boolean = true) {
    val nextSize = TerminalSize(columns, rows)
    lock.withLock {
      checkNotClosed()
      currentSize = nextSize
    }
    if (emitSignal) sendSignal(TerminalSignal.WINCH)
  }

  /** Dispatches [signal] synchronously to all active listeners outside the internal lock. */
  fun sendSignal(signal: TerminalSignal) {
    val snapshot = lock.withLock {
      checkNotClosed()
      signals.snapshot(signal)
    }
    for (handler in snapshot) {
      if (isClosed) return
      handler.invoke()
    }
  }

  /** Returns a defensive copy of all bytes written since construction or [clearOutput]. */
  fun writtenBytes(): ByteArray = lock.withLock { outputBuffer.toByteArray() }

  /** Returns all written output decoded as UTF-8. */
  fun writtenText(): String = writtenBytes().toString(StandardCharsets.UTF_8)

  /** Clears captured output bytes without resetting [flushCount]. */
  fun clearOutput() = lock.withLock { outputBuffer.reset() }

  private fun enqueueBytesLocked(bytes: ByteArray) {
    for (byte in bytes) inputQueue.addLast(byte.toInt() and 0xFF)
    inputAvailable.signalAll()
  }

  private fun shouldWaitForInput(): Boolean = !closed && !eofSignaled && inputQueue.isEmpty()

  private fun checkNotClosed() = check(!closed) { "TerminalBackend is closed" }
}
