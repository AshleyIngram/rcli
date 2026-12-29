package codes.ingram.rcli.lib

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.ConnectException
import java.net.ProtocolFamily
import java.net.SocketAddress
import java.net.StandardProtocolFamily
import java.nio.channels.Channels
import java.nio.channels.ClosedChannelException
import java.nio.channels.SelectableChannel
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Reflective JDK 16+ Unix domain socket factory compiling cleanly under `-Xjdk-release=11`.
 *
 * Uses only public `java.base` APIs (`UnixDomainSocketAddress.of(Path)`,
 * `StandardProtocolFamily.UNIX`, `ServerSocketChannel.open(ProtocolFamily)`, and
 * `SocketChannel.open(ProtocolFamily)`), returning blocking JDK 11 NIO channels safe for
 * [Channels.newInputStream] and [Channels.newOutputStream].
 */
public object UnixDomainSocketSupport {
  /** Portable `sun_path` UTF-8 byte limit (OpenJDK `sizeof(sun_path) - 2` = 102 on macOS/BSD). */
  public const val MAX_UNIX_SOCKET_PATH_BYTES: Int = 102

  private const val POSIX_FILE_TYPE_MASK: Int = 0xF000
  private const val POSIX_SOCKET_TYPE: Int = 0xC000

  private class ReflectiveBindings(
    val unixFamily: ProtocolFamily,
    val addressOfPath: Method,
    val openServer: Method,
    val openClient: Method,
  ) {
    fun addressOf(socketPath: Path): SocketAddress =
      invokeUnwrapping { addressOfPath.invoke(null, socketPath) } as SocketAddress

    fun openChannel(openMethod: Method): SelectableChannel =
      invokeUnwrapping { openMethod.invoke(null, unixFamily) } as SelectableChannel
  }

  private val resolved: Pair<ReflectiveBindings?, String?> by lazy(::resolveBindings)

  /** Returns `true` when the runtime JDK supports NIO Unix domain sockets (JDK 16+). */
  public fun isSupported(): Boolean = resolved.first != null

  /**
   * Opens and binds a blocking [ServerSocketChannel] on Unix domain socket [socketPath].
   *
   * If an entry already exists at [socketPath], its POSIX mode is verified without following
   * symlinks: non-socket files (regular files, symlinks, directories, FIFOs) are rejected without
   * modification, active listening sockets are detected via a liveness probe and rejected without
   * unlinking, and only dead stale sockets are unlinked before binding.
   */
  public fun openServer(socketPath: Path): ServerSocketChannel {
    val bindings = requireBindings()
    validateSocketPath(socketPath)
    removeStaleSocketIfPresent(bindings, socketPath)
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
    val address = bindings.addressOf(socketPath)
    val channel = bindings.openChannel(openMethod)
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

  private fun removeStaleSocketIfPresent(bindings: ReflectiveBindings, socketPath: Path) {
    if (!Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)) return
    val mode = readPosixModeOrNull(socketPath) ?: return
    if ((mode and POSIX_FILE_TYPE_MASK) != POSIX_SOCKET_TYPE) {
      throw IOException("Refusing to overwrite non-socket path: $socketPath")
    }
    if (isSocketListenerActive(bindings, socketPath)) {
      throw IOException("Socket path is already in use by an active listener: $socketPath")
    }
    Files.deleteIfExists(socketPath)
  }

  private fun readPosixModeOrNull(socketPath: Path): Int? =
    try {
      val mode = Files.getAttribute(socketPath, "unix:mode", LinkOption.NOFOLLOW_LINKS)
      mode as? Int ?: throw IOException("Unable to read POSIX file mode for path: $socketPath")
    } catch (_: NoSuchFileException) {
      null
    } catch (unsupported: UnsupportedOperationException) {
      throw IOException(
        "Unable to verify POSIX socket type for existing path: $socketPath",
        unsupported,
      )
    }

