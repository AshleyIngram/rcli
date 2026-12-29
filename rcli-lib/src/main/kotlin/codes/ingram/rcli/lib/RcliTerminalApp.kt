package codes.ingram.rcli.lib

import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.SystemClock
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.tty.FrameScheduler
import codes.ingram.rcli.tty.JLineTerminalBackend
import codes.ingram.rcli.tty.TerminalBackend
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalRenderer
import codes.ingram.rcli.tty.TerminalRendererFactory
import codes.ingram.rcli.tty.TerminalSession
import codes.ingram.rcli.tty.TerminalSessionConfig
import codes.ingram.rcli.tty.TerminalSessionMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Configuration for [RcliTerminalApp] controlling viewport mode, renderer selection, capability
 * probing, initial theme, and frame pacing.
 */
public data class RcliTerminalAppConfig(
  /** Viewport and screen-management mode (fullscreen alternate screen or inline). */
  public val mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  /**
   * Factory selecting [TerminalProfile], [TerminalFrameEmitter], and target FPS for detected
   * [TerminalCapabilities]. Defaults to zero-Skiko [TerminalRendererFactory.STANDARD].
   */
  public val rendererFactory: TerminalRendererFactory = TerminalRendererFactory.STANDARD,
  /** Optional pre-determined capabilities; when non-null, active terminal probing is skipped. */
  public val capabilities: TerminalCapabilities? = null,
  /** Optional explicit initial theme; overrides any probed terminal theme when non-null. */
  public val initialTheme: TerminalTheme? = null,
  /** Protocol negotiation, probing, input, and polling options. */
  public val protocol: TerminalProtocolOptions = TerminalProtocolOptions(),
  /** Optional frame-rate cap override (`1..1000`); `null` uses the selected renderer's default. */
  public val targetFpsOverride: Int? = null,
  /** Optional logical display density override (finite and `> 0`); `null` derives from cells. */
  public val densityOverride: Float? = null,
) {
  init {
    require(targetFpsOverride == null || targetFpsOverride in 1..FrameScheduler.MAX_TARGET_FPS) {
      "targetFpsOverride must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFpsOverride"
    }
    require(densityOverride == null || (densityOverride.isFinite() && densityOverride > 0f)) {
      "densityOverride must be finite and > 0, was $densityOverride"
    }
  }

  public companion object {
    /**
     * Builds a [TerminalRendererFactory] from pluggable profile, emitter, and FPS providers,
     * defaulting to [StandardTerminalProfile] and [StandardFrameEmitter] matched to probed
     * [TerminalCapabilities] and [TerminalSessionMode].
     */
    public fun rendererFactory(
      profileProvider: (TerminalCapabilities) -> TerminalProfile = {
        StandardTerminalProfile(ansiLevel = it.ansiLevel)
      },
      emitterProvider:
        (TerminalCapabilities, TerminalProfile, TerminalSessionMode) -> TerminalFrameEmitter =
        { _, p, m ->
          val c = p.capabilities
          val inline = m is TerminalSessionMode.Inline
          StandardFrameEmitter(c.ansiLevel, m.originCol, 0, inline, c.extendedUnderlines)
        },
      targetFpsProvider: (TerminalCapabilities, TerminalProfile) -> Int = { _, profile ->
        TerminalRenderer.defaultTargetFpsFor(profile)
      },
    ): TerminalRendererFactory = TerminalRendererFactory { capabilities, mode ->
      val profile = profileProvider(capabilities)
      val emitter = emitterProvider(capabilities, profile, mode)
      var committed = false
      AutoCloseable { if (!committed) (emitter as? AutoCloseable)?.close() }
        .use {
          val fps = targetFpsProvider(capabilities, profile)
          TerminalRenderer(profile, emitter, fps).also { committed = true }
        }
    }
  }
}

