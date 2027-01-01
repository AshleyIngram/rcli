package codes.ingram.rcli.lib

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.layout.CanvasContent
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleLookupOperation
import androidx.compose.remote.core.operations.layout.PropertyKeys
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.Path
import java.util.Base64
import kotlinx.serialization.SerializationException

/**
 * Bidirectional NDJSON + binary-framed RemoteCompose streaming server for external non-JVM CLIs.
 *
 * Each [serve] call runs an isolated [EmbeddedRemoteComposeView] session emitting
 * [StreamOutboundMessage.Ready] followed by incremental [StreamOutboundMessage.Frame],
 * [StreamOutboundMessage.CompatibilityReport], [StreamOutboundMessage.HostAction],
 * [StreamOutboundMessage.FocusChanged], and [StreamOutboundMessage.Error] NDJSON messages.
 *
 * Inbound `.rc` documents may be sent as base64 [StreamInboundMessage.LoadDocument] NDJSON lines or
 * length-prefixed binary frames (`[BINARY_FRAME_MAGIC][4-byte big-endian length][.rc bytes]`).
 */
public class StreamProtocol(
  internal val player: RcliPlayer,
  internal val initialViewport: EmbeddedViewport = EmbeddedViewport.of(columns = 80, rows = 24),
  internal val initialTheme: TerminalTheme = TerminalTheme.UNKNOWN,
  internal val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
) {
  init {
    require(maxFrameBytes > 0) { "maxFrameBytes must be > 0, was $maxFrameBytes" }
    validateViewportBounds(initialViewport)
  }

  /**
   * Serves a single streaming session over [input] and [output] until EOF,
   * [StreamInboundMessage.Shutdown], or a fatal framing error. Safe for concurrent invocations.
   */
  public fun serve(input: InputStream, output: OutputStream) {
    StreamSession(this, input, output).run()
  }

  /**
   * Binds a Unix domain socket at [socketPath] via [UnixSocketStreamServer] and serves streaming
   * sessions until closed or, when [acceptSingleConnection] is `true`, after serving one client.
   */
  public fun serveUnixSocket(socketPath: Path, acceptSingleConnection: Boolean = false) {
    UnixSocketStreamServer.bind(socketPath).use { server ->
      if (acceptSingleConnection) server.acceptOne(::serve)
      else server.serveUntilClosed(handler = ::serve)
    }
  }

  public companion object {
    /** Default maximum byte length accepted for a single NDJSON line or binary `.rc` frame. */
    public const val DEFAULT_MAX_FRAME_BYTES: Int = 16 * 1024 * 1024

    /** Leading framing byte introducing a `[0x02][4-byte big-endian length][.rc bytes]` frame. */
    public const val BINARY_FRAME_MAGIC: Byte = 0x02

    /** Maximum viewport column count accepted on initialization or resize. */
    public const val MAX_VIEWPORT_COLS: Int = 2_048

    /** Maximum viewport row count accepted on initialization or resize. */
    public const val MAX_VIEWPORT_ROWS: Int = 2_048

    /** Maximum total cell count (`columns * rows`) accepted on initialization or resize. */
    public const val MAX_VIEWPORT_CELLS: Int = 262_144

    /** Decodes a single NDJSON line into a [StreamInboundMessage]. */
    public fun decodeInbound(line: String): StreamInboundMessage =
      STREAM_PROTOCOL_JSON.decodeFromString(StreamInboundMessage.serializer(), line)

    /** Encodes a [StreamInboundMessage] as a single NDJSON line without trailing newline. */
    public fun encodeInbound(message: StreamInboundMessage): String =
      STREAM_PROTOCOL_JSON.encodeToString(StreamInboundMessage.serializer(), message)

    /** Encodes a [StreamOutboundMessage] as a single NDJSON line without trailing newline. */
    public fun encodeOutbound(message: StreamOutboundMessage): String =
      STREAM_PROTOCOL_JSON.encodeToString(StreamOutboundMessage.serializer(), message)

    internal fun validateViewportBounds(viewport: EmbeddedViewport) {
      require(viewport.columns in 1..MAX_VIEWPORT_COLS) {
        "Viewport columns (${viewport.columns}) must be in 1..$MAX_VIEWPORT_COLS"
      }
      require(viewport.rows in 1..MAX_VIEWPORT_ROWS) {
        "Viewport rows (${viewport.rows}) must be in 1..$MAX_VIEWPORT_ROWS"
      }
      val totalCells = viewport.columns.toLong() * viewport.rows.toLong()
      require(totalCells <= MAX_VIEWPORT_CELLS.toLong()) {
        "Viewport cell count ($totalCells) exceeds maximum $MAX_VIEWPORT_CELLS"
      }
    }
  }
}