  private fun isSocketListenerActive(bindings: ReflectiveBindings, socketPath: Path): Boolean {
    val address = bindings.addressOf(socketPath)
    val probe = bindings.openChannel(bindings.openClient) as SocketChannel
    return probe.use { channel ->
      channel.configureBlocking(true)
      try {
        channel.connect(address)
      } catch (_: ConnectException) {
        false
      } catch (_: NoSuchFileException) {
        false
      } catch (ioError: IOException) {
        if (!Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)) {
          false
        } else {
          throw ioError
        }
      }
    }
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

/**
 * Bound Unix domain socket server handle for sequential stream sessions.
 *
 * Close this handle (e.g., via `.use {}`) to close the listening channel, unblock any active client
 * session, and unlink [socketPath].
 */
public class UnixSocketStreamServer
internal constructor(
  /** Filesystem path bound by this Unix domain socket server. */
  public val socketPath: Path,
  private val serverChannel: ServerSocketChannel,
) : AutoCloseable {
  private val closed: AtomicBoolean = AtomicBoolean(false)
  private val activeClient: AtomicReference<SocketChannel?> = AtomicReference(null)

  /** Whether [close] has been invoked on this server. */
  public val isClosed: Boolean
    get() = closed.get()

  /**
   * Accepts one client connection, invokes [handler] with blocking input/output streams, and closes
   * the client channel. Returns `false` if this server closed before accepting.
   */
  public fun acceptOne(handler: (InputStream, OutputStream) -> Unit): Boolean {
    val client = acceptClient() ?: return false
    serveChannel(client, handler)
    return true
  }

  /**
   * Accepts and serves sequential client connections until [close] is called, reporting per-client
   * [IOException] failures while open to [onClientError].
   */
  public fun serveUntilClosed(
    onClientError: (IOException) -> Unit = {},
    handler: (InputStream, OutputStream) -> Unit,
  ) {
    while (!closed.get()) {
      val client = acceptClient() ?: return
      try {
        serveChannel(client, handler)
      } catch (ioError: IOException) {
        if (closed.get()) return
        onClientError(ioError)
      }
    }
  }

  /**
   * Closes the listening socket channel, closes any currently connected client channel to unblock
   * in-flight reads, and unlinks [socketPath] idempotently.
   */
  public override fun close() {
    if (!closed.compareAndSet(false, true)) return
    var closeFailure: Throwable? = null
    closeFailure = closeQuietly(closeFailure) { serverChannel.close() }
    closeFailure = closeQuietly(closeFailure) { activeClient.getAndSet(null)?.close() }
    closeFailure = closeQuietly(closeFailure) { Files.deleteIfExists(socketPath) }
    if (closeFailure != null) throw closeFailure
  }

  private fun serveChannel(client: SocketChannel, handler: (InputStream, OutputStream) -> Unit) {
    activeClient.set(client)
    if (closed.get()) {
      activeClient.compareAndSet(client, null)
      client.close()
      return
    }
    try {
      client.use { channel ->
        channel.configureBlocking(true)
        handler(Channels.newInputStream(channel), Channels.newOutputStream(channel))
      }
    } catch (closedError: ClosedChannelException) {
      if (!closed.get()) throw closedError
    } finally {
      activeClient.compareAndSet(client, null)
    }
  }

  private fun acceptClient(): SocketChannel? =
    try {
      serverChannel.accept()
    } catch (closedError: ClosedChannelException) {
      if (closed.get()) null else throw closedError
    }

  private inline fun closeQuietly(prior: Throwable?, block: () -> Unit): Throwable? =
    try {
      block()
      prior
    } catch (failure: IOException) {
      if (prior != null) {
        prior.addSuppressed(failure)
        prior
      } else {
        failure
      }
    }

  public companion object {
    /**
     * Opens and binds a new [UnixSocketStreamServer] on [socketPath].
     *
     * If binding fails, no server handle is created and [socketPath] is not unlinked by this class.
     */
    public fun bind(socketPath: Path): UnixSocketStreamServer =
      UnixSocketStreamServer(socketPath, UnixDomainSocketSupport.openServer(socketPath))
  }
}
