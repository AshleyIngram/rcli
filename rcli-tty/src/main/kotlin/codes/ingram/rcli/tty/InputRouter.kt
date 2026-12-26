package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates non-blocking terminal input polling, monotonic escape-key disambiguation, lock-free
 * OS signal coalescing (`SIGINT` / `SIGWINCH`), sub-viewport pointer translation, and safe
 * bracketed-paste dispatch into [TerminalDocumentPlayer].
 *
 * Closing this router unregisters its signal handlers idempotently without closing [backend].
 */
class InputRouter
internal constructor(
  private val backend: TerminalBackend,
  private val parser: VtInputParser,
  private val escapeTimeoutMs: Long,
  viewportSize: TerminalSize?,
  originCol: Int,
  originRow: Int,
  private val clockNanos: () -> Long,
) : AutoCloseable {

  /**
   * Creates an [InputRouter] attached to [backend] with escape disambiguation timeout
   * [escapeTimeoutMs] (`>= 1L`) and optional sub-viewport bounds ([viewportSize], [originCol],
   * [originRow]).
   */
  constructor(
    backend: TerminalBackend,
    parser: VtInputParser = VtInputParser(),
    escapeTimeoutMs: Long = DEFAULT_ESCAPE_TIMEOUT_MS,
    viewportSize: TerminalSize? = null,
    originCol: Int = 0,
    originRow: Int = 0,
  ) : this(backend, parser, escapeTimeoutMs, viewportSize, originCol, originRow, System::nanoTime)

  private val pendingInterrupt = AtomicBoolean(false)
  private val pendingWinch = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)
  private val intHandle: AutoCloseable
  private val winchHandle: AutoCloseable

  private val escapeTimeoutNanos: Long
  private var hasEscapeTimer: Boolean = false
  private var escapeStartNanos: Long = 0L

  private var viewportSize: TerminalSize? = viewportSize
  private var originCol: Int = originCol
  private var originRow: Int = originRow

  init {
    require(escapeTimeoutMs >= 1L) { "escapeTimeoutMs must be >= 1, was $escapeTimeoutMs" }
    escapeTimeoutNanos = clampMillisToNanos(escapeTimeoutMs)
    val registeredInt = backend.onSignal(TerminalSignal.INT) { pendingInterrupt.set(true) }
    winchHandle = registerWinchOrRollback(registeredInt)
    intHandle = registeredInt
  }

  /**
   * Polls for pending OS signals, expired standalone `ESC` timeouts, and terminal input bytes for
   * up to [timeoutMs] milliseconds (`0` performs a non-blocking drain without reading from
   * [backend]). Returns immediately as soon as one or more events are ready.
   */
  fun poll(timeoutMs: Long): List<TerminalEvent> {
    check(!closed.get()) { "InputRouter is closed" }
    require(timeoutMs >= 0L) { "timeoutMs must be >= 0, was $timeoutMs" }

    val events = mutableListOf<TerminalEvent>()
    val startNanos = clockNanos()
    syncEscapeTimer(startNanos)
    drainSignals(events)
    flushExpiredEscape(startNanos, events)
    if (events.isNotEmpty() || timeoutMs == 0L) return events

    val pollTimeoutNanos = clampMillisToNanos(timeoutMs)
    var continuePolling = true
    while (continuePolling && events.isEmpty()) {
      continuePolling = pollStep(startNanos, pollTimeoutNanos, events)
    }
    return events
  }

  /** Updates the sub-viewport bounds used by [mapPointer] and [dispatch]. */
  fun setViewportBounds(size: TerminalSize?, originCol: Int = 0, originRow: Int = 0) {
    this.viewportSize = size
    this.originCol = originCol
    this.originRow = originRow
  }

  /**
   * Translates [event] from terminal cell coordinates into local sub-viewport coordinates.
   *
   * When a [viewportSize] is configured, out-of-bounds [PointerKind.DOWN] and [PointerKind.SCROLL]
   * events are dropped (`null`), while [PointerKind.MOVE], [PointerKind.UP], and
   * [PointerKind.CANCEL] are forwarded unclamped so active drags terminate cleanly.
   */
  fun mapPointer(event: TerminalInputEvent.Pointer): TerminalInputEvent.Pointer? {
    val localCol = event.col - originCol
    val localRow = event.row - originRow
    val bounds = viewportSize
    val outsideBounds =
      bounds != null && (localCol !in 0 until bounds.columns || localRow !in 0 until bounds.rows)
    if (outsideBounds && (event.kind == PointerKind.DOWN || event.kind == PointerKind.SCROLL)) {
      return null
    }
    return if (localCol == event.col && localRow == event.row) {
      event
    } else {
      event.copy(col = localCol, row = localRow)
    }
  }

  /**
   * Dispatches a [TerminalInputEvent] into [player], applying [mapPointer] translation and bounds
   * filtering for pointer events.
   */
  fun dispatch(event: TerminalInputEvent, player: TerminalDocumentPlayer): Boolean =
    when (event) {
      is TerminalInputEvent.Key -> player.dispatchKey(event)
      is TerminalInputEvent.Pointer -> mapPointer(event)?.let(player::dispatchPointer) ?: false
    }

  /**
   * Safely dispatches bracketed [paste] text into an active `TextInputSession` on [player].
   *
   * Returns `false` immediately when [paste] is empty or no text-input session is active so pasted
   * spaces or newlines never click focused buttons. Normalizes `\r\n` and `\r` to single
   * [KeyCode.Enter] events, skips C0/DEL/C1 control characters and invalid/surrogate scalars, and
   * stops immediately after `Enter` if a single-line input commits and closes its session.
   */
  fun dispatchPaste(paste: TerminalEvent.Paste, player: TerminalDocumentPlayer): Boolean {
    val text = paste.text
    if (text.isEmpty() || !isTextInputActive(player)) return false

    var dispatched = false
    var active = true
    var index = 0
    while (active && index < text.length) {
      val cp = text.codePointAt(index)
      if (cp == CR_CODE || cp == LF_CODE) {
        index += if (cp == CR_CODE && isFollowingLf(text, index)) 2 else 1
        if (player.dispatchKey(ENTER_KEY)) dispatched = true
        active = isTextInputActive(player)
      } else {
        index += Character.charCount(cp)
        if (isPrintablePasteScalar(cp) && dispatchChar(cp, player)) dispatched = true
      }
    }
    return dispatched
  }

  /** Unregisters signal handlers idempotently. Does not close [backend]. */
  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    runAll(listOf(intHandle::close, winchHandle::close))
  }

  // Every caught Throwable is either rethrown as primary or attached via addSuppressed.
  @Suppress("TooGenericExceptionCaught")
  private fun registerWinchOrRollback(registeredInt: AutoCloseable): AutoCloseable =
    try {
      backend.onSignal(TerminalSignal.WINCH) { pendingWinch.set(true) }
    } catch (t: Throwable) {
      try {
        registeredInt.close()
      } catch (suppressed: Throwable) {
        t.addSuppressed(suppressed)
      }
      throw t
    }

  private fun pollStep(
    startNanos: Long,
    pollTimeoutNanos: Long,
    events: MutableList<TerminalEvent>,
  ): Boolean {
    val now = clockNanos()
    drainSignals(events)
    flushExpiredEscape(now, events)
    if (events.isNotEmpty()) return false

    val pollRemaining = remainingNanos(startNanos, pollTimeoutNanos, now)
    if (pollRemaining <= 0L) return false

    val waitNanos = computeWaitNanos(pollRemaining, now)
    val readTimeoutMs = (waitNanos.coerceAtLeast(1L) - 1L) / NANOS_PER_MILLI + 1L
    return handleReadResult(backend.readByte(readTimeoutMs), events)
  }

  private fun handleReadResult(byte: Int, events: MutableList<TerminalEvent>): Boolean =
    when (byte) {
      TerminalBackend.READ_EOF -> {
        parser.flushEof(events)
        hasEscapeTimer = false
        events.add(TerminalEvent.Eof)
        false
      }
      TerminalBackend.READ_TIMEOUT -> {
        drainSignals(events)
        if (events.isEmpty()) flushExpiredEscape(clockNanos(), events)
        false
      }
      else -> {
        val wasPending = parser.hasPendingEscape
        parser.feed(byte, events)
        if (parser.hasPendingEscape) {
          if (!wasPending || byte == ESC_BYTE) {
            hasEscapeTimer = true
            escapeStartNanos = clockNanos()
          }
        } else {
          hasEscapeTimer = false
        }
        true
      }
    }

  private fun syncEscapeTimer(nowNanos: Long) {
    if (!parser.hasPendingEscape) {
      hasEscapeTimer = false
    } else if (!hasEscapeTimer) {
      hasEscapeTimer = true
      escapeStartNanos = nowNanos
    }
  }

  private fun drainSignals(events: MutableList<TerminalEvent>) {
    if (pendingInterrupt.getAndSet(false)) {
      events.add(TerminalEvent.Interrupt)
    }
    if (pendingWinch.getAndSet(false)) {
      readSizeSafely()?.let { events.add(TerminalEvent.Resize(it)) }
    }
  }

  private fun readSizeSafely(): TerminalSize? {
    if (backend.isClosed) return null
    return try {
      backend.size()
    } catch (e: IllegalStateException) {
      if (backend.isClosed) null else throw e
    }
  }

  private fun flushExpiredEscape(nowNanos: Long, events: MutableList<TerminalEvent>) {
    if (!parser.hasPendingEscape || !hasEscapeTimer) return
    val escapeRemaining = remainingNanos(escapeStartNanos, escapeTimeoutNanos, nowNanos)
    if (escapeRemaining <= 0L) {
      parser.flushPendingEscape(events)
      hasEscapeTimer = false
    }
  }

  private fun computeWaitNanos(pollRemaining: Long, nowNanos: Long): Long {
    if (!parser.hasPendingEscape || !hasEscapeTimer) return pollRemaining
    val escapeRemaining = remainingNanos(escapeStartNanos, escapeTimeoutNanos, nowNanos)
    return minOf(pollRemaining, escapeRemaining)
  }

  companion object {
    /** Default disambiguation timeout for standalone `ESC` bytes in milliseconds. */
    const val DEFAULT_ESCAPE_TIMEOUT_MS: Long = 25L

    private const val NANOS_PER_MILLI: Long = 1_000_000L
    private const val MAX_TIMEOUT_MS: Long = Long.MAX_VALUE / (2L * NANOS_PER_MILLI)
    private const val ESC_BYTE: Int = 0x1B
    private const val CR_CODE: Int = '\r'.code
    private const val LF_CODE: Int = '\n'.code

    private val CTRL_ONLY: KeyModifiers = KeyModifiers(ctrl = true)
    private val CTRL_C_CODE: KeyCode.Char = KeyCode.Char('c'.code)
    private val ENTER_KEY: TerminalInputEvent.Key = TerminalInputEvent.Key(KeyCode.Enter)
    private val TEXT_INPUT_PROBE_KEY: TerminalInputEvent.Key =
      TerminalInputEvent.Key(KeyCode.PageUp)

    /**
     * Returns `true` iff [key] is an exact `Ctrl+C` press (no extra modifiers such as `Shift`, and
     * not `REPEAT` or `RELEASE`), covering both raw-mode `0x03` and Kitty CSI-u `CSI 99;5u`.
     */
    fun isInterruptKey(key: TerminalInputEvent.Key): Boolean =
      key.type == KeyEventType.PRESS && key.modifiers == CTRL_ONLY && key.code == CTRL_C_CODE

    private fun clampMillisToNanos(timeoutMs: Long): Long =
      timeoutMs.coerceAtMost(MAX_TIMEOUT_MS) * NANOS_PER_MILLI

    private fun remainingNanos(startNanos: Long, timeoutNanos: Long, nowNanos: Long): Long {
      val elapsed = (nowNanos - startNanos).coerceAtLeast(0L)
      return timeoutNanos - elapsed
    }

    private fun isTextInputActive(player: TerminalDocumentPlayer): Boolean =
      player.dispatchKey(TEXT_INPUT_PROBE_KEY)

    private fun isFollowingLf(text: String, index: Int): Boolean =
      index + 1 < text.length && text[index + 1] == '\n'

    private fun dispatchChar(cp: Int, player: TerminalDocumentPlayer): Boolean =
      player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(cp)))

    private fun isPrintablePasteScalar(cp: Int): Boolean {
      if (cp < 0x20 || cp == 0x7F || cp in 0x80..0x9F) return false
      return Character.isValidCodePoint(cp) &&
        cp !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code
    }
  }
}
