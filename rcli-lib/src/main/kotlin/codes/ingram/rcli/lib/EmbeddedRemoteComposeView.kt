package codes.ingram.rcli.lib

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Geometry and placement configuration for an [EmbeddedRemoteComposeView].
 *
 * In absolute mode (`inlineMode = false`), frames are positioned at 0-based screen cell origin
 * `([originCol], [originRow])`. In inline mode (`inlineMode = true`), [originRow] must be `0`
 * because inline emitters use relative cursor movement rather than absolute cursor addressing.
 */
public data class EmbeddedViewport(
  /** Viewport cell and pixel metrics. */
  public val metrics: TerminalMetrics,
  /** 0-based horizontal cell offset within the host terminal. */
  public val originCol: Int = 0,
  /** 0-based vertical cell offset within the host terminal (must be `0` in inline mode). */
  public val originRow: Int = 0,
  /** Whether frames are emitted inline using relative cursor movement instead of absolute CUP. */
  public val inlineMode: Boolean = false,
) {
  init {
    require(originCol >= 0) { "originCol must be >= 0, was $originCol" }
    require(originRow >= 0) { "originRow must be >= 0, was $originRow" }
    require(!inlineMode || originRow == 0) {
      "originRow must be 0 when inlineMode is enabled, was $originRow"
    }
    require(originCol.toLong() + metrics.columns.toLong() <= Int.MAX_VALUE) {
      "originCol ($originCol) + columns (${metrics.columns}) exceeds Int.MAX_VALUE"
    }
    require(originRow.toLong() + metrics.rows.toLong() <= Int.MAX_VALUE) {
      "originRow ($originRow) + rows (${metrics.rows}) exceeds Int.MAX_VALUE"
    }
  }

  /** Viewport width in terminal cell columns. */
  public val columns: Int
    get() = metrics.columns

  /** Viewport height in terminal cell rows. */
  public val rows: Int
    get() = metrics.rows

  public companion object {
    /** Creates an [EmbeddedViewport] with default cell pixel metrics for [columns] by [rows]. */
    public fun of(
      columns: Int,
      rows: Int,
      originCol: Int = 0,
      originRow: Int = 0,
      inlineMode: Boolean = false,
    ): EmbeddedViewport =
      EmbeddedViewport(
        metrics = TerminalMetrics(columns = columns, rows = rows),
        originCol = originCol,
        originRow = originRow,
        inlineMode = inlineMode,
      )
  }
}

internal class EmbeddedViewConfig(
  val profile: TerminalProfile,
  val emitterFactory: FrameEmitterFactory,
  val clock: RemoteClock,
  val bitmapLoader: BitmapLoader,
  val initialTheme: TerminalTheme,
  val onHostAction: (HostActionEvent) -> Unit,
  val onHaptic: (Int) -> Unit,
)

/**
 * Stateful, embeddable RemoteCompose view targeting a rectangular sub-viewport or inline region of
 * a host terminal UI.
 *
 * Manages an isolated [TerminalDocumentPlayer], a viewport-bound [TerminalFrameEmitter], wire diff
 * baseline tracking, sub-viewport pointer coordinate translation and capture tracking, and a hot
 * [hostActions] [SharedFlow] for reactive consumers.
 *
 * Instances are not thread-safe and must be confined to a single thread or dispatcher. Call [close]
 * when finished to release any [AutoCloseable] emitter resources.
 */
