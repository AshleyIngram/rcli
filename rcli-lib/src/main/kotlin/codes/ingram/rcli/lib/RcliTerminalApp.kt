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
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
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

  private class RefEntry(val d: TerminalFrameEmitter, var refs: Int = 0, var seen: Boolean = false)

  private inner class EmitterHandle(val entry: RefEntry) :
    TerminalFrameEmitter by entry.d, AutoCloseable {
    var closed = false

    fun releaseLocked(seen: Boolean): AutoCloseable? {
      if (closed) return null
      closed = true
      if (seen) entry.seen = true
      return if (--entry.refs == 0) {
        managedEmitters.remove(entry.d, entry)
        if (entry.seen) entry.d as? AutoCloseable else null
      } else null
    }

    override fun close() {
      swapLock.withLock { releaseLocked(true) }?.let { deferredClose.get()?.add(it) ?: it.close() }
    }
  }

  private val sessionUseLock = ReentrantReadWriteLock()
  private val stateLock = ReentrantLock()
  private val swapLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val stopRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)

  private var activeSession: TerminalSession? = null
  private val managedEmitters = IdentityHashMap<TerminalFrameEmitter, RefEntry>()
  private var activeExplicitSwap: PendingSwap? = null
  private val deferredClose = ThreadLocal<MutableList<AutoCloseable>?>()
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
    val old = ArrayList<AutoCloseable>(1)
    val report =
      mutate({ c ->
        if (c == null) {
          replaced = pendingProfileSwap?.e?.takeIf { it !== emitter && it !== inFlightEmitter }
          pendingProfileSwap = swap
        }
      }) {
        liveSwap(it, swap, old)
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
          staged.swap?.let {
            resolvedFps(it)
            swapLock.withLock { activeExplicitSwap = it }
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
            SystemOutSuppressor.runSuppressed(enabled = providedBackend == null) {
              TerminalSession(b, cfg, clock, bitmapLoader, pollDispatcher).use { s ->
                unownedStaged = null
                staged.vars.forEach(s::setVariableOverride)
                runLive(s, staged, initialEmitter)
              }
            }
          }
        }
      currentCoroutineContext().ensureActive()
    } finally {
      clearActiveSwap()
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
          val deferredOld = ArrayList<AutoCloseable>(1)
          val drained =
            sessionUseLock.writeLock().withLock {
              val late = stateLock.withLock {
                activeSession = s
                inFlightEmitter = null
                drainPendingLocked()
              }
              unusedSwap =
                late.swap?.e?.takeIf { it !== e0 && it !== (e0 as? EmitterHandle)?.entry?.d }
              if (late.exit) s.requestExit()
              else {
                (init.vars.keys - late.vars.keys).forEach(s::clearVariableOverride)
                late.vars.forEach { (k, v) -> if (init.vars[k] != v) s.setVariableOverride(k, v) }
                late.theme?.let(s::setTheme)
                late.swap?.let {
                  liveSwap(s, it, deferredOld)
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
      sessionUseLock.writeLock().withLock(::clearActiveSwap)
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
      (swapLock
          .withLock { activeExplicitSwap?.let { it to acquire(it.e, false) } }
          ?.let { (s, h) -> toRenderer(s, h) }
          ?: config.rendererFactory.create(caps, mode).let { r ->
            val (res, disc) =
              swapLock.withLock {
                activeExplicitSwap?.let { cur ->
                  val h = acquire(cur.e, false)
                  (cur to h) to r.emitter.takeIf { it !== cur.e && it !== h.entry.d }
                } ?: ((null to acquire(r.emitter, true)) to null)
              }
            res.first?.let { toRenderer(it, res.second, disc) } ?: r.copy(emitter = res.second)
          })
        .also { onEmitter(it.emitter) }
    }

  private fun toRenderer(s: PendingSwap, h: EmitterHandle, d: TerminalFrameEmitter? = null) =
    AtomicBoolean(false).let { ok ->
      AutoCloseable { if (!ok.get()) swapLock.withLock { h.releaseLocked(false) }?.close() }
        .use {
          (d as? AutoCloseable)?.close()
          TerminalRenderer(s.p, h, resolvedFps(s)).also {
            swapLock.withLock { h.entry.seen = true }
            ok.set(true)
          }
        }
    }

  private fun liveSwap(s: TerminalSession, sw: PendingSwap, o: MutableList<AutoCloseable>) =
    swapLock
      .withLock { acquire(sw.e, false) }
      .let { h ->
        var ok = false
        AutoCloseable {
          swapLock.withLock {
            if (ok) {
              h.entry.seen = true
              if (!h.closed) activeExplicitSwap = sw
            } else h.releaseLocked(false)?.let(o::add)
          }
          if (!ok) closeAll(o)
        }
          .use {
            val prev = deferredClose.get().also { deferredClose.set(o) }
            AutoCloseable { if (prev == null) deferredClose.remove() else deferredClose.set(prev) }
              .use { s.swapProfile(sw.p, h, resolvedFps(sw)).also { ok = true } }
          }
      }

  private fun clearActiveSwap() = swapLock.withLock {
    managedEmitters.clear()
    activeExplicitSwap = null
  }

  private fun resolvedFps(s: PendingSwap): Int =
    config.targetFpsOverride ?: s.fps ?: TerminalRenderer.defaultTargetFpsFor(s.p)

  private fun acquire(raw: TerminalFrameEmitter, seen: Boolean): EmitterHandle {
    val key = (raw as? EmitterHandle)?.entry?.d ?: raw
    val e = managedEmitters.getOrPut(key) { RefEntry(key) }
    e.refs++
    if (seen) e.seen = true
    return EmitterHandle(e)
  }

  private fun closeAll(items: List<AutoCloseable>, i: Int = items.lastIndex) {
    if (i >= 0) items[i].use { closeAll(items, i - 1) }
  }

  private suspend inline fun withOwnedBackend(b: TerminalBackend, own: Boolean, f: () -> Unit) =
    if (own) b.use { f() } else f()

  private fun validateVariableOverride(name: String, v: Any) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    val ok = v is Int || v is Long || v is Float || v is String || v is Boolean
    require(ok || v is TerminalColor.Rgb || v is DecodedBitmap) {
      "Unsupported variable override type for '$name': ${v::class.qualifiedName}"
    }
  }
}

/**
 * Reference-counted `System.out` silencer active while an owned system-TTY session runs, preventing
 * upstream `androidx.compose.remote.core.operations.Utils.log` calls (e.g. `ColorTheme.setTheme`)
 * from writing debug lines over the live terminal viewport.
 */
private object SystemOutSuppressor {
  private val lock = Any()
  private var depth: Int = 0
  private var savedOut: PrintStream? = null

  inline fun <T> runSuppressed(enabled: Boolean, block: () -> T): T {
    if (!enabled) return block()
    acquire()
    return try {
      block()
    } finally {
      release()
    }
  }

  fun acquire() =
    synchronized(lock) {
      if (depth == 0) {
        val prev = System.out
        System.setOut(PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8))
        savedOut = prev
      }
      depth++
    }

  fun release() =
    synchronized(lock) {
      if (depth > 0 && --depth == 0) {
        savedOut?.let(System::setOut)
        savedOut = null
      }
    }
}
