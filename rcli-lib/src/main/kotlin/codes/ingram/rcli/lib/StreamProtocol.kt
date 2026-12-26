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
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Path
import java.util.Base64
import kotlinx.serialization.SerializationException

/**
 * Out-of-process streaming host protocol for embedding RemoteCompose UI over stdin/stdout pipes or
 * Unix domain sockets.
 *
 * Accepts interleaved NDJSON control lines (`load_document`, `set_variable`, `set_theme`, `resize`,
 * `key_event`, `mouse_event`, `shutdown`) and length-prefixed binary `.rc` document frames
 * (`"RCLI"` magic + 4-byte big-endian length + raw `.rc` payload) on the same input stream, and
 * emits NDJSON responses (`ready`, `compatibility_report`, `host_action`, `focus_changed`, `frame`,
 * and `error`) on the output stream.
 */
public class StreamProtocol(
  private val player: RcliPlayer = RcliPlayer.standard(),
  private val initialViewport: EmbeddedViewport = EmbeddedViewport.of(80, 24),
  private val emitFrames: Boolean = true,
  private val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
) {
  init {
    require(maxFrameBytes > 0) { "maxFrameBytes must be > 0, was $maxFrameBytes" }
  }

  /**
   * Runs a synchronous streaming session over [input] and [output] until `shutdown` or EOF, always
   * closing its [EmbeddedRemoteComposeView] before returning.
   */
  public fun serve(input: InputStream, output: OutputStream) {
    val bufferedInput = if (input is BufferedInputStream) input else BufferedInputStream(input)
    SessionState(output).run(bufferedInput)
  }

  /** Binds a Unix domain socket at [socketPath] and returns an [AutoCloseable] server handle. */
  public fun openUnixSocketServer(socketPath: Path): UnixSocketStreamServer =
    UnixSocketStreamServer(
      socketPath = socketPath,
      serverChannel = UnixDomainSocketSupport.openServer(socketPath),
      protocol = this,
    )

  /**
   * Binds a Unix domain socket at [socketPath], serves either a single connection
   * ([acceptSingleConnection] = `true`) or sequential connections until closed, and unlinks
   * [socketPath] on exit.
   */
  public fun serveUnixSocket(socketPath: Path, acceptSingleConnection: Boolean = false) {
    openUnixSocketServer(socketPath).use { server ->
      if (acceptSingleConnection) server.acceptAndServeOne() else server.serveUntilClosed()
    }
  }

  private inner class SessionState(private val output: OutputStream) {
    private val pendingHostActions: ArrayDeque<HostActionEvent> = ArrayDeque()
    private var candidateContext: RemoteContext? = null
    private var activeContext: RemoteContext? = null
    private var lastFocusedComponentId: Int? = null
    private var shutdownRequested: Boolean = false

    fun run(input: BufferedInputStream) {
      val observingProfile = ContextObservingProfile(player.profile) { candidateContext = it }
      player
        .openObservedEmbeddedView(
          viewport = initialViewport,
          profileOverride = observingProfile,
          onHostAction = { pendingHostActions.addLast(it) },
        )
        .use { view ->
          writeMessage(
            StreamOutboundMessage.Ready(
              profileId = player.profile.id,
              columns = initialViewport.columns,
              rows = initialViewport.rows,
              capabilities = StreamCapabilities.from(player.profile.capabilities),
            ),
          )
          processLoop(input, view)
        }
    }

    private fun processLoop(input: BufferedInputStream, view: EmbeddedRemoteComposeView) {
      while (!shutdownRequested) {
        when (val frame = readNextFrame(input, maxFrameBytes)) {
          InboundFrame.EndOfStream -> return
          is InboundFrame.BinaryDocument -> loadDocumentBytes(view, frame.bytes)
          is InboundFrame.TextLine -> handleTextLine(view, frame.line)
          is InboundFrame.FrameError -> {
            writeError(frame.code, frame.message)
            if (frame.fatal) return
          }
        }
      }
    }

    private fun handleTextLine(view: EmbeddedRemoteComposeView, line: String) {
      val message =
        try {
          decodeInbound(line)
        } catch (error: SerializationException) {
          writeError("invalid_json", error.message ?: "Malformed JSON message")
          return
        } catch (error: IllegalArgumentException) {
          writeError("invalid_json", error.message ?: "Invalid JSON message")
          return
        }
      when (message) {
        is StreamInboundMessage.LoadDocument -> handleLoadDocument(view, message)
        is StreamInboundMessage.SetVariable -> handleSetVariable(view, message)
        is StreamInboundMessage.SetTheme -> handleSetTheme(view, message)
        is StreamInboundMessage.Resize -> handleResize(view, message)
        is StreamInboundMessage.KeyEvent -> handleKeyEvent(view, message)
        is StreamInboundMessage.MouseEvent -> handleMouseEvent(view, message)
        StreamInboundMessage.Shutdown -> shutdownRequested = true
      }
    }

    private fun handleLoadDocument(
      view: EmbeddedRemoteComposeView,
      message: StreamInboundMessage.LoadDocument,
    ) {
      val bytes =
        runOrError("invalid_base64", "Invalid base64 payload") {
          Base64.getDecoder().decode(message.dataBase64)
        } ?: return
      if (bytes.size > maxFrameBytes) {
        writeError(
          "frame_too_large",
          "Decoded document size (${bytes.size} bytes) exceeds maxFrameBytes ($maxFrameBytes)",
        )
        return
      }
      loadDocumentBytes(view, bytes)
    }

    private fun loadDocumentBytes(view: EmbeddedRemoteComposeView, bytes: ByteArray) {
      candidateContext = null
      pendingHostActions.clear()
      val report =
        runOrError("invalid_document", "Malformed RemoteCompose document") {
          view.loadDocument(bytes)
        }
          ?: run {
            pendingHostActions.clear()
            return
          }
      activeContext = candidateContext
      writeMessage(report.toOutboundMessage())
      flushHostActions()
      renderAndEmit(view)
    }

    private fun handleSetVariable(
      view: EmbeddedRemoteComposeView,
      message: StreamInboundMessage.SetVariable,
    ) {
      val ok =
        runOrError("invalid_variable", "Invalid variable override") {
          val resolved = resolveVariableValue(message)
          if (resolved == null) view.clearVariable(message.name)
          else view.setVariable(message.name, resolved)
          true
        }
      if (ok != null && view.hasDocument) renderAndEmit(view)
    }

    private fun handleSetTheme(
      view: EmbeddedRemoteComposeView,
      message: StreamInboundMessage.SetTheme,
    ) {
      val parsed =
        runOrError("invalid_theme", "Invalid theme") { parseStreamTheme(message.theme) } ?: return
      view.setTheme(parsed)
      if (view.hasDocument) renderAndEmit(view)
    }

    private fun handleResize(
      view: EmbeddedRemoteComposeView,
      message: StreamInboundMessage.Resize,
    ) {
      val current = view.viewport.metrics
      val cellWidth = message.cellPixelWidth ?: current.cellPixelWidth
      val cellHeight = message.cellPixelHeight ?: current.cellPixelHeight
      val density =
        message.density
          ?: if (message.cellPixelHeight != null) {
            cellHeight / TerminalMetrics.DEFAULT_CELL_PIXEL_HEIGHT
          } else {
            current.density
          }
      val newViewport =
        runOrError("invalid_resize", "Invalid viewport dimensions") {
          EmbeddedViewport(
            metrics =
              TerminalMetrics(message.columns, message.rows, cellWidth, cellHeight, density),
            originCol = message.originCol,
            originRow = message.originRow,
            inlineMode = message.inlineMode,
          )
        } ?: return
      view.setViewport(newViewport)
      flushHostActions()
      if (view.hasDocument) renderAndEmit(view)
    }

    private fun handleKeyEvent(
      view: EmbeddedRemoteComposeView,
      message: StreamInboundMessage.KeyEvent,
    ) {
      val event =
        runOrError("invalid_key_event", "Invalid key event") { parseStreamKeyEvent(message) }
          ?: return
      if (!view.hasDocument) return
      view.dispatchKey(event)
      emitFocusIfChanged()
      flushHostActions()
      renderAndEmit(view)
    }

    private fun handleMouseEvent(
      view: EmbeddedRemoteComposeView,
      message: StreamInboundMessage.MouseEvent,
    ) {
      val event =
        runOrError("invalid_mouse_event", "Invalid mouse event") { parseStreamMouseEvent(message) }
          ?: return
      if (!view.hasDocument) return
      view.dispatchPointer(event)
      emitFocusIfChanged()
      flushHostActions()
      renderAndEmit(view)
    }

    private fun renderAndEmit(view: EmbeddedRemoteComposeView) {
      val result = view.renderFrame()
      flushHostActions()
      emitFocusIfChanged()
      if (emitFrames) {
        writeMessage(
          StreamOutboundMessage.Frame(
            wire = view.emitDiff(result.frame),
            columns = result.frame.grid.columns,
            rows = result.frame.grid.rows,
            needsRepaint = result.needsRepaint,
            nextWakeDelayMs = result.nextWakeDelayMs,
          ),
        )
      }
    }

    private inline fun <T> runOrError(code: String, fallback: String, block: () -> T): T? =
      try {
        block()
      } catch (error: IllegalArgumentException) {
        writeError(code, error.message ?: fallback)
        null
      }

    private fun flushHostActions() {
      while (pendingHostActions.isNotEmpty()) {
        writeMessage(pendingHostActions.removeFirst().toOutboundMessage())
      }
    }

    private fun emitFocusIfChanged() {
      val currentFocus = resolveFocusedComponentId(activeContext)
      if (currentFocus != lastFocusedComponentId) {
        lastFocusedComponentId = currentFocus
        writeMessage(StreamOutboundMessage.FocusChanged(focusedComponentId = currentFocus))
      }
    }

    private fun writeError(code: String, message: String) {
      writeMessage(StreamOutboundMessage.Error(code = code, message = message))
    }

    private fun writeMessage(message: StreamOutboundMessage) {
      output.write(encodeOutbound(message).toByteArray(Charsets.UTF_8))
      output.write('\n'.code)
      output.flush()
    }
  }

  public companion object {
    /** Default maximum byte size enforced for both NDJSON lines and binary `.rc` payloads. */
    public const val DEFAULT_MAX_FRAME_BYTES: Int = 16 * 1024 * 1024

    /** 4-byte ASCII prefix introducing length-prefixed binary `.rc` frames. */
    public const val BINARY_FRAME_MAGIC: String = "RCLI"

    private val BINARY_MAGIC_BYTES: ByteArray = BINARY_FRAME_MAGIC.toByteArray(Charsets.US_ASCII)

    /** Encodes an outbound [StreamOutboundMessage] as a single-line JSON string. */
    public fun encodeOutbound(message: StreamOutboundMessage): String =
      STREAM_PROTOCOL_JSON.encodeToString(StreamOutboundMessage.serializer(), message)

    /** Decodes a single NDJSON line into a [StreamInboundMessage]. */
    public fun decodeInbound(line: String): StreamInboundMessage =
      STREAM_PROTOCOL_JSON.decodeFromString(StreamInboundMessage.serializer(), line)

    /** Decodes a single NDJSON line into a [StreamOutboundMessage]. */
    public fun decodeOutbound(line: String): StreamOutboundMessage =
      STREAM_PROTOCOL_JSON.decodeFromString(StreamOutboundMessage.serializer(), line)

    /**
     * Writes a length-prefixed binary `.rc` document frame (`"RCLI"` + 4-byte big-endian
     * length + [documentBytes]) to [output] and flushes.
     */
    public fun writeBinaryDocumentFrame(output: OutputStream, documentBytes: ByteArray) {
      require(documentBytes.isNotEmpty()) { "documentBytes must not be empty" }
      output.write(BINARY_MAGIC_BYTES)
      output.write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(documentBytes.size).array())
      output.write(documentBytes)
      output.flush()
    }
  }
}