private class StreamSession(
  private val protocol: StreamProtocol,
  input: InputStream,
  output: OutputStream,
) {
  private val bufferedInput = BufferedInputStream(input)
  private val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
  private var activeContext: RemoteContext? = null
  private var candidateContext: RemoteContext? = null
  private var lastFocusedComponentId: Int? = null

  fun run() {
    val trackingProfile = ContextCapturingProfile(protocol.player.profile) { candidateContext = it }
    protocol.player
      .openStreamView(trackingProfile, protocol.initialViewport, protocol.initialTheme) {
        emit(it.toOutboundMessage())
      }
      .use { view ->
        emit(
          StreamOutboundMessage.Ready(
            view.profile.id,
            view.viewport.columns,
            view.viewport.rows,
            view.profile.capabilities.toStreamCapabilities(),
          ),
        )
        var running = true
        while (running) {
          running =
            when (val frame = readNextFrame(bufferedInput, protocol.maxFrameBytes)) {
              InboundFrame.EndOfStream -> false
              is InboundFrame.JsonLine -> handleJsonLine(view, frame.text)
              is InboundFrame.BinaryDocument -> {
                loadDocumentBytes(view, frame.bytes)
                true
              }
              is InboundFrame.FrameError -> {
                emit(StreamOutboundMessage.Error(frame.code, frame.message))
                !frame.fatal
              }
            }
        }
      }
  }

  private fun handleJsonLine(view: EmbeddedRemoteComposeView, line: String): Boolean {
    val message =
      try {
        StreamProtocol.decodeInbound(line)
      } catch (error: SerializationException) {
        emit(StreamOutboundMessage.Error("invalid_json", error.message ?: "Malformed NDJSON"))
        return true
      } catch (error: IllegalArgumentException) {
        emit(StreamOutboundMessage.Error("invalid_json", error.message ?: "Invalid NDJSON"))
        return true
      }
    return dispatchMessage(view, message)
  }

  private fun dispatchMessage(
    view: EmbeddedRemoteComposeView,
    message: StreamInboundMessage,
  ): Boolean {
    when (message) {
      is StreamInboundMessage.LoadDocument ->
        runOrError("invalid_document") {
          loadDocumentBytes(view, Base64.getDecoder().decode(message.dataBase64.trim()))
        }
      is StreamInboundMessage.SetVariable ->
        runOrError("invalid_variable") {
          val resolved = resolveVariableValue(message)
          if (message.clear) view.clearVariable(message.name)
          else view.setVariable(message.name, requireNotNull(resolved))
          if (view.hasDocument) emitCurrentFrame(view)
        }
      is StreamInboundMessage.SetTheme ->
        runOrError("invalid_theme") {
          view.setTheme(parseStreamTheme(message.theme))
          if (view.hasDocument) emitCurrentFrame(view)
        }
      is StreamInboundMessage.Resize -> handleResize(view, message)
      is StreamInboundMessage.KeyEvent ->
        runOrError("invalid_key_event") {
          view.dispatchKey(parseStreamKeyEvent(message))
          emitFocusChangedIfNeeded()
          if (view.hasDocument) emitCurrentFrame(view)
        }
      is StreamInboundMessage.MouseEvent ->
        runOrError("invalid_mouse_event") {
          view.dispatchPointer(parseStreamMouseEvent(message), viewportRelative = false)
          emitFocusChangedIfNeeded()
          if (view.hasDocument) emitCurrentFrame(view)
        }
      StreamInboundMessage.RequestFrame ->
        runOrError("invalid_request_frame") {
          check(view.hasDocument) { "Cannot render a frame before a document is loaded" }
          emitCurrentFrame(view)
        }
      StreamInboundMessage.Shutdown -> return false
    }
    return true
  }

  private fun loadDocumentBytes(view: EmbeddedRemoteComposeView, bytes: ByteArray) {
    runOrError("invalid_document") {
      candidateContext = null
      var loaded = false
      val report =
        try {
          view.loadDocument(bytes).also { loaded = true }
        } finally {
          if (loaded) activeContext = candidateContext
          candidateContext = null
        }
      emit(report.toOutboundMessage())
      emitFocusChangedIfNeeded()
      emitCurrentFrame(view)
    }
  }

  private fun handleResize(view: EmbeddedRemoteComposeView, message: StreamInboundMessage.Resize) {
    runOrError("invalid_resize") {
      val cur = view.viewport
      val metrics =
        TerminalMetrics(
          message.columns,
          message.rows,
          message.cellPixelWidth ?: cur.metrics.cellPixelWidth,
          message.cellPixelHeight ?: cur.metrics.cellPixelHeight,
          message.density ?: cur.metrics.density,
        )
      val next =
        EmbeddedViewport(
          metrics,
          message.originCol ?: cur.originCol,
          message.originRow ?: cur.originRow,
          message.inlineMode ?: cur.inlineMode,
        )
      StreamProtocol.validateViewportBounds(next)
      view.setViewport(next)
      if (view.hasDocument) emitCurrentFrame(view)
    }
  }

  private fun emitCurrentFrame(view: EmbeddedRemoteComposeView) {
    val result = view.renderFrame()
    val wire = view.emitDiff(result.frame)
    emit(
      StreamOutboundMessage.Frame(
        wire,
        view.viewport.columns,
        view.viewport.rows,
        result.needsRepaint,
        result.nextWakeDelayMs,
      ),
    )
  }

  private fun emitFocusChangedIfNeeded() {
    val current = resolveFocusedComponentId(activeContext)
    if (current != lastFocusedComponentId) {
      lastFocusedComponentId = current
      emit(StreamOutboundMessage.FocusChanged(current))
    }
  }

  private fun emit(message: StreamOutboundMessage) {
    writer.write(StreamProtocol.encodeOutbound(message))
    writer.newLine()
    writer.flush()
  }

  private inline fun runOrError(code: String, block: () -> Unit) {
    try {
      block()
    } catch (error: IllegalArgumentException) {
      emit(StreamOutboundMessage.Error(code, error.message ?: "Invalid request"))
    } catch (error: IllegalStateException) {
      emit(StreamOutboundMessage.Error(code, error.message ?: "Invalid session state"))
    }
  }
}