public class EmbeddedRemoteComposeView
internal constructor(
  private val config: EmbeddedViewConfig,
  initialViewport: EmbeddedViewport,
) : AutoCloseable {
  private val _hostActions: MutableSharedFlow<HostActionEvent> =
    MutableSharedFlow(
      replay = 0,
      extraBufferCapacity = HOST_ACTION_BUFFER_CAPACITY,
      onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

  /** Active [TerminalProfile] backing this view. */
  public val profile: TerminalProfile = config.profile

  /** Current viewport geometry and placement. */
  public var viewport: EmbeddedViewport = initialViewport
    private set

  /** Current [TerminalTheme] polarity applied to loaded documents. */
  public var theme: TerminalTheme = config.initialTheme
    private set

  /** Compatibility report for the currently loaded document, or `null` if none or closed. */
  public var compatibilityReport: ProfileCompatibilityReport? = null
    private set

  /** Whether a document is currently loaded in this view. */
  public val hasDocument: Boolean
    get() = compatibilityReport != null

  /** Most recent [RenderResult] returned by [renderFrame], or `null` if none since load/close. */
  public var lastRenderResult: RenderResult? = null
    private set

  /** Whether [close] has been invoked on this view. */
  public val isClosed: Boolean
    get() = closed

  /** Hot stream emitting every [HostActionEvent] triggered by the loaded document. */
  public val hostActions: SharedFlow<HostActionEvent> = _hostActions.asSharedFlow()

  private var closed: Boolean = false
  private var documentGeneration: Long = 0L
  private var emitter: TerminalFrameEmitter
  private var lastEmittedFrame: TerminalFrame? = null
  private var pointerActive: Boolean = false
  private var activeButton: MouseButton? = null
  private val player: TerminalDocumentPlayer

  init {
    emitter = config.emitterFactory.create(initialViewport)
    player =
      TerminalDocumentPlayer(
        profile = config.profile,
        clock = config.clock,
        bitmapLoader = config.bitmapLoader,
        onHostAction = { event ->
          if (!closed) {
            _hostActions.tryEmit(event)
            config.onHostAction(event)
          }
        },
        onHaptic = { hapticType ->
          if (!closed) {
            config.onHaptic(hapticType)
          }
        },
      )
    player.setViewport(initialViewport.metrics)
    player.setTheme(config.initialTheme)
  }

  /**
   * Decodes and loads a RemoteCompose `.rc` document from [bytes], replacing any previously loaded
   * document and returning its [ProfileCompatibilityReport].
   *
   * On failure, throws [IllegalArgumentException] without mutating the previously loaded document,
   * report, diff baseline, or active pointer state. On success, preserves the wire diff baseline
   * for same-size document swaps so inline and fullscreen views diff cleanly in place; call
   * [invalidateDiffBaseline] or [renderFullWire] to force a full redraw.
   *
   * @throws IllegalStateException if this view is closed.
   * @throws IllegalArgumentException if [bytes] is empty or malformed.
   */
  public fun loadDocument(bytes: ByteArray): ProfileCompatibilityReport {
    ensureOpen()
    val report = player.load(bytes.copyOf())
    if (!closed) {
      compatibilityReport = report
      lastRenderResult = null
      pointerActive = false
      activeButton = null
      documentGeneration += 1L
    }
    return report
  }

  /**
   * Updates the view's [viewport], recreating its [TerminalFrameEmitter], invalidating the diff
   * baseline, and resetting active pointer capture.
   *
   * No-op when [viewport] equals the current viewport. Atomic with respect to emitter creation and
   * player viewport updates: if either throws, the previous viewport, emitter, and baseline remain
   * intact.
   *
   * @throws IllegalStateException if this view is closed.
   */
  public fun setViewport(viewport: EmbeddedViewport) {
    ensureOpen()
    if (viewport == this.viewport) return
    val newEmitter = config.emitterFactory.create(viewport)
    val previousEmitter: TerminalFrameEmitter
    val wasPointerActive: Boolean
    val hadDocument: Boolean
    var committed = false
    try {
      player.setViewport(viewport.metrics)
      previousEmitter = emitter
      wasPointerActive = pointerActive
      hadDocument = hasDocument
      this.viewport = viewport
      emitter = newEmitter
      lastEmittedFrame = null
      pointerActive = false
      activeButton = null
      committed = true
    } finally {
      if (!committed) {
        (newEmitter as? AutoCloseable)?.close()
      }
    }
    val cancelGesture = {
      if (wasPointerActive && hadDocument) {
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 0, row = 0))
      }
    }
    val closeablePrevious = previousEmitter as? AutoCloseable
    if (closeablePrevious != null) {
      closeablePrevious.use { cancelGesture() }
    } else {
      cancelGesture()
    }
  }

  /**
   * Resizes the viewport to [columns] by [rows] while preserving cell pixel size, density, origin,
   * and inline mode.
   *
   * @throws IllegalStateException if this view is closed.
   * @throws IllegalArgumentException if [columns] or [rows] is invalid or overflows with origin.
   */
  public fun resize(columns: Int, rows: Int) {
    ensureOpen()
    setViewport(viewport.copy(metrics = viewport.metrics.copy(columns = columns, rows = rows)))
  }

  /**
   * Sets the active [TerminalTheme] polarity applied to the loaded document.
   *
   * @throws IllegalStateException if this view is closed.
   */
  public fun setTheme(theme: TerminalTheme) {
    ensureOpen()
    this.theme = theme
    player.setTheme(theme)
  }

  /**
   * Registers or updates a named variable override on the underlying player.
   *
   * @throws IllegalStateException if this view is closed.
   * @throws IllegalArgumentException if [name] is blank or [value] is an unsupported type.
   */
  public fun setVariable(name: String, value: Any) {
    ensureOpen()
    player.setVariableOverride(name, value)
  }

  /**
   * Clears any previously registered variable override for [name].
   *
   * @throws IllegalStateException if this view is closed.
   * @throws IllegalArgumentException if [name] is blank.
   */
  public fun clearVariable(name: String) {
    ensureOpen()
    player.clearVariableOverride(name)
  }

  /**
   * Dispatches a keyboard [event] into the loaded document.
   *
   * @throws IllegalStateException if this view is closed.
   */
  public fun dispatchKey(event: TerminalInputEvent.Key): Boolean {
    ensureOpen()
    return player.dispatchKey(event)
  }

  /**
   * Dispatches a pointer [event] into the loaded document, translating host-global coordinates into
   * viewport-local space unless [viewportRelative] is `true`.
   *
   * Out-of-bounds `DOWN` and `SCROLL` events are rejected without forwarding. Once a `DOWN` begins
   * inside the viewport, subsequent `MOVE` events are forwarded to support drag/scrub interactions;
   * releasing (`UP`) outside the viewport cancels the gesture (`PointerKind.CANCEL`) so touch state
   * resets cleanly without triggering a click.
   *
   * @throws IllegalStateException if this view is closed.
   */
  public fun dispatchPointer(
    event: TerminalInputEvent.Pointer,
    viewportRelative: Boolean = false,
  ): Boolean {
    ensureOpen()
    if (!hasDocument) return false

    val translated = translatePointer(event, viewport, viewportRelative)
    if (translated == null) {
      return cancelActiveGestureIfNeeded(event)
    }

    return when (event.kind) {
      PointerKind.DOWN -> {
        if (!translated.inBounds) {
          false
        } else {
          pointerActive = true
          activeButton = event.button
          player.dispatchPointer(translated.event)
        }
      }
      PointerKind.SCROLL -> dispatchPointerScroll(translated)
      PointerKind.MOVE -> if (!pointerActive) false else player.dispatchPointer(translated.event)
      PointerKind.UP -> dispatchPointerUp(event, translated)
      PointerKind.CANCEL -> {
        if (!pointerActive) {
          false
        } else {
          pointerActive = false
          activeButton = null
          player.dispatchPointer(translated.event)
        }
      }
    }
  }

  /**
   * Paints a single frame of the loaded document and updates [lastRenderResult] without advancing
   * the wire diff baseline.
   *
   * Pair with [emitDiff] or [emitFull] to inspect [RenderResult] metadata and emit wire bytes from
   * a single paint pass.
   *
   * @throws IllegalStateException if this view is closed or no document is loaded.
   */
  public fun renderFrame(): RenderResult {
    ensureOpen()
    val generation = documentGeneration
    val result = player.renderFrame()
    if (!closed && documentGeneration == generation) {
      lastRenderResult = result
    }
    return result
  }

  /**
   * Encodes [frame] as an incremental diff against the last emitted wire frame (or a full frame if
   * no baseline is active) and advances the baseline only after emission succeeds.
   *
   * @throws IllegalStateException if this view is closed.
   * @throws IllegalArgumentException if [frame] dimensions do not match [viewport].
   */
  public fun emitDiff(frame: TerminalFrame): String {
    ensureOpen()
    require(frame.grid.columns == viewport.columns && frame.grid.rows == viewport.rows) {
      "Frame dimensions (${frame.grid.columns}x${frame.grid.rows}) must match viewport " +
        "(${viewport.columns}x${viewport.rows})"
    }
    val wire = emitter.emitDiff(lastEmittedFrame, frame)
    lastEmittedFrame = frame
    return wire
  }

  /**
   * Encodes [frame] as a complete frame and updates the wire diff baseline only after emission
   * succeeds.
   *
   * @throws IllegalStateException if this view is closed.
   * @throws IllegalArgumentException if [frame] dimensions do not match [viewport].
   */
  public fun emitFull(frame: TerminalFrame): String {
    ensureOpen()
    require(frame.grid.columns == viewport.columns && frame.grid.rows == viewport.rows) {
      "Frame dimensions (${frame.grid.columns}x${frame.grid.rows}) must match viewport " +
        "(${viewport.columns}x${viewport.rows})"
    }
    val wire = emitter.emitFull(frame)
    lastEmittedFrame = frame
    return wire
  }

  /**
   * Paints one frame and emits its incremental terminal wire diff in a single paint pass.
   *
   * @throws IllegalStateException if this view is closed or no document is loaded.
   */
  public fun renderWire(): String = emitDiff(renderFrame().frame)

  /**
   * Paints one frame and emits a complete terminal wire frame in a single paint pass.
   *
   * @throws IllegalStateException if this view is closed or no document is loaded.
   */
  public fun renderFullWire(): String = emitFull(renderFrame().frame)

  /**
   * Clears the cached wire diff baseline so the next [emitDiff] or [renderWire] emits a full frame.
   *
   * @throws IllegalStateException if this view is closed.
   */
  public fun invalidateDiffBaseline() {
    ensureOpen()
    lastEmittedFrame = null
  }

  /**
   * Returns the canonical layout tree dump of the loaded document.
   *
   * @throws IllegalStateException if this view is closed or no document is loaded.
   */
  public fun dumpLayoutTree(): String {
    ensureOpen()
    return player.dumpLayoutTree()
  }

  /**
   * Returns a snapshot of live tracked state IDs in the loaded document.
   *
   * @throws IllegalStateException if this view is closed or no document is loaded.
   */
  public fun snapshotState(): Map<Int, Any?> {
    ensureOpen()
    return player.snapshotState()
  }

  /**
   * Closes this view idempotently, clearing cached frame/gesture state and closing the active
   * emitter if it implements [AutoCloseable].
   */
  public override fun close() {
    if (closed) return
    closed = true
    compatibilityReport = null
    lastEmittedFrame = null
    lastRenderResult = null
    pointerActive = false
    activeButton = null
    (emitter as? AutoCloseable)?.close()
  }

  private fun ensureOpen() {
    check(!closed) { "EmbeddedRemoteComposeView is closed" }
  }

  private fun dispatchPointerScroll(translated: TranslatedPointer): Boolean {
    if (!translated.inBounds) return false
    val scrollEvent = translated.event
    if (scrollEvent.scrollDeltaY != 0) {
      val baseY = scrollEvent.pixelY ?: viewport.metrics.cellCenterY(scrollEvent.row)
      val deltaY =
        -(scrollEvent.scrollDeltaY.toDouble() * viewport.metrics.cellPixelHeight.toDouble())
          .toFloat()
      val endY = baseY + deltaY
      if (deltaY.isFinite() && endY.isFinite()) {
        pointerActive = false
        activeButton = null
      }
    }
    return player.dispatchPointer(scrollEvent)
  }

  private fun dispatchPointerUp(
    rawEvent: TerminalInputEvent.Pointer,
    translated: TranslatedPointer,
  ): Boolean {
    if (!pointerActive) return false
    if (rawEvent.button != MouseButton.NONE && rawEvent.button != activeButton) return false
    pointerActive = false
    activeButton = null
    val forwarded =
      if (translated.inBounds) {
        translated.event
      } else {
        translated.event.copy(kind = PointerKind.CANCEL)
      }
    return player.dispatchPointer(forwarded)
  }

  private fun cancelActiveGestureIfNeeded(rawEvent: TerminalInputEvent.Pointer): Boolean {
    if (!pointerActive) return false
    val shouldCancel =
      rawEvent.kind == PointerKind.CANCEL ||
        (rawEvent.kind == PointerKind.UP &&
          (rawEvent.button == MouseButton.NONE || rawEvent.button == activeButton))
    if (!shouldCancel) return false
    pointerActive = false
    activeButton = null
    val cancelEvent =
      TerminalInputEvent.Pointer(
        kind = PointerKind.CANCEL,
        col = 0,
        row = 0,
        button = rawEvent.button,
        modifiers = rawEvent.modifiers,
      )
    return player.dispatchPointer(cancelEvent)
  }

  private companion object {
    private const val HOST_ACTION_BUFFER_CAPACITY: Int = 64
  }
}