private sealed interface InboundFrame {
  data object EndOfStream : InboundFrame

  data class TextLine(val line: String) : InboundFrame

  data class BinaryDocument(val bytes: ByteArray) : InboundFrame

  data class FrameError(val code: String, val message: String, val fatal: Boolean) : InboundFrame
}

private fun readNextFrame(input: BufferedInputStream, maxFrameBytes: Int): InboundFrame {
  var resolved: InboundFrame? = null
  while (resolved == null) {
    val first = input.read()
    resolved =
      when {
        first == -1 -> InboundFrame.EndOfStream
        first == '\n'.code || first == '\r'.code -> null
        first == 'R'.code && matchRemainingBinaryMagic(input) ->
          readBinaryPayload(input, maxFrameBytes)
        else -> readBoundedTextLine(input, first, maxFrameBytes)
      }
  }
  return resolved
}

private fun matchRemainingBinaryMagic(input: BufferedInputStream): Boolean {
  input.mark(3)
  val matched = input.read() == 'C'.code && input.read() == 'L'.code && input.read() == 'I'.code
  if (!matched) input.reset()
  return matched
}

private fun readBinaryPayload(input: BufferedInputStream, maxFrameBytes: Int): InboundFrame {
  val lengthBytes =
    readExactBytes(input, Int.SIZE_BYTES)
      ?: return InboundFrame.FrameError(
        code = "invalid_binary_frame",
        message = "Truncated binary frame length header",
        fatal = true,
      )
  val length = ByteBuffer.wrap(lengthBytes).int
  if (length <= 0) {
    return InboundFrame.FrameError(
      code = "invalid_binary_frame",
      message = "Binary frame length must be positive, was $length",
      fatal = false,
    )
  }
  if (length > maxFrameBytes) {
    return InboundFrame.FrameError(
      code = "frame_too_large",
      message = "Binary frame length ($length bytes) exceeds maxFrameBytes ($maxFrameBytes)",
      fatal = true,
    )
  }
  val payload = readExactBytes(input, length)
  return if (payload == null) {
    InboundFrame.FrameError(
      code = "invalid_binary_frame",
      message = "Truncated binary frame payload: expected $length bytes",
      fatal = true,
    )
  } else {
    InboundFrame.BinaryDocument(payload)
  }
}

