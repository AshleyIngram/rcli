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
import java.io.IOError
import java.io.IOException
import java.io.UncheckedIOException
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
  private val shutdownHookRegistry: ShutdownHookRegistry? = ShutdownHookRegistry.JvmRuntime,
) : AutoCloseable {

  constructor(
    backend: TerminalBackend,
    config: TerminalSessionConfig = TerminalSessionConfig(),
    clock: RemoteClock = RemoteClock.SYSTEM,
    bitmapLoader: BitmapLoader = DefaultBitmapLoader,
    pollDispatcher: CoroutineDispatcher = Dispatchers.IO,
  ) : this(
    backend,
    config,
    clock,
    bitmapLoader,
    pollDispatcher,
    System::nanoTime,
    ShutdownHookRegistry.JvmRuntime,
  )

  private val stateLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val exitRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)
  private val variableOverrides = LinkedHashMap<String, Any>()
  private val pendingHostActions = ArrayDeque<HostActionEvent>()

  private var capabilities: TerminalCapabilities =
    applyProtocolOverrides(config.capabilities ?: TerminalCapabilities.DEFAULT, config.protocol)
  private var metrics: TerminalMetrics =
    TerminalSessionVt.deriveMetrics(
      backend.size(),
      config.mode,
      capabilities,
      config.densityOverride,
    )
  private var theme: TerminalTheme = config.initialTheme ?: capabilities.theme
  private var themeExplicitlySet: Boolean = config.initialTheme != null
  private var profile: TerminalProfile
  private var emitter: TerminalFrameEmitter
  private var emitterClosed: Boolean = false
  private var player: TerminalDocumentPlayer
  private val scheduler: FrameScheduler

  private var lastDocumentBytes: ByteArray? = null
  private var lastEmittedFrame: TerminalFrame? = null
  private var inlineDrawnRows: Int = 0
  private var pendingGraphicsClear: Boolean = false
  private var stateGeneration: Long = 0L
  private var enteredModes: EnteredTerminalModes? = null
  private var vtShutdownHandle: AutoCloseable? = null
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

  private val shouldStop: Boolean
    get() = exitRequested.get() || closed.get()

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
    themeExplicitlySet = true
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
  @Suppress("TooGenericExceptionCaught") // Captures primaryError so teardown cannot mask it.
  suspend fun run(initialDocument: ByteArray? = null) {
    stateLock.withLock {
      check(!closed.get()) { "TerminalSession is closed" }
      check(running.compareAndSet(false, true)) { "TerminalSession is already running" }
    }
    var primaryError: Throwable? = null
    try {
      if (initialDocument != null) {
        val copy = initialDocument.copyOf()
        stateLock.withLock {
          if (shouldStop) return
          player.load(copy)
          lastDocumentBytes = copy
          lastEmittedFrame = null
          stateGeneration++
          scheduler.markDirty(immediate = true)
        }
      }
      if (shouldStop) return
      if (!backend.isRawMode) {
        backend.enterRawMode()
        enteredRawMode = true
      } else {
        check(!backend.isClosed) { "TerminalBackend is closed" }
      }
      val router = startSessionRouter()
      if (router != null) {
        activeRouter = router
        runEventLoop(router)
      }
    } catch (t: Throwable) {
      primaryError = t
      throw t
    } finally {
      teardownAfterRun(primaryError)
    }
  }

  /** Idempotently marks closed, requests exit, and closes any closeable emitter when idle. */
  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    exitRequested.set(true)
    val emitterToClose = stateLock.withLock {
      if (!running.get() && !emitterClosed) {
        emitterClosed = true
        emitter as? AutoCloseable
      } else {
        null
      }
    }
    emitterToClose?.close()
  }

  private suspend fun startSessionRouter(): InputRouter? =
    try {
      if (config.capabilities == null && config.protocol.probeCapabilities) {
        val probed =
          withContext(pollDispatcher) {
            TerminalCapabilityProber(
                timeoutMs = config.protocol.probeTimeoutMs,
                tmuxPassthrough = config.protocol.tmuxPassthrough,
              )
              .probe(backend)
          }
        if (!shouldStop && !backend.isClosed) applyProbedCapabilities(probed)
      }
      if (shouldStop || backend.isClosed) {
        null
      } else {
        val modes =
          TerminalSessionVt.resolveModes(config.mode, currentCapabilities, config.protocol)
        val enterSeq = TerminalSessionVt.buildEnterSequence(modes)
        val handle =
          registerVtShutdownHandle(backend, shutdownHookRegistry) {
            exitModesSafely(ignoreErrors = true)
          }
        stateLock.withLock {
          enteredModes = modes
          vtShutdownHandle = handle
        }
        if (enterSeq.isNotEmpty()) {
          backend.write(enterSeq)
          backend.flush()
        }
        val initialMetrics = stateLock.withLock { metrics }
        InputRouter(
            backend,
            VtInputParser(sgrPixelsMouse = modes.sgrPixelsMouse),
            config.protocol.escapeTimeoutMs,
            TerminalSize(initialMetrics.columns, initialMetrics.rows),
            config.mode.originCol,
            0,
            clockNanos,
          )
          .also { it.setViewportMetrics(initialMetrics, config.mode.originCol, 0) }
      }
    } catch (e: IllegalStateException) {
      if (backend.isClosed) null else throw e
    }

  private suspend fun runEventLoop(router: InputRouter) {
    var renderedWithoutPoll = false
    while (!shouldStop && currentCoroutineContext().isActive) {
      handleEvents(router.poll(0L), router)
      if (shouldStop) break
      val waitMs = stateLock.withLock {
        if (lastDocumentBytes == null) null else scheduler.nextDelayMs()
      }
      val pollTimeoutMs =
        when {
          waitMs != 0L -> minOf(waitMs ?: Long.MAX_VALUE, config.protocol.idlePollTimeoutMs)
          renderedWithoutPoll -> 1L
          else -> null
        }
      if (pollTimeoutMs != null) {
        handleEvents(withContext(pollDispatcher) { router.poll(pollTimeoutMs) }, router)
        renderedWithoutPoll = false
      }
      if (waitMs == 0L && !shouldStop) {
        renderAndEmitFrame()
        renderedWithoutPoll = true
        currentCoroutineContext().ensureActive()
      }
    }
  }

  private fun applyProbedCapabilities(rawProbed: TerminalCapabilities) {
    val probed = applyProtocolOverrides(rawProbed, config.protocol)
    val renderer = config.rendererFactory.create(probed, config.mode)
    val size =
      try {
        if (backend.isClosed) null else backend.size()
      } catch (e: IllegalStateException) {
        if (backend.isClosed) null else throw e
      }
    var emitterToClose: TerminalFrameEmitter? = null
    stateLock.withLock {
      if (closed.get() || size == null) {
        if (renderer.emitter !== emitter) emitterToClose = renderer.emitter
        return@withLock
      }
      capabilities = probed
      if (!themeExplicitlySet && probed.theme != TerminalTheme.UNKNOWN) theme = probed.theme
      metrics = TerminalSessionVt.deriveMetrics(size, config.mode, probed, config.densityOverride)
      val prev =
        installRendererLocked(renderer.profile, renderer.emitter, renderer.targetFps).second
      if (prev !== renderer.emitter) emitterToClose = prev
    }
    (emitterToClose as? AutoCloseable)?.close()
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
        is TerminalEvent.ThemeChanged -> handleThemeChanged(event.theme)
        is TerminalEvent.Paste ->
          dispatchWithHostActions(true) { router.dispatchPaste(event, player) }
        is TerminalEvent.Input -> handleInputEvent(event.event, router)
        is TerminalEvent.SpecialKeyEvent,
        is TerminalEvent.FocusChanged -> Unit
      }
    }
  }

  private fun handleThemeChanged(nextTheme: TerminalTheme) = stateLock.withLock {
    if (shouldStop || theme == nextTheme) return@withLock
    theme = nextTheme
    player.setTheme(nextTheme)
    stateGeneration++
    scheduler.markDirty(immediate = true)
  }

  private fun handleInputEvent(input: TerminalInputEvent, router: InputRouter) {
    when (input) {
      is TerminalInputEvent.Key -> {
        if (config.protocol.exitOnInterrupt && InputRouter.isInterruptKey(input)) {
          exitRequested.set(true)
          return
        }
        if (config.onKeyIntercept(input) || shouldStop) return
        dispatchWithHostActions(true) { router.dispatch(input, player) }
      }
      is TerminalInputEvent.Pointer ->
        dispatchWithHostActions(input.kind != PointerKind.MOVE) { router.dispatch(input, player) }
    }
  }

  private fun dispatchWithHostActions(immediate: Boolean, block: () -> Boolean) {
    val actions = stateLock.withLock {
      if (shouldStop || lastDocumentBytes == null) return
      if (block()) scheduler.markDirty(immediate = immediate)
      drainHostActionsLocked()
    }
    for (action in actions) {
      if (shouldStop) return
      config.onHostAction(action)
    }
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
    router.setViewportMetrics(next, config.mode.originCol, 0)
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
    for (action in actions) {
      if (closed.get() || exitRequested.get()) return
      config.onHostAction(action)
    }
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
      try {
        backend.write(wire)
        backend.flush()
      } catch (e: IllegalStateException) {
        if (!backend.isClosed) throw e
      }
    }
  }

  private fun buildFrameWireLocked(frame: TerminalFrame): String {
    val prev = lastEmittedFrame
    val isFull =
      prev == null || prev.grid.columns != frame.grid.columns || prev.grid.rows != frame.grid.rows
    val rawWire = if (isFull) emitter.emitFull(frame) else emitter.emitDiff(prev, frame)
    val (innerWire, _) = TerminalSessionVt.stripSynchronizedOutput(rawWire)
    val rewoundInline = config.mode is TerminalSessionMode.Inline && isFull && inlineDrawnRows > 0
    val prefix = buildString {
      if (pendingGraphicsClear) {
        val tmux =
          enteredModes?.tmuxPassthrough
            ?: (config.protocol.tmuxPassthrough ?: capabilities.tmuxPassthrough)
        append(TerminalSessionVt.kittyClearGraphics(tmux))
        pendingGraphicsClear = false
      }
      if (rewoundInline) {
        append(TerminalSessionVt.buildInlineRewindAndClear(inlineDrawnRows))
      }
    }
    lastEmittedFrame = frame
    if (config.mode is TerminalSessionMode.Inline) {
      if (innerWire.isNotEmpty()) inlineDrawnRows = frame.grid.rows
      else if (rewoundInline) inlineDrawnRows = 0
    }
    return TerminalSessionVt.composeFrameWire(prefix, rawWire, capabilities.synchronizedOutput)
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

  @Suppress("TooGenericExceptionCaught") // Rethrows or attaches teardown errors to primaryError.
  private fun teardownAfterRun(primaryError: Throwable?) {
    try {
      runAll(
        listOf(
          { exitModesSafely(ignoreErrors = false) },
          {
            stateLock.withLock { vtShutdownHandle.also { vtShutdownHandle = null } }?.close()
            Unit
          },
          {
            val router = activeRouter
            activeRouter = null
            router?.close()
            Unit
          },
          {
            if (enteredRawMode) {
              enteredRawMode = false
              backend.exitRawMode()
            }
          },
          ::releaseRunningAndCloseEmitter,
        ),
      )
    } catch (e: IOException) {
      primaryError?.addSuppressed(e)
    } catch (e: IllegalStateException) {
      if (primaryError != null) primaryError.addSuppressed(e) else if (!backend.isClosed) throw e
    } catch (e: Throwable) {
      if (primaryError != null) primaryError.addSuppressed(e) else throw e
    }
  }

  private fun exitModesSafely(ignoreErrors: Boolean) {
    val exitSeq = stateLock.withLock {
      val modes = enteredModes ?: return
      enteredModes = null
      val clearKitty = profile.capabilities.inlineGraphics && capabilities.kittyGraphics
      TerminalSessionVt.buildExitSequence(modes, config.mode, inlineDrawnRows, clearKitty)
    }
    if (backend.isClosed || exitSeq.isEmpty()) return
    if (ignoreErrors) {
      runIgnoringTeardownIoErrors {
        backend.write(exitSeq)
        backend.flush()
      }
    } else {
      backend.write(exitSeq)
      backend.flush()
    }
  }

  private fun releaseRunningAndCloseEmitter() {
    val emitterToClose = stateLock.withLock {
      running.set(false)
      if (closed.get() && !emitterClosed) {
        emitterClosed = true
        emitter as? AutoCloseable
      } else {
        null
      }
    }
    emitterToClose?.close()
  }

  companion object {
    private val TEXT_INPUT_PROBE: TerminalInputEvent.Key = TerminalInputEvent.Key(KeyCode.PageUp)
  }
}

private fun runIgnoringTeardownIoErrors(block: () -> Unit) {
  try {
    block()
  } catch (_: IOException) {} catch (_: UncheckedIOException) {} catch (_: IOError) {} catch (
    _: IllegalStateException,) {}
}

private fun registerVtShutdownHandle(
  backend: TerminalBackend,
  registry: ShutdownHookRegistry?,
  action: () -> Unit,
): AutoCloseable? {
  if (backend is JLineTerminalBackend) {
    return backend.addBeforeCloseHook(action)
  }
  if (registry == null) return null
  val hook = Thread(action, "rcli-vt-shutdown")
  return try {
    registry.register(hook)
    AutoCloseable {
      try {
        registry.unregister(hook)
      } catch (_: IllegalStateException) {}
    }
  } catch (_: IllegalStateException) {
    null
  }
}

private fun applyProtocolOverrides(
  caps: TerminalCapabilities,
  protocol: TerminalProtocolOptions,
): TerminalCapabilities = protocol.tmuxPassthrough?.let { caps.copy(tmuxPassthrough = it) } ?: caps