private class TranslatedPointer(
  val event: TerminalInputEvent.Pointer,
  val inBounds: Boolean,
)

private fun translatePointer(
  event: TerminalInputEvent.Pointer,
  viewport: EmbeddedViewport,
  viewportRelative: Boolean,
): TranslatedPointer? {
  val originCol = if (viewportRelative) 0 else viewport.originCol
  val originRow = if (viewportRelative) 0 else viewport.originRow
  val localColLong = event.col.toLong() - originCol.toLong()
  val localRowLong = event.row.toLong() - originRow.toLong()
  val localCol = localColLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
  val localRow = localRowLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

  val metrics = viewport.metrics
  if (event.pixelX != null && event.pixelY != null) {
    return translatePixelPointer(event, metrics, originCol, originRow, localCol, localRow)
  }
  val hasFiniteCenter =
    metrics.cellCenterX(localCol).isFinite() && metrics.cellCenterY(localRow).isFinite()
  if (!hasFiniteCenter) return null
  val inCellBounds =
    localColLong in 0L until viewport.columns.toLong() &&
      localRowLong in 0L until viewport.rows.toLong()
  return TranslatedPointer(
    event = event.copy(col = localCol, row = localRow),
    inBounds = inCellBounds,
  )
}

private fun translatePixelPointer(
  event: TerminalInputEvent.Pointer,
  metrics: TerminalMetrics,
  originCol: Int,
  originRow: Int,
  localCol: Int,
  localRow: Int,
): TranslatedPointer? {
  val originPxX = metrics.colToPx(originCol)
  val originPxY = metrics.rowToPx(originRow)
  if (!originPxX.isFinite() || !originPxY.isFinite()) return null
  val localPxX = (requireNotNull(event.pixelX).toDouble() - originPxX.toDouble()).toFloat()
  val localPxY = (requireNotNull(event.pixelY).toDouble() - originPxY.toDouble()).toFloat()
  if (!localPxX.isFinite() || !localPxY.isFinite()) return null
  val inX = localPxX >= 0f && localPxX < metrics.viewportPixelWidth
  val inY = localPxY >= 0f && localPxY < metrics.viewportPixelHeight
  return TranslatedPointer(
    event = event.copy(col = localCol, row = localRow, pixelX = localPxX, pixelY = localPxY),
    inBounds = inX && inY,
  )
}