private fun readExactBytes(input: InputStream, count: Int): ByteArray? {
  val buffer = ByteArray(count)
  var offset = 0
  while (offset < count) {
    val read = input.read(buffer, offset, count - offset)
    if (read == -1) return null
    offset += read
  }
  return buffer
}

private fun readBoundedTextLine(
  input: BufferedInputStream,
  firstByte: Int,
  maxFrameBytes: Int,
): InboundFrame? {
  val lineBytes = ByteArrayOutputStream()
  // Allow one extra byte before stripping an optional trailing '\r' in CRLF lines.
  val captureLimit = if (maxFrameBytes < Int.MAX_VALUE) maxFrameBytes + 1 else Int.MAX_VALUE
  var overflowed = false
  var current = firstByte
  while (current != -1 && current != '\n'.code) {
    if (!overflowed) {
      if (lineBytes.size() < captureLimit) lineBytes.write(current) else overflowed = true
    }
    current = input.read()
  }
  val rawBytes = lineBytes.toByteArray()
  val trimmedLength =
    if (!overflowed && rawBytes.isNotEmpty() && rawBytes.last() == '\r'.code.toByte()) {
      rawBytes.size - 1
    } else {
      rawBytes.size
    }
  if (overflowed || trimmedLength > maxFrameBytes) {
    return InboundFrame.FrameError(
      code = "frame_too_large",
      message = "NDJSON line exceeds maxFrameBytes ($maxFrameBytes)",
      fatal = false,
    )
  }
  val decoded =
    try {
      Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(rawBytes, 0, trimmedLength))
        .toString()
    } catch (error: CharacterCodingException) {
      return InboundFrame.FrameError(
        code = "invalid_json",
        message = "Invalid UTF-8 in NDJSON line: ${error.message}",
        fatal = false,
      )
    }
  return if (decoded.isBlank()) null else InboundFrame.TextLine(decoded)
}