private class ContextCapturingProfile(
  private val delegate: TerminalProfile,
  private val onContextCaptured: (RemoteContext) -> Unit,
) : TerminalProfile by delegate {
  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext {
    onContextCaptured(context)
    return delegate.createPaintContext(context, metrics, surface)
  }
}

private sealed interface InboundFrame {
  data object EndOfStream : InboundFrame

  class JsonLine(val text: String) : InboundFrame

  class BinaryDocument(val bytes: ByteArray) : InboundFrame

  class FrameError(val code: String, val message: String, val fatal: Boolean) : InboundFrame
}

private fun readNextFrame(input: BufferedInputStream, maxFrameBytes: Int): InboundFrame {
  while (true) {
    when (val first = input.read()) {
      -1 -> return InboundFrame.EndOfStream
      '\n'.code,
      '\r'.code -> continue
      StreamProtocol.BINARY_FRAME_MAGIC.toInt() -> return readBinaryFrame(input, maxFrameBytes)
      else -> return readJsonLine(first, input, maxFrameBytes)
    }
  }
}

private fun readBinaryFrame(input: InputStream, maxFrameBytes: Int): InboundFrame {
  val hdr =
    readExactBytes(input, Int.SIZE_BYTES)
      ?: return InboundFrame.FrameError("invalid_binary_frame", "Truncated binary header", true)
  val len =
    ((hdr[0].toInt() and 0xFF) shl 24) or
      ((hdr[1].toInt() and 0xFF) shl 16) or
      ((hdr[2].toInt() and 0xFF) shl 8) or
      (hdr[3].toInt() and 0xFF)
  return when {
    len < 0 -> InboundFrame.FrameError("invalid_binary_frame", "Negative binary length: $len", true)
    len > maxFrameBytes ->
      InboundFrame.FrameError("frame_too_large", "Binary length ($len) > $maxFrameBytes", true)
    else ->
      readExactBytes(input, len)?.let(InboundFrame::BinaryDocument)
        ?: InboundFrame.FrameError(
          "invalid_binary_frame",
          "Truncated binary payload ($len B)",
          true,
        )
  }
}

