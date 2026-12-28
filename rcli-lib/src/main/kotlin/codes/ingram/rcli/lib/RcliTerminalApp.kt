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
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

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
    if (targetFpsOverride != null) {
      require(targetFpsOverride in 1..FrameScheduler.MAX_TARGET_FPS) {
        "targetFpsOverride must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFpsOverride"
      }
    }
    if (densityOverride != null) {
      require(densityOverride.isFinite() && densityOverride > 0f) {
        "densityOverride must be finite and > 0, was $densityOverride"
      }
    }
  }

  public companion object {
    /**
     * Builds a [TerminalRendererFactory] from pluggable profile, emitter, and FPS providers,
     * defaulting to [StandardTerminalProfile] and [StandardFrameEmitter] matched to probed
     * [TerminalCapabilities] and [TerminalSessionMode].
     */
    public fun rendererFactory(
      profileProvider: (TerminalCapabilities) -> TerminalProfile = { caps ->
        StandardTerminalProfile(ansiLevel = caps.ansiLevel)
      },
      emitterProvider:
        (TerminalCapabilities, TerminalProfile, TerminalSessionMode) -> TerminalFrameEmitter =
        { _, profile, mode ->
          StandardFrameEmitter(
            ansiLevel = profile.capabilities.ansiLevel,
            originCol = mode.originCol,
            originRow = 0,
            inlineMode = mode is TerminalSessionMode.Inline,
            extendedUnderlines = profile.capabilities.extendedUnderlines,
          )
        },
      targetFpsProvider: (TerminalCapabilities, TerminalProfile) -> Int = { _, profile ->
        TerminalRenderer.defaultTargetFpsFor(profile)
      },
    ): TerminalRendererFactory = TerminalRendererFactory { capabilities, mode ->
      val profile = profileProvider(capabilities)
      val emitter = emitterProvider(capabilities, profile, mode)
      val targetFps = targetFpsProvider(capabilities, profile)
      TerminalRenderer(profile = profile, emitter = emitter, targetFps = targetFps)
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
  ) : this(
    config = config,
    providedBackend = backend,
    backendFactory = { JLineTerminalBackend.open() },
    clock = clock,
    bitmapLoader = bitmapLoader,
    pollDispatcher = pollDispatcher,
  )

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
  )

  private val stateLock = ReentrantLock()
  private val running = AtomicBoolean(false)
  private val stopRequested = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)

  private var activeSession: TerminalSession? = null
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
    get() = stateLock.withLock {
      activeSession?.currentCapabilities
        ?: lastCapabilities
        ?: config.capabilities
        ?: TerminalCapabilities.DEFAULT
    }

  /** Most recent viewport [TerminalMetrics], or `null` before the first [run]. */
  public val currentMetrics: TerminalMetrics?
    get() = stateLock.withLock { activeSession?.currentMetrics ?: lastMetrics }

  /** Active or staged [TerminalTheme]. */
  public val currentTheme: TerminalTheme
    get() = stateLock.withLock {
      activeSession?.currentTheme
        ?: pendingTheme
        ?: lastTheme
        ?: config.initialTheme
        ?: (lastCapabilities ?: config.capabilities ?: TerminalCapabilities.DEFAULT).theme
    }

  /** Active or last-used [TerminalProfile], or `null` before the first [run]. */
  public val currentProfile: TerminalProfile?
    get() = stateLock.withLock { activeSession?.currentProfile ?: lastProfile }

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
    val session = stateLock.withLock {
      checkNotClosedLocked()
      val current = activeSession
      if (current == null) {
        pendingDocument = copy
      }
      current
    }
    return session?.setDocument(copy)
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
    if (targetFps != null) {
      require(targetFps in 1..FrameScheduler.MAX_TARGET_FPS) {
        "targetFps must be in 1..${FrameScheduler.MAX_TARGET_FPS}, was $targetFps"
      }
    }
    var replacedStagedEmitter: TerminalFrameEmitter? = null
    val session = stateLock.withLock {
      checkNotClosedLocked()
      val current = activeSession
      if (current == null) {
        val prev = pendingProfileSwap
        if (prev != null && prev.emitter !== emitter) {
          replacedStagedEmitter = prev.emitter
        }
        pendingProfileSwap = PendingProfileSwap(profile, emitter, targetFps)
      }
      current
    }
    (replacedStagedEmitter as? AutoCloseable)?.close()
    return session?.swapProfile(profile, emitter, targetFps)
  }

  /** Updates the active [TerminalTheme], or stages it for the next [run] when idle. */
  public fun setTheme(theme: TerminalTheme) {
    val session = stateLock.withLock {
      checkNotClosedLocked()
      pendingTheme = theme
      activeSession
    }
    session?.setTheme(theme)
  }

  /** Sets or updates a named host variable override (validated eagerly and persisted). */
  public fun setVariableOverride(name: String, value: Any) {
    validateVariableOverride(name, value)
    val session = stateLock.withLock {
      checkNotClosedLocked()
      pendingVariables[name] = value
      activeSession
    }
    session?.setVariableOverride(name, value)
  }

  /** Clears a previously configured named host variable override. */
  public fun clearVariableOverride(name: String) {
    val session = stateLock.withLock {
      checkNotClosedLocked()
      pendingVariables.remove(name)
      activeSession
    }
    session?.clearVariableOverride(name)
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
    val staged = beginRun(initialDocument) ?: return
    var swapInstalled = false
    try {
      AutoCloseable {
        if (!swapInstalled) {
          (staged.profileSwap?.emitter as? AutoCloseable)?.close()
        }
      }
        .use {
          val ownsBackend = providedBackend == null
          val activeBackend = providedBackend ?: backendFactory()
          val sessionConfig =
            TerminalSessionConfig(
              mode = config.mode,
              rendererFactory = config.rendererFactory,
              capabilities = config.capabilities,
              initialTheme = staged.theme ?: config.initialTheme,
              targetFpsOverride = config.targetFpsOverride,
              densityOverride = config.densityOverride,
              protocol = config.protocol,
              onHostAction = onHostAction,
              onKeyIntercept = onKeyIntercept,
              onHaptic = onHaptic,
            )
          withOwnedBackend(activeBackend, ownsBackend) {
            TerminalSession(activeBackend, sessionConfig, clock, bitmapLoader, pollDispatcher)
              .use { liveSession ->
                for ((name, value) in staged.variables) {
                  liveSession.setVariableOverride(name, value)
                }
                val swap = staged.profileSwap
                if (swap != null) {
                  liveSession.swapProfile(swap.profile, swap.emitter, swap.targetFps)
                  swapInstalled = true
                }
                runLiveSession(liveSession, staged.document)
              }
          }
        }
    } finally {
      if (!closed.get()) {
        stopRequested.set(false)
      }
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
        val current = activeSession
        val emitter = pendingProfileSwap?.emitter
        pendingProfileSwap = null
        current to emitter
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
    val doc = initialDocument?.copyOf() ?: pendingDocument?.copyOf()
    val theme = pendingTheme
    val vars = LinkedHashMap(pendingVariables)
    val swap = pendingProfileSwap.also { pendingProfileSwap = null }
    StagedState(doc, theme, vars, swap)
  }

  private suspend fun runLiveSession(liveSession: TerminalSession, document: ByteArray?) {
    stateLock.withLock {
      activeSession = liveSession
      if (stopRequested.get() || closed.get()) {
        liveSession.requestExit()
      }
    }
    try {
      liveSession.run(document)
    } finally {
      stateLock.withLock {
        lastCapabilities = liveSession.currentCapabilities
        lastMetrics = liveSession.currentMetrics
        lastTheme = liveSession.currentTheme
        lastProfile = liveSession.currentProfile
        activeSession = null
      }
    }
  }

  private suspend inline fun withOwnedBackend(
    backend: TerminalBackend,
    ownsBackend: Boolean,
    block: () -> Unit,
  ) {
    if (ownsBackend) {
      backend.use { block() }
    } else {
      block()
    }
  }

  private fun checkNotClosedLocked() {
    check(!closed.get()) { "RcliTerminalApp is closed" }
  }

  private fun validateVariableOverride(name: String, value: Any) {
    require(name.isNotBlank()) { "Variable name must not be blank" }
    require(
      value is String ||
        value is Float ||
        value is Int ||
        value is Boolean ||
        value is Long ||
        value is TerminalColor.Rgb ||
        value is DecodedBitmap,
    ) {
      "Unsupported variable override type for '$name': ${value::class.qualifiedName}"
    }
  }
}