private class ContextObservingProfile(
  private val delegate: TerminalProfile,
  private val onContextCreated: (RemoteContext) -> Unit,
) : TerminalProfile by delegate {
  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext {
    onContextCreated(context)
    return delegate.createPaintContext(context, metrics, surface)
  }
}

private fun resolveFocusedComponentId(context: RemoteContext?): Int? {
  val activeContext = context ?: return null
  val document = activeContext.document ?: return null
  val root = document.rootLayoutComponent ?: return null
  val focusManager = document.focusManager
  if (!focusManager.hasFocusedComponent(activeContext)) return null
  val focusable = mutableListOf<Component>()
  collectFocusableComponents(activeContext, root, focusable)
  if (focusable.isEmpty()) return null
  return scanFocusedLookups(activeContext, document, document.operations, focusable.toHashSet())
    ?: findFocusedIdViaBounds(activeContext, focusManager, focusable)
    ?: focusable
      .firstOrNull {
        it.propertyBundle?.getValue(PropertyKeys.FOCUSED, FocusManager.FOCUSED_FALSE) !=
          FocusManager.FOCUSED_FALSE
      }
      ?.componentId
}

private fun findFocusedIdViaBounds(
  context: RemoteContext,
  focusManager: FocusManager,
  focusable: List<Component>,
): Int? {
  val targetBounds = FloatArray(4)
  if (!focusManager.getFocusedBounds(context, targetBounds)) return null
  val candidateBounds = FloatArray(4)
  return focusable
    .firstOrNull {
      computeComponentBounds(it, candidateBounds) && candidateBounds.contentEquals(targetBounds)
    }
    ?.componentId
}

