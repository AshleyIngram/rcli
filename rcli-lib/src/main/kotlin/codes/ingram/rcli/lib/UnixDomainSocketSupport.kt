package codes.ingram.rcli.lib

import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.ProtocolFamily
import java.net.SocketAddress
import java.net.StandardProtocolFamily
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.Channels
import java.nio.channels.ClosedChannelException
import java.nio.channels.SelectableChannel
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reflective JDK 16+ Unix domain socket factory compiling cleanly under `-Xjdk-release=11`.
 *
 * Uses only public `java.base` APIs (`UnixDomainSocketAddress.of(Path)`,
 * `StandardProtocolFamily.UNIX`, `ServerSocketChannel.open(ProtocolFamily)`, and
 * `SocketChannel.open(ProtocolFamily)`), returning blocking JDK 11 NIO channels safe for
 * [Channels.newInputStream] and [Channels.newOutputStream].
 */
public object UnixDomainSocketSupport {
  /** Portable `sun_path` UTF-8 byte limit enforced across macOS, BSD, and Linux. */
  public const val MAX_UNIX_SOCKET_PATH_BYTES: Int = 104

  private class ReflectiveBindings(
    val unixFamily: ProtocolFamily,
    val addressOfPath: Method,
    val openServer: Method,
    val openClient: Method,
  )

  private val resolved: Pair<ReflectiveBindings?, String?> by lazy(::resolveBindings)

  /** Returns `true` when the runtime JDK supports NIO Unix domain sockets (JDK 16+). */
  public fun isSupported(): Boolean = resolved.first != null

  /**
   * Opens and binds a blocking [ServerSocketChannel] on Unix domain socket [socketPath], unlinking
   * a stale socket entry if present while refusing to overwrite directories, regular files, or
   * symlinks.
   */
  public fun openServer(socketPath: Path): ServerSocketChannel {
    val bindings = requireBindings()
    validateSocketPath(socketPath)
    removeStaleSocketIfPresent(socketPath)
    return openAndInitialize(bindings, socketPath, bindings.openServer) { ch, addr ->
      (ch as ServerSocketChannel).bind(addr)
    }
      as ServerSocketChannel
  }

  /** Opens and connects a blocking [SocketChannel] to Unix domain socket [socketPath]. */
  public fun connect(socketPath: Path): SocketChannel {
    val bindings = requireBindings()
    validateSocketPath(socketPath)
    return openAndInitialize(bindings, socketPath, bindings.openClient) { ch, addr ->
      (ch as SocketChannel).connect(addr)
    }
      as SocketChannel
  }

  private fun openAndInitialize(
    bindings: ReflectiveBindings,
    socketPath: Path,
    openMethod: Method,
    initialize: (SelectableChannel, SocketAddress) -> Unit,
  ): SelectableChannel {
    val address =
      invokeUnwrapping { bindings.addressOfPath.invoke(null, socketPath) } as SocketAddress
    val channel =
      invokeUnwrapping { openMethod.invoke(null, bindings.unixFamily) } as SelectableChannel
    var ready = false
    AutoCloseable { if (!ready) channel.close() }
      .use {
        channel.configureBlocking(true)
        initialize(channel, address)
        ready = true
      }
    return channel
  }

  private fun requireBindings(): ReflectiveBindings =
    resolved.first
      ?: throw UnsupportedOperationException(
        "Unix domain sockets require JDK 16 or newer (${resolved.second ?: "unavailable"})",
      )

  private fun validateSocketPath(socketPath: Path) {
    val raw = socketPath.toString()
    require(raw.isNotBlank()) { "Unix domain socket path must not be blank" }
    require(raw.indexOf('\u0000') < 0) { "Unix domain socket path must not contain NUL bytes" }
    val utf8Bytes = raw.toByteArray(Charsets.UTF_8).size
    require(utf8Bytes <= MAX_UNIX_SOCKET_PATH_BYTES) {
      "Unix domain socket path exceeds $MAX_UNIX_SOCKET_PATH_BYTES UTF-8 bytes ($utf8Bytes bytes)"
    }
  }

