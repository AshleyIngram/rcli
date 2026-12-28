package codes.ingram.rcli.tty

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Interactive terminal session coordinating raw mode, capability probing, VT enter/exit lifecycles,
 * adaptive zero-idle-CPU frame pacing, input routing with pre-player key interception, and live
 * document/profile/theme/variable mutations. Borrows [backend] and never closes it.
 */
class TerminalSession
internal constructor(
  private val backend: TerminalBackend,
  private val config: TerminalSessionConfig,
  private val clock: RemoteClock,
  private val bitmapLoader: BitmapLoader,
  private val pollDispatcher: CoroutineDispatcher,
  private val clockNanos: () -> Long,
) : AutoCloseable {

  constructor(
    backend: TerminalBackend,
    config: TerminalSessionConfig = TerminalSessionConfig(),
    clock: RemoteClock = RemoteClock.SYSTEM,
    bitmapLoader: BitmapLoader = DefaultBitmapLoader,
    pollDispatcher: CoroutineDispatcher = Dispatchers.IO,
  ) : this(backend, config, clock, bitmapLoader, pollDispatcher, System::nanoTime)

  private val stateLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val exitRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)
  private val modesActive = AtomicBoolean(false)
  private val variableOverrides = LinkedHashMap<String, Any>()
  private val pendingHostActions = ArrayDeque<HostActionEvent>()

  private var capabilities: TerminalCapabilities =
    config.capabilities ?: TerminalCapabilities.DEFAULT
  private var metrics: TerminalMetrics =
    TerminalSessionVt.deriveMetrics(
      backend.size(),
      config.mode,
      capabilities,
      config.densityOverride,
    )
  private var theme: TerminalTheme = config.initialTheme ?: capabilities.theme
  private var profile: TerminalProfile
  private var emitter: TerminalFrameEmitter
  private var player: TerminalDocumentPlayer
  private val scheduler: FrameScheduler

  private var lastDocumentBytes: ByteArray? = null
  private var lastEmittedFrame: TerminalFrame? = null
  private var inlineDrawnRows: Int = 0
  private var pendingGraphicsClear: Boolean = false
  private var stateGeneration: Long = 0L
  private var enteredModes: EnteredTerminalModes? = null
  private var enteredRawMode: Boolean = false
  private var activeRouter: InputRouter? = null

  init {
    val initial = config.rendererFactory.create(capabilities, config.mode)
    profile = initial.profile
    emitter = initial.emitter
    player = createPlayerLocked(profile, metrics, theme)
    scheduler = FrameScheduler(config.targetFpsOverride ?: initial.targetFps, clockNanos)
  }

  val currentCapabilities: TerminalCapabilities
    get() = stateLock.withLock { capabilities }

  val currentMetrics: TerminalMetrics
    get() = stateLock.withLock { metrics }

  val currentTheme: TerminalTheme
    get() = stateLock.withLock { theme }

  val currentProfile: TerminalProfile
    get() = stateLock.withLock { profile }

  val isRunning: Boolean
    get() = running.get()

  val isExitRequested: Boolean
    get() = exitRequested.get()

  /** True iff the loaded document currently has an active `TextInputSession` (side-effect-free). */
  val isTextInputActive: Boolean
    get() = stateLock.withLock { lastDocumentBytes != null && player.dispatchKey(TEXT_INPUT_PROBE) }

  internal val currentTargetFps: Int
    get() = stateLock.withLock { scheduler.targetFps }

  /** Decodes and loads [bytes] atomically, scheduling an immediate redraw on success. */
  fun setDocument(bytes: ByteArray): ProfileCompatibilityReport {
    val copy = bytes.copyOf()
    return stateLock.withLock {
      check(!closed.get()) { "TerminalSession is closed" }
      val report = player.load(copy)
      lastDocumentBytes = copy
      lastEmittedFrame = null
      stateGeneration++
      scheduler.markDirty(immediate = true)
      report
    }
  }

  /**
   * Atomically replaces [profile] and [emitter], replaying viewport metrics, theme, variable
   * overrides, and any loaded document, updating FPS (unless overridden), and closing the prior
   * emitter if [AutoCloseable].
   */
  fun swapProfile(
    profile: TerminalProfile,
    emitter: TerminalFrameEmitter,
    targetFps: Int? = null,
  ): ProfileCompatibilityReport? {
    if (targetFps != null) {
      require(targetFps in 1..FrameScheduler.MAX_TARGET_FPS) {
        "targetFps must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFps"
      }
    }
    var oldEmitter: TerminalFrameEmitter? = null
    val report = stateLock.withLock {
      check(!closed.get()) { "TerminalSession is closed" }
      val (loaded, prev) = installRendererLocked(profile, emitter, targetFps)
      oldEmitter = prev
      loaded
    }
    if (oldEmitter !== emitter) (oldEmitter as? AutoCloseable)?.close()
    return report
  }

  /** Updates active [TerminalTheme] and schedules an immediate redraw if changed. */
  fun setTheme(theme: TerminalTheme) = stateLock.withLock {
    check(!closed.get()) { "TerminalSession is closed" }
    if (this.theme == theme) return@withLock
    this.theme = theme
    player.setTheme(theme)
    stateGeneration++
    scheduler.markDirty(immediate = true)
  }

  /** Sets or updates a named variable override (validated and persisted across [swapProfile]). */
  fun setVariableOverride(name: String, value: Any) = stateLock.withLock {
    check(!closed.get()) { "TerminalSession is closed" }
    player.setVariableOverride(name, value)
    variableOverrides[name] = value
    stateGeneration++
    scheduler.markDirty(immediate = true)
  }

  /** Clears a named variable override. */
  fun clearVariableOverride(name: String) = stateLock.withLock {
    check(!closed.get()) { "TerminalSession is closed" }
    player.clearVariableOverride(name)
    if (variableOverrides.remove(name) != null) {
      stateGeneration++
      scheduler.markDirty(immediate = true)
    }
  }

  /** Requests clean exit of [run] (lock-free, idempotent). */
  fun requestExit() = exitRequested.set(true)

  /** Runs the interactive loop until exit, interrupt, EOF, or cancellation; always restores TTY. */
  suspend fun run(initialDocument: ByteArray? = null) {
    check(!closed.get()) { "TerminalSession is closed" }
    check(running.compareAndSet(false, true)) { "TerminalSession is already running" }
    try {
      if (initialDocument != null) setDocument(initialDocument)
      if (!backend.isRawMode) {
        backend.enterRawMode()
        enteredRawMode = true
      }
      if (config.capabilities == null && config.protocol.probeCapabilities) {
        val probed =
          withContext(pollDispatcher) {
            TerminalCapabilityProber(timeoutMs = config.protocol.probeTimeoutMs).probe(backend)
          }
        applyProbedCapabilities(probed)
      }
      val modes = TerminalSessionVt.resolveModes(config.mode, currentCapabilities, config.protocol)
      val enterSeq = TerminalSessionVt.buildEnterSequence(modes)
      if (enterSeq.isNotEmpty()) {
        backend.write(enterSeq)
        backend.flush()
      }
      enteredModes = modes
      modesActive.set(true)
      val bounds = stateLock.withLock { TerminalSize(metrics.columns, metrics.rows) }
      val router =
        InputRouter(
          backend,
          VtInputParser(),
          config.protocol.escapeTimeoutMs,
          bounds,
          config.mode.originCol,
          0,
          clockNanos,
        )
      activeRouter = router
      runEventLoop(router)
    } finally {
      runAll(
        listOf(::exitModesSafely, ::closeRouterSafely, ::exitRawModeSafely, { running.set(false) }),
      )
    }
  }

  /** Idempotently marks closed, requests exit, restores modes, and closes any closeable emitter. */
  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    exitRequested.set(true)
    val emitterToClose = stateLock.withLock { emitter as? AutoCloseable }
    runAll(
      listOfNotNull(
        ::exitModesSafely,
        ::closeRouterSafely,
        ::exitRawModeSafely,
        emitterToClose?.let { c -> { c.close() } },
      ),
    )
  }

  private suspend fun runEventLoop(router: InputRouter) {
    while (!exitRequested.get() && !closed.get() && currentCoroutineContext().isActive) {
      val immediate = router.poll(0L)
      if (immediate.isNotEmpty()) {
        handleEvents(immediate, router)
        if (exitRequested.get() || closed.get()) break
      }
      val waitMs = stateLock.withLock {
        if (lastDocumentBytes == null) null else scheduler.nextDelayMs()
      }
      if (waitMs == 0L) {
        renderAndEmitFrame()
        currentCoroutineContext().ensureActive()
      } else {
        val sliceMs = minOf(waitMs ?: Long.MAX_VALUE, config.protocol.idlePollTimeoutMs)
        val polled = withContext(pollDispatcher) { router.poll(sliceMs) }
        if (polled.isNotEmpty()) handleEvents(polled, router)
      }
    }
  }

  private fun applyProbedCapabilities(probed: TerminalCapabilities) {
    val renderer = config.rendererFactory.create(probed, config.mode)
    var oldEmitter: TerminalFrameEmitter? = null
    stateLock.withLock {
      capabilities = probed
      if (config.initialTheme == null && probed.theme != TerminalTheme.UNKNOWN) theme = probed.theme
      metrics =
        TerminalSessionVt.deriveMetrics(backend.size(), config.mode, probed, config.densityOverride)
      oldEmitter =
        installRendererLocked(renderer.profile, renderer.emitter, renderer.targetFps).second
    }
    if (oldEmitter !== renderer.emitter) (oldEmitter as? AutoCloseable)?.close()
  }

  private fun installRendererLocked(
    nextProfile: TerminalProfile,
    nextEmitter: TerminalFrameEmitter,
    targetFps: Int?,
  ): Pair<ProfileCompatibilityReport?, TerminalFrameEmitter> {
    val newPlayer = createPlayerLocked(nextProfile, metrics, theme)
    val report = lastDocumentBytes?.let { newPlayer.load(it) }
    val prevEmitter = emitter
    if (
      profile.capabilities.inlineGraphics &&
        !nextProfile.capabilities.inlineGraphics &&
        capabilities.kittyGraphics
    ) {
      pendingGraphicsClear = true
    }
    player = newPlayer
    profile = nextProfile
    emitter = nextEmitter
    lastEmittedFrame = null
    stateGeneration++
    scheduler.setTargetFps(
      config.targetFpsOverride ?: targetFps ?: TerminalRenderer.defaultTargetFpsFor(nextProfile),
    )
    scheduler.reset()
    return report to prevEmitter
  }

  private fun handleEvents(events: List<TerminalEvent>, router: InputRouter) {
    for (event in events) {
      if (exitRequested.get() || closed.get()) return
      when (event) {
        TerminalEvent.Eof -> {
          exitRequested.set(true)
          return
        }
        TerminalEvent.Interrupt ->
          if (config.protocol.exitOnInterrupt) {
            exitRequested.set(true)
            return
          }
        is TerminalEvent.Resize -> handleResize(event, router)
        is TerminalEvent.ThemeChanged -> setTheme(event.theme)
        is TerminalEvent.Paste ->
          dispatchWithHostActions(true) { router.dispatchPaste(event, player) }
        is TerminalEvent.Input -> handleInputEvent(event.event, router)
        is TerminalEvent.SpecialKeyEvent,
        is TerminalEvent.FocusChanged -> Unit
      }
    }
  }

  private fun handleInputEvent(input: TerminalInputEvent, router: InputRouter) {
    when (input) {
      is TerminalInputEvent.Key -> {
        if (config.protocol.exitOnInterrupt && InputRouter.isInterruptKey(input)) {
          exitRequested.set(true)
          return
        }
        if (config.onKeyIntercept(input)) return
        dispatchWithHostActions(true) { router.dispatch(input, player) }
      }
      is TerminalInputEvent.Pointer ->
        dispatchWithHostActions(input.kind != PointerKind.MOVE) { router.dispatch(input, player) }
    }
  }

  private fun dispatchWithHostActions(immediate: Boolean, block: () -> Boolean) {
    val actions = stateLock.withLock {
      if (lastDocumentBytes == null) return
      if (block()) scheduler.markDirty(immediate = immediate)
      drainHostActionsLocked()
    }
    for (action in actions) config.onHostAction(action)
  }

  private fun handleResize(event: TerminalEvent.Resize, router: InputRouter) = stateLock.withLock {
    val next =
      TerminalSessionVt.deriveMetrics(
        event.size,
        config.mode,
        capabilities,
        config.densityOverride,
        event.pixelWidth,
        event.pixelHeight,
      )
    if (next == metrics) return@withLock
    metrics = next
    player.setViewport(next)
    router.setViewportBounds(TerminalSize(next.columns, next.rows), config.mode.originCol, 0)
    lastEmittedFrame = null
    stateGeneration++
    scheduler.markDirty(immediate = true)
  }

  private fun renderAndEmitFrame() {
    var genBefore = 0L
    var startNanos = 0L
    val (result, actions) =
      stateLock.withLock {
        if (lastDocumentBytes == null) return
        genBefore = stateGeneration
        startNanos = clockNanos()
        scheduler.beginFrame(startNanos)
        player.renderFrame() to drainHostActionsLocked()
      }
    for (action in actions) config.onHostAction(action)
    val wire = stateLock.withLock {
      if (exitRequested.get() || closed.get() || stateGeneration != genBefore) {
        scheduler.finishFrame(result, startNanos)
        return
      }
      val built = buildFrameWireLocked(result.frame)
      scheduler.finishFrame(result, startNanos)
      built
    }
    if (wire.isNotEmpty() && !backend.isClosed) {
      backend.write(wire)
      backend.flush()
    }
  }

  private fun buildFrameWireLocked(frame: TerminalFrame): String {
    val prev = lastEmittedFrame
    val isFull =
      prev == null || prev.grid.columns != frame.grid.columns || prev.grid.rows != frame.grid.rows
    val rawWire = if (isFull) emitter.emitFull(frame) else emitter.emitDiff(prev, frame)
    val payload = buildString {
      if (pendingGraphicsClear) {
        append(TerminalSessionVt.KITTY_CLEAR_GRAPHICS)
        pendingGraphicsClear = false
      }
      if (config.mode is TerminalSessionMode.Inline && isFull && inlineDrawnRows > 0) {
        append(TerminalSessionVt.buildInlineRewindAndClear(inlineDrawnRows))
      }
      append(rawWire)
    }
    lastEmittedFrame = frame
    if (config.mode is TerminalSessionMode.Inline && rawWire.isNotEmpty()) {
      inlineDrawnRows = frame.grid.rows
    }
    return TerminalSessionVt.wrapSynchronizedOutput(payload, capabilities.synchronizedOutput)
  }

  private fun createPlayerLocked(
    targetProfile: TerminalProfile,
    targetMetrics: TerminalMetrics,
    targetTheme: TerminalTheme,
  ): TerminalDocumentPlayer =
    TerminalDocumentPlayer(
        targetProfile,
        clock,
        bitmapLoader,
        pendingHostActions::addLast,
        config.onHaptic,
      )
      .apply {
        setViewport(targetMetrics)
        setTheme(targetTheme)
        for ((name, value) in variableOverrides) setVariableOverride(name, value)
      }

  private fun drainHostActionsLocked(): List<HostActionEvent> =
    if (pendingHostActions.isEmpty()) emptyList()
    else List(pendingHostActions.size) { pendingHostActions.removeFirst() }

  private fun exitModesSafely() {
    if (!modesActive.compareAndSet(true, false)) return
    val modes = enteredModes ?: return
    enteredModes = null
    if (backend.isClosed) return
    val exitSeq = stateLock.withLock {
      val clearKitty = profile.capabilities.inlineGraphics && capabilities.kittyGraphics
      TerminalSessionVt.buildExitSequence(modes, config.mode, inlineDrawnRows, clearKitty)
    }
    if (exitSeq.isNotEmpty()) {
      backend.write(exitSeq)
      backend.flush()
    }
  }

  private fun closeRouterSafely() {
    val router = activeRouter ?: return
    activeRouter = null
    router.close()
  }

  private fun exitRawModeSafely() {
    if (!enteredRawMode) return
    enteredRawMode = false
    backend.exitRawMode()
  }

  companion object {
    private val TEXT_INPUT_PROBE: TerminalInputEvent.Key = TerminalInputEvent.Key(KeyCode.PageUp)
  }
}