private fun scanFocusedLookups(
  context: RemoteContext,
  document: CoreDocument,
  operations: List<Operation?>,
  focusable: Set<Component>,
): Int? {
  for (operation in operations) {
    val focusedId = matchFocusedLookup(context, document, operation, focusable)
    if (focusedId != null) return focusedId
    if (operation is Container) {
      val nested = scanFocusedLookups(context, document, operation.list, focusable)
      if (nested != null) return nested
    }
  }
  return null
}

private fun matchFocusedLookup(
  context: RemoteContext,
  document: CoreDocument,
  operation: Operation?,
  focusable: Set<Component>,
): Int? {
  if (operation !is PropertyBundleLookupOperation || operation.propertyId != PropertyKeys.FOCUSED) {
    return null
  }
  val raw = document.getComponent(operation.componentId) ?: return null
  val target = if (raw is LayoutComponentContent || raw is CanvasContent) raw.parent else raw
  if (target == null || target !in focusable) return null
  return target.componentId.takeIf {
    context.getInteger(operation.valueId) != FocusManager.FOCUSED_FALSE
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
      bundle.getValue(PropertyKeys.CAN_FOCUS, FocusManager.CAN_FOCUS_TRUE) !=
        FocusManager.CAN_FOCUS_FALSE
  ) {
    out.add(component)
  }
  val children: List<Any?> =
    if (component is LayoutComponent) component.childrenComponents else component.list
  for (child in children) {
    if (child is Component) collectFocusableComponents(context, child, out)
  }
}

private fun computeComponentBounds(component: Component, out: FloatArray): Boolean {
  val width = component.width
  val height = component.height
  if (width <= 0f || height <= 0f) return false
  var left = 0f
  var top = 0f
  var current: Component? = component
  while (current != null) {
    left += current.x
    top += current.y
    if (current is LayoutComponent && current !== component) {
      left += current.paddingLeft + current.scrollX
      top += current.paddingTop + current.scrollY
    }
    current = current.parent
  }
  out[0] = left
  out[1] = top
  out[2] = left + width
  out[3] = top + height
  return true
}
