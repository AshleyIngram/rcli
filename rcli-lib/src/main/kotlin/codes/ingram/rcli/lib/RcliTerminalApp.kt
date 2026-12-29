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
import java.util.IdentityHashMap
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
          val inl = m is TerminalSessionMode.Inline
          StandardFrameEmitter(c.ansiLevel, m.originCol, 0, inl, c.extendedUnderlines)
        },
      targetFpsProvider: (TerminalCapabilities, TerminalProfile) -> Int = { _, p ->
        TerminalRenderer.defaultTargetFpsFor(p)
      },
    ): TerminalRendererFactory = TerminalRendererFactory { caps, mode ->
      val p = profileProvider(caps)
      val e = emitterProvider(caps, p, mode)
      var ok = false
      AutoCloseable { if (!ok) (e as? AutoCloseable)?.close() }
        .use { TerminalRenderer(p, e, targetFpsProvider(caps, p)).also { ok = true } }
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

  private class Snapshot(
    val c: TerminalCapabilities,
    val m: TerminalMetrics,
    val t: TerminalTheme,
    val p: TerminalProfile,
  )

  private class StagedState(
    val doc: ByteArray?,
    val theme: TerminalTheme?,
    val vars: Map<String, Any>,
    val swap: PendingSwap?,
    val exit: Boolean = false,
  )

  private inner class ManagedEmitter(val delegate: TerminalFrameEmitter) :
    TerminalFrameEmitter by delegate, AutoCloseable {
    val closed = AtomicBoolean(false)
    var pins = 0
    var closePending = false
    var closeEpoch = 0

    fun closeDelegate() = (delegate as? AutoCloseable)?.close()

    fun finalizeCloseLocked(): Boolean =
      managedEmitters.remove(delegate, this).let { closed.compareAndSet(false, true) }

    override fun close() {
      val now = swapLock.withLock {
        if (pins > 0) {
          closePending = true
          closeEpoch++
          false
        } else finalizeCloseLocked()
      }
      if (now) deferredClose.get()?.add(this) ?: closeDelegate()
    }
  }

  private val sessionUseLock = ReentrantReadWriteLock()
  private val stateLock = ReentrantLock()
  private val swapLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val stopRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)

  private var activeSession: TerminalSession? = null
  private val managedEmitters = IdentityHashMap<TerminalFrameEmitter, ManagedEmitter>()
  private var activeExplicitRenderer: TerminalRenderer? = null
  private val deferredClose = ThreadLocal<MutableList<ManagedEmitter>?>()
  private var inFlightEmitter: TerminalFrameEmitter? = null
  private var last: Snapshot? = null

  private var pendingDocument: ByteArray? = null
  private var pendingTheme: TerminalTheme? = null
  private val pendingVariables = LinkedHashMap<String, Any>()
  private var pendingProfileSwap: PendingSwap? = null

  /** Most recent terminal capabilities (live while running, or last probed / configured). */
  public val currentCapabilities: TerminalCapabilities
    get() = readSessionOr(::fallbackCapabilities, TerminalSession::currentCapabilities)

  /** Most recent viewport [TerminalMetrics], or `null` before the first [run]. */
  public val currentMetrics: TerminalMetrics?
    get() = readSessionOr({ last?.m }, TerminalSession::currentMetrics)

  /** Active or staged [TerminalTheme]. */
  public val currentTheme: TerminalTheme
    get() = readSessionOr(::fallbackTheme, TerminalSession::currentTheme)

  /** Active or last-used [TerminalProfile], or `null` before the first [run]. */
  public val currentProfile: TerminalProfile?
    get() = readSessionOr({ last?.p }, TerminalSession::currentProfile)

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
  public fun setDocument(bytes: ByteArray): ProfileCompatibilityReport? =
    bytes.copyOf().let { c ->
      mutate({ if (it == null) pendingDocument = c }) { it.setDocument(c) }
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
    val old = ArrayList<ManagedEmitter>(1)
    val report =
      mutate({ c ->
        if (c == null) {
          replaced = pendingProfileSwap?.e?.takeIf { it !== emitter && it !== inFlightEmitter }
          pendingProfileSwap = swap
        }
      }) {
        installLiveSwap(it, swap, old)
      }
    (replaced as? AutoCloseable)?.close()
    closeAll(old)
    return report
  }

  /** Updates the active [TerminalTheme], or stages it for the next [run] when idle. */
  public fun setTheme(theme: TerminalTheme) {
    mutate({ if (it == null) pendingTheme = theme }) { it.setTheme(theme) }
  }

  /** Sets or updates a named host variable override (validated eagerly and persisted). */
  public fun setVariableOverride(name: String, value: Any) {
    validateVariableOverride(name, value)
    mutate({ pendingVariables[name] = value }) { it.setVariableOverride(name, value) }
  }

  /** Clears a previously configured named host variable override. */
  public fun clearVariableOverride(name: String) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    mutate({ pendingVariables.remove(name) }) { it.clearVariableOverride(name) }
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
    var unownedStaged: TerminalFrameEmitter? = staged.swap?.e
    try {
      AutoCloseable { (unownedStaged as? AutoCloseable)?.close() }
        .use {
          var initialEmitter: TerminalFrameEmitter? = null
          staged.swap?.let { s ->
            val r = toRenderer(s.p, swapLock.withLock { acquire(s.e, false) }, s.fps)
            swapLock.withLock { activeExplicitRenderer = r }
          }
          val cfg =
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
            TerminalSession(b, cfg, clock, bitmapLoader, pollDispatcher).use { s ->
              unownedStaged = null
              staged.vars.forEach(s::setVariableOverride)
              runLive(s, staged, initialEmitter)
            }
          }
        }
      currentCoroutineContext().ensureActive()
    } finally {
      clearActiveRenderer()
      stateLock.withLock {
        if (pendingProfileSwap?.e === inFlightEmitter) pendingProfileSwap = null
        inFlightEmitter = null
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
    val (s, e) =
      stateLock.withLock {
        val staged = pendingProfileSwap?.e?.takeIf { it !== inFlightEmitter }
        pendingProfileSwap = null
        activeSession to staged
      }
    s?.requestExit()
    (e as? AutoCloseable)?.close()
  }

  private fun beginRun(initialDocument: ByteArray?): StagedState? = stateLock.withLock {
    check(!closed.get()) { "RcliTerminalApp is closed" }
    check(running.compareAndSet(false, true)) { "RcliTerminalApp is already running" }
    if (stopRequested.compareAndSet(true, false)) return@withLock null.also { running.set(false) }
    drainPendingLocked(initialDocument?.copyOf()).also { inFlightEmitter = it.swap?.e }
  }

  private fun drainPendingLocked(overrideDoc: ByteArray? = null) =
    StagedState(
      (overrideDoc ?: pendingDocument?.copyOf()).also { pendingDocument = null },
      pendingTheme.also { pendingTheme = null },
      LinkedHashMap(pendingVariables),
      pendingProfileSwap.also { pendingProfileSwap = null },
      stopRequested.get() || closed.get(),
    )

  private suspend fun runLive(s: TerminalSession, init: StagedState, e0: TerminalFrameEmitter?) {
    var unusedSwap: TerminalFrameEmitter? = null
    try {
      AutoCloseable { (unusedSwap as? AutoCloseable)?.close() }
        .use {
          val deferredOld = ArrayList<ManagedEmitter>(1)
          val drained =
            sessionUseLock.writeLock().withLock {
              val late = stateLock.withLock {
                activeSession = s
                inFlightEmitter = null
                drainPendingLocked()
              }
              unusedSwap =
                late.swap?.e?.takeIf { it !== e0 && it !== (e0 as? ManagedEmitter)?.delegate }
              if (late.exit) s.requestExit()
              else {
                (init.vars.keys - late.vars.keys).forEach(s::clearVariableOverride)
                late.vars.forEach { (k, v) -> if (init.vars[k] != v) s.setVariableOverride(k, v) }
                late.theme?.let(s::setTheme)
                late.swap?.let {
                  installLiveSwap(s, it, deferredOld)
                  unusedSwap = null
                }
              }
              late
            }
          closeAll(deferredOld)
          if (!drained.exit) s.run(drained.doc ?: init.doc)
        }
    } finally {
      val snap = Snapshot(s.currentCapabilities, s.currentMetrics, s.currentTheme, s.currentProfile)
      stateLock.withLock {
        last = snap
        activeSession = null
      }
      sessionUseLock.writeLock().withLock(::clearActiveRenderer)
    }
  }

  private fun fallbackCapabilities(): TerminalCapabilities =
    last?.c ?: config.capabilities ?: TerminalCapabilities.DEFAULT

  private fun fallbackTheme(): TerminalTheme =
    pendingTheme ?: last?.t ?: config.initialTheme ?: fallbackCapabilities().theme

  private inline fun <T> readSessionOr(fallback: () -> T, read: (TerminalSession) -> T): T =
    stateLock.withLock { activeSession to fallback() }.let { (s, c) -> s?.let(read) ?: c }

  private inline fun <T> mutate(st: (TerminalSession?) -> Unit, fn: (TerminalSession) -> T): T? =
    sessionUseLock.readLock().withLock {
      val s = stateLock.withLock {
        check(!closed.get()) { "RcliTerminalApp is closed" }
        activeSession.also(st)
      }
      s?.let(fn)
    }

  private fun createRendererFactory(onEmitter: (TerminalFrameEmitter) -> Unit) =
    TerminalRendererFactory { caps, mode ->
      (swapLock.withLock { activeExplicitRenderer }
          ?: config.rendererFactory.create(caps, mode).let { r ->
            val (res, discard) =
              swapLock.withLock {
                val exp = activeExplicitRenderer
                if (exp != null) {
                  val del = (exp.emitter as? ManagedEmitter)?.delegate
                  exp to r.emitter.takeIf { it !== exp.emitter && it !== del }
                } else TerminalRenderer(r.profile, acquire(r.emitter, false), r.targetFps) to null
              }
            (discard as? AutoCloseable)?.close()
            res
          })
        .also { onEmitter(it.emitter) }
    }

  private fun installLiveSwap(
    s: TerminalSession,
    swap: PendingSwap,
    out: MutableList<ManagedEmitter>,
  ): ProfileCompatibilityReport? {
    val live = swapLock.withLock { acquire(swap.e, true) }
    var renderer: TerminalRenderer? = null
    var epoch = 0
    var ok = false
    try {
      renderer = toRenderer(swap.p, live, swap.fps)
      epoch = swapLock.withLock { live.closeEpoch }
      val prev = deferredClose.get().also { deferredClose.set(out) }
      return try {
        s.swapProfile(swap.p, live, swap.fps).also { ok = true }
      } finally {
        if (prev == null) deferredClose.remove() else deferredClose.set(prev)
      }
    } finally {
      swapLock.withLock {
        live.pins--
        if (ok && live.closeEpoch == epoch) {
          live.closePending = false
          activeExplicitRenderer = renderer
        } else if (live.pins == 0 && live.closePending && live.finalizeCloseLocked()) out.add(live)
      }
      if (!ok) closeAll(out)
    }
  }

  private fun clearActiveRenderer() = swapLock.withLock {
    managedEmitters.clear()
    activeExplicitRenderer = null
  }

  private fun toRenderer(p: TerminalProfile, e: TerminalFrameEmitter, fps: Int?): TerminalRenderer {
    val f = config.targetFpsOverride ?: fps ?: TerminalRenderer.defaultTargetFpsFor(p)
    return TerminalRenderer(p, e, f)
  }

  private fun acquire(e: TerminalFrameEmitter, pin: Boolean): ManagedEmitter {
    val key = (e as? ManagedEmitter)?.delegate ?: e
    return managedEmitters.getOrPut(key) { ManagedEmitter(key) }.also { if (pin) it.pins++ }
  }

  private fun closeAll(emitters: List<ManagedEmitter>, i: Int = emitters.lastIndex) {
    if (i >= 0) AutoCloseable { emitters[i].closeDelegate() }.use { closeAll(emitters, i - 1) }
  }

  private suspend inline fun withOwnedBackend(b: TerminalBackend, own: Boolean, f: () -> Unit) =
    if (own) b.use { f() } else f()

  private fun validateVariableOverride(name: String, value: Any) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    val a = value is Int || value is Long || value is Float || value is String
    val b = value is Boolean || value is TerminalColor.Rgb || value is DecodedBitmap
    val type = value::class.qualifiedName
    require(a || b) { "Unsupported variable override type for '$name': $type" }
  }
}
