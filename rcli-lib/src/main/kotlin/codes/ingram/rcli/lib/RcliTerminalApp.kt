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

  private data class PendingProfileSwap(
    val profile: TerminalProfile,
    val emitter: TerminalFrameEmitter,
    val targetFps: Int?,
  )

  private data class StagedState(
    val document: ByteArray?,
    val theme: TerminalTheme?,
    val variables: Map<String, Any>,
    val profileSwap: PendingProfileSwap?,
    val shouldExit: Boolean = false,
  )

  private class OnceCloseableEmitter(val delegate: TerminalFrameEmitter) :
    TerminalFrameEmitter by delegate, AutoCloseable {
    private val closed = AtomicBoolean(false)

    fun isClosed(): Boolean = closed.get()

    override fun close() {
      if (closed.compareAndSet(false, true)) (delegate as? AutoCloseable)?.close()
    }
  }

  private val sessionUseLock = ReentrantReadWriteLock()
  private val stateLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val stopRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)

  private var activeSession: TerminalSession? = null
  @Volatile private var activeWrappedEmitter: OnceCloseableEmitter? = null
  @Volatile private var activeExplicitRenderer: TerminalRenderer? = null
  private var inFlightStagedEmitter: TerminalFrameEmitter? = null
  private var lastCapabilities: TerminalCapabilities? = null
  private var lastMetrics: TerminalMetrics? = null
  private var lastTheme: TerminalTheme? = null
  private var lastProfile: TerminalProfile? = null

  private var pendingDocument: ByteArray? = null
  private var pendingTheme: TerminalTheme? = null
  private val pendingVariables = LinkedHashMap<String, Any>()
  private var pendingProfileSwap: PendingProfileSwap? = null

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
    var replacedStagedEmitter: TerminalFrameEmitter? = null
    val report =
      mutateSession({ current ->
        if (current == null) {
          replacedStagedEmitter =
            pendingProfileSwap?.emitter?.takeIf { it !== emitter && it !== inFlightStagedEmitter }
          pendingProfileSwap = PendingProfileSwap(profile, emitter, targetFps)
        }
      }) {
        val liveEmitter = resolveLiveEmitter(emitter, wrap = true)
        val next = toRenderer(profile, liveEmitter, targetFps)
        val prev = activeExplicitRenderer
        activeExplicitRenderer = next
        var ok = false
        try {
          it.swapProfile(profile, liveEmitter, targetFps).also { ok = true }
        } finally {
          val cur = activeExplicitRenderer
          val curClosed = (cur?.emitter as? OnceCloseableEmitter)?.isClosed() == true
          if (!ok && cur === next && it.currentProfile !== profile) {
            activeExplicitRenderer = prev
          } else if (cur !== next && it.currentProfile === profile && curClosed) {
            activeExplicitRenderer = next
          }
        }
      }
    (replacedStagedEmitter as? AutoCloseable)?.close()
    return report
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
    var swapInstalled = false
    try {
      AutoCloseable { if (!swapInstalled) (staged.profileSwap?.emitter as? AutoCloseable)?.close() }
        .use {
          var initialEmitter: TerminalFrameEmitter? = null
          activeExplicitRenderer =
            staged.profileSwap?.let { toRenderer(it.profile, it.emitter, it.targetFps) }
          val sessionConfig =
            TerminalSessionConfig(
              mode = config.mode,
              rendererFactory = createRendererFactory { initialEmitter = it },
              capabilities = config.capabilities,
              initialTheme = staged.theme ?: config.initialTheme,
              targetFpsOverride = config.targetFpsOverride,
              densityOverride = config.densityOverride,
              protocol = config.protocol,
              onHostAction = onHostAction,
              onKeyIntercept = onKeyIntercept,
              onHaptic = onHaptic,
            )
          val activeBackend = providedBackend ?: backendFactory()
          withOwnedBackend(activeBackend, providedBackend == null) {
            TerminalSession(activeBackend, sessionConfig, clock, bitmapLoader, pollDispatcher)
              .use { liveSession ->
                swapInstalled = true
                for ((name, value) in staged.variables) liveSession.setVariableOverride(name, value)
                runLiveSession(liveSession, staged.document, staged.variables, initialEmitter)
              }
          }
        }
      currentCoroutineContext().ensureActive()
    } finally {
      activeExplicitRenderer = null
      stateLock.withLock {
        val inFlight = inFlightStagedEmitter
        if (inFlight != null && pendingProfileSwap?.emitter === inFlight) pendingProfileSwap = null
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
        val emitter = pendingProfileSwap?.emitter?.takeIf { it !== inFlightStagedEmitter }
        pendingProfileSwap = null
        activeSession to emitter
      }
    session?.requestExit()
    (stagedEmitter as? AutoCloseable)?.close()
  }

  private fun beginRun(initialDocument: ByteArray?): StagedState? = stateLock.withLock {
    checkNotClosedLocked()
    check(running.compareAndSet(false, true)) { "RcliTerminalApp is already running" }
    if (stopRequested.get()) {
      stopRequested.set(false)
      running.set(false)
      return@withLock null
    }
    drainPendingLocked(overrideDoc = initialDocument?.copyOf()).also {
      inFlightStagedEmitter = it.profileSwap?.emitter
    }
  }

  private fun drainPendingLocked(overrideDoc: ByteArray? = null): StagedState {
    val doc = (overrideDoc ?: pendingDocument?.copyOf()).also { pendingDocument = null }
    val theme = pendingTheme.also { pendingTheme = null }
    val swap = pendingProfileSwap.also { pendingProfileSwap = null }
    val exit = stopRequested.get() || closed.get()
    return StagedState(doc, theme, LinkedHashMap(pendingVariables), swap, exit)
  }

  private suspend fun runLiveSession(
    liveSession: TerminalSession,
    initialDocument: ByteArray?,
    initialVariables: Map<String, Any>,
    initialEmitter: TerminalFrameEmitter?,
  ) {
    var guardedSwapEmitter: OnceCloseableEmitter? = null
    var lateSwapInstalled = false
    try {
      AutoCloseable { if (!lateSwapInstalled) guardedSwapEmitter?.close() }
        .use {
          val drained =
            sessionUseLock.writeLock().withLock {
              val late = stateLock.withLock {
                activeSession = liveSession
                inFlightStagedEmitter = null
                drainPendingLocked()
              }
              val swap = late.profileSwap
              val rawSwap = swap?.emitter?.takeIf { it !== initialEmitter && it is AutoCloseable }
              guardedSwapEmitter = rawSwap?.let(::OnceCloseableEmitter)
              if (late.shouldExit) {
                liveSession.requestExit()
              } else {
                applyLate(liveSession, initialVariables, late)
                if (swap != null) {
                  val nextEmitter: TerminalFrameEmitter = guardedSwapEmitter ?: swap.emitter
                  activeWrappedEmitter = guardedSwapEmitter
                  liveSession.swapProfile(swap.profile, nextEmitter, swap.targetFps)
                  activeExplicitRenderer = toRenderer(swap.profile, nextEmitter, swap.targetFps)
                  lateSwapInstalled = true
                }
              }
              late
            }
          if (!drained.shouldExit) liveSession.run(drained.document ?: initialDocument)
        }
    } finally {
      val (caps, metrics) = liveSession.currentCapabilities to liveSession.currentMetrics
      val (theme, prof) = liveSession.currentTheme to liveSession.currentProfile
      stateLock.withLock {
        lastCapabilities = caps
        lastMetrics = metrics
        lastTheme = theme
        lastProfile = prof
        activeSession = null
      }
      sessionUseLock.writeLock().withLock {
        activeWrappedEmitter = null
        activeExplicitRenderer = null
      }
    }
  }

  private fun applyLate(s: TerminalSession, initVars: Map<String, Any>, late: StagedState) {
    initVars.keys.filter { it !in late.variables }.forEach(s::clearVariableOverride)
    late.variables.forEach { (k, v) -> if (initVars[k] != v) s.setVariableOverride(k, v) }
    late.theme?.let(s::setTheme)
  }

  private fun fallbackCapabilities(): TerminalCapabilities =
    lastCapabilities ?: config.capabilities ?: TerminalCapabilities.DEFAULT

  private inline fun <T> readSessionOr(fallback: () -> T, read: (TerminalSession) -> T): T {
    val (session, cached) = stateLock.withLock { activeSession to fallback() }
    return if (session != null) read(session) else cached
  }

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
      activeExplicitRenderer?.also { onEmitter(it.emitter) }
        ?: config.rendererFactory.create(caps, mode).let { r ->
          val e = resolveLiveEmitter(r.emitter).also(onEmitter)
          if (e === r.emitter) r else TerminalRenderer(r.profile, e, r.targetFps)
        }
    }

  private fun toRenderer(profile: TerminalProfile, emitter: TerminalFrameEmitter, fps: Int?) =
    TerminalRenderer(profile, emitter, fps ?: TerminalRenderer.defaultTargetFpsFor(profile))

  private fun resolveLiveEmitter(e: TerminalFrameEmitter, wrap: Boolean = false) =
    activeExplicitRenderer?.emitter.let { active ->
      (active as? OnceCloseableEmitter)?.takeIf { !it.isClosed() && e === it.delegate }
        ?: activeWrappedEmitter?.takeIf { !it.isClosed() && e === it.delegate }
        ?: if (wrap && e !== active && e is AutoCloseable) {
          (e as? OnceCloseableEmitter) ?: OnceCloseableEmitter(e).also { activeWrappedEmitter = it }
        } else {
          e
        }
    }

  private suspend inline fun withOwnedBackend(b: TerminalBackend, own: Boolean, f: () -> Unit) =
    if (own) b.use { f() } else f()

  private fun checkNotClosedLocked() = check(!closed.get()) { "RcliTerminalApp is closed" }

  private fun validateVariableOverride(name: String, value: Any) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    val num = value is Int || value is Long || value is Float
    val ok =
      num ||
        value is String ||
        value is Boolean ||
        value is TerminalColor.Rgb ||
        value is DecodedBitmap
    require(ok) { "Unsupported variable override type for '$name': ${value::class.qualifiedName}" }
  }
}