/**
 * High-level interactive terminal application runner wrapping `:rcli-tty`'s [TerminalSession],
 * capability probing, and [TerminalBackend] lifecycle so TUI applications depend only on
 * `:rcli-lib`.
 *
 * When [backend] is `null`, [run] opens a system [JLineTerminalBackend] and guarantees closing it
 * alongside the session on exit, cancellation, or error. When a caller-supplied [backend] (such as
 * [codes.ingram.rcli.tty.TestTerminalBackend]) is provided, this app restores terminal modes and
 * raw mode on exit without closing the borrowed backend.
 */
public class RcliTerminalApp
internal constructor(
  private val config: RcliTerminalAppConfig,
  private val providedBackend: TerminalBackend?,
  private val backendFactory: () -> TerminalBackend,
  private val clock: RemoteClock,
  private val bitmapLoader: BitmapLoader,
  private val pollDispatcher: CoroutineDispatcher,
) : AutoCloseable {

  public constructor(
    config: RcliTerminalAppConfig = RcliTerminalAppConfig(),
    backend: TerminalBackend? = null,
    clock: RemoteClock = SystemClock(),
    bitmapLoader: BitmapLoader = DefaultBitmapLoader,
    pollDispatcher: CoroutineDispatcher = Dispatchers.IO,
  ) : this(config, backend, { JLineTerminalBackend.open() }, clock, bitmapLoader, pollDispatcher)

  private class PendingSwap(val p: TerminalProfile, val e: TerminalFrameEmitter, val fps: Int?)

  private class StagedState(
    val document: ByteArray?,
    val theme: TerminalTheme?,
    val variables: Map<String, Any>,
    val profileSwap: PendingSwap?,
    val shouldExit: Boolean = false,
  )

  private inner class ManagedEmitter(val delegate: TerminalFrameEmitter) :
    TerminalFrameEmitter by delegate, AutoCloseable {
    val closed = AtomicBoolean(false)

    fun closeDelegate() = (delegate as? AutoCloseable)?.close()

    override fun close() {
      if (!closed.compareAndSet(false, true)) return
      if (swapLock.isHeldByCurrentThread) deferredClose = this else closeDelegate()
    }
  }

  private val sessionUseLock = ReentrantReadWriteLock()
  private val stateLock = ReentrantLock()
  private val swapLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val stopRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)

  private var activeSession: TerminalSession? = null
  private var activeManagedEmitter: ManagedEmitter? = null
  private var activeExplicitRenderer: TerminalRenderer? = null
  private var deferredClose: ManagedEmitter? = null
  private var inFlightStagedEmitter: TerminalFrameEmitter? = null
  private var lastCapabilities: TerminalCapabilities? = null
  private var lastMetrics: TerminalMetrics? = null
  private var lastTheme: TerminalTheme? = null
  private var lastProfile: TerminalProfile? = null

  private var pendingDocument: ByteArray? = null
  private var pendingTheme: TerminalTheme? = null
  private val pendingVariables = LinkedHashMap<String, Any>()
  private var pendingProfileSwap: PendingSwap? = null

  /** Most recent terminal capabilities (live while running, or last probed / configured). */
  public val currentCapabilities: TerminalCapabilities
    get() = readSessionOr(::fallbackCapabilities, TerminalSession::currentCapabilities)

  /** Most recent viewport [TerminalMetrics], or `null` before the first [run]. */
  public val currentMetrics: TerminalMetrics?
    get() = readSessionOr({ lastMetrics }, TerminalSession::currentMetrics)

  /** Active or staged [TerminalTheme]. */
  public val currentTheme: TerminalTheme
    get() =
      readSessionOr(
        { pendingTheme ?: lastTheme ?: config.initialTheme ?: fallbackCapabilities().theme },
        TerminalSession::currentTheme,
      )

  /** Active or last-used [TerminalProfile], or `null` before the first [run]. */
  public val currentProfile: TerminalProfile?
    get() = readSessionOr({ lastProfile }, TerminalSession::currentProfile)

  /** Whether [run] is currently active. */
  public val isRunning: Boolean
    get() = running.get()

  /** Whether [close] has been called. */
  public val isClosed: Boolean
    get() = closed.get()

  /** True iff the active session has a loaded document with an active `TextInputSession`. */
  public val isTextInputActive: Boolean
    get() = stateLock.withLock { activeSession }?.isTextInputActive ?: false

  /**
   * Loads [bytes] into the active session immediately, or stages it for the next [run] when idle.
   *
   * Returns the resulting [ProfileCompatibilityReport] while running, or `null` when staged before
   * [run].
   */
  public fun setDocument(bytes: ByteArray): ProfileCompatibilityReport? {
    val copy = bytes.copyOf()
    return mutateSession({ if (it == null) pendingDocument = copy }) { it.setDocument(copy) }
  }

  /**
   * Atomically replaces the active [profile] and [emitter] (preserving loaded document, theme, and
   * variable overrides), or stages the swap for the next [run] when idle.
   */
  public fun swapProfile(
    profile: TerminalProfile,
    emitter: TerminalFrameEmitter,
    targetFps: Int? = null,
  ): ProfileCompatibilityReport? {
    require(targetFps == null || targetFps in 1..FrameScheduler.MAX_TARGET_FPS) {
      "targetFps must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFps"
    }
    val swap = PendingSwap(profile, emitter, targetFps)
    var replaced: TerminalFrameEmitter? = null
    var deferredOld: ManagedEmitter? = null
    return mutateSession({ c ->
        if (c == null) {
          replaced =
            pendingProfileSwap?.e?.takeIf { it !== emitter && it !== inFlightStagedEmitter }
          pendingProfileSwap = swap
        }
      }) {
        installLiveSwap(it, swap).also { (_, old) -> deferredOld = old }.first
      }
      .also {
        (replaced as? AutoCloseable)?.close()
        deferredOld?.closeDelegate()
      }
  }

  /** Updates the active [TerminalTheme], or stages it for the next [run] when idle. */
  public fun setTheme(theme: TerminalTheme) {
    mutateSession({ if (it == null) pendingTheme = theme }) { it.setTheme(theme) }
  }

  /** Sets or updates a named host variable override (validated eagerly and persisted). */
  public fun setVariableOverride(name: String, value: Any) {
    validateVariableOverride(name, value)
    mutateSession({ pendingVariables[name] = value }) { it.setVariableOverride(name, value) }
  }

  /** Clears a previously configured named host variable override. */
  public fun clearVariableOverride(name: String) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    mutateSession({ pendingVariables.remove(name) }) { it.clearVariableOverride(name) }
  }

  /** Requests clean shutdown of an active or upcoming [run] loop (lock-free, idempotent). */
  public fun stop() {
    stopRequested.set(true)
    stateLock.withLock { activeSession }?.requestExit()
  }

  /**
   * Runs the interactive terminal session until [stop], `Ctrl+C` (`0x03` / `SIGINT`), EOF, or
   * coroutine cancellation, always restoring terminal state and closing any internally created
   * backend.
   *
   * [onKeyIntercept] is evaluated **before** the RemoteCompose player's key router; return `true`
   * to consume a key at the host level (e.g. `Esc` or `q` to navigate/exit) or `false` to forward
   * it to the active document.
   */
  public suspend fun run(
    initialDocument: ByteArray? = null,
    onHostAction: (HostActionEvent) -> Unit = {},
    onKeyIntercept: (TerminalInputEvent.Key) -> Boolean = { false },
    onHaptic: (Int) -> Unit = {},
  ) {
    currentCoroutineContext().ensureActive()
    val staged = beginRun(initialDocument) ?: return
    var unownedStaged: TerminalFrameEmitter? = staged.profileSwap?.e
    try {
      AutoCloseable { (unownedStaged as? AutoCloseable)?.close() }
        .use {
          var initialEmitter: TerminalFrameEmitter? = null
          staged.profileSwap?.let { s ->
            swapLock.withLock {
              val m = wrapEmitterLocked(s.e).also { activeManagedEmitter = it }
              activeExplicitRenderer = toRenderer(s.p, m, s.fps)
            }
          }
          val sessionConfig =
            TerminalSessionConfig(
              config.mode,
              createRendererFactory { initialEmitter = it },
              config.capabilities,
              staged.theme ?: config.initialTheme,
              config.targetFpsOverride,
              config.densityOverride,
              config.protocol,
              onHostAction,
              onKeyIntercept,
              onHaptic,
            )
          val b = providedBackend ?: backendFactory()
          withOwnedBackend(b, providedBackend == null) {
            TerminalSession(b, sessionConfig, clock, bitmapLoader, pollDispatcher).use { s ->
              unownedStaged = null
              staged.variables.forEach(s::setVariableOverride)
              runLiveSession(s, staged, initialEmitter)
            }
          }
        }
      currentCoroutineContext().ensureActive()
    } finally {
      clearActiveRenderer()
      stateLock.withLock {
        if (pendingProfileSwap?.e === inFlightStagedEmitter) pendingProfileSwap = null
        inFlightStagedEmitter = null
      }
      if (!closed.get()) stopRequested.set(false)
      running.set(false)
    }
  }

  /**
   * Idempotently marks this app closed, stops any running session, and releases any staged
   * [AutoCloseable] emitter that was never handed off to a session.
   */
  public override fun close() {
    if (!closed.compareAndSet(false, true)) return
    stopRequested.set(true)
    val (session, stagedEmitter) =
      stateLock.withLock {
        val emitter = pendingProfileSwap?.e?.takeIf { it !== inFlightStagedEmitter }
        pendingProfileSwap = null
        activeSession to emitter
      }
    session?.requestExit()
    (stagedEmitter as? AutoCloseable)?.close()
  }

  private fun beginRun(initialDocument: ByteArray?): StagedState? = stateLock.withLock {
    checkNotClosedLocked()
    check(running.compareAndSet(false, true)) { "RcliTerminalApp is already running" }
    if (stopRequested.compareAndSet(true, false)) {
      running.set(false)
      return@withLock null
    }
    drainPendingLocked(initialDocument?.copyOf()).also { inFlightStagedEmitter = it.profileSwap?.e }
  }

  private fun drainPendingLocked(overrideDoc: ByteArray? = null) =
    StagedState(
      (overrideDoc ?: pendingDocument?.copyOf()).also { pendingDocument = null },
      pendingTheme.also { pendingTheme = null },
      LinkedHashMap(pendingVariables),
      pendingProfileSwap.also { pendingProfileSwap = null },
      stopRequested.get() || closed.get(),
    )

  private suspend fun runLiveSession(
    s: TerminalSession,
    initial: StagedState,
    initialEmitter: TerminalFrameEmitter?,
  ) {
    var unusedSwap: TerminalFrameEmitter? = null
    try {
      AutoCloseable { (unusedSwap as? AutoCloseable)?.close() }
        .use {
          var deferredOld: ManagedEmitter? = null
          val drained =
            sessionUseLock.writeLock().withLock {
              val late = stateLock.withLock {
                activeSession = s
                inFlightStagedEmitter = null
                drainPendingLocked()
              }
              val swap = late.profileSwap
              val initDel = (initialEmitter as? ManagedEmitter)?.delegate
              unusedSwap = swap?.e?.takeIf { it !== initialEmitter && it !== initDel }
              if (late.shouldExit) s.requestExit()
              else {
                (initial.variables.keys - late.variables.keys).forEach(s::clearVariableOverride)
                late.variables.forEach { (k, v) ->
                  if (initial.variables[k] != v) s.setVariableOverride(k, v)
                }
                late.theme?.let(s::setTheme)
                swap?.let {
                  deferredOld = installLiveSwap(s, it).second
                  unusedSwap = null
                }
              }
              late
            }
          deferredOld?.closeDelegate()
          if (!drained.shouldExit) s.run(drained.document ?: initial.document)
        }
    } finally {
      val (caps, metrics) = s.currentCapabilities to s.currentMetrics
      val (theme, prof) = s.currentTheme to s.currentProfile
      stateLock.withLock {
        lastCapabilities = caps
        lastMetrics = metrics
        lastTheme = theme
        lastProfile = prof
        activeSession = null
      }
      sessionUseLock.writeLock().withLock(::clearActiveRenderer)
    }
  }

  private fun fallbackCapabilities(): TerminalCapabilities =
    lastCapabilities ?: config.capabilities ?: TerminalCapabilities.DEFAULT

  private inline fun <T> readSessionOr(fallback: () -> T, read: (TerminalSession) -> T): T =
    stateLock
      .withLock { activeSession to fallback() }
      .let { (s, c) -> if (s != null) read(s) else c }

  private inline fun <T> mutateSession(
    stageLocked: (TerminalSession?) -> Unit,
    call: (TerminalSession) -> T,
  ): T? =
    sessionUseLock.readLock().withLock {
      val session = stateLock.withLock {
        checkNotClosedLocked()
        activeSession.also(stageLocked)
      }
      session?.let(call)
    }

  private fun createRendererFactory(onEmitter: (TerminalFrameEmitter) -> Unit) =
    TerminalRendererFactory { caps, mode ->
      val chosen =
        swapLock.withLock { activeExplicitRenderer }
          ?: config.rendererFactory.create(caps, mode).let { raw ->
            val (res, discard) =
              swapLock.withLock {
                val exp = activeExplicitRenderer
                if (exp != null) {
                  val del = (exp.emitter as? ManagedEmitter)?.delegate
                  exp to raw.emitter.takeIf { it !== exp.emitter && it !== del }
                } else {
                  val m = wrapEmitterLocked(raw.emitter).also { activeManagedEmitter = it }
                  TerminalRenderer(raw.profile, m, raw.targetFps) to null
                }
              }
            (discard as? AutoCloseable)?.close()
            res
          }
      chosen.also { onEmitter(it.emitter) }
    }

  private fun installLiveSwap(s: TerminalSession, swap: PendingSwap) = swapLock.withLock {
    val live = wrapEmitterLocked(swap.e)
    try {
      s.swapProfile(swap.p, live, swap.fps).also {
        activeManagedEmitter = live
        activeExplicitRenderer = toRenderer(swap.p, live, swap.fps)
      } to deferredClose
    } finally {
      deferredClose = null
    }
  }

  private fun clearActiveRenderer() = swapLock.withLock {
    activeManagedEmitter = null
    activeExplicitRenderer = null
    deferredClose = null
  }

  private fun toRenderer(p: TerminalProfile, e: TerminalFrameEmitter, fps: Int?) =
    TerminalRenderer(p, e, fps ?: TerminalRenderer.defaultTargetFpsFor(p))

  private fun wrapEmitterLocked(e: TerminalFrameEmitter): ManagedEmitter =
    activeManagedEmitter?.takeIf { !it.closed.get() && (e === it || e === it.delegate) }
      ?: (e as? ManagedEmitter)
      ?: ManagedEmitter(e)

  private suspend inline fun withOwnedBackend(b: TerminalBackend, own: Boolean, f: () -> Unit) =
    if (own) b.use { f() } else f()

  private fun checkNotClosedLocked() = check(!closed.get()) { "RcliTerminalApp is closed" }

  private fun validateVariableOverride(name: String, value: Any) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    val num = value is Int || value is Long || value is Float
    val other = value is String || value is Boolean || value is TerminalColor.Rgb
    require(num || other || value is DecodedBitmap) {
      "Unsupported variable override type for '$name': ${value::class.qualifiedName}"
    }
  }
}
