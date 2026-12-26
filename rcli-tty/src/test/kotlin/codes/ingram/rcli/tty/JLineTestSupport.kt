package codes.ingram.rcli.tty

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import org.jline.terminal.Attributes
import org.jline.terminal.Terminal
import org.jline.terminal.impl.DumbTerminal
import org.jline.utils.NonBlockingInputStream

internal fun createDumbTerminal(
  input: InputStream = ByteArrayInputStream(ByteArray(0)),
  output: OutputStream = ByteArrayOutputStream(),
  seedCanonicalFlags: Boolean = false,
): DumbTerminal =
  DumbTerminal("rcli-test", Terminal.TYPE_DUMB, input, output, StandardCharsets.UTF_8).apply {
    if (seedCanonicalFlags) seedCanonicalAttributes(this)
  }

internal class ObservingDumbTerminal(
  input: InputStream = ByteArrayInputStream(ByteArray(0)),
  output: OutputStream = ByteArrayOutputStream(),
  seedCanonicalFlags: Boolean = false,
) : DumbTerminal("rcli-observing", Terminal.TYPE_DUMB, input, output, StandardCharsets.UTF_8) {
  val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
  var setAttributesFailure: (() -> Throwable?)? = null
  var handleFailure: ((Terminal.Signal, Terminal.SignalHandler) -> Throwable?)? = null
  var onHandle: ((Terminal.Signal, Terminal.SignalHandler) -> Unit)? = null
  var returnNullPreviousHandler: Boolean = false
  var closeFailure: (() -> Throwable?)? = null
  var shutdownFailure: (() -> Throwable?)? = null
  var readOverride: ((Long) -> Int?)? = null

  val trackedInput: TrackingNonBlockingInputStream by lazy {
    TrackingNonBlockingInputStream(
      delegate = super.input() as NonBlockingInputStream,
      events = events,
      readOverride = { timeout -> readOverride?.invoke(timeout) },
      shutdownFailure = { shutdownFailure?.invoke() },
    )
  }

  init {
    if (seedCanonicalFlags) seedCanonicalAttributes(this)
  }

  override fun input(): NonBlockingInputStream = trackedInput

  override fun setAttributes(attr: Attributes) {
    setAttributesFailure?.invoke()?.let { throw it }
    val icanon = attr.getLocalFlag(Attributes.LocalFlag.ICANON)
    val echo = attr.getLocalFlag(Attributes.LocalFlag.ECHO)
    val isig = attr.getLocalFlag(Attributes.LocalFlag.ISIG)
    events.add("setAttributes(icanon=$icanon,echo=$echo,isig=$isig)")
    super.setAttributes(attr)
  }

  override fun handle(
    signal: Terminal.Signal,
    handler: Terminal.SignalHandler,
  ): Terminal.SignalHandler? {
    onHandle?.invoke(signal, handler)
    handleFailure?.invoke(signal, handler)?.let { throw it }
    val previous = super.handle(signal, handler)
    return if (returnNullPreviousHandler) null else previous
  }

  override fun doClose() {
    events.add("doClose")
    super.doClose()
    closeFailure?.invoke()?.let { throw it }
  }
}

internal class TrackingNonBlockingInputStream(
  private val delegate: NonBlockingInputStream,
  private val events: MutableList<String>,
  private val readOverride: (Long) -> Int?,
  private val shutdownFailure: () -> Throwable?,
) : NonBlockingInputStream() {
  val shutdownCount = AtomicInteger(0)

  override fun read(timeout: Long, isPeek: Boolean): Int =
    readOverride(timeout) ?: delegate.read(timeout, isPeek)

  override fun shutdown() {
    shutdownCount.incrementAndGet()
    events.add("inputShutdown")
    delegate.shutdown()
    shutdownFailure()?.let { throw it }
  }

  override fun close() = delegate.close()
}

internal class RecordingShutdownHookRegistry(
  private val throwOnRegister: Boolean = false,
  private val throwOnUnregister: Boolean = false,
) : ShutdownHookRegistry {
  val registered = mutableListOf<Thread>()
  val unregistered = mutableListOf<Thread>()

  override fun register(hook: Thread) {
    check(!throwOnRegister) { "Shutdown already in progress" }
    registered.add(hook)
  }

  override fun unregister(hook: Thread): Boolean {
    unregistered.add(hook)
    check(!throwOnUnregister) { "Shutdown in progress" }
    return true
  }
}

internal fun seedCanonicalAttributes(terminal: DumbTerminal) {
  val attrs = Attributes(terminal.attributes)
  attrs.setLocalFlag(Attributes.LocalFlag.ICANON, true)
  attrs.setLocalFlag(Attributes.LocalFlag.ECHO, true)
  attrs.setLocalFlag(Attributes.LocalFlag.IEXTEN, true)
  attrs.setLocalFlag(Attributes.LocalFlag.ISIG, true)
  attrs.setInputFlag(Attributes.InputFlag.IXON, true)
  attrs.setInputFlag(Attributes.InputFlag.ICRNL, true)
  terminal.attributes = attrs
}