  private fun removeStaleSocketIfPresent(socketPath: Path) {
    if (!Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)) return
    val attributes =
      try {
        Files.readAttributes(socketPath, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      } catch (missing: NoSuchFileException) {
        if (missing.file == null) return
        return
      }
    if (attributes.isDirectory) {
      throw IOException("Unix domain socket path is a directory: $socketPath")
    }
    if (attributes.isRegularFile || attributes.isSymbolicLink) {
      throw IOException("Refusing to overwrite non-socket file at path: $socketPath")
    }
    Files.deleteIfExists(socketPath)
  }

  private inline fun invokeUnwrapping(block: () -> Any?): Any? =
    try {
      block()
    } catch (invocation: InvocationTargetException) {
      val unwrapped: Throwable =
        when (val cause = invocation.targetException) {
          is IOException,
          is RuntimeException,
          is Error -> cause
          else -> IOException("Unix domain socket invocation failed: ${cause?.message}", invocation)
        }
      throw unwrapped
    }

  private fun resolveBindings(): Pair<ReflectiveBindings?, String?> =
    try {
      val unixFamily = java.lang.Enum.valueOf(StandardProtocolFamily::class.java, "UNIX")
      val addressClass = Class.forName("java.net.UnixDomainSocketAddress")
      ReflectiveBindings(
        unixFamily = unixFamily,
        addressOfPath = addressClass.getMethod("of", Path::class.java),
        openServer = ServerSocketChannel::class.java.getMethod("open", ProtocolFamily::class.java),
        openClient = SocketChannel::class.java.getMethod("open", ProtocolFamily::class.java),
      ) to null
    } catch (failure: ReflectiveOperationException) {
      null to "${failure::class.simpleName}: ${failure.message}"
    } catch (failure: IllegalArgumentException) {
      null to "${failure::class.simpleName}: ${failure.message}"
    }
}

/**
 * Bound Unix domain socket server handle created by [StreamProtocol.openUnixSocketServer].
 *
 * Close this handle (e.g., via `.use {}`) to close the listening channel and unlink [socketPath].
 */
public class UnixSocketStreamServer
internal constructor(
  /** Filesystem path bound by this Unix domain socket server. */
  public val socketPath: Path,
  private val serverChannel: ServerSocketChannel,
  private val protocol: StreamProtocol,
) : AutoCloseable {
  private val closed: AtomicBoolean = AtomicBoolean(false)

  /** Whether [close] has been invoked on this server. */
  public val isClosed: Boolean
    get() = closed.get()

  /**
   * Accepts one client connection, serves it with [StreamProtocol.serve] until `shutdown` or EOF,
   * and closes the client channel. Returns `false` if this server closed before accepting.
   */
  public fun acceptAndServeOne(): Boolean {
    val client = acceptClient() ?: return false
    serveChannel(client)
    return true
  }

  /**
   * Accepts and serves sequential client connections until [close] is called, reporting per-client
   * transport errors while open to [onClientError].
   */
  public fun serveUntilClosed(onClientError: (IOException) -> Unit = {}) {
    while (!closed.get()) {
      val client = acceptClient() ?: return
      try {
        serveChannel(client)
      } catch (ioError: IOException) {
        if (closed.get()) return
        onClientError(ioError)
      }
    }
  }

  /** Closes the listening socket channel and unlinks [socketPath] idempotently. */
  public override fun close() {
    if (!closed.compareAndSet(false, true)) return
    var closeFailure: Throwable? = null
    try {
      serverChannel.close()
    } catch (failure: IOException) {
      closeFailure = failure
    } finally {
      try {
        Files.deleteIfExists(socketPath)
      } catch (deleteFailure: IOException) {
        if (closeFailure != null) closeFailure.addSuppressed(deleteFailure)
        else closeFailure = deleteFailure
      }
    }
    if (closeFailure != null) throw closeFailure
  }

  private fun serveChannel(client: SocketChannel) {
    client.use { channel ->
      channel.configureBlocking(true)
      protocol.serve(Channels.newInputStream(channel), Channels.newOutputStream(channel))
    }
  }

  private fun acceptClient(): SocketChannel? =
    try {
      serverChannel.accept()
    } catch (closedError: AsynchronousCloseException) {
      if (closed.get()) null else throw closedError
    } catch (closedError: ClosedChannelException) {
      if (closed.get()) null else throw closedError
    }
}
