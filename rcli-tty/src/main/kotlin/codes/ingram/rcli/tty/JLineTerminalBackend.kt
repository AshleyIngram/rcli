package codes.ingram.rcli.tty

import java.io.IOError
import java.io.IOException
import java.io.OutputStream
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import org.jline.terminal.Attributes
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import org.jline.utils.ClosedException
import org.jline.utils.NonBlocking
import org.jline.utils.NonBlockingInputStream

/** Abstraction over JVM shutdown-hook registration for deterministic lifecycle testing. */
internal interface ShutdownHookRegistry {
  fun register(hook: Thread)

  fun unregister(hook: Thread): Boolean

  object JvmRuntime : ShutdownHookRegistry {
    override fun register(hook: Thread) = Runtime.getRuntime().addShutdownHook(hook)

    override fun unregister(hook: Thread) = Runtime.getRuntime().removeShutdownHook(hook)
  }
}

/**
 * Production [TerminalBackend] backed by JLine 4 using byte-level [NonBlockingInputStream] reads,
 * idempotent raw-mode and signal-handler restoration, and a deregistered JVM shutdown hook.
 */
class JLineTerminalBackend
internal constructor(
  private val terminal: Terminal,
  private val defaultSize: TerminalSize = TerminalSize.DEFAULT,
  private val envLookup: (String) -> String? = terminal::getenv,
  private val shutdownHookRegistry: ShutdownHookRegistry? = ShutdownHookRegistry.JvmRuntime,
) : TerminalBackend {

  /** Creates a backend wrapping an existing JLine [terminal]. */
  constructor(
    terminal: Terminal,
    defaultSize: TerminalSize = TerminalSize.DEFAULT,
    registerShutdownHook: Boolean = true,
  ) : this(
    terminal,
    defaultSize,
    terminal::getenv,
    if (registerShutdownHook) ShutdownHookRegistry.JvmRuntime else null,
  )

  private val closing = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)
  private val stateLock = Any()
  private val writeLock = Any()
  private val nonBlockingInput: NonBlockingInputStream =
    terminal.input().let {
      (it as? NonBlockingInputStream) ?: NonBlocking.nonBlocking("rcli-in", it)
    }
  private val outputStream: OutputStream = terminal.output()
  private val signals = SignalRegistry()
  private val beforeCloseHooks = LinkedHashMap<Any, () -> Unit>()
  private val previousHandlers =
    EnumMap<TerminalSignal, Terminal.SignalHandler>(TerminalSignal::class.java)
  private var originalAttributes: Attributes? = null
  private var shutdownHook: Thread? = null

  init {
    if (shutdownHookRegistry != null) {
      val hook = Thread({ closeInternal(fromShutdownHook = true) }, "rcli-jline-shutdown")
      try {
        shutdownHookRegistry.register(hook)
        shutdownHook = hook
      } catch (_: IllegalStateException) {}
    }
  }

  internal fun addBeforeCloseHook(hook: () -> Unit): AutoCloseable {
    val token = Any()
    synchronized(stateLock) {
      if (!closing.get() && !closed.get()) {
        beforeCloseHooks[token] = hook
      }
    }
    return AutoCloseable { synchronized(stateLock) { beforeCloseHooks.remove(token) } }
  }

  override val isRawMode: Boolean
    get() = synchronized(stateLock) { originalAttributes != null }

  override val isClosed: Boolean
    get() = closed.get()

  override fun size(): TerminalSize {
    checkNotClosed()
    val s = terminal.size
    return if (s.columns > 0 && s.rows > 0) TerminalSize(s.columns, s.rows) else defaultSize
  }

  override fun enterRawMode() =
    synchronized(stateLock) {
      checkNotClosed()
      if (originalAttributes == null) originalAttributes = terminal.enterRawMode()
    }

  override fun exitRawMode() {
    synchronized(stateLock) {
      if (closed.get()) return
      val saved = originalAttributes ?: return
      terminal.setAttributes(saved)
      originalAttributes = null
    }
  }

  override fun readByte(timeoutMs: Long): Int {
    require(timeoutMs >= 1L) { "timeoutMs must be >= 1, was $timeoutMs" }
    if (closed.get()) return TerminalBackend.READ_EOF
    return try {
      when (val value = nonBlockingInput.read(timeoutMs)) {
        NonBlockingInputStream.EOF -> TerminalBackend.READ_EOF
        NonBlockingInputStream.READ_EXPIRED ->
          if (closed.get()) TerminalBackend.READ_EOF else TerminalBackend.READ_TIMEOUT
        else -> value and 0xFF
      }
    } catch (_: ClosedException) {
      TerminalBackend.READ_EOF
    } catch (e: IOException) {
      if (closed.get()) TerminalBackend.READ_EOF else throw e
    }
  }

  override fun write(bytes: ByteArray) =
    synchronized(writeLock) {
      checkNotClosed()
      if (bytes.isNotEmpty()) outputStream.write(bytes)
    }

  override fun flush() =
    synchronized(writeLock) {
      checkNotClosed()
      outputStream.flush()
    }

  override fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable {
    val token =
      synchronized(stateLock) {
        checkNotClosed()
        if (signals.isEmpty(signal)) {
          previousHandlers[signal] =
            terminal.handle(signal.toJLine()) { dispatchSignal(signal) }
              ?: Terminal.SignalHandler.SIG_DFL
        }
        signals.add(signal, handler)
      }
    return AutoCloseable {
      synchronized(stateLock) {
        if (closed.get()) return@AutoCloseable
        if (signals.remove(signal, token)) {
          previousHandlers.remove(signal)?.let { restoreSignalHandler(signal, it) }
        }
      }
    }
  }

  override fun getEnv(name: String): String? = envLookup(name)

  override fun close() = closeInternal(fromShutdownHook = false)

  private fun closeInternal(fromShutdownHook: Boolean) {
    if (!closing.compareAndSet(false, true)) return
    val preClose =
      synchronized(stateLock) {
        beforeCloseHooks.values.toList().also { beforeCloseHooks.clear() }
      }
    for (callback in preClose) {
      ignoreCleanupIoErrors(callback)
    }
    closed.set(true)
    val hook = synchronized(stateLock) { shutdownHook.also { shutdownHook = null } }
    runAll(
      listOf(
        ::restoreTerminalStateSafely,
        { ignoreCleanupIoErrors { synchronized(writeLock) { outputStream.flush() } } },
        { if (fromShutdownHook) ignoreCleanupIoErrors { terminal.close() } else terminal.close() },
        nonBlockingInput::shutdown,
        {
          if (!fromShutdownHook && hook != null) {
            ignoreCleanupIoErrors { shutdownHookRegistry?.unregister(hook) }
          }
        },
      ),
    )
  }

  private fun restoreTerminalStateSafely() {
    val (saved, toRestore) =
      synchronized(stateLock) {
        val attrs = originalAttributes.also { originalAttributes = null }
        signals.clear()
        attrs to previousHandlers.toList().also { previousHandlers.clear() }
      }
    runAll(
      buildList {
        if (saved != null) add { ignoreCleanupIoErrors { terminal.setAttributes(saved) } }
        for ((sig, prev) in toRestore) add { restoreSignalHandler(sig, prev) }
      },
    )
  }

  private fun restoreSignalHandler(sig: TerminalSignal, prev: Terminal.SignalHandler) =
    ignoreCleanupIoErrors {
      terminal.handle(sig.toJLine(), prev)
    }

  private fun ignoreCleanupIoErrors(block: () -> Unit) {
    try {
      block()
    } catch (_: IOException) {} catch (_: UncheckedIOException) {} catch (_: IOError) {} catch (
      _: IllegalStateException,) {}
  }

  private fun dispatchSignal(signal: TerminalSignal) {
    if (!closed.get()) runAll(synchronized(stateLock) { signals.snapshot(signal) }, closed::get)
  }

  private fun checkNotClosed() = check(!closed.get()) { "TerminalBackend is closed" }

  private fun TerminalSignal.toJLine(): Terminal.Signal =
    if (this == TerminalSignal.INT) Terminal.Signal.INT else Terminal.Signal.WINCH

  companion object {
    /** Opens the process's system terminal via JLine 4 with UTF-8 encoding and native signals. */
    fun open(defaultSize: TerminalSize = TerminalSize.DEFAULT): JLineTerminalBackend =
      JLineTerminalBackend(
        TerminalBuilder.builder()
          .system(true)
          .jni(true)
          .exec(true)
          .dumb(true)
          .nativeSignals(true)
          .encoding(StandardCharsets.UTF_8)
          .build(),
        defaultSize,
      )
  }
}