private fun readJsonLine(firstByte: Int, input: InputStream, maxFrameBytes: Int): InboundFrame {
  val buffer = ByteArrayOutputStream().apply { write(firstByte) }
  var next = input.read()
  while (next != -1 && next != '\n'.code) {
    if (buffer.size() >= maxFrameBytes) {
      return InboundFrame.FrameError("frame_too_large", "NDJSON line > $maxFrameBytes bytes", true)
    }
    buffer.write(next)
    next = input.read()
  }
  val raw = buffer.toByteArray()
  val end =
    if (raw.isNotEmpty() && raw[raw.lastIndex] == '\r'.code.toByte()) raw.size - 1 else raw.size
  return InboundFrame.JsonLine(String(raw, 0, end, Charsets.UTF_8))
}

private fun readExactBytes(input: InputStream, length: Int): ByteArray? {
  val bytes = ByteArray(length)
  var offset = 0
  while (offset < length) {
    val count = input.read(bytes, offset, length - offset)
    if (count < 0) return null
    offset += count
  }
  return bytes
}

private fun resolveFocusedComponentId(context: RemoteContext?): Int? {
  val document = context?.document ?: return null
  val focusManager = document.focusManager
  val root = document.rootLayoutComponent
  if (root == null || !focusManager.hasFocusedComponent(context)) return null
  val focusable = ArrayList<Component>()
  collectFocusableComponents(context, root, focusable)
  val lookups = LinkedHashMap<Component, MutableList<PropertyBundleLookupOperation>>()
  collectFocusedLookups(document, document.operations, lookups)
  val byLookup = focusable.firstOrNull { comp ->
    val list = lookups[comp]
    !list.isNullOrEmpty() && context.getInteger(list.first().valueId) != 0
  }
  val focusedBounds = FloatArray(4)
  val candidateBounds = FloatArray(4)
  return byLookup?.componentId
    ?: if (focusManager.getFocusedBounds(context, focusedBounds)) {
      focusable
        .firstOrNull { comp ->
          lookups[comp].isNullOrEmpty() &&
            computeComponentBounds(comp, candidateBounds) &&
            candidateBounds.contentEquals(focusedBounds)
        }
        ?.componentId
    } else {
      null
    }
}

private fun collectFocusableComponents(
  context: RemoteContext,
  component: Component,
  out: MutableList<Component>,
) {
  if (!Component.Visibility.isVisible(component.getMeasureVisibility(context))) return
  val bundle = component.propertyBundle
  if (
    bundle != null &&
      bundle.hasProperty(PropertyKeys.FOCUSED) &&
      bundle.getValue(PropertyKeys.CAN_FOCUS, FocusManager.CAN_FOCUS_TRUE) != 0
  ) {
    out.add(component)
  }
  if (component is LayoutComponent) {
    for (child in component.childrenComponents) collectFocusableComponents(context, child, out)
  } else {
    for (op in component.list) if (op is Component) collectFocusableComponents(context, op, out)
  }
}

private fun collectFocusedLookups(
  document: CoreDocument,
  operations: List<Operation>?,
  out: MutableMap<Component, MutableList<PropertyBundleLookupOperation>>,
) {
  if (operations == null) return
  for (op in operations) {
    if (op is PropertyBundleLookupOperation && op.propertyId == PropertyKeys.FOCUSED) {
      val raw = document.getComponent(op.componentId)
      val target = if (raw is LayoutComponentContent || raw is CanvasContent) raw.parent else raw
      if (target != null) out.getOrPut(target) { ArrayList(1) }.add(op)
    }
    if (op is Container) collectFocusedLookups(document, op.list, out)
  }
}

private fun computeComponentBounds(component: Component, out: FloatArray): Boolean {
  val width = component.width
  val height = component.height
  if (width <= 0f || height <= 0f) return false
  var x = 0f
  var y = 0f
  var current: Component? = component
  while (current != null) {
    x += current.x
    y += current.y
    if (current is LayoutComponent && current !== component) {
      x += current.paddingLeft + current.scrollX
      y += current.paddingTop + current.scrollY
    }
    current = current.parent
  }
  out[0] = x
  out[1] = y
  out[2] = x + width
  out[3] = y + height
  return true
}
